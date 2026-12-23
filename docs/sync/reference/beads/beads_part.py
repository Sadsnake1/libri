"""A pair from part of its sound: a jump with only the samples heard (BEADS.md, "From part of the sound"). Counts and seconds only."""
import argparse, os, sys, time, numpy as np, beads as B
from beads_map import CLIP, HALF, HOP_ON, FPS, BAND, SURE, SAME, Finder
from beads_pairs import Book
ap = argparse.ArgumentParser(); [ap.add_argument(x, required=True) for x in ('--name','--book','--audio','--kept','--out')]; ap.add_argument('--tag', default='-s'); ap.add_argument('--threads', type=int, default=3); ap.add_argument('--every', type=int, nargs='+', default=[60, 30]); a = ap.parse_args()
k = Book(a, a.threads); k.hear(k.model(0)); n = len(k.g); ASK = 90
pick = np.unique(np.linspace(0, len(k.sent) - 1, min(ASK, len(k.sent))).astype(int)); beads = k.text.starts[k.sent[pick]]; true = k.sec[pick] * FPS
print('%s %.1f h' % (a.name, n / 180000), flush=True)
def first(text, every):
    f = Finder(k.scores, text, k.pool); step = max(5, round(every * 60 * FPS / HOP_ON)); mids = sorted(set(range(2, f.c - 2, step)) | {f.c - 3})
    if len(mids) < 6: mids = sorted(set(np.linspace(2, f.c - 3, 6).round().astype(int).tolist()))
    m = np.zeros(n, bool)
    for c in mids: m[f.at[c - 2]:f.at[c + 2] + CLIP] = True
    f.own = B.own_costs(k.scores, B.smooth3(k.scores)[m].mean(0)); ks = sorted({q for c in mids for q in range(c - 2, c + 3)})
    f.seen = dict(zip(ks, k.pool.map(lambda q: {c: f.fits(q, c, False) for c in ('own', 'pattern')}, ks, chunksize=1))); f.magnets(); f.scouts = s = f.asks(mids, f.few); per = f.pace * HOP_ON
    good = sum(0.5 * per < (d - b) / (q - p) < 2 * per for (p, b), (q, d) in zip(s, s[1:])); return f, mids, m, s, good
def jump(f, line, b):
    """(frame or None, chains heard): the chain round the guess, laid near what the line says there, then nearer."""
    laid = {}; sure = {}; tried = set(); x = np.array([f.at[c] + CLIP // 2 for c, _ in line], float); y = np.array([d for _, d in line], float); chains = 0
    def frame(b):
        if len(x) == 0: return b / f.pace
        if b <= y[0]: return x[0] - (y[0] - b) / f.pace
        if b >= y[-1]: return x[-1] + (b - y[-1]) / f.pace
        return float(np.interp(b, y, x))
    def bead(t):
        if t <= x[0]: return y[0] - (x[0] - t) * f.pace
        if t >= x[-1]: return y[-1] + (t - x[-1]) * f.pace
        return float(np.interp(t, x, y))
    o = np.argsort(x); x, y = x[o], y[o]; keep = [0]
    for i in range(1, len(x)):
        if y[i] > y[keep[-1]]: keep.append(i)
    x, y = x[keep], y[keep]; g = frame(b); back = 0
    for _ in range(6):
        c = int(np.clip(round((g - CLIP // 2) / HOP_ON), 2, f.c - 3))
        if c in tried: break
        tried.add(c); new = [q for q in range(c - 2, c + 3) if q not in laid]; chains += len(new) / 5
        for q in new:
            m = int(round(bead(f.at[q] + CLIP // 2) / HALF)) - 1; laid[q] = 1; which, got = Finder.lay(f, q, np.arange(m - BAND, m + BAND + 1), (True,)); f.laid[q] = (which, got)
        for q in range(c - 2, c + 3):
            lo = q
            while lo - 1 in laid and lo > q - 2: lo -= 1
            hi = q
            while hi + 1 in laid and hi < q + 2: hi += 1
            five = range(lo, hi + 1); out = []
            for cost in ('own', 'pattern'):
                mg, w = f.mag[cost, True], f.wide[cost, True]; got = [f.laid[z] for z in five]; t = B.chained([z[1][cost, True][0] - mg[z[0]] for z in got], [z[1][cost, True][1][:, 0] for z in got], [z[1][cost, True][1][:, 2] for z in got], B.HOP * w)[q - lo]; mid = f.laid[q][1][cost, True][1][:, 1]; i = int(np.argmin(t)); far = np.abs(mid - mid[i]) > B.REACH; out.append((int(mid[i]), float((t[far].min() - t[i]) / w) if far.any() else 0.0))
            if out[0][1] >= SURE and abs(out[0][0] - out[1][0]) <= SAME: sure[q] = out[0][0]
        s = sorted((f.at[q] + CLIP // 2, d) for q, d in sure.items())
        for (p, u), (q, v) in zip(s, s[1:]):
            if u <= b <= v and q - p <= 5 * HOP_ON and v > u:
                w = B.nail(np.ascontiguousarray(B.blur(np.ascontiguousarray(f.own[p:q + 2]))), np.ascontiguousarray(f.text.kind[u:v + 1]), np.ascontiguousarray(f.light[u:v + 1]))
                if w is None: return None, chains
                return p + 2 * int(np.searchsorted(w, b - u)), chains
        if s:
            p, u = min(s, key=lambda z: abs(z[1] - b)); g = p + (b - u) / f.pace
            if int(np.clip(round((g - CLIP // 2) / HOP_ON), 2, f.c - 3)) in tried: g += (1 if b > u else -1) * 2 * HOP_ON
        else: back += 1; g = frame(b) + (back + 1) // 2 * (1 if back % 2 else -1) * 4 * HOP_ON
    return None, chains
for every in a.every:
    t = time.time(); f, mids, m, s, good = first(k.text, every)
    r = list(k.pool.map(lambda b: jump(f, s, b), beads.tolist(), chunksize=2)); got = np.array([x is not None for x, _ in r]); miss = np.array([(x - y) / FPS if x is not None else 99 for (x, _), y in zip(r, true)]); ch = np.array([c for _, c in r]); z = np.abs(miss)
    print('  every %d min: heard %.1f%% (%.0f min), scouts sure %d of %d, steps fit %d of %d | jumps %d: within 1 s %.1f%%, to 2 s %.1f%%, further %d (over 5 s %d), no answer %d | sound a jump: %.1f min (half), %.1f (nine in ten)  [%.0f s]' % (every, 100 * m.mean(), m.sum() / 3000, len(s), len(mids), good, max(0, len(s) - 1), len(r), 100 * (z <= 1).mean(), 100 * ((z > 1) & (z <= 2)).mean(), (got & (z > 2)).sum(), (got & (z > 5)).sum(), (~got).sum(), *(2.25 * np.percentile(ch, (50, 90))), time.time() - t), flush=True)
