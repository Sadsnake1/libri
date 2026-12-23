"""A side trial (docs/sync/READ-ALONG.md, "No voice"): a place found with no voice reading. NOVOICE.

  python3 classes.py gather --name A --book B --audio A --kept KEPT --frames OUT/A.npz --model model.bin --files FOLDER --out OUT [--found search-A.npz]
  python3 classes.py ask --name A --names A B C D --out OUT       (each pair by itself; the others are what it learns from)
  python3 classes.py table --names A B C D --out OUT

The text becomes a string of coarse classes by rule (a vowel, a soft consonant, a stop, a hiss, a weak hiss, a comma, a full
stop; Latin letters only). What a class sounds like, in three plain measures (loudness, the share under 1 kHz, the share over
4 kHz), and how long it lasts, is learned from sentences whose places are known. The text of any place is then frames by
arithmetic, and the sound is laid over them as it is over the voice's reading.

The rows: learned from the other pairs only; from 2, 5 and 10 minutes of the pair itself; and the direct way, a small model that
names each frame's class, trained on the other pairs with the sounds of training mixed in. Moments: the sure ones of collect.py;
with --found, those check.py's search put at one sentence by both its voices (a pair with music has too few of the first). The
truth is where the voice through the model puts a sentence's start with nothing added; RIGHT is the sentence nearest the window's
middle within a second of it. THE BAR of a row is its least fit over a wrong minute, less check.py's margin.
OUT holds numbers only and stays outside the repository. Printed: counts, shares, seconds and fits."""
import argparse, os, sys, time, unicodedata
from multiprocessing.pool import ThreadPool
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from phone_search import FPS, Search, bank, energies
from collect import AT_F, HALF_S, Pair, WIN_F
from check import CASES, MARGIN, starts_in, under
from net import CTX, Net, slide
from sounds import Files, middle, mix, seed_of, training_sound
BAR = 2.285                                       # the shipped model's
NAMES = ('V', 'N', 'T', 'S', 'F', ',', '.'); LONG = np.array([4.5, 3.0, 3.0, 5.0, 3.5, 12.0, 28.0]); KINDS = 6   # the direct model's: five of sound, and a pause
USED = [c for c in CASES if c[0] in ('as it is', 'music files, 5 dB', 'effect files, 5 dB', 'choir, 10 dB', 'choir, 5 dB')]
MIDDLE_F = WIN_F // 2; NEAR = FPS                 # right: within a second
ASK = {'A': 60, 'B': 34, 'C': 40, 'D': 60}        # moments asked; the rest teach
FAR_CH = 60 * 15 * 4; CHAPTER = (5 * 60 * 15.0, 30 * 60 * 15.0)   # a chapter, in characters: 5 to 30 minutes of it
ROWS = ('the other pairs', '2 minutes of it', '5 minutes of it', '10 minutes of it', 'the direct way')

def classes_of(text):
    """The sentence's classes, by rule."""
    t = ''.join(c for c in unicodedata.normalize('NFKD', text.lower()) if not unicodedata.combining(c)).replace('’', '').replace("'", ''); out = []; i = 0
    while i < len(t):
        c = t[i]; nxt = t[i + 1] if i + 1 < len(t) else ' '; k = None
        if 'a' <= c <= 'z':
            if c + nxt in ('sh', 'ch', 'th'): k = 'F' if c == 't' else 'S'; i += 1
            elif c in 'aeiouy': k = 'V'
            elif c in 'lmnrw': k = 'N'
            elif c in 'szxj' or c == 'c' and nxt in 'eiy': k = 'S'
            elif c in 'fvh': k = 'F'
            else: k = 'T'
        elif c in ',;:—–' and out and out[-1] not in ',.': k = ','
        elif c in '.?!…' and out and out[-1] != '.':
            k = '.'
            if out[-1] == ',': out.pop()
        if k: out.append(k)
        i += 1
    if out and out[-1] == ',': out.pop()
    if out and out[-1] != '.': out.append('.')
    return np.array([NAMES.index(k) for k in out], np.int8)

def measures(x):
    """For each frame its three plain measures, and the direct model's 23 numbers (20 bands' logs and the plain ones)."""
    x = np.asarray(x, np.float32); x = np.append(x[0], x[1:] - 0.97 * x[:-1]); n = 1 + (len(x) - V.WIN) // V.HOP
    p = np.abs(np.fft.rfft(x[np.arange(V.WIN)[None, :] + V.HOP * np.arange(n)[:, None]] * V.WINDOW, V.NFFT)) ** 2
    tot = p[:, 6:480].sum(1); fl = 1e-3 + 0.001 * tot.mean(); low = p[:, 6:64].sum(1) + fl; high = p[:, 256:480].sum(1) + fl; e = p @ bank(1.0).T
    plain = np.stack([np.log(tot + fl), np.log(low / (tot + fl)), np.log(high / (tot + fl))], 1).astype(np.float32)
    g = np.concatenate([np.log(e + 1e-3 + 0.001 * e.mean()), np.log(low)[:, None], np.log(high)[:, None], np.log(tot + fl)[:, None]], 1); return plain, (g - slide(g)).astype(np.float32)
def cut(f, side=0): return f[AT_F - side:AT_F + WIN_F + side]

def moments(a, S):
    """(their seconds, their characters), in the order they are asked in."""
    if a.found:
        f = np.load(a.found); ok = (f['one'] >= 0) & (f['two'] >= 0) & (np.abs(f['one'] - f['two']) <= 1); t, i = np.unique(f['t'][ok], return_index=True); ch = S.C[f['one'][ok][i]]
    else: d = np.load(a.frames); t, ch = d['t'], d['ch']
    o = np.random.default_rng(2).permutation(len(t)); return t[o], ch[o]
def nearest(truth):
    """The sentence whose start lies nearest the window's middle; None when none begins well inside it."""
    k = np.nonzero(truth >= 0)[0]; return None if not len(k) else int(k[np.argmin(np.abs(truth[k] - MIDDLE_F))])
def off(path, start, truth):
    """How many frames from its true place the path puts the sentence that begins at `start`."""
    return abs(int(np.searchsorted(path, start, side='left')) - truth) if path[0] < start < path[-1] else 9999

def laid(q, R):
    """The laying, and how much of its path leans on its limits (walls.py)."""
    p, f = V.lay(q, R); return p, f, V.lean(p, R)

def gather(a):
    t0 = time.time(); pair = Pair(a.book, a.audio, a.kept); net = Net.load(a.model); files = Files(a.files); S = Search(pair.sents, pair.say(a.voice), pair.sound, pair.dur, model=net); out = {}; keep = []
    cls = [classes_of(s) for s in pair.sents]; out['cls'] = np.concatenate(cls); out['cls_at'] = np.concatenate([[0], np.cumsum([len(c) for c in cls])]); out['C'] = S.C
    out['section'] = np.cumsum([0] + [int(s) for s in pair.sections])                                     # where each section begins, in characters
    for t, ch in zip(*moments(a, S)):
        x = pair.sound(t - HALF_S, t + HALF_S)
        if len(x) < 2 * HALF_S * 16000: continue
        S.spoken.clear(); R, i0, starts = S.minute(ch); starts = np.array(starts); n = len(keep); got = []; k = None
        for c, case in enumerate(USED):
            y = under(files, a.name, case, x, t); path, fit = V.lay(net.through(energies(y, S.plain))[AT_F:AT_F + WIN_F], R)
            if c == 0:
                truth = starts_in(path, starts); k = nearest(truth)
                if k is None: break
            got.append((fit, off(path, starts[k], truth[k]))); p, g = measures(y); out['plain_%d_%d' % (n, c)] = cut(p); out['full_%d_%d' % (n, c)] = cut(g, CTX).astype(np.float16)
        if k is None: continue
        for m in range(2):                                                                                # two mixes of training
            s = seed_of('novoice', a.name, m, '%.2f' % t); _, snd = training_sound(files, len(x), s); y = mix(x, snd, float(np.random.default_rng(s).choice([15.0, 10.0, 5.0, 0.0])), middle(len(x))); out['mixed_%d_%d' % (n, m)] = cut(measures(y)[1], CTX).astype(np.float16)
        out['truth_%d' % n] = truth; keep.append((t, ch, i0, len(starts), k)); out['voice_%d' % n] = np.array(got)
    out['moments'] = np.array(keep); np.savez(os.path.join(a.out, 'novoice-%s.npz' % a.name), **out); print('%s: %d moments, %d sentences, %d sections (%.0f s)' % (a.name, len(keep), len(cls), len(pair.sections), time.time() - t0), flush=True)

class Got:
    """A pair as gather left it."""
    def __init__(self, folder, name):
        self.name = name; self.d = np.load(os.path.join(folder, 'novoice-%s.npz' % name)); self.m = self.d['moments']; self.cls, self.at, self.C, self.section = (self.d[k] for k in ('cls', 'cls_at', 'C', 'section')); self.n = len(self.m)
        self.plain = [self.d['plain_%d_0' % i] for i in range(self.n)]; y = np.concatenate(self.plain); self.mean, self.std = y.mean(0), y.std(0) + 1e-6
    def of(self, i): return self.cls[self.at[i]:self.at[i + 1]].astype(int)
    def sentences(self, i):
        """The sentences that lie whole in moment i's window: (moment, first frame, last, classes)."""
        i0 = int(self.m[i][2]); tr = self.d['truth_%d' % i]; out = []
        for k in range(len(tr) - 1):
            c = self.of(i0 + k)
            if tr[k] >= 0 and len(c) > 3 and tr[k + 1] > tr[k] + len(c): out.append((i, int(tr[k]), int(tr[k + 1]), c))
        return out

def align(C, pen=2.0):
    """Frames to classes, in order; a class may take no frame at a price."""
    T, L = C.shape; D = np.full(L, 1e18); D[0] = C[0, 0]; D[1] = C[0, 1] + pen; back = np.zeros((T, L), np.int8); each = np.arange(L)
    for t in range(1, T):
        s = np.stack([D, np.concatenate([[1e18], D[:-1]]), np.concatenate([[1e18, 1e18], D[:-2]]) + pen]); k = np.argmin(s, 0); back[t] = k; D = C[t] + s[k, each]
    l = L - 1 if D[L - 1] <= D[L - 2] + pen else L - 2; own = np.zeros(T, np.int32)
    for t in range(T - 1, -1, -1): own[t] = l; l = max(0, l - int(back[t, l]))
    return own
def learn(parts, rounds=4):
    """What each class sounds like and how long it lasts, from (measures, classes) of whole sentences; and whose each frame is."""
    K = len(NAMES); dur = LONG.copy(); own = []; num = np.bincount(np.concatenate([c for _, c in parts]), minlength=K); Z = np.concatenate([y for y, _ in parts])
    for y, c in parts: e = np.concatenate([[0], np.cumsum(dur[c])]); own.append(np.clip(np.searchsorted(e / e[-1] * len(y), np.arange(len(y)) + 0.5) - 1, 0, len(c) - 1))
    for r in range(rounds):
        lab = np.concatenate([c[o] for (_, c), o in zip(parts, own)]); M = np.stack([Z[lab == k].mean(0) if (lab == k).sum() >= 3 else np.zeros(3) for k in range(K)]); dur = np.where(num > 0, np.bincount(lab, minlength=K) / np.maximum(num, 1), LONG)
        if r < rounds - 1: own = [align(((y[:, None, :] - M[c][None]) ** 2).sum(2).astype(np.float64)) for y, c in parts]
    return M.astype(np.float32), dur, own
def written(G, i0, i1, M, dur):
    """Sentences i0 to i1 as frames, and where each begins."""
    c = G.cls[G.at[i0]:G.at[i1]].astype(int); e = np.floor(np.concatenate([[0], np.cumsum(dur[c])]) + 1e-9).astype(int); return np.repeat(M[c], np.diff(e), axis=0).astype(np.float32), e[G.at[i0:i1] - G.at[i0]]

class Direct:
    """The direct way's model: 207 numbers in, 128, 64, six kinds out."""
    def __init__(self, X, y, seed=9, epochs=8, B=1024):
        rng = np.random.default_rng(seed); self.m, self.s = X.mean(0), X.std(0) + 1e-6; X = (X - self.m) / self.s; Y = np.eye(KINDS, dtype=np.float32)[y]; sizes = (X.shape[1], 128, 64, KINDS)
        W = [p for a, b in zip(sizes, sizes[1:]) for p in ((rng.standard_normal((a, b)) * np.sqrt(2.0 / a)).astype(np.float32), np.zeros(b, np.float32))]; m = [np.zeros_like(p) for p in W]; v = [np.zeros_like(p) for p in W]; step = 0
        for ep in range(epochs):
            o = rng.permutation(len(X)); lr = 2e-3 * 0.5 ** (ep // 3)
            for at in range(0, len(X) - B + 1, B):
                i = o[at:at + B]; h = [X[i]]; step += 1; grads = [None] * 6
                for l in range(3): z = h[-1] @ W[2 * l] + W[2 * l + 1]; h.append(np.maximum(z, 0) if l < 2 else z)
                g = 2 * (h[-1] - Y[i]) / (B * KINDS)
                for l in (2, 1, 0):
                    grads[2 * l], grads[2 * l + 1] = h[l].T @ g, g.sum(0)
                    if l: g = (g @ W[2 * l].T) * (h[l] > 0)
                for j, gr in enumerate(grads): m[j] = 0.9 * m[j] + 0.1 * gr; v[j] = 0.999 * v[j] + 0.001 * gr * gr; W[j] = (W[j] - lr * (m[j] / (1 - 0.9 ** step)) / (np.sqrt(v[j] / (1 - 0.999 ** step)) + 1e-8)).astype(np.float32)
        self.W = W
    def run(self, g):
        """Speech or a pause, then the five kinds: six numbers a frame."""
        h = (near_rows(g.astype(np.float32), np.arange(len(g) - 2 * CTX)) - self.m) / self.s
        for l in range(3): h = h @ self.W[2 * l] + self.W[2 * l + 1]; h = np.maximum(h, 0) if l < 2 else h
        p = np.clip(h, 0, 1); return np.concatenate([1 - p[:, 5:], p[:, :5]], 1).astype(np.float32)
def near_rows(g, r): return g[r[:, None] + np.arange(2 * CTX + 1)[None, :]].reshape(len(r), -1)
KIND_OF = np.minimum(np.arange(len(NAMES)), 5); PICTURE = np.concatenate([(KIND_OF < 5)[:, None], np.eye(KINDS)[KIND_OF][:, :5]], 1).astype(np.float32)

def ask(a):
    say = lambda s: print(s, flush=True); t0 = time.time(); G = {n: Got(a.out, n) for n in a.names}; me = G[a.name]; asked = list(range(min(ASK.get(a.name, 40), me.n))); rest = list(range(len(asked), me.n)); pool = ThreadPool(a.threads); rng = np.random.default_rng(5)
    leveled = lambda g, parts: [((g.plain[i][x:y] - g.mean) / g.std, c) for i, x, y, c in parts]
    others = [(g, s) for n, g in G.items() if n != a.name for i in range(g.n) for s in g.sentences(i)]; parts = [p for g, s in others for p in leveled(g, [s])]; M, dur, own = learn(parts); T = {ROWS[0]: (M, dur)}; told = ['%.0f min' % (sum(len(y) for y, _ in parts) / FPS / 60)]
    mine = [s for i in rest for s in me.sentences(i)]; long = np.cumsum([y - x for _, x, y, _ in mine]) / FPS / 60
    for row, minutes in zip(ROWS[1:4], (2, 5, 10)): k = min(int(np.searchsorted(long, minutes)) + 1, len(mine)); T[row] = learn(leveled(me, mine[:k]))[:2]; told.append('%.1f min' % long[k - 1])
    X, y = [], []; pick = np.random.default_rng(8)
    for (g, (i, x0, x1, c)), o in zip(others, own):
        for f in ('full_%d_0' % i, 'mixed_%d_0' % i, 'mixed_%d_1' % i): r = np.nonzero(pick.random(x1 - x0) < 0.35)[0]; X.append((g.name, f, x0 + r)); y.append(KIND_OF[c[o]][r])
    order = sorted(range(len(X)), key=lambda j: X[j][:2]); rows, last, held = [], None, None
    for j in order:
        if X[j][:2] != last: last = X[j][:2]; held = G[last[0]].d[last[1]].astype(np.float32)
        rows.append(near_rows(held, X[j][2]))
    net = Direct(np.concatenate(rows), np.concatenate([y[j] for j in order])); T[ROWS[4]] = (PICTURE, dur); del rows
    say('%s: %d moments asked; learned from %s; the direct model from %d frames (%.0f s)' % (a.name, len(asked), ', '.join(told), sum(len(v) for v in y), time.time() - t0))
    q_of = lambda row, i, c: net.run(me.d['full_%d_%d' % (i, c)]) if row == ROWS[4] else me.d['plain_%d_%d' % (i, c)]
    right, wrong, chapters = [], [], []
    for i in asked:
        t, ch, i0, n, k = me.m[i]; i0, n, k = int(i0), int(n), int(k); truth = int(me.d['truth_%d' % i][k])
        far = [(me, int(m[2]), int(m[3])) for m in me.m if abs(m[1] - ch) > FAR_CH]; far = [far[j] for j in rng.permutation(len(far))[:12]] + [(g, int(m[2]), int(m[3])) for g in G.values() if g is not me for m in [g.m[int(rng.integers(g.n))] for _ in range(2)]]
        for r, row in enumerate(ROWS):
            F, st = written(me, i0, i0 + n, *T[row]); W = [written(g, j, j + l, *T[row])[0] for g, j, l in far]
            for c in range(len(USED)):
                q = q_of(row, i, c); got = pool.map(lambda R: laid(q, R), [F] + W); right.append((r, c, got[0][1], off(got[0][0], st[k], truth), got[0][2])); wrong += [(r, c, f, l, c) for _, f, l in got[1:]]
    say('%s: the minutes laid (%.0f s)' % (a.name, time.time() - t0))
    def span(g, ch):
        """The section round character ch, joined with the next until 5 minutes long, 30 at most: its sentences."""
        s = int(np.searchsorted(g.section, ch, side='right')) - 1; s = min(max(s, 0), len(g.section) - 2); e = s + 1
        while g.section[e] - g.section[s] < CHAPTER[0] and (e < len(g.section) - 1 or s > 0): e, s = (e + 1, s) if e < len(g.section) - 1 else (e, s - 1)
        lo, hi = float(g.section[s]), float(g.section[e])
        if hi - lo > CHAPTER[1]: lo = max(lo, ch - rng.uniform(0.1, 0.9) * CHAPTER[1]); hi = min(hi, lo + CHAPTER[1])
        i = int(np.searchsorted(g.C, lo)); return i, max(i + 1, min(len(g.C) - 1, int(np.searchsorted(g.C, hi))))
    spent = [0.0, 0]; small = ThreadPool(min(3, a.threads))
    for i in asked[:a.chapters]:
        t, ch, i0, n, k = me.m[i]; s = int(i0 + k); truth = int(me.d['truth_%d' % i][int(k)]); a0, a1 = span(me, me.C[s] + 1); far = [m for m in me.m if not me.C[a0] - FAR_CH < m[1] < me.C[a1] + FAR_CH]; g = [x for x in G.values() if x is not me][int(rng.integers(len(G) - 1))]
        away = [(me,) + span(me, far[int(rng.integers(len(far)))][1])] if far else []; away += [(g,) + span(g, g.m[int(rng.integers(g.n))][1])]
        if not a0 <= s < a1: continue
        for r in (0, 2, 4):
            F, st = written(me, a0, a1, *T[ROWS[r]]); W = [written(x, p, e, *T[ROWS[r]])[0] for x, p, e in away]
            for c in (0, 1):
                q = q_of(ROWS[r], i, c); t1 = time.time(); one = V.lay(q, F); spent[0] += time.time() - t1; spent[1] += 1; fits = small.map(lambda R: laid(q, R)[1:], W)
                chapters.append((r, c, one[1], off(one[0], st[s - a0], truth), fits[0][0] if len(away) > 1 else np.nan, fits[-1][0], len(F) / FPS / 60, V.lean(one[0], F), fits[0][1], fits[-1][1]))
    np.savez(os.path.join(a.out, 'asked-%s.npz' % a.name), right=np.array(right), wrong=np.array(wrong), chapters=np.array(chapters), voice=np.stack([me.d['voice_%d' % i] for i in asked]))
    say('%s: a chapter is %.0f min of frames (middle), a laying over one %.1f s (%.0f s)' % (a.name, np.median([c[6] for c in chapters]), spent[0] / max(1, spent[1]), time.time() - t0))

def table(a):
    D = {n: np.load(os.path.join(a.out, 'asked-%s.npz' % n)) for n in a.names}; cell = lambda v: ''.join('%5.0f%%' % (100 * x) for x in v); mean = lambda got: [np.mean(g) for g in got] + [np.mean(np.concatenate(got))]
    print('NOVOICE, a minute of text round the place (as a jump with a good guess). Placed right under the bar, by pair (%s), then all' % ' '.join(a.names))
    for c, case in enumerate(USED):
        v = [(D[n]['voice'][:, c, 0] < BAR) & (D[n]['voice'][:, c, 1] <= NEAR) for n in a.names]; print('\n%s\n  %-20s%s' % (case[0], 'the voice', cell(mean(v))))
        for r, row in enumerate(ROWS):
            w = np.concatenate([D[n]['wrong'] for n in a.names]); w = w[w[:, 0] == r][:, 2]; bar = w.min() * MARGIN; loose = np.percentile(w, 1); R = [D[n]['right'][(D[n]['right'][:, 0] == r) & (D[n]['right'][:, 1] == c)] for n in a.names]; x = np.concatenate(R)
            print('  %-20s%s   believed and wrong %d; under the fit 1 wrong in 100 comes under %3.0f%%; right whatever the fit %3.0f%%' % (
                row, cell(mean([(y[:, 2] < bar) & (y[:, 3] <= NEAR) for y in R])), ((x[:, 2] < bar) & (x[:, 3] > NEAR)).sum(), 100 * ((x[:, 2] < loose) & (x[:, 3] <= NEAR)).mean(), 100 * (x[:, 3] <= NEAR).mean()))
    print('\nThe bars: the least wrong fit, the bar, 1 in 100; and each pair\'s own wrong layings under a bar taken from the other pairs alone')
    for r, row in enumerate(ROWS):
        W = {n: D[n]['wrong'][D[n]['wrong'][:, 0] == r][:, 2] for n in a.names}; w = np.concatenate(list(W.values())); print('  %-20s %.3f  %.3f  %.3f   %s of %d' % (row, w.min(), w.min() * MARGIN, np.percentile(w, 1), ', '.join('%d' % (W[n] < min(W[m].min() for m in a.names if m != n) * MARGIN).sum() for n in a.names), len(w)))
    print('\nNo guess: 30 s laid over a whole chapter; right whatever the fit. The bar is from other chapters of the same books; the wrong book is a chapter of another pair\'s')
    for c in (0, 1):
        print(USED[c][0])
        for r in (0, 2, 4):
            X = [D[n]['chapters'][(D[n]['chapters'][:, 0] == r) & (D[n]['chapters'][:, 1] == c)] for n in a.names]; every = np.concatenate([D[n]['chapters'][D[n]['chapters'][:, 0] == r] for n in a.names]); bar = np.nanmin(every[:, 4]) * MARGIN; x = np.concatenate(X)
            print('  %-20s%s   believed %d of %d, of them wrong %d; wrong books believed %d' % (ROWS[r], cell(mean([y[:, 3] <= NEAR for y in X])), (x[:, 2] < bar).sum(), len(x), ((x[:, 2] < bar) & (x[:, 3] > NEAR)).sum(), (x[:, 5] < bar).sum()))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('gather', 'ask', 'table'))
    for x in ('--name', '--book', '--audio', '--kept', '--frames', '--model', '--files', '--found'): ap.add_argument(x)
    ap.add_argument('--out', required=True); ap.add_argument('--names', nargs='+'); ap.add_argument('--voice', default='en-us+f3'); ap.add_argument('--threads', type=int, default=3); ap.add_argument('--chapters', type=int, default=30); a = ap.parse_args(); globals()[a.what](a)
