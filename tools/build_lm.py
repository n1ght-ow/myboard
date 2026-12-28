"""Build the compact on-device binary language model (lm.bin, format MBLM v1)
from fcitx/libime's real-corpus Simplified Chinese ARPA model (lm_sc.arpa).

License: lm_sc.arpa is distributed under LGPL-2.1-or-later (compatible with GPL-3.0).
Requires Python 3.14+ stdlib (compression.zstd).
"""

from __future__ import annotations

import heapq
import io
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
FORMAT_VERSION = 1
HEADER_SIZE = 56

MAX_VOCAB = 120_000
MAX_BIGRAMS = 280_000
MAX_BIGRAMS_PER_LEFT = 48
MAX_TRIGRAMS = 50_000
QUANT_SCALE = 1000.0
Q_MIN = -32767
Q_MAX = 32767

HAN_RE = re.compile(r"^[\u4e00-\u9fff]{1,8}$")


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
    print(f"lexicon pure-CJK vocab (1-8 chars): {len(vocab)}", flush=True)
    return vocab


def quantize(val: float) -> int:
    q = round(val * QUANT_SCALE)
    if q < Q_MIN:
        return Q_MIN
    if q > Q_MAX:
        return Q_MAX
    return int(q)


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

    # Pass 1: Read 1-grams and select top vocab aligned with lexicon.bin.
    # Single pass streaming through ARPA keeps memory bounded and fast!
    uni_candidates: list[tuple[float, str, float]] = []
    # We'll keep top bigrams and trigrams during the same single streaming pass.
    word_to_id: dict[str, int] = {}
    uni_prob: list[float] = []
    uni_bo: list[float] = []
    words_sorted: list[str] = []

    bi_heap_by_left: dict[int, list[tuple[float, int, float, float]]] = {}
    bi_global_count = 0
    bi_min_scores: list[tuple[float, int, int]] = []  # min-heap not needed; collect then prune

    # Stream ARPA once.
    raw_f, zstd_f, tf, txt = open_arpa_stream(archive_path)
    section = 0
    bi_seen = 0
    tri_seen = 0
    # Store candidate bigrams as compact tuples after 1-grams are finalized:
    # We finalize word_to_id immediately when entering \2-grams:!
    bi_kept_per_left: dict[int, list[tuple[float, int, float, float]]] = defaultdict(list)
    bi_global_heap: list[tuple[float, int, int, float, float]] = []
    bi_lookup: dict[tuple[int, int], float] = {}
    tri_heap: list[tuple[float, int, int, int, float]] = []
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
                    # Finalize vocabulary sorted by utf-8 bytes!
                    uni_candidates.sort(key=lambda x: -x[0])
                    chosen = uni_candidates[:MAX_VOCAB]
                    uni_candidates.clear()
                    chosen.sort(key=lambda x: x[1].encode("utf-8"))
                    words_sorted = [w for _, w, _ in chosen]
                    uni_prob = [p for p, _, _ in chosen]
                    uni_bo = [b for _, _, b in chosen]
                    word_to_id = {w: i for i, w in enumerate(words_sorted)}
                    chosen.clear()
                    print(f"finalized vocab V={len(words_sorted)}", flush=True)
                    print("parsing 2-grams...", flush=True)
                elif s == "\\3-grams:":
                    section = 3
                    # Finalize global top MAX_BIGRAMS with per-left cap.
                    final_bi_by_left: dict[int, list[tuple[int, float, float]]] = defaultdict(list)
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
                        bi_lookup[(id1, id2)] = b2
                    selected_bi_count = len(bi_lookup)
                    selected_bi.clear()
                    print(f"finalized bigrams B={selected_bi_count} (scanned {bi_seen})", flush=True)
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
                # Information-gain weighted score: strongly favors surprising collocations.
                backoff_est = uni_bo[id1] + uni_prob[id2]
                gain = abs(p2 - backoff_est)
                if gain < 0.08:
                    continue
                score = uni_prob[id1] + p2 + math.log10(max(gain, 0.02))
                bucket = bi_kept_per_left[id1]
                if len(bucket) < MAX_BIGRAMS_PER_LEFT:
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
                b2 = bi_lookup.get((id1, id2))
                if b2 is None:
                    continue
                id3 = word_to_id.get(triple[2])
                if id3 is None:
                    continue
                p3 = float(parts[0])
                # Skip tiny/weak trigrams early.
                joint_est = uni_prob[id1] + p3
                if joint_est < -9.5:
                    continue
                score = joint_est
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
    if V >= (1 << 20):
        raise ValueError(f"Vocab too large for 20-bit trigram key packing: {V}")

    # Sort CSR bigram buckets by id2 ASC.
    bigram_offsets = [0] * (V + 1)
    bigram_entries_bytes = bytearray()
    for id1 in range(V):
        bigram_offsets[id1] = len(bigram_entries_bytes) // 8
        bucket = final_bi_by_left.get(id1)
        if bucket:
            bucket.sort(key=lambda x: x[0])
            for id2, p2, b2 in bucket:
                bigram_entries_bytes.extend(struct.pack("<ihh", id2, quantize(p2), quantize(b2)))
    bigram_offsets[V] = len(bigram_entries_bytes) // 8
    B = bigram_offsets[V]

    # Sort trigrams by exact 64-bit packed key.
    tri_records: list[tuple[int, int]] = []
    for _, id1, id2, id3, p3 in tri_heap:
        key = (id1 << 40) | (id2 << 20) | id3
        tri_records.append((key, quantize(p3)))
    tri_heap.clear()
    tri_records.sort(key=lambda x: x[0])
    T = len(tri_records)
    print(f"finalized trigrams T={T} (scanned {tri_seen})", flush=True)

    # Encode wordOffsets & wordBlob.
    word_offsets: list[int] = [0] * (V + 1)
    word_blob = bytearray()
    for i, w in enumerate(words_sorted):
        word_offsets[i] = len(word_blob)
        word_blob.extend(w.encode("utf-8"))
    word_offsets[V] = len(word_blob)

    # Assemble binary buffer with proper alignment.
    out = bytearray(HEADER_SIZE)

    word_offsets_off = len(out)
    out.extend(struct.pack(f"<{V + 1}I", *word_offsets))

    word_blob_off = len(out)
    out.extend(word_blob)
    align_bytes(out, 4)

    uni_prob_off = len(out)
    out.extend(struct.pack(f"<{V}h", *(quantize(p) for p in uni_prob)))
    align_bytes(out, 4)

    uni_bo_off = len(out)
    out.extend(struct.pack(f"<{V}h", *(quantize(b) for b in uni_bo)))
    align_bytes(out, 4)

    bigram_offsets_off = len(out)
    out.extend(struct.pack(f"<{V + 1}I", *bigram_offsets))

    bigram_entries_off = len(out)
    out.extend(bigram_entries_bytes)
    align_bytes(out, 8)

    tri_keys_off = len(out)
    if T > 0:
        out.extend(struct.pack(f"<{T}q", *(k for k, _ in tri_records)))

    tri_probs_off = len(out)
    if T > 0:
        out.extend(struct.pack(f"<{T}h", *(pq for _, pq in tri_records)))
    align_bytes(out, 4)

    # Patch header.
    struct.pack_into(
        "<4sIIIIIIIIIIIII",
        out,
        0,
        MAGIC,
        FORMAT_VERSION,
        V,
        B,
        T,
        word_offsets_off,
        word_blob_off,
        uni_prob_off,
        uni_bo_off,
        bigram_offsets_off,
        bigram_entries_off,
        tri_keys_off,
        tri_probs_off,
        0,
    )

    OUT.mkdir(parents=True, exist_ok=True)
    tmp = LM_OUT.with_suffix(".bin.tmp")
    tmp.write_bytes(out)
    tmp.replace(LM_OUT)
    size_mb = len(out) / 1024 / 1024
    print(f"lm.bin V={V} B={B} T={T} bytes={len(out)} ({size_mb:.2f} MB)", flush=True)
    return LM_OUT


if __name__ == "__main__":
    build_lm()
