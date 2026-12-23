"""The model the engine begins from, taught here. A STAND-IN, to measure with: no weights from it go into Libri.

  python3 start.py --trial TRIAL --text a.txt b.txt --out start.npz [--humans FOLDER]

Made voices (espeak-ng) read some 230 plain sentences of the texts given; which sound each frame is comes from their letters
(hear.placed). With --humans, also people whose sounds are labeled by hand: folders dr*/ of name.wav and name.phn (samples from, to, the
sound), for measuring only, since such speech may not be shipped. Each reading is heard as it is and under the trial's made music and
effects. TRIAL is the folder of the trial's scripts (trial/trial.py makes the music); it is outside the repository.
Written: the weights, and how long each kind of sound holds. Printed: counts and minutes."""
import argparse, ast, glob, os, re, sys, time
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from hear import Hearing, numbers, placed, plain
from letters import FRAMES, HISS, KIND, KINDS, PAUSE, SOFT, STOP, VOWEL, class_of, kind, sounds
VOICES = ('en-us+m1', 'en-gb+f2', 'en-gb-scotland+m3', 'en-us+f4'); UNDER = ('pad', 'melody', 'rain', 'effects'); LOUD = (15.0, 10.0, 5.0, 0.0)
PHONES = {**dict.fromkeys('aa ae ah ao aw ax ax-h axr ay eh er ey ih ix iy ow oy uh uw ux'.split(), VOWEL), **dict.fromkeys('l r w y m n ng em en eng el nx'.split(), SOFT),
          **dict.fromkeys('b d g p t k dx q bcl dcl gcl pcl tcl kcl f th v dh hh hv'.split(), STOP), **dict.fromkeys('s z'.split(), HISS), **dict.fromkeys('sh zh ch jh'.split(), 4)}

def borrowed(path, *names):
    """Functions of one of the trial's scripts, without running the rest of it."""
    tree = ast.parse(open(path, encoding='utf-8').read()); space = {'np': np}
    exec(compile(ast.Module([n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name in names], []), path, 'exec'), space); return space
def sentences(paths, most=230):
    """Plain sentences of 7 to 24 words, none twice."""
    seen = {}
    for p in paths:
        for s in re.split(r'(?<=[a-z)"])[.;:] ', re.sub(r'\s+', ' ', open(p, encoding='utf-8', errors='replace').read())):
            s = re.sub(r'( ?,)+', ',', re.sub(r' ?[()] ?', ', ', s.strip().rstrip('.').replace('-', ' ').replace('"', ''))).strip(', '); w = s.split()
            if 7 <= len(w) <= 24 and re.fullmatch(r"[A-Za-z ,']+", s) and not any(len(x) > 1 and x.isupper() for x in w): seen.setdefault(s.lower(), s)
    s = list(seen.values()); return [s[i] for i in np.random.default_rng(21).permutation(len(s))[:most]]
def read(sents, voice, rng):
    """(the sound, each sentence's first sample and the end), gaps of 0.25 to 0.6 s between."""
    out, at = [], [0]
    for s in sents: x = V.resample(V.speak(s, voice.encode()), V.RATE); out += [x, np.zeros(int(16000 * rng.uniform(0.25, 0.6)), np.float32)]; at.append(at[-1] + len(x) + len(out[-1]))
    return np.concatenate(out).astype(np.float32), np.array(at)
def people(folder):
    """A person's sentences joined, and each frame's class by the hand's labels."""
    for who in sorted(glob.glob(os.path.join(folder, 'dr*'))):
        xs, labs = [], []
        for f in sorted(glob.glob(os.path.join(who, '*.wav'))):
            raw = open(f, 'rb').read(); x = np.frombuffer(raw[1024:] if raw[:4] == b'NIST' else raw[44:], np.int16).astype(np.float32); lab = np.full(len(x), PAUSE)
            for line in open(f[:-4] + '.phn'): a, b, p = line.split(); lab[int(a):int(b)] = PHONES.get(p, PAUSE)
            xs.append(x); labs.append(lab)
        x, lab = np.concatenate(xs), np.concatenate(labs); n = 1 + (len(x) - V.WIN) // V.HOP; yield x * (3000.0 / (np.sqrt((x ** 2).mean()) + 1e-6)), lab[np.arange(n) * V.HOP + V.WIN // 2]

def teach(trial, texts, humans=None, say=print):
    t0 = time.time(); m = borrowed(os.path.join(trial, 'trial', 'trial.py'), 'music', 'mix'); rng = np.random.default_rng(9); sents = sentences(texts); gs, rows, labs, pieces, spans = [], [], [], [], []
    def heard(x, times): yield numbers(x); yield from (numbers(m['mix'](x, m['music'](UNDER[rng.integers(4)], len(x), int(rng.integers(700))), float(rng.choice(LOUD)))) for _ in range(times))
    read_ = []
    for v in VOICES:
        x, at = read(sents, v, np.random.default_rng(5)); x += np.random.default_rng(1).standard_normal(len(x)).astype(np.float32) * np.sqrt((x[np.abs(x) > 50] ** 2).mean()) * 0.01; y = plain(x); read_.append(x)
        for s, a, b in zip(sents, at // V.HOP, at[1:] // V.HOP):
            c = np.array([KIND[kind(q)] for q in sounds(s)[:-1]] + [KIND['.']]); b = min(b, len(y))
            if b - a > len(c): pieces.append((y[a:b], c)); spans.append((len(read_) - 1, a, b))
    own, held = placed(pieces); five = np.array([{'V': VOWEL, 'N': SOFT, 'T': STOP, 'F': STOP, 'S': HISS}.get(k, PAUSE) for k in KINDS]); minutes = [sum(map(len, read_)) / 960000.0, 0.0]
    for i, x in enumerate(read_):
        lab = np.full(1 + (len(x) - V.WIN) // V.HOP, -1)
        for (j, a, b), (_, c), o in zip(spans, pieces, own):
            if j == i: lab[a:b] = five[c[o]]
        r = np.nonzero((lab >= 0) & (rng.random(len(lab)) < 0.3))[0]
        for g in heard(x, 2): gs.append(g); rows.append(r); labs.append(lab[r])
    for x, lab in people(humans) if humans else ():
        minutes[1] += len(x) / 960000.0
        for g in heard(x, 5): gs.append(g); rows.append(np.arange(len(lab))); labs.append(lab)
    say('taught by %d sentences read by %d made voices, %.0f min, and %.1f min of people: %d frames (%.0f s)' % (len(sents), len(VOICES), minutes[0], minutes[1], sum(map(len, rows)), time.time() - t0))
    net = Hearing.fresh(rng).taught(gs, rows, labs, rng, 8, 1024, 2e-3); say('the start is taught (%.0f s)' % (time.time() - t0)); return net, held

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('--trial', required=True); ap.add_argument('--text', nargs='+', required=True); ap.add_argument('--humans'); ap.add_argument('--out', required=True); a = ap.parse_args()
    net, held = teach(a.trial, a.text, a.humans); net.save(a.out); d = dict(np.load(a.out)); np.savez(a.out, held=np.array([held[k] for k in KINDS]), **d); print('frames each kind holds:', ' '.join('%s %.1f' % kv for kv in held.items()))
