"""Beads on a string: a second engine beside engine/ (BEADS.md). The text is one bead for each sound of its letters; every frame of the sound is
threaded onto a bead, in order, and a bead holds as many frames as it likes: no picture, no lengths, no pace.

What a threading is stands in beads_ref.py, plain and slow. Here: a text's beads, the costs, and beads.c.
  Text(texts)                      the beads of a book; .part(a, b) a piece of them
  costs(scores, rows)              a stretch of sound against each kind, for finding and following (smoothed) or timing words (not)
  thread, follow                   beads.c's
  walk(cost, kind, skip, start, ahead, back)   following for as long as the sound lasts, forward or back, read back from a look-ahead
  stretch_costs(scores, rows)      the costs of a long sound, each ten minutes rescaled by itself
  find(cost, text, near, reach)    a jump with a guess
  search(cost, text)               no guess: every piece of the text; the place, and how much dearer the best place elsewhere is (the rival)
  agree(a, b, n)                   two searches, the second's clip begun half a clip later, put the sound they share on one bead
  own_costs(scores, average)       the other way to cost a frame: each kind against its own average in this audiobook (LOOP.md, 2)
  blur(cost), light(skip)          half detail: two frames in one, and passing a bead at 1.5
  pieces(cost, kind, skip, half)   a clip on every piece of the text: each one's cost and the beads under its quarter, middle and three quarters
  fits_of(cost, kind, skip, half)  the costs alone, in a third of the time
  nail(cost, kind, skip)           a hole with both ends known, however long, in a few megabytes
  islands(at, bead, pace)          sure clips strung together, parts of the text in any order (LOOP.md, 12)
  spread(fits), unmagnet(rows, near)   clips' rows made alike; the pieces that are cheap for every clip made dearer
  chained(rows, quarter, three)    neighboring clips placed together (LOOP.md, 1): what the cheapest chain costs that puts each clip on each piece
Five kinds, not six, for a model that never heard the hushed hiss (sh ch j) by its name: made voices teach it with the sharp one."""
import ctypes, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); ENGINE = os.path.join(os.path.dirname(HERE), 'engine')
for p in (ENGINE, os.path.dirname(HERE), HERE): p in sys.path or sys.path.insert(0, p)
from beads_ref import costs_own_average, costs_six, half_detail, patterns, smooth3
from letters import PAUSE, class_of, sounds
FPS = 50; SKIP, SKIP_PAUSE = 3.0, 0.5; REACH, FOLLOW = 370, 400; A_SECOND = 370 / 30.0      # beads in a second of text, about
WITHIN = 5; RIVAL = 0.02
AHEAD, STEP, LONG = 10 * FPS, FPS, 600 * FPS
FIVE = np.array([0, 1, 2, 3, 3, 4], np.uint8); SIX = np.arange(6, dtype=np.uint8)

_b = ctypes.CDLL(os.path.join(HERE, 'libbeads.so')); _f, _i, _u = (np.ctypeslib.ndpointer(t, flags='C_CONTIGUOUS') for t in (np.float32, np.int32, np.uint8)); _n = ctypes.c_int
_b.beads_thread.argtypes = [_f, _n, _u, _n, _n, _f, _i]; _b.beads_cost.argtypes = [_f, _n, _u, _n, _n, _f]; _b.beads_follow.argtypes = [_f, _n, _u, _n, _n, _f, _n, _n, _i, _i]
_b.beads_pieces.argtypes = [_f, _n, _u, _n, _n, _f, _n, _n, _n, _i, _i, _f, _i]; _b.beads_fits.argtypes = [_f, _n, _u, _n, _n, _f, _n, _n, _n, _f]; _b.beads_pieces.restype = _b.beads_fits.restype = None; _b.beads_nail.argtypes = [_f, _n, _u, _n, _n, _f, ctypes.c_longlong, _i]; _b.beads_nail.restype = _n
_b.beads_walk.argtypes = [_f, _n, _u, _n, _n, _f, _n, _n, _n, _n, _i, _i]; _b.beads_walk.restype = None
for f in (_b.beads_thread, _b.beads_cost, _b.beads_follow): f.restype = ctypes.c_double

class Text:
    """The beads of texts one after another. kind, skip: each bead's; starts: the bead each text begins at; rows: each kind's pattern, by how
    often it occurs in the whole; back: the class of letters.py that a kind stands for."""
    def __init__(self, texts, kinds=FIVE, sentences=False, rules='english'):
        """sentences: the texts are a chapter's sentences, not its paragraphs, so the pause after each is its own full stop, and one of its own only
        where it has none. rules: letters.py's."""
        own, self.starts = [], []
        for t in texts:
            c = [class_of(s) for s in sounds(t, rules)]; self.starts.append(len(own)); own += c[:-1] if sentences and len(c) > 1 and c[-2] == PAUSE else c
        self.starts = np.array(self.starts); self.kinds = kinds; self.kind = kinds[np.array(own, np.uint8)]; self.skip = np.where(self.kind == kinds[PAUSE], SKIP_PAUSE, SKIP).astype(np.float32)
        self.rows = patterns(np.bincount(self.kind, minlength=int(kinds.max()) + 1)); self.back = np.array([int(np.argmax(kinds == k)) for k in range(int(kinds.max()) + 1)])
    def __len__(self): return len(self.kind)
    def part(self, a, b): return self.kind[a:b], self.skip[a:b]

def scores(heard, kinds=FIVE):
    """What the model hears (hear.py's picture) as a score for each kind of bead."""
    s = np.concatenate([heard[:, 1:6], 1 - heard[:, :1]], 1); return np.ascontiguousarray(s[:, [int(np.argmax(kinds == k)) for k in range(int(kinds.max()) + 1)]], np.float32)
def costs(scored, rows, smooth=True): return np.ascontiguousarray(costs_six(smooth3(scored) if smooth else scored, rows), np.float32)
def thread(cost, kind, skip): out = np.zeros(len(cost), np.int32); return out, _b.beads_thread(cost, len(cost), kind, len(kind), cost.shape[1], skip, out)
def follow(cost, kind, skip, start=0, reach=FOLLOW): out, live = np.zeros(len(cost), np.int32), np.zeros(len(cost), np.int32); fit = _b.beads_follow(cost, len(cost), kind, len(kind), cost.shape[1], skip, reach, start, out, live); return out, live, fit
def walk(cost, kind, skip, start, ahead=AHEAD, back=False, reach=FOLLOW, step=STEP):
    """Follow from bead start at the first frame; back: from bead start at the last frame towards the first. (the bead under each frame, the bead it stood on)."""
    if back: out, live = walk(*(np.ascontiguousarray(x[::-1]) for x in (cost, kind, skip)), len(kind) - 1 - start, ahead, False, reach, step); return len(kind) - 1 - out[::-1], len(kind) - 1 - live[::-1]
    out, live = np.zeros(len(cost), np.int32), np.zeros(len(cost), np.int32); _b.beads_walk(cost, len(cost), kind, len(kind), cost.shape[1], skip, reach, int(start), ahead, step, out, live); return out, live
def stretch_costs(scored, rows, long=LONG):
    cut = list(range(0, max(1, len(scored) - long // 2), long)) + [len(scored)]; return np.concatenate([costs(scored[a:b], rows) for a, b in zip(cut, cut[1:])])
def find(cost, text, near, reach=REACH):
    """The sound threaded on the beads within reach of a guess: the bead of the book under each frame, the mean cost."""
    lo, hi = max(0, near - reach), min(len(text), near + reach); out, fit = thread(cost, *text.part(lo, hi)); return out + lo, fit
def search(cost, text, lo=0, hi=None, pool=None):
    """No guess, on beads lo to hi: pieces twice as long as the clip, half a piece apart. (the bead of the book under each frame, the rival's margin,
    each piece's cost)."""
    half = int(len(cost) / FPS * A_SECOND); hi = len(text) if hi is None else hi; at = list(range(lo, max(lo + 1, hi - half), half))
    one = lambda a: _b.beads_cost(cost, len(cost), *(x for p in [text.part(a, min(hi, a + 2 * half))] for x in (p[0], len(p[0]), cost.shape[1], p[1])))
    fits = np.array((pool.map if pool else lambda f, x: list(map(f, x)))(one, at)); w = int(np.argmin(fits)); far = np.abs(np.arange(len(at)) - w) >= 2
    out, _ = thread(cost, *text.part(at[w], min(hi, at[w] + 2 * half))); return out + at[w], float(fits[far].min() / fits[w] - 1) if far.any() else 0.0, fits
def agree(first, second, within=WITHIN):
    """The beads of two clips, the second begun half a clip after the first: do they put the moment a quarter of a clip into the second together?"""
    n = len(first); return abs(int(first[n // 2 + n // 4]) - int(second[n // 4])) <= within
def reached(out, bead):
    """The first frame on or past a bead, or None where the threading does not pass it."""
    return int(np.argmax(out >= bead)) if out[0] < bead < out[-1] else None
HOP, MISS, LIGHT = 6.0, 2.0, 1.5
def own_costs(scored, average=None): z = smooth3(scored); return np.ascontiguousarray(costs_own_average(z, z.mean(0) if average is None else average), np.float32)
def blur(cost): return np.ascontiguousarray(half_detail(cost), np.float32)
def light(skip): return np.minimum(skip, np.float32(LIGHT))
def count(m, half): return len(range(0, max(1, m - half), half))
def pieces(cost, kind, skip, half, which=None):
    """Pieces of 2 * half beads, half apart, as search() asks them, all or those numbered: (the cost a frame of each, the beads of the text under the clip's quarter, middle and three quarters, pieces x 3)."""
    n, m = len(cost), len(kind); which = np.arange(count(m, half), dtype=np.int32) if which is None else np.ascontiguousarray(which, np.int32); fits, under = np.zeros(len(which), np.float32), np.zeros(3 * len(which), np.int32)
    _b.beads_pieces(cost, n, kind, m, cost.shape[1], skip, 2 * half, half, len(which), which, np.array([n // 4, n // 2, n // 2 + n // 4], np.int32), fits, under); return fits, under.reshape(len(which), 3)
def fits_of(cost, kind, skip, half): fits = np.zeros(count(len(kind), half), np.float32); _b.beads_fits(cost, len(cost), kind, len(kind), cost.shape[1], skip, 2 * half, half, len(fits), fits); return fits
def nail(cost, kind, skip, most=4 << 20):
    """Both ends known: the first frame on the first bead, the last on the last. The bead under each frame, or None where they cannot be joined. No table over `most` bytes."""
    out = np.zeros(len(cost), np.int32); return out if _b.beads_nail(cost, len(cost), kind, len(kind), cost.shape[1], skip, most, out) else None
def spread(fits):
    """Clips x pieces: each clip's costs less their own average; and the usual spread of a clip's costs over the pieces."""
    rows = fits - fits.mean(1, keepdims=True); return rows, float(np.median(rows.std(1)))
def unmagnet(rows, near):
    """Take from each piece its average over the other clips: those near (clips x clips, true for itself and its neighbors) are not asked."""
    far = ~near; rows = rows - (far.astype(np.float32) @ rows) / np.maximum(far.sum(1), 1)[:, None]; return rows - rows.mean(1, keepdims=True)
def chained(rows, quarter, three, hop, miss=MISS):
    """A few clips, each half a clip after the one before, each with the pieces it was laid on (they may differ). rows: each clip's costs; quarter, three: the bead under those frames of it on each piece. From one
    clip to the next the moment they share may lie d beads apart for miss * d, never more than a hop. For each clip and piece, the least cost of a whole chain that puts it there."""
    n = len(rows); fore, back = [r.copy() for r in rows], [r.copy() for r in rows]; step = [np.minimum(miss * np.abs(three[k][:, None] - quarter[k + 1][None]).astype(np.float32), np.float32(hop)) for k in range(n - 1)]
    for k in range(1, n): fore[k] += (fore[k - 1][:, None] + step[k - 1]).min(0)
    for k in range(n - 2, -1, -1): back[k] += (back[k + 1][None] + step[k]).min(1)
    return [f + b - r for f, b, r in zip(fore, back, rows)]
def islands(at, bead, pace, new=1.5, least=3):
    """Sure clips in the order of the sound (at: frames, bead: beads) strung into islands: one follows another where the text goes forward between them at half to twice the usual pace. The string that keeps the most
    clips, less `new` for every break; islands under `least` clips go. Lists of indices."""
    at, bead = np.asarray(at, float), np.asarray(bead, float); n = len(at); worth, came = np.zeros(n), np.full(n, -1)
    for q in range(n):
        if q: d, f = bead[q] - bead[:q], (at[q] - at[:q]) * pace; v = worth[:q] - np.where((d > 0.5 * f) & (d < 2 * f), 0.0, new); p = q - 1 - int(np.argmax(v[::-1])); came[q] = p if v[p] > 0 else -1
        worth[q] = 1 + (max(0.0, v[p]) if q else 0)
    out, q = [[]], int(np.argmax(worth)) if n else -1
    while q >= 0:
        p = came[q]; out[-1].append(q)
        if p >= 0 and not 0.5 * (at[q] - at[p]) * pace < bead[q] - bead[p] < 2 * (at[q] - at[p]) * pace: out.append([])
        q = p
    return [i[::-1] for i in out[::-1] if len(i) >= least]
