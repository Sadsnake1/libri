"""The pairing screen's engine on the real pairs (LOOP.md, step L2). Numbers only.

  python3 beads_l2.py pair --name A ... [--full] [--threads 4]     the known places, the islands, the times; --full: the full search beside it
  python3 beads_l2.py cost --name A ...                            unpacking and hearing an hour of it, by 1 thread and by 4
The first row grades the clips of 45 s that hold a known place, each on the piece it was found on: L1's way (f), measured as L1 was. The others grade the nailed reading. There a known place is believed when it lies inside an island of 3 sure clips or more. Beside it the stricter way of LOOP.md (6 and 12): and the nailed answers by the two costs within half a second."""
import argparse, os, subprocess, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
import beads as B
from beads_map import CLIP, HALF, Finder, time_of
from beads_pairs import FPS, Book

def row(m, take):
    a = np.abs(m); return ' | '.join('%.1f' % (100 * x.mean()) for x in (a <= 1, (a > 1) & (a <= 2), a > 2, a <= 5, a <= 15)) + ' | %d of %d | %d | %d | %d' % (take.sum(), len(a), (take & (a > 2)).sum(), (take & (a > 5)).sum(), (take & (a > 15)).sum())
def clips(k, f):
    """Every clip that holds a known place, threaded on the piece it was found on: seconds off, and believed (sure, and in an island)."""
    sure = {b for i in f.isles for b, _ in i}; ask = [(c, i, t) for i, t in zip(k.sent, k.sec) for c in range(f.c) if f.at[c] <= t * FPS < f.at[c] + CLIP]
    def one(q):
        c, i, t = q; w = f.found[c][2] * HALF; path = B.thread(f.cost(c, 'own', False), k.text.kind[w:w + 2 * HALF], f.light[w:w + 2 * HALF])[0] + w; b = int(k.text.starts[i]); hit = B.reached(path, b)
        return (f.at[c] + (hit * 2 if hit is not None else (b - path[0]) / f.pace if b <= path[0] else CLIP + (b - path[-1]) / f.pace)) / FPS - t
    return np.array(k.pool.map(one, ask)), np.array([f.at[c] + CLIP // 2 in sure for c, _, _ in ask])
def look(k, f, name):
    """A finished Finder against the known places."""
    own, inside = f.thread('own'); pat, _ = f.thread('pattern'); out = []
    for i, t in zip(k.sent, k.sec):
        b = int(k.text.starts[i]); x, y = time_of(own, inside, b), time_of(pat, inside, b); out.append((99.0 if x is None else x / FPS - t, x is not None and inside[x], x is not None and y is not None and inside[x] and abs(x - y) <= 25))
    cm, cs = clips(k, f); print('  | %s, each clip by itself | %s |' % (name, row(cm, cs)))
    m, isle, two = (np.array(z) for z in zip(*out)); isle, two = isle.astype(bool), two.astype(bool); ok = np.sort(np.concatenate([[c for c, _ in i] for i in f.isles])) if f.isles else np.zeros(0); gap = max(np.diff(np.concatenate([[0], ok, [f.n]]))) / 3000
    print('  | %s, believed inside islands | %s |\n  | %s, and by both nails | %s |' % (name, row(m, isle), name, row(m, two)))
    print('    sure clips %d of %d, %d islands of 3 or more; %.1f of %.1f minutes in none; the widest stretch with nothing sure %.1f minutes' % (sum(s for _, s in f.sure), f.c, len(f.isles), (~inside).sum() / 3000, f.n / 3000, gap), flush=True)
    for x, t in zip(m, k.sec):
        if abs(x) > 2: q = np.searchsorted(ok, t * FPS); print('      off by %.1f s: minute %.1f, between sure clips %.0f s apart' % (x, t / 60, ((ok[q] if q < len(ok) else f.n) - (ok[q - 1] if q else 0)) / FPS))
    return m, isle, two, own, inside
def pair(a):
    k = Book(a, a.threads); k.hear(k.model(0)); print('%s: %.1f h, %d beads, %d known places, %d threads' % (a.name, len(k.g) / 180000, len(k.text), len(k.sent), a.threads)); h = len(k.g) / 180000; f = Finder(k.scores, k.text, k.pool).run()
    print('  | | Right | Near | Lost | Within 5 s | Within 15 s | Believed | Over 2 s | Over 5 s | Over 15 s |'); m, isle, two, own, inside = look(k, f, 'scouts'); left = {'m': m, 'isle': isle, 'two': two, 'own': own, 'inside': inside, 'sure': np.array(f.sure), 'found': np.array(f.found), 'sent': k.sent, 'sec': k.sec}
    print('    scouts sure %d of %d; over the whole text %d clips for want of scouts that fit, %d for 3 not sure in a row, of %d; the work %.1f%% of the full search' % (len(f.scouts), f.asked, f.no_scouts, f.runs, f.c, 100 * f.work / (6.0 * f.c * f.p)))
    print('    seconds an hour of audiobook, %d threads: searching %.2f (%s); nailing %.2f' % (a.threads, sum(f.took[x] for x in ('scouts', 'pages', 'whole text')) / h, ', '.join('%s %.2f' % (x, f.took[x] / h) for x in ('scouts', 'pages', 'whole text')), sum(v for x, v in f.took.items() if 'nailing' in x) / h), flush=True)
    print('    the same work on a phone: beads_phone %d %.3f %d %d %d %d' % (a.threads, h, f.p * HALF + HALF, f.c, f.scouted, len(f.whole)))
    if len(f.isles) > 1:
        for i in f.isles: print('      island: minutes %.1f to %.1f, %d clips, the text %.1f minutes %s where the sound is at the book\'s pace' % (i[0][0] / 3000, i[-1][0] / 3000, len(i), abs(i[0][1] / f.pace - i[0][0]) / 3000, 'past' if i[0][1] / f.pace > i[0][0] else 'before'))
    if a.name == 'C':
        for lo, hi in ((301, 373), (340, 406)):
            w = slice(lo * 3000, hi * 3000); ks = [q for q in range(f.c) if lo * 3000 <= f.at[q] + CLIP // 2 < hi * 3000]; e = [(max(i[0][0], lo * 3000), min(i[-1][0], hi * 3000)) for i in f.isles if i[-1][0] > lo * 3000 and i[0][0] < hi * 3000]; print('    minutes %d to %d: %d islands, %s minutes of each there; %.1f minutes in none; sure %d of %d clips; %d clips asked the whole text' % (lo, hi, len(e), ', '.join('%.1f' % ((z - y) / 3000) for y, z in e), (~inside[w]).sum() / 3000, sum(f.sure[q][1] for q in ks), len(ks), sum(q in f.whole for q in ks)))
    if a.full:
        g = Finder(k.scores, k.text, k.pool).run(full=True); m2, isle2, two2, own2, in2 = look(k, g, 'full search'); print('    the full search: %.1f s an hour of audiobook' % (g.took['full'] / h)); fa, fb = np.array([x[0] for x in f.found]), np.array([x[0] for x in g.found]); sa, sb = np.array([s for _, s in f.sure]), np.array([s for _, s in g.sure]); ba, bb = (np.array([b for b, _ in x.sure]) for x in (f, g))
        print('    clip by clip: found on the same bead, to 10, %.1f%%; sure in both %d, only by scouts %d, only by the full search %d; the sure ones on the same bead %d of %d' % (100 * (np.abs(fa - fb) <= 10).mean(), (sa & sb).sum(), (sa & ~sb).sum(), (~sa & sb).sum(), (np.abs(ba - bb)[sa & sb] <= 10).sum(), (sa & sb).sum()))
        both = (np.abs(m) < 99) & (np.abs(m2) < 99); print('    known places: %d of %d the same to 0.1 s, %d to 1 s; by scouts and not in full %d, in full and not by scouts %d' % ((np.abs(m - m2)[both] <= 0.1).sum(), len(m), (np.abs(m - m2)[both] <= 1).sum(), ((np.abs(m) <= 2) & (np.abs(m2) > 2)).sum(), ((np.abs(m) > 2) & (np.abs(m2) <= 2)).sum())); w = inside & in2; print('    frames inside islands of both: %.2f%% on the same bead, to 10' % (100 * (np.abs(own - own2)[w] <= 10).mean())); left.update(full_m=m2, full_isle=isle2)
    np.savez(os.path.join(a.out, 'beads-l2-%s.npz' % a.name), **left)
def cost(a):
    """An hour from the middle of the book, unpacked by ffmpeg to one channel at 16 kHz, then heard; 4 threads: four quarters at once."""
    from hear import Hearing, numbers
    d = np.load(os.path.join(a.out, 'state-%s%s.npz' % (a.name, a.tag))); model = Hearing([(d['w%d_0' % i], d['b%d_0' % i]) for i in range(3)], d['mean'], d['sd'])
    def unpack(q): return np.frombuffer(subprocess.run(['ffmpeg', '-loglevel', 'error', '-threads', '1', '-ss', str(q[0]), '-t', str(q[1]), '-i', a.audio, '-ac', '1', '-ar', '16000', '-f', 's16le', '-'], check=True, stdout=subprocess.PIPE).stdout, np.int16)
    for n in (1, 4):
        pool = ThreadPool(n); parts = [(a.at + 3600 / n * i, 3600 / n) for i in range(n)]; t = time.perf_counter(); x = pool.map(unpack, parts); u = time.perf_counter(); pool.map(lambda y: model.hears(numbers(y)), x); print('%s, %d threads, seconds an hour of audiobook: unpacking %.1f, hearing %.1f (%.0f s of sound)' % (a.name, n, u - t, time.perf_counter() - u, sum(map(len, x)) / 16000), flush=True)

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('pair', 'cost')); [ap.add_argument(x, required=True) for x in ('--name', '--book', '--audio', '--kept', '--out')]; ap.add_argument('--at', type=int, default=3600); ap.add_argument('--full', action='store_true'); ap.add_argument('--tag', default='-s'); ap.add_argument('--threads', type=int, default=4); a = ap.parse_args(); globals()[a.what](a)
