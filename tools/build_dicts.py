"""Build the calibrated on-device binary lexicon, n-gram table, and English list.

The Chinese tables are GPL-3.0 (iDvel/rime-ice). The English list is MIT
(Hermit Dave, FrequencyWords). Output is written into the app assets.
"""

from __future__ import annotations

import collections
import gzip
import math
import re
import struct
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "tools" / "cache"
OUT = ROOT / "app" / "src" / "main" / "assets" / "dict"
UA = "keyboard-lexicon-build"

RIME = {
    "8105.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/8105.dict.yaml",
    "base.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/base.dict.yaml",
    "ext.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/ext.dict.yaml",
    "tencent.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/tencent.dict.yaml",
}
ENGLISH = "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt"

# Single-letter syllables that are real pinyin initials-as-syllables.
SHORT_OK = {"a", "e", "o", "m", "n"}

# Binary lexicon format constants.
MAGIC = b"MBLX"
FORMAT_VERSION = 1
MAX_NSY = 16
NSY_OFFSETS_LEN = 18

HAN_RE = re.compile(r"^[\u4e00-\u9fff]+$")
NUMERAL_CHARS = set("〇一二三四五六七八九十百千万亿零两")
TENCENT_BLOCKED_SUFFIXES = (
    "公司", "医院", "小学", "中学", "街道", "制药",
    "镇", "村", "乡", "县", "章", "节",
)
TENCENT_MAX_ENTRIES = 50_000

# High-frequency everyday colloquial phrases with explicit conservative weights.
COLLOQUIAL_PHRASES: list[tuple[str, str, int]] = [
    ("怎么回事", "zen me hui shi", 140_000),
    ("等一下", "deng yi xia", 130_000),
    ("一会儿", "yi hui er", 120_000),
    ("好不好", "hao bu hao", 135_000),
    ("行不行", "xing bu xing", 110_000),
    ("是不是", "shi bu shi", 150_000),
    ("对不对", "dui bu dui", 120_000),
    ("有没有", "you mei you", 140_000),
    ("能不能", "neng bu neng", 130_000),
    ("要不要", "yao bu yao", 130_000),
    ("太好了", "tai hao le", 120_000),
    ("真不错", "zhen bu cuo", 85_000),
    ("早点睡", "zao dian shui", 65_000),
    ("在路上", "zai lu shang", 90_000),
    ("马上到", "ma shang dao", 80_000),
    ("发给你", "fa gei ni", 95_000),
    ("看一下", "kan yi xia", 130_000),
    ("帮我看下", "bang wo kan xia", 50_000),
    ("没问题呀", "mei wen ti ya", 45_000),
    ("辛苦啦", "xin ku la", 55_000),
    ("差不多", "cha bu duo", 125_000),
    ("没关系", "mei guan xi", 130_000),
    ("不好意思", "bu hao yi si", 140_000),
    ("慢一点", "man yi dian", 70_000),
    ("快一点", "kuai yi dian", 75_000),
    ("等会儿", "deng hui er", 70_000),
    ("过会儿", "guo hui er", 45_000),
    ("回来啦", "hui lai la", 40_000),
    ("睡了吗", "shui le ma", 45_000),
    ("吃了吗", "chi le ma", 50_000),
    ("在干嘛", "zai gan ma", 65_000),
    ("干嘛呢", "gan ma ne", 50_000),
    ("咋回事", "za hui shi", 40_000),
    ("搞定了", "gao ding le", 75_000),
    ("说不定", "shuo bu ding", 90_000),
    ("怪不得", "guai bu de", 70_000),
    ("算了吧", "suan le ba", 85_000),
    ("好吧", "hao ba", 110_000),
    ("行吧", "xing ba", 75_000),
    ("那好吧", "na hao ba", 55_000),
    ("先这样", "xian zhe yang", 60_000),
    ("就这样", "jiu zhe yang", 95_000),
    ("没法弄", "mei fa nong", 30_000),
    ("看情况", "kan qing kuang", 65_000),
    ("有道理", "you dao li", 85_000),
    ("真假的", "zhen jia de", 50_000),
    ("开玩笑", "kai wan xiao", 80_000),
    ("想多了", "xiang duo le", 50_000),
    ("别担心", "bie dan xin", 65_000),
    ("放心吧", "fang xin ba", 75_000),
    ("注意安全", "zhu yi an quan", 70_000),
    ("路上小心", "lu shang xiao xin", 55_000),
    ("早点休息", "zao dian xiu xi", 60_000),
    ("明天见", "ming tian jian", 70_000),
    ("回头聊", "hui tou liao", 40_000),
    ("一会儿见", "yi hui er jian", 40_000),
    ("下班了", "xia ban le", 55_000),
    ("吃饭了没", "chi fan le mei", 40_000),
    ("我先去了", "wo xian qu le", 35_000),
    ("等我一下", "deng wo yi xia", 65_000),
    ("帮个忙", "bang ge mang", 60_000),
    ("麻烦你了", "ma fan ni le", 65_000),
    ("太感谢了", "tai gan xie le", 60_000),
    ("收到了", "shou dao le", 85_000),
    ("知道了", "zhi dao le", 100_000),
    ("明白啦", "ming bai la", 40_000),
    ("明白了", "ming bai le", 80_000),
    ("还行吧", "hai xing ba", 45_000),
    ("差不多吧", "cha bu duo ba", 45_000),
    ("挺好的", "ting hao de", 75_000),
    ("还不错", "hai bu cuo", 80_000),
    ("不太行", "bu tai xing", 40_000),
    ("真麻烦", "zhen ma fan", 40_000),
    ("受不了", "shou bu liao", 75_000),
    ("有点累", "you dian lei", 55_000),
    ("有点冷", "you dian leng", 45_000),
    ("有点饿", "you dian e", 45_000),
    ("有点忙", "you dian mang", 55_000),
    ("不太清楚", "bu tai qing chu", 55_000),
    ("没看懂", "mei kan dong", 45_000),
    ("听不懂", "ting bu dong", 50_000),
    ("想不起来", "xiang bu qi lai", 55_000),
    ("来不及", "lai bu ji", 90_000),
    ("来得及", "lai de ji", 70_000),
    ("差不多了", "cha bu duo le", 60_000),
    ("差不多完", "cha bu duo wan", 30_000),
    ("你觉得呢", "ni jue de ne", 50_000),
    ("怎么样了", "zen me yang le", 55_000),
    ("什么时候", "shen me shi hou", 110_000),
    ("什么意思", "shen me yi si", 90_000),
    ("什么情况", "shen me qing kuang", 65_000),
    ("怎么弄", "zen me nong", 45_000),
    ("怎么办", "zen me ban", 110_000),
    ("在哪儿", "zai na er", 50_000),
    ("在哪里", "zai na li", 85_000),
    ("为什么呢", "wei shen me ne", 35_000),
    ("没听到", "mei ting dao", 50_000),
    ("没看到", "mei kan dao", 70_000),
    ("没想到", "mei xiang dao", 95_000),
    ("无所谓", "wu suo wei", 85_000),
    ("不客气", "bu ke qi", 85_000),
    ("没关系呀", "mei guan xi ya", 35_000),
    ("我也是", "wo ye shi", 75_000),
    ("我也是这么想的", "wo ye shi zhe me xiang de", 35_000),
]

# High-frequency single-character left contexts added to the n-gram table.
SINGLE_NGRAM_LEFTS = set(
    "我你他她它在再的地得不没很有是要会能想去来看说做吃打开给把被和跟对从到太真都也就才还又只先刚快慢好大小多少一两三几这那"
)


def download(url: str, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists() and dest.stat().st_size > 0:
        print(f"cached {dest.name} ({dest.stat().st_size})", flush=True)
        return
    print(f"get {url}", flush=True)
    temporary = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=180) as response, temporary.open("wb") as handle:
        while True:
            chunk = response.read(1024 * 256)
            if not chunk:
                break
            handle.write(chunk)
    temporary.replace(dest)
    print(f"saved {dest.name} ({dest.stat().st_size})", flush=True)


def normalize_pinyin(raw: str) -> str | None:
    text = (
        raw.strip()
        .lower()
        .replace("ü", "v")
        .replace("u:", "v")
        .replace("，", " ")
    )
    parts: list[str] = []
    for token in text.split():
        syllable = "".join(ch for ch in token if ch.isascii() and ch.isalpha())
        if not syllable or len(syllable) > 6:
            return None
        if not all("a" <= ch <= "z" for ch in syllable):
            return None
        if len(syllable) == 1 and syllable not in SHORT_OK:
            return None
        parts.append(syllable)
    if not parts:
        return None
    return " ".join(parts)


def calibrate_single_freq(freq: int) -> int:
    if freq > 2_000_000:
        return int(2_000_000 + 800_000 * math.log1p((freq - 2_000_000) / 800_000))
    return max(1, freq)


def calibrate_word_freq(freq: int) -> int:
    # Known upstream placeholder/test weight (e.g. 三国群英传 12345678).
    if freq == 12_345_678:
        return 50_000
    f = float(max(1, freq))
    if 500_000.0 <= f <= 515_000.0:
        delta = f - 500_000.0
        if delta > 500.0:
            f = 500_000.0 + 500.0 + ((delta - 500.0) ** 1.15) * 28.0
    if f > 1_200_000.0:
        f = 1_200_000.0 + 350_000.0 * math.log1p((f - 1_200_000.0) / 350_000.0)
    return max(1, int(f))


def iter_rime(path: Path):
    started = False
    saw_header = False
    with path.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            stripped = line.strip()
            if not started:
                if stripped == "---":
                    saw_header = True
                    continue
                if stripped == "..." and saw_header:
                    started = True
                continue
            if not stripped or stripped.startswith("#"):
                continue
            cols = line.rstrip("\n").split("\t")
            if len(cols) < 2:
                continue
            word = cols[0].strip()
            if not word or word.startswith("#"):
                continue
            if not any(ord(ch) > 127 for ch in word):
                continue
            if len(word) > 16:
                continue
            syllables = normalize_pinyin(cols[1])
            if syllables is None:
                continue
            freq = 1
            if len(cols) >= 3:
                token = cols[2].strip().split()[0] if cols[2].strip() else ""
                try:
                    freq = int(float(token))
                except ValueError:
                    freq = 1
            if freq < 1:
                freq = 1
            if freq > 1_000_000_000:
                freq = 1_000_000_000
            yield word, syllables, freq


def iter_tencent(path: Path):
    started = False
    saw_header = False
    with path.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            stripped = line.strip()
            if not started:
                if stripped == "---":
                    saw_header = True
                    continue
                if stripped == "..." and saw_header:
                    started = True
                continue
            if not stripped or stripped.startswith("#"):
                continue
            cols = line.rstrip("\n").split("\t")
            if len(cols) < 1:
                continue
            word = cols[0].strip()
            if word:
                yield word


def keep_entry(name: str, word: str, freq: int) -> bool:
    # Names and newer terms in 雾凇 often sit at weight 100–1999.
    if name == "8105.dict.yaml":
        return True
    if name == "base.dict.yaml":
        return len(word) == 1 or freq >= 100
    if name == "ext.dict.yaml":
        return 2 <= len(word) <= 6 and freq >= 100
    return False


def build_unambiguous_char_pinyin(single_readings: dict[str, dict[str, int]]) -> tuple[dict[str, str], dict[str, int]]:
    unambiguous: dict[str, str] = {}
    char_freq: dict[str, int] = {}
    for ch, readings in single_readings.items():
        if not readings:
            continue
        total = sum(readings.values())
        best_syl, best_f = max(readings.items(), key=lambda kv: (kv[1], kv[0]))
        char_freq[ch] = best_f
        if total > 0 and best_f >= 0.90 * total:
            unambiguous[ch] = best_syl
    return unambiguous, char_freq


def collect_tencent_entries(
    existing_words: set[str],
    unambiguous_pinyin: dict[str, str],
    char_freq: dict[str, int],
) -> list[tuple[str, str, int]]:
    path = CACHE / "tencent.dict.yaml"
    if not path.exists():
        print("tencent.dict.yaml not cached, skipping", flush=True)
        return []
    candidates: list[tuple[int, int, str, str]] = []
    seen: set[str] = set()
    for word in iter_tencent(path):
        wlen = len(word)
        if not (3 <= wlen <= 5):
            continue
        if word in existing_words or word in seen:
            continue
        if "〇" in word or not HAN_RE.match(word):
            continue
        if all(ch in NUMERAL_CHARS for ch in word):
            continue
        if any(word.endswith(sfx) for sfx in TENCENT_BLOCKED_SUFFIXES):
            continue
        syls: list[str] = []
        min_cf = 1_000_000_000
        sum_cf = 0
        ok = True
        for ch in word:
            syl = unambiguous_pinyin.get(ch)
            cf = char_freq.get(ch, 0)
            if syl is None or cf < 5_000:
                ok = False
                break
            syls.append(syl)
            if cf < min_cf:
                min_cf = cf
            sum_cf += cf
        if not ok:
            continue
        seen.add(word)
        avg_cf = sum_cf // wlen
        # Favor common everyday character combinations while keeping length diversity.
        rank_score = min_cf * 2 + avg_cf
        if wlen == 3:
            rank_score = int(rank_score * 1.15)
        elif wlen == 4:
            rank_score = int(rank_score * 1.05)
        candidates.append((rank_score, avg_cf, word, " ".join(syls)))

    candidates.sort(key=lambda item: (-item[0], -item[1], item[2]))
    chosen = candidates[:TENCENT_MAX_ENTRIES]
    if not chosen:
        return []
    total = len(chosen)
    out: list[tuple[str, str, int]] = []
    for idx, (_, _, word, spelling) in enumerate(chosen):
        # Conservative frequency band 250..1200 so base high-freq entries always win.
        t = 1.0 - (idx / max(total - 1, 1))
        freq = int(250 + 950 * (t ** 2.0))
        out.append((word, spelling, freq))
    print(f"tencent: scored {len(candidates)}, kept {len(out)}", flush=True)
    return out


def collect_chinese_rows() -> tuple[dict[tuple[str, str], int], set[str]]:
    rows: dict[tuple[str, str], int] = {}
    syllables: set[str] = set(SHORT_OK)
    single_readings: dict[str, dict[str, int]] = collections.defaultdict(dict)

    for name in ("8105.dict.yaml", "base.dict.yaml", "ext.dict.yaml"):
        path = CACHE / name
        seen = 0
        kept = 0
        for word, spelling, raw_freq in iter_rime(path):
            seen += 1
            if name == "8105.dict.yaml" and len(word) == 1:
                prev_r = single_readings[word].get(spelling, 0)
                if raw_freq > prev_r:
                    single_readings[word][spelling] = raw_freq
            if not keep_entry(name, word, raw_freq):
                continue
            nsy = spelling.count(" ") + 1
            if nsy > MAX_NSY:
                continue
            if nsy == 1 or len(word) == 1:
                freq = calibrate_single_freq(raw_freq)
            else:
                freq = calibrate_word_freq(raw_freq)
            key = (word, spelling)
            previous = rows.get(key, 0)
            if freq > previous:
                rows[key] = freq
            kept += 1
            for part in spelling.split(" "):
                syllables.add(part)
        print(f"{name}: read {seen}, kept {kept}, unique {len(rows)}", flush=True)

    # Supplement with unambiguous modern vocabulary from tencent.dict.yaml.
    existing_words = {w for (w, _) in rows}
    unambiguous_pinyin, char_freq = build_unambiguous_char_pinyin(single_readings)
    tencent_rows = collect_tencent_entries(existing_words, unambiguous_pinyin, char_freq)
    for word, spelling, freq in tencent_rows:
        key = (word, spelling)
        if key not in rows:
            rows[key] = freq
            for part in spelling.split(" "):
                syllables.add(part)

    # Add curated high-frequency everyday colloquial phrases.
    added_colloquial = 0
    for word, spelling, freq in COLLOQUIAL_PHRASES:
        norm = normalize_pinyin(spelling)
        if norm is None or norm.count(" ") + 1 > MAX_NSY:
            continue
        key = (word, norm)
        prev = rows.get(key, 0)
        if freq > prev:
            rows[key] = freq
            added_colloquial += 1
        for part in norm.split(" "):
            syllables.add(part)
    print(f"colloquial phrases updated: {added_colloquial}, total unique={len(rows)}", flush=True)
    return rows, syllables


def build_binary_lexicon(rows: dict[tuple[str, str], int], syllables: set[str]) -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    sorted_syls = sorted(syllables)
    if len(sorted_syls) > 65535:
        raise ValueError(f"Too many syllables for u16: {len(sorted_syls)}")
    syl_to_id = {s: i for i, s in enumerate(sorted_syls)}

    # Prepare entry records.
    entries: list[tuple[int, str, bytes, str, str, list[int]]] = []
    for (word, spelling), freq in rows.items():
        text_bytes = word.encode("utf-8")
        if len(text_bytes) > 255:
            continue
        parts = spelling.split(" ")
        nsy = len(parts)
        if nsy < 1 or nsy > MAX_NSY:
            continue
        syl_ids = [syl_to_id[p] for p in parts]
        letters = "".join(parts)
        initials = "".join(p[0] for p in parts)
        entries.append((nsy, spelling, text_bytes, letters, initials, syl_ids, freq))  # type: ignore[arg-type]

    # Sort primary table by (nsy ASC, syllables ASCII ASC, freq DESC, text UTF-8 bytes ASC).
    entries.sort(key=lambda e: (e[0], e[1], -e[6], e[2]))  # type: ignore[index]
    count = len(entries)

    nsy_offsets = [0] * NSY_OFFSETS_LEN
    cur_nsy = 0
    for idx, e in enumerate(entries):
        nsy = e[0]
        while cur_nsy < nsy:
            cur_nsy += 1
            nsy_offsets[cur_nsy] = idx
    while cur_nsy < NSY_OFFSETS_LEN - 1:
        cur_nsy += 1
        nsy_offsets[cur_nsy] = count

    # Build secondary indexes as entryId arrays.
    idx_letters = sorted(range(count), key=lambda i: (entries[i][3], -entries[i][6], entries[i][2]))  # type: ignore[index]
    idx_initials = sorted(range(count), key=lambda i: (entries[i][4], -entries[i][6], entries[i][2]))  # type: ignore[index]
    idx_text = sorted(range(count), key=lambda i: (entries[i][2], -entries[i][6]))  # type: ignore[index]

    # Encode recordBlob and recordOffsets.
    blob = bytearray()
    record_offsets: list[int] = []
    freqs: list[int] = []
    for e in entries:
        record_offsets.append(len(blob))
        text_bytes = e[2]
        syl_ids = e[5]
        freqs.append(min(max(e[6], 1), 0x7FFF_FFFF))  # type: ignore[index]
        blob.append(len(text_bytes))
        blob.extend(text_bytes)
        blob.append(len(syl_ids))
        for sid in syl_ids:
            blob.extend(struct.pack("<H", sid))

    # Encode syllable table padded to 4-byte boundary.
    syl_table = bytearray()
    for s in sorted_syls:
        sb = s.encode("ascii")
        if len(sb) > 255:
            raise ValueError(f"Syllable too long: {s}")
        syl_table.append(len(sb))
        syl_table.extend(sb)
    while len(syl_table) % 4 != 0:
        syl_table.append(0)

    out_path = OUT / "lexicon.bin"
    tmp_path = OUT / "lexicon.bin.tmp"
    with tmp_path.open("wb") as f:
        # Header: magic(4) + version(4) + entryCount(4) + syllableCount(4) + nsyOffsets[18](72) = 88 bytes.
        f.write(MAGIC)
        f.write(struct.pack("<III", FORMAT_VERSION, count, len(sorted_syls)))
        f.write(struct.pack(f"<{NSY_OFFSETS_LEN}I", *nsy_offsets))
        f.write(syl_table)
        f.write(struct.pack(f"<{count}i", *freqs))
        f.write(struct.pack(f"<{count}I", *record_offsets))
        f.write(struct.pack(f"<{count}I", *idx_letters))
        f.write(struct.pack(f"<{count}I", *idx_initials))
        f.write(struct.pack(f"<{count}I", *idx_text))
        f.write(blob)
    tmp_path.replace(out_path)

    syl_path = OUT / "syllables.txt"
    syl_path.write_text("\n".join(sorted_syls) + "\n", encoding="utf-8")
    size = out_path.stat().st_size
    print(f"lexicon.bin entries={count} syllables={len(sorted_syls)} bytes={size} ({size / 1024 / 1024:.2f} MB)", flush=True)
    if size > 32 * 1024 * 1024:
        print(f"WARNING: lexicon.bin exceeds 32 MB target ({size / 1024 / 1024:.2f} MB)", flush=True)


def build_ngrams(rows: dict[tuple[str, str], int]) -> None:
    """Mine local word-pair statistics from multi-word dictionary phrases,
    including high-frequency single-character left contexts.
    """
    word_freq: dict[str, int] = {}
    for (text, _), freq in rows.items():
        if len(text) <= 8 and freq > word_freq.get(text, 0):
            word_freq[text] = freq
    total = sum(min(f, 5_000_000) for f in word_freq.values())
    log_z = math.log(max(total, 1))
    pair_weight: dict[tuple[str, str], float] = collections.defaultdict(float)

    for (text, spelling), freq in rows.items():
        length = len(text)
        nsy = spelling.count(" ") + 1
        if length < 2 or length > 10 or nsy < 2 or nsy > 7:
            continue
        if length == 2:
            # Only mine 2-char entries when the leading character is a target single-char context.
            a, b = text[0], text[1]
            if a in SINGLE_NGRAM_LEFTS and freq >= 500:
                pair_weight[(a, b)] += math.log1p(freq)
            continue
        dp_score = [float("-inf")] * (length + 1)
        dp_tokens: list[list[str] | None] = [None] * (length + 1)
        dp_score[0] = 0.0
        dp_tokens[0] = []
        for i in range(length):
            if dp_tokens[i] is None:
                continue
            for j in range(i + 1, min(length, i + 8) + 1):
                word = text[i:j]
                f = word_freq.get(word)
                if f is None or (i == 0 and j == length):
                    continue
                score = dp_score[i] + math.log(max(f, 1)) - log_z
                if score > dp_score[j]:
                    dp_score[j] = score
                    dp_tokens[j] = dp_tokens[i] + [word]  # type: ignore[operator]
        tokens = dp_tokens[length]
        if not tokens or len(tokens) < 2:
            continue
        weight = math.log1p(freq)
        for a, b in zip(tokens, tokens[1:]):
            if (len(a) == 1 and a in SINGLE_NGRAM_LEFTS) or (2 <= len(a) <= 4):
                if 1 <= len(b) <= 4:
                    pair_weight[(a, b)] += weight

    def is_numeral(text: str) -> bool:
        return all(ch in NUMERAL_CHARS for ch in text)

    by_left: dict[str, list[tuple[float, str]]] = collections.defaultdict(list)
    for (a, b), weight in pair_weight.items():
        if not ((len(a) == 1 and a in SINGLE_NGRAM_LEFTS) or (2 <= len(a) <= 4)):
            continue
        if not (1 <= len(b) <= 4):
            continue
        if weight < 6.0:
            continue
        if is_numeral(a) and is_numeral(b):
            continue
        if all("0" <= ch <= "9" for ch in a + b):
            continue
        by_left[a].append((weight, b))

    records: list[tuple[str, str, float]] = []
    for a, items in by_left.items():
        items.sort(key=lambda item: (-item[0], item[1]))
        limit = 16 if len(a) == 1 else 8
        for weight, b in items[:limit]:
            records.append((a, b, weight))
    records.sort(key=lambda rec: (rec[0], -rec[2], rec[1]))

    payload = "".join(f"{a}\t{b}\t{weight:.2f}\n" for a, b, weight in records)
    dest = OUT / "ngrams.tsv.gz"
    dest.write_bytes(gzip.compress(payload.encode("utf-8"), compresslevel=9, mtime=0))
    print(f"ngram pairs={len(records)} lefts={len(by_left)} bytes={dest.stat().st_size} ({dest.stat().st_size / 1024:.1f} KB)", flush=True)


def build_english() -> None:
    path = CACHE / "en_50k.txt"
    lines: list[str] = []
    with path.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            bits = line.split()
            if len(bits) < 2:
                continue
            word = bits[0].strip().lower()
            if not word or len(word) > 32:
                continue
            if not all(("a" <= ch <= "z") or ch == "'" for ch in word):
                continue
            if word.startswith("'") or word.endswith("'"):
                continue
            try:
                freq = int(float(bits[1]))
            except ValueError:
                continue
            if freq > 1_000_000_000:
                freq = 1_000_000_000
            lines.append(f"{word}\t{freq}\n")
    dest = OUT / "english.tsv.gz"
    with gzip.open(dest, "wt", encoding="utf-8", newline="\n") as handle:
        handle.writelines(lines)
    print(f"english rows={len(lines)} bytes={dest.stat().st_size}", flush=True)


def write_sources() -> None:
    text = """Chinese lexicon (lexicon.bin)
Compact read-only binary format (MBLX v1) with memory-mapped zero-copy lookup.
Derived from 雾凇拼音 cn_dicts:
- 8105.dict.yaml: all single characters with gentle log compression above 2M.
- base.dict.yaml: entries with weight >= 100 (or single chars), with the 500k–515k
  flat platform expanded above 500.5k and soft log damping above 1.2M (dummy weight 12345678 capped to 50k).
- ext.dict.yaml: 2–6 character entries with weight >= 100.
- tencent.dict.yaml: up to 50,000 filtered 3–5 character entries auto-annotated from
  unambiguous (>=90%) single-character readings, with conservative weights 250–1,200.
- Curated high-frequency everyday colloquial phrases.
Upstream: https://github.com/iDvel/rime-ice
License: GPL-3.0-only

Chinese language model (lm.bin)
Compact read-only binary format (MBLM v1) with memory-mapped zero-copy 1/2/3-gram lookup.
Pruned by information gain and quantized (int16 log10*1000) from fcitx/libime lm_sc.arpa-20260629.
Upstream: https://download.fcitx-im.org/data/lm_sc.arpa-20260629.tar.zst
License: LGPL-2.1-or-later

English lexicon
Derived from FrequencyWords content/2018/en/en_50k.txt
Upstream: https://github.com/hermitdave/FrequencyWords
License: MIT
"""
    (OUT / "SOURCES.txt").write_text(text, encoding="utf-8")


def main() -> None:
    CACHE.mkdir(parents=True, exist_ok=True)
    for name, url in RIME.items():
        download(url, CACHE / name)
    download(ENGLISH, CACHE / "en_50k.txt")
    rows, syllables = collect_chinese_rows()
    build_binary_lexicon(rows, syllables)
    build_ngrams(rows)
    build_english()
    write_sources()
    try:
        from build_lm import build_lm
        build_lm()
    except Exception as exc:
        print(f"build_lm skipped or failed: {exc}", flush=True)


if __name__ == "__main__":
    main()
