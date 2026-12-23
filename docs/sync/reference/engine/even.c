/* The engine's own laying: ../dtw.c's steps, another count. A stretch of sound (q: n frames) in a picture of text (r: m rows), free start
   and end in r; steps (1,1), (1,2), (2,1), and (1,0) where the q frame is quiet, (0,1) where the r row is.
   dtw.c weighs a step by the frames of both sides it passes and ends where the SUM is least, so of two paths as good the one through less of r
   wins: it leans to half speed. That is harmless when a voice's reading is laid, whose fit is close, and not with letters. Here a step weighs
   the frames of q it passes, so every path is weighed the same whatever its speed. A quiet q frame held costs half of quiet_cost (as beside
   dtw.c's step of weight 2), a quiet row passed over nothing. Returns the mean cost a frame of q.
   Built beside this file: gcc -O3 -shared -fPIC -o libeven.so even.c -lm (and ../libdtw.so from ../dtw.c). */
#include <stdlib.h>
#include <math.h>
#include <float.h>
#define BIG 1e30f
double even(const float *q, int n, const float *r, int m, int d, const unsigned char *qq, const unsigned char *rq, float quiet_cost, int *out) {
    float *C = malloc(sizeof(float) * 3 * m); unsigned char *bp = malloc((size_t)n * m); float *p2 = C, *p1 = C + m, *cur = C + 2 * m;
    for (int j = 0; j < 3 * m; j++) C[j] = BIG;
    for (int i = 0; i < n; i++) {
        const float *a = q + (size_t)i * d;
        for (int j = 0; j < m; j++) {
            const float *b = r + (size_t)j * d; float c = 0, best = BIG; unsigned char s = 9;
            for (int k = 0; k < d; k++) { float x = a[k] - b[k]; c += x * x; }
            c = sqrtf(c);
            if (i == 0) best = c;
            else {
                if (j >= 1 && p1[j - 1] + c < best) { best = p1[j - 1] + c; s = 0; }
                if (j >= 2 && p1[j - 2] + c < best) { best = p1[j - 2] + c; s = 1; }
                if (i >= 2 && j >= 1 && p2[j - 1] + 2 * c < best) { best = p2[j - 1] + 2 * c; s = 2; }
                if (qq[i] && p1[j] + 0.5f * quiet_cost < best) { best = p1[j] + 0.5f * quiet_cost; s = 3; }
                if (j >= 1 && rq[j] && cur[j - 1] < best) { best = cur[j - 1]; s = 4; }
            }
            cur[j] = best; bp[(size_t)i * m + j] = s;
        }
        float *t = p2; p2 = p1; p1 = cur; cur = t;
    }
    int j = 0; float best = FLT_MAX;
    for (int k = 0; k < m; k++) if (p1[k] < best) { best = p1[k]; j = k; }
    int i = n - 1;
    for (int k = 0; k < n; k++) out[k] = -1;
    while (i >= 0 && j >= 0) {
        if (out[i] < 0) out[i] = j;
        unsigned char s = bp[(size_t)i * m + j];
        if (s == 9) break;
        if (s == 0) { i--; j--; } else if (s == 1) { i--; j -= 2; } else if (s == 2) { out[i - 1] = j; i -= 2; j--; } else if (s == 3) i--; else j--;
    }
    for (int k = n - 2; k >= 0; k--) if (out[k] < 0) out[k] = out[k + 1];
    free(C); free(bp); return best / n;
}
/* The far search: a stretch of sound (q) in much more text (r), when the guess is poor. The same free start and end, and the steps of `even`
   (both = 0) or of ../dtw.c (both = 1). No way back is kept, so the text may be hours: each path carries where it began and where it was at
   the middle of q. After each frame of q every place that costs more than `beam` above that frame's best is dropped (0: none is).
   at: the rows of the best path at q's start, middle and end. rival: the least cost of a path whose middle is more than `apart` rows from the
   best one's. *seen counts the places worked out. Returns the best cost; both costs are for a frame of q. */
double far(const float *q, int n, const float *r, int m, int d, const unsigned char *qq, const unsigned char *rq, float quiet_cost, int both, float beam, int apart, int *at, double *rival, long long *seen) {
    float *C = malloc(sizeof(float) * 3 * m), *p2 = C, *p1 = C + m, *cur = C + 2 * m; int *W = malloc(sizeof(int) * 6 * m), *b2 = W, *b1 = W + m, *b0 = W + 2 * m, *m2 = W + 3 * m, *m1 = W + 4 * m, *m0 = W + 5 * m;
    const float one = both ? 2 : 1, fast = both ? 3 : 1, slow = both ? 3 : 2, hold = both ? quiet_cost : 0.5f * quiet_cost, pass = both ? quiet_cost : 0; long long count = 0; int half = n / 2;
    for (int j = 0; j < 3 * m; j++) C[j] = BIG;
    for (int i = 0; i < n; i++) {
        const float *a = q + (size_t)i * d; float low = BIG; int still = qq[i];
        for (int j = 0; j < m; j++) {
            float x1 = j >= 1 ? p1[j - 1] : BIG, x2 = j >= 2 ? p1[j - 2] : BIG, x3 = j >= 1 ? p2[j - 1] : BIG, x4 = still ? p1[j] : BIG, x5 = j >= 1 && rq[j] ? cur[j - 1] : BIG;
            if (i > 0 && x1 >= BIG && x2 >= BIG && x3 >= BIG && x4 >= BIG && x5 >= BIG) { cur[j] = BIG; continue; }
            const float *b = r + (size_t)j * d; float c = 0, best = BIG; int from = j, mid = -1; count++;
            for (int k = 0; k < d; k++) { float x = a[k] - b[k]; c += x * x; }
            c = sqrtf(c);
            if (i == 0) best = c;
            else {
                if (x1 + one * c < best) { best = x1 + one * c; from = b1[j - 1]; mid = m1[j - 1]; }
                if (x2 + fast * c < best) { best = x2 + fast * c; from = b1[j - 2]; mid = m1[j - 2]; }
                if (x3 + slow * c < best) { best = x3 + slow * c; from = b2[j - 1]; mid = m2[j - 1]; }
                if (x4 + hold < best) { best = x4 + hold; from = b1[j]; mid = m1[j]; }
                if (x5 + pass < best) { best = x5 + pass; from = b0[j - 1]; mid = m0[j - 1]; }
            }
            if (i >= half && mid < 0) mid = j;
            cur[j] = best; b0[j] = from; m0[j] = mid; if (best < low) low = best;
        }
        if (beam > 0) for (int j = 0; j < m; j++) if (cur[j] > low + beam) cur[j] = BIG;
        float *t = p2; p2 = p1; p1 = cur; cur = t; int *u = b2; b2 = b1; b1 = b0; b0 = u; u = m2; m2 = m1; m1 = m0; m0 = u;
    }
    int j = 0; float other = BIG;
    for (int k = 1; k < m; k++) if (p1[k] < p1[j]) j = k;
    at[0] = b1[j]; at[1] = m1[j]; at[2] = j;
    for (int k = 0; k < m; k++) if (p1[k] < other && abs(m1[k] - at[1]) > apart) other = p1[k];
    double best = p1[j]; free(C); free(W); *rival = (double)other / n; if (seen) *seen = count; return best / n;
}
