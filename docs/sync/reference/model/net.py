"""The model in front of the laying (docs/sync/READ-ALONG.md): twenty band energies a frame in, nine numbers a frame out.

A frame is seen with the CTX frames on each side of it, as log energies with the mean of the MEAN_F frames round it taken off
each band (fewer at a stretch's ends), the floor a thousandth of the same frames' mean energy. Then two hidden layers. The
numbers come out leveled as the laying levels them, so they are laid as today's nine are. The phone's voice and the audiobook
both pass through it.

THE FILE, all little-endian: the four letters LNET; 32-bit integers: the number of layers' sizes, the sizes (180, ..., 9), CTX,
MEAN_F; then 32-bit floats: the input's 180 means, its 180 scales (a value less its mean, times its scale), and for each layer
its weights, one unbroken row of inputs after another for each output, then its outputs' added numbers. Between layers what is
under 0 is 0."""
import os, struct, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
import voice as V
CTX = 4; MEAN_F = 1500; IN = V.NMEL * (2 * CTX + 1); OUT = 9

def slide(a, w=MEAN_F):
    """Each row's mean over the w rows round it, fewer at the ends."""
    n = len(a); c = np.concatenate([np.zeros((1,) + a.shape[1:]), np.cumsum(a, axis=0, dtype=np.float64)]); lo = np.maximum(0, np.arange(n) - w // 2); hi = np.minimum(n, np.arange(n) + w // 2)
    return (c[hi] - c[lo]) / (hi - lo).reshape((n,) + (1,) * (a.ndim - 1))
def leveled(e):
    """A stretch's log energies, its floor and its mean taken off as above."""
    lm = np.log(e + 1e-3 + V.FLOOR * slide(e.mean(1))[:, None]); return (lm - slide(lm)).astype(np.float32)
def seen(lm):
    """Each frame with its neighbors, the first and last frame standing for what is past the ends: 180 numbers."""
    n = len(lm); return lm[np.clip(np.arange(n)[:, None] + np.arange(-CTX, CTX + 1)[None, :], 0, n - 1)].reshape(n, -1)

class Net:
    def __init__(self, mean, scale, layers): self.mean, self.scale, self.layers = mean, scale, layers     # layers: (weights inputs x outputs, added numbers)
    def run(self, x):
        h = (x - self.mean) * self.scale
        for i, (w, b) in enumerate(self.layers):
            h = h @ w + b
            if i < len(self.layers) - 1: h = np.maximum(h, 0)
        return h
    def through(self, e):
        """A stretch's band energies to its nine numbers a frame."""
        return self.run(seen(leveled(e))).astype(np.float32) if len(e) else np.zeros((0, OUT), np.float32)
    def weights(self): return sum(w.size + b.size for w, b in self.layers)
    def save(self, path):
        sizes = [len(self.mean)] + [len(b) for _, b in self.layers]
        with open(path, 'wb') as f:
            f.write(b'LNET' + struct.pack('<%di' % (3 + len(sizes)), len(sizes), *sizes, CTX, MEAN_F)); f.write(self.mean.astype('<f4').tobytes() + self.scale.astype('<f4').tobytes())
            for w, b in self.layers: f.write(np.ascontiguousarray(w.T, '<f4').tobytes() + b.astype('<f4').tobytes())
    @staticmethod
    def load(path):
        raw = open(path, 'rb').read(); assert raw[:4] == b'LNET', 'not a model'
        n, = struct.unpack_from('<i', raw, 4); sizes = struct.unpack_from('<%di' % n, raw, 8); ctx, mean_f = struct.unpack_from('<2i', raw, 8 + 4 * n); assert (ctx, mean_f) == (CTX, MEAN_F), 'made for another input'
        v = np.frombuffer(raw, '<f4', offset=16 + 4 * n); at = 0
        def take(k):
            nonlocal at; at += k; return v[at - k:at].astype(np.float32)
        mean, scale = take(sizes[0]), take(sizes[0]); layers = [(take(a * b).reshape(b, a).T, take(b)) for a, b in zip(sizes, sizes[1:])]
        assert at == len(v), 'a file cut short'; return Net(mean, scale, layers)
