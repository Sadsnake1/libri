"""The engine's tests. python3 engine_check.py: made sounds and made paths only, the answers known; ends with 1 when one fails.
What it prints is saved as engine_check.txt."""
import os, pydoc_data.topics, re, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
import rounds as R
from hear import Hearing, _own, numbers, placed, plain
from letters import HISS, HUSH, KIND, KINDS, PAUSE, SOFT, STOP, VOWEL, Picture, class_of, kind, sounds
failed = []
def check(what, ok, more=''): print('%s  %s%s' % ('ok  ' if ok else 'FAIL', what, more and ': ' + more)); ok or failed.append(what)

check('the letter rules', sounds('The cat, chose ice.') == ['th', 'e$', 'c', 'a', 't', ',', 'ch', 'o', 's', 'e$', 'i', 'c+', 'e$', '.', 'P'])
check('the classes', [class_of(s) for s in ('a', 'e$', 'm', 't', 'th', 's', 'c+', 'sh', 'j', ',', 'P')] == [VOWEL, VOWEL, SOFT, STOP, STOP, HISS, HISS, HUSH, HUSH, PAUSE, PAUSE])
p = Picture(['ma.', 'sha.']); n = len(p); check('the picture', p.starts[1] == int(3.0 + 4.5 + 28.0 + 45.0) and p.classes[1] == SOFT and p.classes[p.starts[1] + 2] == HUSH and p.classes[n - 9] == PAUSE, '%d frames' % n)

rng = np.random.default_rng(1); h = Hearing.fresh(rng, (207, 32, 32, 6)); g = rng.standard_normal((400, 23)).astype(np.float32); lab = (g[:, 0] > 0).astype(int) + 2 * (g[:, 5] > 0); new = h.taught([g[:200], g[200:]], [np.arange(200)] * 2, [lab[:200], lab[200:]], rng, 200, 32, 5e-3)
check('the model learns', (new.run(new.seen(g, np.arange(400), np.repeat([0, 200], 200), np.repeat([200, 400], 200))).argmax(1) == lab).mean() > 0.95); check('teaching leaves the one it began from as it was', h.mean is None and not np.shares_memory(h.layers[0][0], new.layers[0][0]))
check('nine frames stop at a recording\'s ends', np.allclose(Hearing(None, 0, 1).seen(g, np.array([200]), [200], [400])[0].reshape(9, 23)[:5], g[200]))
cost = np.ones((9, 3)); cost[:3, 0] = cost[3:6, 1] = cost[6:, 2] = 0; check('whose frame it is', list(_own(cost)) == [0] * 3 + [1] * 3 + [2] * 3)

def walk(n, rng):
    """A path that changes its pace every second, 0.7 to 1.4 of even speed."""
    return np.cumsum(np.repeat(rng.uniform(0.7, 1.4, n // 50 + 1), 50)[:n])
words = Picture(['some words that are said and heard, such as these; she sat, he chose'] * 1 + ['a rather different sentence about judging the shape of houses and seas']).rows
long = np.tile(words, (6, 1))[:3000] + 0.05 * rng.standard_normal((3000, 6)).astype(np.float32); long[:, 1:] += np.repeat(rng.standard_normal((300, 5)), 10, 0).astype(np.float32) * 0.6
at = (400 + walk(1498, rng)).astype(int); path, fit = R.lay(long[at], long); check('sound laid in its text', np.percentile(np.abs(path - at), 95) <= 5, '%d frames off, 95 in 100' % np.percentile(np.abs(path - at), 95))
back, _ = R.lay(long[500:700], long[at]); true = np.searchsorted(at, np.arange(500, 700)); check('a sentence laid in its sound, the other way round', np.percentile(np.abs(back - true), 95) <= 5, '%d frames off, 95 in 100' % np.percentile(np.abs(back - true), 95))
check('scaled before the laying or by it, the same path', np.array_equal(R.lay(V.norm(long[at]), V.norm(long), V.quiet(long[at]), V.quiet(long), True)[0], path) and not np.array_equal(R.lay(long[at] * 3 + 1, long, V.quiet(long[at]), V.quiet(long), True)[0], path))
def pull(even):
    """Sound and text with nothing in common: how fast the paths run through the text."""
    return np.mean([(lambda p: (p[-1] - p[0]) / len(p))(R.lay(rng.standard_normal((600, 6)).astype(np.float32), rng.standard_normal((2000, 6)).astype(np.float32), np.zeros(600, bool), np.zeros(2000, bool), True, even)[0]) for _ in range(20)])
a, b = pull(False), pull(True); check('laid evenly, noise is not pulled to half speed', a < 0.75 and 0.85 < b < 1.35, 'speed %.2f by dtw.c, %.2f by even.c' % (a, b))
path, _ = R.lay(long[at], long, even=True); check('sound laid in its text, evenly', np.percentile(np.abs(path - at), 95) <= 5)
none = np.zeros(4000, bool); some = none.copy(); some[:375] = True; half = np.concatenate([np.arange(750) // 2, 375 + np.arange(748)])
check('the walls', [round(R.lean(p, z), 2) for p, z in ((np.arange(1498), none), (np.arange(1498) // 2, none), (np.arange(1498) * 2, none), (half, none), (half, some))] == [0.0, 1.0, 1.0, round(R.lean(half, none), 2), 0.0] and 0.45 < R.lean(half, none) < 0.55)

# The whole of it on made voices: one teaches, another, which it never heard, reads two chapters whose places are known.
from start import read
w = re.findall('[a-z]+', ' '.join(v for _, v in sorted(pydoc_data.topics.topics.items())).lower()); cuts = np.cumsum(rng.integers(8, 17, 300)); sents = [' '.join(w[a:b]) + '.' for a, b in zip(cuts, cuts[1:])]
x, st = read(sents[:80], 'en-us+m1', np.random.default_rng(5)); y = plain(x); pieces = [(y[a:b], np.array([KIND[kind(q)] for q in sounds(s)[:-1]])) for s, a, b in zip(sents, st // V.HOP, st[1:] // V.HOP)]; own, held = placed(pieces)
gone = np.concatenate([np.array([class_of('.') if k in ',.P' else {'V': VOWEL, 'N': SOFT, 'T': STOP, 'F': STOP, 'S': HISS}[k] for k in KINDS])[c[o]] for (_, c), o in zip(pieces, own)])
start = Hearing.fresh(rng).taught([numbers(x)], [np.arange(len(gone))], [gone], rng, 8, 256, 2e-3); sounds_, spans, asked, at = [], [], [], 0
for n in (0, 1):
    part = sents[80 + 110 * n:190 + 110 * n]; x, st = read(part, 'en-gb+f2', np.random.default_rng(6 + n)); x = x + rng.standard_normal(len(x)).astype(np.float32) * 60; pic = Picture(part, held); sounds_.append(x); a, b = at // V.HOP, (at + len(x)) // V.HOP; spans.append(R.Span(a, b, pic))
    asked += [(n, pic.starts[i], a + st[i] // V.HOP, a + st[i] // V.HOP - 749) for i in range(3, 107, 3) if a < a + st[i] // V.HOP - 749 and a + st[i] // V.HOP + 750 < b]; at += len(x)
g = numbers(np.concatenate(sounds_))
for scale in ('piece', 'span'):
    e = R.Engine(g, spans, start, scale, 4); seen = [R.shares(e.jumps(asked))]; got = [e.round()[:2]]; seen.append(R.shares(e.jumps(asked)))
    check('it teaches itself, each side scaled by the %s' % scale, seen[1][0] >= 90 and seen[1][0] >= seen[0][0] - 3, '%d jumps, right %.0f%% then %.0f%%; trusted %d of %d' % (len(asked), seen[0][0], seen[1][0], *got[0]))
slow = {k: v / 1.7 for k, v in held.items()}; T = [sents[80 + 110 * n:190 + 110 * n] for n in (0, 1)]; got = []
for paced in (False, True):
    sp = [R.Span.of(s.a, s.b, t, slow, None, paced) for s, t in zip(spans, T)]; e = R.Engine(g, sp, start, 'piece', 4); got.append(e.round()[0])
check('a narrator much slower than the picture is trusted once the picture has his pace', got[1] >= 30 and got[0] < got[1] / 2, 'trusted %d, then %d' % tuple(got))
wrong = R.Engine(g, [R.Span(spans[0].a, spans[0].b, spans[1].picture), R.Span(spans[1].a, spans[1].b, spans[0].picture)], start, 'piece', 4).round(); check('the chapters swapped, little is trusted', wrong[0] <= 0.2 * wrong[1], '%d of %d' % wrong[:2])

# The way through a whole book (step E5): the two chapters as one span, the guess spoiled by eight minutes of other text put before them.
from route import chain, far, route
from multiprocessing.pool import ThreadPool
f = np.arange(10) * 100.0; r = f * 1.1 + 7; r[4] += 900; r[7] -= 600; check('the chain leaves out what does not follow', list(chain(f, r, np.ones(10))) == [0, 1, 2, 3, 5, 6, 8, 9])
at = (400 + walk(1498, rng)).astype(int); mid, rival, _ = far(long[at], long); check('the far search finds the middle', abs(mid - at[749]) <= 5 and rival > 1.02, '%d frames off, the rival %.2f' % (abs(mid - at[749]), rival)); other = far(rng.standard_normal((1498, 6)).astype(np.float32), long)[1]; check('noise has a rival as good', other < 1.02, '%.3f' % other)
other = sents[:60]; end = spans[1].b; both = R.Span(0, end, Picture(other + T[0] + T[1], held))
true = [(both.picture.starts[len(other) + 110 * n + list(spans[n].picture.starts).index(a)], f_) for n, a, f_, _ in asked]; pool = ThreadPool(4); way, got, k = route(start.hears(g), both, pool, long=3000, apart=1500, thin=1)
off = lambda s: np.median([abs(s.guess(f_) - w) / 50 for w, f_ in true]); check('the way mends a guess spoiled by text that is not read', off(way) < 3 and off(both) > 30, '%.0f s off, then %.1f; %d of %d searches in it' % (off(both), off(way), len(k), len(got)))
# Trust by neighbors (step J1): the two chapters with their right texts, then swapped.
from trust import agree, neighbors
base = np.arange(1498); check('neighbors that agree, and one half a second off', agree(500 + base, 1500 + base) == 0 and agree(500 + base, 1530 + base) == 30)
learned = R.Engine(g, spans, start, 'piece', 4); learned.round()
def apart(sp): e = R.Engine(g, sp, learned.model, 'piece', 4); return np.array([neighbors(e, 0, f, e.place(0, f)[0]) for f in range(sp[0].a + 1000, sp[0].b - 2600, 1000)])
ok, bad = apart([spans[0]]), apart([R.Span(spans[0].a, spans[0].b, spans[1].picture)]); check('neighbors agree where the text is right and not where it is wrong', (ok <= 25).mean() >= 0.8 and (bad <= 25).mean() <= 0.1, '%d of %d, then %d of %d' % ((ok <= 25).sum(), len(ok), (bad <= 25).sum(), len(bad)))
# A hole filled from both ends, and two parts read in the other order (after J0).
from route import Routed, fill, mended, pieces
heard = learned.model.hears(g); q = R.Span(0, spans[1].b, Picture(T[0] + T[1], held)); L = len(spans[0].picture); a0, b1 = [(a, f_) for n, a, f_, _ in asked if n == 0][0], [(a + L, f_) for n, a, f_, _ in asked if n == 1][-1]
w = fill(heard, q, pool, [(a0[1], a0[0], 9.0), (b1[1], b1[0], 9.0)], long=3000, thin=1); true = [(a + (L if n else 0), f_) for n, a, f_, _ in asked]; off = lambda s, t: np.array([abs(s.guess(f_) - w_) / 50 for w_, f_ in t])
bare = Routed(q, [(a0[1], a0[0]), (b1[1], b1[0])]); check('a hole is filled from both ends, in order', len(w) >= 6 and (np.diff(w[:, 1]) > 0).all() and off(Routed(q, w[:, :2]), true).max() < 3, '%d places; the guess misses by %.0f s at most, then %.1f' % (len(w), off(bare, true).max(), off(Routed(q, w[:, :2]), true).max()))
f = np.arange(20) * 9000.0 + 3000; r = f.copy(); r[8:13] = f[8:13] - 60000; r[3] = f[3] + 200000; got = np.stack([f, r, np.full(20, 1.05)], 1); k = chain(f, r, got[:, 2] - 1); p_ = pieces(got, k)
check('a part read in another order is one piece, a stray place none', list(k) == [0, 1, 2] + list(range(4, 8)) + list(range(13, 20)) and [list(x) for x in p_] == [[8, 9, 10, 11, 12]])
wild = got[:, 2] - 1; wild[6] = np.inf; k2 = chain(f, r, wild); loud = got[:, 2] - 1; loud[8:13] = 0.5; k3 = chain(f, r, loud)
check('one place of boundless weight cuts nothing off, and a loud part out of order outweighs nothing', list(k2) == list(k) and list(k3) == list(k), '%d, %d and %d places' % (len(k), len(k2), len(k3)))
# The pause mend: a place moved to the end of the longest pause heard beside it.
from pause import snap
x = np.ones((1000, 6), np.float32); x[400:415, 0] = 0; x[470:510, 0] = 0; x[700:704, 0] = 0
check('a place goes to the end of the longest pause near it, or stays', [snap(x, f_) for f_ in (450, 560, 700, 200)] == [510, 510, 700, 200])
print('%d failed' % len(failed) if failed else 'all passed'); sys.exit(bool(failed))
