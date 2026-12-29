"""Build the compact on-device binary language model (lm.bin, format MBLM v2)
from fcitx/libime's real-corpus Simplified Chinese ARPA model (lm_sc.arpa).

MBLM v2 packs:
- Vocabulary up to 262,144 words (18-bit IDs)
- Bigrams: 4 bytes/entry (18-bit id2 + 7-bit p2 codebook idx + 7-bit b2 codebook idx)
- Trigrams: CSR indexed by parent bigram index, 4 bytes/entry (18-bit id3 + 8-bit p3 codebook idx)
- Codebooks: 128 x f32 (biProb), 128 x f32 (biBo), 256 x f32 (triProb) = 2 KB total

License: lm_sc.arpa is distributed under LGPL-2.1-or-later (compatible with GPL-3.0).
Requires Python 3.14+ stdlib (compression.zstd).
"""

from __future__ import annotations

import bisect
import heapq
import math
import re
import struct
import tarfile
import urllib.request
from collections import defaultdict
from compression import zstd
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "tools" / "cache"
OUT = ROOT / "app" / "src" / "main" / "assets" / "dict"
LEXICON_BIN = OUT / "lexicon.bin"
LM_OUT = OUT / "lm.bin"

LM_TAR_NAME = "lm_sc.arpa-20260629.tar.zst"
LM_URL = f"https://download.fcitx-im.org/data/{LM_TAR_NAME}"
UA = "keyboard-lm-build"

MAGIC = b"MBLM"
FORMAT_VERSION = 2
HEADER_SIZE = 72

MAX_VOCAB = 180_000
MAX_BIGRAMS = 1_600_000
MAX_TRIGRAMS = 400_000
UNI_QUANT_SCALE = 1000.0
Q_MIN = -32767
Q_MAX = 32767

ID_MASK = 0x3FFFF  # 18-bit word IDs (max 262,143)
HAN_RE = re.compile(r"^[\u4e00-\u9fff]{1,8}$")


def per_left_cap(uni_rank: int) -> int:
    if uni_rank < 100:
        return 6_000
    if uni_rank < 500:
        return 2_000
    if uni_rank < 2_500:
        return 600
    if uni_rank < 15_000:
        return 180
    return 64


def download_lm() -> Path:
    CACHE.mkdir(parents=True, exist_ok=True)
    dest = CACHE / LM_TAR_NAME
    if dest.exists() and dest.stat().st_size > 0:
        print(f"cached {dest.name} ({dest.stat().st_size / 1024 / 1024:.2f} MB)", flush=True)
        return dest
    print(f"get {LM_URL}", flush=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(LM_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=300) as resp, tmp.open("wb") as handle:
        total = 0
        while True:
            chunk = resp.read(1024 * 512)
            if not chunk:
                break
            handle.write(chunk)
            total += len(chunk)
            if total % (10 * 1024 * 1024) < len(chunk):
                print(f"  downloaded {total / 1024 / 1024:.1f} MB...", flush=True)
    tmp.replace(dest)
    print(f"saved {dest.name} ({dest.stat().st_size / 1024 / 1024:.2f} MB)", flush=True)
    return dest


def load_lexicon_vocab(path: Path) -> set[str]:
    data = path.read_bytes()
    if data[:4] != b"MBLX":
        raise ValueError(f"Expected MBLX lexicon at {path}")
    ver, count, syl_count = struct.unpack_from("<III", data, 4)
    if ver != 1:
        raise ValueError(f"Unsupported MBLX version: {ver}")
    pos = 88
    for _ in range(syl_count):
        ln = data[pos]
        pos += 1 + ln
    aligned = (pos + 3) & ~3
    rec_off = aligned + count * 4
    blob_off = rec_off + count * 4 + count * 12
    vocab: set[str] = set()
    for eid in range(count):
        ro = blob_off + struct.unpack_from("<I", data, rec_off + eid * 4)[0]
        tlen = data[ro]
        if tlen > 24:
            continue
        text = data[ro + 1:ro + 1 + tlen].decode("utf-8")
        if HAN_RE.match(text):
            vocab.add(text)
    print(f"lexicon pure-CJK vocab (1-8 chars): {len(vocab):,}", flush=True)
    return vocab


def quantize_i16(val: float) -> int:
    q = round(val * UNI_QUANT_SCALE)
    if q < Q_MIN:
        return Q_MIN
    if q > Q_MAX:
        return Q_MAX
    return int(q)


def build_quantile_codebook(values: list[float], levels: int, include_zero: bool = False) -> list[float]:
    if not values:
        return [0.0] * levels
    # Subsample deterministically if very large so sorting stays fast.
    if len(values) > 400_000:
        step = len(values) / 400_000.0
        sample = sorted(values[int(i * step)] for i in range(400_000))
    else:
        sample = sorted(values)
    n = len(sample)
    cb = [sample[min(n - 1, int(i * (n - 1) / max(levels - 1, 1)))] for i in range(levels)]
    if include_zero:
        nearest = min(range(levels), key=lambda i: abs(cb[i]))
        cb[nearest] = 0.0
    cb.sort()
    return cb


def quantize_cb(val: float, cb: list[float]) -> int:
    pos = bisect.bisect_left(cb, val)
    if pos == 0:
        return 0
    if pos >= len(cb):
        return len(cb) - 1
    return pos - 1 if (val - cb[pos - 1]) <= (cb[pos] - val) else pos


def align_bytes(buf: bytearray, alignment: int) -> None:
    rem = len(buf) % alignment
    if rem:
        buf.extend(b"\x00" * (alignment - rem))


def open_arpa_stream(archive_path: Path):
    raw_f = archive_path.open("rb")
    zstd_f = zstd.open(raw_f, mode="rb")
    tf = tarfile.open(fileobj=zstd_f, mode="r|")
    for member in tf:
        if member.isfile() and ("arpa" in member.name or member.name.endswith(".arpa")):
            extracted = tf.extractfile(member)
            if extracted is not None:
                print(f"streaming {member.name} ({member.size / 1024 / 1024:.1f} MB uncompressed)", flush=True)
                return raw_f, zstd_f, tf, extracted
    tf.close()
    zstd_f.close()
    raw_f.close()
    raise FileNotFoundError(f"No ARPA file found in {archive_path}")


def build_lm() -> Path:
    if not LEXICON_BIN.exists():
        raise FileNotFoundError(f"Missing {LEXICON_BIN}; run tools/build_dicts.py first")
    archive_path = download_lm()
    vocab_set = load_lexicon_vocab(LEXICON_BIN)

    uni_candidates: list[tuple[float, str, float]] = []
    word_to_id: dict[str, int] = {}
    uni_prob: list[float] = []
    uni_bo: list[float] = []
    uni_rank: list[int] = []
    words_sorted: list[str] = []

    bi_kept_per_left: dict[int, list[tuple[float, int, float, float]]] = defaultdict(list)
    final_bi_by_left: dict[int, list[tuple[int, float, float]]] = defaultdict(list)
    bi_lookup: dict[tuple[int, int], tuple[float, float]] = {}
    tri_heap: list[tuple[float, int, int, int, float]] = []

    raw_f, zstd_f, tf, txt = open_arpa_stream(archive_path)
    section = 0
    bi_seen = 0
    tri_seen = 0
    try:
        for raw_line in txt:
            s = raw_line.decode("utf-8", errors="ignore").strip()
            if not s:
                continue
            if s.startswith("\\"):
                if s == "\\1-grams:":
                    section = 1
                    print("parsing 1-grams...", flush=True)
                elif s == "\\2-grams:":
                    section = 2
                    # Keep top MAX_VOCAB by unigram probability, record frequency rank, then sort UTF-8.
                    uni_candidates.sort(key=lambda x: -x[0])
                    chosen_ranked = [(rank, p, w, bo) for rank, (p, w, bo) in enumerate(uni_candidates[:MAX_VOCAB])]
                    uni_candidates.clear()
                    chosen_ranked.sort(key=lambda x: x[2].encode("utf-8"))
                    words_sorted = [w for _, _, w, _ in chosen_ranked]
                    uni_prob = [p for _, p, _, _ in chosen_ranked]
                    uni_bo = [b for _, _, _, b in chosen_ranked]
                    uni_rank = [r for r, _, _, _ in chosen_ranked]
                    word_to_id = {w: i for i, w in enumerate(words_sorted)}
                    chosen_ranked.clear()
                    print(f"finalized vocab V={len(words_sorted):,}", flush=True)
                    print("parsing 2-grams...", flush=True)
                elif s == "\\3-grams:":
                    section = 3
                    all_bi: list[tuple[float, int, int, float, float]] = []
                    for id1, items in bi_kept_per_left.items():
                        for sc, id2, p2, b2 in items:
                            all_bi.append((sc, id1, id2, p2, b2))
                    bi_kept_per_left.clear()
                    all_bi.sort(key=lambda x: -x[0])
                    selected_bi = all_bi[:MAX_BIGRAMS]
                    all_bi.clear()
                    for _, id1, id2, p2, b2 in selected_bi:
                        final_bi_by_left[id1].append((id2, p2, b2))
                        bi_lookup[(id1, id2)] = (p2, b2)
                    selected_bi_count = len(bi_lookup)
                    selected_bi.clear()
                    print(f"finalized bigrams B={selected_bi_count:,} (scanned {bi_seen:,})", flush=True)
                    print("parsing 3-grams...", flush=True)
                elif s == "\\end\\":
                    break
                else:
                    section = 0
                continue

            if section == 1:
                parts = s.split("\t")
                if len(parts) < 2:
                    continue
                w = parts[1]
                if w not in vocab_set:
                    continue
                p = float(parts[0])
                bo = float(parts[2]) if len(parts) >= 3 else 0.0
                uni_candidates.append((p, w, bo))

            elif section == 2:
                bi_seen += 1
                parts = s.split("\t")
                if len(parts) < 2:
                    continue
                pair = parts[1].split(" ")
                if len(pair) != 2:
                    continue
                id1 = word_to_id.get(pair[0])
                if id1 is None:
                    continue
                id2 = word_to_id.get(pair[1])
                if id2 is None:
                    continue
                p2 = float(parts[0])
                b2 = float(parts[2]) if len(parts) >= 3 else 0.0
                backoff_est = uni_bo[id1] + uni_prob[id2]
                gain = abs(p2 - backoff_est)
                if gain < 0.04:
                    continue
                score = uni_prob[id1] + p2 + 0.5 * math.log10(max(gain, 0.02))
                cap = per_left_cap(uni_rank[id1])
                bucket = bi_kept_per_left[id1]
                if len(bucket) < cap:
                    heapq.heappush(bucket, (score, id2, p2, b2))
                elif score > bucket[0][0]:
                    heapq.heapreplace(bucket, (score, id2, p2, b2))

            elif section == 3:
                tri_seen += 1
                parts = s.split("\t")
                if len(parts) < 2:
                    continue
                triple = parts[1].split(" ")
                if len(triple) != 3:
                    continue
                id1 = word_to_id.get(triple[0])
                if id1 is None:
                    continue
                id2 = word_to_id.get(triple[1])
                if id2 is None:
                    continue
                bi12 = bi_lookup.get((id1, id2))
                if bi12 is None:
                    continue
                id3 = word_to_id.get(triple[2])
                if id3 is None:
                    continue
                p3 = float(parts[0])
                p2_12, b2_12 = bi12
                bi23 = bi_lookup.get((id2, id3))
                if bi23 is not None:
                    gain3 = abs(p3 - (b2_12 + bi23[0]))
                else:
                    gain3 = 0.5
                score = uni_prob[id1] + p2_12 + p3 + 0.5 * math.log10(max(gain3, 0.02))
                if len(tri_heap) < MAX_TRIGRAMS:
                    heapq.heappush(tri_heap, (score, id1, id2, id3, p3))
                elif score > tri_heap[0][0]:
                    heapq.heapreplace(tri_heap, (score, id1, id2, id3, p3))
    finally:
        txt.close()
        tf.close()
        zstd_f.close()
        raw_f.close()

    V = len(words_sorted)
    if V > ID_MASK:
        raise ValueError(f"Vocab too large for 18-bit packing: {V}")

    # Free lookup dict before building arrays.
    bi_lookup.clear()

    # Collect raw p2/b2 values to build quantile codebooks.
    all_p2: list[float] = []
    all_b2: list[float] = []
    for id1 in range(V):
        bucket = final_bi_by_left.get(id1)
        if bucket:
            for _, p2, b2 in bucket:
                all_p2.append(p2)
                all_b2.append(b2)
    bi_prob_cb = build_quantile_codebook(all_p2, 128, include_zero=False)
    bi_bo_cb = build_quantile_codebook(all_b2, 128, include_zero=True)
    all_p2.clear()
    all_b2.clear()

    tri_prob_cb = build_quantile_codebook([t[4] for t in tri_heap], 256, include_zero=False)

    # Sort CSR bigram buckets by id2 ASC and record global bigram index for CSR trigrams.
    bigram_offsets = [0] * (V + 1)
    bigram_packed: list[int] = []
    bi_to_idx: dict[tuple[int, int], int] = {}
    for id1 in range(V):
        bigram_offsets[id1] = len(bigram_packed)
        bucket = final_bi_by_left.get(id1)
        if bucket:
            bucket.sort(key=lambda x: x[0])
            for id2, p2, b2 in bucket:
                bi_idx = len(bigram_packed)
                bi_to_idx[(id1, id2)] = bi_idx
                p2_q = quantize_cb(p2, bi_prob_cb)
                b2_q = quantize_cb(b2, bi_bo_cb)
                packed = (id2 & ID_MASK) | ((p2_q & 0x7F) << 18) | ((b2_q & 0x7F) << 25)
                bigram_packed.append(packed)
    bigram_offsets[V] = len(bigram_packed)
    B = len(bigram_packed)
    final_bi_by_left.clear()

    # Group trigrams by parent bigram index.
    tri_by_parent: dict[int, list[tuple[int, int]]] = defaultdict(list)
    for _, id1, id2, id3, p3 in tri_heap:
        parent_idx = bi_to_idx.get((id1, id2))
        if parent_idx is None:
            continue
        p3_q = quantize_cb(p3, tri_prob_cb)
        tri_by_parent[parent_idx].append((id3, p3_q))
    tri_heap.clear()
    bi_to_idx.clear()

    tri_parents = sorted(tri_by_parent.keys())
    P = len(tri_parents)
    tri_offsets = [0] * (P + 1)
    tri_packed: list[int] = []
    for i, parent_idx in enumerate(tri_parents):
        tri_offsets[i] = len(tri_packed)
        items = tri_by_parent[parent_idx]
        items.sort(key=lambda x: x[0])
        for id3, p3_q in items:
            tri_packed.append((id3 & ID_MASK) | ((p3_q & 0xFF) << 18))
    tri_offsets[P] = len(tri_packed)
    T = len(tri_packed)
    tri_by_parent.clear()
    print(f"finalized trigrams T={T:,} across P={P:,} parent bigrams (scanned {tri_seen:,})", flush=True)

    # Encode wordOffsets & wordBlob.
    word_offsets: list[int] = [0] * (V + 1)
    word_blob = bytearray()
    for i, w in enumerate(words_sorted):
        word_offsets[i] = len(word_blob)
        word_blob.extend(w.encode("utf-8"))
    word_offsets[V] = len(word_blob)

    # Assemble binary buffer with 4-byte alignment.
    out = bytearray(HEADER_SIZE)

    word_offsets_off = len(out)
    out.extend(struct.pack(f"<{V + 1}I", *word_offsets))

    word_blob_off = len(out)
    out.extend(word_blob)
    align_bytes(out, 4)

    uni_prob_off = len(out)
    out.extend(struct.pack(f"<{V}h", *(quantize_i16(p) for p in uni_prob)))
    align_bytes(out, 4)

    uni_bo_off = len(out)
    out.extend(struct.pack(f"<{V}h", *(quantize_i16(b) for b in uni_bo)))
    align_bytes(out, 4)

    bigram_offsets_off = len(out)
    out.extend(struct.pack(f"<{V + 1}I", *bigram_offsets))

    bigram_entries_off = len(out)
    if B > 0:
        out.extend(struct.pack(f"<{B}I", *bigram_packed))

    tri_parents_off = len(out)
    if P > 0:
        out.extend(struct.pack(f"<{P}I", *tri_parents))

    tri_offsets_off = len(out)
    out.extend(struct.pack(f"<{P + 1}I", *tri_offsets))

    tri_entries_off = len(out)
    if T > 0:
        out.extend(struct.pack(f"<{T}I", *tri_packed))

    codebooks_off = len(out)
    out.extend(struct.pack("<128f", *bi_prob_cb))
    out.extend(struct.pack("<128f", *bi_bo_cb))
    out.extend(struct.pack("<256f", *tri_prob_cb))

    struct.pack_into(
        "<4sIIIIIIIIIIIIIIIII",
        out,
        0,
        MAGIC,
        FORMAT_VERSION,
        V,
        B,
        T,
        P,
        word_offsets_off,
        word_blob_off,
        uni_prob_off,
        uni_bo_off,
        bigram_offsets_off,
        bigram_entries_off,
        tri_parents_off,
        tri_offsets_off,
        tri_entries_off,
        codebooks_off,
        0,
        0,
    )

    OUT.mkdir(parents=True, exist_ok=True)
    tmp = LM_OUT.with_suffix(".bin.tmp")
    tmp.write_bytes(out)
    tmp.replace(LM_OUT)
    size_mb = len(out) / 1024 / 1024
    print(f"lm.bin (MBLM v2) V={V:,} B={B:,} T={T:,} P={P:,} bytes={len(out):,} ({size_mb:.2f} MB)", flush=True)
    return LM_OUT


if __name__ == "__main__":
    build_lm()
