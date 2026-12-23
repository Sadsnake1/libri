"""Step E5: where the chapters' lengths are not trusted, a guess from the sound itself.

Two minutes of sound every three are searched for in much text round the plain guess (even.c's `far`: every speed weighed alike, no way back kept). A
search is SURE when the best place elsewhere costs more than its own by SURE; a wrong place has a rival that costs as good as the same. The
sure ones that follow one another at a pace a reader can have are the way, and the guess runs straight between them. The whole
book is one span, its picture held at the whole book's pace."""
import ctypes, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from rounds import FPS, Span, _e
LONG, APART, WIDE, THIN = 120 * FPS, 180 * FPS, 40 * 60 * FPS, 2; SURE = 1.02; ELSEWHERE = 10 * FPS; SLOW, FAST = 0.7, 1.4; SLACK = 30 * FPS
STEP, NARROW, LOOSER = 60 * FPS, 120 * FPS, 0.25; TIRED = 10 * STEP; PIECE = 3; NONE = 100.0
_f, _u, _i = (np.ctypeslib.ndpointer(t, flags='C') for t in (np.float32, np.uint8, np.int32)); I = ctypes.c_int
_e.far.argtypes = [_f, I, _f, I, I, _u, _u, ctypes.c_float, I, ctypes.c_float, I, _i, ctypes.POINTER(ctypes.c_double), ctypes.POINTER(ctypes.c_longlong)]; _e.far.restype = ctypes.c_double

def thinned(x, k): n = len(x) // k; return x[:n * k].reshape(n, k, -1).mean(1) if k > 1 else x
def far(short, long, thin=1, both=False, beam=0.0):
    """(the frame of the long side at the short one's middle, how many times the best place's cost the best place elsewhere costs, the share of the
    grid worked out). thin: so many frames made one. both: weighed as dtw.c does. beam: see even.c; with it the rival may be gone."""
    c = lambda a, t: np.ascontiguousarray(a, dtype=t); q, r = thinned(short, thin), thinned(long, thin); at = np.zeros(3, np.int32); rival, seen = ctypes.c_double(), ctypes.c_longlong()
    best = _e.far(c(V.norm(q), np.float32), len(q), c(V.norm(r), np.float32), len(r), q.shape[1], c(V.quiet(q), np.uint8), c(V.quiet(r), np.uint8), 1.0, int(both), beam, ELSEWHERE // thin, at, ctypes.byref(rival), ctypes.byref(seen))
    return int(at[1]) * thin, rival.value / max(best, 1e-9), seen.value / (len(q) * len(r))
def chain(f, row, weight, slow=SLOW, fast=FAST, slack=SLACK):
    """The points that follow one another at a pace between slow and fast, `slack` frames given, of the most weight together: their places in the
    lists. One vote for each (weight), its rival only to settle a tie, so that no very sure part read out of order outweighs more places in order. The paces between the yardstick's places on the pair with music lie from 0.70 to 1.29."""
    best = 1 + 0.01 * np.clip(np.nan_to_num(np.array(weight, float), posinf=0.0), 0, 1); back = np.full(len(f), -1)
    for j in range(len(f)):
        df, dr = f[j] - f[:j], row[j] - row[:j]; fits = (df > 0) & (dr > 0) & (dr >= slow * df - slack) & (dr <= fast * df + slack)
        if fits.any(): i = int(np.argmax(np.where(fits, best[:j], -1.0))); best[j] += best[i]; back[j] = i
    out = []; j = int(best.argmax()) if len(f) else -1
    while j >= 0: out.append(j); j = back[j]
    return np.array(out[::-1], int)
def pieces(got, k, sure=SURE):
    """The sure searches that chain (k) leaves out but that follow one another too, PIECE or more in a row and none far from the next: parts read in
    another order than the text has them. A list of places in got."""
    left = np.setdiff1d(np.flatnonzero(got[:, 2] >= sure), k); out = []
    while len(left) >= PIECE:
        c = left[chain(got[left, 0], got[left, 1], got[left, 2] - 1)]; runs = np.split(c, np.flatnonzero(np.diff(got[c, 0]) > 4 * APART) + 1); r = max(runs, key=len)
        if len(r) < PIECE: break
        out.append(r); left = np.setdiff1d(left, c)
    return out
class Routed(Span):
    """A span with a guess that runs through known points: way, (frame of the sound, frame of the picture) in order."""
    def __init__(self, span, way):
        super().__init__(span.a, span.b, span.picture); f, r = (np.array(x, float) for x in zip(*way))
        self.f = np.concatenate([[f[0] - 1e7], f, [f[-1] + 1e7]]); self.r = np.concatenate([[r[0] - 1e7], r, [r[-1] + 1e7]])
    def guess(self, f): return int(np.clip(np.interp(f, self.f, self.r), 0, len(self.picture) - 1))
def fill(sound, span, pool, way, sure=SURE, long=LONG, thin=THIN):
    """The holes of a way filled from the sure places at both their ends: from each end a step on, a search in the text round where even pace puts it (NARROW each
    side, LOOSER more for each frame gone without a sure one), never outside the text between the hole's two ends. A sure one is the new end; after ten in a row that are
    not (TIRED) an end stops, and the next round's model may get further. The ways
    of the two ends are chained together, so none out of order stays. way: rows of (frame, row, rival); returns the longer one."""
    rows = span.picture.rows
    def look(mid, lo, hi):
        f = int(mid) - long // 2; lo, hi = int(max(0, lo)), int(min(len(rows), hi))
        if f < span.a or f + long > span.b or hi - lo < long // 2 + 2 * thin: return None
        at, rival, _ = far(sound[f:f + long], rows[lo:hi], thin); return (float(mid), float(lo + at), rival) if sure <= rival < NONE else None      # a text too short to hold a rival proves nothing
    def hole(ends):
        a, b = ends; new = []
        for end, way_on in ((a, 1), (b, -1)):
            f, r = end[0], end[1]; gone = STEP
            while gone <= TIRED and gone < (b[0] - a[0]) and (f + way_on * gone - a[0]) * (b[0] - f - way_on * gone) > 0:
                g = NARROW + LOOSER * gone; at = r + way_on * gone; p = look(f + way_on * gone, max(a[1] - long // 2, at - g), min(b[1] + long // 2, at + g))
                if p: new.append(p); f, r = p[0], p[1]; gone = STEP
                else: gone += STEP
        return new
    w = np.array(way, float); holes = [(x, y) for x, y in zip(w, w[1:]) if y[0] - x[0] > APART and y[1] > x[1]]; more = [p for q in pool.map(hole, holes, chunksize=1) for p in q]
    if not more: return w
    w = np.concatenate([w, np.array(more)]); w = w[np.argsort(w[:, 0], kind='stable')]; return w[chain(w[:, 0], w[:, 1], w[:, 2] - 1)]
def route(sound, span, pool, before=None, wide=WIDE, both=False, beam=0.0, sure=SURE, long=LONG, apart=APART, thin=THIN):
    """(the span with its way, or as it was when fewer than three points chain; every search: frame, row, rival; which chained). before: an
    earlier (searches, which chained): only those that did not chain are searched for again, by the model as it now hears."""
    fs = list(range(span.a, span.b - long, apart)); n = len(span.picture); got = np.zeros((len(fs), 3)) if before is None else before[0].copy(); again = np.arange(len(fs)) if before is None else np.setdiff1d(np.arange(len(fs)), before[1])
    def one(i): f = fs[i]; mid = f + long // 2; g = span.guess(mid); lo, hi = max(0, g - wide), min(n, g + wide); at, rival, _ = far(sound[f:f + long], span.picture.rows[lo:hi], thin, both, beam); return mid, lo + at, rival
    if len(again): got[again] = pool.map(one, again, chunksize=1)
    k = np.flatnonzero(got[:, 2] >= sure); k = k[chain(got[k, 0], got[k, 1], got[k, 2] - 1)] if len(k) else k
    return (Routed(span, got[k, :2]) if len(k) >= 3 else span), got, k
def mended(sound, span, pool, got, k, swapped=False):
    """The way of searches got with its holes filled. swapped: the parts read out of order (pieces) kept as pieces of their own, each filled inside itself; the way then
    goes back in the text where such a part begins or ends. Returns rows of (frame, row, rival), in order of the sound."""
    k = np.flatnonzero(got[:, 2] >= SURE); k = k[chain(got[k, 0], got[k, 1], got[k, 2] - 1)]; out = [p for p in pieces(got, k)] if swapped else []; main = got[k]
    for p in out: main = main[(main[:, 0] < got[p[0], 0]) | (main[:, 0] > got[p[-1], 0])]
    parts = [fill(sound, span, pool, main)] + [fill(sound, span, pool, got[p]) for p in out]
    for p in parts[1:]: parts[0] = parts[0][(parts[0][:, 0] < p[0, 0]) | (parts[0][:, 0] > p[-1, 0])]
    w = np.concatenate(parts); return w[np.argsort(w[:, 0], kind='stable')]
def covered(searches, routed, hole=3 * APART):
    """The searches that need not be made again: those that chained, and those between two places of the mended way no farther apart than `hole`."""
    got, k = searches; f = routed.f[1:-1]; i = np.searchsorted(f, got[:, 0]); inside = (i > 0) & (i < len(f)); near = inside & (f[np.clip(i, 0, len(f) - 1)] - f[np.clip(i - 1, 0, len(f) - 1)] <= hole); return np.union1d(k, np.flatnonzero(near))
def carried(routed, span):
    """The way of a routed span on another picture of the same text, held at another pace."""
    r = np.interp(routed.r[1:-1], routed.picture.starts, span.picture.starts); return Routed(span, list(zip(routed.f[1:-1], r)))
