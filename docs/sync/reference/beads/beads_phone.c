/* How long pairing takes on a phone (LOOP.md, L2), apart from any app: a program run from adb's shell. It does the same amount of work as beads_map.py does
   for a book, on made numbers; how much is told by beads_l2.py. The places mean nothing here, only the seconds.

     beads_phone THREADS HOURS BEADS CLIPS SCOUTED WHOLE [sound file]
       CLIPS all clips; SCOUTED the scouts' clips; WHOLE clips laid on the whole text besides those
     beads_phone check      the fast laying against the plain one, bit for bit

   Built with the NDK:  aarch64-linux-android30-clang -O3 -o beads_phone beads_phone.c -lm -lmediandk */
#define beads_thread plain_thread
#define beads_cost plain_cost
#define beads_follow plain_follow
#define beads_walk plain_walk
#define beads_pieces plain_pieces
#define beads_fits plain_fits
#define beads_nail plain_nail
#define cheapest plain_cheapest
#define ways plain_ways
#define BEADS_PLAIN
#include "beads.c"
#undef BEADS_PLAIN
#undef LOOK
#undef FAR
#undef beads_thread
#undef beads_cost
#undef beads_follow
#undef beads_walk
#undef beads_pieces
#undef beads_fits
#undef beads_nail
#undef cheapest
#undef ways
#include "beads.c"
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#ifdef __ANDROID__
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#endif
enum { CLIP = 2248, STEP = 1124, HALF = 554, K = 5, FEW = 80, NEAR_BY = 5, ASKED = 40, FFT = 1024, BANDS = 20 };
static double now_s(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
static float some(unsigned *s) { *s = *s * 1664525u + 1013904223u; return (*s >> 8) / 16777216.0f; }

/* jobs shared out among threads */
typedef void (*job)(int i, void *with);
typedef struct { job f; void *with; int n, next; pthread_mutex_t m; } heap;
static void *worker(void *p) { heap *h = p; for (;;) { pthread_mutex_lock(&h->m); const int i = h->next++; pthread_mutex_unlock(&h->m); if (i >= h->n) return 0; h->f(i, h->with); } }
static double share(int threads, int n, job f, void *with) {
    heap h = {f, with, n, 0, PTHREAD_MUTEX_INITIALIZER}; pthread_t t[16]; const double a = now_s(); for (int k = 0; k < threads; k++) pthread_create(t + k, 0, worker, &h); for (int k = 0; k < threads; k++) pthread_join(t[k], 0); return now_s() - a;
}

/* the text and one clip, made up */
static unsigned char *kind; static float *skip, *light, *full, *half; static int beads, pieces;
static void make(int m) {
    unsigned s = 7; beads = m; pieces = m > HALF ? (m - HALF + HALF - 1) / HALF : 1; kind = malloc(m); skip = malloc(4 * m); light = malloc(4 * m); full = malloc(4 * CLIP * K); half = malloc(4 * CLIP / 2 * K);
    for (int j = 0; j < m; j++) { kind[j] = (unsigned char)(some(&s) * K); skip[j] = kind[j] == 4 ? .5f : 3; light[j] = kind[j] == 4 ? .5f : 1.5f; }
    for (int i = 0; i < CLIP * K; i++) full[i] = some(&s) * 3;
    for (int i = 0; i < CLIP / 2 * K; i++) half[i] = some(&s) * 3;
}
static void fits_half(int i, void *w) { float *f = malloc(4 * pieces); beads_fits(half, CLIP / 2, kind, beads, K, light, 2 * HALF, HALF, pieces, f); free(f); }
static void fits_full(int i, void *w) { float *f = malloc(4 * pieces); beads_fits(full, CLIP, kind, beads, K, skip, 2 * HALF, HALF, pieces, f); free(f); }
static void lay(int count, int fine) {
    int *at = malloc(4 * count), *u = malloc(12 * count), n = fine ? CLIP : CLIP / 2, marks[3] = {n / 4, n / 2, n / 2 + n / 4}; float *f = malloc(4 * count); for (int q = 0; q < count; q++) at[q] = (int)((long long)q * (pieces - 1) / count);
    for (int c = 0; c < 2; c++) beads_pieces(fine ? full : half, n, kind, beads, K, fine ? skip : light, 2 * HALF, HALF, count, at, marks, f, u);
    free(at); free(u); free(f);
}
static void few_half(int i, void *w) { lay(FEW < pieces ? FEW : pieces, 0); }
static void few_both(int i, void *w) { few_half(i, w); lay(FEW < pieces ? FEW : pieces, 1); }
static void near_both(int i, void *w) { lay(NEAR_BY < pieces ? NEAR_BY : pieces, 0); lay(NEAR_BY < pieces ? NEAR_BY : pieces, 1); }
static void nailed(int i, void *w) { int out[STEP / 2]; beads_nail(half, STEP / 2, kind, HALF / 2, K, light, 4 << 20, out); }

/* hearing: 23 numbers a frame from a transform of 1,024, and the model of 207, 128, 64, 6 */
static float turn[FFT], *layer[3]; static const int size[4] = {207, 128, 64, 6};
static void transform(float *re, float *im) {
    for (int i = 1, j = 0; i < FFT; i++) { int b = FFT >> 1; for (; j & b; b >>= 1) j ^= b; j ^= b; if (i < j) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; } }
    for (int len = 2; len <= FFT; len <<= 1) for (int i = 0; i < FFT; i += len) for (int k = 0; k < len / 2; k++) {
        const float c = turn[2 * (k * (FFT / len))], s = -turn[2 * (k * (FFT / len)) + 1], x = re[i + k + len / 2] * c - im[i + k + len / 2] * s, y = re[i + k + len / 2] * s + im[i + k + len / 2] * c;
        re[i + k + len / 2] = re[i + k] - x; im[i + k + len / 2] = im[i + k] - y; re[i + k] += x; im[i + k] += y;
    }
}
static void hear_minute(int m, void *w) {
    unsigned s = m; static __thread float g[3000][23]; float re[FFT], im[FFT], in[207], out[128]; volatile float keep = 0;
    for (int f = 0; f < 3000; f++) {
        for (int i = 0; i < FFT; i++) { re[i] = i < 800 ? some(&s) - .5f : 0; im[i] = 0; }
        transform(re, im); float sum[23] = {0}; for (int i = 1; i < 480; i++) { const float p = re[i] * re[i] + im[i] * im[i]; const int b = i * BANDS / 480; sum[b] += p * .5f; sum[b + 1 < BANDS ? b + 1 : b] += p * .5f; sum[i < 64 ? 20 : i < 256 ? 21 : 22] += p; }
        for (int k = 0; k < 23; k++) g[f][k] = logf(sum[k] + 1e-3f);
    }
    for (int f = 4; f < 2996; f++) {
        memcpy(in, g[f - 4], sizeof in); const float *x = in; float a[128], b[128];
        for (int l = 0; l < 3; l++) {
            float *y = l & 1 ? b : a; memset(y, 0, 4 * size[l + 1]); for (int i = 0; i < size[l]; i++) { const float v = x[i], *r = layer[l] + i * size[l + 1]; for (int j = 0; j < size[l + 1]; j++) y[j] += v * r[j]; }
            for (int j = 0; j < size[l + 1]; j++) if (y[j] < 0) y[j] = 0;
            x = y;
        }
        out[0] = x[0]; keep += out[0];
    }
}

/* unpacking with the phone's own decoder, to one channel at 16 kHz; each thread its own stretch of the file */
#ifdef __ANDROID__
typedef struct { const char *path; int parts; long long us; double heard[16]; } sound;
static void unpack(int part, void *w) {
    sound *s = w; const int fd = open(s->path, O_RDONLY); struct stat st; if (fd < 0 || fstat(fd, &st)) { fprintf(stderr, "no such sound file\n"); exit(1); }
    AMediaExtractor *x = AMediaExtractor_new(); if (AMediaExtractor_setDataSourceFd(x, fd, 0, st.st_size) != AMEDIA_OK) { fprintf(stderr, "the sound file cannot be opened\n"); exit(1); }
    AMediaFormat *f = 0; const char *mime = ""; for (size_t t = 0; t < AMediaExtractor_getTrackCount(x); t++) { f = AMediaExtractor_getTrackFormat(x, t); AMediaFormat_getString(f, AMEDIAFORMAT_KEY_MIME, &mime); if (!strncmp(mime, "audio/", 6)) { AMediaExtractor_selectTrack(x, t); break; } }
    int rate = 44100, channels = 2; AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate); AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &channels);
    AMediaCodec *c = AMediaCodec_createDecoderByType(mime); AMediaCodec_configure(c, f, 0, 0, 0); AMediaCodec_start(c); const long long from = s->us / s->parts * part, to = s->us / s->parts * (part + 1); AMediaExtractor_seekTo(x, from, AMEDIAEXTRACTOR_SEEK_CLOSEST_SYNC);
    int fed = 0, done = 0; double kept = 0, at = 0; float sum = 0; int n = 0; volatile float keep = 0;
    while (!done) {
        if (!fed) { const ssize_t i = AMediaCodec_dequeueInputBuffer(c, 2000); if (i >= 0) { size_t room; uint8_t *b = AMediaCodec_getInputBuffer(c, i, &room); const long long t = AMediaExtractor_getSampleTime(x); const ssize_t got = t < 0 || t >= to ? -1 : AMediaExtractor_readSampleData(x, b, room); if (got < 0) { AMediaCodec_queueInputBuffer(c, i, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM); fed = 1; } else { AMediaCodec_queueInputBuffer(c, i, 0, got, t, 0); AMediaExtractor_advance(x); } } }
        AMediaCodecBufferInfo o; const ssize_t i = AMediaCodec_dequeueOutputBuffer(c, &o, 2000); if (i < 0) continue;
        size_t room; const short *b = (const short *)(AMediaCodec_getOutputBuffer(c, i, &room) + o.offset);
        for (int k = 0; k + channels <= o.size / 2; k += channels) { float v = 0; for (int q = 0; q < channels; q++) v += b[k + q]; sum += v; n++; at += 16000; if (at >= rate) { at -= rate; keep += sum / n; sum = 0; n = 0; kept++; } }
        done = o.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM; AMediaCodec_releaseOutputBuffer(c, i, 0);
    }
    s->heard[part] = kept / 16000; AMediaCodec_stop(c); AMediaCodec_delete(c); AMediaExtractor_delete(x); close(fd);
}
#endif

static int check(void) {
    unsigned s = 3; int bad = 0;
    for (int r = 0; r < 300; r++) {
        const int n = 1 + (int)(some(&s) * 120), m = 1 + (int)(some(&s) * 900), piece = 2 + 2 * (int)(some(&s) * 60), step = piece / 2, count = m > step ? (m - 1) / step : 1; float *c = malloc(4 * n * K), *k = malloc(4 * m), *f = malloc(4 * count), *g = malloc(4 * count); unsigned char *d = malloc(m); int *at = malloc(4 * count), *u = calloc(3 * count, 4), *v = calloc(3 * count, 4), marks[3] = {n / 4, n / 2, n / 2 + n / 4};
        for (int i = 0; i < n * K; i++) c[i] = some(&s) * 3;
        for (int j = 0; j < m; j++) { d[j] = (unsigned char)(some(&s) * K); k[j] = some(&s) * 3; }
        for (int i = 0; i < count; i++) at[i] = i;
        bad += beads_cost(c, n, d, m, K, k) != plain_cost(c, n, d, m, K, k); beads_pieces(c, n, d, m, K, k, piece, step, count, at, marks, f, u); plain_pieces(c, n, d, m, K, k, piece, step, count, at, marks, g, v); bad += memcmp(f, g, 4 * count) || memcmp(u, v, 12 * count);
        beads_fits(c, n, d, m, K, k, piece, step, count, g); bad += memcmp(f, g, 4 * count) != 0; free(c); free(k); free(f); free(g); free(d); free(at); free(u); free(v);
    }
    printf("the fast laying against the plain one: %s, 300 made cases\n", bad ? "THEY DIFFER" : "the same to the last bit"); return bad != 0;
}
int main(int n, char **a) {
    if (n > 1 && !strcmp(a[1], "check")) return check();
    if (n < 7) { fprintf(stderr, "beads_phone THREADS HOURS BEADS CLIPS SCOUTED WHOLE [sound file]\n"); return 2; }
    const int threads = atoi(a[1]), clips = atoi(a[4]), scouted = atoi(a[5]), whole = atoi(a[6]); const double hours = atof(a[2]); unsigned s = 5; make(atoi(a[3]));
    for (int i = 0; i < FFT; i++) { turn[i] = i & 1 ? sinf(6.2831853f * (i / 2) / FFT) : cosf(6.2831853f * (i / 2) / FFT); }
    for (int l = 0; l < 3; l++) { layer[l] = malloc(4 * size[l] * size[l + 1]); for (int i = 0; i < size[l] * size[l + 1]; i++) layer[l][i] = some(&s) - .5f; }
    const double hear = share(threads, 60, hear_minute, 0), t1 = share(threads, 2 * scouted, fits_half, 0) + share(threads, 2 * (scouted < ASKED ? scouted : ASKED), fits_full, 0) + share(threads, scouted, few_half, 0);
    const double t2 = share(threads, clips - whole, near_both, 0), t3 = share(threads, 2 * whole, fits_half, 0) + share(threads, whole, few_both, 0), nail = share(threads, clips, nailed, 0);
    printf("%d threads, seconds an hour of audiobook: hearing %.2f; searching %.2f (scouts %.2f, pages %.2f, whole text %.2f); nailing %.3f\n", threads, hear, (t1 + t2 + t3) / hours, t1 / hours, t2 / hours, t3 / hours, nail / hours);
#ifdef __ANDROID__
    if (n > 7) { sound w = {a[7], threads < 16 ? threads : 16, 600000000LL, {0}}; const double t = share(threads, w.parts, unpack, &w); double h = 0; for (int i = 0; i < w.parts; i++) h += w.heard[i]; printf("  unpacking %.2f (from %.1f minutes)\n", t * 3600 / h, h / 60); }
#endif
    return 0;
}
