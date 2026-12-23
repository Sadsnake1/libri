/* The hearing's inner loops: the bands of every frame by one real transform, their logarithms, and the small model. They give
   the scores core's PlainHearing gives, to a step of 256, which says what they do and is what they are checked against; Libri
   uses that one where this library does not load. */
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

enum { HOP = 320, WINDOW = 800, SIZE = 1024, HALF = SIZE / 2, BITS = 9, BINS = HALF + 1, SEEN = 23, ACROSS = 9, BESIDE = 4, KINDS = 5, PAUSE = 4, ONE = 255 };

/* The transform's window, turns and order; made anew for each call, a part of a stretch, so no two threads share one half made. */
typedef struct { float window[WINDOW], re[HALF], im[HALF], split_re[BINS], split_im[BINS]; int order[HALF]; } Turns;

static Turns *turns(void) {
    Turns *t = malloc(sizeof(Turns));
    if (!t) return t;
    for (int i = 0; i < WINDOW; i++) t->window[i] = (float)(0.54 - 0.46 * cos(2 * M_PI * i / (WINDOW - 1)));
    for (int i = 0; i < HALF; i++) { int r = 0; for (int b = 0; b < BITS; b++) r |= (i >> b & 1) << (BITS - 1 - b); t->order[i] = r; }
    /* The turns of each size one after another, so they load straight. */
    t->re[0] = 1; t->im[0] = 0;
    for (int half = 1; half < HALF; half *= 2) for (int k = 0; k < half; k++) { t->re[half + k] = (float)cos(M_PI * k / half); t->im[half + k] = (float)-sin(M_PI * k / half); }
    for (int k = 0; k < BINS; k++) { t->split_re[k] = (float)cos(2 * M_PI * k / SIZE); t->split_im[k] = (float)-sin(2 * M_PI * k / SIZE); }
    return t;
}

/* The power of each bin of SIZE real samples: a transform of half as many pairs, then taken apart. */
static void power(const Turns *t, const float *x, float *p) {
    float re[HALF], im[HALF];
    for (int i = 0; i < HALF; i++) { const int j = t->order[i]; re[i] = x[2 * j]; im[i] = x[2 * j + 1]; }
    for (int half = 1; half < HALF; half *= 2)
        for (int s = 0; s < HALF; s += 2 * half) {
            float *restrict ar = re + s, *restrict ai = im + s, *restrict br = re + s + half, *restrict bi = im + s + half;
            const float *restrict c = t->re + half, *restrict d = t->im + half;
            for (int k = 0; k < half; k++) {
                const float r = br[k] * c[k] - bi[k] * d[k], i = br[k] * d[k] + bi[k] * c[k];
                br[k] = ar[k] - r; bi[k] = ai[k] - i; ar[k] += r; ai[k] += i;
            }
        }
    for (int k = 0; k < BINS; k++) {
        const int a = k & (HALF - 1), b = (HALF - k) & (HALF - 1);
        const float er = .5f * (re[a] + re[b]), ei = .5f * (im[a] - im[b]), or = .5f * (im[a] + im[b]), oi = -.5f * (re[a] - re[b]);
        const float r = er + or * t->split_re[k] - oi * t->split_im[k], i = ei + or * t->split_im[k] + oi * t->split_re[k];
        p[k] = r * r + i * i;
    }
}

static void bands(const Turns *t, const int16_t *x, int a, int b, const float *weights, const int *from, const int *to, float *out) {
    float s[SIZE], p[BINS];
    memset(s, 0, sizeof s);
    for (int f = a; f < b; f++) {
        const int16_t *at = x + (size_t)f * HOP;
        s[0] = (f ? at[0] - .97f * at[-1] : at[0]) * t->window[0];
        for (int i = 1; i < WINDOW; i++) s[i] = (at[i] - .97f * at[i - 1]) * t->window[i];
        power(t, s, p);
        for (int k = 0; k < SEEN; k++) {
            const float *w = weights + k * BINS;
            float sum = 0;
            for (int i = from[k]; i < to[k]; i++) sum += p[i] * w[i];
            out[(size_t)f * SEEN + k] = sum;
        }
    }
}

/* One layer: `add`, and each input times its row of weights, four inputs at a time; below nothing is nothing but for the last. */
static void layer(const float *in, int ins, const float *w, int outs, float *restrict y, int last) {
    memcpy(y, w + (size_t)ins * outs, sizeof(float) * outs);
    int i = 0;
    for (; i + 4 <= ins; i += 4) {
        const float a = in[i], b = in[i + 1], c = in[i + 2], d = in[i + 3];
        const float *restrict p = w + (size_t)i * outs, *restrict q = p + outs, *restrict r = q + outs, *restrict s = r + outs;
        for (int o = 0; o < outs; o++) y[o] += a * p[o] + b * q[o] + c * r[o] + d * s[o];
    }
    for (; i < ins; i++) { const float a = in[i]; const float *restrict p = w + (size_t)i * outs; for (int o = 0; o < outs; o++) y[o] += a * p[o]; }
    if (!last) for (int o = 0; o < outs; o++) y[o] = y[o] < 0 ? 0 : y[o];
}

static void model(const float *g, int n, int from, int a, int b, const float *m, const int *sizes, int layers, float *room, int8_t *out) {
    const int ins = SEEN * ACROSS;
    const float *sd = m + ins;
    for (int f = a; f < b; f++) {
        float *x = room;
        for (int k = 0; k < ACROSS; k++) {
            int at = from + f + k - BESIDE;
            at = at < 0 ? 0 : at >= n ? n - 1 : at;
            const float *s = g + (size_t)at * SEEN;
            for (int i = 0, to = k * SEEN; i < SEEN; i++) x[to + i] = (s[i] - m[to + i]) / sd[to + i];
        }
        const float *w = sd + ins;
        for (int l = 0; l < layers; l++) { layer(x, sizes[l], w, sizes[l + 1], x + sizes[l], l == layers - 1); w += (size_t)(sizes[l] + 1) * sizes[l + 1]; x += sizes[l]; }
        /* The model's sixth class is the pause; its fifth is one with the sharp ones and not kept. */
        for (int k = 0; k < KINDS; k++) { float v = x[k == PAUSE ? 5 : k]; v = v < 0 ? 0 : v > 1 ? 1 : v; out[(size_t)f * KINDS + k] = (int8_t)(int)(v * ONE + .5f); }
    }
}

#define TAKE(a) (*env)->GetPrimitiveArrayCritical(env, a, 0)
#define GIVE(a, p, how) (*env)->ReleasePrimitiveArrayCritical(env, a, p, how)

JNIEXPORT void JNICALL Java_libri_app_audio_FastHearing_bands(JNIEnv *env, jobject self, jshortArray x, jint a, jint b, jfloatArray weights, jintArray from, jintArray to, jfloatArray out) {
    (void)self;
    Turns *t = turns();
    if (!t) return;
    void *px = TAKE(x), *pw = TAKE(weights), *pf = TAKE(from), *pt = TAKE(to), *po = TAKE(out);
    if (px && pw && pf && pt && po) bands(t, px, a, b, pw, pf, pt, po);
    if (po) GIVE(out, po, 0);
    if (pt) GIVE(to, pt, JNI_ABORT);
    if (pf) GIVE(from, pf, JNI_ABORT);
    if (pw) GIVE(weights, pw, JNI_ABORT);
    if (px) GIVE(x, px, JNI_ABORT);
    free(t);
}

JNIEXPORT void JNICALL Java_libri_app_audio_FastHearing_even(JNIEnv *env, jobject self, jfloatArray e, jint n, jint band, jdouble floor, jint round) {
    (void)self;
    double *sum = malloc(sizeof(double) * ((size_t)n + 1));
    float *p = sum ? TAKE(e) : NULL;
    if (p) {
        float *q = p + band;
        sum[0] = 0;
        for (int f = 0; f < n; f++) { const float v = logf((float)(q[(size_t)f * SEEN] + floor)); q[(size_t)f * SEEN] = v; sum[f + 1] = sum[f] + v; }
        for (int f = 0; f < n; f++) { const int lo = f > round ? f - round : 0, hi = f + round < n ? f + round : n; q[(size_t)f * SEEN] -= (float)((sum[hi] - sum[lo]) / (hi - lo)); }
        GIVE(e, p, 0);
    }
    free(sum);
}

JNIEXPORT void JNICALL Java_libri_app_audio_FastHearing_model(JNIEnv *env, jobject self, jfloatArray g, jint n, jint from, jint a, jint b, jfloatArray m, jintArray sizes, jbyteArray out) {
    (void)self;
    const int layers = (*env)->GetArrayLength(env, sizes) - 1;
    void *ps = TAKE(sizes);
    size_t all = 0;
    if (ps) for (int l = 0; l <= layers; l++) all += (size_t)((int *)ps)[l];
    float *room = ps ? malloc(sizeof(float) * all) : NULL;
    void *pg = TAKE(g), *pm = TAKE(m), *po = TAKE(out);
    if (room && pg && pm && po) model(pg, n, from, a, b, pm, ps, layers, room, po);
    if (po) GIVE(out, po, 0);
    if (pm) GIVE(m, pm, JNI_ABORT);
    if (pg) GIVE(g, pg, JNI_ABORT);
    if (ps) GIVE(sizes, ps, JNI_ABORT);
    free(room);
}
