"""The sound's side of the self-taught engine: 23 numbers a frame, and a small model that names each frame's class.

The numbers: the reference's 20 bands, and how loud the low part, the high part and the whole are, all as logarithms, less their mean
over 30 s round the frame. The model sees nine frames (207 numbers), has 128 and 64 hidden, and gives the six classes of letters.py."""
import os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from letters import FRAMES, KINDS, KIND, PAUSE, SOFT, STOP, HISS, VOWEL, kind, sounds
FPS = 50; BESIDE = np.arange(-4, 5); LOW, HIGH, WHOLE = slice(6, 64), slice(256, 480), slice(6, 480); ROUND = 750

def _powers(x):
    n = 1 + (len(x) - V.WIN) // V.HOP                                         # in blocks: x may be a whole audiobook on the disk
    for a in range(0, n, 4000):
        b = min(n, a + 4000); s = np.asarray(x[max(0, V.HOP * a - 1):V.HOP * (b - 1) + V.WIN], np.float32); y = s[1:] - 0.97 * s[:-1]; x_ = np.append(s[0], y) if a == 0 else y
        i = np.arange(V.WIN)[None, :] + V.HOP * np.arange(b - a)[:, None]; yield np.abs(np.fft.rfft(x_[i] * V.WINDOW, V.NFFT)) ** 2
def _parts(x):
    """The bands' energy (20) and the low, high and whole power (3) of each frame."""
    return np.concatenate([np.concatenate([p @ V.FB.T, np.stack([p[:, s].sum(1) for s in (LOW, HIGH, WHOLE)], 1)], 1) for p in _powers(x)]).astype(np.float32)
def numbers(x):
    """x: samples at 16 kHz. The 23 numbers of each frame."""
    p = _parts(x); bands, sums = p[:, :20], p[:, 20:]; g = np.concatenate([np.log(bands + 1e-3 + 0.001 * bands.mean()), np.log(sums + 1e-3 + 0.001 * sums[:, 2].mean())], 1)
    i = np.arange(len(g)); lo, hi = np.maximum(0, i - ROUND), np.minimum(len(g), i + ROUND)
    for k in range(23): c = np.concatenate([[0.0], np.cumsum(g[:, k], dtype=np.float64)]); g[:, k] -= ((c[hi] - c[lo]) / (hi - lo)).astype(np.float32)
    return g
def plain(x):
    """Three plain measures for clean sound: how loud, how much of it low, how much high."""
    s = _parts(x)[:, 20:]; fl = 1e-3 + 0.001 * s[:, 2].mean(); return np.stack([np.log(s[:, 2] + fl), np.log((s[:, 0] + fl) / (s[:, 2] + fl)), np.log((s[:, 1] + fl) / (s[:, 2] + fl))], 1)

class Hearing:
    """The model: layers of (weights, bias), and the scale of what goes in."""
    def __init__(self, layers, mean, sd): self.layers, self.mean, self.sd = layers, mean, sd
    @staticmethod
    def fresh(rng, sizes=(207, 128, 64, 6)): return Hearing([(rng.standard_normal((a, b)).astype(np.float32) * np.float32(np.sqrt(2.0 / a)), np.zeros(b, np.float32)) for a, b in zip(sizes, sizes[1:])], None, None)
    @staticmethod
    def load(path): d = np.load(path); return Hearing([(d['w%d' % i], d['b%d' % i]) for i in range(3)], d['mean'], d['sd'])
    def save(self, path): np.savez(path, mean=self.mean, sd=self.sd, **{k + str(i): v for i, (w, b) in enumerate(self.layers) for k, v in (('w', w), ('b', b))})
    def seen(self, g, rows, lo=0, hi=None):
        """Nine frames round each row, scaled; lo and hi: the ends of the recording each row is from."""
        hi = len(g) if hi is None else hi; i = np.clip(rows[:, None] + BESIDE, np.asarray(lo)[..., None], np.asarray(hi)[..., None] - 1); return ((g[i].reshape(len(rows), -1) - self.mean) / self.sd).astype(np.float32)
    def run(self, x):
        for w, b in self.layers[:-1]: x = np.maximum(x @ w + b, 0)
        return x @ self.layers[-1][0] + self.layers[-1][1]
    def hears(self, g):
        """The sound as a picture: is there sound, then the five kinds, each 0 to 1."""
        out = np.empty((len(g), 6), np.float32)
        for a in range(0, len(g), 20000): p = np.clip(self.run(self.seen(g, np.arange(a, min(len(g), a + 20000)))), 0, 1); out[a:a + len(p), 0] = 1 - p[:, PAUSE]; out[a:a + len(p), 1:] = p[:, :5]
        return out
    def taught(self, gs, rows, labels, rng, epochs, batch, rate):
        """A new model, this one trained on. gs: recordings' numbers; rows, labels: for each, the frames to learn and their classes."""
        g = np.concatenate(gs); at = np.concatenate([[0], np.cumsum([len(x) for x in gs])]); lo = np.concatenate([np.full(len(r), a) for r, a in zip(rows, at)]); hi = np.concatenate([np.full(len(r), b) for r, b in zip(rows, at[1:])])
        r = np.concatenate([x + a for x, a in zip(rows, at)]); y = np.concatenate(labels); new = Hearing([(w.copy(), b.copy()) for w, b in self.layers], self.mean, self.sd)
        if new.mean is None:
            new.mean, new.sd = np.float32(0), np.float32(1); s = [new.seen(g, r[a:a + 50000], lo[a:a + 50000], hi[a:a + 50000]).astype(np.float64) for a in range(0, len(r), 50000)]; n = len(r)
            m = sum(x.sum(0) for x in s) / n; new.mean, new.sd = m.astype(np.float32), (np.sqrt(sum(((x - m) ** 2).sum(0) for x in s) / n) + 1e-6).astype(np.float32); del s
        P = [p for l in new.layers for p in l]; M = [np.zeros_like(p) for p in P]; S = [np.zeros_like(p) for p in P]; want = np.eye(6, dtype=np.float32); step = 0
        for ep in range(epochs):
            order = rng.permutation(len(r)); lr = rate * 0.5 ** (ep // max(1, epochs // 3))
            for a in range(0, max(1, len(r) - batch + 1), batch):
                i = order[a:a + batch]; acts = [new.seen(g, r[i], lo[i], hi[i])]
                for k, (w, b) in enumerate(new.layers): h = acts[-1] @ w + b; acts.append(np.maximum(h, 0) if k < 2 else h)
                d = acts[-1] - want[y[i]]; d *= 2.0 / d.size; grads = [None] * 6; step += 1
                for k in (2, 1, 0):
                    grads[2 * k], grads[2 * k + 1] = acts[k].T @ d, d.sum(0)
                    if k: d = (d @ new.layers[k][0].T) * (acts[k] > 0)
                for p, m, s, q in zip(P, M, S, grads): m += 0.1 * (q - m); s += 0.001 * (q * q - s); p -= np.float32(lr / (1 - 0.9 ** step)) * m / (np.sqrt(s / np.float32(1 - 0.999 ** step)) + 1e-8)
        return new

def _own(cost, skip=2.0):
    """Which sound each frame belongs to, in order; a sound may take no frame, at a price."""
    n, k = cost.shape; best = np.full(k, 1e18); best[0] = cost[0, 0]; back = np.zeros((n, k), np.int8)
    if k > 1: best[1] = cost[0, 1] + skip
    for t in range(1, n):
        c = np.stack([best, np.concatenate([[1e18], best[:-1]]), np.concatenate([[1e18, 1e18], best[:-2]])[:k] + skip]); back[t] = c.argmin(0); best = cost[t] + c.min(0)
    j = k - 1 if k == 1 or best[-1] <= best[-2] + skip else k - 2; own = np.zeros(n, np.int64)
    for t in range(n - 1, -1, -1): own[t] = j; j -= int(back[t, j])
    return own
def placed(pieces, rounds=4):
    """Clean readings of known sentences: whose each frame is. pieces: (plain measures, the sentence's kinds). Returns the owners and
    how long each kind holds."""
    Y = np.concatenate([y for y, _ in pieces]); mu, sd = Y.mean(0), Y.std(0) + 1e-6; held = np.array([FRAMES[k] for k in KINDS]); own = []
    for y, c in pieces: e = np.cumsum(held[c]); own.append(np.clip(np.searchsorted(e / e[-1] * len(y), np.arange(len(y)) + 0.5), 0, len(c) - 1))
    for _ in range(rounds - 1):
        Z = (Y - mu) / sd; lab = np.concatenate([c[o] for (_, c), o in zip(pieces, own)]); T = np.stack([Z[lab == k].mean(0) if (lab == k).sum() >= 3 else np.zeros(3) for k in range(len(KINDS))])
        own = [_own((((y - mu) / sd)[:, None] - T[c][None]) ** 2 @ np.ones(3)) for y, c in pieces]
    took, times = np.zeros(len(KINDS)), np.zeros(len(KINDS))
    for (_, c), o in zip(pieces, own): np.add.at(took, c, np.bincount(o, minlength=len(c))); np.add.at(times, c, 1)
    held = np.where(times > 0, took / np.maximum(times, 1), held); held[KIND['P']] = max(held[KIND['.']], 25.0); return own, dict(zip(KINDS, held.tolist()))
