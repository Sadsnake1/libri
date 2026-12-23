"""The beads on the real pairs, measured by the voice's pairing (engine/pairs.py's truth). Counts, shares and seconds only; no text of any book.

  python3 beads_pairs.py jumps --name A --book B --audio A --kept KEPT --out OUT --frames J90.npz [J30.npz] [--tag=-s] [--threads 4]

What the frame engine left is read from OUT: g-A.npy (the sound's numbers), truth-A.npz (the known places), state-A-s.npz (its model and its way
after each round).
jumps (step B1): the very jumps J0 asked (a stretch of 30 s, its middle 10 s before and 10 s after each known place), with J0's guess, by the start model and by the model
after each of the frame engine's rounds. Beads have 370 either side of the guess, about 30 s of text; and 1,110, as much text as J0's 90 s. --frames: J0's own answers to them.
search (step B2): the same known places, over 200 clips of 30, 45 and 60 s a pair, each searched for in the WHOLE book with no guess, by the start model and by the model after two rounds. Its signs: the
rival at 1, 2 and 3%; two searches (the second clip half a clip later); both; and frames: the clip's middle 30 s laid by the frame engine on 90 s of text either side of where the
beads put it, agreeing to half a second. And whether repeated text is what brings the rival near: the text's own beads, as a perfect reading would sound, searched for in the book.
follow (step B3): from one believed jump a chapter (the audiobook's own marks; a mark over an hour is cut each 30 minutes) forward to the chapter's end and back to its beginning; then the whole book forward
from its first believed jump, and back from its last. The known places reached, with 10 and 30 s of look-ahead and 2 minutes. hole: into the minutes the search could not place, from the believed jump
before them and from the one after them (--hole 301 373), and where the two meet. steps: where the text and the sound part: the whole book asked with no guess every minute by the learned model, the
sudden steps between the believed answers, and where following first leaves them.
A jump by beads is believed when a second one, half a stretch later with a guess of its own, agrees; J0's when its path keeps off the walls. Right within 1 s, near 1 to 2, lost more."""
import argparse, os, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
import beads as B
sys.path.insert(0, os.path.join(os.path.dirname(B.HERE), 'model'))
from hear import FPS, Hearing
from rounds import STRETCH, TAKE, Engine, Span
from route import Routed, carried
from letters import KINDS

def grades(miss, take):
    """Percent right, near and lost, each believed and not."""
    m, t = np.abs(np.array(miss, float)), np.array(take, bool); return [(100 * (w & t).mean(), 100 * (w & ~t).mean()) for w in (m <= 1, (m > 1) & (m <= 2), m > 2)]
def told(g): return ' | '.join('%s %5.1f (%4.1f + %4.1f)' % (w, a + b, a, b) for w, (a, b) in zip(('right', 'near', 'lost'), g))

class Book:
    """A pair: its beads, its sound's numbers, its known places, and what the frame engine's rounds left."""
    def __init__(self, a, threads=4):
        from collect import Pair
        f = lambda n: os.path.join(a.out, n); self.pair = Pair(a.book, a.audio, a.kept); self.g = np.load(f('g-%s.npy' % a.name)); T = np.load(f('truth-%s.npz' % a.name))['rows']; self.sent, self.sec = T[:, 0].astype(int), T[:, 1]
        self.state = np.load(f('state-%s.npz' % (a.name + a.tag))); self.held = dict(zip(KINDS, np.load(f('start-made.npz'))['held'].tolist())); self.text = B.Text(self.pair.sents, sentences=True); self.pool = ThreadPool(threads); self.picture = Span.of(0, int(self.pair.dur * FPS) - 2, self.pair.sents, self.held, None, True)
    def model(self, r): d = self.state; return Hearing([(d['w%d_%d' % (i, r)], d['b%d_%d' % (i, r)]) for i in range(3)], d['mean'], d['sd'])
    def hear(self, model): self.scores = B.scores(model.hears(self.g), self.text.kinds)
    def cost(self, a, b): return B.costs(self.scores[a:b], self.text.rows)
    def way(self, r): d = self.state; return Routed(self.picture, d['way_%d' % r] if 'way_%d' % r in d.files else d['got_%d' % r][d['k_%d' % r], :2])
    def nearer(self, way):
        """The guess in beads: frame of the sound to bead of the book."""
        row = np.concatenate([self.picture.picture.starts, [len(self.picture.picture)]]); bead = np.concatenate([self.text.starts, [len(self.text)]]); return lambda f: int(np.interp(way.guess(f), row, bead))

def jumps(a):
    t0 = time.time(); k = Book(a, a.threads); n = STRETCH; half = n // 2; end = len(k.g) - n; asked = [(i, t * FPS, min(max(int(round((t + o - 15) * FPS)), 0), end)) for i, t in zip(k.sent, k.sec) for o in (-10, 10)]
    print('%s: %.1f h, %d beads, %d a second of sound; %d jumps' % (a.name, len(k.g) / 180000, len(k.text), round(len(k.text) / len(k.g) * FPS), len(asked)), flush=True); frames = [np.load(f) for f in a.frames]; left = {}
    for r in range(3):
        k.hear(k.model(r)); near = k.nearer(k.way(r)); off = np.array([abs(int(k.text.starts[i]) - near(f)) for i, f, _ in asked]); print(' round %d: the guess has the place within 370 beads for %d of them, within 1,110 for %d' % (r, (off < 370).sum(), (off < 1110).sum()))
        for name in ('j_90_%d' % r, 'j_30_%d' % r):
            for d in frames:
                if name in d.files: j = d[name]; print('  frames, %s s of text each side   %s' % (name[2:4], told(grades(j[:, 1], j[:, 2] < TAKE)))); left[name] = j[:, 1]
        for reach in (370, 1110):
            def one(j):
                i, f, lo = j; at = lambda x: B.find(k.cost(x, x + n), k.text, near(x + half), reach)[0]; first = at(lo); g = lo + half if lo + half <= end else lo - half; second = at(g); hit = B.reached(first, int(k.text.starts[i])); return 99.0 if hit is None else (lo + hit - f) / FPS, B.agree(first, second) if g > lo else B.agree(second, first)
            miss, two = (np.array(x) for x in zip(*k.pool.map(one, asked, chunksize=4))); print('  beads, %5d each side             %s' % (reach, told(grades(miss, two))), flush=True); left['b_%d_%d' % (reach, r)] = np.stack([miss, two], 1)
        if r == 0:
            c = k.cost(100000, 100000 + n); s = Span(0, len(k.g), k.picture.picture); line = []
            for reach in (370, 1110): t = time.perf_counter(); [B.find(c, k.text, 20000, reach) for _ in range(30)]; line.append('beads on %d %.1f' % (2 * reach, 1000 * (time.perf_counter() - t) / 30))
            for reach in (30, 90): e = Engine(k.g[:200000], [Span.of(0, len(k.g), k.pair.sents, k.held)], k.model(0), reach=reach * FPS); f = min(150000, len(e.sound) - n); t = time.perf_counter(); [e.place(0, f) for _ in range(5)]; line.append('frames on %d s %.1f' % (2 * reach, 1000 * (time.perf_counter() - t) / 5)); e.pool.close()
            print('  a laying, ms, one thread: ' + ', '.join(line))
    # Which way the near and lost ones lie, and whether the sound itself (pause.py's `begins`, the loudest rise within 1.6 s, which no model heard) sides with the beads.
    from pause import begins
    m = left['b_370_2'][:, 0]; own = np.array([begins(k.g[:, 22], int(round(f))) - f for _, f, _ in asked]) / FPS; off = (np.abs(m) > 1) & (np.abs(m) < 4); print('  after 2 rounds, 1 to 4 s off: %d, of them later than the yardstick %d; the rise in the sound lies nearer the beads than the yardstick at %d. All jumps against the rise: %s' % (off.sum(), (off & (m > 0)).sum(), (off & (np.abs(own - m) < np.abs(own))).sum(), told(grades(m - own, left['b_370_2'][:, 1]))))
    fr = left.get('j_90_2'); fr is not None and print('  lost by beads and not by frames %d, by frames and not by beads %d' % (((np.abs(m) > 2) & (fr <= 2)).sum(), ((np.abs(m) <= 2) & (fr > 2)).sum()))
    np.savez(os.path.join(a.out, 'beads-b1-%s.npz' % a.name), **left); print('  %.0f s' % (time.time() - t0))

def signs(margin, two, frames=None):
    """The signs of B2, by name: which clips each believes."""
    out = {'the rival at %d%%' % (100 * m): margin >= m for m in (0.01, 0.02, 0.03)}; out['two searches agree'] = two; out.update({'both, the rival at %d%%' % (100 * m): two & (margin >= m) for m in (0.01, 0.02, 0.03)})
    if frames is not None: out.update({'frames agree': frames, 'two searches and frames': two & frames, 'all three, the rival at 1%': two & frames & (margin >= 0.01)})
    return out
def perfect(text, bead, n, hold=4):
    """The costs of a clip that says exactly the n beads round a bead, hold frames each: how near does the text's own likeness elsewhere come?"""
    a = min(max(0, bead - n // 2), len(text) - n); k = text.kind[np.repeat(np.arange(a, a + n), hold)]; r = text.rows; return np.ascontiguousarray(np.sqrt(((r[k][:, None] - r[None]) ** 2).sum(2)), np.float32)
def search(a):
    from rounds import lay
    t0 = time.time(); k = Book(a, a.threads); per = next(o for o in ((-10, 10), (-10, 0, 10), (-10, -4, 4, 10)) if len(o) * len(k.sent) >= 200 or len(o) == 4); pic = Span.of(0, len(k.g), k.pair.sents, k.held).picture; rows, left = [], {}
    print('%s: %d beads, %d known places, %d clips of each length' % (a.name, len(k.text), len(k.sent), len(per) * len(k.sent)), flush=True); to_row = lambda bead: float(np.interp(bead, k.text.starts, pic.starts))
    for r in (0, 2):
        heard = k.model(r).hears(k.g); k.scores = B.scores(heard, k.text.kinds); print(' the start' if r == 0 else ' after two rounds')
        for seconds in (30, 45, 60):
            n = seconds * FPS - 2; half = n // 2; end = len(k.g) - n
            def one(j):
                i, t, o = j; lo = min(max(int(round((t + o * seconds / 30 - seconds / 2) * FPS)), 0), end); g = lo + half if lo + half <= end else lo - half; first, margin, _ = B.search(k.cost(lo, lo + n), k.text); second, _, _ = B.search(k.cost(g, g + n), k.text); hit = B.reached(first, int(k.text.starts[i])); same = -1.0
                if seconds == 45:
                    m = lo + half - STRETCH // 2; mine = np.array([to_row(b) for b in first[m - lo + 375:m - lo + STRETCH - 375:50]]); c = int(np.median(mine)); w0, w1 = max(0, c - 4500 - 749), min(len(pic), c + 4500 + 749); path, _ = lay(heard[m:m + STRETCH], pic.rows[w0:w1]); same = float(np.median(np.abs(path[375:STRETCH - 375:50] + w0 - mine)) <= 25)
                return 99.0 if hit is None else (lo + hit - t * FPS) / FPS, margin, B.agree(first, second) if g > lo else B.agree(second, first), same, i
            t1 = time.time(); R = np.array(k.pool.map(one, [(i, t, o) for i, t in zip(k.sent, k.sec) for o in per], chunksize=1), float); left['s_%d_%d' % (seconds, r)] = R; g = grades(R[:, 0], np.ones(len(R), bool)); lost = np.abs(R[:, 0]) > 2; right = np.abs(R[:, 0]) <= 1
            print('  %d s clips: right %.1f near %.1f lost %.1f (%.0f s)' % (seconds, g[0][0], g[1][0], g[2][0], time.time() - t1))
            for w, take in signs(R[:, 1], R[:, 2] > 0, R[:, 3] > 0 if seconds == 45 else None).items(): print('    %-26s %s | lost believed %d of %d, 1 in %s; right believed %.0f%%' % (w, told(grades(R[:, 0], take)), (lost & take).sum(), lost.sum(), '%.0f' % (take.sum() / (lost & take).sum()) if (lost & take).any() else '-', 100 * take[right].mean() if right.any() else 0), flush=True)
            np.savez(os.path.join(a.out, 'beads-b2-%s.npz' % a.name), **left)
    def alike(i):
        """What the best place elsewhere costs a frame when the text round a known place is read perfectly (its own place costs nothing): near 0 where the book says it twice."""
        c = perfect(k.text, int(k.text.starts[i]), int(45 * B.A_SECOND)); _, _, fits = B.search(c, k.text); w = int(np.argmin(fits)); return float(fits[np.abs(np.arange(len(fits)) - w) >= 2].min())
    own = np.array(k.pool.map(alike, k.sent, chunksize=1)); mid = np.median(own); R = left['s_45_2']; its = np.repeat(own, len(per)); right = np.abs(R[:, 0]) <= 1; weak = right & (R[:, 1] < 0.01)
    print('  repeated text: the text round a known place, 45 s, read perfectly costs elsewhere %.2f a frame (middle), %.2f at the least; under half the middle at %d of %d places' % (mid, own.min(), (own < mid / 2).sum(), len(own)))
    print('  right clips of 45 s after two rounds whose rival is under 1%% dearer: %d of %d%s; likeness and rival go together by %.2f (0 not at all, 1 wholly)' % (weak.sum(), right.sum(), ', their text %.2f elsewhere, the others %.2f' % (np.median(its[weak]), np.median(its[right & ~weak])) if weak.any() else '', np.corrcoef(its[right], R[right, 1])[0, 1])); left['alike'] = own; np.savez(os.path.join(a.out, 'beads-b2-%s.npz' % a.name), **left); print('  %.0f s' % (time.time() - t0))
def speed(a):
    """What one search costs, on one thread with nothing beside it."""
    k = Book(a, 1); k.hear(k.model(0))
    for w, hi in (('30 minutes of text', int(1800 * B.A_SECOND)), ('the whole book, %d beads' % len(k.text), len(k.text))):
        for s in (30, 45, 60): n = s * FPS - 2; c = k.cost(100000, 100000 + n); t = time.perf_counter(); [B.search(c, k.text, 0, hi) for _ in range(5)]; print('  %s, %s, %d s clip: %.0f ms, %.1f MB beside the text (%.1f MB)' % (a.name, w, s, 200 * (time.perf_counter() - t), (n * 2 * int(n / FPS * B.A_SECOND) + 4 * n * 7 + 32 * int(n / FPS * B.A_SECOND)) / 1e6, len(k.text) * 5 / 1e6), flush=True)

CLIP = 45 * FPS - 2
def sure(k, lo):
    """The clip at frame lo searched for in the whole book, and the next, half a clip later: the bead under lo's first frame when both signs believe it (two agree, the rival at 2%), else None."""
    first, margin, _ = B.search(k.cost(lo, lo + CLIP), k.text)
    if margin < B.RIVAL: return None
    g = lo + CLIP // 2; return int(first[0]) if B.agree(first, B.search(k.cost(g, g + CLIP), k.text)[0]) else None
def first_sure(k, lo, hi, step=30 * FPS):
    """The first believed jump from frame lo on, wholly before hi (step under 0: the last one before lo, back to hi): (frame, bead), or None; and how many were asked."""
    n = 0; room = CLIP + CLIP // 2; f = lo if step > 0 else lo - room
    while (f + room <= hi) if step > 0 else (f >= hi):
        n += 1; b = sure(k, f)
        if b is not None: return (f, b), n
        f += step
    return None, n
def chapters(marks, n):
    """The frames each chapter of the sound begins at, and the end."""
    out = [0]
    for m in marks: parts = max(1, int(np.ceil(m / 1800))) if m > 3600 else 1; out += [out[-1] + m * FPS / parts * (i + 1) for i in range(parts)]
    out = [int(x) for x in out if x < n - 60 * FPS]; return (out if len(out) > 1 else list(range(0, n - 60 * FPS, 1800 * FPS))) + [n]
def passed(out, lo, bead):
    """The frame of the sound at which a followed stretch that begins at frame lo first stands on a bead or past it, or None."""
    return lo + int(np.argmax(out >= bead)) if len(out) and out[0] <= bead <= out.max() else None
def misses(k, out, lo, which):
    """Seconds each known place is off in a followed stretch; 99 where it never came by."""
    return np.array([99.0 if f is None else f / FPS - k.sec[i] for i in which for f in [passed(out, lo, int(k.text.starts[k.sent[i]]))]])
def plain(m): g = grades(m, np.ones(len(m), bool)); return 'right %5.1f | near %5.1f | lost %5.1f' % tuple(x[0] for x in g)
def derailed(m, sec):
    """In the order followed: how often it lost the way and found it again, and where it lost it for good."""
    bad = np.abs(m) > 2; back = int((bad[:-1] & ~bad[1:]).sum()); ok = np.flatnonzero(~bad); last = ok[-1] if len(ok) else -1
    return 'lost and found again %d times; %s' % (back, 'on the way at the last place' if last == len(m) - 1 else 'lost for good after minute %.0f, %d places on' % (sec[last] / 60 if last >= 0 else sec[0] / 60, len(m) - 1 - last))
AHEADS = ((10, 'look-ahead 10 s'), (30, 'look-ahead 30 s'), (120, 'look-ahead 2 min'))
def follow(a):
    t0 = time.time(); k = Book(a, a.threads); ch = chapters(k.pair.marks, len(k.g)); order = np.argsort(k.sec); f = k.sec * FPS; left = {}; kind, skip = k.text.kind, k.text.skip
    print('%s: %.1f h, %d known places, %d chapters, %d of them with a known place' % (a.name, len(k.g) / 180000, len(f), len(ch) - 1, len(np.unique(np.searchsorted(ch, f, 'right')))), flush=True)
    for r in (0, 2):
        k.hear(k.model(r)); cost = B.stretch_costs(k.scores, k.text.rows); t = time.time(); jump = k.pool.map(lambda c: first_sure(k, *c), [(x + 5 * FPS, y) for x, y in zip(ch, ch[1:])], chunksize=1)
        print(' %s\n  one jump a chapter: %d of %d chapters gave a believed one, after %.1f asked (middle %.0f, most %d); %.0f s' % ('the start' if r == 0 else 'after two rounds', sum(j is not None for j, _ in jump), len(jump), np.mean([n for _, n in jump]), np.median([n for _, n in jump]), max(n for _, n in jump), time.time() - t), flush=True)
        def chapter(c, ahead, stood=False):
            (j, _), x, y = c; which = [i for i in order if x <= f[i] < y]
            if not which: return []
            if j is None: return [(i, np.nan) for i in which]
            fore, back = B.walk(cost[j[0]:y], kind, skip, j[1], ahead * FPS), B.walk(cost[x:j[0] + 1], kind, skip, j[1], ahead * FPS, back=True); s = int(stood); return list(zip(which, misses(k, np.concatenate([back[s][:-1], fore[s]]), x, which)))
        for ahead, name in ((10, 'none'),) + AHEADS:
            got = [m for c in k.pool.map(lambda c: chapter(c, ahead, name == 'none'), list(zip(jump, ch, ch[1:])), chunksize=1) for m in c]; m = np.array([x for _, x in got]); none = np.isnan(m); m[none] = 99; left['chapter_%s_%d' % (name if name == 'none' else ahead, r)] = np.array(got)
            print('    by chapters, %-16s %s%s' % ('no look-ahead' if name == 'none' else name, plain(m), ' (%d places in chapters with no believed jump)' % none.sum() if none.any() else ''), flush=True)
        sures = [j for j, _ in jump if j is not None]; one = sures[0]; last = sures[-1]
        ways = [('forward from minute %.0f' % (one[0] / 3000), lambda ah: (B.walk(cost[one[0]:], kind, skip, one[1], ah * FPS)[0], one[0]), [i for i in order if f[i] >= one[0]]), ('back from minute %.0f' % (last[0] / 3000), lambda ah: (B.walk(cost[:last[0] + 1], kind, skip, last[1], ah * FPS, back=True)[0], 0), [i for i in order if f[i] <= last[0]][::-1])]
        for (w, go, which), (ahead, name) in [(w, x) for w in ways for x in AHEADS]: m = misses(k, *go(ahead), which); left['%s_%d_%d' % (w.split()[0], ahead, r)] = m; print('    the whole book %-24s %-16s %s | %s' % (w, name, plain(m), derailed(m, k.sec[which])), flush=True)
        if r == 0: c = cost[:180000 if len(cost) > 180000 else len(cost)]; line = []; [(lambda t: (B.walk(c, kind, skip, 100, x * FPS), line.append('%s %.2f s' % (name, (time.perf_counter() - t) * 180000 / len(c)))))(time.perf_counter()) for x, name in AHEADS]; print('  an hour of sound followed, one thread: ' + ', '.join(line))
        np.savez(os.path.join(a.out, 'beads-b3-%s.npz' % a.name), jumps=np.array([(j or (-1, -1)) + (n,) for j, n in jump]), **left)
    print('  %.0f s' % (time.time() - t0))
def hole(a):
    """Into the minutes the search could not place, from the sure place before them and from the sure place after them. Nothing knows the truth between the known places: what tells is whether the two
    ways meet, the known places there, and the believed searches of the learned model, one asked every minute."""
    k = Book(a, a.threads); A, Z = (int(x * 60 * FPS) for x in a.hole); kind, skip = k.text.kind, k.text.skip; f = k.sec * FPS; asked = list(range(A, Z, 60 * FPS)); per = len(k.text) / len(k.g) * FPS * 60
    k.hear(k.model(2)); told_ = [(x, b) for x, b in zip(asked, k.pool.map(lambda x: sure(k, x), asked, chunksize=1)) if b is not None]; print('%s, minutes %d to %d: %d of %d searches there are believed by the learned model' % (a.name, *a.hole, len(told_), len(asked)), flush=True)
    for r in (0, 2):
        k.hear(k.model(r)); b0 = first_sure(k, A, max(0, A - 3600 * FPS), -30 * FPS)[0]; b1 = first_sure(k, Z, len(k.g))[0]; lo, hi = b0[0], b1[0]; cost = B.stretch_costs(k.scores[lo:hi + 1], k.text.rows); which = [i for i in np.argsort(f) if lo < f[i] < hi]; n = hi - lo
        print(' %s: a believed jump at minute %.1f and at %.1f; between them %.1f minutes of sound, and %.1f of text at the book\'s pace' % ('the start' if r == 0 else 'after two rounds', lo / 3000, hi / 3000, n / 3000, (b1[1] - b0[1]) / per))
        for ahead, name in AHEADS:
            fore = B.walk(cost, kind, skip, b0[1], ahead * FPS)[0]; back = B.walk(cost, kind, skip, b1[1], ahead * FPS, back=True)[0]; met = np.abs(fore - back) <= 2 * B.A_SECOND; whole = [met[i:i + 3000].mean() > 0.5 for i in range(0, n, 3000)]
            print('  %-16s the two ways together in %d of %d minutes (%s)' % (name, sum(whole), len(whole), ''.join('=' if x else '.' for x in whole)))
            for w, o in (('forward', fore), ('back', back)):
                m = misses(k, o, lo, which); off = [abs(int(o[x - lo]) - b) / per * 60 for x, b in told_ if lo <= x <= hi]; near = [x <= 2 for x in off]; print('    %-8s known places there: %s | within 2 s of the believed searches at %d of %d: %s' % (w, ', '.join('%.0f min: %s' % (k.sec[i] / 60, '%.1f s off' % x if abs(x) < 99 else 'never') for i, x in zip(which, m)) or 'none', sum(near), len(near), ''.join('=' if x else '.' for x in near)), flush=True)

def steps(a):
    k = Book(a, a.threads); k.hear(k.model(2)); asked = list(range(0, len(k.g) - 2 * CLIP, 60 * FPS)); per = len(k.text) / len(k.g) * FPS      # beads a second of sound, over the book
    got = [(x, b) for x, b in zip(asked, k.pool.map(lambda x: sure(k, x), asked, chunksize=1)) if b is not None]; np.savez(os.path.join(a.out, 'beads-steps-%s.npz' % a.name), got=np.array(got)); x, b = np.array(got).T
    far = np.diff(b) / per - np.diff(x) / FPS; close = np.diff(x) <= 180 * FPS; print('%s: %d of %d searches believed; from one to the next, at most 3 minutes on, the text goes on by more than the sound does, or less, by over 20 s:' % (a.name, len(x), len(asked)))
    for what, w in (('text passed over', close & (far > 20)), ('sound that is not in the text there', close & (far < -20))): f = np.abs(far[w]); print('  %-38s %d times, %.0f s in the middle, %.0f at the most, %d over 30 s, %d over 60 s, %d over 5 minutes%s' % (what, w.sum(), np.median(f) if len(f) else 0, f.max() if len(f) else 0, (f > 30).sum(), (f > 60).sum(), (f > 300).sum(), '; at minutes ' + ' '.join('%d' % (m / 3000) for m in x[:-1][w][:40]) if w.any() else ''), flush=True)
    cost = B.stretch_costs(k.scores, k.text.rows); n = left = 0; at = 0; out = []
    while at < len(x) - 3:
        o = B.walk(cost[x[at]:], k.text.kind, k.text.skip, b[at], 30 * FPS)[0]; off = np.abs(o[x[at:] - x[at]] - b[at:]) / per > 5; bad = np.flatnonzero(off[:-2] & off[1:-1] & off[2:])
        if not len(bad): out.append((x[-1] - x[at]) / 3000); break
        i = at + bad[0]; out.append((x[i] - x[at]) / 3000); left += 1; w = slice(max(at, i - 2), min(len(far), i + 1)); n += np.abs(far[w]).max() > 20; at = i + 1
    print('  followed on from one believed search till it is 5 s off three in a row, and begun again: %d times off the way, a step beside it at %d of them; it went %.0f minutes in the middle, %.0f at the most; %.0f%% of the sound on the way' % (left, n, np.median(out), max(out), 100 * sum(out) / (len(k.g) / 3000)))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('jumps', 'search', 'speed', 'follow', 'hole', 'steps')); [ap.add_argument(x, required=True) for x in ('--name', '--book', '--audio', '--kept', '--out')]; ap.add_argument('--frames', nargs='+', default=[]); ap.add_argument('--tag', default='-s'); ap.add_argument('--hole', type=float, nargs=2, default=(301, 373)); ap.add_argument('--threads', type=int, default=4); a = ap.parse_args(); globals()[a.what](a)
