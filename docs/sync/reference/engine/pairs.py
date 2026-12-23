"""Step E2: the engine on the real pairs, measured by the pairing the voice made. Counts, shares and seconds only; no text of any book.

  python3 pairs.py truth --name A --book B --audio A --kept KEPT --frames OUT/A.npz --model model.bin --out OUT [--found search-A.npz]
  python3 pairs.py ask   --name A --book B --audio A --kept KEPT --start start.npz --out OUT [--reach 30 90] [--threads 8]
  python3 pairs.py table --names A B C D --out OUT

truth: the moments the voice's pairing is sure of (collect.py's; C's are those both voices find, --found). Round each the voice reads a minute,
that is laid through the shipped model, and the sentence that begins nearest the middle is kept with its second.
ask: the engine is given where chapters begin and end in the sound and which sections they hold, found from their lengths alone
(phone_search.Chapters' runs), and the text. A jump: a stretch 10 s before and one 10 s after each kept sentence's start; right within a
second of where the voice's pairing has it. --reach: how many seconds of text each side of the guess a stretch is laid in; the trial's is 30.
--numbers: the sound's 23 numbers a frame, kept from another run (hear.py's `numbers`).
--mend: the way's holes filled from the sure places at both ends, and nothing out of order let in (order), or parts read in another order kept as
pieces of their own (swapped).
--ends route also leaves state-NAMETAG.npz: the model and the way after each round (trust.py reads it).
--ends route (step E5): no chapters; the whole book is one span and its guess is route.py's way, searched for by the start model (or read from
--way), and searched again after each round where nothing was sure.
A moment whose sentence is in another chapter than its sound, or in none, is a jump not right."""
import argparse, os, sys, time
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); [sys.path.insert(0, p) for p in (os.path.join(os.path.dirname(HERE), 'model'), os.path.dirname(HERE), HERE)]
import voice as V
from collect import AT_F, HALF_S, Pair, WIN_F
from hear import FPS, Hearing, numbers
from letters import KINDS
from phone_search import Chapters, Search, energies
from multiprocessing.pool import ThreadPool
from rounds import STRETCH, TAKE, Engine, Span
from route import Routed, carried, covered, mended, route
BAR = 2.285; MIDDLE = 749

def truth(a):
    from check import starts_in
    from classes import moments, nearest
    from net import Net
    t0 = time.time(); pair = Pair(a.book, a.audio, a.kept); net = Net.load(a.model); S = Search(pair.sents, pair.say(a.voice), pair.sound, pair.dur, model=net); rows = []; asked = 0
    for t, ch in zip(*moments(a, S)):
        x = np.asarray(pair.sound(t - HALF_S, t + HALF_S), np.float32)
        if len(x) < 2 * HALF_S * 16000: continue
        asked += 1; S.spoken.clear(); R, i0, st = S.minute(ch); path, fit = V.lay(net.through(energies(x, S.plain))[AT_F:AT_F + WIN_F], R); at = starts_in(path, np.array(st)); k = nearest(at)
        if fit < BAR and k is not None: rows.append((i0 + k, t - HALF_S / 2 + at[k] / FPS, fit))
    np.savez(os.path.join(a.out, 'truth-%s.npz' % a.name), rows=np.array(rows)); print('%s: %d moments, %d kept as the yardstick (%.0f s)' % (a.name, asked, len(rows), time.time() - t0), flush=True)

def spans_of(pair, held, told=None, paced=False):
    """The chapters by their lengths alone: (spans, the first sentence of each, whether the lengths are trusted). told: the yardstick's
    places; each section's ends are then read off the line through them (--ends voice: to find a fault with, never a result)."""
    c = Chapters(pair.sections, pair.marks); C = np.concatenate([[0], np.cumsum([len(s) + 1 for s in pair.sents])]); out, first = [], []; ends = np.cumsum(pair.sections)
    if told is not None:
        x, y = C[told[:, 0].astype(int)], told[:, 1]; o = np.argsort(x); x, y = x[o], np.maximum.accumulate(y[o]); p = (y[-1] - y[0]) / (x[-1] - x[0]); x, y = np.concatenate([[0], x, [C[-1]]]), np.concatenate([[max(0.0, y[0] - x[0] * p)], y, [min(pair.dur, y[-1] + (C[-1] - x[-1]) * p)]])
        e = np.concatenate([[0], ends]); t = np.interp(e, x, y); c.runs = list(zip(e, t, e[1:], t[1:]))
    for x0, y0, x1, y1 in c.runs:
        i, j = (int(np.argmin(np.abs(C - x))) for x in (x0, x1)); a, b = int(round(y0 * FPS)), min(int(round(y1 * FPS)), int(pair.dur * FPS) - 2)
        if j > i and b - a > STRETCH: out.append(Span.of(a, b, pair.sents[i:j], held, [bool(np.abs(ends - C[n + 1]).min() < 0.5) for n in range(i, j)], paced)); first.append(i)
    return out, np.array(first), c.trusted

def ask(a):
    t0 = time.time(); say = lambda s: print(s, flush=True); pair = Pair(a.book, a.audio, a.kept); start = Hearing.load(a.start); held = dict(zip(KINDS, np.load(a.start)['held'].tolist())); hours = pair.dur / 3600
    T = np.load(os.path.join(a.out, 'truth-%s.npz' % a.name))['rows']; spans, first, sure = spans_of(pair, held, T if a.ends == 'voice' else None, a.paced) if a.ends != 'route' else ([Span.of(0, int(pair.dur * FPS) - 2, pair.sents, held, None, a.paced)], np.array([0]), False); t1 = time.time(); g = np.load(a.numbers) if a.numbers and os.path.exists(a.numbers) else numbers(pair.pcm); a.numbers and not os.path.exists(a.numbers) and np.save(a.numbers, g); decode = time.time() - t1; asked, miss, lost = [], [], 0
    for sent, sec, _ in T:
        i = int(sent); f = sec * FPS; n = next((k for k, s in enumerate(spans) if s.a <= f < s.b), None)
        for off in (-10, 10):
            lo = int(round((sec + off - 15) * FPS))
            if n is None or not first[n] <= i < first[n] + len(spans[n].picture.starts): lost += 1; continue
            at = spans[n].picture.starts[i - first[n]]; lo = min(max(lo, 0), len(g) - STRETCH); asked.append((n, at, f, lo)); miss.append((at - spans[n].guess(f)) / FPS)
    missed = lambda: np.abs([(at - spans[n].guess(f)) / FPS for n, at, f, _ in asked]); way = None
    if a.ends == 'route':
        long = Span.of(0, int(pair.dur * FPS) - 2, pair.sents, held, None, True); z = np.load(a.way) if a.way else None; t2 = time.time(); m0 = missed(); first_way = (z['got'], z['k']) if z else None; pool = ThreadPool(a.threads)
        if z is None: _, *first_way = route(start.hears(g), long, pool); np.savez(os.path.join(a.out, 'route-%s.npz' % a.name), got=first_way[0], k=first_way[1])
        say('%s: a way through the book: %d of %d searches in it (%.0f s); one line through the book misses by %.0f s (middle), %.0f (9 in 10)' % (a.name, len(first_way[1]), len(first_way[0]), time.time() - t2, np.median(m0), np.percentile(m0, 90))); routed = Routed(long, first_way[0][first_way[1], :2]); spans[0] = carried(routed, spans[0]); miss = missed()
    along = lambda sound, pool, got, k: Routed(long, mended(sound, long, pool, got, k, a.mend == 'swapped')[:, :2]) if a.mend != 'none' else Routed(long, got[k, :2])
    miss = np.abs(miss); say('%s: %.1f h; %d chapters by %s, the middle one %.0f min, the longest %.0f; %d jumps and %d outside; the guess misses by %.0f s (middle), %.0f (9 in 10); its numbers in %.0f s (%.0f s)' % (
        a.name, hours, len(spans), 'the voice\'s places' if a.ends == 'voice' else 'no length, the whole book one,' if a.ends == 'route' else 'length (%strusted)' % ('' if sure else 'not '), np.median([s.b - s.a for s in spans]) / 3000, max(s.b - s.a for s in spans) / 3000, len(asked), lost, np.median(miss), np.percentile(miss, 90), decode, time.time() - t0)); keep, every = [], {}
    for reach in a.reach:
        e = Engine(g, spans, start, a.scale, a.threads, reach * FPS, a.even, a.rival)
        if a.ends == 'route': way, routed = tuple(first_way), along(e.sound, e.pool, *first_way); e.spans[0] = carried(routed, e.spans[0]); miss = missed()
        kept = {'mean': e.model.mean, 'sd': e.model.sd}
        def keep_state(r):
            kept.update({c + '%d_%d' % (i, r): v for i, l in enumerate(e.model.layers) for c, v in zip('wb', l)}, **{'got_%d' % r: way[0], 'k_%d' % r: way[1], 'way_%d' % r: np.stack([routed.f[1:-1], routed.r[1:-1]], 1)}); np.savez(os.path.join(a.out, 'state-%s.npz' % (a.name + a.tag)), **kept)
        if way: keep_state(0)
        if way: say('  the way: %d places; the guess misses by %.0f s (middle), %.0f (9 in 10), %.0f (most)' % (len(routed.f) - 2, np.median(miss), np.percentile(miss, 90), miss.max()))
        for r in range(a.rounds + 1):
            j = e.jumps(asked); j = np.concatenate([j, np.tile([0.0, 99.0, 1.0, 1.0], (lost, 1))]); ok, take = j[:, 0] > 0, j[:, 2] < TAKE; every['j_%d_%d' % (reach, r)] = j; row = [reach, r, 100 * ok.mean(), 100 * (take & ok).mean(), 100 * (take & ~ok).mean(), len(j), 0, 0, 0, 0, e.hearing / hours, hours]
            near = np.concatenate([miss < reach, np.zeros(lost, bool)]); extra = 100 * ok[near].mean() if near.any() else 0.0
            if r < a.rounds: n, of, lay, fit = e.round(); row[6:10] = n, of, lay / hours, fit / hours
            keep.append(row + [100 * near.mean(), extra]); say('  %s reach %d s, round %d: right %.0f%% (%.0f%% of the jumps the guess is near enough for) | %.0f / %.1f | trusted %d of %d (%.0f s)' % (a.name, reach, r, row[2], extra, row[3], row[4], row[6], row[7], time.time() - t0))
            if r < a.rounds and not row[9]: break
            if r < a.rounds and a.ends == 'route':
                t2 = time.time(); r1, *way = route(e.sound, routed, e.pool, way if a.mend == 'none' else (way[0], covered(way, routed)))
                if isinstance(r1, Routed): routed = along(e.sound, e.pool, *way); e.spans[0] = carried(routed, e.spans[0]); miss = missed()
                say('    searched again: %d of %d in the way (%.0f s); the guess misses by %.0f s (middle), %.0f (9 in 10), %.0f (most)' % (len(way[1]), len(way[0]), time.time() - t2, np.median(miss), np.percentile(miss, 90), miss.max())); keep_state(r + 1)
        np.savez(os.path.join(a.out, 'engine-%s.npz' % (a.name + a.tag)), rows=np.array(keep), **every); e.pool.close()

def split(j):
    """Of every jump asked, in percent: right (within 1 s), near (1 to 2 s off) and lost (more than 2 s off, or not in the path), each (taken,
    not taken) by the walls."""
    miss, take = j[:, 1], j[:, 2] < TAKE; return [(100 * (w & take).mean(), 100 * (w & ~take).mean()) for w in (miss <= 1, (miss > 1) & (miss <= 2), miss > 2)]
def table(a):
    print('THE ENGINE ON THE PAIRS, against the voice\'s pairing. Percent of all jumps: right within 1 s, near 1 to 2 s off, lost more; each taken + not taken')
    for n in a.names:
        d = np.load(os.path.join(a.out, 'engine-%s.npz' % (n + a.tag)))
        for r in d['rows']:
            (rt, rn), (nt, nn), (lt, ln) = split(d['j_%d_%d' % (r[0], r[1])])
            print('  %s reach %3d s, round %d: right %5.1f (%5.1f + %4.1f) | near %4.1f (%4.1f + %4.1f) | lost %4.1f (%4.1f + %4.1f) | taken wrong %4.1f | trusted %4s | an hour of sound: hearing %.1f s, laying %.1f, training %.1f' % (
                n, r[0], r[1], rt + rn, rt, rn, nt + nn, nt, nn, lt + ln, lt, ln, nt + lt, '%.0f%%' % (100 * r[6] / r[7]) if r[7] else '-', r[10], r[8], r[9]))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('truth', 'ask', 'table'))
    for x in ('--name', '--book', '--audio', '--kept', '--frames', '--model', '--found', '--out', '--start'): ap.add_argument(x)
    ap.add_argument('--names', nargs='+'); ap.add_argument('--voice', default='en-us+f3'); ap.add_argument('--reach', type=int, nargs='+', default=[30, 90]); ap.add_argument('--scale', default='piece'); ap.add_argument('--threads', type=int, default=8); ap.add_argument('--ends', choices=('lengths', 'voice', 'route'), default='lengths'); ap.add_argument('--paced', action='store_true'); ap.add_argument('--even', action='store_true'); ap.add_argument('--way'); ap.add_argument('--mend', choices=('none', 'order', 'swapped'), default='none'); ap.add_argument('--numbers'); ap.add_argument('--rounds', type=int, default=3); ap.add_argument('--rival', type=float, default=0.0); ap.add_argument('--tag', default=''); a = ap.parse_args(); globals()[a.what](a)
