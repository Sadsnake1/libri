"""The pairing screen's engine (LOOP.md, step L2): the whole reading laid on the whole text, nothing learned. No text or sound is kept, only which bead lies under each frame.

  1. scouts     every two hours (at least 6 of them) a chain of 5 clips looks at the whole text, at half detail, by both costs; the scouts between, one every ten minutes, only at BAND pieces each side of the line
                between two sure ones that fit each other's pace, and at the whole text where no two such stand round them
  2. the pages  between two sure scouts that fit each other's pace a clip looks only at the pages near the line between them; where they do not fit, or there is no scout on a side, or 3 clips in a row are not
                sure, at the whole text: the costs of every piece, then the FEW cheapest laid with their beads
  3. found      by own average, magnets out, half detail, a chain of 5 (L1's way f)
     sure       at full detail, by the two costs agreeing and the chain's margin (L1's way e, both signs)
  4. islands    sure clips strung together, 3 at the least; the text of each island may come from anywhere
  5. nailed     inside an island between every two sure clips; between islands followed on from the one and back from the other, cut where that costs least"""
import time
import numpy as np
import beads as B
FPS = B.FPS; CLIP = 45 * FPS - 2; HOP_ON = CLIP // 2; HALF = int(CLIP / FPS * B.A_SECOND); EVERY = 10; NEAR = 2; BAND = 15; STRIDE = 12; LEAST_FAR = 6; FEW = 40; ASKED = 10; SURE, SAME, RUN = 4.0, 10, 3; COSTS = ('own', 'pattern')

def chain(m): return range(m - 2, m + 3)
def chains(mids): return sorted({k for m in mids for k in chain(m)})
class Finder:
    def __init__(self, scores, text, pool):
        self.s, self.text, self.pool, self.n = scores, text, pool, len(scores); self.own = B.own_costs(scores); self.at = np.arange(0, self.n - CLIP + 1, HOP_ON); self.c = len(self.at); self.p = B.count(len(text), HALF)
        self.light = B.light(text.skip); self.pace = len(text) / self.n; self.laid = {k: None for k in range(self.c)}; self.took = {}; self.work = 0.0
    def cost(self, k, cost, full):
        a = self.at[k]; c = np.ascontiguousarray(self.own[a:a + CLIP]) if cost == 'own' else B.costs(self.s[a:a + CLIP], self.text.rows); return c if full else B.blur(c)
    def skip(self, full): return self.text.skip if full else self.light
    def fits(self, k, cost, full): self.work += self.p * (1.0 if full else 0.5) / 3; return B.fits_of(self.cost(k, cost, full), self.text.kind, self.skip(full), HALF) * CLIP
    def lay(self, k, which, details=(False, True)):
        """Clip k on those pieces, by both costs."""
        which = np.unique(np.clip(which, 0, self.p - 1)); got = {}
        for full in details:
            self.work += 2 * len(which) * (1.0 if full else 0.5)
            for cost in COSTS: f, u = B.pieces(self.cost(k, cost, full), self.text.kind, self.skip(full), HALF, which); got[cost, full] = (f * CLIP, u)
        return which, got
    def magnets(self):
        """What each piece costs any clip, and the usual spread, from the scouts' own clips: at full detail from ASKED of them."""
        self.mag, self.wide = {}, {}
        for full, ks in ((False, sorted(self.seen)), (True, sorted(self.seen)[::max(1, len(self.seen) // ASKED)])):
            for cost in COSTS:
                f = np.stack([self.seen[k][cost] for k in ks] if not full else self.pool.map(lambda k: self.fits(k, cost, True), ks, chunksize=1)); rows, _ = B.spread(f); near = np.abs(np.subtract.outer(ks, ks)) <= 2
                self.mag[cost, full] = rows.mean(0); self.wide[cost, full] = float(np.median(B.unmagnet(rows, near).std(1))) if len(ks) > 5 else float(np.median(rows.std(1)))
    def place(self, k, cost, full):
        """Clip k in its chain of 5: (the bead under its middle, the margin in spreads, the piece)."""
        a = min(max(k - 2, 0), max(0, self.c - 5)); five = range(a, min(a + 5, self.c)); got = [self.laid[q] for q in five]; m, wide = self.mag[cost, full], self.wide[cost, full]
        t = B.chained([g[cost, full][0] - m[w] for w, g in got], [g[cost, full][1][:, 0] for _, g in got], [g[cost, full][1][:, 2] for _, g in got], B.HOP * wide)[k - a]; w, g = got[k - a]; mid = g[cost, full][1][:, 1]; b = int(np.argmin(t)); far = np.abs(mid - mid[b]) > B.REACH
        return int(mid[b]), float((t[far].min() - t[b]) / wide) if far.any() else 0.0, int(w[b])
    def sure_of(self, ks, full):
        """(bead under the middle, sure or not) by own average, for each clip."""
        def one(k): b, g, _ = self.place(k, 'own', full); return b, g >= SURE and abs(b - self.place(k, 'pattern', full)[0]) <= SAME
        return list(self.pool.map(one, ks, chunksize=8))
    def few(self, k):
        """The FEW cheapest pieces of the whole text for clip k by each cost, magnets out."""
        f = self.seen.get(k) or {c: self.fits(k, c, False) for c in COSTS}; self.seen[k] = f; return np.unique(np.concatenate([np.argpartition(f[c] - self.mag[c, False], min(FEW, self.p - 1))[:FEW] for c in COSTS]))
    def scout(self):
        """Scouts over the whole text. Leaves the sure ones, (clip, bead under its middle)."""
        t = time.perf_counter(); step = max(5, round(EVERY * 60 * FPS / HOP_ON)); mids = sorted(set(range(2, self.c - 2, step)) | {self.c - 3}); far = sorted(set(mids[::min(STRIDE, max(1, len(mids) // LEAST_FAR))]) | {mids[-1]}); ks = chains(far)
        self.seen = dict(zip(ks, self.pool.map(lambda k: {c: self.fits(k, c, False) for c in COSTS}, ks, chunksize=1))); self.magnets(); self.scouts = first = self.asks(far, self.few); rest = [m for m in mids if m not in far]
        band = {k: self.pages(k, BAND) for k in chains(rest)}; near = self.asks([m for m in rest if all(band[k] is not None for k in chain(m))], band.get); late = self.asks([m for m in rest if any(band[k] is None for k in chain(m))], self.few)
        self.scouts = sorted(first + near + late); self.asked, self.scouted = len(mids), len(self.seen); self.took['scouts'] = time.perf_counter() - t
    def asks(self, mids, which):
        """Scouts laid on the pieces which(clip) gives each clip of their chains: the sure ones, (clip, bead under its middle)."""
        ks = chains(mids); found = list(self.pool.map(which, ks, chunksize=1))
        for k, got in zip(ks, self.pool.map(lambda q: self.lay(q[0], q[1], (False,)), list(zip(ks, found)), chunksize=1)): self.laid[k] = got
        return [(m, b) for m, (b, s) in zip(mids, self.sure_of(mids, False)) if s]
    def pages(self, k, beside=NEAR):
        """The pieces clip k is to be laid on by the scouts, so many each side of the line, or None: the whole text."""
        before, after = [s for s in self.scouts if s[0] <= k], [s for s in self.scouts if s[0] >= k]; per = self.pace * HOP_ON; x = None
        if before and after:
            (p, b), (q, d) = before[-1], after[0]
            if p == q: x = b
            elif 0.5 * per < (d - b) / (q - p) < 2 * per: x = b + (d - b) * (k - p) / (q - p)
        elif (before or after) and abs((before[-1] if before else after[0])[0] - k) <= 2: p, b = before[-1] if before else after[0]; x = b + per * (k - p)
        if x is None: return None
        c = int(round(x / HALF)) - 1; return np.arange(max(0, c - beside), min(self.p, c + beside + 1))
    def search(self):
        t = time.perf_counter(); near = [self.pages(k) for k in range(self.c)]; self.whole = {k for k, w in enumerate(near) if w is None}
        self.laid = dict(enumerate(self.pool.map(lambda k: self.lay(k, near[k]) if near[k] is not None else None, range(self.c), chunksize=4))); self.took['pages'] = time.perf_counter() - t; t = time.perf_counter(); self.no_scouts = len(self.whole); self.again(self.whole)
        self.sure = self.sure_of(range(self.c), True); off = np.array([not s for _, s in self.sure]); edge = np.flatnonzero(np.diff(np.concatenate([[0], off.astype(int), [0]]))); runs = {k for a, b in zip(edge[::2], edge[1::2]) if b - a >= RUN for k in range(a, b)} - self.whole
        self.runs = len(runs); self.again(runs); self.whole |= runs
        if runs: self.sure = self.sure_of(range(self.c), True)
        self.found = list(self.pool.map(lambda k: self.place(k, 'own', False), range(self.c), chunksize=8)); self.took['whole text'] = time.perf_counter() - t
    def again(self, ks):
        ks = sorted(ks); few = self.pool.map(self.few, ks, chunksize=1)
        for k, got in zip(ks, self.pool.map(lambda q: self.lay(q[0], q[1] if self.laid[q[0]] is None else np.concatenate([q[1], self.laid[q[0]][0]])), list(zip(ks, few)), chunksize=1)): self.laid[k] = got
    def everything(self):
        """The full search, to compare: every clip on every piece, by both costs at both details; magnets from every clip but its neighbors."""
        t = time.perf_counter(); all_ = np.arange(self.p); self.laid = dict(enumerate(self.pool.map(lambda k: self.lay(k, all_), range(self.c), chunksize=1))); self.mag, self.wide = {}, {}; ks = np.arange(self.c); near = np.abs(ks[:, None] - ks[None]) <= 2
        for full in (False, True):
            for c in COSTS:
                rows = B.unmagnet(B.spread(np.stack([self.laid[k][1][c, full][0] for k in ks]))[0], near); self.wide[c, full] = float(np.median(rows.std(1))); self.mag[c, full] = np.zeros(self.p, np.float32)
                for k in ks: self.laid[k][1][c, full] = (rows[k], self.laid[k][1][c, full][1])
        self.sure = self.sure_of(range(self.c), True); self.found = list(self.pool.map(lambda k: self.place(k, 'own', False), range(self.c), chunksize=8)); self.whole = set(range(self.c)); self.took['full'] = time.perf_counter() - t
    def string(self):
        mid = CLIP // 2; k = np.array([k for k, (_, s) in enumerate(self.sure) if s], int); f, b = self.at[k] + mid, np.array([self.sure[q][0] for q in k], int); self.isles = [[(int(f[q]), int(b[q])) for q in i] for i in B.islands(f, b, self.pace)]; return self.isles
    def thread(self, cost):
        """The bead under every frame of the sound, by one cost, at half detail; and whether the frame lies inside an island."""
        t = time.perf_counter(); c = B.blur(self.own if cost == 'own' else B.stretch_costs(self.s, self.text.rows)); kind, light = self.text.kind, self.light; n = len(c); path, inside = np.zeros(n, np.int32), np.zeros(n, bool); I = [[(f // 2, b) for f, b in i] for i in self.isles]
        if not I: return np.repeat(path, 2), np.repeat(inside, 2)
        def hole(h):
            (f, b), (g, d) = h; o = B.nail(np.ascontiguousarray(c[f:g + 1]), np.ascontiguousarray(kind[b:d + 1]), np.ascontiguousarray(light[b:d + 1])); path[f:g + 1] = o + b if o is not None else np.linspace(b, d, g - f + 1).astype(np.int32)
        def between(h):
            (f, b), (g, d) = h; w = np.ascontiguousarray(c[f:g + 1]); on, back = B.walk(w, kind, light, b)[0], B.walk(w, kind, light, d, back=True)[0]; r = np.arange(len(w)); a, z = np.cumsum(w[r, kind[on]], dtype=np.float64), np.cumsum(w[r, kind[back]], dtype=np.float64); s = int(np.argmin(a + z[-1] - z)); path[f:g + 1] = np.where(r <= s, on, back)
        self.pool.map(between, [(a[-1], z[0]) for a, z in zip(I, I[1:])], chunksize=1); (f, b), (g, d) = I[0][0], I[-1][-1]; path[:f + 1] = B.walk(np.ascontiguousarray(c[:f + 1]), kind, light, b, back=True)[0]; path[g:] = B.walk(np.ascontiguousarray(c[g:]), kind, light, d)[0]
        self.pool.map(hole, sorted([h for i in I for h in zip(i, i[1:])], key=lambda h: h[0][0] - h[1][0]), chunksize=1)
        for i in I: inside[i[0][0]:i[-1][0] + 1] = True
        self.took['nailing, ' + cost] = time.perf_counter() - t; return np.repeat(path, 2), np.repeat(inside, 2)
    def run(self, full=False):
        self.everything() if full else (self.scout(), self.search()); self.string(); return self
def time_of(path, inside, bead):
    """The frame at which the sound comes to a bead: inside an island if it does there; None where it never comes by."""
    d = np.diff(path); hit = np.flatnonzero((path[1:] >= bead) & (path[:-1] < bead) & (d <= 3)) + 1
    if not len(hit): hit = np.flatnonzero(path == bead)[:1]
    if not len(hit): return None
    isl = hit[inside[hit]]; return int(isl[0] if len(isl) else hit[0])
