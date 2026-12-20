"""The review of 20 December, 1.4: search_check's made book cut short, 120 s of the sound covered round some places;
pairing, and how near its counted places stand to each other. Counts and seconds only."""
import sys, numpy as np
sys.argv = ['x']
import search_check as SC
from phone_search import Search
sents0, pcm0, starts0 = SC.make()
voice = lambda text: SC.sentence(int(text[1:6]), 1.0)
wrong = lambda text: SC.sentence(5000 + int(text[1:6]), 1.0)
def run(cut, shares, say=voice, label=''):
    n = max(k for k, t in starts0.items() if t < cut - 20) + 1
    sents = sents0[:n]; pcm = pcm0[:int(cut * 16000)].copy(); dur = len(pcm) / 16000.0
    rng = np.random.default_rng(3)
    for fr in shares:
        a = max(0, int((fr * dur - 60) * 16000)); b = min(len(pcm), int((fr * dur + 60) * 16000))
        rms = np.sqrt((pcm[a:b].astype(np.float64) ** 2).mean()); pcm[a:b] = np.clip(pcm[a:b] + rng.standard_normal(b - a) * rms * 3.0, -32000, 32000).astype(np.int16)
    S = Search(sents, say, lambda lo, hi: pcm[int(lo * 16000):int(hi * 16000)], dur, bar=0.6, map_bar=None)
    p = S.pair()
    ts = sorted(t for ch, t in S.known.a)
    near = min((b - a for a, b in zip(ts, ts[1:])), default=float('nan'))
    wrongs = sum(1 for ch, t in S.known.a if (k := int(np.searchsorted(S.C, ch))) in starts0 and abs(starts0[k] - t) > 1.0)
    print("%s%.0f s, covered at %s: accepted %s, %d counted, %d places known, nearest two %.0f s apart, wrong %d" % (
        label, dur, ", ".join("%d%%" % (100 * f) for f in shares), p['accepted'], p['found'], len(S.known.a), near, wrongs), flush=True)
for cut, shares in ((963, [0.5, 0.7]), (672, [0.3, 0.5, 0.7]), (472, [0.5, 0.7]), (963, [])):
    run(cut, shares)
run(963, [0.5, 0.7], say=wrong, label='the wrong book: ')
run(672, [], say=wrong, label='the wrong book: ')
