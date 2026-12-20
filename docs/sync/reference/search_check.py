"""What a Kotlin port of phone_search.py must give, on a book and an audiobook made in code (no book, no file).

  python3 search_check.py            (its output is search_check.txt: every search with no ear)
  python3 search_check.py ear        (its output is search_check_ear.txt: the searches given an ear, see THE EAR below)

h(i), all in unsigned 32 bits: x = i * 2654435761; x = x xor (x >> 15); x = x * 2246822519; x = x xor (x >> 13).
SYLLABLE number id: h = h(id); a tone of f = 150 + 37 * ((h >> 8) mod 23) Hz lasting
d = 0.12 + 0.02 * ((h >> 16) mod 7) seconds divided by the tempo, made exactly as in port_check.py (same shape, same
harmonics, rint to 16 bits), then 0.04 s of silence divided by the tempo.
SENTENCE k (0 to 1499) has n = 4 + ((h(16 k + 15) >> 4) mod 5) syllables, numbers 16 k + j for j = 0 .. n-1.
A SENTENCE'S SOUND at a tempo: its syllables, then 0.35 s of silence divided by the tempo.
THE VOICE reads sentence k at tempo 1.
THE TEXT of sentence k is "s" and k in five digits, then a space, then the letter "a" repeated until the text is
as long as round(15 * the voice's seconds for it) characters (never shorter than 7).
THE AUDIOBOOK: first 30 syllables numbered 10000000 + j at tempo 1.15 (an introduction that is not in the book);
then sentences 40 to 1499 (the first forty are not read) at tempo 1.15.
The search runs with its bar at 0.6 (these are tones: a right place fits about 0.3; wrong ones do not come under 0.6).
THE WRONG BOOK: the same search with a voice that reads sentence 5000 + k where the text says k.
THE SECTIONS: the same book cut into sections of 300, 170, 270, 300, 60 and 400 sentences, their characters given to
a new pairing: each place moves to the nearest sentence beginning at least 2,000 characters inside its section (the
middle's forward, the one at 30% back), or in a section shorter than 4,000 (the one at 70%) to the sentence nearest its
middle; those at 10% and 90% stay.
THE MINUTE: new pairings with a made clock that only the voice moves, each sentence it reads taking the same made
seconds. At 60 the search stops at its next check (before a reading, a piece of decoding or a laying). A voice taking
61 s a sentence: out of time after its first sentence, nothing found, nothing of the first place's looks finished. A
voice taking 0.5 s: three places found by the 60th second (112 sentences read), the clock reaching 60 in the fourth's
reading: accepted as it stands, by the band number that found them. THE WRONG BOOK paired with a voice taking 0.5 s:
with nothing to aim by, its first looks are at 10% by every band number, so the clock reaches 60 before its looks run
out, eight of them finished: out of time, with no place.
THE NEXT TRY: the book with a voice taking 0.75 s a sentence ends out of time in the third place's reading (the clock
at 60 after 80 sentences), two places found (at 10% and 30%); tried again from what it kept, with no clock, it ends
with the same places and band number as the first PAIRING above.
THE SHORT BOOK: the book's first 600 sentences and the audiobook to where sentence 600 begins, in sections of 285, 145
and 170 sentences: the middle's place and the one at 70% both move to the middle of the second section, one sentence.
The place found there stands for one of the five only: the one at 70% is looked for as the others are and refused, out
of order, at both its tries; accepted with four places, not five. With a voice taking 0.75 s a sentence it ends out of
time with two places (at 10% and 30%); tried again from what it kept, with no clock, it ends with the same four places.
THE MAP: the first pairing with the voice map on, its bar 0.55: the map learned at the first place (its diagonal and
the sum of its 81 numbers printed), each place's fit through it; the wrong book with the map on (refused, so no map
learned); and a jump to sentence 900 by a search given the places and the map kept.
THE CHAPTERS: lengths only, no sound. A book of 900 characters of front matter, ten chapters and 5,200 characters of
back matter never read, against an audiobook's marks: 40 s of credits, the chapters (the third in two marks, the sixth
and seventh in one), 75 s of credits and a bonus of 1,500 s. Trusted; the second it guesses for six characters, beside
the share of the whole's. The same book against files of 20 minutes: not trusted. THE AIM: what a pairing guesses from
that laying with no place known, with one, with two, and with a third that stands more than a narrow look from the
aim (Known.t_of), and how wide it then looks (Known.span: 3 minutes each side while every place known stands within
that of the aim, else as wide as with no aim). Then the made book's six sections against the
seconds each takes in the audiobook: its chapters are too short to tell one pace from another, so it is not trusted, and
the pairing given those marks is the pairing of THE SECTIONS.
THE AIM IN A PAIRING: the made book in three sections of 400, 600 and 500 sentences against the seconds each takes:
long enough to tell one pace from another, so it is trusted and the pairing is aimed. Each look's guess (the second it
looks round) is the laying's, moved through the places found, beside the guess of the same pairing given no marks; both
end with the same places (the same sentences, their seconds within 0.1 s). With a voice taking 0.75 made seconds a sentence the aimed pairing ends out of time with two
places; tried again from what it kept, given the marks again and no clock, its looks are aimed again, through the two
places kept, and it ends with the places of the aimed pairing.
THE THIRD PLACE: pair() given a function to tell, which it calls once, the moment its third place is found. The book
paired so: told once, among the other places, with three places known and the band number that found them; it then goes
on, and ends with the places and the band number of the first PAIRING, which was told nothing. The pairings of THE
MINUTE and THE NEXT TRY were given one too: a voice taking 61 s and THE WRONG BOOK never reach a third place; the voice
taking 0.5 s is told before its minute comes, with the three places it is then accepted with; the try stopped with two
places is not told, and the try after it is told at the first place it finds.
THE ANCHOR: the book with a voice that reads sentences 744 to 747 as sentences 5744 to 5747, some 20 s of other sound
ending 10 s before the middle's place (sentence 752). No window on that sentence fits; one window of its look does, and
the sentence beginning nearest that window's middle is believed with the minute round it read, its own window under
the bar and a window beside it agreeing: the middle's place is that sentence's. A place taken so always needs the
agreeing window. Accepted with five places, in order.
THE LAST BAND NUMBER: the book paired with 1.2 given as the number this voice last ended with: the first place's looks
try 1.2 first, then 1.0, 1.1, 0.9, 1.3, 0.8; the places and the number chosen are those of the first PAIRING. With a
voice taking 0.75 s a sentence it ends out of time with two places (at 10% and 30%, by 1.0, found at the second look),
keeping them; tried again from that with nothing else given, it ends with the places of the first PAIRING. A try
given what a try that found no place kept (by 1.2, two looks finished) goes on down the same list: its first look is
the third of it, at 10% by 1.1.
THE MIRROR: the rule a jump to the audiobook falls back on when the window laid on its sentence does not fit, asked
directly (the made sound has no place where that window alone fails): sentence 900, its minute read, the windows of the
3-minute look round its guess; from those windows under the bar the sentence's start is read off the best one that
holds it at least 5 s inside, with a window 10 s beside it agreeing within a second. It gives the second TO SOUND
gave, within 0.1 s. With the wrong book's voice the look has no window under the bar and the rule gives nothing.
THE THIRD PLACE AT THE ONE MORE TRY: a try that goes on from two places kept (those at 50% and 30%, at the seconds they
were made) with the band number 1.3, which does not fit this voice: by it none of the other three places is found, so
the third place is not told among them. The band number then taken is 1.0, and at the missed places' one more try the
first of them found is the third place: told once, there, with three places known and bands 1.0. It ends with five.
THE VOICES: the phone's other voices tried at pairing's first place (Search's others, choose). A voice pitched 8% higher
than the book's (every tone's frequency times 1.08) fits only with the bands moved. Paired with it first and the
book's voice the other, the first place is found by the pitched voice; there its window is laid over each voice's
reading of the minute by every band number, and the pairing goes on with the book's voice, which fits best: the five
places of the first PAIRING. Paired the other way round, the book's voice is kept, reading nothing again.
THE FRONT MATTER (front_of, Known's front): the rule on made files of (characters, own types, marks): six files, a
cover, a contents by the guide's mark, a short one, then chapters (front matter: the first three); a title page that
is a chapter (none); two files that are both front matter (the first only: the last never is). Then Known with 1,540
characters of front matter in 40,000 characters and 2,100 s: with no place, the pace of the body, and the seconds and
characters guessed each way; with one place, the pace still the body's; with two, as with none.
THE FRONT MATTER IN A PAIRING: the made book's first 40 sentences are never read (the audiobook opens on sentence 40):
the pairing given their characters as front matter, its looks and its places, which are those of the first PAIRING.
The port passes when it gives the same sentences, the same "not found", and starts within 0.1 s of these.
A place in the first or last 15 s of the sound cannot be landed on (no 30 s window can be centered there).

THE EAR (search_check.py ear). An ear is a function of a second: (characters into the book, that second) when the clip
centered there names a place, None when it names none, phone_search.CANNOT when it cannot hear at all. Made ears:
  ONE THAT KNOWS the narrator's map: asked for second t, the sentence k being read at t (its sound begins at or before
  t and ends after it) gives (where k begins in characters + (k's characters and one) * (t - k's start) / (k's end -
  k's start), t). In the introduction, in the interlude (below) and past the end it names no place.
  ONE THAT HEARS NOTHING: None, always. ONE THAT CANNOT: CANNOT, always.
  ONE THAT NAMES A WRONG PLACE: asked for t, what the one that knows gives for t + 400 (None past the end), with
  second t: every place it names is 400 s of reading late.
Each line says how the pairing ended, its places, the clips the ear was asked and those that named a place, what
the search spent (the voice's seconds, the sound's seconds decoded; the clips are not in the sound's), and each time
pair() told its third place (once, with three places known, whether the ear's aim or today's look found them; never
when fewer are found). The pairing
given no ear is run first for its spending. THE WRONG BOOK is given the ear that knows (the ear aims right; the voice
reads other sounds): refused. THE MINUTE: a made clock that the voice moves by 0.5 s a sentence and the ear by 15 s a
clip: the ear is asked only while the clock reads under 40, which is twice, and the minute ends with one place where
the same voice with no ear had three (a slow ear's seconds are the pairing's). THE NEXT TRY: a voice taking 0.75 s a sentence
and an ear taking 1 s a clip ends out of time; tried again from what it kept, given the ear that knows and no clock:
a try that begins from what was kept asks no ear, so no clip, and finds the other three places as with no ear.
THE INTERLUDE: a second audiobook, the first with an interlude that is not in the book after sentence 800: syllables
numbered 20000000 + j at tempo 1.15, j from 0, until their sound is 600 s or longer. Its pairing given no ear, then
the ear that knows it, then the one that names a wrong place.
THE INTERLUDE, JUMPS: searches of that audiobook that are given two places as known and make no pairing: sentences 100
and 1400 at the seconds they begin, so a guess between them is up to some 300 s off. Given no ear, the ear that knows,
and the one that names a wrong place, each makes the same five jumps, the two places known put back before each (the
ear's map stays with its search): to the book from seconds 900, 2000 and 1400 (the last is in the interlude), to the
sound for sentences 600 and 1000. A jump whose first look finds nothing asks the ear before it looks wider.
The port passes when each ending, each count of clips and each "not found" is the same and starts are within 0.1 s."""
import os, sys
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from phone_search import Search, Chapters, Known, front_of
def h(i):
    x = (i * 2654435761) % (1 << 32); x ^= x >> 15; x = (x * 2246822519) % (1 << 32); x ^= x >> 13; return x
def syllable(i, tempo, pitch=1.0):
    f = (150 + 37 * ((h(i) >> 8) % 23)) * pitch; n = int(round(16000 * (0.12 + 0.02 * ((h(i) >> 16) % 7)) / tempo)); k = np.arange(n, dtype=np.float64); w = 2 * np.pi * f / 16000
    return [np.rint(6000 * np.sin(np.pi * k / n) * (np.sin(w * k) + 0.5 * np.sin(2 * w * k) + 0.25 * np.sin(3 * w * k))), np.zeros(int(round(16000 * 0.04 / tempo)))]
def sentence(k, tempo, pitch=1.0):
    out = []
    for j in range(4 + ((h(16 * k + 15) >> 4) % 5)): out += syllable(16 * k + j, tempo, pitch)
    return np.concatenate(out + [np.zeros(int(round(16000 * 0.35 / tempo)))]).astype(np.int16)
N = 1500
def make():
    sents = []
    for k in range(N):
        want = max(7, int(round(15 * len(sentence(k, 1.0)) / 16000.0))); sents.append(('s%05d ' % k).ljust(want, 'a'))
    parts = []
    for j in range(30): parts += syllable(10000000 + j, 1.15)
    at = sum(len(p) for p in parts); starts = {}
    for k in range(40, N):
        starts[k] = at / 16000.0; x = sentence(k, 1.15); parts.append(x); at += len(x)
    return sents, np.concatenate(parts).astype(np.int16), starts
def timed(voice, each):
    """The voice, each sentence it reads taking `each` made seconds, and the made clock it moves."""
    now = [0.0]
    def read(text): now[0] += each; return voice(text)
    return read, lambda: now[0]
class Told(Search):
    """A search that notes each look of a pairing: (the sentence, the second it looks round, how wide each side), and
    in bands each one's band number."""
    def to_audio(self, s, span=None, narrow_first=True, anchor=False):
        tg = min(max(self.known.t_of(self.C[s]), 15.0), self.dur - 15.0)
        self.looks = getattr(self, 'looks', []) + [(s, tg, self.known.span(tg) if span is None else span)]; self.bands = getattr(self, 'bands', []) + [self.alpha]
        return Search.to_audio(self, s, span, narrow_first, anchor)
def near(a, b):
    """Whether two pairings' places are the same: the same characters, each second within 0.1 s."""
    return len(a) == len(b) and all(u[0] == v[0] and abs(u[1] - v[1]) <= 0.1 for u, v in zip(a, b))
def looked(S): return ', '.join('sentence %d round second %.2f (%.0f s each side)' % u for u in getattr(S, 'looks', []))
def noted(S, clock=None):
    """A list, and a function for pair()'s third that notes in it what the search has when told: the places known, the
    band number, the voice's and the sound's seconds, the made second."""
    at = []
    return at, lambda: at.append((list(S.known.a), S.alpha, S.voice_s, S.sound_s, clock() if clock else 0.0))
def having(u): return 'bands %.1f, %s' % (u[1], ', '.join('character %d <-> second %.2f' % v for v in u[0]))
def ending(p):
    """How a pairing ended, and what it kept."""
    how = ('accepted' + (' at the minute' if p['out_of_time'] else '')) if p['accepted'] else 'out of time' if p['out_of_time'] else 'refused'
    k = p['kept']; kept = '' if k is None else '; kept: %s, bands %.1f, %d of the first place\'s looks finished' % (', '.join('character %d <-> second %.2f' % u for u in k['places']) or 'no place', k['alpha'], k['looks'])
    return '%s, places found %d of 5, bands %.1f%s' % (how, p['found'], p['alpha'], kept)
def make_interlude():
    """The audiobook of make() with the interlude after sentence 800. Returns the sound, where each sentence read begins and where it ends (seconds)."""
    parts = []
    for j in range(30): parts += syllable(10000000 + j, 1.15)
    at = sum(len(p) for p in parts); starts = {}; ends = {}
    for k in range(40, N):
        starts[k] = at / 16000.0; x = sentence(k, 1.15); parts.append(x); at += len(x); ends[k] = at / 16000.0
        if k == 800:
            j = 0; to = at + 600 * 16000
            while at < to:
                for x in syllable(20000000 + j, 1.15): parts.append(x); at += len(x)
                j += 1
    return np.concatenate(parts).astype(np.int16), starts, ends
def knows(C, starts, ends, late=0.0):
    """The made ear that knows the narrator's map; with `late`, the one that names the place `late` seconds on."""
    ks = sorted(starts); ts = [starts[k] for k in ks]
    def ear(t):
        i = int(np.searchsorted(ts, t + late, side='right')) - 1
        if i < 0 or t + late >= ends[ks[i]]: return None
        k = ks[i]; return (float(C[k] + (C[k + 1] - C[k]) * (t + late - starts[k]) / (ends[k] - starts[k])), t)
    return ear
def ears():
    from phone_search import CANNOT
    sents, pcm, starts = make(); dur = len(pcm) / 16000.0; ends = {k: starts.get(k + 1, dur) for k in starts}
    voice = lambda text: sentence(int(text[1:6]), 1.0); sound = lambda lo, hi: pcm[int(lo * 16000):int(hi * 16000)]
    wrong = lambda text: sentence(5000 + int(text[1:6]), 1.0)
    def run(name, v, snd, d, ear, clock=None, earlier=None, places=True):
        S = Search(sents, v, snd, d, bar=0.6, map_bar=None, clock=clock, ear=ear); told = []; p = S.pair(earlier=earlier, third=lambda: told.append(len(S.known.a)))
        print('%s: %s; the ear: %d clips asked, %d named a place; spent: the voice %.1f s, the sound %.1f s decoded; the third place told %s' % (name, ending(p), S.clips, S.named, S.voice_s, S.sound_s, 'never' if not told else ', '.join('with %d places known' % k for k in told)))
        if places:
            for ch, t in S.known.a: print('   character %d  <->  second %.2f' % (ch, t))
        return S, p
    S0, p0 = run('NO EAR', voice, sound, dur, None); C = S0.C; same = lambda S: 'the places of NO EAR: %s' % (S.known.a == S0.known.a)
    S, p = run('THE EAR THAT KNOWS', voice, sound, dur, knows(C, starts, ends))
    S, p = run('AN EAR THAT HEARS NOTHING', voice, sound, dur, lambda t: None, places=False); print('   ' + same(S))
    S, p = run('AN EAR THAT CANNOT', voice, sound, dur, lambda t: CANNOT, places=False); print('   ' + same(S))
    S, p = run('AN EAR THAT NAMES A WRONG PLACE', voice, sound, dur, knows(C, starts, ends, 400.0), places=False); print('   ' + same(S))
    run('THE WRONG BOOK, the ear that knows', wrong, sound, dur, knows(C, starts, ends))
    def timed_ear(ear, now, each):
        def hear(t): now[0] += each; return ear(t)
        return hear
    now = [0.0]
    def read(text): now[0] += 0.5; return voice(text)
    run('THE MINUTE: a voice taking 0.5 made seconds a sentence, the ear that knows taking 15.0 a clip', read, sound, dur, timed_ear(knows(C, starts, ends), now, 15.0), clock=lambda: now[0]); print('   at made second %.1f' % now[0])
    now = [0.0]
    def read(text): now[0] += 0.75; return voice(text)
    M, m = run('THE NEXT TRY: a voice taking 0.75 made seconds a sentence, the ear that knows taking 1.0 a clip', read, sound, dur, timed_ear(knows(C, starts, ends), now, 1.0), clock=lambda: now[0]); print('   at made second %.1f' % now[0])
    if m['kept']: run('   tried again from what it kept, given the ear that knows and no clock', voice, sound, dur, knows(C, starts, ends), earlier=m['kept'])
    pcm2, starts2, ends2 = make_interlude(); dur2 = len(pcm2) / 16000.0; sound2 = lambda lo, hi: pcm2[int(lo * 16000):int(hi * 16000)]
    print('THE INTERLUDE: the audiobook: %d samples (%.2f s); sentence 800 ends at second %.2f, sentence 801 begins at second %.2f' % (len(pcm2), dur2, ends2[800], starts2[801]))
    I0, i0 = run('THE INTERLUDE, NO EAR', voice, sound2, dur2, None)
    run('THE INTERLUDE, THE EAR THAT KNOWS', voice, sound2, dur2, knows(C, starts2, ends2))
    S, p = run('THE INTERLUDE, AN EAR THAT NAMES A WRONG PLACE', voice, sound2, dur2, knows(C, starts2, ends2, 400.0), places=False); print('   the places of THE INTERLUDE, NO EAR: %s' % (S.known.a == I0.known.a))
    two = [(float(C[k]), starts2[k]) for k in (100, 1400)]
    for name, ear in (('NO EAR', None), ('THE EAR THAT KNOWS', knows(C, starts2, ends2)), ('AN EAR THAT NAMES A WRONG PLACE', knows(C, starts2, ends2, 400.0))):
        J = Search(sents, voice, sound2, dur2, places=two, bar=0.6, map_bar=None, ear=ear)
        print('THE INTERLUDE, JUMPS, %s: known, %s' % (name, ', '.join('character %d <-> second %.2f' % u for u in two)))
        for t in (900.0, 2000.0, 1400.0):
            J.known.a = list(two); r = J.to_book(t); J.forget(); truth = max([k for k in starts2 if starts2[k] <= t and t < ends2[k]] or [-1])
            print('   TO BOOK  second %7.2f: %s   (made as %s); clips so far %d, named %d' % (t, 'not found' if r is None else 'sentence %d, which begins at second %s, fit %.3f, %d voice minute(s)' % (r['sentence'], '%.2f' % r['start'] if r['start'] is not None else 'before the window', r['fit'], r['voice_minutes']), 'sentence %d' % truth if truth >= 0 else 'the interlude', J.clips, J.named))
        for k in (600, 1000):
            J.known.a = list(two); r = J.to_audio(k); J.forget()
            print('   TO SOUND sentence %4d: %s   (made at %.2f); clips so far %d, named %d' % (k, 'not found' if r is None else 'begins at second %.2f, fit %.3f' % (r['start'], r['fit']), starts2[k], J.clips, J.named))
        print('   spent: the voice %.1f s, the sound %.1f s decoded' % (J.voice_s, J.sound_s))
if __name__ == '__main__':
    if sys.argv[1:] == ['ear']: ears(); sys.exit(0)
    sents, pcm, starts = make(); dur = len(pcm) / 16000.0
    voice = lambda text: sentence(int(text[1:6]), 1.0); sound = lambda lo, hi: pcm[int(lo * 16000):int(hi * 16000)]
    S = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); p = S.pair()
    print('the text: %d sentences, %d characters; the audiobook: %d samples (%.2f s)' % (N, int(S.C[-1]), len(pcm), dur))
    print('PAIRING: accepted %s, places found %d of 5, bands %.1f' % (p['accepted'], p['found'], p['alpha']))
    for ch, t in S.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    places = list(S.known.a)
    for t in (20.0, 205.0, 600.0, 1000.0, 1400.0, 1800.0, dur - 40.0):
        r = S.to_book(t); S.forget(); truth = max([k for k in starts if starts[k] <= t] or [-1])
        print('TO BOOK  second %7.2f: %s   (made as sentence %d)' % (t, 'not found' if r is None else 'sentence %d, which begins at second %s, fit %.3f, %d voice minute(s)' % (r['sentence'], '%.2f' % r['start'] if r['start'] is not None else 'before the window', r['fit'], r['voice_minutes']), truth))
    S.known.a = list(places)
    for s in (10, 100, 500, 900, 1300, 1499):
        r = S.to_audio(s); S.forget()
        print('TO SOUND sentence %4d: %s   (made at %s)' % (s, 'not found' if r is None else 'begins at second %.2f, fit %.3f' % (r['start'], r['fit']), '%.2f' % starts[s] if s in starts else 'nowhere: not read'))
    wrong = lambda text: sentence(5000 + int(text[1:6]), 1.0)                                                          # a voice reading other sounds: the wrong book
    other = Search(sents, wrong, sound, dur, places=places, bar=0.6, map_bar=None)
    print('THE WRONG BOOK: to book at second 1000.00: %s; to sound, sentence 500: %s' % ('not found' if other.to_book(1000.0) is None else 'FOUND', 'not found' if other.to_audio(500) is None else 'FOUND'))
    print('spent: the voice %.1f s, the sound %.1f s decoded' % (S.voice_s, S.sound_s))
    cut = (300, 170, 270, 300, 60, 400); sections = [sum(len(x) + 1 for x in sents[a:a + k]) for a, k in zip(np.cumsum((0,) + cut[:-1]), cut)]
    T = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); q = T.pair(sections)
    print('THE SECTIONS: the places at sentences %s; PAIRING: accepted %s, places found %d of 5, bands %.1f' % (', '.join(str(T.at(fr, sections)) for fr in (0.5, 0.3, 0.7, 0.1, 0.9)), q['accepted'], q['found'], q['alpha']))
    for ch, t in T.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    thirds = []
    for name, v, each in (('the book', voice, 61.0), ('the book', voice, 0.5), ('THE WRONG BOOK', wrong, 0.5)):
        read, clock = timed(v, each); M = Search(sents, read, sound, dur, bar=0.6, map_bar=None, clock=clock); at, third = noted(M, clock); m = M.pair(third=third)
        thirds.append((name, each, at, list(M.known.a)))
        print('THE MINUTE: %s, a voice taking %.1f made seconds a sentence: %s; at made second %.1f' % (name, each, ending(m), clock()))
        if m['accepted']:
            for ch, t in M.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    read, clock = timed(voice, 0.75); M = Search(sents, read, sound, dur, bar=0.6, map_bar=None, clock=clock); cut_at, third = noted(M, clock); m = M.pair(third=third)
    print('THE NEXT TRY: the book, a voice taking 0.75 made seconds a sentence: %s; at made second %.1f' % (ending(m), clock()))
    A = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); again_at, third = noted(A); n = A.pair(earlier=m['kept'], third=third)
    print('   tried again from what it kept, with no clock: %s; the places and band number of the first PAIRING: %s' % (ending(n), A.known.a == places and n['alpha'] == p['alpha']))
    for ch, t in A.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    short = sents[:600]; spcm = pcm[:int(round(starts[600] * 16000))]; sdur = len(spcm) / 16000.0
    ssound = lambda lo, hi: spcm[int(lo * 16000):int(hi * 16000)]
    scut = (285, 145, 170); ssections = [sum(len(x) + 1 for x in short[a:a + k]) for a, k in zip(np.cumsum((0,) + scut[:-1]), scut)]
    U = Search(short, voice, ssound, sdur, bar=0.6, map_bar=None); u = U.pair(ssections)
    print('THE SHORT BOOK: %d characters, %.2f s, the places at sentences %s; PAIRING: %s' % (int(U.C[-1]), sdur, ', '.join(str(U.at(fr, ssections)) for fr in (0.5, 0.3, 0.7, 0.1, 0.9)), ending(u)))
    for fr, ch, t in u['unordered']: print('   out of order or too near, not kept: the place at %d%%, character %d <-> second %.2f' % (round(fr * 100), ch, t))
    for ch, t in U.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    read, clock = timed(voice, 0.75); M = Search(short, read, ssound, sdur, bar=0.6, map_bar=None, clock=clock); m = M.pair(ssections)
    print('THE SHORT BOOK, a voice taking 0.75 made seconds a sentence: %s; at made second %.1f' % (ending(m), clock()))
    if m['kept']:
        A = Search(short, voice, ssound, sdur, bar=0.6, map_bar=None); n = A.pair(ssections, earlier=m['kept'])
        print('   tried again from what it kept, with no clock: %s; the places of the PAIRING above: %s' % (ending(n), A.known.a == U.known.a))
    csections = [900, 14000, 22000, 30000, 12000, 26000, 18000, 16000, 24000, 20000, 28000, 5200]
    cmarks = [40, 1071, 1632, 905, 1370, 921, 1930, 2583, 1764, 1533, 2079, 75, 1500]
    c = Chapters(csections, cmarks); told = lambda c: 'trusted %s, %d runs, laid %.3f, the best rival pace %.3f, pace %.6f' % (c.trusted, len(c.runs), c.laid, c.rival, c.pace)
    print('THE CHAPTERS: %d sections against %d marks: %s' % (len(csections), len(cmarks), told(c)))
    for ch in (500, 7900, 51900, 124900, 200000, 215000): print('   character %d: second %.2f by chapters, %.2f by the share of the whole' % (ch, c.second(ch), ch * sum(cmarks) / sum(csections)))
    files = [1200] * (sum(cmarks) // 1200) + [sum(cmarks) % 1200]
    print('THE CHAPTERS: the same sections against %d files of 20 minutes: %s' % (len(files), told(Chapters(csections, files))))
    k = Known(sum(csections), sum(cmarks), aim=c.second); at = (7900, 124900, 200000)
    line = lambda: ', '.join('character %d at second %.2f' % (ch, k.t_of(ch)) for ch in at) + '; looked for %.0f s each side' % k.span(k.t_of(at[1]))
    print('THE AIM: no place known: %s' % line())
    k.add(51900, 3990.0); print('   character 51900 known at second 3990.00: %s' % line())
    k.add(175000, 13080.0); print('   and character 175000 at second 13080.00: %s' % line())
    k.add(100000, 7000.0); print('   and character 100000 at second 7000.00, more than a narrow look from the aim: %s' % line())
    edges = [0.0] + [starts[a] for a in np.cumsum(cut[:-1])] + [dur]; marks = [y - x for x, y in zip(edges, edges[1:])]
    V = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); v = V.pair(sections, marks=marks)
    print('THE CHAPTERS: the made book, %d sections against %d marks: %s; PAIRING: aimed %s, %s; the places of THE SECTIONS: %s' % (len(sections), len(marks), told(Chapters(sections, marks)), v['aimed'], ending(v), V.known.a == T.known.a))
    cut3 = (400, 600, 500); sections3 = [sum(len(x) + 1 for x in sents[a:a + k]) for a, k in zip(np.cumsum((0,) + cut3[:-1]), cut3)]
    edges = [0.0] + [starts[a] for a in np.cumsum(cut3[:-1])] + [dur]; marks3 = [y - x for x, y in zip(edges, edges[1:])]
    G = Told(sents, voice, sound, dur, bar=0.6, map_bar=None); g = G.pair(sections3, marks=marks3)
    print('THE AIM IN A PAIRING: the made book, %d sections against %d marks: %s; PAIRING: aimed %s, %s' % (len(sections3), len(marks3), told(Chapters(sections3, marks3)), g['aimed'], ending(g)))
    print('   its looks: %s' % looked(G))
    for ch, t in G.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    H = Told(sents, voice, sound, dur, bar=0.6, map_bar=None); hh = H.pair(sections3)
    print('   given no marks: aimed %s, %s; its looks: %s; the places of the aimed pairing, within 0.1 s: %s' % (hh['aimed'], ending(hh), looked(H), near(H.known.a, G.known.a)))
    read, clock = timed(voice, 0.75); M = Told(sents, read, sound, dur, bar=0.6, map_bar=None, clock=clock); m = M.pair(sections3, marks=marks3)
    print('THE AIM IN A PAIRING, a voice taking 0.75 made seconds a sentence: aimed %s, %s; at made second %.1f' % (m['aimed'], ending(m), clock()))
    A = Told(sents, voice, sound, dur, bar=0.6, map_bar=None); n = A.pair(sections3, earlier=m['kept'], marks=marks3)
    print('   tried again from what it kept, given the marks again, with no clock: aimed %s, %s; its looks: %s; the places of the aimed pairing, within 0.1 s: %s' % (n['aimed'], ending(n), looked(A), near(A.known.a, G.known.a)))
    X = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); at, third = noted(X); x = X.pair(third=third)
    print('THE THIRD PLACE: the book: told %d time(s), with %d places known: %s; the voice %.1f s, the sound %.1f s decoded' % (len(at), len(at[0][0]), having(at[0]), at[0][2], at[0][3]))
    print('   at its end: %s; the voice %.1f s, the sound %.1f s decoded; the places and band number of the first PAIRING: %s' % (ending(x), X.voice_s, X.sound_s, X.known.a == places and x['alpha'] == p['alpha']))
    for name, each, at, end in thirds:
        print('THE THIRD PLACE: in THE MINUTE, %s, a voice taking %.1f made seconds a sentence: told %d time(s)%s' % (name, each, len(at), '' if not at else ', at made second %.1f, with %s; the places it ended with: %s' % (at[0][4], having(at[0]), at[0][0] == end)))
    print('THE THIRD PLACE: in THE NEXT TRY, the try stopped at its minute: told %d time(s); the try after it: told %d time(s), with %s' % (len(cut_at), len(again_at), having(again_at[0])))
    off = lambda text: sentence(int(text[1:6]) + (5000 if 744 <= int(text[1:6]) <= 747 else 0), 1.0)
    G = Search(sents, off, sound, dur, bar=0.6, map_bar=None); g = G.pair()
    print('THE ANCHOR: the places on sentences %s; PAIRING: %s' % (', '.join('%d%%: %s' % (round(fr * 100), r['sentence'] if r else 'none') for fr, r in sorted(g['rows'])), ending(g)))
    for ch, t in G.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    L = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); l = L.pair(last=1.2)
    print('THE LAST BAND NUMBER: 1.2 tried first: %s; the places and band number of the first PAIRING: %s' % (ending(l), L.known.a == places and l['alpha'] == p['alpha']))
    read, clock = timed(voice, 0.75); M = Search(sents, read, sound, dur, bar=0.6, map_bar=None, clock=clock); m = M.pair(last=1.2)
    print('   a voice taking 0.75 made seconds a sentence: %s; at made second %.1f' % (ending(m), clock()))
    A = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); n = A.pair(earlier=m['kept'])
    print('   tried again from what it kept, with no clock: %s; the places and band number of the first PAIRING: %s' % (ending(n), A.known.a == places and n['alpha'] == p['alpha']))
    A = Told(sents, voice, sound, dur, bar=0.6, map_bar=None); n = A.pair(earlier=dict(places=[], alpha=1.2, looks=2))
    print('   given a try\'s keeping of no place, by 1.2 with two looks finished: %s; its first look: sentence %d round second %.2f (%.0f s each side), bands %.1f' % ((ending(n),) + A.looks[0] + (A.bands[0],)))
    for name, v in (('the book', voice), ('THE WRONG BOOK', wrong)):
        Q = Search(sents, v, sound, dur, places=places, bar=0.6, map_bar=None); tg = Q.known.t_of(Q.C[900]); R, i0, st = Q.minute(Q.C[900])
        under = Q.hits(R, tg, 180.0); r = Q.mirrored(900, R, int(st[900 - i0]), tg, under)
        print('THE MIRROR: %s, sentence 900, %d windows under the bar: %s' % (name, len(under), 'nothing' if r is None else 'begins at second %.2f, read from a window of fit %.3f, %d agreeing' % (r['start'], r['fit'], r['agree'])))
    Z = Search(sents, voice, sound, dur, bar=0.6, map_bar=None); at, third = noted(Z)
    z = Z.pair(earlier=dict(places=[(float(Z.C[Z.at(fr)]), starts[Z.at(fr)]) for fr in (0.5, 0.3)], alpha=1.3, looks=0), third=third)
    print('THE THIRD PLACE AT THE ONE MORE TRY: from two places kept with bands 1.3: %s; told %d time(s)%s' % (ending(z), len(at), ''.join(': ' + having(u) for u in at)))
    pitched = lambda text: sentence(int(text[1:6]), 1.0, 1.08)                                                       # a voice 8% higher: it fits only with the bands moved
    for name, first, others in (('a voice pitched 8% higher, the book\'s voice the other', pitched, [voice]), ('the book\'s voice, the pitched one the other', voice, [pitched])):
        Y = Search(sents, first, sound, dur, bar=0.6, map_bar=None, others=others); y = Y.pair()
        print('THE VOICES: %s: kept voice %d, best fits %s; %s' % (name, Y.chosen, ', '.join('%.3f' % f for f in Y.voice_fits), ending(y)))
        for ch, t in Y.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    rows = [(300, {'cover'}, set()), (1200, set(), {'toc'}), (40, set(), set()), (9000, {'chapter'}, {'bodymatter'}), (8000, set(), set()), (7000, set(), set())]
    print('THE FRONT MATTER: six files: %d; a title page that is a chapter: %d; two files, both front matter: %d' % (front_of(rows),
        front_of([(5000, {'titlepage', 'chapter'}, set()), (6000, set(), set()), (7000, set(), set())]), front_of([(100, {'cover'}, set()), (200, set(), {'titlepage'})])))
    K = Known(40000, 2100, front=1540.0)
    print('   no place: pace %.6f; character 1000 at second %.2f, 20000 at %.2f; second 0 at character %.1f, 1000 at %.1f' % (K.pace(), K.t_of(1000.0), K.t_of(20000.0), K.ch_of(0.0), K.ch_of(1000.0)))
    K = Known(40000, 2100, [(20000.0, 1100.0)], front=1540.0)
    print('   one place, character 20000 at second 1100: pace %.6f; character 10000 at second %.2f; second 500 at character %.1f' % (K.pace(), K.t_of(10000.0), K.ch_of(500.0)))
    two = [(10000.0, 520.0), (30000.0, 1600.0)]; K = Known(40000, 2100, two, front=1540.0); K0 = Known(40000, 2100, two)
    print('   two places: as with no front matter: %s' % all(abs(K.t_of(c) - K0.t_of(c)) < 1e-9 and abs(K.ch_of(c / 20) - K0.ch_of(c / 20)) < 1e-9 for c in (0.0, 5000.0, 20000.0, 39000.0)))
    fm = float(S.C[40]); W = Told(sents, voice, sound, dur, bar=0.6, map_bar=None); w = W.pair(front=fm)
    print('THE FRONT MATTER IN A PAIRING: the first 40 sentences (%d characters) as front matter: %s; its looks: %s; the places of the first PAIRING, within 0.1 s: %s' % (fm, ending(w), looked(W), near(W.known.a, places)))
    for ch, t in W.known.a: print('   character %d  <->  second %.2f' % (ch, t))
    # THE MAP (2026-12-14): the first pairing with the voice map on (its bar 0.55 for these tones), the wrong book with it,
    # and a jump given the map kept.
    M = Search(sents, voice, sound, dur, bar=0.6, map_bar=0.55); m = M.pair(); vm = m['voice_map']
    print('THE MAP: %s; the map learned: its diagonal %s; all its numbers summed %.4f' % (ending(m), ' '.join('%.4f' % x for x in np.diag(vm)), float(vm.sum())))
    for ch, t in M.known.a:
        s = int(np.searchsorted(M.C, ch)); fit = M.laid(M.window(min(max(t, 15.0), dur - 15.0)), M.minute(M.C[s])[0])[1]
        print('   character %d  <->  second %.2f; the fit there through the map %.3f' % (ch, t, fit))
    WM = Search(sents, wrong, sound, dur, bar=0.6, map_bar=0.55); wm = WM.pair()
    print('THE MAP, THE WRONG BOOK: %s; a map learned: %s' % (ending(wm), wm['voice_map'] is not None))
    J = Search(sents, voice, sound, dur, places=list(M.known.a), bar=0.6, map_bar=0.55, voice_map=vm); r = J.to_audio(900)
    print('THE MAP, A JUMP given the map: sentence 900 %s   (made at %.2f)' % ('not found' if r is None else 'begins at second %.2f, fit %.3f' % (r['start'], r['fit']), starts[900]))

