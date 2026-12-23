"""The pause mend: a jump that lands 1 to 2 s off, moved to the end of the longest pause heard near it.

  python3 pause.py --name A --book B --audio A --kept KEPT --start start.npz --out OUT --numbers G.npy --tag=-s

A pause is LEAST frames or more in a row where the model hears no sound. The jumps are trust.py's: six round each known place, by the plan's laying, with the
model and the way after two rounds. Printed: right, near and lost before and after, against the voice's pairing; and the same with the jump pushed off
on purpose. The voice's pairing puts some places at the START of the pause before the sentence (SELF-TAUGHT.md, E2), so each is measured a second time
against the sound alone: `begins`, the loudest rise within 1.6 s of the yardstick, which no model heard."""
import argparse, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); [sys.path.insert(0, p) for p in (os.path.join(os.path.dirname(HERE), 'model'), os.path.dirname(HERE), HERE)]
from rounds import FPS, STRETCH, Engine
REACH = 2 * FPS; LEAST = 10

def snap(sound, f, reach=REACH, least=LEAST):
    """The frame after the longest pause that ends within reach of frame f; f itself where there is none."""
    f = int(f); a, b = max(0, f - 2 * reach), min(len(sound), f + reach + 1); still = np.concatenate([[0], sound[a:b, 0] < 0.5, [0]]).astype(int); d = np.diff(still); on, end = np.flatnonzero(d == 1), np.flatnonzero(d == -1)
    use = (end - on >= least) & (np.abs(end + a - f) <= reach); return f if not use.any() else int(a + end[use][np.argmax((end - on)[use])])
def begins(loud, f, reach=80):
    """The frame near f where the sound rises most: the mean loudness of the 0.3 s after less that of the 0.3 s before."""
    c = np.concatenate([[0.0], np.cumsum(loud[f - reach - 15:f + reach + 16], dtype=np.float64)]); k = np.arange(15, 2 * reach + 16); return int(f - reach + np.argmax(c[k + 15] + c[k - 15] - 2 * c[k]))
def main(a):
    from collect import Pair
    from letters import KINDS
    from trust import OFFSETS, state, whole
    pair = Pair(a.book, a.audio, a.kept); held = dict(zip(KINDS, np.load(a.start)['held'].tolist())); g = np.load(a.numbers); T = np.load(os.path.join(a.out, 'truth-%s.npz' % a.name))['rows']; model, way = state(os.path.join(a.out, 'state-%s.npz' % (a.name + a.tag)), 2)
    s = whole(pair, held, way, False); e = Engine(g, [s], model, 'piece', a.threads, a.reach * FPS); rows = []
    def one(j):
        i, t, o = j; at = s.picture.starts[int(i)]; f = min(max(int(round((t + o - 15) * FPS)), 0), len(g) - STRETCH); p, _, lean = e.place(0, f); return (f + int(np.argmax(p >= at)) if p[0] < at < p[-1] else -1), t * FPS, lean
    r = np.array(e.pool.map(one, [(i, t, o) for i, t, _ in T for o in OFFSETS], chunksize=4), float); r = r[r[:, 1] > 200]; own = np.array([begins(g[:, 22], int(round(t))) for t in r[:, 1]], float); found = r[:, 0] >= 0; share = lambda x, y, use: tuple(100 * v.mean() for v in (lambda m: (m <= 1, (m > 1) & (m <= 2), m > 2))(np.where(found, np.abs(x - y) / FPS, 99.0)[use]))
    new = np.array([snap(e.sound, f) if f >= 0 else f for f in r[:, 0]], float); moved = found & (new != r[:, 0]); take = r[:, 2] < 0.2; al = np.ones(len(r), bool); L = '%5.1f / %4.1f / %4.1f'
    print('%s: %d jumps, a pause heard within 2 s of %d; the yardstick lies %.2f s (middle) before the rise in the sound, over 0.8 s in %.0f%%' % (a.name, len(r), moved.sum(), np.median(own - r[:, 1]) / FPS, 100 * ((own - r[:, 1]) / FPS > 0.8).mean()))
    for lab, y in (('against the voice', r[:, 1]), ('against the rise in the sound', own)):
        for what, use in (('all', al), ('taken', take)): print(('  %-30s %-5s right / near / lost: as it is ' + L + ' | to the pause ' + L) % ((lab, what) + share(r[:, 0], y, use) + share(new, y, use)))
        for push in (1.0, 1.5):
            x = np.concatenate([r[:, 0] + d * push * FPS for d in (-1, 1)]); z = np.array([snap(e.sound, f) if ok else f for f, ok in zip(x, np.tile(found, 2))], float); m = lambda v: 100 * np.where(np.tile(found, 2), np.abs(v - np.tile(y, 2)) <= FPS, False).mean(); print('  %-30s pushed %.1f s off, right: %.0f%%, to the pause %.0f%%' % (lab, push, m(x), m(z)))
    e.pool.close()
if __name__ == '__main__':
    ap = argparse.ArgumentParser(); [ap.add_argument(x) for x in ('--name', '--book', '--audio', '--kept', '--start', '--out', '--numbers')]; ap.add_argument('--tag', default='-s'); ap.add_argument('--threads', type=int, default=4); ap.add_argument('--reach', type=int, default=90); main(ap.parse_args())
