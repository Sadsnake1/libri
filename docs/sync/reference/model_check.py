"""What a Kotlin port of the search must give with a model in front of the laying (phone_search.py's `model`), on
search_check.py's book and audiobook made in code (no book, no file).

  python3 model_check.py            (its output is model_check.txt)

THE MODEL is made in code too, so the check needs no weights: it has the real one's sizes (180, 256, 128, 9) and says nothing
of how well the real one hears, only that every number goes where it should. It gives today's nine numbers of a frame's log
bands, each band first averaged over the frame and its 4 on each side with the weights 1 2 3 4 5 4 3 2 1 over 25, and a
little of everything else:
  the input's means are 0 and its scales 1; input 20 (4 + d) + b is band b of the frame d frames away, d from -4 to 4;
  layer 1: output 2 m (m from 0 to 8) has the weight w(d) * c(m, b), output 2 m + 1 the same less than 0, where w(d) is
    (5 - |d|) / 25, c(0, b) is 1 / 20 and c(m, b) is cos(pi m (2 b + 1) / 40);
  layer 2: outputs 2 m and 2 m + 1 take their own input with the weight 1; layer 3: output m takes input 2 m with 1 and
    input 2 m + 1 with -1;
  to every weight of layer l (1 to 3), from input i to output o, is added 0.002 * (u - 0.5), and to every output's added
    number 0.02 * (u - 0.5), with u = (h(n) mod 65536) / 65536, h being search_check.py's and n = 50000000 * l + 1000 * o + i
    for a weight, 50000000 * l + 1000 * o + 999 for an added number. All worked out in 64-bit floats, kept in 32.
The search runs with its bar at 0.6 (tones, as in search_check.py), and is not given a voice map nor band numbers to try.
THE FILE: the model written and read back gives the same numbers, and so many bytes.
A FRAME: the model's nine numbers for the audiobook's 60 s from second 600, read as one stretch, at frame 1500; and what the
search holds for the same frame, its stretch cut from second 615 to 645 with 15 s more read each side: the same.
The port passes when it gives the same sentences, the same "not found", starts within 0.1 s, fits within 0.02 and the nine
numbers of the frame within 0.001."""
import os, sys, tempfile
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE); sys.path.insert(0, os.path.join(HERE, 'model'))
from phone_search import FPS, MODEL_BAR, Search, bank, energies
from search_check import N, h, make, sentence
from net import CTX, IN, Net
SIZES = (IN, 256, 128, 9)
def made_net():
    layers = []
    for l, (a, b) in enumerate(zip(SIZES, SIZES[1:]), 1):
        u = lambda n: (h(n) % 65536) / 65536.0
        w = np.array([[0.002 * (u(50000000 * l + 1000 * o + i) - 0.5) for o in range(b)] for i in range(a)]); add = np.array([0.02 * (u(50000000 * l + 1000 * o + 999) - 0.5) for o in range(b)])
        for m in range(9):
            for sign, o in ((1.0, 2 * m), (-1.0, 2 * m + 1)):
                if l == 1:
                    for d in range(-CTX, CTX + 1):
                        for k in range(20): w[20 * (CTX + d) + k, o] += sign * (5 - abs(d)) / 25.0 * (1 / 20.0 if m == 0 else np.cos(np.pi * m * (2 * k + 1) / 40.0))
                elif l == 2: w[o, o] += 1.0
                else: w[o, m] += sign
        layers.append((w.astype(np.float32), add.astype(np.float32)))
    return Net(np.zeros(IN, np.float32), np.ones(IN, np.float32), layers)
if __name__ == '__main__':
    net = made_net(); sents, pcm, starts = make(); dur = len(pcm) / 16000.0; sound = lambda lo, hi: pcm[int(lo * 16000):int(hi * 16000)]; voice = lambda text: sentence(int(text[1:6]), 1.0)
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, 'made.bin'); net.save(p); again = Net.load(p); size = os.path.getsize(p)
    e = energies(sound(600, 660), bank(1.0)); one = net.through(e)
    print('THE MODEL: %d weights; THE FILE: %d bytes, read back the same numbers: %s' % (net.weights(), size, np.array_equal(one, again.through(e))))
    S = Search(sents, voice, sound, dur, bar=0.6, model=net); a, q = S.hold(615.0, 645.0); held = q[int(round((630.0 - a) * FPS))]
    print('A FRAME: ' + ' '.join('%.3f' % v for v in one[1500])); print('   as the search holds it, the same: %s' % bool(np.abs(held - one[1500]).max() < 0.001))
    print('no bar given, the search believes under %.3f; no voice map: %s; band numbers tried: %d' % (Search(sents, voice, sound, dur, model=net).bar, S.map_bar is None, len(S.alphas)))
    S = Search(sents, voice, sound, dur, bar=0.6, model=net); p = S.pair()
    print('PAIRING: accepted %s, places found %d of 5, bands %.1f, a voice map %s' % (p['accepted'], p['found'], p['alpha'], p['voice_map'] is not None))
    for ch, t in S.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    places = list(S.known.a)
    for t in (20.0, 205.0, 600.0, 1000.0, 1400.0, 1800.0, dur - 40.0):
        r = S.to_book(t); S.forget(); truth = max([k for k in starts if starts[k] <= t] or [-1])
        print('TO BOOK  second %7.2f: %s   (made as sentence %d)' % (t, 'not found' if r is None else 'sentence %d, which begins at second %s, fit %.3f' % (r['sentence'], '%.2f' % r['start'] if r['start'] is not None else 'before the window', r['fit']), truth))
    S.known.a = list(places)
    for s in (10, 100, 500, 900, 1300, 1499):
        r = S.to_audio(s); S.forget()
        print('TO SOUND sentence %4d: %s   (made at %s)' % (s, 'not found' if r is None else 'begins at second %.2f, fit %.3f' % (r['start'], r['fit']), '%.2f' % starts[s] if s in starts else 'nowhere: not read'))
    wrong = lambda text: sentence(5000 + int(text[1:6]), 1.0)
    W = Search(sents, wrong, sound, dur, places=places, bar=0.6, model=net); print('THE WRONG BOOK: to book at second 1000.00: %s; to sound, sentence 500: %s' % ('not found' if W.to_book(1000.0) is None else 'FOUND', 'not found' if W.to_audio(500) is None else 'FOUND'))
    W = Search(sents, wrong, sound, dur, bar=0.6, model=net); w = W.pair(); print('   paired: %s, places found %d of 5' % (w['accepted'], w['found']))
    print('spent: the voice %.1f s, the sound %.1f s decoded' % (S.voice_s, S.sound_s))
