"""Step 35 of the plan (docs/sync/READ-ALONG.md, "The path on its walls"): does a wrong laying lean on the laying's limits of speed.

  python3 walls.py table --names A B C D --fits FOLDER --out FOLDER
  python3 walls.py made                                        (paths whose lean is known)

The number is voice.py's `lean`. The layings are the ones the pairs' checks already make, each script keeping the lean beside the
fit: check.py fits (in --fits), words.py ask and classes.py ask (in --out). RIGHT is as each says it: the right minute, its place
within a second. WRONG is a wrong minute, or the right one laid more than a second off.
Taken: under the bar alone; under "leans less than 20%" alone; under both. Then what the step must show: with the lean asked too, the
bar is loosened until as many right ones are taken as under the bar alone, and the wrong ones taken are counted beside it. Where the bar
alone takes none wrong there is nothing to win, so the same is done from the looser bar 1 wrong minute in 100 comes under.
HOW WELL a sign tells right from wrong: the chance that of one right and one wrong laying the right one has the less (50 is a coin).
Printed: counts, shares and fits."""
import argparse, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from check import CASES, MARGIN
from classes import BAR, NEAR, ROWS, USED
LEAN = 0.20; CLEAN = 'as it is'

def layings(a):
    """name -> (its bar or None, rows: fit, lean, right, a wrong minute, the pair, nothing added)."""
    out = {}
    def put(name, bar, n, fit, lean, right, far, clean): out.setdefault(name, (bar, []))[1].append(np.stack(np.broadcast_arrays(fit, lean, right, far, a.names.index(n), clean), 1).astype(float))
    for n in a.names:
        d = np.load(os.path.join(a.fits, 'fits-%s.npz' % n)); r, w = d['right'], d['wrong']
        for h, name in enumerate(('1 the voice, before the model (check.py)', '2 the voice through the model (check.py)')):
            x, y = r[r[:, 1] == h], w[w[:, 1] == h]; bar = float(d['today_bar']) if h == 0 else BAR; put(name, bar, n, x[:, 2], x[:, 5], x[:, 3] > 0, False, x[:, 0] == 0); put(name, bar, n, y[:, 2], y[:, 3], False, True, y[:, 0] == 0)
        d = np.load(os.path.join(a.out, 'words-%s.npz' % n)); g, w = d['got'], d['wrong']
        for k, name in enumerate(('3 the voice through the model (words.py)', '4 the dictionary, words as kept', '5 the dictionary, words at 1.5')):
            y = w[w[:, 0] == k]; put(name, BAR, n, g[:, 1 + 2 * k], g[:, 7 + k], g[:, 2 + 2 * k] <= NEAR, False, g[:, 0] == 0); put(name, BAR, n, y[:, 1], y[:, 2], False, True, y[:, 3] == 0)
        d = np.load(os.path.join(a.out, 'asked-%s.npz' % n)); g, w, c = d['right'], d['wrong'], d['chapters']
        for k, row in enumerate(ROWS):
            name = '%d no voice, %s' % (6 + k, row); x, y = g[g[:, 0] == k], w[w[:, 0] == k]; put(name, None, n, x[:, 2], x[:, 4], x[:, 3] <= NEAR, False, x[:, 1] == 0); put(name, None, n, y[:, 2], y[:, 3], False, True, y[:, 4] == 0)
            x = c[c[:, 0] == k]
            if not len(x): continue
            name = '%d no voice, a whole chapter, %s' % (11 + k // 2, row); put(name, None, n, x[:, 2], x[:, 7], x[:, 3] <= NEAR, False, x[:, 1] == 0)
            for f, l in ((4, 8), (5, 9)): y = x[~np.isnan(x[:, f])]; put(name, None, n, y[:, f], y[:, l], False, True, y[:, 1] == 0)
    return {k: (bar, np.concatenate(v)) for k, (bar, v) in sorted(out.items(), key=lambda z: int(z[0].split()[0]))}

def tells(x, right):
    """50 to 100: how well the lesser value picks the right laying."""
    a, b = np.sort(x[right]), np.sort(x[~right]); return 100.0 * (1 - (np.searchsorted(b, a, 'left') + np.searchsorted(b, a, 'right')).mean() / 2 / len(b)) if len(a) and len(b) else np.nan
def loosened(fit, lean, right, bar):
    """The bar that, with the lean asked too, takes as many right ones as `bar` alone; None when no bar does."""
    want = int((right & (fit < bar)).sum()); f = np.sort(fit[right & (lean < LEAN)]); return None if want > len(f) else 0.0 if want == 0 else float(np.nextafter(f[want - 1], 9))

def table(a):
    L = layings(a); print('WALLS. How much of the path leans on the limits (the middle laying)\n  %-54s%9s%9s%9s%9s%9s%14s%14s' % ('', 'right', 'leans', 'wrong', 'leans', '', 'the fit tells', 'the lean'))
    for name, (bar, x) in L.items():
        for what, u in (('', x), ('   nothing added', x[x[:, 5] > 0])):
            ok = u[:, 2] > 0; m = lambda w: '%8.0f%%' % (100 * np.median(u[w, 1])) if w.any() else '%9s' % '-'; print('  %-54s%9d%s%9d%s%9s%13.0f%%%13.0f%%' % (name if not what else what, ok.sum(), m(ok), (~ok).sum(), m(~ok), '', tells(u[:, 0], ok), tells(u[:, 1], ok)))
    print('\nThe right ones by pair, the middle lean: %s' % ' '.join(a.names))
    for name, (_, x) in L.items(): print('  %-54s%s' % (name, ''.join('%7s' % ('%.0f%%' % (100 * np.median(v)) if len(v) else '-') for v in [x[(x[:, 4] == i) & (x[:, 2] > 0), 1] for i in range(len(a.names))])))
    print('\nTaken: right ones of all the right minutes; wrong minutes; right minutes a second or more off\n  %-54s%22s%22s%22s' % ('', 'the bar alone', 'leans under 20%', 'both'))
    for name, (bar, x) in L.items():
        fit, lean, ok, far = x[:, 0], x[:, 1], x[:, 2] > 0, x[:, 3] > 0; bar = bar or fit[far].min() * MARGIN; n = (~far).sum(); c = lambda t: '%22s' % ('%.0f%%, %d, %d' % (100 * (t & ok).sum() / n, (t & far).sum(), (t & ~far & ~ok).sum())); print('  %-54s%s%s%s' % (name, c(fit < bar), c(lean < LEAN), c((fit < bar) & (lean < LEAN))))
    print('\nAs many right ones taken: wrong ones taken by a bar alone, then by a looser bar with "leans under 20%"\n  %-54s%30s%36s' % ('', 'from the bar', 'from the fit 1 wrong in 100 has'))
    for name, (bar, x) in L.items():
        fit, lean, ok, far = x[:, 0], x[:, 1], x[:, 2] > 0, x[:, 3] > 0; cells = []
        for b in (bar or fit[far].min() * MARGIN, float(np.percentile(fit[far], 1))): to = loosened(fit, lean, ok, b); cells.append('%d right: %d, %s' % ((ok & (fit < b)).sum(), (~ok & (fit < b)).sum(), 'not reached (%d right lean less)' % (ok & (lean < LEAN)).sum() if to is None else '%d (bar %.3f to %.3f)' % ((~ok & (fit < to) & (lean < LEAN)).sum(), b, to)))
        print('  %-54s%30s%36s' % (name, *cells))

def made(a):
    r = np.zeros((4000, 9), np.float32); r[:, 0] = 1 + np.random.default_rng(1).random(4000); n = 1498; half = np.concatenate([np.arange(750) // 2, 375 + np.arange(748)])
    for what, path, ref, want in (('even speed', np.arange(n), r, 0), ('half as fast all along', np.arange(n) // 2, r, 100), ('twice as fast all along', np.arange(n) * 2, r, 100), ('0.7 of the speed', (np.arange(n) * 0.7).astype(int), r, 0), ('half as fast for its first half', half, r, 50)): print('  %-36s leans %.0f%%; made at %d%%' % (what, 100 * V.lean(path, ref), want))
    s = r.copy(); s[:375, 0] -= 1.0; print('  %-36s leans %.0f%%; made at 0%%' % ('the same, that half a pause', 100 * V.lean(half, s[:2000])))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('table', 'made')); ap.add_argument('--names', nargs='+'); ap.add_argument('--fits'); ap.add_argument('--out'); a = ap.parse_args(); globals()[a.what](a)
