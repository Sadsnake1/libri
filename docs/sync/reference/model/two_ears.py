"""Step 34 of the plan, the measurement alone (docs/sync/READ-ALONG.md, "Two ears"): is a pair's sound one channel or two, and how
much of it sits to the sides.

  python3 two_ears.py measure --name A --book B --audio A --kept KEPT --frames OUT/A.npz --model model.bin --out OUT [--found search-A.npz]
  python3 two_ears.py table --names A B C D --out OUT
  python3 two_ears.py made                                     (sounds whose share is known)

The middle is half the sum of the two ears, which is what Libri hears; the sides are half their difference, which it never does.
A SHARE is the sides' power over the middle's and the sides' together: 0 is one sound in both ears, half is two sounds that have
nothing in common. It is taken over the whole file, and in five bands over three kinds of stretch: where the pairing says the
narrator SPEAKS and where it says he PAUSES (the voice's reading, through the model, laid over a minute at a known place: the
frames that meet its silences for 0.16 s or more, three frames kept clear of every edge), and minutes where the search finds NO
PLACE. Beside the shares, how loud the pauses are against the speech: a silent pause's share says nothing about music.
Printed: counts, shares and dB."""
import argparse, os, re, subprocess, sys, time
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
import voice as V
from phone_search import Search, energies
from collect import AT_F, HALF_S, Pair, WIN_F
from classes import moments
from net import Net
EDGES = (100, 300, 1000, 2000, 3800, 7500); BINS = [int(np.ceil(h * V.NFFT / 16000)) for h in EDGES]; BANDS = ['%d-%d' % b for b in zip(EDGES, EDGES[1:])]
KINDS = ('he speaks', 'he pauses', 'no place found'); RUN_F, CLEAR_F = 8, 3; MOST = 70

def ears(audio, lo, s):
    """The stretch's two ears at 16 kHz, as they are."""
    raw = subprocess.run(['ffmpeg', '-loglevel', 'error', '-ss', '%.3f' % lo, '-i', audio, '-t', '%.3f' % s, '-map', '0:a:0', '-ac', '2', '-ar', '16000', '-f', 's16le', '-'], capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.int16).reshape(-1, 2).astype(np.float32)
def spectra(x):
    x = np.append(x[0], x[1:] - 0.97 * x[:-1]); n = 1 + (len(x) - V.WIN) // V.HOP; return np.fft.rfft(x[np.arange(V.WIN)[None, :] + V.HOP * np.arange(n)[:, None]] * V.WINDOW, V.NFFT)
def powers(y):
    """For each frame the middle's and the sides' power in the five bands: frames x 2 x 5."""
    L, R = spectra(y[:, 0]), spectra(y[:, 1]); out = [np.abs(z) ** 2 for z in ((L + R) / 2, (L - R) / 2)]; return np.stack([np.stack([p[:, a:b].sum(1) for a, b in zip(BINS, BINS[1:])], 1) for p in out], 1)
def runs(mask, least, clear):
    """The mask's runs of `least` frames or more, `clear` taken off each end."""
    e = np.flatnonzero(np.diff(np.concatenate([[0], mask.astype(np.int8), [0]]))); out = np.zeros(len(mask), bool)
    for a, b in zip(e[::2], e[1::2]):
        if b - a >= least: out[a + clear:b - clear] = True
    return out
def whole(audio):
    """The middle's and the sides' level over the whole file, dB."""
    f = '[0:a:0]asplit[a][b];[a]pan=1c|c0=0.5*c0+0.5*c1,astats=measure_perchannel=none[m];[b]pan=1c|c0=0.5*c0-0.5*c1,astats=measure_perchannel=none[s]'
    err = subprocess.run(['ffmpeg', '-hide_banner', '-nostats', '-i', audio, '-filter_complex', f, '-map', '[m]', '-f', 'null', '-', '-map', '[s]', '-f', 'null', '-'], capture_output=True, text=True, encoding='utf-8', errors='replace').stderr
    return sorted((float(v.replace('-inf', '-200')) for v in re.findall(r'RMS level dB: (\S+)', err)), reverse=True)

def measure(a):
    t0 = time.time(); pair = Pair(a.book, a.audio, a.kept); net = Net.load(a.model); S = Search(pair.sents, pair.say(a.voice), pair.sound, pair.dur, model=net); rows = {k: [] for k in KINDS}; secs = dict.fromkeys(KINDS, 0.0); same = 0; shift = []
    for t, ch in list(zip(*moments(a, S)))[:MOST]:
        y = ears(a.audio, t - HALF_S, 2 * HALF_S)
        if len(y) < (2 * HALF_S - 0.1) * 16000: continue
        x = y.mean(1); same += bool(np.all(y[:, 0] == y[:, 1])); S.spoken.clear(); R, i0, starts = S.minute(ch); e = np.concatenate([energies(S.spoken[i], S.plain) if len(S.spoken[i]) >= V.WIN else np.zeros((0, V.NMEL), np.float32) for i in range(i0, i0 + len(starts))]).sum(1)
        k = np.asarray(pair.sound(t - HALF_S, t + HALF_S), np.float32)[:len(x)]; c = np.fft.irfft(np.fft.rfft(k, 1 << 21) * np.conj(np.fft.rfft(x[:len(k)], 1 << 21))); m = int(np.argmax(c)); shift.append(1000.0 * (m if m < 1 << 20 else m - (1 << 21)) / 16000)
        path, fit = V.lay(net.through(energies(x, S.plain))[AT_F:AT_F + WIN_F], R); silent = runs(e < 1e-4 * e.mean(), 6, 0)[path]; p = powers(y)[AT_F:AT_F + WIN_F]
        for kind, w in zip(KINDS, (runs(~silent, 2 * CLEAR_F + 1, CLEAR_F), runs(silent, RUN_F, CLEAR_F))):
            if w.sum() >= 10: rows[kind].append(np.concatenate([p[w].mean(0), [[w.sum()] * 5]])); secs[kind] += w.sum() / 50.0
    if a.found: f = np.load(a.found); lost = f['t'][(f['one'] < 0) & (f['two'] < 0)]
    else: lost = np.load(a.frames)['refused'][:, 0]
    for t in np.random.default_rng(3).permutation(lost)[:MOST]:
        y = ears(a.audio, max(0.0, t - 15.0), 30.0)
        if len(y) >= 20 * 16000: same += bool(np.all(y[:, 0] == y[:, 1])); p = powers(y); rows[KINDS[2]].append(np.concatenate([p.mean(0), [[len(p)] * 5]])); secs[KINDS[2]] += len(p) / 50.0
    mid, side = whole(a.audio); n = sum(len(v) for v in rows.values()); info = subprocess.run(['ffprobe', '-v', 'error', '-select_streams', 'a:0', '-show_entries', 'stream=channels,sample_rate,bit_rate', '-of', 'csv=p=0', a.audio], capture_output=True, text=True).stdout.strip().split(',')
    np.savez(os.path.join(a.out, 'ears-%s.npz' % a.name), whole=np.array([mid, side]), info=np.array([int(v) for v in info[:3]]), same=same, asked=len(shift) + len(rows[KINDS[2]]), secs=np.array([secs[k] for k in KINDS]), **{'k%d' % i: np.array(rows[k]).reshape(-1, 3, 5) for i, k in enumerate(KINDS)})
    print('%s: %d stretches; the minute cut here against the one kept: %.1f ms at most (%.0f s)' % (a.name, n, np.abs(shift).max(), time.time() - t0), flush=True)

def table(a):
    D = {n: np.load(os.path.join(a.out, 'ears-%s.npz' % n)) for n in a.names}; print('TWO EARS. The whole file\n  %-4s%-10s%10s%10s%26s%24s' % ('', 'channels', 'Hz', 'kbit/s', 'the sides under the middle', 'both ears the same in'))
    for n, d in D.items(): rate, ch, bits = d['info']; print('  %-4s%-10d%10d%10.0f%23.1f dB%17d of %d' % (n, ch, rate, bits / 1000, d['whole'][0] - d['whole'][1], d['same'], d['asked']))
    print('\nThe sides\' share of the sound by band, Hz: the middle stretch / the 9th widest in 10; then every band together\n  %-24s%6s%7s%s%14s%26s' % ('', 'places', 'min', ''.join('%14s' % b for b in BANDS), 'all', 'level against his speech'))
    for n, d in D.items():
        speech = np.median(10 * np.log10(d['k0'][:, 0].sum(1) + 1e-9))
        for i, kind in enumerate(KINDS):
            r = d['k%d' % i]
            if not len(r): print('  %-3s%-21s none' % (n, kind)); continue
            sh = 100 * r[:, 1] / (r[:, 0] + r[:, 1] + 1e-9); al = 100 * r[:, 1].sum(1) / (r[:, 0].sum(1) + r[:, 1].sum(1) + 1e-9); two = lambda v: '%14s' % ('%.1f%% / %.1f%%' % (np.median(v), np.percentile(v, 90)))
            print('  %-3s%-21s%6d%7.1f%s%s%23.0f dB' % (n, kind, len(r), d['secs'][i] / 60, ''.join(two(sh[:, b]) for b in range(5)), two(al), np.median(10 * np.log10(r[:, 0].sum(1) + 1e-9)) - speech))

def made(a):
    r = np.random.default_rng(1); n = 16000 * 20; v, s, w = (r.standard_normal(n).astype(np.float32) * 3000 for _ in range(3))
    for what, L, R, want in (('one sound in both ears', v, v, 0.0), ('a sound of each ear\'s own', s, w, 50.0), ('the two together, as loud in each ear', v + s, v + w, 25.0)):
        p = powers(np.stack([L, R], 1)).mean(0); print('  %-40s the sides\' share %.1f%% to %.1f%% by band; made at %.0f%%' % (what, *(100 * f(p[1] / (p[0] + p[1])) for f in (np.min, np.max)), want))

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); ap.add_argument('what', choices=('measure', 'table', 'made'))
    for x in ('--name', '--book', '--audio', '--kept', '--frames', '--model', '--found', '--out'): ap.add_argument(x)
    ap.add_argument('--names', nargs='+'); ap.add_argument('--voice', default='en-us+f3'); a = ap.parse_args(); globals()[a.what](a)
