"""Step 5 of the model (docs/sync/READ-ALONG.md): the trial, one pair held back at a time.

  python3 check.py fits --name D --book B --audio A --kept KEPT --frames OUT/D.npz --model without-D.bin --files FOLDER --others other.epub ... --out OUT
  python3 check.py table --out OUT --names A B C D            (the bar, and every share under it)
  python3 check.py search --name D ... --bar 1.23 --wrong other.epub    (the search itself with the model: pairing, jumps, the wrong book)
  python3 check.py phone --export VOICES --near near.pcm --model without-D.bin --files FOLDER --bar 1.23   (the phone's own voices)

The model must be one that never heard the pair. TODAY is today as the phone runs it: this voice's band number and voice map,
learned at a first place, and the bar that goes with them. The voices here (--voices) are none the model learned from; the
first stands for the phone's, the second reads the same places for the timing.

fits: every sure moment of the pair (collect.py) as it is and under each held-back sound, its window laid over the right minute
of reading and over far ones: other parts of the same book, and other books. A place is RIGHT when the window lies on the words
it lay on today without the sound, within a second. table: THE BAR is the least fit of any wrong laying, less the share 2.80 is
less than its own (2.870); beside it the fit 1 wrong in 100 comes under, which is not used. Then the share of windows under the
bar and right; how far apart two voices put a sentence's start.
search: the search itself, today's and phone_search's own given the model (by each of the two voices): the pair paired, then the
same moments asked of each as jumps to the book, the ones collect.py was sure of and the ones it was not; how many each finds, how
many stand out of line with the finds round them, how often the two and the two voices agree; and another book's text refused.
With --book made (and made for the other book), the made tone book: its voices' names are tempos (--voices 1.03 0.97).
Printed: counts, shares, seconds, milliseconds and fits. No text of any book. Clips for the ear go to OUT/clips with their
sentences beside them, for the owner of the books alone."""
import argparse, os, sys, time, wave
from multiprocessing.pool import ThreadPool
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
import voice as V
import phone_search as PS
from phone_search import FPS, Search, energies, feats
from collect import AT_F, HALF_S, KEEP_F, NEAR_F, Made, Pair, Reads, WIN_F, WIN_S
from net import Net
from sounds import Files, made as made_sound, middle, mix, seed_of
MARGIN = 2.80 / 2.870                             # how far under its loosest bar today's stands
CLEAN = 'as it is'
CASES = [(CLEAN, None, 0), ('music files, 10 dB', 'music', 10), ('music files, 5 dB', 'music', 5), ('effect files, 5 dB', 'effects', 5), ('choir, 10 dB', 'choir', 10), ('choir, 5 dB', 'choir', 5), ('strings, 5 dB', 'strings', 5)]
WRONG_CASES = (CLEAN, 'music files, 5 dB', 'choir, 5 dB')   # wrong layings are made under these
FAR = 16; POOL = 40                               # wrong minutes a window is laid over, of the pool each pair has
INSIDE_F = 3 * FPS                                # a sentence's start is timed when it lies this far inside the window

def the_pair(a): return Made() if a.book == 'made' else Pair(a.book, a.audio, a.kept)
def text_of(book, pair):
    import real
    return Made.another(pair.sents) if book == 'made' else real.read_book(book)
def under(files, name, case, x, t):
    """The minute of sound x round second t with the case's held-back sound under it."""
    _, kind, level = case
    if kind is None: return x
    n = len(x); s = seed_of('held', name, kind, level, '%.2f' % t); m = files.music('held', n, s) if kind == 'music' else files.effects('held', n, s) if kind == 'effects' else made_sound(kind, n, s)
    return x if m is None else mix(x, m, level, middle(n))
def near(a, b): n = len(a); mid = slice(n // 4, n - n // 4); return bool(np.median(np.abs(a[mid].astype(int) - b[mid].astype(int))) <= NEAR_F)
def starts_in(path, starts):
    """The window's frame each sentence of the reading begins at; -1 where it begins outside, or too near an end."""
    at = np.searchsorted(path, starts, side='left'); ok = (path[0] < starts) & (starts < path[-1]) & (at >= INSIDE_F) & (at < len(path) - INSIDE_F); return np.where(ok, at, -1)

class Side:
    """One voice's reading of a minute, for today (its band number, its map) and for the model."""
    def __init__(self, reads, net): self.r, self.net = reads, net
    def minute(self, ch, S=None):
        S = S or self.r.S; S.spoken.clear(); R, i0, starts = S.minute(ch); e = np.concatenate([energies(S.spoken[i], S.plain) if len(S.spoken[i]) >= V.WIN else np.zeros((0, V.NMEL), np.float32) for i in range(i0, i0 + len(starts))]); S.spoken.clear()
        return dict(today=R, model=self.net.through(e), i0=i0, starts=np.array(starts))
    def lay(self, how, q, m): path, fit = self.r.S.laid(q, m['today']) if how == 'today' else V.lay(q, m['model']); return path, fit, V.lean(path, m[how])

def fits(a):
    say = lambda s: print(s, flush=True); t0 = time.time(); pair = the_pair(a); net = Net.load(a.model); files = Files(a.files); d = np.load(a.frames); assert not set(a.voices) & set(d['voices'].tolist()), 'a voice the model learned from'
    sides = []
    for v in a.voices:
        r = Reads(pair, v); S0 = pair.search(v)
        for t, ch in zip(d['t'], d['ch']):                                         # its band number and map, at the first place it fits
            if r.meet(ch, S0.window(t)) is not None: break
        sides.append(Side(r, net))
    A, B = sides; order = np.random.default_rng(2).permutation(len(d['t']))[:a.windows]; pool = ThreadPool(a.threads); total = A.r.S.C[-1]
    # the wrong minutes: two in three from the same book, the rest from others, read by the first voice
    far = [(ch, A.minute(ch)) for ch in np.linspace(0.02, 0.98, POOL * 2 // 3) * total]
    for b in a.others:
        o = Search(text_of(b, pair), pair.say(a.voices[0]), pair.sound, pair.dur, alpha=A.r.S.alpha, map_bar=None); k = (POOL - POOL * 2 // 3) // len(a.others) + 1
        far += [(None, A.minute(ch, o)) for ch in np.linspace(0.1, 0.9, k) * o.C[-1]]
    rng = np.random.default_rng(4); right, wrong, apart = [], [], []
    for n, i in enumerate(order):
        t, ch = float(d['t'][i]), float(d['ch'][i]); ma, mb = A.minute(ch), B.minute(ch); x = pair.sound(t - HALF_S, t + HALF_S)
        away = [m for c, m in far if c is None or abs(c - ch) > 60 * 15 * 4]; chosen = [away[k] for k in rng.permutation(len(away))[:FAR]]; truth = None
        for c, case in enumerate(CASES):
            e = energies(under(files, a.name, case, x, t), A.r.S.plain)[:KEEP_F]; q = dict(today=feats(e[AT_F:AT_F + WIN_F]), model=net.through(e)[AT_F:AT_F + WIN_F])
            jobs = [(how, m) for how in q for m in [ma, mb] + (chosen if case[0] in WRONG_CASES else [])]; got = pool.map(lambda j: (A if j[1] is not mb else B).lay(j[0], q[j[0]], j[1]), jobs)
            for h, how in enumerate(('today', 'model')):
                mine = [g for g, j in zip(got, jobs) if j[0] == how]; (pa, fa, la), (pb, fb, _) = mine[:2]
                if truth is None: truth = pa
                right.append((c, h, fa, near(pa, truth), fb, la)); wrong += [(c, h, f, l) for _, f, l in mine[2:]]
                ka, kb = starts_in(pa, ma['starts']), starts_in(pb, mb['starts'])
                for k in np.nonzero(ka >= 0)[0]:
                    m = ma['i0'] + k - mb['i0']
                    if 0 <= m < len(kb) and kb[m] >= 0: apart.append((c, h, fa, fb, 1000.0 * abs(int(ka[k]) - int(kb[m])) / FPS))
        if n % 20 == 19: say('  %s: %d windows (%.0f s)' % (a.name, n + 1, time.time() - t0))
    np.savez(os.path.join(a.out, 'fits-%s.npz' % a.name), right=np.array(right), wrong=np.array(wrong), apart=np.array(apart), today_bar=A.r.S.bar)
    say('%s: %d windows, %d wrong layings, bands %.1f, map %s (%.0f s)' % (a.name, len(order), len(wrong), A.r.S.alpha, A.r.S.voice_map is not None, time.time() - t0))

def table(a):
    D = {n: np.load(os.path.join(a.out, 'fits-%s.npz' % n)) for n in a.names}; say = print; bars = {}
    for h, how in enumerate(('today', 'model')):
        w = np.concatenate([D[n]['wrong'][D[n]['wrong'][:, 1] == h][:, 2] for n in a.names]); least = w.min(); bars[h] = float(D[a.names[0]]['today_bar']) if h == 0 else least * MARGIN
        say('%s: %d wrong layings; the least fit of them %.3f; the bar %.3f; 1 in 100 under %.3f' % (how, len(w), least, bars[h], np.percentile(w, 1)))
        say('   the least by pair held back: %s' % ', '.join('%s %.3f' % (n, D[n]['wrong'][D[n]['wrong'][:, 1] == h][:, 2].min()) for n in a.names))
    for h, how in enumerate(('today', 'model')):
        say('\n%-8s windows under the bar and right (under it and not right), by pair held back' % how); say('  %-20s %s' % ('', ''.join('%14s' % n for n in a.names) + '%14s' % 'all'))
        for c, case in enumerate(CASES):
            cells = []; all_ok, all_n = 0, 0
            for n in a.names:
                r = D[n]['right']; r = r[(r[:, 0] == c) & (r[:, 1] == h)]; u = r[:, 2] < bars[h]; ok = u & (r[:, 3] > 0); cells.append('%5.0f%% (%d)' % (100 * ok.mean(), (u & ~ok).sum())); all_ok += ok.sum(); all_n += len(r)
            say('  %-20s %s%13.0f%%' % (case[0], ''.join('%14s' % x for x in cells), 100 * all_ok / all_n))
    say('\nA sentence\'s start by two voices, how far apart, ms (middle / 9 in 10), both under the bar')
    for h, how in enumerate(('today', 'model')):
        for c, case in enumerate(CASES[:3]):
            cells = []
            for n in a.names + ['all']:
                r = np.concatenate([D[m]['apart'] for m in ([n] if n != 'all' else a.names)]); r = r[(r[:, 0] == c) & (r[:, 1] == h) & (r[:, 2] < bars[h]) & (r[:, 3] < bars[h])]; cells.append('%4.0f /%5.0f' % (np.median(r[:, 4]), np.percentile(r[:, 4], 90)) if len(r) > 9 else '-')
            say('  %-8s %-20s %s' % (how, case[0], ''.join('%14s' % x for x in cells)))

def phone(a):
    """The phone's own voices. EXPORT holds a folder for each voice with its reading of the same sentences, 0000.wav on; NEAR is
    20 minutes of the audiobook round them (16 kHz). Every window of it, 10 s apart, is laid over each voice's whole reading: the
    few that hold those sentences should fit, the rest are wrong places by their making."""
    say = lambda s: print(s, flush=True); net = Net.load(a.model); files = Files(a.files); pcm = np.fromfile(a.near, np.int16); dur = len(pcm) / 16000.0; cs = np.arange(HALF_S, dur - HALF_S, 10.0); plain = PS.bank(1.0); pool = ThreadPool(a.threads); bars = {}; T = {}
    def wav(p): w = wave.open(p); x = np.frombuffer(w.readframes(w.getnframes()), np.int16).reshape(-1, w.getnchannels()).mean(1); q = V.resample(x, w.getframerate()); w.close(); return q
    def windows(case): return [energies(under(files, 'phone', case, pcm[int((c - HALF_S) * 16000):int((c + HALF_S) * 16000)], c), plain)[:KEEP_F] for c in cs]
    E = {case[0]: windows(case) for case in CASES}; Q = {k: [feats(e[AT_F:AT_F + WIN_F]) for e in es] for k, es in E.items()}; N = {k: [net.through(e)[AT_F:AT_F + WIN_F] for e in es] for k, es in E.items()}; paths = {}
    for v in sorted(x for x in os.listdir(a.export) if os.path.isdir(os.path.join(a.export, x))):
        d = os.path.join(a.export, v); xs = [wav(os.path.join(d, f)) for f in sorted(os.listdir(d)) if f.endswith('.wav')]; S = Search(['x', 'x', 'x'], None, None, 1.0); best = None
        for al in PS.ALPHAS:                                                       # its band number: the best single fit; then its map, from that window
            R = np.concatenate([feats(energies(x, PS.bank(al))) for x in xs]); f = pool.map(lambda q: V.lay(q, R)[1], Q[CLEAN]); k = int(np.argmin(f))
            if best is None or f[k] < best[0]: best = (f[k], al, R, k)
        _, al, R, k = best; S.learn_map(Q[CLEAN][k], R); es = [energies(x, plain) for x in xs]; M = net.through(np.concatenate(es)); st = np.cumsum([0] + [len(e) for e in es[:-1]])
        for how, lay, bar, X in (('today', lambda q: S.laid(q, R), S.bar, Q), ('model', lambda q: V.lay(q, M), a.bar, N)):
            row = []
            for case in CASES:
                got = pool.map(lay, X[case[0]]); f = np.array([g[1] for g in got])
                if how == 'today' and case[0] == CLEAN: here = [i for i in range(len(cs)) if f[i] < bar]; T[v] = {i: got[i][0] for i in here}; far = [i for i in range(len(cs)) if min(abs(cs[i] - cs[j]) for j in here) > 60]
                row.append('%d/%d' % (sum(f[i] < bar and near(got[i][0], T[v][i]) for i in here), len(here)))
                if case[0] == CLEAN: paths[(v, how)] = {i: got[i][0] for i in range(len(cs)) if f[i] < bar}; starts = st; least = f[far].min(); more = [i for i in range(len(cs)) if f[i] < bar and i not in here]
            say('%-20s %-6s bands %.1f: %s; under the bar where today is not: %d; the least fit of %d windows far from it %.3f (the bar %.3f)' % (v, how, al, ', '.join('%s %s' % (c[0], x) for c, x in zip(CASES, row)), len(more), len(far), least, bar)); T[(v, 'st')] = st
    vs = sorted({v for v, _ in paths})
    for how in ('today', 'model'):
        d = [1000.0 * abs(int(x[k]) - int(y[k])) / FPS for i, v in enumerate(vs) for u in vs[i + 1:] for w in set(paths[(v, how)]) & set(paths[(u, how)]) for x, y in [(starts_in(paths[(v, how)][w], T[(v, 'st')]), starts_in(paths[(u, how)][w], T[(u, 'st')]))] for k in range(len(x)) if x[k] >= 0 and y[k] >= 0]
        say('%s: a sentence\'s start by two of the phone\'s voices: %d, %.0f ms apart (middle), %.0f ms (9 in 10)' % (how, len(d), np.median(d), np.percentile(d, 90)))

def jumps(S, asked):
    """Each moment asked as a jump to the book, in one mixed order: {moment: (sentence, its start or None)}."""
    got = {}
    for n in np.random.default_rng(5).permutation(len(asked)):
        S.forget(); r = S.to_book(asked[n]); got[asked[n]] = None if r is None else (int(r['sentence']), r['start'])
    return got
def told(say, name, how, got, C):
    """How many were found, and their order: a find is OUT OF LINE when the book does not run forward to it from the find before
    and on to the one after, at 0.5 to 2 times the pace of all the finds."""
    line = sorted((t, float(C[g[0]])) for t, g in got.items() if g); t, c = (np.array(line).T if line else (np.zeros(0), np.zeros(0))); pace = (c[-1] - c[0]) / (t[-1] - t[0]) if len(line) > 2 else 1.0
    fits = lambda i, j: 0.5 * pace * (t[j] - t[i]) - 400 <= c[j] - c[i] <= 2 * pace * (t[j] - t[i]) + 400
    out = {t[i] for i in range(len(line)) if not any(fits(i - k, i) for k in (1, 2) if i >= k) and i > 0 or not any(fits(i, i + k) for k in (1, 2) if i + k < len(line)) and i < len(line) - 1}
    say('%s: %-28s %d of %d moments found, %d of them out of line' % (name, how, len(line), len(got), len(out))); return out

def search(a):
    say = lambda s: print(s, flush=True); t0 = time.time(); pair = the_pair(a); net = Net.load(a.model); rng = np.random.default_rng(6); C = None
    # a pair collect.py never went through has no moments of its own: they are spread through it, none of them sure
    d = np.load(a.frames) if a.frames else dict(t=np.zeros(0), ch=np.zeros(0), refused=np.array([(45.0 + (pair.dur - 90.0) * (n + 0.5) / a.windows, 0.0) for n in range(a.windows)]))
    pick = lambda x: [float(v) for v in np.asarray(x)[rng.permutation(len(x))[:a.windows]]]; asked = pick(d['t']) + pick(d['refused'][:, 0]); found = {}
    today = pair.search(a.voices[0], others=a.today) if a.today else pair.search(a.voices[0]); runs = [('today', today)] + [('the model, voice %d' % (k + 1), Search(pair.sents, pair.say(v), pair.sound, pair.dur, bar=a.bar, model=net)) for k, v in enumerate(a.voices)]
    for how, S in runs:
        p = S.pair(pair.sections, marks=pair.marks, front=pair.front); C = S.C; say('%s: %s: paired %s, %d of 5 places' % (a.name, how, p['accepted'], p['found']))
        found[how] = jumps(S, asked) if p['accepted'] else {t: None for t in asked}; out = told(say, a.name, how, found[how], C); found[how + '/out'] = out; say('   (%.0f s)' % (time.time() - t0))
    one, two, now = found['the model, voice 1'], found['the model, voice 2'], found['today']; ch = dict(zip(d['t'].tolist(), d['ch'].tolist())); index = {t: int(np.searchsorted(C, c)) for t, c in ch.items()}
    same = lambda x, y: x is not None and y is not None and abs(x[0] - y[0]) <= 1; S1 = [t for t in asked if t in index]; S2 = [t for t in asked if t not in index]
    for part, ts in (('moments today was sure of', S1), ('moments today was not sure of', S2)):
        say('%s: %s: %d; found by today %d, by the model %d; %s; the model\'s two voices on the same sentence %d, on another %d' % (a.name, part, len(ts), sum(now[t] is not None for t in ts), sum(one[t] is not None for t in ts),
            'the model on the sure sentence or the next to it %d' % sum(one[t] is not None and abs(one[t][0] - index[t]) <= 1 for t in ts) if part.endswith('was sure of') else 'both and on the same sentence %d, on another %d' % (sum(same(one[t], now[t]) for t in ts), sum(one[t] is not None and now[t] is not None and not same(one[t], now[t]) for t in ts)),
            sum(same(one[t], two[t]) for t in ts), sum(one[t] is not None and two[t] is not None and not same(one[t], two[t]) for t in ts)))
    np.savez(os.path.join(a.out, 'search-%s.npz' % a.name), t=np.array(asked), now=np.array([now[t][0] if now[t] else -1 for t in asked]), one=np.array([one[t][0] if one[t] else -1 for t in asked]), two=np.array([two[t][0] if two[t] else -1 for t in asked]))
    g = sorted((t, one[t]) for t in S2 if one[t] is not None and now[t] is None and one[t][1] is not None)
    if a.clips and g:
        os.makedirs(os.path.join(a.out, 'clips'), exist_ok=True); names = []                 # moments today does not find and the model does
        for k, (t, (s, at)) in enumerate(g[::max(1, len(g) // a.clips)][:a.clips]):
            f_ = '%s_%02d.wav' % (a.name, k + 1); w = wave.open(os.path.join(a.out, 'clips', f_), 'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(pair.sound(max(0, at), at + 8).tobytes()); w.close(); names.append('%s  %s' % (f_, pair.sents[s][:160]))
        open(os.path.join(a.out, 'clips', a.name + '.txt'), 'w', encoding='utf-8').write('\n'.join(names) + '\n'); say('%s: %d clips for the ear' % (a.name, len(names)))
    if a.wrong:
        W = Search(text_of(a.wrong, pair), pair.say(a.voices[0]), pair.sound, pair.dur, bar=a.bar, model=net); q = W.pair(); say('%s: THE WRONG BOOK: paired %s, %d of 5 places (%.0f s)' % (a.name, q['accepted'], q['found'], time.time() - t0))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('fits', 'table', 'search', 'phone'))
    for x in ('--name', '--book', '--audio', '--kept', '--frames', '--model', '--files', '--wrong', '--export', '--near'): ap.add_argument(x)
    ap.add_argument('--out', required=True); ap.add_argument('--names', nargs='+'); ap.add_argument('--others', nargs='+', default=[]); ap.add_argument('--voices', nargs=2, default=['en-us+f3', 'en-gb-x-rp']); ap.add_argument('--windows', type=int, default=120); ap.add_argument('--threads', type=int, default=3); ap.add_argument('--bar', type=float); ap.add_argument('--clips', type=int, default=0); ap.add_argument('--today', nargs='*', default=[])
    a = ap.parse_args(); {'fits': fits, 'table': table, 'search': search, 'phone': phone}[a.what](a)
