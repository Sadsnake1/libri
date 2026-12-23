"""The self-taught engine's laying and its rounds.

lay(short, long) uses the short side whole and lets the long one begin and end where it likes: a stretch of sound in the text's
picture, or a sentence's picture in its sound. A laying is TRUSTED when its path leans on the limits of its speed (voice.py's `lean`)
less than 15% of the time, and a jump is TAKEN under 20%.
A SPAN is a piece of sound whose text is known to be all of it: a chapter. In each round the model hears the spans, half-minute stretches
every 20 s are laid round the place that counting the picture's frames gives, the trusted ones name the class of their frames, and the
model it all began with is trained on those anew.
Scaling: 'piece' has each side of each laying scaled alone (what the trial's table was made with); 'span' scales each side once, by the
whole span (what ENGINE.md asks). rival: trust a stretch, instead, when the best place elsewhere costs so many times its own."""
import ctypes, os, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from letters import Picture
FPS = 50; STRETCH, EVERY, REACH, EDGE = 1498, 1000, 1500, 250; TRUST, TAKE = 0.15, 0.20; LEAST = 3000

_e = ctypes.CDLL(os.path.join(HERE, 'libeven.so')); _e.even.argtypes = V._d.dtw.argtypes; _e.even.restype = ctypes.c_double
def lay(short, long, quiet_short=None, quiet_long=None, scaled=False, even=False):
    """(for each frame of the short side the frame of the long one, the mean cost). even: laid by even.c, which weighs every path alike; else by
    the reference's dtw.c, which leans to half speed."""
    qs = V.quiet(short) if quiet_short is None else quiet_short; ql = V.quiet(long) if quiet_long is None else quiet_long; c = lambda a, t: np.ascontiguousarray(a, dtype=t)
    out = np.zeros(len(short), np.int32); q, r = (c(x if scaled else V.norm(x), np.float32) for x in (short, long)); qs, ql = c(qs, np.uint8), c(ql, np.uint8)
    return out, _e.even(q, len(q), r, len(r), q.shape[1], qs, ql, 1.0, out) if even else V.dtw_frames(q, r, qs, ql, out)
def lean(path, quiet_long):
    """voice.py's lean, the long side's pauses given."""
    k = (len(path) - 1) // 50; speed = (path[50:50 * k + 1:50] - path[:50 * k:50]) / 50.0; use = quiet_long[path[:50 * k]].reshape(k, 50).mean(1) < 0.4
    return float(((speed >= 1.8) | (speed <= 0.6))[use].mean()) if use.sum() >= 5 else 1.0

class Span:
    """A stretch of the sound, frames a to b, and the picture of its text."""
    def __init__(self, a, b, picture): self.a, self.b, self.picture = a, b, picture; self.scaled = V.norm(picture.rows)
    @staticmethod
    def of(a, b, texts, frames, ends=None, paced=False):
        """The span and its picture. paced: every sound held as much longer or shorter as makes the picture as long as the span, so that
        even speed is this narrator's own; else the picture has the made voices' pace, and a slow narrator's right path leans."""
        p = Picture(texts, frames, ends)
        if paced: by = (b - a) / len(p); p = Picture(texts, {k: v * by for k, v in frames.items()}, ends)
        return Span(a, b, p)
    def guess(self, f): return int((f - self.a) / (self.b - self.a) * len(self.picture))
    def around(self, f, reach=REACH): g = self.guess(f); return max(0, g - reach), min(len(self.picture), g + reach)

class Engine:
    def __init__(self, g, spans, start, scale='piece', threads=1, reach=REACH, even=False, rival=0.0): self.reach, self.even, self.rival = reach, even, rival; self.g, self.spans, self.start, self.scale, self.pool = g, spans, start, scale, ThreadPool(threads); self.model = start; self.laying = 0.0; self.listen()
    def listen(self):
        t = time.time(); self.sound = self.model.hears(self.g); self.hearing = time.time() - t
        if self.scale == 'span': self.norms = [(self.sound[s.a:s.b].mean(0), self.sound[s.a:s.b].std(0) + 1e-6, np.percentile(self.sound[s.a:s.b, 0], 18)) for s in self.spans]
    def place(self, n, f):
        """The stretch that begins at frame f of the sound, laid in span n: the path in the picture's frames, the fit, the lean."""
        s = self.spans[n]; q = self.sound[f:f + STRETCH]; lo, hi = s.around(f + STRETCH // 2, self.reach); quiet = s.picture.quiet[lo:hi]
        if hi - lo < STRETCH // 2 + 2: return np.zeros(len(q), np.int32), 9.0, 1.0
        if self.scale == 'span': mean, sd, low = self.norms[n]; path, fit = lay((q - mean) / sd, s.scaled[lo:hi], q[:, 0] < low, quiet, True, self.even)
        else: path, fit = lay(q, s.picture.rows[lo:hi], even=self.even)
        return path + lo, fit, lean(path, quiet)
    def elsewhere(self, n, f):
        """How many times the cost of the stretch's best place the best place 10 s or more from it costs (route.py's `far`, on the same text)."""
        from route import far
        s = self.spans[n]; lo, hi = s.around(f + STRETCH // 2, self.reach); return far(self.sound[f:f + STRETCH], s.picture.rows[lo:hi])[1] if hi - lo > STRETCH // 2 + 2 else 1.0
    def round(self):
        """Lay every stretch, trust some, train on them. Returns (trusted, laid, seconds laying, seconds training); no training: 0."""
        jobs = [(n, f) for n, s in enumerate(self.spans) for f in range(s.a, s.b - STRETCH, EVERY)]; t0 = time.time(); got = self.pool.map(lambda j: self.place(*j) + (self.elsewhere(*j) if self.rival else 9.0,), jobs, chunksize=4); t1 = time.time()
        good = [(n, f, p) for (n, f), (p, _, l, r) in zip(jobs, got) if (r >= self.rival if self.rival else l < TRUST)]; self.trusted = [(n, f) for n, f, _ in good]
        if len(good) * (STRETCH - 2 * EDGE) < LEAST: return len(good), len(jobs), t1 - t0, 0.0
        keep = np.arange(EDGE, EDGE + 1000); self.model = self.start.taught([self.g], [np.concatenate([f + keep for _, f, _ in good])], [np.concatenate([self.spans[n].picture.classes[p[keep]] for n, _, p in good])], np.random.default_rng(3), 6, 256, 5e-4)
        t2 = time.time(); self.listen(); return len(good), len(jobs), t1 - t0, t2 - t1
    def jumps(self, asked):
        """asked: (span, where in its picture a known place is, the frame of the sound it is at, the stretch's first frame). For each: is
        it laid within a second of its place, how far off (s), its lean, what the best place elsewhere costs (elsewhere)."""
        def one(j):
            n, at, true, f = j; path, fit, l = self.place(n, f); inside = path[0] < at < path[-1]; miss = abs(f + int(np.argmax(path >= at)) - true) / FPS if inside else 99.0; return miss <= 1.0, miss, l, self.elsewhere(n, f)
        return np.array(self.pool.map(one, asked, chunksize=4), float)
def shares(r): ok, take = r[:, 0] > 0, r[:, 2] < TAKE; return 100 * ok.mean(), 100 * (take & ok).mean(), 100 * (take & ~ok).mean()
