"""Reading and listening at one place: the search exactly as the phone does it. THE REFERENCE FOR THE KOTLIN PORT.

Nothing here needs the whole book read aloud or the whole audiobook decoded. It is given two helpers:
    voice(sentence) -> 16 kHz mono samples of the phone's voice reading that sentence
    sound(from_s, to_s) -> 16 kHz mono samples of that stretch of the audiobook
and counts places in the text in characters and places in the sound in seconds.

  PAIRING        Search.pair()        five places; the pair is accepted when three are found
  BOOK TO SOUND  Search.to_audio(s)   the second where sentence s begins, or None
  SOUND TO BOOK  Search.to_book(t)    the sentence spoken at second t, or None

A place is believed only when the 30 seconds of sound centered on it, laid over the voice's reading, fit under 2.80.
Every search first looks 3 minutes each side of its guess and only then as wide as the guess is unsure.
Given a clock (a function giving the pairing's seconds so far), pairing stops at a minute: see pair().
Given the audiobook's chapter marks or files, pairing aims by chapters where they follow the book: see Chapters.
Given an ear (a function that hears a clip of the sound and names its place in the book), pairing looks round the
second the ear aims at before it looks where it looks today: see EarMap and pair(). A jump whose first look (3
minutes each side) finds nothing asks the ear before it looks wider: see to_audio() and to_book(). The ear only aims.
Given a model (docs/sync/READ-ALONG.md; model/net.py's Net), both sides' numbers are the ones it makes: see hold() and
minute(). With none, every step is as it was before there was one.
The numbers at the top are the trial's. Port them as they are."""
import math, os, sys
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import voice as V
from voice import lay
FPS = 50                      # frames a second
BAR = 2.80                    # a fit under this is believed
# The voice map (2026-12-14, docs/reviews/2026-12-14/produced/RESULT2.md and RESULT3.md): at pairing's first place, a 9 by 9
# map from the audiobook's numbers to the voice's is learned along that place's laying; every laying after it goes through
# the map, and a place is believed under MAP_BAR (the bar trial's loosest with the map, 2.715, less 0.07 as 2.80 stands
# to 2.870). A pairing keeps its map for the jumps after it.
MAP_BAR = 2.645
MAP_L = 0.3                   # how hard the map is held to leaving the numbers as they are: ridge toward no change, MAP_L times the frames paired
MAP_PAIRED = 200              # fewer frames paired than this, and no map is learned
# The model (2026-12-21, READ-ALONG.md, "The model that ships"): with one given, a place is believed under MODEL_BAR (the least fit
# of any wrong laying of that model, 2.342, by a phone's voice, less the share 2.80 is less than 2.870). No voice map is learned or used with it, and the voice's
# bands are not moved (ALPHAS): the model does that work, and the trial that measured the bar had neither.
MODEL_BAR = 2.285
MODEL_SIDE = 15.0             # seconds of sound more, each side of a stretch, that go through the model with it: the half minute its mean is taken over
HOP_S = 10.0                  # windows of sound stand 10 s apart
BEST = 6                      # full layings after the cheap first look
NARROW = 180.0                # every search starts 3 minutes each side
WIDE = 900.0                  # and goes at most 15 minutes each side
WIDEST = 2700.0               # once, at pairing, when nothing is known: 45 minutes each side
SHARE = 0.10                  # how unsure a guess is: a tenth of the distance to the nearest known place
PROBES = 3                    # voice minutes a jump to the book may read
PLACES = (0.5, 0.3, 0.7, 0.1, 0.9); NEED = 3
TENTH = 0.1                   # with nothing to aim by, the first place is looked for here first (2026-12-14)
APART = 60.0                  # a place counts toward the three only this many seconds of sound or more from every place
                              # counted (2026-12-20: on a short audiobook a step aside reached the next place)
SIDE = 180.0                  # a place that finds nothing narrow is looked for this many seconds of reading on and back,
                              # narrow, before any wide look (2026-12-19: music or an effect over one place)
EDGE = 2000.0                 # pairing's places stand at least this many characters inside their section (2026-12-12)
ALPHAS = (1.0, 1.1, 0.9, 1.2, 1.3, 0.8)
CPS0 = 15.0                   # characters a second of the voice, until it has been measured
MINUTE = 60.0                 # a pairing stops at its next check once its clock reads this many seconds (2026-12-12)
PIECE = 120.0                 # the sound is decoded this many seconds at a time, the clock asked before each piece
# Aiming by chapters (2026-12-12). These say where pairing looks first; none of them believes a place.
GRID = 40; STEP = 1.01        # paces tried: the share of the whole's times 1.01 to the power -40 to 40 (0.67 to 1.49 of it)
SLACK = 0.08; UNIT = 1000.0   # a run's seconds may differ from its characters' by SLACK times the root of (its seconds times UNIT): 80 s in 1000, 196 s in 6000
LOOSE = 3.0                   # within this many slacks a run keeps its edges and counts for nothing
FAR = 10                      # a rival pace stands more than this many steps from the best
FILL = 1.5; CLEAR = 0.8; RUNS = 3   # trusted: the laid shares of the characters and of the seconds come to FILL together, no rival lays more than CLEAR of that, RUNS runs or more,
EVEN = 0.01                   # and no more than half the marks are within EVEN of the middle mark's length (files cut by the clock or by size)
INSIDE = 5.0                  # a window holds a sentence that begins at least this many seconds inside it (2026-12-12)
# Aiming by ear (2026-12-13). These say where a search looks first; none of them believes a place.
CLIP = 15.0                   # seconds of sound the ear hears at a time
NEAR_EAR = 30.0               # the windows this many seconds each side of the ear's aim are looked at before any other
EAR_S = 40.0                  # in a pairing the ear is asked only while the pairing's clock reads less than this
CANNOT = 'cannot'             # an ear's answer when it cannot hear, now or ever in this search (None: it heard, and the words named no place)
# The front matter (2026-12-14, TRIAL-guesses.md): what a narrator does not read at the book's start. These say where
# pairing looks first; none of them believes a place. A spine file is front matter while its own types (the epub:type
# words of its body and of every element that opens before its first text), or the guide's or the landmarks' types
# pointing at it, are one of FRONT and none of BODY; or while it is short (under SHORT of the median file's characters).
FRONT = {'cover', 'titlepage', 'title-page', 'halftitlepage', 'copyright-page', 'copyright', 'toc', 'dedication', 'frontmatter',
         'backmatter', 'colophon', 'imprint', 'loi', 'lot', 'landmarks', 'acknowledgments', 'acknowledgements', 'other-credits',
         'contributors', 'errata', 'seriespage', 'adcard'}
BODY = {'chapter', 'prologue', 'epilogue', 'part', 'bodymatter', 'volume', 'division'}
SHORT = 0.25

def front_of(rows):
    """The front matter's characters, from the spine's files that hold text, in order: (characters, own types, marks).
    The files are taken from the first while they are front matter; the last one never is."""
    if not rows: return 0.0
    med = sorted(n for n, _, _ in rows)[len(rows) // 2]
    def matter(n, own, mk): return bool((own | mk) & FRONT) and not own & BODY or n < SHORT * med
    i = 0
    while i < len(rows) - 1 and matter(*rows[i]): i += 1
    return float(sum(n for n, _, _ in rows[:i]))

def bank(alpha):
    """The mel bands moved up by alpha. For the voice's sound only; the audiobook always uses alpha 1."""
    hz = lambda m: 700 * (10 ** (m / 2595) - 1); mel = lambda f: 2595 * np.log10(1 + f / 700)
    pts = hz(np.linspace(mel(100 * alpha), mel(V.FMAX * alpha), V.NMEL + 2)); bins = np.floor((V.NFFT + 1) * pts / 16000).astype(int)
    fb = np.zeros((V.NMEL, V.NFFT // 2 + 1), dtype=np.float32)
    for i in range(V.NMEL):
        a, b, c = bins[i], bins[i + 1], bins[i + 2]
        fb[i, a:b] = (np.arange(a, b) - a) / max(1, b - a); fb[i, b:c] = (c - np.arange(b, c)) / max(1, c - b)
    return fb
def energies(x, fb):
    """Twenty band energies every 20 ms. The costly half of the features (one FFT a frame): done once per stretch."""
    x = np.asarray(x, dtype=np.float32)
    if len(x) < V.WIN: return np.zeros((0, V.NMEL), dtype=np.float32)
    x = np.append(x[0], x[1:] - 0.97 * x[:-1]); n = 1 + (len(x) - V.WIN) // V.HOP
    idx = np.arange(V.WIN)[None, :] + V.HOP * np.arange(n)[:, None]
    return (np.abs(np.fft.rfft(x[idx] * V.WINDOW, V.NFFT)) ** 2) @ fb.T
def feats(e):
    """The nine numbers a frame from the energies of ONE stretch (the floor uses that stretch's own mean)."""
    lm = np.log(e + 1e-3 + V.FLOOR * e.mean()); return np.concatenate([lm.mean(1, keepdims=True), lm @ V.DCT.T], axis=1).astype(np.float32)
def thirds(f): return f[:len(f) // 3 * 3].reshape(-1, 3, f.shape[1]).mean(1)

class Chapters:
    """The book's sections (characters each) laid against the audiobook's chapter marks or files (seconds each), as two
    rows of lengths. One mark takes a run of sections, or one section a run of marks, where their lengths agree at one
    pace for the whole book; sections never read and marks never written (front and back matter, credits, a bonus at
    the end) are skipped. `trusted` says whether the marks follow the book: much is laid, and one pace alone lays it.
    Marks far finer or coarser than the sections lay as much at any pace and are not trusted; nor are marks mostly of
    one length, which are files cut by the clock or by size, whatever they happen to lay.
    `runs` are (character, second, character, second), where each run begins and ends; `pace` is seconds a character."""
    def __init__(self, sections, marks):
        a = [float(x) for x in sections]; b = [float(x) for x in marks]; A = sum(a); B = sum(b)
        self.trusted = False; self.runs = []; self.laid = 0.0; self.rival = 0.0; self.pace = B / A if A > 0 else 0.0
        if A <= 0 or B <= 0 or len(a) < RUNS or len(b) < RUNS: return
        got = []
        for k in range(-GRID, GRID + 1):
            p = B / A
            for _ in range(abs(k)): p = p * STEP if k > 0 else p / STEP
            got.append((p,) + self.at(a, b, p, 1.0 / A, 1.0 / B))
        best = GRID                                                             # of equals, the pace nearest the share's, the lesser first
        for d in range(1, GRID + 1):
            for k in (GRID - d, GRID + d):
                if got[k][1] > got[best][1] + 1e-9: best = k
        self.pace, self.laid, runs = got[best]; self.rival = max([g[1] for k, g in enumerate(got) if abs(k - best) > FAR] or [0.0])
        X = [0.0]; Y = [0.0]
        for x in a: X.append(X[-1] + x)
        for y in b: Y.append(Y[-1] + y)
        self.runs = [(X[i0], Y[j0], X[i1], Y[j1]) for i0, i1, j0, j1 in runs]
        mid = sorted(b)[len(b) // 2]; even = sum(1 for y in b if abs(y - mid) <= EVEN * mid)
        self.trusted = len(runs) >= RUNS and self.laid >= FILL and self.rival <= CLEAR * self.laid and 2 * even <= len(b)
    @staticmethod
    def at(a, b, p, ua, ub):
        """The laying at pace p: (its count, its runs as (i0, i1, j0, j1), sections i0 to i1 against marks j0 to j1).
        A run within the slack counts its characters (ua each) and its seconds (ub each); one within LOOSE slacks keeps
        its edges and counts nothing (a chapter read at a pace of its own); a length skipped after the first run counts
        against, so only what lies before the first run and after the last is skipped for nothing."""
        n, m = len(a), len(b); f = [[0.0] * (m + 1) for _ in range(n + 1)]; back = [[None] * (m + 1) for _ in range(n + 1)]
        top = 0.0; ti = tj = 0
        for i in range(n + 1):
            for j in range(m + 1):
                v = f[i][j]
                if v > top: top = v; ti = i; tj = j
                if i < n and f[i + 1][j] < v - a[i] * ua: f[i + 1][j] = v - a[i] * ua; back[i + 1][j] = (i, j, False)
                if j < m and f[i][j + 1] < v - b[j] * ub: f[i][j + 1] = v - b[j] * ub; back[i][j + 1] = (i, j, False)
                if i == n or j == m: continue
                sb = b[j]; sl = SLACK * math.sqrt(sb * UNIT); ca = 0.0
                for i2 in range(i, n):                                          # sections i to i2 against mark j
                    ca += a[i2]; sa = ca * p
                    if sa > sb + LOOSE * sl: break
                    if sa >= sb - LOOSE * sl:
                        w = v + ca * ua + sb * ub if abs(sa - sb) <= sl else v
                        if f[i2 + 1][j + 1] < w: f[i2 + 1][j + 1] = w; back[i2 + 1][j + 1] = (i, j, True)
                sa = a[i] * p
                if sa <= 0.0: continue
                for j2 in range(j + 1, m):                                      # section i against marks j to j2
                    sb += b[j2]; sl = SLACK * math.sqrt(sb * UNIT)
                    if sb > sa + LOOSE * sl: break
                    if sb >= sa - LOOSE * sl:
                        w = v + a[i] * ua + sb * ub if abs(sa - sb) <= sl else v
                        if f[i + 1][j2 + 1] < w: f[i + 1][j2 + 1] = w; back[i + 1][j2 + 1] = (i, j, True)
        runs = []; i, j = ti, tj
        while back[i][j] is not None:
            i0, j0, hit = back[i][j]
            if hit: runs.append((i0, i, j0, j))
            i, j = i0, j0
        return top, runs[::-1]
    def second(self, ch):
        """The second guessed for character ch: inside a run by the run's own pace, between two runs on the line joining
        them, before the first and after the last by the laying's pace. With nothing laid, the share of the whole's."""
        r = self.runs
        if not r: return ch * self.pace
        if ch <= r[0][0]: return r[0][1] + (ch - r[0][0]) * self.pace
        if ch >= r[-1][2]: return r[-1][3] + (ch - r[-1][2]) * self.pace
        for k, (x0, y0, x1, y1) in enumerate(r):
            if ch <= x1: return y0 + (ch - x0) * (y1 - y0) / (x1 - x0) if x1 > x0 else y0
            nx, ny = r[k + 1][0], r[k + 1][1]
            if ch < nx: return y1 + (ch - x1) * (ny - y1) / (nx - x1)

class Known:
    """The places known so far: (characters into the book, seconds into the sound). Stored with the pair.
    aim, while a pairing has one, is the guess by chapters (Chapters.second): with no place known it stands for the
    share of the whole, and with places known it is moved to pass through them (by how far each stands from it, the
    line between two, the nearest's beyond the ends). While every place found stands within the narrow look of the aim's
    own guess for it, a guess is not looked for wider than that: the aim has been right to the minute, and a wider look
    would only spend sound and the pairing's minute. front, while a pairing has no aim, is the characters of the book's
    front matter (front_of: never read aloud): with fewer than two places known the book's body, not the whole, is laid
    over the sound (2026-12-14, TRIAL-guesses.md)."""
    def __init__(self, chars, dur, places=(), aim=None, front=0.0):
        self.chars, self.dur, self.a, self.aim, self.front = float(chars), float(dur), sorted(places), aim, float(front)
    def add(self, ch, t):
        self.a = sorted([u for u in self.a if abs(u[1] - t) > 5.0] + [(float(ch), float(t))])
    def pace(self):
        """Seconds of sound a character."""
        if len(self.a) >= 2 and self.a[-1][0] > self.a[0][0]: return (self.a[-1][1] - self.a[0][1]) / (self.a[-1][0] - self.a[0][0])
        return self.dur / self.chars if self.front == 0.0 else self.dur / max(1.0, self.chars - self.front)
    def t_of(self, ch):
        if self.aim is not None:
            return self.aim(ch) + (float(np.interp(ch, [u[0] for u in self.a], [u[1] - self.aim(u[0]) for u in self.a])) if self.a else 0.0)
        if not self.a: return ch * self.dur / self.chars if self.front == 0.0 else max(0.0, ch - self.front) * self.pace()
        x = [u[0] for u in self.a]; y = [u[1] for u in self.a]
        if ch <= x[0]: return y[0] + (ch - x[0]) * self.pace()
        if ch >= x[-1]: return y[-1] + (ch - x[-1]) * self.pace()
        return float(np.interp(ch, x, y))
    def ch_of(self, t):
        if not self.a: return t * self.chars / self.dur if self.front == 0.0 else self.front + t / self.pace()
        x = [u[1] for u in self.a]; y = [u[0] for u in self.a]
        if t <= x[0]: return y[0] + (t - x[0]) / self.pace()
        if t >= x[-1]: return y[-1] + (t - x[-1]) / self.pace()
        return float(np.interp(t, x, y))
    def span(self, t):
        if not self.a: return WIDE
        if self.aim is not None and all(abs(u[1] - self.aim(u[0])) <= NARROW for u in self.a): return NARROW
        return float(min(WIDE, max(NARROW, SHARE * min(abs(t - u[1]) for u in self.a))))

class EarMap:
    """What the ear has heard of one recording, kept as a map: each clip whose words named a place gives (characters
    into the book, seconds into the sound). From two of them the narrator's pace is known; from the nearest one, where
    any other place of the book should be. aim PROPOSES the second for a place of the book and never says a place is
    found: the search looks round that second and believes or not by its own rule.
    hear(second) is the search's: the clip centered there, as (characters, second), or None when it named no place.
    The port is core/sync/EarMap.kt; the numbers here are its numbers."""
    APART = 1500.0                # two heard places this many characters apart, or more, measure the pace
    SLOWEST, FASTEST = 0.03, 0.15 # a pace outside this is a mistake of the lookup, not a narrator: seconds a character
    USUAL = (0.05, 0.09)          # a narrator's usual pace, until one is measured
    MOVE = 300.0                  # a move this long from a heard place is trusted without hearing again, when the pace was measured;
    MOVE_UNSURE = 45.0            # and only this long when it was not
    HOPS = 5                      # at most this many moves for one place
    GIVE_UP = 6                   # after this many clips with no place named, the ear is not asked again
    STEPS = (0.0, 30.0, -30.0, 60.0)   # where to listen when a clip names nothing: half a minute on, half a minute back, a minute on
    def __init__(self, chars, seconds, clip, hear): self.chars, self.seconds, self.clip, self.hear = float(chars), float(seconds), float(clip), hear; self.heard = []; self.clips = 0
    def pace(self):
        """Seconds of sound a character, and whether it was measured from what was heard."""
        sl = []
        for i, p in enumerate(self.heard):
            for q in self.heard[i + 1:]:
                dc = q[0] - p[0]
                if abs(dc) <= self.APART: continue
                x = (q[1] - p[1]) / dc
                if self.SLOWEST <= x <= self.FASTEST: sl.append(x)
        if not sl: return min(self.USUAL[1], max(self.USUAL[0], self.seconds / self.chars if self.chars > 0 else self.USUAL[0])), False
        sl.sort(); return sl[len(sl) // 2], True
    def aim(self, ch, guess):
        """The second where character ch of the book should be, or None when the ear cannot say. guess: where to
        listen first when nothing is heard yet."""
        t = guess
        if self.heard:
            base = min(self.heard, key=lambda p: abs(p[0] - ch)); pace, measured = self.pace(); t = base[1] + (ch - base[0]) * pace
            if measured and abs(t - base[1]) <= self.MOVE: return t if 0.0 <= t <= self.seconds else None
        last = None
        for _ in range(self.HOPS):
            t = min(max(t, self.clip), max(self.clip, self.seconds - self.clip))
            if last is not None and abs(t - last) < 1.0: return None            # pushed against an end twice: the place is not in this recording
            last = t; got = None
            for step in self.STEPS:
                at = t + step
                if at < self.clip / 2 or at > self.seconds - self.clip / 2: continue
                if not self.heard and self.clips >= self.GIVE_UP: return None   # nothing named in all these clips: another book, or music throughout
                self.clips += 1; got = self.hear(at)
                if got is not None: break
            if got is None: return None
            self.heard.append(got); pace, measured = self.pace(); to = got[1] + (ch - got[0]) * pace
            if abs(to - got[1]) <= (self.MOVE if measured else self.MOVE_UNSURE): return to if 0.0 <= to <= self.seconds else None
            t = to
        return None

class OutOfTime(Exception):
    """The clock has reached the minute: raised at the search's next check, caught by pair()."""

class Search:
    def __init__(self, sents, voice, sound, dur, places=(), alpha=1.0, cps=CPS0, bar=None, clock=None, ear=None, others=(), map_bar=MAP_BAR, voice_map=None, model=None):
        self.model = model; self.alphas = ALPHAS                                                        # the model in front of the laying (None: today's nine numbers)
        if bar is None: bar = BAR if model is None else MODEL_BAR
        if model is not None: map_bar = None; alpha = 1.0; self.alphas = (1.0,)
        self.sents, self.voice, self.sound, self.dur = sents, voice, sound, float(dur); self.bar = bar          # the bar is 2.80 for speech; only the made-up test sound passes its own
        self.map_bar = map_bar; self.voice_map = None                                                   # the voice map's bar (None: no map is learned or used), the map once known
        if voice_map is not None and map_bar is not None: self.voice_map = np.asarray(voice_map, dtype=np.float32).reshape(9, 9); self.bar = map_bar
        self.others = list(others); self.chosen = 0; self.voice_fits = []                               # the phone's other voices, tried at pairing's first place (choose)
        self.C = np.concatenate([[0], np.cumsum([len(x) + 1 for x in sents])]).astype(np.float64)       # where each sentence begins, in characters
        self.known = Known(self.C[-1], dur, places); self.alpha = alpha; self.cps = cps
        self.spoken = {}; self.held = []; self.plain = bank(1.0)
        self.voice_s = 0.0; self.sound_s = 0.0; self.read_chars = 0.0                                   # what has been spent
        self.clock = clock                                                                              # the pairing's seconds so far; None: no minute
        self.ear = ear; self.map = None; self.clips = 0; self.named = 0                                 # the ear (None: every step is as with no ear), its map, the clips it was asked, those that named a place
        self.pairing = False                                                                            # while pair() runs: its looks ask the ear in pairing's order, not a jump's
    def forget(self):
        """After a jump or after pairing: drop the sound and the voice held in memory."""
        self.spoken.clear(); self.held = []
    def check(self):
        """Asked before each reading, each piece of decoding and each laying, where the phone asks whether to stop: once
        the clock reads MINUTE, the search stops here (OutOfTime). With no clock it never does."""
        if self.clock is not None and self.clock() >= MINUTE: raise OutOfTime()
    def laid(self, q, r):
        """lay(q, r), after the check; with a voice map, q's normalized numbers taken through it and normalized again (its
        quiet frames as they were)."""
        self.check()
        if self.voice_map is None: return lay(q, r)
        qq = V.quiet(q); rq = V.quiet(r); qn = V.norm(V.norm(q) @ self.voice_map); rn = V.norm(r); out = np.zeros(len(qn), dtype=np.int32)
        return out, V.dtw_frames(qn, rn, qq, rq, out)
    def learn_map(self, q, R):
        """The voice map from window q and the voice's reading R of its minute: q laid over R as today, the frames neither
        calls quiet paired along the path, and their normalized numbers fitted by ridge regression toward no change. From
        then on every laying goes through it, under MAP_BAR. None learned from fewer than MAP_PAIRED frames."""
        path, fit = lay(q, R); qq = V.quiet(q); rq = V.quiet(R); qn = V.norm(q).astype(np.float64); rn = V.norm(R).astype(np.float64)
        keep = (qq == 0) & (rq[path] == 0); X = qn[keep]; Y = rn[path[keep]]
        if len(X) < MAP_PAIRED: return
        lam = MAP_L * len(X); self.voice_map = np.linalg.solve(X.T @ X + lam * np.eye(9), X.T @ Y + lam * np.eye(9)).astype(np.float32)
        self.bar = self.map_bar
    # ---- the ear
    def hear(self, t):
        """The ear asked for the clip centered on second t: (characters into the book, second) when its words name a
        place, else None. In a pairing with a clock it is asked only while the clock reads less than EAR_S. An ear that
        answers CANNOT is not asked again in this search."""
        if self.ear is None or (self.clock is not None and self.clock() >= EAR_S): return None
        self.clips += 1; got = self.ear(t)
        if got == CANNOT: self.ear = None; return None
        if got is not None: self.named += 1
        return got
    def aim(self, ch):
        """The second the ear proposes for character ch (EarMap.aim, listening first at today's guess), or None: no
        ear, the ear cannot say, or a pairing's clock has passed EAR_S."""
        if self.ear is None or (self.clock is not None and self.clock() >= EAR_S): return None
        if self.map is None: self.map = EarMap(self.C[-1], self.dur, CLIP, self.hear)
        return self.map.aim(ch, self.known.t_of(ch))
    # ---- the voice
    def minute(self, ch):
        """The voice reads the sentences round character ch, half a minute each side. Returns the features, the
        first sentence read, and the frame at which each sentence read begins. With a model, the sentences' band energies,
        joined, go through it as one stretch."""
        half = 30.0 * self.cps; n = len(self.sents)
        i0 = max(0, int(np.searchsorted(self.C, ch - half, side='right')) - 1); i1 = min(n, max(i0 + 1, int(np.searchsorted(self.C, ch + half, side='left'))))
        fb = bank(self.alpha) if self.model is None else self.plain; out = []; starts = []; at = 0
        for i in range(i0, i1):
            if i not in self.spoken:
                self.check(); x = self.voice(self.sents[i]); self.spoken[i] = x; self.voice_s += len(x) / 16000.0; self.read_chars += len(self.sents[i]) + 1
            if len(self.spoken[i]) < V.WIN: f = np.zeros((0, 9 if self.model is None else V.NMEL), dtype=np.float32)
            else: f = energies(self.spoken[i], fb); f = feats(f) if self.model is None else f
            starts.append(at); at += len(f); out.append(f)
        if self.voice_s > 20.0: self.cps = self.read_chars / self.voice_s
        if not out: return np.zeros((0, 9), dtype=np.float32), i0, np.array(starts)   # past the text's end: nothing read
        R = np.concatenate(out); return R if self.model is None else self.model.through(R), i0, np.array(starts)
    # ---- the sound
    def hold(self, lo, hi):
        """Have the band energies of the sound from lo to hi seconds in memory (decoding only what is not held). Decoded
        PIECE seconds at a time, the clock asked before each piece; the pieces joined are the same samples as the whole.
        With a model, what is held is its nine numbers: the stretch goes through it once, MODEL_SIDE more decoded each side for
        its mean, and every window is cut from that."""
        lo = max(0.0, lo); hi = min(self.dur, hi)
        for a, b, e in self.held:
            if a <= lo and hi <= b: return a, e
        first = lo                                                                                      # the second the stretch asked for begins at
        if self.model is not None: lo = max(0.0, lo - MODEL_SIDE); hi_asked = hi; hi = min(self.dur, hi + MODEL_SIDE)
        at = [lo + k * PIECE for k in range(int(np.ceil((hi - lo) / PIECE)))] + [hi]; x = []
        for a, b in zip(at, at[1:]):
            self.check(); x.append(np.asarray(self.sound(a, b))); self.sound_s += b - a
        x = np.concatenate(x) if x else np.zeros(0, dtype=np.int16)
        e = energies(x, self.plain)
        if self.model is not None: e = self.model.through(e)[int(round((first - lo) * FPS)):]; lo, hi = first, hi_asked
        self.held.append((lo, hi, e)); return lo, e
    def window(self, c):
        """The features of the 30 s of sound centered on second c (its own stretch: its own floor;
        the model's numbers have theirs already)."""
        a, e = self.hold(c - 15.0, c + 15.0); f0 = int(round((c - 15.0 - a) * FPS)); e = e[f0:f0 + 30 * FPS - 2]; return feats(e) if self.model is None else e
    def hits(self, R, t, span):
        """Windows every 10 s for `span` seconds each side of t: a cheap look at each (frames merged in threes), the
        full laying for the best six and for t's own window. Returns those under the bar: (fit, center, path)."""
        n = int(span / HOP_S); cs = [t + k * HOP_S for k in range(-n, n + 1) if 15.0 <= t + k * HOP_S <= self.dur - 15.0]
        if not cs or len(R) < 3: return []
        self.hold(cs[0] - 15.0, cs[-1] + 15.0); r3 = thirds(R); rough = []
        for c in cs:
            q = self.window(c); rough.append(self.laid(thirds(q), r3)[1] if len(q) >= 1400 else 9.0)
        keep = [cs[i] for i in np.argsort(rough)[:BEST]]
        if 15.0 <= t <= self.dur - 15.0 and not any(abs(c - t) < 0.01 for c in keep): keep.append(t)
        out = []
        for c in keep:
            path, fit = self.laid(self.window(c), R)
            if fit < self.bar: out.append((float(fit), c, path))
        return out
    def ladder(self, R, t, span, between=None):
        """3 minutes each side first; only if nothing there fits, as wide as asked. `between`, when given, is asked for
        its hits after the first look found nothing and before the wide one (a jump's ear)."""
        h = self.hits(R, t, min(span, NARROW))
        if not h and between is not None: h = between()
        return h if h or span <= NARROW else self.hits(R, t, span)
    # ---- book to sound
    def to_audio(self, s, span=None, narrow_first=True, anchor=False, at=None, only=False):
        """Where sentence s begins in the sound: dict(start, fit, agree, wide, sentence[, mirrored]) or None. narrow_first False looks
        only as wide as asked, its narrow look having been made already. anchor (pairing only): when sentence s is not
        found from the look's windows, another sentence of the same reading may be (anchored); `sentence` says which
        sentence the place found is.
        at is a second the ear aimed at: the windows NEAR_EAR seconds each side of it are looked at first, judged as
        every window is, `at` standing for the guess (so `wide` is counted from it). A place believed from them is the
        answer. None believed there: the search goes on exactly as if `at` had not been given, or with `only` ends not
        found.
        A jump (not in pair()) of a search with an ear: when the first look, 3 minutes each side of the guess, finds no
        window under the bar, the ear aims (the search's EarMap, kept from its pairing, else made here) and the windows
        NEAR_EAR each side of the aim are looked at as above, before anything wider."""
        tg = min(max(self.known.t_of(self.C[s]), 15.0), self.dur - 15.0); span = self.known.span(tg) if span is None else span
        R, i0, starts = self.minute(self.C[s]); local = int(starts[s - i0])
        found = lambda h, tg: self.settled(s, R, local, tg, h, mirror=not anchor) or (self.anchored(R, i0, starts, tg, h) if anchor else None)
        if at is not None:
            ta = min(max(at, 15.0), self.dur - 15.0); h = self.hits(R, ta, NEAR_EAR); r = found(h, ta) if h else None
            if r is not None or only: return r
        if narrow_first and at is None and self.ear is not None and not self.pairing:
            h = self.hits(R, tg, min(span, NARROW))
            if not h:
                ta = self.aim(self.C[s])
                if ta is not None:
                    ta = min(max(ta, 15.0), self.dur - 15.0); h = self.hits(R, ta, NEAR_EAR); r = found(h, ta) if h else None
                    if r is not None: return r
                h = self.hits(R, tg, span) if span > NARROW else []
        else: h = self.ladder(R, tg, span) if narrow_first else self.hits(R, tg, span)
        if not h: return None
        return found(h, tg)
    def to_audio_beside(self, s, back_first=True, step_s=30.0, most=2):
        """A jump that may land beside the sentence asked for (2026-12-19; ported as Search.toAudioBeside, 8a1d449e).
        First the jump as it is. Not found: the sure sentence nearest a fitting window's middle in the same stretch of
        reading (pairing's anchored, believed as any sentence is, a window beside it agreeing); then the same step_s of
        reading back, step_s on, two steps back, two on (steps of 30 s: the ninth pass found them land nearer than 60). The place found is that sentence's own, never a guess for s: the
        dict says which sentence (`sentence`), that it is not the one asked (`beside` True) and how many stretches of the
        voice it took (`minutes`, one for each step tried, the first included). None when nothing is believed within two minutes each side."""
        r = self.to_audio(s)
        if r is not None: r['beside'] = False; r['minutes'] = 1; return r
        step = step_s * self.cps; n = len(self.sents); minutes = 1
        for d in [0.0] + [v for k in range(1, most + 1) for v in ((-k * step, k * step) if back_first else (k * step, -k * step))]:
            k = s if d == 0.0 else min(n - 2, max(1, int(np.searchsorted(self.C, self.C[s] + d))))
            if d != 0.0: minutes += 1
            r = self.to_audio(k, anchor=True)
            if r is not None: r['beside'] = True; r['minutes'] = minutes; return r
        return None
    def to_book_beside(self, t, step_s=30.0, most=3):
        """From the sound to the book, landing beside (2026-12-19; ported as Search.toBookBeside, 8a1d449e). First
        to_book(t) as it is. Not found: the same for the second step_s earlier, then later, then twice that, up to `most`
        steps each side. The sentence found is the one spoken at that other second, never a guess for t: the dict says how
        many seconds off it was asked (`off`) and that it is beside (`beside` True)."""
        r = self.to_book(t)
        if r is not None: r['beside'] = False; r['off'] = 0.0; return r
        for k in range(1, most + 1):
            for d in (-k * step_s, k * step_s):
                t2 = t + d
                if not 15.0 <= t2 <= self.dur - 15.0: continue
                r = self.to_book(t2)
                if r is not None: r['beside'] = True; r['off'] = d; return r
        return None
    def settled(self, s, R, local, tg, h, mirror=True):
        """From a look's windows under the bar to where sentence s begins (frame `local` of the reading R), or None.
        mirror False (pairing, which has its anchor): the sentence stands on its own window only."""
        fit, c, path = min(h, key=lambda x: x[0]); slope = min(1.2, max(0.4, (int(path[-1]) - int(path[0])) / len(path)))
        est = c - 15 + int(np.argmax(path >= local)) / FPS if path[0] < local < path[-1] else c + (local - int(path[len(path) // 2])) / FPS / slope
        return self.believed(s, R, local, tg, est, h=h if mirror else ())
    def believed(self, s, R, local, tg, est, alone=True, h=()):
        """Sentence s (frame `local` of the reading R) believed to begin near second est, or not: the window centered there
        laid in full and moved onto the sentence, three times at most, then the windows 10 s either side asked whether
        they put the sentence at the same second. Far from the guess tg one of them must; with alone False, one must
        wherever it stands. When the window on the sentence does not fit, the look's windows under the bar (h, given for a
        jump only) may still give its start (mirrored)."""
        wide = abs(est - tg) > NARROW
        for _ in range(3):
            if not 15.0 <= est <= self.dur - 15.0: return None
            path, fit = self.laid(self.window(est), R)
            if fit >= self.bar or not path[0] < local < path[-1]: return self.mirrored(s, R, local, tg, h)
            st = est - 15 + int(np.argmax(path >= local)) / FPS
            if abs(st - est) <= 5.0: break
            est = st
        else: return self.mirrored(s, R, local, tg, h)
        agree = 0
        for d in (-10.0, 10.0):
            c2 = est + d
            if not 15.0 <= c2 <= self.dur - 15.0: continue
            p2, f2 = self.laid(self.window(c2), R)
            if f2 < self.bar and p2[0] < local < p2[-1] and abs(c2 - 15 + int(np.argmax(p2 >= local)) / FPS - st) <= 1.0: agree += 1
        if (wide or not alone) and agree == 0: return None       # found far from the guess: a second window must say the same
        self.known.add(self.C[s], st)
        return dict(start=float(st), fit=float(fit), agree=agree, wide=wide, sentence=s)
    def mirrored(self, s, R, local, tg, h):
        """The window laid on sentence s did not fit. A window of the look under the bar that holds the sentence at least
        INSIDE seconds inside it gives its start, when a window 10 s to one side of that one, under the bar and holding
        the sentence too, puts it within a second: to_book's neighbor rule, the other way. The best fit first; None when
        no window does."""
        for fit, c, path in sorted(h, key=lambda x: x[0]):
            at = int(np.argmax(path >= local))
            if not (path[0] < local < path[-1] and INSIDE * FPS <= at <= len(path) - INSIDE * FPS): continue
            st = c - 15 + at / FPS; agree = 0
            for d in (-10.0, 10.0):
                c2 = c + d
                if not 15.0 <= c2 <= self.dur - 15.0: continue
                p2, f2 = self.laid(self.window(c2), R)
                if f2 < self.bar and p2[0] < local < p2[-1] and abs(c2 - 15 + int(np.argmax(p2 >= local)) / FPS - st) <= 1.0: agree += 1
            if agree == 0: continue
            self.known.add(self.C[s], st)
            return dict(start=float(st), fit=float(fit), agree=agree, wide=abs(st - tg) > NARROW, sentence=s, mirrored=True)
        return None
    def anchored(self, R, i0, starts, tg, h):
        """Pairing's place when its own sentence was not found from a look's windows under the bar (h): any of those
        windows, with another agreeing. For each, the best fit first: the sentence of the same reading that begins nearest
        the window's middle, at least INSIDE seconds inside it, is believed as any sentence is (the minute round it read,
        its own window under the bar), and only when a window beside that one agrees. The place found is that
        sentence's; None when no window gives one."""
        for fit, c, path in sorted(h, key=lambda x: x[0]):
            at = np.searchsorted(path, starts, side='left'); n = len(path)                              # the frame of the window at which each sentence read begins
            ok = [k for k in range(len(starts)) if path[0] < starts[k] < path[-1] and INSIDE * FPS <= at[k] <= n - INSIDE * FPS]
            if not ok: continue
            k = min(ok, key=lambda k: abs(int(at[k]) - n // 2))
            s = i0 + k; R2, j0, starts2 = self.minute(self.C[s])
            r = self.believed(s, R2, int(starts2[s - j0]), tg, c - 15 + int(at[k]) / FPS, alone=False)
            if r: return r
        return None
    # ---- sound to book
    def to_book(self, t):
        """The sentence being spoken at second t: dict(sentence, start, fit, voice_minutes, agree) or None.
        `start` is the second where that sentence begins (None when it began before the window).
        With an ear: the first time the look 3 minutes each side finds nothing, the ear hears the clip at t (once a
        jump; not at all once EarMap.GIVE_UP clips of this search have named nothing). If it names a place, the voice
        reads the minute round that place and the windows NEAR_EAR each side of t are laid on it, before anything
        wider; with a hit that place is the guess and the jump goes on as it does from any guess."""
        if not 15.0 <= t <= self.dur - 15.0: return None
        asked = []
        span = self.known.span(t); g = self.known.ch_of(t); per_s = min(30.0, max(6.0, 1.0 / max(1e-9, self.known.pace())))   # characters a second of sound
        for probe in range(1, PROBES + 1):
            R, i0, starts = self.minute(g)
            if self.ear is None or asked: h = self.ladder(R, t, span)
            else:
                by = []
                def between():
                    asked.append(t); got = None if self.named == 0 and self.clips >= EarMap.GIVE_UP else self.hear(t)
                    if got is None: return []
                    R2, j0, starts2 = self.minute(got[0]); hh = self.hits(R2, t, NEAR_EAR)
                    if hh: by.append((got[0], R2, j0, starts2))
                    return hh
                h = self.ladder(R, t, span, between)
                if by: g, R, i0, starts = by[0]
            if not h: return None
            mine = [x for x in h if abs(x[1] - t) < 0.01]
            if mine:
                fit, c, path = mine[0]; mid = int(path[len(path) // 2]); k = int(np.searchsorted(starts, mid, side='right')) - 1; s = i0 + k
                agree = sum(1 for f2, c2, p2 in h if abs(c2 - t) > 0.01 and 0.3 <= (int(p2[len(p2) // 2]) - mid) / FPS / (c2 - t) <= 1.5)
                local = int(starts[k]); st = t - 15 + int(np.argmax(path >= local)) / FPS if path[0] < local else None
                self.known.add(self.place(i0, starts, mid, len(R)), t)
                return dict(sentence=s, start=st, fit=float(fit), voice_minutes=probe, agree=agree)
            # The window at t did not fit, but one beside it (10 s off) holds t well inside it and fits: t's frame read from
            # it, when another window agrees (added 2026-12-12, DECISIONS).
            near = sorted([x for x in h if abs(x[1] - t) <= HOP_S + 0.01], key=lambda x: x[0])
            for fit, c, path in near:
                af = min(len(path) - 1, max(0, int(round((t - (c - 15.0)) * FPS)))); vf = int(path[af])
                agree = sum(1 for f2, c2, p2 in h if abs(c2 - c) > 0.01 and abs(c2 - t) > 0.01 and 0.3 <= (int(p2[len(p2) // 2]) - vf) / FPS / (c2 - t) <= 1.5)
                if agree == 0: continue
                k = int(np.searchsorted(starts, vf, side='right')) - 1; s = i0 + k; local = int(starts[k])
                st = c - 15 + int(np.argmax(path >= local)) / FPS if path[0] < local else None
                self.known.add(self.place(i0, starts, vf, len(R)), t)
                return dict(sentence=s, start=st, fit=float(fit), voice_minutes=probe, agree=agree)
            fit, c, path = min(h, key=lambda x: x[0]); g2 = self.place(i0, starts, int(path[len(path) // 2]), len(R)) + (t - c) * per_s
            if abs(g2 - g) < 5.0 * self.cps: return None
            g = g2
        return None
    def place(self, i0, starts, frame, frames):
        """The character the voice was at when it stood at `frame` of its reading."""
        k = int(np.searchsorted(starts, frame, side='right')) - 1; end = starts[k + 1] if k + 1 < len(starts) else frames
        return self.C[i0 + k] + (self.C[i0 + k + 1] - self.C[i0 + k]) * (frame - starts[k]) / max(1, end - starts[k])
    # ---- pairing
    def at(self, fr, sections=()):
        """The sentence pairing's place at share fr of the book stands on. Given the sections' characters (each sentence's
        length plus one, in reading order), it moves to the nearest sentence that begins at least EDGE characters from its
        section's start and end, and in a section shorter than twice that to the sentence nearest its middle: a chapter's
        opening is where a narrator adds music, reads a heading otherwise, or an epigraph sits."""
        n = len(self.sents); s = min(n - 2, max(1, int(np.searchsorted(self.C, fr * self.C[-1]))))
        if not len(sections) or abs(float(np.sum(sections)) - self.C[-1]) > 0.5: return s
        B = np.concatenate([[0], np.cumsum(sections)]).astype(np.float64); k = int(np.searchsorted(B, self.C[s], side='right')) - 1
        a, b = B[k], B[k + 1]; lo, hi = (a + EDGE, b - EDGE) if b - a >= 2 * EDGE else ((a + b) / 2, (a + b) / 2)
        if lo <= self.C[s] <= hi: return s
        i = np.arange(max(1, int(np.searchsorted(self.C, a))), min(n - 1, int(np.searchsorted(self.C, b))))    # the sentences beginning in the section
        if not len(i): return s
        off = np.maximum(0.0, np.maximum(lo - self.C[i], self.C[i] - hi))                                      # how far each begins outside lo to hi
        return int(i[np.lexsort((np.abs(self.C[i] - self.C[s]), off))[0]])                                    # the nearest inside, else the least outside
    def choose(self, s, start, by):
        """At pairing's first place, found at second start on sentence s: the voice. The place's window laid over each
        voice's reading of its minute by every band number, the voice given first, then the others in order; the pairing
        goes on with the voice and the band number that fit best, the first of them on a tie (2026-12-13, the fourth
        idea's trial: TRIAL-four-ideas.md, two voices at the first place). Each voice keeps its own readings, so the one
        given reads nothing again; a voice that reads nothing is passed over. Returns the band number; self.chosen is the
        voice kept (0 the one given, k the k-th other), self.voice_fits each voice's best fit (None when passed over).
        Out of time on the way, the voice given stands."""
        voices = [self.voice] + self.others; heard = [self.spoken] + [{} for _ in self.others]; w = self.window(min(max(start, 15.0), self.dur - 15.0))
        best = None; fits = [None] * len(voices); keep = self.alpha
        try:
            for k, v in enumerate(voices):
                self.voice = v; self.spoken = heard[k]
                for alpha in self.alphas:
                    self.alpha = alpha; R = self.minute(self.C[s])[0]
                    if len(R) == 0: break
                    f = float(self.laid(w, R)[1])
                    if fits[k] is None or f < fits[k]: fits[k] = f
                    if best is None or f < best[0]: best = (f, k, alpha)
        except BaseException:
            self.voice = voices[0]; self.spoken = heard[0]; self.alpha = keep; raise
        _, k, alpha = best if best else (0.0, 0, by)
        self.voice = voices[k]; self.spoken = heard[k]; self.alpha = alpha; self.chosen = k; self.voice_fits = fits
        return alpha
    def pair(self, sections=(), earlier=None, marks=(), third=None, last=None, front=0.0):
        """Five places; with the sections' characters, each moved off its section's edges (at). Returns dict(accepted,
        out_of_time, found, alpha, rows, fits, unordered, kept, aimed). The places found are in self.known.
        A place stands on its own sentence, or, when that is not found, on another sentence of the minute read round it
        that a window under the bar holds, with another window agreeing (to_audio's anchor).
        With the seconds of the audiobook's chapter marks (or of its files) as well, the sections are laid against them
        (Chapters), and when that is trusted every guess of this pairing is aimed by it (Known.aim; aimed is True). The
        first place's looks are as wide and in the same order, so an aim that is wrong still has every look of today
        round it; the other places are looked for 3 minutes each side while the aim has stood within that at every place
        found (Known.span), else as wide as today. What believes a place is the same. Not trusted, the share of the whole
        stands, as with no marks: of the book's body, front (the characters of its front matter, front_of) taken off it
        (Known.front), and the first place is looked for at TENTH first, by every band number, where that guess is
        surest; found there, the others are looked for outward from it (2026-12-14, TRIAL-guesses.md). The aim is the
        pairing's only: the places kept do not carry it.
        With a clock, the minute: once it reads MINUTE the search stops at its next check (OutOfTime). With NEED places
        found (in order, as every place kept is) the pair is accepted as it stands, by the band number that found them.
        With fewer it ends out of time, which is not a refusal, and kept holds what a next try would begin from: the
        places found, that band number, and how many of the first place's looks it had finished. Otherwise kept is None.
        earlier is what an earlier try of the same book, audiobook and voice kept, and this try begins there: with places,
        they are known and not looked for again and its band number is taken; with none, the first place's looks go on
        from the first it had not finished. A try that runs its course, paired or "can't match", keeps nothing.
        third, when given, is called once, the moment the count of places found reaches NEED (among the other places, or
        at their one more try). From then on nothing refuses the pair: the places still looked for and the band number
        can only add to it, and the minute accepts it as it stands. So a caller may give its answer then, while pairing
        goes on to its end; the places known and the band number (self.alpha) at that moment are what a pairing stopped
        there by its minute would keep. It changes nothing of the search.
        last is the band number this voice's last accepted pairing ended with (the caller keeps it with the voice's name):
        the first place's looks try it first, the others after it in their order. A try that goes on from an earlier one
        with no place takes the number that one began with, so its count of looks finished means the same list.
        With an ear, one EarMap is made for this pairing, in its first try only (below). The first place: for each of the
        first three places the ear aims once, listening first at today's guess (the chapters' where they are trusted,
        else the share of the whole); where it can aim, only the windows round the aim are looked at, by each band number
        in today's order, and a place found so is the first place; its band number is then taken as step 3 takes it,
        from that one place: the best fit by every number at the second found. If none of the three is found this way,
        today's search for a first place runs unchanged. The other places: each is looked for round the ear's aim first
        when the ear can aim, then as today. The band number, the second try of the places not found, the order and
        what is kept are today's: the ear's looks are not counted among the first place's looks. A try given what an
        earlier try kept is today's in every step and asks no ear: the ear's clips are seconds of the minute, and a try
        that paid them again could stop short of a look the try with no ear finishes (the widest look takes two thirds
        of a minute)."""
        sent = lambda fr: self.at(fr, sections); unordered = []; rows = []; med = {}; self.pairing = True
        lined = Chapters(sections, marks) if len(sections) and len(marks) and abs(float(np.sum(sections)) - self.C[-1]) <= 0.5 else None
        aim = lined.second if lined is not None and lined.trusted else None; aimed = aim is not None
        front = float(front) if aim is None else 0.0                              # the front matter counts only where nothing aims
        lead = earlier['alpha'] if earlier and not earlier['places'] else last
        order = (lead,) + tuple(x for x in self.alphas if x != lead) if lead in self.alphas else self.alphas
        places, by, done = (list(earlier['places']), earlier['alpha'], earlier['looks']) if earlier else ([], order[0], 0)
        if earlier and earlier.get('voice_map') is not None and self.map_bar is not None:
            self.voice_map = np.asarray(earlier['voice_map'], dtype=np.float32).reshape(9, 9); self.bar = self.map_bar
        ears = self.ear is not None and not earlier                                # the ear is asked in a pairing's first try only
        told = []
        def tell():
            """Tells third, once, when NEED places are found."""
            if third is not None and not told and sum(1 for fr, r in rows if r) >= NEED: told.append(True); third()
        def aside(fr, k):
            """The sentence k steps of SIDE seconds of reading on (k < 0: back) from the place at share fr."""
            return min(len(self.sents) - 2, max(1, int(np.searchsorted(self.C, self.C[sent(fr)] + k * SIDE * self.cps))))
        def kept(fr):
            """A place looked for from those found, kept only when its character and its second both run in order with
            every place found before it (Known assumes order, and every later guess starts from it). One out of order is
            taken back and told in unordered: (share, character, second). This only ever refuses.
            Sideways before wide (2026-12-19): not found in its narrow look, the place is looked for narrow at the sentence
            SIDE seconds of reading on, then back, and only then as wide as today. A find out of order, or nearer than APART
            seconds of sound to a place counted (2026-12-20), is taken back and the next step tried."""
            before = list(self.known.a); t = self.aim(self.C[sent(fr)]) if ears else None
            def fits(r):
                if r is None: return False
                ch, t = self.C[r['sentence']], r['start']
                if all(((c < ch and u < t) or (c > ch and u > t)) and abs(u - t) >= APART for c, u in before): return True
                self.known.a = list(before); unordered.append((fr, float(ch), float(t))); return False
            if t is not None:
                r = self.to_audio(sent(fr), anchor=True, at=t)
                return r if fits(r) else None
            for k in (0, 1, -1):
                r = self.to_audio(aside(fr, k), NARROW, anchor=True)
                if fits(r): return r
            r = self.to_audio(sent(fr), anchor=True)
            return r if fits(r) else None
        # 1. a first place. Breadth first: the 3-minute look at the middle, then at 30% and at 70%, by the first band number
        #    only, so a place bad in itself (music, a song, an effect) costs one look (the phone readies the three stretches
        #    of sound at once). Then by place, the middle, 30% and 70%: its narrow look by the other band numbers, then its
        #    wide look, a quarter of an hour each side, by every band number. Then once much wider, at the middle, by every
        #    band number, the sound held once. One list, (place, how wide, narrow first, band number): `done` counts into it.
        #    Sideways before wide (2026-12-19): before any look of 15 or 45 minutes, the middle, 30% and 70% narrow by the
        #    first band number SIDE seconds of reading on and back, so music or an effect over a place costs narrow looks
        #    beside it, not a wide one. A look is (place, how wide, narrow first, band number, steps aside).
        looks = [(fr, NARROW, True, order[0], 0) for fr in PLACES[:3]]
        # Sideways for the first place at the middle, 30% and 70% only (2026-12-20): 10% and 90% are looked for, narrow and
        # sideways, where the other places are, and the list no longer holds the 10% look twice.
        looks += [(fr, NARROW, True, order[0], k) for fr in PLACES[:3] for k in (1, -1)]
        looks += [(fr, WIDE if wide else NARROW, not wide, alpha, 0) for fr in PLACES[:3] for wide in (False, True) for alpha in order if wide or alpha != order[0]]
        looks += [(PLACES[0], WIDEST, True, alpha, 0) for alpha in order]
        # With nothing to aim by, the first look is at 10%, by every band number (no new reading or sound between them):
        # with the front matter off the share, the guess is surest there (2026-12-14, TRIAL-guesses.md).
        if aim is None: looks = [(TENTH, NARROW, True, alpha, 0) for alpha in order] + looks
        try:
            first = None
            if ears: self.map = EarMap(self.C[-1], self.dur, CLIP, self.hear)
            if places: self.alpha = by; self.known = Known(self.C[-1], self.dur, places, aim, front)
            else:
                for fr in PLACES[:3] if ears else ():
                    self.known = Known(self.C[-1], self.dur, aim=aim, front=front); t = self.aim(self.C[sent(fr)])
                    if t is None: continue
                    for alpha in order:
                        self.alpha = alpha; self.known = Known(self.C[-1], self.dur, aim=aim, front=front)
                        r = self.to_audio(sent(fr), anchor=True, at=t, only=True)
                        if r: first = fr; by = alpha; break
                    if first is not None:
                        # The number for this narrator, from this one place, as step 3 takes it from all of them (no new
                        # decoding): the first number in order to come under the bar round an aim may only just fit, and
                        # the minute can end before step 3 is reached.
                        s = r['sentence']; st = min(max(r['start'], 15.0), self.dur - 15.0); one = {}
                        for alpha in self.alphas:
                            self.alpha = alpha; one[alpha] = self.laid(self.window(st), self.minute(self.C[s])[0])[1]
                        by = min(one, key=one.get); self.alpha = by; break
                for fr, span, narrow_first, alpha, k in looks[done:] if first is None else ():
                    self.alpha = alpha; self.known = Known(self.C[-1], self.dur, aim=aim, front=front)
                    r = self.to_audio(aside(fr, k) if k else sent(fr), span, narrow_first=narrow_first, anchor=True); done += 1
                    if r: first = fr; by = alpha; break
                if first is not None and self.others: by = self.choose(r['sentence'], r['start'], by)
                if first is not None and self.map_bar is not None:
                    # The voice map, at the first place, by the voice and band number it goes on with.
                    self.alpha = by; st = min(max(r['start'], 15.0), self.dur - 15.0)
                    self.learn_map(self.window(st), self.minute(self.C[r['sentence']])[0])
            if not self.known.a: self.forget(); self.known.aim = None; self.pairing = False; return dict(accepted=False, out_of_time=False, found=0, alpha=1.0, rows=[], fits={}, unordered=[], voice_map=None, kept=None, aimed=aimed)
            # 2. the other places, each guessed from those found (the first, or those an earlier try kept), each kept only
            #    in order with them. Each place known stands for one of the five only: the first found for the one it was
            #    looked for at, a place an earlier try kept for the one of the five whose sentence is nearest it (its own, or
            #    one of the minute read round it), the first of them where two stand on one sentence. Where two of the five
            #    stand on one sentence (a short book, or a short chapter both move into), the second is looked for as the
            #    others are, and the order refuses it.
            had = {}
            for u in self.known.a:
                fr = first if first is not None else min((fr for fr in PLACES if fr not in had), key=lambda fr: abs(self.C[sent(fr)] - u[0]), default=None)
                if fr is not None: had[fr] = dict(sentence=int(np.searchsorted(self.C, u[0])))
            rows += [(fr, had[fr]) for fr in sorted(PLACES, key=lambda fr: fr != first) if fr in had]
            # A first place found at 10%: the others outward from it, 30%, 50%, 70%, 90%; otherwise the middle first.
            for fr in (sorted(PLACES) if first == TENTH else PLACES):
                if fr not in had: rows.append((fr, kept(fr))); tell()
            # 3. the number for this narrator: the middle fit over the places found, by every number (no new reading, no new decoding)
            found = [(fr, r['sentence']) for fr, r in rows if r]
            for alpha in self.alphas:
                self.alpha = alpha; fits = []
                for fr, s in found:
                    st = self.known.t_of(self.C[s]); R, i0, starts = self.minute(self.C[s]); fits.append(self.laid(self.window(min(max(st, 15.0), self.dur - 15.0)), R)[1])
                med[alpha] = float(np.median(fits))
            best = min(med, key=med.get); self.alpha = best; by = best
            # 4. with the number taken, the places not found get one more try, kept only in order as in 2
            for fr, r in list(rows):
                if r: continue
                r = kept(fr)
                if r: rows = [(f2, r) if f2 == fr else (f2, r2) for f2, r2 in rows]; tell()
        except OutOfTime:
            n_found = sum(1 for fr, r in rows if r); self.forget(); self.known.aim = None; self.pairing = False; ok = n_found >= NEED
            return dict(accepted=ok, out_of_time=True, found=n_found, alpha=by, rows=rows, fits=med, unordered=unordered, voice_map=self.voice_map,
                        kept=None if ok else dict(places=list(self.known.a), alpha=by, looks=done, voice_map=self.voice_map), aimed=aimed)
        n_found = sum(1 for fr, r in rows if r); self.forget(); self.known.aim = None; self.pairing = False
        return dict(accepted=n_found >= NEED, out_of_time=False, found=n_found, alpha=best, rows=rows, fits=med, unordered=unordered, voice_map=self.voice_map, kept=None, aimed=aimed)
