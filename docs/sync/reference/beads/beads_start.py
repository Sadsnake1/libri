"""Finding lost places on the real pairs (LOOP.md, step L1): the clips of step B2, 45 s, no guess, by two costs, alone and chained with their neighbors, magnets out, and at half detail.

  python3 beads_start.py start --name A --book B --audio A --kept KEPT --out OUT --round 0 [--again] [--threads 10]

Each clip asked is laid on every piece of the whole book with two clips before it and two after, each half a clip on. --again: only the tables, from what an earlier run left in OUT.
A hop costs 6 spreads (the usual spread of a clip's cost over the pieces), a chain is believed by its own margin at 4 spreads: chain.py's 3 and 2%, in the measure costs.py found to fit either cost.
A place the clip's threading does not pass is given the time it would have at the book's usual pace beyond the clip's end: always 5 s off or more, so right, near and lost are as in B2. Numbers only."""
import argparse, os, time
import numpy as np
import beads as B
from beads_pairs import CLIP, FPS, Book
ALONG = 5; KINDS = ('pattern', 'own'); DETAIL = ('full', 'half'); BELIEVE = 4.0; SAME = 10

def clips(k):
    """B2's clips: (sentence, second, first frame) and, for each, the frames its five begin at and which of the five it is."""
    per = next(o for o in ((-10, 10), (-10, 0, 10), (-10, -4, 4, 10)) if len(o) * len(k.sent) >= 200 or len(o) == 4); half = CLIP // 2; end = len(k.g) - CLIP; out = []
    for i, t in zip(k.sent, k.sec):
        for o in per: lo = min(max(int(round((t + o * 1.5 - 22.5) * FPS)), 0), end); c = min(max(2, ALONG - 1 - (end - lo) // half), lo // half) if lo // half < 2 or (end - lo) // half < 2 else 2; out.append((i, t, lo, c))
    return out, np.array([[lo + (q - c) * half for q in range(ALONG)] for _, _, lo, c in out])
def costs_of(k, own, lo, cost, detail): c = k.cost(lo, lo + CLIP) if cost == 'pattern' else np.ascontiguousarray(own[lo:lo + CLIP]); return c if detail == 'full' else B.blur(c)
def lay(k, own, at, path):
    """Every clip on every piece, by both costs at both details."""
    half = int(CLIP / FPS * B.A_SECOND); starts, where = np.unique(at, return_inverse=True); left = {'where': where.reshape(at.shape), 'starts': starts}; light = B.light(k.text.skip)
    for detail in DETAIL:
        for cost in KINDS:
            t = time.time(); got = k.pool.map(lambda lo: B.pieces(costs_of(k, own, lo, cost, detail), k.text.kind, k.text.skip if detail == 'full' else light, half), starts.tolist(), chunksize=1)
            left['fits_%s_%s' % (cost, detail)] = np.stack([f for f, _ in got]); left['under_%s_%s' % (cost, detail)] = np.stack([u for _, u in got]); print('    laid: %s, %s detail, %d clips, %.0f s' % (cost, detail, len(starts), time.time() - t), flush=True)
    np.savez(path, **left); return left
def choose(d, at, own_place, cost, detail, length, out_magnets, pool):
    """The piece each clip asked takes: (piece, bead under its middle, margin in spreads)."""
    fits, under = d['fits_%s_%s' % (cost, detail)] * CLIP, d['under_%s_%s' % (cost, detail)]; rows, wide = B.spread(fits)
    if out_magnets: s = d['starts']; rows = B.unmagnet(rows, np.abs(s[:, None] - s[None]) < 2.5 * (CLIP // 2)); wide = float(np.median(rows.std(1)))
    def one(j):
        c = own_place[j]; a = min(max(c - length // 2, 0), ALONG - length); w = d['where'][j, a:a + length]; t = B.chained(rows[w], under[w, :, 0], under[w, :, 2], B.HOP * wide)[c - a]; best = int(np.argmin(t)); mid = under[w[c - a], :, 1]; far = np.abs(mid - mid[best]) > B.REACH; return best, mid[best], (t[far].min() - t[best]) / wide
    p, m, g = zip(*pool.map(one, range(len(at)), chunksize=4)); return np.array(p), np.array(m), np.array(g), wide / np.median(fits.min(1))
def missed(k, own, asked, piece, cost, detail):
    """Seconds each place is off when its clip is threaded on the piece it took."""
    half = int(CLIP / FPS * B.A_SECOND); skip = k.text.skip if detail == 'full' else B.light(k.text.skip); a_frame = len(k.text) / len(k.g)
    def one(j):
        (i, t, lo, _), w = asked[j], piece[j]; a = w * half; out = B.thread(costs_of(k, own, lo, cost, detail), k.text.kind[a:a + 2 * half], skip[a:a + 2 * half])[0] + a; bead = int(k.text.starts[i]); hit = B.reached(out, bead); each = 1 if detail == 'full' else 2
        at = hit * each if hit is not None else (bead - out[0]) / a_frame if bead <= out[0] else CLIP + (bead - out[-1]) / a_frame
        return (lo + at) / FPS - t
    return np.array(k.pool.map(one, range(len(asked)), chunksize=4))
def say(miss, take=None):
    m = np.abs(miss)
    if take is None: return ' | '.join('%.1f' % (100 * x.mean()) for x in (m <= 1, (m > 1) & (m <= 2), m > 2, m <= 5, m <= 15))
    n = int(take.sum()); return '%d: %d, %d (%.0f%%)' % (n, (take & (m > 2)).sum(), (take & (m > 5)).sum(), 100 * take[m <= 1].mean() if (m <= 1).any() else 0)
def marks(miss, take):
    """Two marks, printed only: a jump (believed within 5 s, none beyond 15), and what a lit word would ask of a clip (believed within 1 s, half a second)."""
    m = np.abs(miss)[take]; return '%d believed | %.1f%% within 5 s, %d beyond 15 s | %.1f%% within 1 s, %.1f%% within half a second' % (len(m), 100 * (m <= 5).mean(), (m > 15).sum(), 100 * (m <= 1).mean(), 100 * (m <= 0.5).mean()) if len(m) else 'none believed'
WAYS = [('a', 'one clip, pattern', 'pattern', 'full', 1, False), ('b', 'one clip, own average', 'own', 'full', 1, False), ('c', 'chain of 3, pattern', 'pattern', 'full', 3, False), ('c', 'chain of 5, pattern', 'pattern', 'full', 5, False),
        ('d', 'chain of 3, own average', 'own', 'full', 3, False), ('d', 'chain of 5, own average', 'own', 'full', 5, False), ('e', 'chain of 3, own, magnets out', 'own', 'full', 3, True), ('e', 'chain of 5, own, magnets out', 'own', 'full', 5, True),
        ('f', 'chain of 3, own, magnets out, half detail', 'own', 'half', 3, True), ('f', 'chain of 5, own, magnets out, half detail', 'own', 'half', 5, True)]
def start(a):
    t0 = time.time(); k = Book(a, a.threads); k.hear(k.model(a.round)); own = B.own_costs(k.scores); asked, at = clips(k); place = [c for *_, c in asked]; path = os.path.join(a.out, 'beads-l1-%s-%d.npz' % (a.name, a.round)); print('%s, %s: %d clips of 45 s at %d places' % (a.name, 'the start' if a.round == 0 else 'after two rounds', len(asked), len(k.sent)), flush=True)
    d = dict(np.load(path)) if a.again else lay(k, own, at, path); left = {}; other = {'pattern': 'own', 'own': 'pattern'}; got = {}
    def chosen(*w):
        if w not in got: got[w] = choose(d, at, place, *w, k.pool)
        return got[w]
    print('  | | Way | Right | Near | Lost | Within 5 s | Within 15 s | Believed by its margin: how many: over 2 s, over 5 s (of the right ones) | By the two costs agreeing | By both |')
    for step, name, cost, detail, length, out in WAYS:
        piece, mid, margin, share = chosen(cost, detail, length, out); _, mid2, _, _ = chosen(other[cost], detail, length, out); miss = missed(k, own, asked, piece, cost, detail); sure, same = margin >= BELIEVE, np.abs(mid - mid2) <= SAME
        print('  | %s | %s | %s | %s | %s | %s |' % (step, name, say(miss), say(miss, sure), say(miss, same), say(miss, sure & same)), flush=True); left[name] = np.stack([miss, margin, same], 1)
        if step in 'ab':
            w = d['where']; fits, under = d['fits_%s_%s' % (cost, detail)], d['under_%s_%s' % (cost, detail)]; q = [c + 1 if c + 1 < ALONG else c - 1 for c in place]; one, two = (under[w[j, c], np.argmin(fits[w[j, c]])] for j, c in ((0, 0), (0, 0))); agree = []
            for j, (c, e) in enumerate(zip(place, q)): x, y = (under[w[j, z], np.argmin(fits[w[j, z]])] for z in ((c, e) if e > c else (e, c))); agree.append(abs(int(x[2]) - int(y[0])) <= B.WITHIN)
            if step == 'a': f = np.stack([fits[w[j, c]] for j, c in enumerate(place)]); b = f.argmin(1); far = np.abs(np.arange(f.shape[1])[None] - b[:, None]) >= 2; rival = np.where(far, f, np.inf).min(1) / f.min(1) - 1 >= B.RIVAL
            else: rival = sure
            print('       by B2\'s two signs: %s' % say(miss, np.array(agree) & rival), flush=True); left[name + ', two signs'] = np.array(agree) & rival
    if a.round in (0, 2) and os.path.exists(os.path.join(a.out, 'beads-b2-%s.npz' % a.name)): old = np.load(os.path.join(a.out, 'beads-b2-%s.npz' % a.name))['s_45_%d' % a.round]; new = left['one clip, pattern'][:, 0]; both = np.abs(old[:, 0]) < 99; print('  the first row against B2: %d of %d clips the same to a frame, %d of %d believed alike' % ((np.abs(old[both, 0] - new[both]) < 0.021).sum() + (np.abs(new[~both]) > 2).sum(), len(new), ((old[:, 1] >= 0.02) & (old[:, 2] > 0) == left['one clip, pattern, two signs']).sum(), len(new)))
    print('  a spread is %.2f%% of a clip\'s cost by the pattern' % (100 * chosen('pattern', 'full', 1, False)[3]))
    for name in ('one clip, pattern', 'chain of 5, own, magnets out', 'chain of 5, own, magnets out, half detail'): m, g, s = left[name].T; print('  two marks, %s: by the two costs: %s' % (name, marks(m, s > 0))); print('  two marks, %s: by both signs:    %s' % (name, marks(m, (s > 0) & (g >= BELIEVE))))
    np.savez(os.path.join(a.out, 'beads-l1-rows-%s-%d.npz' % (a.name, a.round)), sent=np.array([i for i, *_ in asked]), **left); print('  %.0f s' % (time.time() - t0))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('start',)); [ap.add_argument(x, required=True) for x in ('--name', '--book', '--audio', '--kept', '--out')]; ap.add_argument('--round', type=int, default=0); ap.add_argument('--again', action='store_true'); ap.add_argument('--tag', default='-s'); ap.add_argument('--threads', type=int, default=10); a = ap.parse_args(); globals()[a.what](a)
