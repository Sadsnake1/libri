"""Step 4 of the model (docs/sync/READ-ALONG.md): training, in plain numpy.

  python3 train.py --frames OUT --pairs A B C --to model.bin [--sizes 256,128] [--epochs 9] [--seed 3]
  python3 train.py made --frames OUT           (on collect.py's and sounds.py's output for the made tone book, twice: the loss falls, the files are the same)

From collect.py's frames and sounds.py's mixes. A narrator's frame is taught the nine numbers of the voices at the frames it
meets in their readings, each voice's numbers leveled over its minute and the voices' mean taken; clean, and under each mix. A
voice's own frame is taught the mean of the other voices' at the frames it meets, so the phone's side can pass through too.
Every stretch is also given once more with its bands moved up or down (0.8 to 1.3, the span of the search's band numbers), as
another speaker's would be: there are few narrators to learn from. The same files and seed give the same model."""
import argparse, os, sys, time
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
import voice as V
from phone_search import feats
from collect import AT_F, WIN_F
from net import CTX, Net, leveled
BATCH = 1024; RATE = 2e-3; HALVES = 3            # the step's size, halved every three epochs
EVERY = 2; EVERY_VOICE = 6                       # of the narrator's frames every second one, of a voice's every sixth: neighbors are nearly the same

def moved(e, alpha):
    """Band energies as a speaker's whose bands lie alpha times as high would give them (between bands, on a line of logs)."""
    mel = lambda f: 2595 * np.log10(1 + f / 700); hz = lambda m: 700 * (10 ** (m / 2595) - 1); lo, hi = mel(100), mel(V.FMAX); step = (hi - lo) / (V.NMEL + 1)
    at = np.clip((mel(hz(lo + step * np.arange(1, V.NMEL + 1)) / alpha) - lo) / step - 1, 0, V.NMEL - 1); i = np.minimum(at.astype(int), V.NMEL - 2); f = (at - i).astype(np.float32)
    l = np.log(e + 1e-3); return np.exp(l[:, i] * (1 - f) + l[:, i + 1] * f)

class Rows:
    """The training set: every stretch's leveled bands one after another, its ends doubled for the frames past them; which rows
    of it are taught, and what."""
    def __init__(self): self.bands, self.at, self.taught, self.n = [], [], [], 0
    def add(self, e, frames, y):
        lm = leveled(e); self.bands.append(np.concatenate([np.repeat(lm[:1], CTX, 0), lm, np.repeat(lm[-1:], CTX, 0)])); self.at.append(self.n + CTX + frames); self.taught.append(y); self.n += len(lm) + 2 * CTX
    def done(self):
        self.bands = np.concatenate(self.bands); self.at = np.concatenate(self.at).astype(np.int64); self.taught = np.concatenate(self.taught).astype(np.float32); self.near = np.arange(-CTX, CTX + 1); return self
    def seen(self, rows): return self.bands[self.at[rows][:, None] + self.near].reshape(len(rows), -1)

def gather(folder, names, seed, say):
    rng = np.random.default_rng(seed); R = Rows(); told = {}
    for name in names:
        d = np.load(os.path.join(folder, name + '.npz')); m = os.path.join(folder, name + '-mixed.npy'); mixed = np.load(m, mmap_mode='r') if os.path.exists(m) else None; nv = len(d['voices']); n0 = sum(len(a) for a in R.at); nw = 0
        for i in range(len(d['t'])):
            vs = [v for v in range(nv) if 'e_%d_%d' % (i, v) in d]; e = {v: d['e_%d_%d' % (i, v)] for v in vs}; lev = {v: V.norm(feats(e[v])) for v in vs}
            if len(vs) >= 2:
                f = np.arange(0, WIN_F, EVERY); y = np.mean([lev[v][d['p_%d_%d' % (i, v)][f]] for v in vs], 0); sounds = [d['sound'][i]] + ([mixed[i, k] for k in range(mixed.shape[1])] if mixed is not None else []); nw += 1
                for s in sounds: R.add(s, AT_F + f, y)
                R.add(moved(sounds[int(rng.integers(len(sounds)))], rng.uniform(0.8, 1.3)), AT_F + f, y)
            for v in vs:
                to = [(u, d['to_%d_%d_%d' % (i, v, u)]) for u in vs if u != v]
                if not to: continue
                f = np.arange(int(rng.integers(EVERY_VOICE)), len(e[v]), EVERY_VOICE); f = f[np.all([p[f] >= 0 for _, p in to], 0)]
                if not len(f): continue
                y = np.mean([lev[u][p[f]] for u, p in to], 0); R.add(e[v], f, y)
                if v == vs[i % len(vs)]: R.add(moved(e[v], rng.uniform(0.8, 1.3)), f, y)
        say('%s: %d windows, %d rows' % (name, nw, sum(len(a) for a in R.at) - n0))
    return R.done()

def train(R, sizes, epochs, seed, say=print):
    rng = np.random.default_rng(seed); n = len(R.at); some = R.seen(np.sort(rng.choice(n, min(n, 200000), replace=False))); mean = some.mean(0); scale = 1 / (some.std(0) + 1e-6); y = R.taught
    dims = [len(mean)] + list(sizes) + [y.shape[1]]; P = [[(rng.standard_normal((a, b)) * np.sqrt(2.0 / a)).astype(np.float32), np.zeros(b, np.float32)] for a, b in zip(dims, dims[1:])]
    M = [[np.zeros_like(p) for p in l] for l in P]; S = [[np.zeros_like(p) for p in l] for l in P]; step = 0; t0 = time.time(); losses = []
    for ep in range(epochs):
        order = rng.permutation(n); total = 0.0; rate = RATE * 0.5 ** (ep // HALVES)
        for k in range(0, n - BATCH + 1, BATCH):
            rows = order[k:k + BATCH]; acts = [(R.seen(rows) - mean) * scale]
            for i, (w, b) in enumerate(P):
                h = acts[-1] @ w + b; acts.append(np.maximum(h, 0) if i < len(P) - 1 else h)
            d = acts[-1] - y[rows]; total += float((d ** 2).mean()); g = 2 * d / d.size; step += 1; c1, c2 = 1 - 0.9 ** step, 1 - 0.999 ** step
            for i in range(len(P) - 1, -1, -1):
                gw, gb = acts[i].T @ g, g.sum(0)
                if i > 0: g = (g @ P[i][0].T) * (acts[i] > 0)
                for j, x in ((0, gw), (1, gb)):
                    M[i][j] += 0.1 * (x - M[i][j]); S[i][j] += 0.001 * (x * x - S[i][j]); P[i][j] -= (rate * (M[i][j] / c1) / (np.sqrt(S[i][j] / c2) + 1e-8)).astype(np.float32)
        losses.append(total / (n // BATCH)); say('epoch %d: loss %.4f (%.0f s)' % (ep + 1, losses[-1], time.time() - t0))
    return Net(mean, scale, [(w, b) for w, b in P]), losses

if __name__ == '__main__':
    say = lambda s: print(s, flush=True); ap = argparse.ArgumentParser(); ap.add_argument('what', nargs='?'); ap.add_argument('--frames', required=True); ap.add_argument('--pairs', nargs='+'); ap.add_argument('--to')
    ap.add_argument('--sizes', default='256,128'); ap.add_argument('--epochs', type=int, default=9); ap.add_argument('--seed', type=int, default=3); a = ap.parse_args(); sizes = [int(v) for v in a.sizes.split(',')]
    if a.what == 'made':
        files = []
        for k in range(2):
            net, losses = train(gather(a.frames, ['made'], a.seed, say), sizes, 4, a.seed, say); p = os.path.join(a.frames, 'made-%d.bin' % k); net.save(p); files.append(open(p, 'rb').read())
        back = Net.load(p); x = np.random.default_rng(0).standard_normal((50, len(net.mean))).astype(np.float32)
        print('the loss falls: %s; the same file twice: %s; read back, the same numbers: %s; %d weights, %d bytes' % (losses[-1] < 0.7 * losses[0], files[0] == files[1], np.array_equal(net.run(x), back.run(x)), net.weights(), len(files[0]))); sys.exit()
    R = gather(a.frames, a.pairs, a.seed, say); say('%d rows from %d frames' % (len(R.at), len(R.bands))); net, _ = train(R, sizes, a.epochs, a.seed, say); net.save(a.to); say('%d weights to %s' % (net.weights(), os.path.basename(a.to)))
