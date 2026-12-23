"""Renders the three Tether music variations from the shared score in theme_data.py.

  menu   - calm: 88 BPM, soft 50% pulse chords, triangle lead, gentle hats, no kick or snare
  climb  - the main theme, 112 BPM
  danger - same tempo and length as climb so the two play in sync and crossfade:
           four-on-the-floor kick, every hat accented, doubled bass, brighter chords

Each loop is mastered to a measured loudness (EBU R128) with peaks kept below -1 dBFS.
The climb theme sits at -16 LUFS, a little under the -14 LUFS that streaming services
play commercial tracks at."""
import numpy as np, wave, subprocess, re, sys
from theme_data import hz, m, CHORDS, MEL

SR = 44100
TARGET = {"menu": -19.0, "climb": -16.0, "danger": -15.5}


def render(variant):
    bpm = 88 if variant == "menu" else 112
    STEP = 60 / bpm / 4
    BAR, BARS = 16, 16
    LEN = int(round(STEP * BAR * BARS * SR))
    out = np.zeros(LEN + SR * 2)
    rng = np.random.default_rng(7)
    NOISE = rng.choice([-1.0, 1.0], SR)

    def add(sig, t0):
        i = int(round(t0 * SR)); out[i:i + len(sig)] += sig

    def env(n, a=0.003, d=0.06, s=0.65, r=0.03, hold=None):
        t = np.arange(n) / SR; hold = hold if hold is not None else n / SR - r
        e = np.where(t < a, t / a, s + (1 - s) * np.exp(-(t - a) / d))
        return e * (1 - np.clip((t - hold) / r, 0, 1))

    def pulse(freq, n, duty, vib=0.0, vib_delay=0.15):
        t = np.arange(n) / SR
        f = freq * (1 + vib * np.sin(2 * np.pi * 5.5 * t) * np.clip((t - vib_delay) / 0.2, 0, 1))
        return np.where((np.cumsum(f) / SR % 1) < duty, 1.0, -1.0)

    def tri4(freq, n):
        ph = (np.arange(n) * freq / SR) % 1
        return np.round((2 - 4 * np.abs(ph - 0.5)) * 7.5) / 7.5 - 1

    def noise(n, rate=1.0):
        return NOISE[(np.arange(n) * rate).astype(int) % SR]

    at = lambda b, st: (b * BAR + st) * STEP

    def lead(b, st, ln, note):
        dur = ln * STEP; n = int((dur + 0.06) * SR)
        if variant == "menu":   # soft triangle lead, an octave down, longer release
            s = tri4(hz(m(note) - 12), n) * env(n, a=0.01, d=0.3, s=0.8, r=0.06, hold=dur)
            add(s * 0.20, at(b, st)); add(s * 0.06, at(b, st) + STEP * 3)
        else:
            s = pulse(hz(m(note)), n, 0.25, vib=0.006 if ln >= 2 else 0) * env(n, d=0.12, s=0.7, r=0.04, hold=dur)
            add(s * 0.17, at(b, st)); add(s * 0.05, at(b, st) + STEP * 3)

    def chord(b, st, ln, notes, gain=0.075, duty=0.125, arp=60, oct_=0):
        dur = ln * STEP; n = int((dur + 0.05) * SR); t = np.arange(n) / SR
        which = (t * arp).astype(int) % len(notes)
        freqs = np.array([hz(m(x) + oct_) for x in notes])[which]
        s = np.where((np.cumsum(freqs) / SR % 1) < duty, 1.0, -1.0)
        s *= env(n, a=0.004 if variant != "menu" else 0.03, d=0.08 if variant != "menu" else 0.5, s=0.55, r=0.05, hold=dur)
        add(s * gain, at(b, st))

    def bass(b, st, ln, midi, vel=1.0, pulse_double=False):
        dur = ln * STEP * 0.92; n = int((dur + 0.02) * SR)
        e = env(n, a=0.002, d=0.2, s=0.85, r=0.015, hold=dur)
        add(tri4(hz(midi), n) * e * 0.30 * vel, at(b, st))
        if pulse_double:
            add(pulse(hz(midi + 12), n, 0.125) * e * 0.05 * vel, at(b, st))

    def kick(b, st, vel=1.0):
        n = int(0.16 * SR); t = np.arange(n) / SR
        f = 52 + 120 * np.exp(-t / 0.025)
        s = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-t / 0.07) + 0.25 * noise(n, 0.5) * np.exp(-t / 0.004)
        add(s * 0.42 * vel, at(b, st))

    def snare(b, st, vel=1.0):
        n = int(0.18 * SR); t = np.arange(n) / SR
        s = noise(n, 0.7) * np.exp(-t / 0.055) + 0.5 * pulse(190, n, 0.5) * np.exp(-t / 0.03)
        add(s * 0.22 * vel, at(b, st))

    def hat(b, st, vel=1.0, open_=False):
        n = int((0.16 if open_ else 0.04) * SR); t = np.arange(n) / SR
        s = np.diff(noise(n), prepend=0) * 0.5 * np.exp(-t / (0.06 if open_ else 0.012))
        add(s * 0.11 * vel, at(b, st))

    STAB_A = [(2, 1), (6, 2), (9, 1), (12, 2), (15, 1)]
    STAB_B = [(0, 3), (6, 2), (10, 3), (14, 1)]
    for b in range(BARS):
        root, notes = CHORDS[b]
        r = m(root); nxt = m(CHORDS[(b + 1) % BARS][0])
        secB = b >= 8
        if variant == "menu":
            # roots on beats 1 and 3, a gentle pickup, sustained chords, the melody as a soft echo of itself
            for st, ln, mi, v in [(0, 6, r, 0.9), (8, 5, r + 7, 0.6), (14, 2, nxt - 1 if nxt - 1 != r else nxt + 1, 0.5)]:
                bass(b, st, ln, mi, v)
            chord(b, 0, 7, notes, gain=0.06, duty=0.5, arp=24)
            chord(b, 8, 7, notes, gain=0.05, duty=0.5, arp=24)
            if b % 2 == 0 or b >= 8:
                for st, ln, note in MEL[b]: lead(b, st, ln, note)
            for st in range(0, 16, 2): hat(b, st, 0.45 if st % 4 else 0.25)
            continue
        danger = variant == "danger"
        pat = [(0, 2, r, 1), (3, 1, r + 12, 0.8), (5, 1, r, 0.6), (6, 1, r + 10, 0.8), (8, 1, r, 1), (10, 1, r + 7, 0.8),
               (11, 1, r + 12, 0.9), (13, 1, r + 10, 0.7), (14, 1, r + 7, 0.8), (15, 1, nxt - 1 if nxt - 1 != r else nxt + 1, 0.9)]
        for st, ln, mi, v in pat: bass(b, st, ln, mi, v, pulse_double=danger)
        for st, ln in (STAB_B if secB else STAB_A):
            chord(b, st, ln, notes, gain=0.085 if danger else 0.075, duty=0.25 if danger else 0.125, arp=72 if danger else 60)
        if danger:  # a high, fast arpeggio shimmer on every off-beat 8th
            for st in (2, 6, 10, 14): chord(b, st, 1, notes, gain=0.035, duty=0.125, arp=90, oct_=12)
        for st, ln, note in MEL[b]: lead(b, st, ln, note)
        kicks = [(0, 1), (7, 0.8), (10, 0.9)] + ([(3, 0.5)] if b % 2 else [(13, 0.6)])
        if danger: kicks = [(0, 1), (4, 0.9), (8, 1), (12, 0.9), (7, 0.6), (10, 0.7), (14, 0.5)]
        for st, v in kicks: kick(b, st, v)
        snare(b, 4, 1); snare(b, 12, 1)
        for st in (6, 9, 15): snare(b, st, 0.22)
        if danger: snare(b, 11, 0.35)
        for st in range(16):
            if st == 14 and b % 2 == 1: hat(b, st, 0.9, open_=True); continue
            hat(b, st, (1.0 if st % 2 else 0.55) if not danger else (1.0 if st % 2 else 0.85))
        if b in (7, 15) or (danger and b % 4 == 3):
            for st, v in [(12, 0.5), (13, 0.65), (14, 0.8), (15, 1.0)]: snare(b, st, v)

    out[:SR * 2] += out[LEN:LEN + SR * 2]
    mix = out[:LEN]
    # soften the square-wave fizz: gentle one-pole low-pass around 7 kHz, applied twice
    a = np.exp(-2 * np.pi * 7000 / SR)
    for _ in range(2):
        y = np.empty_like(mix); acc = 0.0
        # vectorised one-pole via lfilter-free recursion (scipy may be missing)
        try:
            from scipy.signal import lfilter
            mix = lfilter([1 - a], [1, -a], mix)
        except ImportError:
            for i in range(len(mix)):
                acc = (1 - a) * mix[i] + a * acc; y[i] = acc
            mix = y
    return mix


def write(path, data):
    pcm = (np.clip(data, -1, 1) * 32767).astype(np.int16)
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())


def loudness(path):
    r = subprocess.run(["ffmpeg", "-hide_banner", "-nostats", "-i", path, "-af", "ebur128=peak=true", "-f", "null", "-"],
                       capture_output=True, text=True).stderr
    summ = r[r.rindex("Summary"):]
    I = float(re.search(r"I:\s+(-?[\d.]+) LUFS", summ).group(1))
    P = float(re.search(r"Peak:\s+(-?[\d.]+) dBFS", summ).group(1))
    return I, P


for v in ("menu", "climb", "danger"):
    mix = render(v)
    mix = mix / np.max(np.abs(mix)) * 0.5
    write(f"music_{v}.wav", mix)
    I, _ = loudness(f"music_{v}.wav")
    mix = mix * 10 ** ((TARGET[v] - I) / 20)
    pk = np.max(np.abs(mix))
    if pk > 0.89:   # keep peaks under about -1 dBFS with a soft knee rather than raising level
        mix = np.where(np.abs(mix) > 0.7, np.sign(mix) * (0.7 + 0.19 * np.tanh((np.abs(mix) - 0.7) / 0.19)), mix)
    write(f"music_{v}.wav", mix)
    I, P = loudness(f"music_{v}.wav")
    print(f"{v:7s} {len(mix) / SR:5.1f}s  {I:6.1f} LUFS  true peak {P:5.1f} dBFS")
