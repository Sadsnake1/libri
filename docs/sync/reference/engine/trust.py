"""Step J1: which layings to believe. Three signs, asked of the same jumps, for near (1 to 2 s off) and lost (more) places apart.

  python3 trust.py ask   --name A --book B --audio A --kept KEPT --out OUT --numbers G.npy --tag=TAG [--even --paced] [--reach 90] [--threads 4]
  python3 trust.py table --names A B C --out OUT --tag=TAG

Walls: the path leans on its speed limits under 20% (15% to keep a stretch). Neighbors: the stretches 20 s before and after are laid too, and each
puts the 10 s it shares at the same place, to within half a second at the middle; both must. Rival: the best place elsewhere costs over 1.02
times this one's. ask reads what `pairs.py ask` left behind (state-NAMETAG.npz: the model and the way after each round) and asks six
jumps round each known place, their stretches 10, 6 and 2 s before and after it."""
import argparse, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); [sys.path.insert(0, p) for p in (os.path.join(os.path.dirname(HERE), 'model'), os.path.dirname(HERE), HERE)]
from hear import Hearing
from rounds import EVERY, FPS, STRETCH, TAKE, Engine, Span
SAME = 25; RIVAL = 1.02; OFFSETS = (-10, -6, -2, 2, 6, 10); SHARED = STRETCH - EVERY; IN = SHARED // 5

def agree(first, second):
    """Two paths in the same picture, the second's stretch EVERY frames after the first's: how far apart, in frames of the picture, they put the
    sound they share (the middle of the difference over the share's own middle)."""
    return float(np.median(np.abs(first[EVERY + IN:EVERY + SHARED - IN].astype(np.int64) - second[IN:SHARED - IN])))
def neighbors(engine, n, f, path):
    """How far apart, at worst, the stretch at frame f and those beside it put what they share; None when it has none."""
    s = engine.spans[n]; got = []
    if f - EVERY >= s.a: got.append(agree(engine.place(n, f - EVERY)[0], path))
    if f + EVERY + STRETCH <= s.b: got.append(agree(path, engine.place(n, f + EVERY)[0]))
    return max(got) if got else None
def signs(engine, asked):
    """asked: (span, the place in its picture, the frame of the sound it is at, the stretch's first frame). For each: how far off (s), the lean, how
    far the neighbors are apart (s; 99 with none), the rival."""
    def one(j):
        n, at, true, f = j; path, _, lean = engine.place(n, f); miss = abs(f + int(np.argmax(path >= at)) - true) / FPS if path[0] < at < path[-1] else 99.0
        d = neighbors(engine, n, f, path); return miss, lean, 99.0 if d is None else d / FPS, engine.elsewhere(n, f)
    return np.array(engine.pool.map(one, asked, chunksize=4), float)
def takes(r): w, n, v = r[:, 1] < TAKE, r[:, 2] <= SAME / FPS, r[:, 3] >= RIVAL; return (('walls', w), ('neighbors', n), ('rival', v), ('walls and neighbors', w & n), ('neighbors and rival', n & v), ('all three', w & n & v))

def state(path, r):
    """(the model, the way) after round r, as pairs.py kept them."""
    d = np.load(path); return Hearing([(d['w%d_%d' % (i, r)], d['b%d_%d' % (i, r)]) for i in range(3)], d['mean'], d['sd']), d['way_%d' % r] if 'way_%d' % r in d.files else d['got_%d' % r][d['k_%d' % r], :2]
def whole(pair, held, way, paced):
    """The whole book as one span with the kept way, its picture at the narrator's pace (paced) or the made voices'."""
    from route import Routed, carried
    end = int(pair.dur * FPS) - 2; long = Routed(Span.of(0, end, pair.sents, held, None, True), way); return long if paced else carried(long, Span.of(0, end, pair.sents, held))
def ask(a):
    from collect import Pair
    from letters import KINDS
    pair = Pair(a.book, a.audio, a.kept); held = dict(zip(KINDS, np.load(a.start)['held'].tolist())); g = np.load(a.numbers); T = np.load(os.path.join(a.out, 'truth-%s.npz' % a.name))['rows']; out = {}
    for r in a.rounds:
        model, way = state(os.path.join(a.out, 'state-%s.npz' % (a.name + a.tag)), r); s = whole(pair, held, way, a.paced); e = Engine(g, [s], model, 'piece', a.threads, a.reach * FPS, a.even)
        asked = [(0, s.picture.starts[int(i)], t * FPS, min(max(int(round((t + o - 15) * FPS)), 0), len(g) - STRETCH)) for i, t, _ in T for o in OFFSETS]; out['r%d' % r] = signs(e, asked); e.pool.close(); print('%s round %d: %d jumps' % (a.name, r, len(asked)), flush=True)
    np.savez(os.path.join(a.out, 'signs-%s.npz' % (a.name + a.tag)), **out)
def table(a):
    print('WHICH TO BELIEVE. After %s rounds; each sign: how much it takes of the right, the near, the lost (counts), and the lost it takes in 200 of all it takes' % ', '.join(str(r) for r in a.rounds))
    for n in a.names:
        r = np.concatenate([np.load(os.path.join(a.out, 'signs-%s.npz' % (n + a.tag)))['r%d' % k] for k in a.rounds]); m = r[:, 0]; right, near, lost = m <= 1, (m > 1) & (m <= 2), m > 2
        print('  %s%s: %d jumps, right %d, near %d, lost %d' % (n, a.tag, len(r), right.sum(), near.sum(), lost.sum()))
        for name, t in takes(r): print('    %-20s right %3.0f%% (%d) | near %3.0f%% (%d) | lost %3.0f%% (%d) | lost in 200 taken: %.1f' % (name, 100 * (t & right).sum() / max(1, right.sum()), (t & right).sum(), 100 * (t & near).sum() / max(1, near.sum()), (t & near).sum(), 100 * (t & lost).sum() / max(1, lost.sum()), (t & lost).sum(), 200 * (t & lost).sum() / max(1, t.sum())))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('ask', 'table')); [ap.add_argument(x) for x in ('--name', '--book', '--audio', '--kept', '--out', '--start', '--numbers')]
    ap.add_argument('--names', nargs='+'); ap.add_argument('--rounds', type=int, nargs='+', default=[0, 1, 2]); ap.add_argument('--reach', type=int, default=90); ap.add_argument('--threads', type=int, default=4); ap.add_argument('--even', action='store_true'); ap.add_argument('--paced', action='store_true'); ap.add_argument('--tag', default=''); a = ap.parse_args(); globals()[a.what](a)
