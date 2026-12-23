/* The bead layings, fast. beads_ref.py says what they do and is what they are checked against (beads_check.py).
   cost[i * K + kind[j]]: frame i on a bead of that kind. skip[j]: the price of passing bead j over.
     beads_thread   the sound used whole, the text free at both ends; out[i]: the bead under frame i. n * m bytes.
     beads_cost     the same laying's mean cost alone, two rows held: for a search, which reads back only the piece it chose.
     beads_follow   from bead `start`, looking `reach` beads either side of where it stands; live[i]: where it stood at frame i with
                    nothing known of what follows; out[i]: read back from the end. n * (2 reach + 1) bytes. */
#include <float.h>
#include <stdlib.h>
#ifdef __AVX2__
#include <immintrin.h>
#elif defined(__aarch64__) && !defined(BEADS_PLAIN)
#include <arm_neon.h>
#define LOOK(k) ((k) * 0x04040404 + 0x03020100)                       /* where in a table of floats the four bytes of number k stand */
#endif
#ifndef LOOK
#define LOOK(k) (k)
#endif
#define FAR 1e30f

static int cheapest(const float *v, int m) { int j = 0; for (int k = 1; k < m; k++) if (v[k] < v[j]) j = k; return j; }

double beads_thread(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int *out) {
    float *was = malloc(sizeof(float) * m), *now = malloc(sizeof(float) * m), *t; unsigned char *how = malloc((size_t)n * m);
    for (int j = 0; j < m; j++) was[j] = cost[kind[j]];
    for (int i = 1; i < n; i++) {
        const float *c = cost + (size_t)i * K; unsigned char *h = how + (size_t)i * m;
        for (int j = 0; j < m; j++) {
            float best = was[j]; unsigned char s = 0;
            if (j >= 1 && was[j - 1] < best) { best = was[j - 1]; s = 1; }
            if (j >= 2 && was[j - 2] + skip[j - 1] < best) { best = was[j - 2] + skip[j - 1]; s = 2; }
            now[j] = best + c[kind[j]]; h[j] = s;
        }
        t = was; was = now; now = t;
    }
    int j = cheapest(was, m); double total = was[j];
    for (int i = n - 1; i >= 0; i--) { out[i] = j; if (i) j -= how[(size_t)i * m + j]; }
    free(was); free(now); free(how); return total / n;
}

/* Eight beads at a time where the machine can (AVX2; four on a phone, NEON): additions and least-of only, in the plain
   order, so the sum is the same to the last bit. K is 8 or less there. */
double beads_cost(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip) {
    float *was = malloc(sizeof(float) * m), *now = malloc(sizeof(float) * m), *t; int *k32 = malloc(sizeof(int) * m);
    for (int j = 0; j < m; j++) { k32[j] = LOOK(kind[j]); was[j] = cost[kind[j]]; }
    for (int i = 1; i < n; i++) {
        const float *c = cost + (size_t)i * K; int j = 2;
        now[0] = was[0] + c[kind[0]];
        if (m > 1) now[1] = (was[0] < was[1] ? was[0] : was[1]) + c[kind[1]];
#ifdef __AVX2__
        if (K <= 8) {
            float eight[8] = {0}; for (int k = 0; k < K; k++) eight[k] = c[k];
            const __m256 table = _mm256_loadu_ps(eight);
            for (; j + 8 <= m; j += 8) {
                __m256 best = _mm256_min_ps(_mm256_loadu_ps(was + j - 1), _mm256_loadu_ps(was + j)), over = _mm256_add_ps(_mm256_loadu_ps(was + j - 2), _mm256_loadu_ps(skip + j - 1));
                _mm256_storeu_ps(now + j, _mm256_add_ps(_mm256_min_ps(over, best), _mm256_permutevar8x32_ps(table, _mm256_loadu_si256((const __m256i *)(k32 + j)))));
            }
        }
#elif defined(__ARM_NEON) && !defined(BEADS_PLAIN)
        if (K <= 8) {
            float eight[8] = {0}; for (int k = 0; k < K; k++) eight[k] = c[k];
            const uint8x16x2_t table = vld1q_u8_x2((const uint8_t *)eight);
            for (; j + 4 <= m; j += 4) {
                const float32x4_t best = vminq_f32(vld1q_f32(was + j - 1), vld1q_f32(was + j)), over = vaddq_f32(vld1q_f32(was + j - 2), vld1q_f32(skip + j - 1));
                vst1q_f32(now + j, vaddq_f32(vminq_f32(over, best), vreinterpretq_f32_u8(vqtbl2q_u8(table, vreinterpretq_u8_s32(vld1q_s32(k32 + j))))));
            }
        }
#endif
        for (; j < m; j++) {
            float best = was[j - 1] < was[j] ? was[j - 1] : was[j], over = was[j - 2] + skip[j - 1];
            now[j] = (over < best ? over : best) + c[kind[j]];
        }
        t = was; was = now; now = t;
    }
    double total = was[cheapest(was, m)]; free(was); free(now); free(k32); return total / n;
}

double beads_follow(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int reach, int start, int *out, int *live) {
    const int wide = 2 * reach + 1; float *was = malloc(sizeof(float) * m), *now = malloc(sizeof(float) * m), *t; unsigned char *how = malloc((size_t)n * wide); int *from = malloc(sizeof(int) * n);
    for (int j = 0; j < m; j++) was[j] = now[j] = FAR;
    int at = start, lo0 = start, hi0 = start + 1; was[start] = cost[kind[start]]; live[0] = start; from[0] = start;
    for (int i = 1; i < n; i++) {
        const float *c = cost + (size_t)i * K; unsigned char *h = how + (size_t)i * wide; const int lo = at - reach < 0 ? 0 : at - reach, hi = at + reach + 1 > m ? m : at + reach + 1; int best_j = lo; from[i] = lo;
        for (int j = lo; j < hi; j++) {
            float best = was[j]; unsigned char s = 0;
            if (j >= 1 && was[j - 1] < best) { best = was[j - 1]; s = 1; }
            if (j >= 2 && was[j - 2] + skip[j - 1] < best) { best = was[j - 2] + skip[j - 1]; s = 2; }
            now[j] = best < 1e29f ? best + c[kind[j]] : FAR; h[j - lo] = s; if (now[j] < now[best_j]) best_j = j;
        }
        for (int j = lo0; j < hi0; j++) was[j] = FAR;                       /* the row about to be written again is empty but for its own beads */
        lo0 = lo; hi0 = hi; at = live[i] = best_j; t = was; was = now; now = t;
    }
    int j = at; double total = was[at];
    for (int i = n - 1; i >= 0; i--) { out[i] = j; if (i) j -= how[(size_t)i * wide + (j - from[i])]; }
    free(was); free(now); free(how); free(from); return total / n;
}

/* Following for as long as the sound lasts: beads_follow, but what is under a frame is read back from `ahead` frames past it (settled `step` frames
   at a time), so only that many rows are kept, and each `step` frames the least sum is taken off every one, so the sums never grow past a float.
   live: the bead it stood on with nothing known of what comes. */
void beads_walk(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int reach, int start, int ahead, int step, int *out, int *live) {
    const int wide = 2 * reach + 1, rows = ahead + step; float *was = malloc(sizeof(float) * m), *now = malloc(sizeof(float) * m), *t; unsigned char *how = malloc((size_t)rows * wide); int *from = malloc(sizeof(int) * rows);
    for (int j = 0; j < m; j++) was[j] = now[j] = FAR;
    int at = start, lo0 = start, hi0 = start + 1, done = 0; was[start] = cost[kind[start]]; live[0] = start; from[0] = start;
    for (int i = 0; i < n; i++) {
        if (i) {
            const float *c = cost + (size_t)i * K; unsigned char *h = how + (size_t)(i % rows) * wide; const int lo = at - reach < 0 ? 0 : at - reach, hi = at + reach + 1 > m ? m : at + reach + 1; int best_j = lo; from[i % rows] = lo;
            for (int j = lo; j < hi; j++) {
                float best = was[j]; unsigned char s = 0;
                if (j >= 1 && was[j - 1] < best) { best = was[j - 1]; s = 1; }
                if (j >= 2 && was[j - 2] + skip[j - 1] < best) { best = was[j - 2] + skip[j - 1]; s = 2; }
                now[j] = best < 1e29f ? best + c[kind[j]] : FAR; h[j - lo] = s; if (now[j] < now[best_j]) best_j = j;
            }
            for (int j = lo0; j < hi0; j++) was[j] = FAR;
            lo0 = lo; hi0 = hi; at = live[i] = best_j; t = was; was = now; now = t;
            if (i % step == 0) { const float least = was[at]; for (int j = lo; j < hi; j++) if (was[j] < 1e29f) was[j] -= least; }
        }
        if (i == n - 1 || i + 1 == done + rows) {                           /* read back from here: settle the oldest step of it, or at the end all of it */
            const int settled = i == n - 1 ? n : done + step; int j = at;
            for (int b = i; b >= done; b--) { if (b < settled) out[b] = j; if (b > done) j -= how[(size_t)(b % rows) * wide + (j - from[b % rows])]; }
            done = settled;
        }
    }
    free(was); free(now); free(how); free(from);
}

/* One clip threaded on some pieces of a text: pieces of `piece` beads (2,048 at most), a new one each `step`, those numbered in which[0 .. count - 1]. For each its cost a frame (as beads_cost
   gives it) and the bead of the text under three of its frames, marks[0] < marks[1] < marks[2]: carried along with the sums, so nothing is read back.
   The first two share a number, eleven bits each. Ties fall as in beads_thread. */
void beads_pieces(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int piece, int step, int count, const int *which, const int *marks, float *fits, int *under) {
    float *was = malloc(sizeof(float) * piece), *now = malloc(sizeof(float) * piece), *t; int *k32 = malloc(sizeof(int) * piece), *lab[2], *next[2], *u;
    for (int q = 0; q < 2; q++) { lab[q] = malloc(sizeof(int) * piece); next[q] = malloc(sizeof(int) * piece); }
    for (int w = 0; w < count; w++) {
        const int a = which[w] * step, size = a + piece > m ? m - a : piece; const unsigned char *kd = kind + a; const float *sk = skip + a; int on = 0;
        for (int j = 0; j < size; j++) { k32[j] = LOOK(kd[j]); was[j] = cost[kd[j]]; }
        for (int i = 0; i < n; i++) {
            if (i) {
                const float *c = cost + (size_t)i * K; int j = 0;
                for (; j < size && j < 2; j++) {
                    float best = was[j]; int from = j; if (j >= 1 && was[j - 1] < best) { best = was[j - 1]; from = j - 1; }
                    now[j] = best + c[kd[j]]; for (int q = 0; q < on; q++) next[q][j] = lab[q][from];
                }
#ifdef __AVX2__
                if (K <= 8) {
                    float eight[8] = {0}; for (int k = 0; k < K; k++) eight[k] = c[k];
                    const __m256 table = _mm256_loadu_ps(eight);
                    for (; j + 8 <= size; j += 8) {
                        const __m256 stay = _mm256_loadu_ps(was + j), one = _mm256_loadu_ps(was + j - 1), two = _mm256_add_ps(_mm256_loadu_ps(was + j - 2), _mm256_loadu_ps(sk + j - 1)), b1 = _mm256_min_ps(one, stay);
                        _mm256_storeu_ps(now + j, _mm256_add_ps(_mm256_min_ps(two, b1), _mm256_permutevar8x32_ps(table, _mm256_loadu_si256((const __m256i *)(k32 + j)))));
                        if (on) {
                            const __m256 m1 = _mm256_cmp_ps(one, stay, _CMP_LT_OQ), m2 = _mm256_cmp_ps(two, b1, _CMP_LT_OQ);
                            for (int q = 0; q < on; q++) {
                                const float *l = (const float *)(lab[q] + j);
                                _mm256_storeu_ps((float *)(next[q] + j), _mm256_blendv_ps(_mm256_blendv_ps(_mm256_loadu_ps(l), _mm256_loadu_ps(l - 1), m1), _mm256_loadu_ps(l - 2), m2));
                            }
                        }
                    }
                }
#elif defined(__ARM_NEON) && !defined(BEADS_PLAIN)
                if (K <= 8) {
                    float eight[8] = {0}; for (int k = 0; k < K; k++) eight[k] = c[k];
                    const uint8x16x2_t table = vld1q_u8_x2((const uint8_t *)eight);
                    for (; j + 4 <= size; j += 4) {
                        const float32x4_t stay = vld1q_f32(was + j), one = vld1q_f32(was + j - 1), two = vaddq_f32(vld1q_f32(was + j - 2), vld1q_f32(sk + j - 1)), b1 = vminq_f32(one, stay);
                        vst1q_f32(now + j, vaddq_f32(vminq_f32(two, b1), vreinterpretq_f32_u8(vqtbl2q_u8(table, vreinterpretq_u8_s32(vld1q_s32(k32 + j))))));
                        if (on) {
                            const uint32x4_t m1 = vcltq_f32(one, stay), m2 = vcltq_f32(two, b1);
                            for (int q = 0; q < on; q++) { const int *l = lab[q] + j; vst1q_s32(next[q] + j, vbslq_s32(m2, vld1q_s32(l - 2), vbslq_s32(m1, vld1q_s32(l - 1), vld1q_s32(l)))); }
                        }
                    }
                }
#endif
                for (; j < size; j++) {
                    float best = was[j]; int from = j; if (was[j - 1] < best) { best = was[j - 1]; from = j - 1; } if (was[j - 2] + sk[j - 1] < best) { best = was[j - 2] + sk[j - 1]; from = j - 2; }
                    now[j] = best + c[kd[j]]; for (int q = 0; q < on; q++) next[q][j] = lab[q][from];
                }
                t = was; was = now; now = t; for (int q = 0; q < on; q++) { u = lab[q]; lab[q] = next[q]; next[q] = u; }
            }
            if (i == marks[0]) { for (int j = 0; j < size; j++) lab[0][j] = j; on = 1; }
            if (i == marks[1]) for (int j = 0; j < size; j++) lab[0][j] |= j << 11;
            if (i == marks[2]) { for (int j = 0; j < size; j++) lab[1][j] = j; on = 2; }
        }
        const int best = cheapest(was, size); fits[w] = was[best] / n; under[3 * w] = a + (lab[0][best] & 2047); under[3 * w + 1] = a + (lab[0][best] >> 11); under[3 * w + 2] = a + lab[1][best];
    }
    free(was); free(now); free(k32); for (int q = 0; q < 2; q++) { free(lab[q]); free(next[q]); }
}

/* The cost of one clip on every piece, and nothing else: a third of the time of beads_pieces. */
void beads_fits(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int piece, int step, int count, float *fits) {
    for (int w = 0; w < count; w++) { const int a = w * step; fits[w] = (float)beads_cost(cost, n, kind + a, a + piece > m ? m - a : piece, K, skip + a); }
}

/* Nailed at both ends: frame 0 on bead 0, the last frame on the last bead, every frame between threaded as in beads_thread. The table of a small hole is
   kept; a larger one is halved at its middle frame, where the least of the ways in and the ways out meet, and each half is a hole again. So no table over
   `most` bytes is ever held, for twice the work. The least is taken off the sums as they go, so they never grow past a float. Returns 0 when the ends
   cannot be joined. */
static void ways(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, int back, float *was, float *now) {
    /* the least cost of coming from the first frame on the first bead to the last frame on every bead; back: the same, walked from the last corner */
    const long long end = (long long)n - 1; float *first = was, *t; for (int j = 0; j < m; j++) was[j] = FAR;
    was[0] = cost[(back ? end : 0) * K + kind[back ? m - 1 : 0]];
    for (int i = 1; i < n; i++) {
        const float *c = cost + (back ? end - i : (long long)i) * K; float least = FAR; const int hi = 2LL * i + 1 < m ? 2 * i + 1 : m;
        for (int j = 0; j < hi; j++) {
            float best = was[j]; if (j >= 1 && was[j - 1] < best) best = was[j - 1];
            if (j >= 2) { const float over = was[j - 2] + skip[back ? m - j : j - 1]; if (over < best) best = over; }
            now[j] = best < 1e29f ? best + c[kind[back ? m - 1 - j : j]] : FAR; if (now[j] < least) least = now[j];
        }
        for (int j = hi; j < m; j++) now[j] = FAR;
        if (i % 64 == 0 && least < 1e29f) for (int j = 0; j < hi; j++) if (now[j] < 1e29f) now[j] -= least;
        t = was; was = now; now = t;
    }
    if (was != first) for (int j = 0; j < m; j++) first[j] = was[j];
}
int beads_nail(const float *cost, int n, const unsigned char *kind, int m, int K, const float *skip, long long most, int *out) {
    if (n < 1 || m < 1 || m - 1 > 2LL * (n - 1) || (n == 1 && m > 1)) return 0;
    if (m == 1) { for (int i = 0; i < n; i++) out[i] = 0; return 1; }
    if ((long long)n * m <= most || n < 4) {
        float *was = malloc(sizeof(float) * m), *now = malloc(sizeof(float) * m), *t; unsigned char *how = malloc((size_t)n * m); for (int j = 0; j < m; j++) was[j] = FAR;
        was[0] = cost[kind[0]];
        for (int i = 1; i < n; i++) {
            const float *c = cost + (size_t)i * K; unsigned char *h = how + (size_t)i * m; float least = FAR;
            for (int j = 0; j < m; j++) {
                float best = was[j]; unsigned char s = 0; if (j >= 1 && was[j - 1] < best) { best = was[j - 1]; s = 1; } if (j >= 2 && was[j - 2] + skip[j - 1] < best) { best = was[j - 2] + skip[j - 1]; s = 2; }
                now[j] = best < 1e29f ? best + c[kind[j]] : FAR; h[j] = s; if (now[j] < least) least = now[j];
            }
            if (i % 64 == 0) for (int j = 0; j < m; j++) if (now[j] < 1e29f) now[j] -= least;
            t = was; was = now; now = t;
        }
        const int ok = was[m - 1] < 1e29f; int j = m - 1; for (int i = n - 1; i >= 0; i--) { out[i] = j; if (i) j -= how[(size_t)i * m + j]; } free(was); free(now); free(how); return ok;
    }
    const int h = n / 2; float *in = malloc(sizeof(float) * m), *on = malloc(sizeof(float) * m), *spare = malloc(sizeof(float) * m); float best = FAR; int a = -1, b = -1;
    ways(cost, h, kind, m, K, skip, 0, in, spare); ways(cost + (size_t)h * K, n - h, kind, m, K, skip, 1, on, spare);
    for (int j = 0; j < m; j++) if (in[j] < 1e29f) for (int s = 0; s <= 2 && j + s < m; s++) { const float o = on[m - 1 - j - s], sum = in[j] + o + (s == 2 ? skip[j + 1] : 0); if (o < 1e29f && sum < best) { best = sum; a = j; b = j + s; } }
    free(in); free(on); free(spare); if (a < 0) return 0;
    if (!beads_nail(cost, h, kind, a + 1, K, skip, most, out) || !beads_nail(cost + (size_t)h * K, n - h, kind + b, m - b, K, skip + b, most, out + h)) return 0;
    for (int i = h; i < n; i++) out[i] += b;
    return 1;
}
