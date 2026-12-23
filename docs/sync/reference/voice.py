"""The phone's-own-voice method, tried on a computer. A synthetic voice (here espeak-ng; on the phone, Android's own)
reads the text near a guess; the audiobook's sound is laid over that reading frame by frame (DTW over MFCCs); the
synthetic voice knows which sentence it was reading at each moment, so the audiobook's moment gets its sentence."""
import ctypes, os, numpy as np, espeakng_loader
HERE = os.path.dirname(os.path.abspath(__file__))
_e = ctypes.CDLL(espeakng_loader.get_library_path())
RATE = _e.espeak_Initialize(2, 0, espeakng_loader.get_data_path().encode(), 0)
_buf = []
CB = ctypes.CFUNCTYPE(ctypes.c_int, ctypes.POINTER(ctypes.c_short), ctypes.c_int, ctypes.c_void_p)
def _cb(wav, n, events):
    if n > 0: _buf.append(np.ctypeslib.as_array(wav, shape=(n,)).copy())
    return 0
_keep = CB(_cb); _e.espeak_SetSynthCallback(_keep)
def speak(text, voice=b'en-us'):
    """The text read by the synthetic voice: int16 samples at RATE."""
    _e.espeak_SetVoiceByName(voice); _buf.clear()
    b = text.encode('utf-8')
    _e.espeak_Synth(b, len(b) + 1, 0, 1, 0, 1, None, None); _e.espeak_Synchronize()
    return np.concatenate(_buf) if _buf else np.zeros(0, dtype=np.int16)
def resample(x, src, dst=16000):
    n = int(len(x) * dst / src); return np.interp(np.arange(n) * src / dst, np.arange(len(x)), x.astype(np.float32))
HOP = 320; WIN = 800; NFFT = 1024
FMAX = 3800.0; NMEL = 20; NCEP = 9; FLOOR = 0.001      # the settings every number in RESULTS.md was measured with
def _mel():
    hz = lambda m: 700 * (10 ** (m / 2595) - 1); mel = lambda f: 2595 * np.log10(1 + f / 700)
    pts = hz(np.linspace(mel(100), mel(FMAX), NMEL + 2)); bins = np.floor((NFFT + 1) * pts / 16000).astype(int)
    fb = np.zeros((NMEL, NFFT // 2 + 1), dtype=np.float32)
    for i in range(NMEL):
        a, b, c = bins[i], bins[i + 1], bins[i + 2]
        fb[i, a:b] = (np.arange(a, b) - a) / max(1, b - a); fb[i, b:c] = (c - np.arange(b, c)) / max(1, c - b)
    k = np.arange(NMEL); dct = np.cos(np.pi * np.outer(np.arange(1, NCEP), (2 * k + 1)) / (2 * NMEL)).astype(np.float32)
    return fb, dct
FB, DCT = _mel(); WINDOW = np.hamming(WIN).astype(np.float32)
def mfcc(x):
    """9 numbers every 20 ms from 16 kHz sound (float or int16): loudness, then 8 that describe the shape of the sound."""
    x = x.astype(np.float32); x = np.append(x[0], x[1:] - 0.97 * x[:-1])
    n = 1 + max(0, (len(x) - WIN) // HOP)
    idx = np.arange(WIN)[None, :] + HOP * np.arange(n)[:, None]
    p = np.abs(np.fft.rfft(x[idx] * WINDOW, NFFT)) ** 2
    e = p @ FB.T; lm = np.log(e + 1e-3 + FLOOR * e.mean()); return np.concatenate([lm.mean(1, keepdims=True), lm @ DCT.T], axis=1).astype(np.float32)   # loudness first, then 12
def norm(f): return np.ascontiguousarray((f - f.mean(0)) / (f.std(0) + 1e-6), dtype=np.float32)
_d = ctypes.CDLL(os.path.join(HERE, 'libdtw.so'))
_f = np.ctypeslib.ndpointer(dtype=np.float32, flags='C_CONTIGUOUS'); _i = np.ctypeslib.ndpointer(dtype=np.int32, flags='C_CONTIGUOUS')
_u = np.ctypeslib.ndpointer(dtype=np.uint8, flags='C_CONTIGUOUS')
_d.dtw.argtypes = [_f, ctypes.c_int, _f, ctypes.c_int, ctypes.c_int, _u, _u, ctypes.c_float, _i]; _d.dtw.restype = ctypes.c_double
def quiet(f, share=18): return np.ascontiguousarray(f[:, 0] < np.percentile(f[:, 0], share), dtype=np.uint8)
def lay(q, r, quiet_cost=1.0, use=slice(0, 99)):
    """(for each frame of q the frame of r it meets, mean cost). q, r: raw features; each is normalized alone."""
    qq = quiet(q); rq = quiet(r); q = norm(q[:, use]); r = norm(r[:, use]); out = np.zeros(len(q), dtype=np.int32)
    return out, _d.dtw(q, len(q), r, len(r), q.shape[1], qq, rq, quiet_cost, out)
def lean(path, r):
    """The share of the path's one-second pieces that run at a limit of the laying: 1.8 frames of r or more to one of q, or 0.6 or
    less. Pieces mostly pause in r are left out (a pause may stretch freely); fewer than five left: 1. A trial's number
    (model/walls.py): nothing is believed by it."""
    k = (len(path) - 1) // 50; p = np.asarray(path); speed = (p[50:50 * k + 1:50] - p[:50 * k:50]) / 50.0; use = quiet(r)[p[:50 * k]].reshape(k, 50).mean(1) < 0.4
    return float(((speed >= 1.8) | (speed <= 0.6))[use].mean()) if use.sum() >= 5 else 1.0
def dtw_frames(q, r, qq, rq, out, quiet_cost=1.0):
    """lay's laying for numbers already normalized (q and r), their quiet frames given: for numbers prepared another way
    (phone_search's voice map). out gets the path; returns the fit."""
    q = np.ascontiguousarray(q, dtype=np.float32); r = np.ascontiguousarray(r, dtype=np.float32)
    return _d.dtw(q, len(q), r, len(r), q.shape[1], qq, rq, quiet_cost, out)
