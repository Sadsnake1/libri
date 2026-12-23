"""Beads on a string: the reference, written to be read. Plain Python and numpy, slow on purpose.

The text is a string of BEADS, one for each sound of the text, each of one KIND (a small number: vowel, soft sound,
stop, sharp hiss, hushed hiss, pause). The sound is a row of FRAMES. For every frame the caller has worked out what
it would cost to sit on a bead of each kind: cost[i][k]. Low is good.

A THREADING gives every frame a bead, in order: from one frame to the next it may
    stay on the same bead,
    step to the next bead,
    or pass one bead over (pay skip[j] for the bead j it passed over) and land on the one after.
It never goes back. The best threading is the one whose frames cost least in sum.

Three ways to use it:
    thread(...)   the sound is used whole; it may begin and end on any bead (a jump: where in this text is this sound?)
    follow(...)   it begins on a given bead and only beads near where it now stands are looked at (following a reading)
    nail(...)     both ends are known: everything between them (a hole between two sure places)
    rival(...)    how much dearer is the best place elsewhere (trust)
    wormhole(...) a hole where the reading and the text differ in one place
    half_detail() two frames in one, before a search
    two_agree()   do two overlapping clips, searched apart, land on the same place (trust, the stronger sign)
"""
import numpy as np

BIG = np.float32(1e30)


def thread(cost, kind, skip):
    """cost: frames x kinds. kind: the kind of each bead. skip: the cost of passing each bead over.
    Returns (bead under each frame, mean cost a frame)."""
    cost = np.asarray(cost, np.float32); kind = np.asarray(kind); skip = np.asarray(skip, np.float32)
    n, m = len(cost), len(kind)
    D = np.empty((n, m), np.float32)          # D[i][j]: the cheapest way to have frame i on bead j
    how = np.zeros((n, m), np.int8)           # how frame i came to bead j: 0 stayed, 1 stepped, 2 passed one over
    D[0] = cost[0][kind]                      # the first frame may sit on any bead
    for i in range(1, n):
        best = D[i - 1].copy(); h = np.zeros(m, np.int8)
        step = np.concatenate([[BIG], D[i - 1][:-1]])
        better = step < best; best[better] = step[better]; h[better] = 1
        over = np.concatenate([[BIG, BIG], D[i - 1][:-2] + skip[1:-1]])
        better = over < best; best[better] = over[better]; h[better] = 2
        D[i] = best + cost[i][kind]; how[i] = h
    j = int(np.argmin(D[n - 1])); total = float(D[n - 1][j])
    out = np.empty(n, np.int32)
    for i in range(n - 1, -1, -1):
        out[i] = j
        if i > 0: j -= int(how[i][j])
    return out, total / n


def follow(cost, kind, skip, start, reach):
    """Following: begin on bead `start`; at each frame look only at beads within `reach` of where the threading stands
    (it stands on the cheapest bead of the frame before). Returns (bead under each frame, read back from the end;
    the bead it stood on at each frame with nothing known of what comes after; mean cost a frame)."""
    cost = np.asarray(cost, np.float32); kind = np.asarray(kind); skip = np.asarray(skip, np.float32)
    n, m = len(cost), len(kind)
    prev = np.full(m, BIG, np.float32); prev[start] = cost[0][kind[start]]
    how = np.zeros((n, m), np.int8); stood = np.empty(n, np.int32); stood[0] = start; c = start
    for i in range(1, n):
        lo, hi = max(0, c - reach), min(m, c + reach + 1)
        cur = np.full(m, BIG, np.float32)
        for j in range(lo, hi):
            best, h = prev[j], 0
            if j >= 1 and prev[j - 1] < best: best, h = prev[j - 1], 1
            if j >= 2 and prev[j - 2] + skip[j - 1] < best: best, h = prev[j - 2] + skip[j - 1], 2
            if best < 1e29: cur[j] = best + cost[i][kind[j]]
            how[i][j] = h
        c = lo + int(np.argmin(cur[lo:hi])); stood[i] = c; prev = cur
    j = c; total = float(prev[c]); out = np.empty(n, np.int32)
    for i in range(n - 1, -1, -1):
        out[i] = j
        if i > 0: j -= int(how[i][j])
    return out, stood, total / n


def nail(cost, kind, skip):
    """A hole between two sure places: the first frame sits on the first bead and the last frame on the last bead.
    Same moves and costs as thread(). Returns (bead under each frame, mean cost a frame), or (None, None) when the
    two ends cannot be joined."""
    cost = np.asarray(cost, np.float32); kind = np.asarray(kind); skip = np.asarray(skip, np.float32)
    n, m = len(cost), len(kind); prev = np.full(m, BIG, np.float32); prev[0] = cost[0][kind[0]]; how = np.zeros((n, m), np.int8)
    for i in range(1, n):
        best = prev.copy(); h = np.zeros(m, np.int8)
        step = np.concatenate([[BIG], prev[:-1]]); better = step < best; best[better] = step[better]; h[better] = 1
        if m > 2:
            over = np.concatenate([[BIG, BIG], prev[:-2] + skip[1:-1]]); better = over < best; best[better] = over[better]; h[better] = 2
        prev = np.where(best < 1e29, best + cost[i][kind], BIG).astype(np.float32); how[i] = h
    if prev[-1] > 1e29: return None, None
    out = np.empty(n, np.int32); j = m - 1
    for i in range(n - 1, -1, -1):
        out[i] = j
        if i > 0: j -= int(how[i][j])
    return out, float(prev[-1]) / n


def _table(cost, kind, skip):
    """The least cost of a threading that starts on the first bead with the first frame and has frame i on bead j."""
    n, m = len(cost), len(kind); F = np.full((n, m), BIG, np.float64); F[0][0] = cost[0][kind[0]]
    for i in range(1, n):
        for j in range(m):
            best = F[i - 1][j]
            if j >= 1: best = min(best, F[i - 1][j - 1])
            if j >= 2: best = min(best, F[i - 1][j - 2] + skip[j - 1])
            if best < 1e29: F[i][j] = best + cost[i][kind[j]]
    return F


def wormhole(cost, kind, skip, mode, enter, wait):
    """A hole nailed at both ends with at most ONE shortcut in it. The threading may leave the text after bead j1 at frame i1
    and come back on bead j2 at frame i2.
      mode 1: text was skipped in the reading. No waiting (i2 = i1 + 1), any bead after j1.
      mode 2: something was read that is not in the text. The frames between cost `wait` each, and it comes back on j1 + 1.
    Going through costs `enter`. Written the slow way: every shortcut is tried. Returns ((i1, j1, i2, j2) or None when the
    straight way is the cheapest, mean cost a frame). The threading is then two nailed holes, one each side."""
    cost = np.asarray(cost, np.float32); kind = np.asarray(kind); skip = np.asarray(skip, np.float32); n, m = len(cost), len(kind)
    F = _table(cost, kind, skip); B = _table(cost[::-1], kind[::-1], skip[::-1])[::-1, ::-1]; best = F[-1][-1]; worm = None
    for i1 in range(n - 1):
        for j1 in range(m - 1):
            if F[i1][j1] > 1e29: continue
            ways = [(i1 + 1, j2) for j2 in range(j1 + 1, m)] if mode == 1 else [(i2, j1 + 1) for i2 in range(i1 + 2, n)]
            for i2, j2 in ways:
                total = F[i1][j1] + enter + wait * (i2 - i1 - 1) * (mode == 2) + B[i2][j2]
                if total < best - 1e-9: best = total; worm = (i1, j1, i2, j2)
    return worm, (best / n if best < 1e29 else None)


def half_detail(cost):
    """Every two frames averaged into one, before a search or a nailing (LOOP.md, 8). Passing over a bead then costs 1.5 and a
    pause 0.5. Repeat each entry of the threading twice to get back to frames."""
    n = len(cost) // 2 * 2; return cost[:n].reshape(n // 2, 2, -1).mean(1)


def rival(cost, kind, skip, piece=740, step=370):
    """Trust by the rival. The sound is threaded on every piece of the text in turn. Returns
    (first bead of the cheapest piece, the threading on it, how much dearer the cheapest piece NOT next to it is:
    0.02 means 2%). Believe the place when that is at least 0.02."""
    m = len(kind); starts = list(range(0, max(1, m - step), step)); fits = []; outs = []
    for j0 in starts:
        out, fit = thread(cost, kind[j0:j0 + piece], skip[j0:j0 + piece]); fits.append(fit); outs.append(out)
    fits = np.array(fits); w = int(np.argmin(fits)); far = np.abs(np.arange(len(starts)) - w) >= 2
    margin = float(fits[far].min() / fits[w] - 1.0) if far.any() else 0.0
    return starts[w], outs[w], margin


def two_agree(first_a, out_a, first_b, out_b, within=5):
    """Trust by two searches. Clip B starts half a clip after clip A and was searched on its own (rival() gave each
    its piece and its threading). One moment of sound lies in both: three quarters of the way through A, one quarter
    through B. If both searches are right they put that moment on the same bead. first_a, first_b: the first bead of
    each clip's piece; out_a, out_b: the threadings. True when the two beads are within `within` of each other.
    The bench: this kept 92 to 98% of right places and believed 1 to 2 lost ones in 25 to 57, with 30 s clips. With
    the rival's 2% as well, none. Do not make the clips overlap more than half: their mistakes begin to agree."""
    n = len(out_a); return abs((first_a + int(out_a[n // 2 + n // 4])) - (first_b + int(out_b[n // 4]))) <= within


def costs_six(scores, rows):
    """The cost table from the model's scores. scores: frames x kinds, the model's score for each kind (0 to 1).
    rows: kinds x kinds, the pattern of each kind (see patterns()). The scores of the stretch are rescaled once, by the
    stretch itself (each column to mean 0 and spread 1); the cost is the distance to the kind's pattern.
    For FINDING a place the scores are first averaged over 3 frames; for timing WORDS they are not."""
    q = (scores - scores.mean(0)) / (scores.std(0) + 1e-6)
    d2 = (q * q).sum(1)[:, None] - 2 * q @ rows.T + (rows * rows).sum(1)[None]
    return np.sqrt(np.maximum(d2, 0)).astype(np.float32)


def costs_own_average(scores, average, floor=0.02):
    """The other cost, for finding: each kind judged against how high the model usually scores it in THIS audiobook.
    scores: frames x kinds, already averaged over 3 frames. average: the mean score of each kind over what has been
    heard (one 45 s clip is enough). Music that makes the model hear one kind everywhere then stops counting."""
    return (-np.log(np.clip(scores, floor, 1.0) / np.maximum(average, floor))).astype(np.float32)


def patterns(share):
    """share[k]: how often kind k occurs (by frames or by beads) in the whole text. Returns the pattern of each kind:
    a 1 in its own place, 0 elsewhere, each column rescaled once by the whole text."""
    p = np.asarray(share, float) / np.sum(share); sd = np.sqrt(p * (1 - p)) + 1e-6
    return ((np.eye(len(p)) - p[None]) / sd[None]).astype(np.float32)


def smooth3(scores):
    return np.stack([np.convolve(scores[:, c], np.ones(3, np.float32) / 3, mode='same') for c in range(scores.shape[1])], 1)
