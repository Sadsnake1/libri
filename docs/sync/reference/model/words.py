"""A side trial (docs/sync/READ-ALONG.md, "A dictionary of spoken words"): the voice reads each different word once. WORDS.

  python3 words.py ask --name A --book B --audio A --kept KEPT --frames OUT/A.npz --model model.bin --files FOLDER --out OUT [--found search-A.npz]
  python3 words.py table --names A B C D --out OUT

A word's 20 band energies a frame are kept, its silence cut off. The reading of a minute is put together from them in the text's
order, silence at commas (0.2 s) and full stops (0.45 s), and goes through the model as a reading does. A word read alone is
long: put together so, the reading runs slower than a quick narrator, and the laying follows no more than twice its pace. So it
is tried as kept, and with every word's frames thinned to PACE times as fast. The same moments as classes.py's, and the same sounds under them; the truth, and what is right, as there. THE BAR is the shipped model's.
Then the book gone through in order, 20 s at a time: how many of a stretch's words were never said before.
Printed: counts, shares, seconds, milliseconds and fits. No word of any book."""
import argparse, os, re, sys, time
from multiprocessing.pool import ThreadPool
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from phone_search import FPS, Search, energies
from collect import AT_F, HALF_S, Pair, WIN_F
from check import CASES, starts_in, under
from classes import ASK, BAR, FAR_CH, NEAR, moments, nearest, off
from net import Net
from sounds import Files
WRONG = ('as it is', 'music files, 5 dB', 'choir, 5 dB'); COMMA_F, STOP_F = 10, 22   # wrong minutes are laid under these; the silences, in frames
PACE = 1.5; WAYS = ('read', 'words as kept', 'words at %.1f' % PACE)
STRETCH_CH = 300; AFTER = (1, 10, 100, 1000)      # 20 s of an audiobook, in characters
PART = re.compile(r"[^\W_]+(?:'[^\W_]+)*|[,;:—–]|[.?!…]+")
def parts(text): return PART.findall(text.lower().replace('’', "'"))

class Words:
    """The dictionary: each word's band energies, read alone the first time it is asked for."""
    def __init__(self, say, fb): self.say, self.fb, self.kept, self.seconds = say, fb, {}, 0.0
    def word(self, w):
        if w not in self.kept:
            x = np.asarray(self.say(w), np.float32); on = np.nonzero(np.abs(x) > 200)[0]; x = x[max(0, on[0] - 160):on[-1] + 160] if len(on) else x[:0]; self.seconds += len(x) / 16000
            self.kept[w] = energies(np.concatenate([np.zeros(240, np.float32), x, np.zeros(240 + V.HOP, np.float32)]), self.fb) if len(x) else np.zeros((0, V.NMEL), np.float32)
        return self.kept[w]
    def reading(self, sents, pace=1.0):
        """The sentences put together, their words `pace` times as fast: their band energies, and where each begins."""
        out, starts, at = [], [], 0
        for s in sents:
            p = parts(s); starts.append(at)
            if not p or p[-1][0] not in '.?!…': p.append('.')
            for w in p: e = np.zeros((COMMA_F if w in ',;:—–' else STOP_F, V.NMEL), np.float32) if not w[0].isalnum() else thinned(self.word(w), pace); out.append(e); at += len(e)
        return np.concatenate(out).astype(np.float32), np.array(starts)

def thinned(e, by):
    """Every by-th frame, on the nearest."""
    return e if by == 1 or not len(e) else e[np.minimum((np.arange(max(1, int(round(len(e) / by)))) * by).astype(int), len(e) - 1)]

def ask(a):
    t0 = time.time(); pair = Pair(a.book, a.audio, a.kept); net = Net.load(a.model); files = Files(a.files); S = Search(pair.sents, pair.say(a.voice), pair.sound, pair.dur, model=net); W = Words(pair.say(a.voice), S.plain); pool = ThreadPool(a.threads); rng = np.random.default_rng(5); got, wrong, apart = [], [], []; n = 0
    def far_minute(ch): i, j = np.searchsorted(S.C, (ch - 450.0, ch + 450.0)); S.spoken.clear(); return [S.minute(ch)[0]] + [net.through(W.reading(pair.sents[int(i):max(int(i) + 1, int(j))], p)[0]) for p in (1.0, PACE)]
    far = [(c, far_minute(c)) for c in np.linspace(0.02, 0.98, 30) * S.C[-1]]
    for t, ch in zip(*moments(a, S)):
        if n >= ASK.get(a.name, 40): break
        x = pair.sound(t - HALF_S, t + HALF_S)
        if len(x) < 2 * HALF_S * 16000: continue
        S.spoken.clear(); R, i0, st = S.minute(ch); st = np.array(st); made = [W.reading(pair.sents[i0:i0 + len(st)], p) for p in (1.0, PACE)]; D = [net.through(e) for e, _ in made]; away = [r for c, r in far if abs(c - ch) > FAR_CH]; away = [away[j] for j in rng.permutation(len(away))[:16]]; k = None
        for c, case in enumerate(CASES):
            q = net.through(energies(under(files, a.name, case, x, t), S.plain))[AT_F:AT_F + WIN_F]; lays = pool.map(lambda r: (lambda p, f: (p, f, V.lean(p, r)))(*V.lay(q, r)), [R] + D + ([r for three in away for r in three] if case[0] in WRONG else [])); pr, fr, _ = lays[0]; ar = starts_in(pr, st)
            if c == 0:
                truth, k = ar, nearest(ar)
                if k is None: break
            got.append((c, fr, off(pr, st[k], truth[k])) + tuple(v for (p, f, _), (_, sw) in zip(lays[1:3], made) for v in (f, off(p, sw[k], truth[k]))) + tuple(l for _, _, l in lays[:3])); wrong += [(j % 3, f, l, c) for j, (_, f, l) in enumerate(lays[3:])]
            for w, ((p, f, _), (_, sw)) in enumerate(zip(lays[1:3], made), 1):
                if fr < BAR and f < BAR: ad = starts_in(p, sw); both = (ar >= 0) & (ad >= 0); apart += [(w, c, 1000.0 * v / FPS) for v in np.abs(ar[both] - ad[both])]
        n += k is not None
    text = [w for s in pair.sents for w in parts(s) if w[0].isalnum()]; at = np.cumsum([len(w) + 1 for w in text]) // STRETCH_CH; known, new, of = set(), np.zeros(at[-1] + 1), np.zeros(at[-1] + 1)
    for w, s in zip(text, at): new[s] += w not in known; of[s] += 1; known.add(w)
    np.savez(os.path.join(a.out, 'words-%s.npz' % a.name), got=np.array(got), wrong=np.array(wrong), apart=np.array(apart), new=new, of=of)
    print('%s: %d moments; %d words read alone, %.1f min of sound; the book has %d different words of %d (%.0f s)' % (a.name, n, len(W.kept), W.seconds / 60, len(known), len(text), time.time() - t0), flush=True)

def table(a):
    D = {n: np.load(os.path.join(a.out, 'words-%s.npz' % n)) for n in a.names}; share = lambda x, i: 100 * ((x[:, i] < BAR) & (x[:, i + 1] <= NEAR)).mean(); lost = lambda x, i: ((x[:, i] < BAR) & (x[:, i + 1] > NEAR)).sum()
    print('WORDS. Windows placed right under the bar (%.3f): %s; by pair, then all' % (BAR, ' / '.join(WAYS))); print('  %-20s%s' % ('', ''.join('%16s' % n for n in list(a.names) + ['all'])))
    for c, case in enumerate(CASES):
        X = [D[n]['got'][D[n]['got'][:, 0] == c] for n in a.names]; X.append(np.concatenate(X)); x = X[-1]
        print('  %-20s%s   of what the read ones place: %s; believed and wrong %s' % (case[0], ''.join('%16s' % ' / '.join('%.0f' % share(y, i) for i in (1, 3, 5)) for y in X), ', '.join('%.0f%%' % (100 * share(x, i) / max(1e-9, share(x, 1))) for i in (3, 5)), ', '.join('%d' % lost(x, i) for i in (1, 3, 5))))
    w = np.concatenate([D[n]['wrong'] for n in a.names]); p = np.concatenate([D[n]['apart'] for n in a.names]); print()
    for k in (1, 2):
        v = w[w[:, 0] == k][:, 1]; print('  %s: %d wrong minutes, the least fit %.3f, under the bar %d. A sentence\'s start against the read one\'s, ms (middle / 9 in 10): %s' % (WAYS[k], len(v), v.min(), (v < BAR).sum(), '; '.join('%s %.0f / %.0f' % (case[0], np.median(z), np.percentile(z, 90)) for c, case in enumerate(CASES) for z in [p[(p[:, 0] == k) & (p[:, 1] == c)][:, 2]] if len(z) > 20)))
    print('\n  New words in a stretch of 20 s (300 characters), and of how many, after so many stretches of the book\n  %-6s%s' % ('', ''.join('%16d' % n for n in AFTER)))
    for n in a.names: new, of = D[n]['new'], D[n]['of']; print('  %-6s%s' % (n, ''.join('%16s' % ('%.1f of %.0f' % (new[k:k + k // 5 + 3].mean(), of[k:k + k // 5 + 3].mean()) if len(new) > k + 5 else '-') for k in AFTER)))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('ask', 'table'))
    for x in ('--name', '--book', '--audio', '--kept', '--frames', '--model', '--files', '--found'): ap.add_argument(x)
    ap.add_argument('--out', required=True); ap.add_argument('--names', nargs='+'); ap.add_argument('--voice', default='en-us+f3'); ap.add_argument('--threads', type=int, default=2); a = ap.parse_args(); globals()[a.what](a)
