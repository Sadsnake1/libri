"""Tests of the bead layings: the reference against every threading there is on tiny cases, on sounds made from a text, and beads.c against
the reference. Made-up numbers only. Run: python3 beads_check.py (its output is beads_check.txt)."""
import itertools, sys
import numpy as np
import beads as B, beads_ref as R
from letters import HISS, HUSH, PAUSE, SOFT, STOP, VOWEL
failed = []
def check(what, ok, told=''): print('%-5s %s%s' % ('ok' if ok else 'WRONG', what, ': ' + told if told else '')); ok or failed.append(what)
rng = np.random.default_rng(1); f32 = lambda x: np.ascontiguousarray(x, np.float32); u8 = lambda x: np.ascontiguousarray(x, np.uint8)

def every(cost, kind, skip):
    """The least cost over every threading, and its beads."""
    n, m = len(cost), len(kind); best = (1e30, None)
    for start in range(m):
        for moves in itertools.product((0, 1, 2), repeat=n - 1):
            path = np.cumsum((start,) + moves)
            if path[-1] < m:
                total = sum(cost[i][kind[j]] for i, j in enumerate(path)) + sum(skip[a + 1] for a, b in zip(path, path[1:]) if b - a == 2)
                if total < best[0]: best = (total, list(path))
    return best
same = paths = plain = 0
for _ in range(60):
    n, m = int(rng.integers(2, 7)), int(rng.integers(2, 6)); cost, kind, skip = f32(rng.random((n, 3)) * 3), rng.integers(0, 3, m), f32(rng.random(m) * 2); total, path = every(cost, kind, skip); out, fit = R.thread(cost, kind, skip)
    same += abs(fit * n - total) < 1e-3; own = (np.diff(kind) != 0).all(); plain += own; paths += own and list(out) == path      # two neighbors of one kind have no edge between them
check('the reference finds the cheapest of every threading there is', same == 60 and paths == plain, '%d of 60 costs, %d of %d paths' % (same, paths, plain))

def made(m, kinds=5, gain=0.9, least=2, most=7):
    """A string of beads with no two neighbors alike, and a sound read from it: the bead of each frame, and the costs."""
    kind = rng.integers(0, kinds, m)
    for j in range(1, m):
        while kind[j] == kind[j - 1]: kind[j] = rng.integers(0, kinds)
    own = np.repeat(np.arange(m), rng.integers(least, most, m)); cost = f32(rng.random((len(own), kinds)) * 0.4 + 1); cost[np.arange(len(own)), kind[own]] -= gain; return u8(kind), own, cost
kind, own, cost = made(60); skip = np.full(60, 3.0, np.float32)
check('a sound made from a text is threaded back onto it', (R.thread(cost, kind, skip)[0] == own).mean() > 0.98 and (R.follow(cost, kind, skip, 0, 10)[0] == own).mean() > 0.98)

alike = [0, 0, 0]; N = 2000
for _ in range(N):
    n, m, K = int(rng.integers(2, 120)), int(rng.integers(3, 90)), int(rng.integers(2, 8)); cost, kind, skip = f32(rng.random((n, K)) * 3), u8(rng.integers(0, K, m)), f32(rng.random(m) * 3)
    out, fit = R.thread(cost, kind, skip); o, c = B.thread(cost, kind, skip); alike[0] += (o == out).all() and abs(c - fit) < 1e-4
    alike[1] += abs(B._b.beads_cost(cost, n, kind, m, K, skip) - c) == 0
    start, reach = int(rng.integers(0, m)), int(rng.integers(2, 40)); out, stood, fit = R.follow(cost, kind, skip, start, reach); o, live, c = B.follow(cost, kind, skip, start, reach); alike[2] += (o == out).all() and (live == stood).all() and abs(c - fit) < 1e-4
check('beads.c gives the reference\'s threading, its cost alone, and its following', alike == [N] * 3, '%d, %d and %d of %d' % (*alike, N))

def walked(cost, kind, skip, start, reach, ahead, step):
    """Following with a look-ahead, plainly: the reference's following of the sound up to where it has heard, its last beads thrown away."""
    n = len(cost); out = np.empty(n, int); done = 0
    while done < n:
        heard = min(n, done + ahead + step); settled = n if heard == n else done + step; out[done:settled] = R.follow(cost[:heard], kind, skip, start, reach)[0][done:settled]; done = settled
    return out
ahead_alike = 0
for _ in range(400):
    n, m, K = int(rng.integers(2, 90)), int(rng.integers(3, 60)), int(rng.integers(2, 6)); cost, kind, skip = f32(rng.random((n, K)) * 3), u8(rng.integers(0, K, m)), f32(rng.random(m) * 3)
    start, reach, ahead, step = int(rng.integers(0, m)), int(rng.integers(2, 40)), int(rng.integers(0, 30)), int(rng.integers(1, 12)); o, live = B.walk(cost, kind, skip, start, ahead, reach=reach, step=step); ahead_alike += (o == walked(cost, kind, skip, start, reach, ahead, step)).all() and (live == R.follow(cost, kind, skip, start, reach)[1]).all()
check('following with a look-ahead gives what the reference, heard that far, reads back', ahead_alike == 400, '%d of 400' % ahead_alike)
kind, own, cost = made(3000, gain=0.6); skip = np.full(3000, 3.0, np.float32); a, _ = B.walk(cost, kind, skip, 0); b, _ = B.walk(cost, kind, skip, 2999, back=True); c, _ = B.walk(f32(cost + 1000), kind, skip, 0)
check('a long sound is followed from its first bead and back from its last; sums do not grow', min((x == own).mean() for x in (a, b, c)) > 0.95, '%.1f, %.1f and %.1f%% of the frames' % tuple(100 * (x == own).mean() for x in (a, b, c)))

t = B.Text(['Shoes, a cat.', 'The sea']); k6 = B.Text(['Shoes, a cat.', 'The sea'], B.SIX); P, Q = B.FIVE[PAUSE], PAUSE
check('one bead for each sound of the letters', list(k6.kind) == [HUSH, VOWEL, VOWEL, HISS, Q, VOWEL, STOP, VOWEL, STOP, Q, Q, STOP, VOWEL, HISS, VOWEL, VOWEL, Q] and list(k6.starts) == [0, 11], '%d beads' % len(k6))
check('five kinds: the hushed hiss is a hiss, a pause is cheap to pass over', t.kind[0] == HISS and t.kind.max() == 4 and (t.skip[t.kind == P] == B.SKIP_PAUSE).all() and (t.skip[t.kind != P] == B.SKIP).all() and list(t.back) == [VOWEL, SOFT, STOP, HISS, PAUSE])
u = B.Text(['A cat.', 'The sea'], sentences=True); check('one pause between two sentences, whether the first has a full stop or not', list(u.starts) == [0, 5] and list(u.kind[-2:]) == [0, P] and u.kind[4] == P and u.kind[3] != P)
h = f32(rng.random((40, 6))); s = B.scores(h); check('the scores are the model\'s own, the pause what is left of sound', np.allclose(s[:, :4], h[:, 1:5]) and np.allclose(s[:, 4], 1 - h[:, 0]))

class Planted(B.Text):
    """A text of beads made by hand."""
    def __init__(self, kind): self.kind, self.skip = u8(kind), np.full(len(kind), 3.0, np.float32)
kind, own, cost = made(6000, gain=0.5); text = Planted(kind); found = []; pieces = 0
for a in (3000, 9000, 15000, 21000):
    n = 1498; (one, m1, fits), (two, m2, _) = B.search(cost[a:a + n], text), B.search(cost[a + n // 2:a + n // 2 + n], text); half = int(n / 50 * B.A_SECOND)
    slow, _, margin = R.rival(cost[a:a + n], kind, text.skip, 2 * half, half); pieces += abs(margin - m1) < 1e-4 and slow == half * int(np.argmin(fits)); found.append(((one == own[a:a + n]).mean() > 0.95, m1 >= B.RIVAL, B.agree(one, two)))
check('a search with no guess finds the place, as the reference does, sure by the rival and by two searches', all(all(x) for x in found) and pieces == 4)
noise = [f32(rng.random((2247, 5)) * 0.4 + 1) for _ in range(20)]; got = [(B.search(x[:1498], text), B.search(x[749:], text)) for x in noise]
check('a sound that belongs nowhere is believed by neither sign', not any(a[1] >= B.RIVAL and B.agree(a[0], b[0]) for a, b in got), 'by the rival %d, by two searches %d of 20' % (sum(a[1] >= B.RIVAL for a, _ in got), sum(B.agree(a[0], b[0]) for a, b in got)))
at = own[9000 + 700]; near = B.find(cost[9000:10498], text, int(at) + 100)[0]; check('a jump with a guess 8 s off', (near == own[9000:10498]).mean() > 0.95 and B.reached(near, int(own[9500])) is not None and B.reached(near, 5999) is None)
alike = 0
for _ in range(400):
    n, m, K, half = int(rng.integers(8, 80)), int(rng.integers(30, 160)), int(rng.integers(2, 8)), int(rng.integers(3, 30)); cost, kind, skip = f32(rng.random((n, K)) * 3), u8(rng.integers(0, K, m)), f32(rng.random(m) * 3)
    fits, under = B.pieces(cost, kind, skip, half); each = [R.thread(cost, kind[a:a + 2 * half], skip[a:a + 2 * half]) for a in range(0, max(1, m - half), half)]
    some = np.sort(rng.choice(len(fits), int(rng.integers(1, len(fits) + 1)), replace=False)); f2, u2 = B.pieces(cost, kind, skip, half, some); alike += (f2 == fits[some]).all() and (u2 == under[some]).all() and np.array_equal(B.fits_of(cost, kind, skip, half), fits) and len(each) == len(fits) and all(abs(c - f) < 1e-4 and [a * half + o[q] for q in (n // 4, n // 2, n // 2 + n // 4)] == list(u) for a, ((o, c), f, u) in enumerate(zip(each, fits, under)))
check('a clip on every piece, or on some: the reference\'s costs, and its beads at the quarters, with nothing read back', alike == 400, '%d of 400' % alike)
alike = 0
for _ in range(200):
    n, m = int(rng.integers(1, 5)), int(rng.integers(2, 6)); rows, q1, q3, hop = f32(rng.random((n, m)) * 9), rng.integers(0, 30, (n, m)), rng.integers(0, 30, (n, m)), 6.0; best = np.full((n, m), 1e9)
    for way in itertools.product(range(m), repeat=n):
        total = sum(rows[k][w] for k, w in enumerate(way)) + sum(min(2.0 * abs(int(q3[k][way[k]]) - int(q1[k + 1][way[k + 1]])), hop) for k in range(n - 1))
        for k, w in enumerate(way): best[k][w] = min(best[k][w], total)
    alike += np.allclose(B.chained(rows, q1, q3, hop), best, atol=1e-4)
check('a chain of clips costs what the cheapest of every chain costs', alike == 200, '%d of 200' % alike)
rows = f32(rng.random((30, 12))); rows[:, 4] -= 5; near = np.abs(np.arange(30)[:, None] - np.arange(30)[None]) <= 2; out = B.unmagnet(rows, near); check('a piece that is cheap for every clip is so no more', abs(out[:, 4].mean()) < 0.3 and (rows.argmin(1) == 4).all() and (out.argmin(1) == 4).mean() < 0.4)
c = f32(rng.random((11, 5))); check('half detail: two frames in one; passing a bead 1.5, a pause as before', B.blur(c).shape == (5, 5) and np.allclose(B.blur(c)[1], (c[2] + c[3]) / 2) and list(B.light(f32([3, 0.5]))) == [1.5, 0.5])
flat = f32(np.full((500, 5), 0.2)); flat[:, 0] = 0.9; flat[100:110, 2] = 0.8; own = B.own_costs(flat); check('a kind that is heard everywhere costs no less than another', abs(own[300, 0] - own[300, 1]) < 0.01 and own[105, 2] < own[105, 0] - 1)
def told_of(cost, kind, skip, path): return sum(cost[i][kind[j]] for i, j in enumerate(path)) + sum(skip[a + 1] for a, b in zip(path, path[1:]) if b - a == 2)
alike = joined = 0
for _ in range(600):
    n, m, K = int(rng.integers(1, 90)), int(rng.integers(1, 60)), int(rng.integers(2, 6)); cost, kind, skip = f32(rng.random((n, K)) * 3), u8(rng.integers(0, K, m)), f32(rng.random(m) * 3); want, fit = R.nail(cost, kind, skip); got = [B.nail(cost, kind, skip, most) for most in (1 << 20, 200, 1)]
    if want is None or (n == 1 and m > 1): alike += all(g is None for g in got); continue
    joined += 1; alike += all(g is not None and g[0] == 0 and g[-1] == m - 1 and set(np.diff(g)) <= {0, 1, 2} and abs(told_of(cost, kind, skip, g) - fit * n) < 1e-3 for g in got)
check('nailed at both ends, whole or halved down to nothing: the least cost there is, as the reference finds it', alike == 600 and joined > 200, '%d of 600, %d that can be joined' % (alike, joined))
kind, own, cost = made(9000, gain=0.6); skip = np.full(9000, 3.0, np.float32); a = B.nail(cost, kind, skip, 1 << 40); b = B.nail(cost, kind, skip, 1 << 20); check('a hole of %.0f minutes: the same nailed in a megabyte as in %.0f' % (len(cost) / 3000, len(cost) * 9000 / 1e6), (a == b).mean() > 0.999 and (b == own).mean() > 0.99, '%.2f%% of the frames alike, %.2f%% true' % (100 * (a == b).mean(), 100 * (b == own).mean()))
at = np.arange(40) * 100; bead = at * 0.2; moved = np.concatenate([bead[:10], bead[20:30], bead[10:20], bead[30:]]); stray = moved.copy(); stray[5] += 5000
check('islands: one where nothing moved, four where two blocks changed places, a stray clip in none', [len(i) for i in B.islands(at, bead, 0.2)] == [40] and [len(i) for i in B.islands(at, moved, 0.2)] == [10] * 4 and [len(i) for i in B.islands(at, stray, 0.2)] == [9, 10, 10, 10] and B.islands([0, 100], [0, 20], 0.2) == [] and B.islands([], [], 0.2) == [])
alike = 0
for _ in range(200):
    n = int(rng.integers(1, 9)); at, bead = np.sort(rng.choice(200, n, replace=False)), rng.integers(0, 200, n); ok = lambda p, q: 0.5 * (at[q] - at[p]) < bead[q] - bead[p] < 2 * (at[q] - at[p]); best = max(len(c) - 1.5 * sum(not ok(p, q) for p, q in zip(c, c[1:])) for r in range(1, n + 1) for c in itertools.combinations(range(n), r)); i = B.islands(at, bead, 1.0, least=1); alike += abs(sum(map(len, i)) - 1.5 * (len(i) - 1) - best) < 1e-9 and all(ok(p, q) for x in i for p, q in zip(x, x[1:]))
check('islands keep as much as the best of every choice', alike == 200, '%d of 200' % alike)
print('%d failed' % len(failed) if failed else 'all passed'); sys.exit(bool(failed))
