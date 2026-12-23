"""Step B0: the trial's table for a start taught by made voices, made again with this reference.

  python3 beads_trial.py --trial TRIAL --book OPS --start start.npz [--sounds clean:0 score:5 ...] [--rounds 2] [--threads 6]

The book is engine/trial.py's: 23.4 minutes, two chapters, each paragraph's time to half a second. For each sound, by the start model and after
rounds of learning:
  following   each chapter from its first bead, to the end and read back: when does it reach each paragraph
  jumps       30 s of sound round a paragraph's start, begun 10 s early or late, on 370 beads either side of the place counting beads gives.
              The trial left out a jump whose place lay outside those beads; here it is lost, and how many there were is printed
  no guess    the same sound (and 45 s of it) on every piece of the whole text, with both signs: the rival (the best place elsewhere at least
              2% dearer) and a second search, half a clip later, agreeing
Right: within 1 s. Near: 1 to 2. Lost: more, or not in the path. The rounds learn from EVERY followed frame, as that table's did and as BEADS.md
says not to: they are here to make the table again and for nothing else."""
import argparse, os, subprocess, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
import beads as B
from hear import FPS, Hearing, numbers
from start import borrowed
from trial import paragraphs
TOLD = {('clean', 0): ((100, 97, 97), (100, 100, 100)), ('score', 5): ((97, 95, 94), (89, 95, 96)), ('sung', 5): ((82, 89, 87), (79, 91, 91)), ('score', 0): ((76, 76, 62), (76, 80, 62))}
WHAT = ('following', 'jumps', 'no guess, 30 s')

def grades(miss):
    """Right, near, lost, as three rows of yes and no."""
    m = np.array(miss, float); return np.stack([m <= 1, (m > 1) & (m <= 2), m > 2])
def split(miss, take): g = grades(miss); t = np.array(take, bool); return ' '.join('%5.1f (%4.1f + %4.1f)' % (100 * r.mean(), 100 * (r & t).mean(), 100 * (r & ~t).mean()) for r in g)

class Trial:
    """The two chapters, their beads and what the model hears."""
    def __init__(self, P, g, start, kinds, pool):
        self.P, self.g, self.start, self.pool = P, g, start, pool; self.text = B.Text([p[1] for p in P], kinds); self.model = start; own = np.array([p[0] for p in P]); self.chapters = []
        for c in (1, 2):
            i = np.flatnonzero(own == c); end = self.text.starts[i[-1] + 1] if i[-1] + 1 < len(P) else len(self.text); self.chapters.append((i, int(round(P[i[0]][2] * FPS)), int(round(P[i[-1]][3] * FPS)), int(self.text.starts[i[0]]), int(end)))
        self.listen()
    def listen(self): self.scores = B.scores(self.model.hears(self.g), self.text.kinds)
    def cost(self, a, b): return B.costs(self.scores[a:b], self.text.rows)
    def follow(self):
        """(how far off each paragraph's start is reached (s), the frames, the class of each by its bead)."""
        miss, rows, names = [], [], []
        for i, a, b, lo, hi in self.chapters:
            out, _, _ = B.follow(self.cost(a, b), *self.text.part(lo, hi)); rows.append(np.arange(a, b)); names.append(self.text.back[self.text.kind[lo + out]])
            for k in i[1:]: at = B.reached(np.concatenate([[-1], out + lo]), self.text.starts[k]); miss.append(99.0 if at is None else abs(a + at - 1 - self.P[k][2] * FPS) / FPS)
        return miss, np.concatenate(rows), np.concatenate(names)
    def jumps(self):
        """(how far off, was the place on the beads looked at)."""
        def one(j):
            k, a, b, lo, hi, f = j; near = lo + int((f + 749 - a) / (b - a) * (hi - lo)); w0, w1 = max(lo, near - B.REACH), min(hi, near + B.REACH); out, _ = B.thread(self.cost(f, f + 1498), *self.text.part(w0, w1)); bead = self.text.starts[k]; at = B.reached(out + w0, bead)
            return 99.0 if at is None else abs(f + at - self.P[k][2] * FPS) / FPS, w0 < bead < w1
        jobs = [(k, a, b, lo, hi, f) for i, a, b, lo, hi in self.chapters for k in i[1:] for off in (-10, 10) for f in [int(round((self.P[k][2] + off) * FPS)) - 749] if f >= a and f + 1498 <= b]; return list(zip(*self.pool.map(one, jobs)))
    def unguessed(self, seconds):
        """(how far off, the rival's margin, do two searches agree). The second search runs back where the chapter ends too soon."""
        n = seconds * FPS - 2; half = n // 2
        def one(j):
            k, a, b, f = j; g = f + half if f + half + n <= b else f - half; first, margin, _ = B.search(self.cost(f, f + n), self.text); second, _, _ = B.search(self.cost(g, g + n), self.text); at = B.reached(first, self.text.starts[k])
            return 99.0 if at is None else abs(f + at - self.P[k][2] * FPS) / FPS, margin, B.agree(first, second) if g > f else B.agree(second, first)
        jobs = [(k, a, b, f) for i, a, b, _, _ in self.chapters for k in i[1:] for off in (-10, 0, 10) for f in [int(round((self.P[k][2] + off * seconds / 30) * FPS)) - half] if f >= a and f + n <= b and (f + half + n <= b or f - half >= a)]; return [np.array(x) for x in zip(*self.pool.map(one, jobs))]
    def learn(self, rows, names): self.model = self.start.taught([self.g], [rows], [names], np.random.default_rng(3), 6, 256, 5e-4); self.listen()

def main(a):
    t0 = time.time(); P = paragraphs(a.book); x = np.frombuffer(subprocess.run(['ffmpeg', '-loglevel', 'error', '-i', os.path.join(a.book, 'audio', 'mobydick_001_002_melville.mp4'), '-ar', '16000', '-ac', '1', '-f', 's16le', '-'], capture_output=True, check=True).stdout, np.int16).astype(np.float32); start = Hearing.load(a.start); pool = ThreadPool(a.threads); cells = off = 0
    m = borrowed(os.path.join(a.trial, 'trial', 'trial.py'), 'music', 'mix'); b = borrowed(os.path.join(a.trial, 'trial-real', 'realbook', 'diag3.py'), 'bright'); b['music'] = m['music']; pooled = {}
    print('right (believed + not) near (believed + not) lost (believed + not), %. A following and a jump with a guess have no sign of their own.')
    for s in a.sounds:
        name, db = s.split(':'); db = int(db); y = x if name == 'clean' else m['mix'](x, b['bright'](len(x), 77) if name == 'bright' else m['music'](name, len(x), 900 + len(name) + db), float(db)); t = Trial(P, numbers(y), start, B.FIVE, pool)
        if s == a.sounds[0]:
            c = t.cost(20000, 21498); t1 = time.perf_counter(); [B.thread(c, *t.text.part(3000, 3740)) for _ in range(50)]; one = (time.perf_counter() - t1) / 50; t1 = time.perf_counter(); B.search(c, t.text); print('%d beads; one laying of 30 s on 740 beads %.1f ms, a search of the whole text %.0f ms, one thread' % (len(t.text), 1000 * one, 1000 * (time.perf_counter() - t1)))
        for r in range(a.rounds + 1):
            fol, rows, names = t.follow()
            if r in (0, a.rounds):
                J, inside = t.jumps(); got = [fol, np.where(inside, J, 99.0)]; n30, r30, a30 = t.unguessed(30); n45, r45, a45 = t.unguessed(45); got.append(n30); print('%s %d dB, %s (%.0f s)' % (name, db, 'the start' if r == 0 else 'after %d rounds of learning from every followed frame' % r, time.time() - t0))
                for w, v in zip(WHAT[:2], got): g = grades(v); print('  %-16s %3d | right %5.1f near %4.1f lost %4.1f%s' % (w, len(v), *(100 * k.mean() for k in g), '' if w != 'jumps' else ' | %d had their place outside the beads looked at; without those right %.1f' % (len(v) - sum(inside), 100 * grades(np.array(J)[np.array(inside)])[0].mean())))
                for w, miss, riv, two in (('no guess, 30 s', n30, r30, a30), ('no guess, 45 s', n45, r45, a45)):
                    for sign, take in (('the rival', riv >= B.RIVAL), ('two agree', two), ('both', two & (riv >= B.RIVAL))): print('  %-16s %3d | %s | by %s' % (w, len(miss), split(miss, take), sign)); pooled.setdefault((r, w, sign), []).append(np.concatenate([grades(miss), take[None]]))
                if (name, db) in TOLD:
                    for w, v, told in zip(WHAT, got, TOLD[name, db][0 if r == 0 else 1]): d = 100 * grades(v)[0].mean() - told; cells += 1; off += abs(d) > 5; print('  the trial\'s %-14s %3d: %+.1f%s' % (w, told, d, '' if abs(d) <= 5 else '  MORE THAN 5 OFF'))
                sys.stdout.flush()
            if r < a.rounds: t.learn(rows, names)
    print('%d of %d cells within 5 points of the trial\'s' % (cells - off, cells)); print('Every sound together, how many: right, near, lost; believed of each')
    for (r, w, sign), v in pooled.items(): v = np.concatenate(v, 1).astype(bool); print('  round %d, %s, %-9s: %3d %3d %3d ; %3d %3d %3d' % (r, w, sign, *v[:3].sum(1), *(v[:3] & v[3]).sum(1)))
    print('%.0f s' % (time.time() - t0))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); [ap.add_argument(o, required=True) for o in ('--trial', '--book', '--start')]; ap.add_argument('--sounds', nargs='+', default=['clean:0', 'score:5', 'sung:5', 'score:0']); ap.add_argument('--rounds', type=int, default=2); ap.add_argument('--threads', type=int, default=6); main(ap.parse_args())
