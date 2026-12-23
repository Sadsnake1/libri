"""Step E1: the trial's own table, made again with this engine.

  python3 trial.py --trial TRIAL --book OPS --start start.npz --table stand-in|made [--scale piece span] [--paced] [--even] [--threads 8]

The book is the free reading of a free novel's first two chapters (the epub3-samples collection's moby-dick-mo; OPS is its folder):
23.4 minutes, its paragraphs' times given to half a second. The engine is given each chapter's ends and its text, nothing else; the
times only judge it. A jump: a stretch laid 10 s before and 10 s after a paragraph's start; right within a second.
--table names the trial's table to stand beside: its stand-in start (16 people whose speech may not be shipped, and made voices), or made
voices alone. To pass, every cell within 5 points of the stand-in's. Printed: counts, shares and seconds."""
import argparse, os, re, subprocess, sys, time
from html.parser import HTMLParser
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE)); sys.path.insert(0, HERE)
from hear import FPS, Hearing, numbers
from letters import KINDS
from rounds import STRETCH, Engine, Span, shares
from start import borrowed
SOUNDS = (('clean', 0), ('score', 5), ('sung', 5), ('rain', 5), ('bright', 5), ('bright', 0))
TOLD = {'stand-in': {('clean', 0): (93, 96, 96, 96), ('score', 5): (88, 97, 97, 99), ('sung', 5): (75, 94, 96, 96), ('rain', 5): (54, 91, 96, 96), ('bright', 5): (35, 93, 97, 97), ('bright', 0): (4,)},
        'made': {('clean', 0): (70, 94, 97, 97), ('score', 5): (5,), ('sung', 5): (15, 35, 70, 85), ('rain', 5): (9, 52, 86, 95)}}

class Ids(HTMLParser):
    """Each element's text by its id."""
    def __init__(self): super().__init__(convert_charrefs=True); self.open, self.text = [], {}
    def handle_starttag(self, tag, attrs): i = dict(attrs).get('id'); self.open.append((tag, i)); i and self.text.setdefault(i, '')
    def handle_startendtag(self, tag, attrs): pass
    def handle_endtag(self, tag):
        for k in range(len(self.open) - 1, -1, -1):
            if self.open[k][0] == tag: del self.open[k:]; break
    def handle_data(self, d):
        for _, i in self.open:
            if i: self.text[i] += d
def seconds(v): return float(v[:-1]) if v.endswith('s') else sum(float(x) * 60 ** k for k, x in enumerate(reversed(v.split(':'))))
def paragraphs(ops):
    """(chapter, its text, from, to) of each timed piece."""
    out = []
    for c in (1, 2):
        ids = Ids(); ids.feed(open(os.path.join(ops, 'chapter_00%d.xhtml' % c), encoding='utf-8').read())
        for par in re.findall(r'<par\b.*?</par>', open(os.path.join(ops, 'chapter_00%d_overlay.smil' % c), encoding='utf-8').read(), re.S):
            i = re.search(r'<text[^>]*src="[^"#]*#([^"]+)"', par); t = re.search(r'clipBegin="([^"]+)"[^>]*clipEnd="([^"]+)"', par); s = re.sub(r'\s+', ' ', ids.text.get(i.group(1), '')).strip() if i else ''
            if s and t: out.append((c, s, seconds(t.group(1)), seconds(t.group(2))))
    return out

def main(a):
    t0 = time.time(); P = paragraphs(a.book); x = np.frombuffer(subprocess.run(['ffmpeg', '-loglevel', 'error', '-i', os.path.join(a.book, 'audio', 'mobydick_001_002_melville.mp4'), '-ar', '16000', '-ac', '1', '-f', 's16le', '-'], capture_output=True, check=True).stdout, np.int16).astype(np.float32)
    d = np.load(a.start); start = Hearing.load(a.start); held = dict(zip(KINDS, d['held'].tolist())); f = lambda t: int(round(t * FPS)); spans, asked = [], []
    for n, c in enumerate((1, 2)):
        p = [q for q in P if q[0] == c]; spans.append(Span.of(f(p[0][2]), f(p[-1][3]), [q[1] for q in p], held, None, a.paced)); pic = spans[-1].picture
        for k in range(1, len(p)):
            for off in (-10, 10):
                at = p[k][2] + off - 15
                if at >= P[0][2] and f(at) + STRETCH <= f(P[-1][3]): asked.append((n, pic.starts[k], f(at) + (p[k][2] - at) * FPS, f(at)))
    m = borrowed(os.path.join(a.trial, 'trial', 'trial.py'), 'music', 'mix'); b = borrowed(os.path.join(a.trial, 'trial-real', 'realbook', 'diag3.py'), 'bright'); b['music'] = m['music']; told = TOLD[a.table]
    def sound(kind, db): return x if kind == 'clean' else m['mix'](x, b['bright'](len(x), 77) if kind == 'bright' else m['music'](kind, len(x), 900 + len(kind) + db), float(db))
    print('%.1f min, %d pieces, %d jumps. Jumps right (the trial\'s) | taken and right / taken and wrong | trusted, by round' % (len(x) / 960000, len(P), len(asked)), flush=True)
    for scale in a.scale:
        print('Each side scaled by the %s' % scale); off, cells = [], 0
        for key in [k for k in SOUNDS if k in told]:
            e = Engine(numbers(sound(*key)), spans, start, scale, a.threads, even=a.even); line = '  %-7s%d dB:' % key; secs = [0.0, 0.0]
            for r in range(4):
                right, good, bad = shares(e.jumps(asked)); want = told[key][r] if r < len(told[key]) else None; line += ' %3.0f%% (%s) | %2.0f / %1.0f' % (right, '-' if want is None else want, good, bad)
                if want is not None: cells += 1; abs(right - want) > 5 and off.append((key, r, right - want))
                if r == 3: break
                n, of, lay, fit = e.round(); secs[0] += lay; secs[1] += fit; line += ' | %d of %d ;' % (n, of)
                if not fit: break
            print(line + '  laying %.0f s, training %.0f s' % tuple(secs), flush=True)
        print('  %d of %d cells within 5 points of the trial\'s%s (%.0f s)' % (cells - len(off), cells, ''.join('; %s %d dB round %d %+.0f' % (*k, r, v) for k, r, v in off), time.time() - t0), flush=True)

if __name__ == '__main__':
    ap = argparse.ArgumentParser(); [ap.add_argument(o, required=True) for o in ('--trial', '--book', '--start')]; ap.add_argument('--table', choices=tuple(TOLD), default='stand-in'); ap.add_argument('--scale', nargs='+', default=['piece', 'span']); ap.add_argument('--paced', action='store_true'); ap.add_argument('--even', action='store_true'); ap.add_argument('--threads', type=int, default=8); main(ap.parse_args())
