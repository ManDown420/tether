"""Tether theme: an original chiptune in a funky, harmonically lush style.
16 bars at 112 BPM on a 16th-note grid; loops seamlessly.
Voices: pulse lead (25% duty, vibrato), arpeggiated pulse chords (12.5%), 4-bit triangle bass, noise drums."""
import numpy as np, wave, sys

SR = 44100
BPM = 112
STEP = 60 / BPM / 4            # one 16th note
BAR = 16
BARS = 16
LEN = int(round(STEP * BAR * BARS * SR))

def hz(m): return 440.0 * 2 ** ((m - 69) / 12)
N = {n: i for i, n in enumerate(["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"])}
def m(s):  # "Bb4" -> midi
    name, octv = s[:-1], int(s[-1]); return 12 * (octv + 1) + N[name]

# ---------------------------------------------------------------- harmony
A_CH = [("Eb2", ["G3", "Bb3", "D4", "F4"]),     # Ebmaj9
        ("D2", ["F3", "A3", "C4", "G4"]),        # Dm11
        ("C2", ["Eb3", "G3", "Bb3", "D4"]),      # Cm9
        ("F2", ["Eb3", "A3", "C4", "Gb4"])]      # F7b9
B_CH = [("Ab2", ["C4", "D4", "Eb4", "G4"]),     # Abmaj7#11
        ("G2", ["Bb3", "D4", "F4", "A4"]),       # Gm9
        ("F2", ["Ab3", "C4", "Eb4", "G4"]),      # Fm9
        ("Bb2", ["Ab3", "D4", "F4", "G4"])]      # Bb13
CHORDS = A_CH * 2 + B_CH * 2

# ---------------------------------------------------------------- melody (step, length, note) per bar
MEL = [
    [(0, 2, "Bb4"), (2, 1, "D5"), (3, 3, "F5"), (7, 1, "Eb5"), (8, 2, "D5"), (10, 1, "Bb4"), (11, 5, "C5")],
    [(2, 1, "A4"), (3, 1, "C5"), (4, 2, "F5"), (6, 1, "E5"), (7, 1, "D5"), (8, 2, "C5"), (10, 2, "A4"), (12, 4, "G4")],
    [(1, 1, "G4"), (2, 1, "Bb4"), (3, 2, "D5"), (5, 1, "Eb5"), (6, 2, "F5"), (8, 3, "G5"), (11, 1, "F5"), (12, 1, "Eb5"), (13, 1, "D5"), (14, 2, "C5")],
    [(0, 2, "A4"), (2, 1, "C5"), (3, 2, "Eb5"), (5, 1, "Gb5"), (6, 2, "F5"), (8, 1, "Eb5"), (9, 1, "C5"), (10, 1, "A4"), (11, 1, "Gb4"), (12, 4, "F4")],
    [(0, 1, "Bb4"), (1, 1, "C5"), (2, 1, "D5"), (3, 2, "F5"), (5, 1, "G5"), (6, 3, "Bb5"), (9, 1, "A5"), (10, 1, "G5"), (11, 1, "F5"), (12, 4, "D5")],
    [(0, 1, "C5"), (1, 1, "D5"), (2, 2, "F5"), (4, 2, "A5"), (6, 1, "G5"), (7, 1, "F5"), (8, 1, "E5"), (9, 3, "F5"), (12, 2, "D5"), (14, 2, "C5")],
    [(0, 2, "Bb4"), (2, 1, "G4"), (3, 1, "Bb4"), (4, 2, "D5"), (6, 1, "Eb5"), (7, 1, "D5"), (8, 2, "C5"), (10, 1, "Bb4"), (11, 1, "G4"), (12, 4, "Bb4")],
    [(0, 1, "A4"), (1, 1, "C5"), (2, 1, "Eb5"), (3, 1, "Gb5"), (4, 2, "A5"), (6, 1, "Gb5"), (7, 1, "Eb5"), (8, 2, "C5"), (10, 2, "Eb5"), (12, 4, "F5")],
    [(0, 3, "C6"), (3, 1, "Bb5"), (4, 2, "G5"), (6, 2, "D6"), (8, 4, "C6"), (12, 2, "G5"), (14, 2, "Eb5")],
    [(0, 2, "F5"), (2, 1, "G5"), (3, 3, "A5"), (6, 2, "Bb5"), (8, 1, "A5"), (9, 1, "F5"), (10, 2, "D5"), (12, 4, "F5")],
    [(0, 2, "Ab5"), (2, 1, "G5"), (3, 2, "Eb5"), (5, 1, "C5"), (6, 2, "Eb5"), (8, 3, "G5"), (11, 1, "Ab5"), (12, 2, "Bb5"), (14, 2, "C6")],
    [(0, 2, "D6"), (2, 1, "C6"), (3, 1, "Ab5"), (4, 3, "G5"), (7, 1, "F5"), (8, 2, "D5"), (10, 1, "F5"), (11, 1, "G5"), (12, 2, "Ab5"), (14, 2, "G5")],
    [(0, 3, "C6"), (3, 1, "Bb5"), (4, 2, "G5"), (6, 2, "D6"), (8, 2, "Eb6"), (10, 2, "D6"), (12, 2, "C6"), (14, 2, "G5")],
    [(0, 2, "F5"), (2, 1, "G5"), (3, 3, "A5"), (6, 2, "Bb5"), (8, 1, "C6"), (9, 1, "Bb5"), (10, 2, "A5"), (12, 4, "F5")],
    [(0, 2, "Ab5"), (2, 1, "G5"), (3, 2, "Eb5"), (5, 1, "C5"), (6, 2, "Eb5"), (8, 3, "G5"), (11, 1, "Ab5"), (12, 2, "Bb5"), (14, 2, "C6")],
    [(0, 2, "D6"), (2, 1, "C6"), (3, 1, "Ab5"), (4, 2, "G5"), (6, 1, "F5"), (7, 1, "D5"), (8, 1, "F5"), (9, 1, "G5"), (10, 1, "Ab5"), (11, 1, "A5"), (12, 4, "Bb5")],
]

# ---------------------------------------------------------------- synthesis helpers
out = np.zeros(LEN + SR, dtype=np.float64)   # tail wraps around for a seamless loop
def add(sig, t0):
    i = int(round(t0 * SR)); out[i:i + len(sig)] += sig

def env(n, a=0.003, d=0.06, s=0.65, r=0.03, hold=None):
    t = np.arange(n) / SR; hold = hold if hold is not None else n / SR - r
    e = np.where(t < a, t / a, s + (1 - s) * np.exp(-(t - a) / d))
    rel = np.clip((t - hold) / r, 0, 1)
    return e * (1 - rel)

def pulse(freq, n, duty, vib=0.0, vib_delay=0.15):
    t = np.arange(n) / SR
    f = freq * (1 + vib * np.sin(2 * np.pi * 5.5 * t) * np.clip((t - vib_delay) / 0.2, 0, 1))
    ph = np.cumsum(f) / SR
    return np.where((ph % 1) < duty, 1.0, -1.0)

def tri4(freq, n):  # 4-bit stepped triangle, like the NES
    ph = (np.arange(n) * freq / SR) % 1
    tri = 1 - 4 * np.abs(ph - 0.5)
    return np.round((tri + 1) * 7.5) / 7.5 - 1

rng = np.random.default_rng(7)
NOISE = rng.choice([-1.0, 1.0], SR)
def noise(n, rate=1.0):  # sample-and-hold noise; lower rate = darker
    idx = (np.arange(n) * rate).astype(int) % SR
    return NOISE[idx]

# ---------------------------------------------------------------- voices
def lead(bar, step, ln, note):
    dur = ln * STEP; n = int((dur + 0.04) * SR)
    s = pulse(hz(m(note)), n, 0.25, vib=0.006 if ln >= 2 else 0) * env(n, d=0.12, s=0.7, r=0.04, hold=dur)
    # quiet delayed echo, a classic chip trick for width
    add(s * 0.17, (bar * BAR + step) * STEP)
    add(s * 0.05, (bar * BAR + step) * STEP + STEP * 3)

def chord(bar, step, ln, notes):
    dur = ln * STEP; n = int((dur + 0.03) * SR)
    t = np.arange(n) / SR
    which = (t * 60).astype(int) % len(notes)                 # 60 Hz arpeggio
    freqs = np.array([hz(m(x)) for x in notes])[which]
    ph = np.cumsum(freqs) / SR
    s = np.where((ph % 1) < 0.125, 1.0, -1.0) * env(n, d=0.08, s=0.55, r=0.03, hold=dur)
    add(s * 0.075, (bar * BAR + step) * STEP)

def bass(bar, step, ln, midi, vel=1.0):
    dur = ln * STEP * 0.92; n = int((dur + 0.02) * SR)
    s = tri4(hz(midi), n) * env(n, a=0.002, d=0.2, s=0.85, r=0.015, hold=dur)
    add(s * 0.30 * vel, (bar * BAR + step) * STEP)

def kick(bar, step, vel=1.0):
    n = int(0.16 * SR); t = np.arange(n) / SR
    f = 52 + 120 * np.exp(-t / 0.025)
    s = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-t / 0.07)
    s += 0.25 * noise(n, 0.5) * np.exp(-t / 0.004)
    add(s * 0.42 * vel, (bar * BAR + step) * STEP)

def snare(bar, step, vel=1.0):
    n = int(0.18 * SR); t = np.arange(n) / SR
    s = noise(n, 0.7) * np.exp(-t / 0.055) + 0.5 * pulse(190, n, 0.5) * np.exp(-t / 0.03)
    add(s * 0.22 * vel, (bar * BAR + step) * STEP)

def hat(bar, step, vel=1.0, open_=False):
    n = int((0.16 if open_ else 0.04) * SR); t = np.arange(n) / SR
    nz = noise(n, 1.0); hp = np.diff(nz, prepend=0) * 0.5
    s = hp * np.exp(-t / (0.06 if open_ else 0.012))
    add(s * 0.11 * vel, (bar * BAR + step) * STEP)

# ---------------------------------------------------------------- arrangement
STAB_A = [(2, 1), (6, 2), (9, 1), (12, 2), (15, 1)]
STAB_B = [(0, 3), (6, 2), (10, 3), (14, 1)]
for b in range(BARS):
    root, notes = CHORDS[b]
    r = m(root); nxt = m(CHORDS[(b + 1) % BARS][0])
    secB = b >= 8
    # funk bass with octave pops and a chromatic approach into the next chord
    pat = [(0, 2, r, 1), (3, 1, r + 12, 0.8), (5, 1, r, 0.6), (6, 1, r + 10, 0.8), (8, 1, r, 1), (10, 1, r + 7, 0.8),
           (11, 1, r + 12, 0.9), (13, 1, r + 10, 0.7), (14, 1, r + 7, 0.8), (15, 1, nxt - 1 if nxt - 1 != r else nxt + 1, 0.9)]
    for st, ln, mi, v in pat: bass(b, st, ln, mi, v)
    for st, ln in (STAB_B if secB else STAB_A): chord(b, st, ln, notes)
    for st, ln, note in MEL[b]: lead(b, st, ln, note)
    # drums: busy, with ghost notes
    for st, v in [(0, 1), (7, 0.8), (10, 0.9)] + ([(3, 0.5)] if b % 2 else [(13, 0.6)]): kick(b, st, v)
    snare(b, 4, 1); snare(b, 12, 1)
    for st in (6, 9, 15): snare(b, st, 0.22)
    for st in range(16):
        if st == 14 and b % 2 == 1: hat(b, st, 0.9, open_=True); continue
        hat(b, st, 1.0 if st % 2 else 0.55)
    if b in (7, 15):  # fills
        for st, v in [(12, 0.5), (13, 0.65), (14, 0.8), (15, 1.0)]: snare(b, st, v)

# wrap the tail onto the start so the loop is seamless
out[:SR] += out[LEN:LEN + SR]
mix = out[:LEN]
# gentle glue: soft clip and normalise
mix = np.tanh(mix * 1.6) / np.tanh(1.6)
mix = mix / np.max(np.abs(mix)) * 0.89

def write(path, data):
    pcm = (np.clip(data, -1, 1) * 32767).astype(np.int16)
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())

write("tether_theme_loop.wav", mix)
# sample for listening: two loops with a fade at the end
two = np.concatenate([mix, mix]); fade = int(3 * SR)
two[-fade:] *= np.linspace(1, 0, fade)
write("tether_theme_sample.wav", two)
print(f"loop {LEN / SR:.1f}s")
