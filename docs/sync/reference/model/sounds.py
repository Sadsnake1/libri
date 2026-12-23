"""Step 3 of the model (docs/sync/READ-ALONG.md): music and effects mixed over the narrator.

  python3 sounds.py check [--files FOLDER]                                  (each sound mixed at each level, and what it measures)
  python3 sounds.py --name A --frames OUT/A.npz --pcm KEPT/pcm/000.pcm --files FOLDER --out OUT [--mixes 3]

Two sources. MADE in code, no file: TRAINED kinds, and HELD kinds that no model is ever trained with. FILES: a folder kept
outside the repository, its music and effects in FOLDER/train and FOLDER/held; those in held are never trained with either.
A file of 20 s or more is a bed, played from a place of its own and round again; a shorter one is an effect, put in every few
seconds. A mix's LEVEL is the narrator's power over the sound's, in dB, over the window's own 30 s.
The second form mixes the sounds of training over the sure windows collect.py kept and writes their band energies: numbers
only, no sound. Printed: counts and dB."""
import argparse, os, subprocess, sys, zlib
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
RATE = 16000; LEVELS = (15.0, 10.0, 5.0, 0.0); BED_S = 20.0
TRAINED = ('pad', 'melody', 'score', 'rain', 'effects', 'drums', 'sung'); HELD = ('strings', 'choir')
SCALE = np.array([220.0, 246.9, 261.6, 293.7, 329.6, 349.2, 392.0, 440.0, 523.3, 587.3, 659.3])

def made(kind, n, seed):
    """n samples of a kind of sound, its own at every seed."""
    r = np.random.default_rng(seed); t = np.arange(n) / RATE; out = np.zeros(n, np.float32); end = n / RATE
    def put(at, x):
        i = int(at * RATE); x = x[:max(0, n - i)]; out[i:i + len(x)] += x.astype(np.float32)
    def span(s): return np.arange(int(s * RATE)) / RATE
    def shape(tt, s, up, down): return np.minimum(1, tt / up) * np.minimum(1, np.maximum(0, s - tt) / down)
    def note(f, at, s, amp, harm=6):
        tt = span(s); put(at, amp * shape(tt, s, 0.03, 0.05) * np.exp(-tt * 1.2) * sum(np.sin(2 * np.pi * f * h * tt) / h for h in range(1, harm + 1) if f * h < 7000))
    def held_note(f, at, s, amp, depth, rate, vowel):
        """A note that wavers; with a vowel, its harmonics weighted by formants that move, as a voice's."""
        tt = span(s); ph = 2 * np.pi * f * (tt + depth / (2 * np.pi * rate) * np.sin(2 * np.pi * rate * tt + r.uniform(0, 6)))
        if vowel is None: x = sum(np.sin(h * ph) / h for h in range(1, 12) if f * h < 7000)
        else:
            f1, f2, d1, d2 = vowel; a, b = f1 + d1 * tt / s, f2 + d2 * tt / s
            x = sum((np.exp(-((f * h - a) / 120) ** 2) + 0.7 * np.exp(-((f * h - b) / 180) ** 2) + 0.03) * np.sin(h * ph) for h in range(1, 40) if f * h < 3800)
        put(at, amp * shape(tt, s, 0.06, 0.08) * x)
    def vowel(): return r.uniform(300, 850), r.uniform(900, 2400), r.uniform(-150, 150), r.uniform(-400, 400)
    if kind in ('pad', 'score'):
        for at in np.arange(0, end, 4.0):
            root = r.choice(SCALE[:5]) / 2; tt = span(4.0)
            for m in (1, 1.26, 1.5, 2): put(at, 0.5 * (1 + 0.3 * np.sin(2 * np.pi * 0.25 * tt)) * shape(tt, 4.0, 0.5, 0.5) * sum(np.sin(2 * np.pi * root * m * h * tt + r.uniform(0, 6)) / h for h in range(1, 9)))
    if kind in ('melody', 'score'):
        at = 0.0
        while at < end:
            d = r.choice([0.25, 0.25, 0.5, 0.5, 1.0]); note(r.choice(SCALE), at, d * 1.3, 1.6); at += d
            if r.random() < 0.3: note(r.choice(SCALE[:4]) / 2, at, 1.0, 1.2)
    if kind == 'rain':
        sp = np.fft.rfft(r.standard_normal(n)); f = np.fft.rfftfreq(n, 1 / RATE); out += (np.fft.irfft(sp / np.sqrt(np.maximum(f, 50)), n) * (1 + 0.4 * np.sin(2 * np.pi * 0.07 * t + 1))).astype(np.float32)
    if kind in ('effects', 'score'):
        at = r.uniform(0.5, 2)
        while at < end:
            tt = span(r.uniform(0.15, 0.9)); b = r.standard_normal(len(tt)) * np.exp(-tt * r.uniform(3, 12))
            if r.random() < 0.4: b = b * np.sin(2 * np.pi * (r.uniform(300, 1500) + r.uniform(-800, 800) * tt) * tt)
            put(at, (3.0 if kind == 'effects' else 1.5) * b); at += r.uniform(1.0, 4.0)
    if kind == 'drums':
        beat = r.uniform(0.35, 0.6)
        for k, at in enumerate(np.arange(0, end, beat / 2)):
            if k % 2 == 0: tt = span(0.18); put(at, 3.0 * np.exp(-tt * 22) * np.sin(2 * np.pi * (50 + 90 * np.exp(-tt * 40)) * tt))
            if k % 4 == 2: tt = span(0.16); put(at, 1.4 * np.exp(-tt * 25) * r.standard_normal(len(tt)))
            tt = span(0.05); put(at, 0.6 * np.exp(-tt * 90) * np.diff(r.standard_normal(len(tt) + 1)))
            if k % 8 == 0: note(r.choice(SCALE[:5]) / 4, at, beat * 3, 1.5)
    if kind == 'sung':                                                                     # one singer: notes with vowels, some joined, a breath of noise before some
        at = 0.0; reg = r.choice([0.5, 1.0])
        while at < end:
            d = float(r.choice([0.2, 0.3, 0.4, 0.6, 0.8, 1.2])); f = float(r.choice(SCALE)) * reg
            if r.random() < 0.5: tt = span(r.uniform(0.04, 0.1)); put(at, 0.4 * r.standard_normal(len(tt)) * np.exp(-tt * 20))
            held_note(f, at, d, 1.6, r.uniform(0.01, 0.05), r.uniform(4.5, 6.5), vowel()); at += d + (0.0 if r.random() < 0.7 else r.uniform(0.1, 0.5))
    if kind == 'choir':                                                                    # held back: four voices singing chords together
        for at in np.arange(0, end, 1.6):
            root = float(r.choice(SCALE[:6])) / 2; v = vowel()
            for m in (1, 1.25, 1.5, 2): held_note(root * m * r.uniform(0.995, 1.005), at + r.uniform(0, 0.05), 1.7, 0.8, 0.03, r.uniform(4.5, 6.5), v)
    if kind == 'strings':                                                                  # held back: a wavering tune without a voice's vowels
        at = 0.0
        while at < end:
            d = float(r.choice([0.3, 0.4, 0.6, 0.8, 1.2])); held_note(float(r.choice(SCALE)), at, d, 1.6, 0.03, 5.5, None); at += d + (0.0 if r.random() < 0.7 else 0.25)
    return out

class Files:
    """A folder's music and effects at 16 kHz mono, each decoded once, in memory."""
    def __init__(self, folder):
        self.kept = {}
        for part in ('train', 'held'):
            d = os.path.join(folder, part) if folder else ''; self.kept[part] = []
            for f in sorted(os.listdir(d)) if folder and os.path.isdir(d) else []:
                raw = subprocess.run(['ffmpeg', '-loglevel', 'error', '-i', os.path.join(d, f), '-ac', '1', '-ar', str(RATE), '-f', 's16le', '-'], capture_output=True).stdout
                x = np.frombuffer(raw, np.int16).astype(np.float32)
                if len(x) > RATE // 20 and np.any(x): self.kept[part].append(x / np.sqrt((x ** 2).mean()))
    def count(self, part): b = [x for x in self.kept[part] if len(x) >= BED_S * RATE]; return len(b), len(self.kept[part]) - len(b)
    def music(self, part, n, seed):
        """One of the part's beds, from a place of its own; None when it has none."""
        r = np.random.default_rng(seed); beds = [x for x in self.kept[part] if len(x) >= BED_S * RATE]
        if not beds: return None
        x = beds[int(r.integers(len(beds)))]; return np.resize(np.roll(x, -int(r.integers(len(x)))), n)
    def effects(self, part, n, seed):
        """The part's effects, one every second to four."""
        r = np.random.default_rng(seed); short = [x for x in self.kept[part] if len(x) < BED_S * RATE]
        if not short: return None
        out = np.zeros(n, np.float32); at = r.uniform(0.2, 1.5)
        while at < n / RATE: x = short[int(r.integers(len(short)))]; i = int(at * RATE); x = x[:n - i]; out[i:i + len(x)] += x; at += r.uniform(1.0, 4.0)
        return out

def power(x): return float((np.asarray(x, np.float64) ** 2).mean())
def mix(x, m, level, part):
    """x with the sound m under it, `level` dB below over the samples `part`. Not cut to 16 bits."""
    x = np.asarray(x, np.float32); g = np.sqrt(power(x[part]) / (power(m[part]) + 1e-9)) * 10 ** (-level / 20); return x + np.float32(g) * m
def measured(x, y, part):
    """The level of what was mixed into x to make y, in dB."""
    return 10 * np.log10(power(np.asarray(x, np.float32)[part]) / (power((y - np.asarray(x, np.float32))[part]) + 1e-9))
def middle(n): return slice(n // 4, n - n // 4)
def seed_of(*parts): return zlib.crc32('/'.join(str(p) for p in parts).encode())
def training_sound(files, n, seed):
    """(a name, n samples) of one of the sounds of training, made or from a file."""
    r = np.random.default_rng(seed); beds, short = files.count('train'); names = list(TRAINED) + ['music file'] * (3 if beds else 0) + ['effect files'] * (2 if short else 0)
    k = names[int(r.integers(len(names)))]; s = int(r.integers(1 << 30))
    return k, files.music('train', n, s) if k == 'music file' else files.effects('train', n, s) if k == 'effect files' else made(k, n, s)

def check(files):
    """A stand-in narrator (noise shaped into syllables) under every sound at every level."""
    r = np.random.default_rng(0); n = 60 * RATE; t = np.arange(n) / RATE; x = (3000 * r.standard_normal(n) * np.maximum(0, np.sin(2 * np.pi * 3 * t)) * (np.sin(2 * np.pi * 0.2 * t) > -0.6)).astype(np.float32)
    worst = 0.0; rows = [(k, made(k, n, 7)) for k in TRAINED + HELD] + [(p + ' ' + w, f(p, n, 7)) for p in ('train', 'held') for w, f in (('music files', files.music), ('effect files', files.effects))]
    for k, m in rows:
        if m is None: print('%-18s no files' % k); continue
        got = [measured(x, mix(x, m, l, middle(n)), middle(n)) for l in LEVELS]; worst = max(worst, max(abs(g - l) for g, l in zip(got, LEVELS)))
        print('%-18s asked %s dB, measured %s' % (k, ' '.join('%5.1f' % l for l in LEVELS), ' '.join('%6.2f' % g for g in got)))
    print('files: %d beds and %d effects to train with, %d and %d held back; the furthest from what was asked: %.3f dB (at most 0.5)' % (*files.count('train'), *files.count('held'), worst))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', nargs='?')
    for a in ('--name', '--frames', '--pcm', '--files', '--out'): ap.add_argument(a)
    ap.add_argument('--mixes', type=int, default=3); a = ap.parse_args(); files = Files(a.files)
    if a.what == 'check': check(files); sys.exit()
    from phone_search import bank, energies
    from collect import HALF_S, KEEP_F
    ts = np.load(a.frames)['t']; pcm = np.memmap(a.pcm, np.int16, 'r'); fb = bank(1.0); out = np.zeros((len(ts), a.mixes, KEEP_F, 20), np.float32); names = {}; n = int(2 * HALF_S * RATE)
    for i, t in enumerate(ts):
        x = np.asarray(pcm[int((t - HALF_S) * RATE):int((t - HALF_S) * RATE) + n])
        for k in range(a.mixes):
            s = seed_of(a.name, i, k); name, m = training_sound(files, n, s); level = LEVELS[int(np.random.default_rng(s + 1).integers(len(LEVELS)))]
            out[i, k] = energies(mix(x, m, level, middle(n)), fb)[:KEEP_F]; names[name] = names.get(name, 0) + 1
    np.save(os.path.join(a.out, a.name + '-mixed.npy'), out)
    print('%s: %d windows, %d mixes each: %s' % (a.name, len(ts), a.mixes, ', '.join('%s %d' % kv for kv in sorted(names.items()))))
