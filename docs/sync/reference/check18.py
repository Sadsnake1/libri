"""Item 18 of the review of 19 December on search_check's made book: pairing with a stretch covered at some of its places
(noise three times as loud as the sound, 120 s round each), and the wrong book. Counts and seconds only."""
import sys, time, numpy as np
sys.argv = ['x']
import search_check as SC
import phone_search as PS
from phone_search import Search
sents, pcm, starts = SC.make(); dur = len(pcm) / 16000.0
voice = lambda text: SC.sentence(int(text[1:6]), 1.0)
def cover(shares, L=120.0):
    c = pcm.copy(); rng = np.random.default_rng(3)
    for fr in shares:
        a = int((fr * dur - L / 2) * 16000); b = int((fr * dur + L / 2) * 16000)
        rms = np.sqrt((pcm[a:b].astype(np.float64) ** 2).mean()); c[a:b] = np.clip(pcm[a:b] + rng.standard_normal(b - a) * rms * 3.0, -32000, 32000).astype(np.int16)
    return c
def run(label, shares, say=voice):
    c = cover(shares) if shares else pcm
    S = Search(sents, say, lambda lo, hi: c[int(lo * 16000):int(hi * 16000)], dur, bar=0.6, map_bar=None)
    t = time.time(); p = S.pair()
    wrong = sum(1 for ch, tt in S.known.a if (k := int(np.searchsorted(S.C, ch))) in starts and abs(starts[k] - tt) > 1.0)
    print(f"{label}: accepted {p['accepted']}, {p['found']} of 5, places wrong {wrong}, the voice {S.voice_s:.0f} s, the sound {S.sound_s:.0f} s, {time.time() - t:.0f} s here", flush=True)
run("nothing covered", [])
run("covered at 10%, 50%, 90%", [0.10, 0.50, 0.90])
run("covered at 30%, 50%, 70%", [0.30, 0.50, 0.70])
run("covered at 10%, 30%, 50%, 70%", [0.10, 0.30, 0.50, 0.70])
wrong_voice = lambda text: SC.sentence(5000 + int(text[1:6]), 1.0)   # search_check's own wrong book
run("the wrong book, nothing covered", [], say=wrong_voice)
run("the wrong book, covered at 10%, 50%, 90%", [0.10, 0.50, 0.90], say=wrong_voice)
