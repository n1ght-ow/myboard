import math
import os
import random
import struct
import wave

SAMPLE_RATE = 44100
OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app", "src", "main", "res", "raw")


def write_wav(name: str, samples: list[float]) -> None:
    os.makedirs(OUT_DIR, exist_ok=True)
    peak = max(abs(s) for s in samples) or 1.0
    scale = min(1.0, 0.88 / peak)
    path = os.path.join(OUT_DIR, name)
    with wave.open(path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        data = bytearray()
        for s in samples:
            v = int(max(-1.0, min(1.0, s * scale)) * 32767)
            data.extend(struct.pack("<h", v))
        wf.writeframes(data)


def one_pole_lp(samples: list[float], cutoff_hz: float) -> list[float]:
    rc = 1.0 / (2.0 * math.pi * cutoff_hz)
    dt = 1.0 / SAMPLE_RATE
    alpha = dt / (rc + dt)
    out = []
    y = 0.0
    for x in samples:
        y += alpha * (x - y)
        out.append(y)
    return out


def one_pole_hp(samples: list[float], cutoff_hz: float) -> list[float]:
    lp = one_pole_lp(samples, cutoff_hz)
    return [x - y for x, y in zip(samples, lp)]


def make_crisp(freq: float, dur_ms: float, noise_amt: float, seed: int) -> list[float]:
    rng = random.Random(seed)
    n = int(SAMPLE_RATE * dur_ms / 1000.0)
    raw_noise = [rng.uniform(-1.0, 1.0) for _ in range(n)]
    filt_noise = one_pole_hp(one_pole_lp(raw_noise, freq * 1.9), freq * 0.45)
    out = []
    for i in range(n):
        t = i / SAMPLE_RATE
        attack = min(1.0, t / 0.0008)
        body_env = math.exp(-t * 210.0)
        click_env = math.exp(-t * 680.0)
        pitch = freq * (1.0 + 0.55 * math.exp(-t * 420.0))
        body = math.sin(2.0 * math.pi * pitch * t) * body_env
        click = filt_noise[i] * click_env * noise_amt
        out.append(attack * (body * 0.72 + click))
    return out


def make_mech(body_freq: float, click_freq: float, dur_ms: float, seed: int) -> list[float]:
    rng = random.Random(seed)
    n = int(SAMPLE_RATE * dur_ms / 1000.0)
    raw_noise = [rng.uniform(-1.0, 1.0) for _ in range(n)]
    snap_noise = one_pole_hp(one_pole_lp(raw_noise, click_freq * 1.4), click_freq * 0.55)
    thock_noise = one_pole_lp(raw_noise, body_freq * 2.2)
    out = []
    for i in range(n):
        t = i / SAMPLE_RATE
        attack = min(1.0, t / 0.0005)
        snap = (
            math.sin(2.0 * math.pi * click_freq * t) * 0.55 + snap_noise[i] * 0.9
        ) * math.exp(-t * 950.0)
        bottom_t = t - 0.0045
        if bottom_t > 0.0:
            b_att = min(1.0, bottom_t / 0.0012)
            p = body_freq * (1.0 + 0.35 * math.exp(-bottom_t * 280.0))
            thock = b_att * (
                math.sin(2.0 * math.pi * p * bottom_t) * 0.65 + thock_noise[i] * 0.45
            ) * math.exp(-bottom_t * 145.0)
        else:
            thock = 0.0
        out.append(attack * (snap * 0.85 + thock * 0.95))
    return out


def make_topre(body_freq: float, dur_ms: float, seed: int) -> list[float]:
    rng = random.Random(seed)
    n = int(SAMPLE_RATE * dur_ms / 1000.0)
    raw_noise = [rng.uniform(-1.0, 1.0) for _ in range(n)]
    soft_noise = one_pole_lp(raw_noise, body_freq * 2.4)
    out = []
    for i in range(n):
        t = i / SAMPLE_RATE
        attack = min(1.0, t / 0.0018)
        p = body_freq * (1.0 + 0.28 * math.exp(-t * 220.0))
        dome = math.sin(2.0 * math.pi * p * t) * math.exp(-t * 130.0)
        sub = math.sin(2.0 * math.pi * (body_freq * 0.52) * t) * math.exp(-t * 115.0) * 0.35
        hush = soft_noise[i] * math.exp(-t * 320.0) * 0.42
        out.append(attack * (dome * 0.82 + sub + hush))
    return out


def main() -> None:
    write_wav("key_crisp_std.wav", make_crisp(1150.0, 24.0, 0.55, 1))
    write_wav("key_crisp_space.wav", make_crisp(760.0, 32.0, 0.45, 2))
    write_wav("key_crisp_del.wav", make_crisp(940.0, 26.0, 0.65, 3))
    write_wav("key_crisp_action.wav", make_crisp(1320.0, 28.0, 0.50, 4))

    write_wav("key_mech_std.wav", make_mech(420.0, 2850.0, 38.0, 11))
    write_wav("key_mech_space.wav", make_mech(275.0, 2200.0, 45.0, 12))
    write_wav("key_mech_del.wav", make_mech(355.0, 2600.0, 40.0, 13))
    write_wav("key_mech_action.wav", make_mech(315.0, 2450.0, 42.0, 14))

    write_wav("key_topre_std.wav", make_topre(330.0, 36.0, 21))
    write_wav("key_topre_space.wav", make_topre(220.0, 44.0, 22))
    write_wav("key_topre_del.wav", make_topre(280.0, 38.0, 23))
    write_wav("key_topre_action.wav", make_topre(260.0, 40.0, 24))
    print(f"Generated 12 wav files in {OUT_DIR}")


if __name__ == "__main__":
    main()
