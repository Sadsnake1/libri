"""A pair from as little of its sound as tells, and the rest laid near what is known (docs/reviews/2026-12-23, Part 5: P, Q, R, T, W). Counts and seconds only; no text of any book.

  python3 beads_quick.py pair  --name A ... [--draws 50] [--jumps 60]     one pair: the samples from many places, the jumps, the rest, against the whole search
  python3 beads_quick.py wrong --out OUT --draws 50 A=book|audio|kept ...   each one's sound on the others' texts

  P  a sample is three clips; the one nearest the place being read is heard first, then those that halve the widest gap; from the third on the samples are asked after each one whether they tell; when all are heard
     and do not, each grows to five clips and they are asked once more
  Q  what a piece costs any clip at full detail is asked only of the pieces a clip is laid on, and of SPREAD pieces over the whole text for the usual spread
  R  a place is asked for with three clips, not five; those not sure near the line are looked for in the whole text
  W  a clip within CLOSE of a sure one is laid on 7 pieces, and in the band only when it is not sure there; the whole search is begun from what the parts know, in place of scouts
  T  PAUSES more pause beads after each sentence in the text that is threaded"""
import argparse, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
import beads as B
from beads_map import ASKED, BAND, CLIP, COSTS, FPS, HOP_ON, NEAR, SAME, SURE, Finder, time_of
UNIT, LEAST, MOST, HOUR, CLOSE, NARROW, SPREAD, PAUSES = 500, 6, 14, 3600 * FPS, 27, 3, 200, 12

class Parts(Finder):
    def __init__(self, scores, text, pool, near=True, narrow=True):
        super().__init__(scores, text, pool); self.near, self.narrow = near, narrow; self.heard = np.zeros((self.n + UNIT - 1) // UNIT, bool); self.line, self.seen, self.placed, self.wide, self.mag, self.fullseen, self.judged, self.once = [], {}, {}, {}, {}, None, 0, False
        many = min(max(self.n // HOUR, LEAST - 1), MOST - 1); self.mids = sorted({2 + (self.c - 5) * i // many for i in range(many + 1)})
    def hear(self, lo, hi): self.heard[max(0, lo) // UNIT:(min(self.n, hi) - 1) // UNIT + 1] = True
    def hear_chain(self, c, side): self.hear(self.at[max(0, c - side)], self.at[min(self.c - 1, c + side)] + CLIP)
    def has(self, k): return self.heard[self.at[k] // UNIT:(self.at[k] + CLIP - 1) // UNIT + 1].all()
    def judge(self):
        """How high each kind scores, by what is heard: anew once that is twice what it was."""
        if self.heard.sum() >= 2 * self.judged: self.judged = int(self.heard.sum()); self.own = B.own_costs(self.s, B.smooth3(self.s)[np.repeat(self.heard, UNIT)[:self.n]].mean(0))
    # ---------- P: the samples
    def spread(self, start):
        """The samples' order: the one nearest frame start, then the one furthest from all that went before."""
        left = list(self.mids); c = min(left, key=lambda m: abs(self.at[m] + CLIP // 2 - start)); out = [c]; left.remove(c)
        while left: c = max(left, key=lambda m: min(abs(m - o) for o in out)); out.append(c); left.remove(c)
        return out
    def tells(self, asked, side):
        self.judge(); ks = sorted({q for c in asked for q in range(c - side, c + side + 1)}); new = [k for k in ks if k not in self.seen]
        self.seen.update(zip(new, self.pool.map(lambda k: {c: self.fits(k, c, False) for c in COSTS}, new, chunksize=1))); self.halves(ks)
        for k, got in zip(ks, self.pool.map(lambda k: Finder.lay(self, k, self.few(k), (False,)), ks, chunksize=1)): self.laid[k] = got
        asked = sorted(asked); self.line = [(c, b) for c, (b, s) in zip(asked, self.pool.map(lambda c: self.stands(c, False), asked)) if s]
        for k in ks: self.laid[k] = None
        per = self.pace * HOP_ON; fit = sum(0.5 * per < (d - b) / (q - p) < 2 * per for (p, b), (q, d) in zip(self.line, self.line[1:])); n = len(self.line)
        return n >= 3 and 2 * n >= len(asked) and 4 * fit >= 3 * (n - 1)
    def begin(self, start=0, side=1):
        """(whether the samples tell, how many were heard, clips a side)."""
        order = self.spread(start); self.fullseen = None
        for j, c in enumerate(order):
            self.hear_chain(c, side)
            if side == 1 and j >= 2 and self.tells(order[:j + 1], 1): return True, j + 1, 1
        for c in order: self.hear_chain(c, 2)
        return self.tells(order, 2), len(order), 2
    def halves(self, ks):
        """magnets(), at half detail alone."""
        for cost in COSTS:
            rows, _ = B.spread(np.stack([self.seen[k][cost] for k in ks])); near = np.abs(np.subtract.outer(ks, ks)) <= 2; self.mag[cost, False] = rows.mean(0); self.wide[cost, False] = float(np.median(B.unmagnet(rows, near).std(1))) if len(ks) > 5 else float(np.median(rows.std(1)))
    # ---------- Q: what a piece costs any clip, asked where it is used
    def usual(self, which):
        """The magnets at full detail for these pieces, by clips of the samples; the first time the usual spread too, by pieces over the whole text."""
        if self.fullseen is None:
            ks = sorted(self.seen); self.fullseen = ks = ks[::max(1, len(ks) // ASKED)]; near = np.abs(np.subtract.outer(ks, ks)) <= 2; some = np.unique(np.linspace(0, self.p - 1, SPREAD).round().astype(int)) if self.near else np.arange(self.p)
            for cost in COSTS:
                f = np.stack(self.pool.map(lambda k: B.pieces(self.cost(k, cost, True), self.text.kind, self.text.skip, 554, some)[0] * CLIP, ks, chunksize=1)); rows, _ = B.spread(f)
                self.wide[cost, True] = float(np.median(B.unmagnet(rows, near).std(1))) if len(ks) > 5 else float(np.median(rows.std(1))); self.mag[cost, True] = np.full(self.p, np.nan, np.float32); self.mag[cost, True][some] = f.mean(0)
        new = [q for q in np.unique(which) if np.isnan(self.mag['own', True][q])]
        if new:
            self.work += 2 * len(new) * len(self.fullseen)
            for cost in COSTS: self.mag[cost, True][new] = np.stack(self.pool.map(lambda k: B.pieces(self.cost(k, cost, True), self.text.kind, self.text.skip, 554, np.array(new))[0] * CLIP, self.fullseen, chunksize=1)).mean(0)
    # ---------- a clip's place, among those laid
    def stands(self, k, full):
        lo = hi = k
        while lo > max(0, k - 4) and self.laid[lo - 1] is not None: lo -= 1
        while hi < min(self.c - 1, k + 4) and self.laid[hi + 1] is not None: hi += 1
        a = min(max(k - 2, lo), max(lo, hi - 4)); got = [self.laid[q] for q in range(a, min(a + 4, hi) + 1)]; out = []
        for cost in COSTS:
            m, wide = self.mag[cost, full], self.wide[cost, full]; t = B.chained([g[cost, full][0] - m[w] for w, g in got], [g[cost, full][1][:, 0] for _, g in got], [g[cost, full][1][:, 2] for _, g in got], B.HOP * wide)[k - a]; mid = got[k - a][1][cost, full][1][:, 1]; b = int(np.argmin(t)); far = np.abs(mid - mid[b]) > B.REACH; out.append((int(mid[b]), float((t[far].min() - t[b]) / wide) if far.any() else 0.0))
        return out[0][0], out[0][1] >= SURE and abs(out[0][0] - out[1][0]) <= SAME
    # ---------- the line, and what is laid near it
    def fit(self, a, b): d = (b[1] - a[1]) / (self.pace * HOP_ON * max(1, b[0] - a[0])); return 0.5 < d < 2
    def bead(self, c):
        before, after = [x for x in self.line if x[0] <= c][-1:], [x for x in self.line if x[0] >= c][:1]; per = self.pace * HOP_ON
        if not before or not after: (p, b), = before or after; return b + per * (c - p)
        (p, b), (q, d) = before[0], after[0]; return b if p == q else b + (d - b) * (c - p) / (q - p) if self.fit(before[0], after[0]) else None
    def frame(self, bead):
        for a, b in zip(self.line, self.line[1:]):
            if a[1] <= bead <= b[1] and self.fit(a, b): return self.at[0] + (a[0] + (bead - a[1]) * (b[0] - a[0]) / (b[1] - a[1])) * HOP_ON + CLIP // 2
        p, b = min(self.line, key=lambda x: abs(x[1] - bead)); return min(max(0, (p + (bead - b) / (self.pace * HOP_ON)) * HOP_ON + CLIP // 2), self.n - 1)
    def round(self, bead, beside): c = int(round(bead / 554)) - 1; return np.arange(max(0, c - beside), min(self.p, c + beside + 1))
    def lay_on(self, ks, which):
        if not ks: return
        ws = [which(k) for k in ks]; self.usual(np.concatenate(ws))
        for k, got in zip(ks, self.pool.map(lambda q: Finder.lay(self, *q, (True,)), list(zip(ks, ws)), chunksize=1)): self.laid[k] = got
    def more(self, asked=False):
        """Lays the clips heard since the last time. asked: for a place asked for, those not sure near the line are laid on the FEW of the whole text too, for far from a sample the line may be off by more than the band."""
        self.judge(); fresh = [k for k in range(self.c) if self.laid[k] is None and self.has(k)]; at = [c for c, _ in self.line]; band = lambda side: lambda k: self.round(self.bead(k), side) if self.bead(k) is not None and len(self.round(self.bead(k), side)) else self.few(k)
        close = lambda k: self.bead(k) is not None and any(abs(k - c) <= CLOSE for c in at); slim = [k for k in fresh if self.narrow and self.once and close(k)]; self.lay_on(slim, band(NARROW)); self.lay_on([k for k in fresh if k not in set(slim)], band(BAND))
        self.lay_on([k for k, (_, s) in zip(slim, self.pool.map(lambda k: self.stands(k, True), slim, chunksize=8)) if not s], band(BAND))
        if asked: self.lay_on([k for k, (_, s) in zip(fresh, self.pool.map(lambda k: self.stands(k, True), fresh, chunksize=8)) if not s], lambda k: np.union1d(self.few(k), self.laid[k][0]))
        self.once = True; again = sorted({q for k in fresh for q in range(max(0, k - 4), min(self.c, k + 5)) if self.laid[q] is not None})
        self.placed.update(zip(again, self.pool.map(lambda k: self.stands(k, True), again, chunksize=8))); self.sure = [self.placed.get(k, (0, False)) for k in range(self.c)]; self.string(); s = {f: b for i in self.isles for f, b in i}
        if s: self.line = [((f - CLIP // 2) // HOP_ON, b) for f, b in sorted(s.items())]
    # ---------- R: a place asked for
    def nailed(self, bead):
        """The frame the bead is read at, inside what is heard and believed."""
        for i in self.isles:
            for (f, b), (g, d) in zip(i, i[1:]):
                if b <= bead <= d and self.heard[f // UNIT:g // UNIT + 1].all():
                    w = B.nail(np.ascontiguousarray(B.blur(np.ascontiguousarray(self.own[f:g + 2]))), np.ascontiguousarray(self.text.kind[b:d + 1]), np.ascontiguousarray(self.light[b:d + 1]))
                    if w is not None: return f + 2 * int(np.searchsorted(w, bead - b))
        return None
    def ask(self, bead, side):
        """(its frame or None, minutes heard for it)."""
        before = self.heard.sum(); got = self.nailed(bead); tries = 0
        while got is None and tries < 6:
            c = int(round((self.frame(bead) - CLIP // 2) / HOP_ON)); had = self.heard.sum()
            for d, s in ((0, side), (0, 2), (3, 2), (-3, 2)):
                self.hear_chain(min(max(c + d, 2), self.c - 3), s)
                if self.heard.sum() > had: break
            else: break
            tries += 1; self.more(self.near); got = self.nailed(bead)
        return got, (self.heard.sum() - before) * UNIT / 3000
    # ---------- W2: the whole search, begun from the parts
    def whole(self):
        self.own = B.own_costs(self.s); self.scouts = self.line; near = [self.pages(k) for k in range(self.c)]; self.laid = [None] * self.c; lost = [k for k in range(self.c) if near[k] is None]; few = dict(zip(lost, self.pool.map(self.few, lost, chunksize=1))); self.lay_on(list(range(self.c)), lambda k: near[k] if near[k] is not None else few[k])
        self.sure = list(self.pool.map(lambda k: self.stands(k, True), range(self.c), chunksize=8)); off = np.array([not s for _, s in self.sure]); edge = np.flatnonzero(np.diff(np.concatenate([[0], off.astype(int), [0]]))); runs = [k for a, b in zip(edge[::2], edge[1::2]) if b - a >= 3 for k in range(a, b) if near[k] is not None]
        if runs: few = dict(zip(runs, self.pool.map(self.few, runs, chunksize=1))); self.lay_on(runs, lambda k: np.union1d(few[k], near[k])); self.sure = list(self.pool.map(lambda k: self.stands(k, True), range(self.c), chunksize=8))
        self.string(); return self

# ---------- T: longer pauses
def paused(text, more=PAUSES):
    """The text with more pause beads after each sentence, and the place in it of each of its own."""
    ends = np.array([e - 1 for e in list(text.starts[1:]) + [len(text)]]); ends = ends[text.kind[ends] == text.kind[ends[-1]]]; add = np.zeros(len(text), int); add[ends] = more; own = np.arange(len(text)) + np.concatenate([[0], np.cumsum(add)[:-1]]); long = np.repeat(np.arange(len(text)), 1 + add); new = B.Text.__new__(B.Text); new.kind, new.skip, new.rows = np.ascontiguousarray(text.kind[long]), np.ascontiguousarray(text.skip[long]), text.rows; return new, own, long
def threaded(f, more=0):
    if not more: return f.thread('own')
    was, isles, light = f.text, f.isles, f.light; f.text, own, back = paused(was, more); f.light = B.light(f.text.skip); f.isles = [[(a, int(own[b])) for a, b in i] for i in isles]; path, inside = f.thread('own'); f.text, f.isles, f.light = was, isles, light; return back[path].astype(np.int32), inside

def told(k, path, inside):
    m = np.array([99.0 if x is None else x / FPS - t for x, t in ((time_of(path, inside, int(k.text.starts[i])), t) for i, t in zip(k.sent, k.sec))]); a = np.abs(m); return a, 'within 0.3 s %.1f%%, 1 s %.1f%%, to 2 s %.1f%%, further %d (over 5 s %d); half within %.2f s, nine in ten %.2f' % (100 * (a <= .3).mean(), 100 * (a <= 1).mean(), 100 * ((a > 1) & (a <= 2)).mean(), (a > 2).sum(), (a > 5).sum(), *np.percentile(a, (50, 90)))
def draws(scores, text, pool, n):
    """How many of n beginnings tell, and after how many samples. The samples' own places move by up to half a step between draws."""
    r = np.random.default_rng(7); out = []; sure = 0; t = time.time()
    for _ in range(n):
        f = Parts(scores, text, pool); step = (f.c - 5) / max(1, len(f.mids) - 1); f.mids = sorted({int(np.clip(m + r.uniform(-.5, .5) * step, 2, f.c - 3)) for m in f.mids}); ok, heard, side = f.begin(int(r.integers(f.n))); out.append((ok, heard, side)); sure = max(sure, len(f.line)) if not ok else sure
    ok = [h for o, h, s in out if o and s == 1]; return 'told %d of %d (%d by threes, after %.1f samples in the middle, %d at the most; %d by fives); of those not told the most sure samples %d  [%.1f s each]' % (sum(o for o, _, _ in out), n, len(ok), np.median(ok) if ok else 0, max(ok, default=0), sum(o and s == 2 for o, _, s in out), sure, (time.time() - t) / n)

def pair(a):
    from beads_pairs import Book
    k = Book(a, a.threads); k.hear(k.model(0)); print('%s: %.1f h, %d known places' % (a.name, len(k.g) / 180000, len(k.sent)), flush=True); r = np.random.default_rng(5); some = r.permutation(len(k.sent))[:a.jumps]
    if a.draws: print('  draws: ' + draws(k.scores, k.text, k.pool, a.draws), flush=True)
    for name, side, near, narrow in (('as it was', 2, False, False), ('quicker', 1, True, True)):
        t = time.time(); f = Parts(k.scores, k.text, k.pool, near, narrow); start = int(.4 * f.n); ok, heard, s = f.begin(start, side); w0 = f.work; m0 = f.heard.sum() * UNIT / 3000; print('  %s: %s after %d samples of %d, %d sure, %.0f min heard, %.1f s' % (name, 'told' if ok else 'NOT told', heard, len(f.mids), len(f.line), m0, time.time() - t), flush=True)
        if not ok: continue
        f.more(); got = [(f.ask(int(k.text.starts[k.sent[i]]), side), k.sec[i]) for i in some]; z = np.array([99.0 if x is None else abs(x / FPS - s) for (x, _), s in got]); print('    jumps %d: within 1 s %d, to 2 s %d, further %d (over 5 s %d), none %d; heard %.1f min a jump, the most %.1f' % (len(z), (z <= 1).sum(), ((z > 1) & (z <= 2)).sum(), ((z > 2) & (z < 99)).sum(), ((z > 5) & (z < 99)).sum(), (z == 99).sum(), np.mean([m for (_, m), _ in got]), max(m for (_, m), _ in got)), flush=True)
        t = time.time(); w = f.work; 
        for c in f.mids: f.hear_chain(c, side)
        f.more()
        for lo in range(0, f.n, 30000): f.hear(lo, lo + 30000); f.more()
        path, inside = threaded(f); a1, said = told(k, path, inside); print('    the rest: %.0f s, the work %.0f | %s, believed %.1f%%' % (time.time() - t, f.work - w, said, 100 * inside.mean()), flush=True)
        if name == 'quicker':
            t = time.time(); w = f.work; f.whole(); path, inside = threaded(f); a2, said = told(k, path, inside); print('    the whole begun from the parts: %.0f s, the work %.0f; sure %d, islands %d | %s, believed %.1f%%' % (time.time() - t, f.work - w, sum(s for _, s in f.sure), len(f.isles), said, 100 * inside.mean()), flush=True)
            for more in (8, 12, 18): print('    %d more pause beads: %s' % (more, told(k, *threaded(f, more))[1]), flush=True)
    t = time.time(); f = Finder(k.scores, k.text, k.pool).run(); p2, in2 = threaded(f); print('  the whole search as it was: %.0f s, the work %.0f; sure %d, islands %d | %s, believed %.1f%%' % (time.time() - t, f.work, sum(s for _, s in f.sure), len(f.isles), told(k, p2, in2)[1], 100 * in2.mean())); b = inside & in2; print('    beside it, the whole begun from the parts: %d of %d moments over a second off where both believe' % ((np.abs(path - p2)[b] > 14).sum() // 2, len(p2) // 2)); print('    8, 12 more pause beads there: ' + ' || '.join(told(k, *threaded(f, m))[1] for m in (8, 12)))
def wrong(a):
    from beads_pairs import Book
    K = {}; asked = [x.split('>') for x in a.only.split(',')]
    for p in a.pairs:
        n, v = p.split('='); book, audio, kept = v.split('|'); K[n] = Book(argparse.Namespace(name=n, book=book, audio=audio, kept=kept, out=a.out, tag=a.tag), a.threads); K[n].hear(K[n].model(0))
    for s, t in asked: print('the sound of %s on the text of %s: %s' % (s, t, draws(K[s].scores, K[t].text, K[s].pool, a.draws)), flush=True)

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('pair', 'wrong')); ap.add_argument('pairs', nargs='*'); [ap.add_argument(x) for x in ('--name', '--book', '--audio', '--kept')]; ap.add_argument('--out', required=True); ap.add_argument('--only', default='A>E,A>B,E>A,E>B,B>A,B>E'); ap.add_argument('--tag', default='-s'); ap.add_argument('--threads', type=int, default=4); ap.add_argument('--draws', type=int, default=50); ap.add_argument('--jumps', type=int, default=60); a = ap.parse_args(); globals()[a.what](a)
