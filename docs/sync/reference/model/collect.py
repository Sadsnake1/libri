"""Step 2 of the model (docs/sync/READ-ALONG.md): training frames from a book and its audiobook.

  python3 collect.py --name A --book book.epub --audio book.m4b --kept KEPT --out OUT [--moments 240] [--most 140]
  python3 collect.py made [OUT]      (the made tone book of search_check.py: what this must do, checked against its truth; with
                                      OUT its frames and its made sound are written there, for sounds.py and train.py made)

What it does: pairs the book with the audiobook by today's search (phone_search.Search.pair, as the phone does it), then
asks it for moments spread through the audiobook. A moment is SURE when its 30 s window fits under the bar and the windows
10 s before and after fit too and put the same sound at the same words, within a second. For every sure moment it keeps:
  - the band energies of the minute of sound round it (20 numbers a frame; the window is its middle 30 s, the 15 s each
    side are there for the model's mean),
  - for each training voice, the band energies of its reading of the minute round that place, and for every frame of the
    window the frame of that reading it meets (the laying's path, by a map and a band number of that voice's own),
  - for every pair of voices, which frame of the one meets which of the other, sentence by sentence.
A path through the whole window is the best way through each of its sentences too, so the sentences are not laid again.
Moments that are not sure are kept as seconds and a guess only, for the trial (check.py).

OUT holds numbers only: no sound, no text. It stays outside the repository. KEPT is where the audiobook's 16 kHz decoding
is kept (made there once). Printed: counts, seconds and fits; no text of any book."""
import argparse, json, os, subprocess, sys, time
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
import voice as V
import phone_search as PS
from phone_search import ALPHAS, FPS, Search, bank, energies
HALF_S = 30.0; WIN_S = 15.0                      # sound kept each side of a moment, and the window's own half
KEEP_F = int(2 * HALF_S * FPS) - 2; WIN_F = int(2 * WIN_S * FPS) - 2; AT_F = int((HALF_S - WIN_S) * FPS)   # frames kept, the window's, where it begins
NEAR_F = 50                                      # two windows put the same sound at the same words within this many frames (a second)
FINDS = ('en-us+f3', 'en-gb')                    # the voices the places are found with (the pairing keeps the better)
TRAINS = ('en-us', 'en-gb', 'en-gb-scotland+f1')   # the voices the model learns from; the trial's own voices are never among them

class Pair:
    """A book and its audiobook, as the search is given them."""
    def __init__(self, book, audio, kept):
        import real
        sections = real.read_sections(book); self.sents = [s for sec in sections for s in sec]
        self.sections = [float(sum(len(s) + 1 for s in sec)) for sec in sections if sec]; self.front = real.front_chars(book)
        self.pcm = real.decode([audio], kept)[0]; self.dur = len(self.pcm) / 16000.0
        rows = subprocess.run(['ffprobe', '-v', 'error', '-show_chapters', '-of', 'json', audio], capture_output=True, text=True).stdout
        self.marks = [float(c['end_time']) - float(c['start_time']) for c in json.loads(rows or '{}').get('chapters', [])]
        self.bar = PS.BAR; self.map_bar = PS.MAP_BAR
    def sound(self, lo, hi): return np.asarray(self.pcm[int(lo * 16000):int(hi * 16000)])
    def say(self, voice):
        return lambda text: V.resample(V.speak(text, voice.encode()), V.RATE)
    def search(self, voice, places=(), others=()):
        return Search(self.sents, self.say(voice), self.sound, self.dur, places=places, bar=self.bar, map_bar=self.map_bar, others=[self.say(o) for o in others])

def three(S, t, R):
    """The windows 10 s before second t, at it and 10 s after, laid over the reading R: (their fits, their paths)."""
    got = [S.laid(S.window(c), R) for c in (t - 10.0, t, t + 10.0)]
    return [float(f) for _, f in got], [p for p, _ in got]
def agree(paths, step=500):
    """Whether two neighboring windows, `step` frames apart, put the sound they share at the same words."""
    a, b = paths; n = len(a) - step; mid = slice(n // 4, n - n // 4)
    return bool(np.median(np.abs(a[step:][mid].astype(int) - b[:n][mid].astype(int))) <= NEAR_F)
def sure(S, t, R):
    """The window at t's path over R when the place is sure, else None; and its fit."""
    fits, paths = three(S, t, R)
    return (paths[1] if max(fits) < S.bar and agree(paths[:2]) and agree(paths[1:]) else None), fits[1]

class Reads:
    """One voice reading the minutes the places stand in, with a band number and a map of its own (as a pairing gives the
    voice it keeps), learned at the first sure place."""
    def __init__(self, pair, voice): self.S = pair.search(voice); self.ready = False
    def meet(self, ch, w):
        """Its reading of the minute round character ch: (its first sentence, where each sentence begins, its 20 band
        energies, the frame of it each frame of the window w meets); None when w does not fit it."""
        S = self.S; S.spoken.clear()
        if not self.ready:
            fits = []
            for a in ALPHAS: S.alpha = a; fits.append(S.laid(w, S.minute(ch)[0])[1])
            S.alpha = ALPHAS[int(np.argmin(fits))]
            if min(fits) >= S.bar: return None
            if S.map_bar is not None: S.learn_map(w, S.minute(ch)[0])
            self.ready = True
        R, i0, starts = S.minute(ch); path, fit = S.laid(w, R)
        if fit >= S.bar: return None
        e = np.concatenate([energies(S.spoken[i], S.plain) if len(S.spoken[i]) >= V.WIN else np.zeros((0, V.NMEL), np.float32) for i in range(i0, i0 + len(starts))])
        return i0, np.array(starts, np.int32), e.astype(np.float32), np.asarray(path, np.int32)

def across(a, b):
    """For each frame of voice a's minute the frame of voice b's it meets, the sentences both read laid one by one; -1
    where b did not read the sentence or the two do not lie over each other."""
    i0, sa, ea, _ = a; j0, sb, eb, _ = b; out = np.full(len(ea), -1, np.int32); ends = lambda s, e: np.append(s[1:], len(e))
    za, zb = ends(sa, ea), ends(sb, eb); fa, fb = PS.feats(ea), PS.feats(eb); qa, qb = V.quiet(fa), V.quiet(fb); na, nb = V.norm(fa), V.norm(fb)
    for k in range(len(sa)):
        m = i0 + k - j0
        if not 0 <= m < len(sb): continue
        x, y = slice(sa[k], za[k]), slice(sb[m], zb[m])
        if za[k] - sa[k] < 10 or zb[m] - sb[m] < 10: continue
        p = np.zeros(za[k] - sa[k], np.int32); V.dtw_frames(na[x], nb[y], np.ascontiguousarray(qa[x]), np.ascontiguousarray(qb[y]), p); out[x] = sb[m] + p
    return out

def collect(pair, name, trains, finds, moments, most, say=print):
    t0 = time.time(); S = pair.search(finds[0], others=finds[1:]); p = S.pair(pair.sections, marks=pair.marks, front=pair.front)
    say('%s: %.2f h of sound; paired %s, %d of 5 places, bands %.1f, voice %d (%.0f s)' % (name, pair.dur / 3600, p['accepted'], p['found'], p['alpha'], S.chosen, time.time() - t0))
    if not p['accepted']: return None
    reads = [Reads(pair, v) for v in trains]; rows = []; refused = []; tried = 0
    order = np.random.default_rng(1).permutation(moments)                       # spread through the audiobook, whenever it stops
    for n in order:
        t = 45.0 + (pair.dur - 90.0) * (n + 0.5) / moments
        if len(rows) >= most: break
        tried += 1; S.held = []; S.spoken.clear(); before = list(S.known.a); guess = S.known.ch_of(t); r = S.to_book(t)
        if r is not None:
            R, i0, starts = S.minute(S.C[r['sentence']]); path, fit = sure(S, t, R)
        if r is None or path is None: S.known.a = before; refused.append((t, guess)); continue
        w = S.window(t); got = [v.meet(S.C[r['sentence']], w) for v in reads]
        x = pair.sound(t - HALF_S, t + HALF_S); e = energies(x, S.plain)[:KEEP_F]
        rows.append(dict(t=t, sentence=int(r['sentence']), ch=float(S.C[r['sentence']]), fit=fit, sound=e.astype(np.float32), reads=got))
    n = len(rows); frames = sum(WIN_F for r in rows for g in r['reads'] if g is not None)
    say('%s: %d moments tried, %d sure (%.0f%%): %.1f minutes of sound, %d frames of it; met by the voices: %s; %d frames paired (%.0f s)' % (
        name, tried, n, 100.0 * n / max(1, tried), n * 2 * WIN_S / 60, n * WIN_F, ', '.join('%d' % sum(1 for r in rows if r['reads'][k] is not None) for k in range(len(trains))), frames, time.time() - t0))
    return dict(rows=rows, refused=refused, known=list(S.known.a), alpha=p['alpha'], chosen=S.chosen, voice_map=S.voice_map)

def save(path, got, trains):
    """Numbers only. For window i and voice v: reads_i_v_e (its minute's energies), _p (the window's frames to its), and
    _to_u (its frames to voice u's)."""
    out = dict(t=np.array([r['t'] for r in got['rows']]), ch=np.array([r['ch'] for r in got['rows']]), fit=np.array([r['fit'] for r in got['rows']]),
               sound=np.stack([r['sound'] for r in got['rows']]), refused=np.array(got['refused'] or np.zeros((0, 2))), known=np.array(got['known']), voices=np.array(trains))
    for i, r in enumerate(got['rows']):
        for v, g in enumerate(r['reads']):
            if g is None: continue
            out['e_%d_%d' % (i, v)] = g[2]; out['p_%d_%d' % (i, v)] = g[3]
            for u, h in enumerate(r['reads']):
                if u != v and h is not None: out['to_%d_%d_%d' % (i, v, u)] = across(g, h)
    np.savez(path, **out)

class Made(Pair):
    """The made tone book: 2,129 s, its first half minute not in the book, and 200 s of it covered with noise three times as
    loud. A voice's name is its tempo; the text of another made book begins at another sentence."""
    COVER = (1000.0, 1200.0)
    def __init__(self):
        argv = sys.argv; sys.argv = ['x']; import search_check as SC; sys.argv = argv; self.SC = SC
        self.sents, pcm, self.starts = SC.make(); self.dur = len(pcm) / 16000.0; rng = np.random.default_rng(3); pcm = pcm.copy()
        a, b = (int(s * 16000) for s in self.COVER); rms = np.sqrt((pcm[a:b].astype(np.float64) ** 2).mean())
        pcm[a:b] = np.clip(pcm[a:b] + rng.standard_normal(b - a) * rms * 3.0, -32000, 32000).astype(np.int16)
        self.pcm = pcm; self.sections = []; self.marks = []; self.front = 0.0; self.bar = 0.6; self.map_bar = None
    def say(self, voice): return lambda text: self.SC.sentence(int(text[1:6]), float(voice))
    @staticmethod
    def another(sents): return ['s%05d%s' % (5000 + k, s[6:]) for k, s in enumerate(sents)]

def made(out=None):
    """What collect must do with it: frames only from what is read and heard, and at the words they were made from."""
    pair = Made(); starts, cover, pcm = pair.starts, pair.COVER, pair.pcm
    trains = ('1.0', '0.94', '1.06'); got = collect(pair, 'the made book', trains, ('1.0',), 24, 24, say=lambda s: print(s, flush=True))
    late = covered = early = 0; off = []; first = min(starts.values())
    for r in got['rows']:
        lo, hi = r['t'] - WIN_S, r['t'] + WIN_S; early += lo < first - 1.0; covered += lo < cover[1] and hi > cover[0]
        for g in r['reads']:
            if g is None: continue
            i0, st, e, path = g
            for k in range(len(st)):                                             # each sentence that begins well inside the window: its second, against where it was made
                s = i0 + k
                if s in starts and lo + 3 < starts[s] < hi - 3: off.append(abs(lo + int(np.argmax(path >= st[k])) / FPS - starts[s]))
    off = np.array(off) * 1000
    print('moments refused: %d, %d of them in the covered stretch' % (len(got['refused']), sum(1 for t, _ in got['refused'] if cover[0] - WIN_S < t < cover[1] + WIN_S)))
    print('kept from the introduction: %d; from the covered 200 s: %d; sentence starts met: %d, off by %.0f ms (middle), %.0f ms (9 in 10), %.0f ms (most)' % (early, covered, len(off), np.median(off), np.percentile(off, 90), off.max()))
    pairs = [across(r['reads'][0], r['reads'][1]) for r in got['rows'] if r['reads'][0] is not None and r['reads'][1] is not None]
    print('one voice\'s frames to another\'s: %.0f%% met' % (100.0 * np.mean(np.concatenate(pairs) >= 0)))
    if out: os.makedirs(out, exist_ok=True); save(os.path.join(out, 'made.npz'), got, trains); pcm.tofile(os.path.join(out, 'made.pcm'))

if __name__ == '__main__':
    if sys.argv[1:2] == ['made']: made(*sys.argv[2:3]); sys.exit()
    ap = argparse.ArgumentParser()
    for a in ('--name', '--book', '--audio', '--kept', '--out'): ap.add_argument(a, required=True)
    ap.add_argument('--moments', type=int, default=240); ap.add_argument('--most', type=int, default=140); ap.add_argument('--trains', nargs='+', default=list(TRAINS)); ap.add_argument('--finds', nargs='+', default=list(FINDS))
    a = ap.parse_args(); os.makedirs(a.out, exist_ok=True)
    got = collect(Pair(a.book, a.audio, a.kept), a.name, a.trains, a.finds, a.moments, a.most, say=lambda s: print(s, flush=True))
    if got: save(os.path.join(a.out, a.name + '.npz'), got, a.trains)
