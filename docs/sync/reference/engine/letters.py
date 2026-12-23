"""The text's side of the self-taught engine: a sentence's letters as classes of sound, and the picture they make.

Six classes: a vowel, a soft sound (l m n r w), a stop (with the weak hisses f v h th), a sharp hiss (s z x, a soft c), a hushed hiss
(sh ch j), a pause. Rules on letters, no dictionary. A PICTURE is one row for each 20 ms: is there sound at all, then which of the
five kinds it is, blurred over three frames."""
import unicodedata
import numpy as np
VOWEL, SOFT, STOP, HISS, HUSH, PAUSE = range(6)
# How long each class and each mark holds, in frames, until made voices say (hear.py).
FRAMES = {'V': 4.5, 'N': 3.0, 'T': 3.0, 'S': 5.0, 'F': 3.5, ',': 12.0, '.': 28.0, 'P': 45.0}
KINDS = list(FRAMES); KIND = {k: i for i, k in enumerate(KINDS)}
_SOFT, _HISS, _WEAK, _HUSHED = set('lmnrw'), set('szxj') | {'sh', 'ch', 'c+'}, set('fvh') | {'th'}, {'sh', 'ch', 'j'}

# Letters outside a to z as the ones that sound nearest, once their marks are off (NFD). Cyrillic letters too.
_NEAR = {'ß': 'ss', 'æ': 'e', 'œ': 'e', 'ø': 'o', 'ł': 'l', 'đ': 'd', 'ð': 'd', 'þ': 't', 'ı': 'i', 'ŋ': 'n', 'ç': 's', 'š': 'sh', 'ș': 'sh', 'ş': 'sh', 'č': 'ch', 'ć': 'ch', 'ž': 'j',
         'ț': 'ts', 'ţ': 'ts', 'ъ': '', 'ь': ''}
_NEAR.update(zip('абвгдежзиклмнопрстуфхцчшщыэюяієґђјљњћџѓќѕ', 'a b v g d e j z i k l m n o p r s t u f k ts ch sh sh i e u a i e g j i l n ch j g k ts'.split()))
def near(c):
    """One small letter as the letters a to z it sounds nearest, or itself."""
    if c < '\x80': return c
    if c in _NEAR: return _NEAR[c]
    b = ''.join(x for x in unicodedata.normalize('NFD', c) if unicodedata.category(x) != 'Mn')
    return b if b == c else ''.join(_NEAR.get(x, x) for x in b)
def spelled(text, rules):
    """The text spelled so that the English rules read it. general: each letter as its nearest. romanian: also c and g soft before e and i but not
    in che chi ghe ghi. spanish: also h silent, j and a soft g a weak sound, ll one, u silent in que qui gue gui. A letter with its mark
    written apart is read as the one it is (NFC)."""
    t = unicodedata.normalize('NFC', text.lower()).replace('’', '').replace("'", '')
    t = ''.join('a' if rules == 'romanian' and c in 'âî' else near(c) for c in t); out = []; i = 0
    while i < len(t):
        c = t[i]; before = t[i - 1:i]; after = t[i + 1:i + 2]; soft = after in ('e', 'i'); i += 1
        if rules == 'romanian':
            if c in 'cg' and after == 'h' and t[i + 1:i + 2] in ('e', 'i'): c = 'k' if c == 'c' else c; i += 1
            elif c == 'g' and soft: c = 'j'
        elif rules == 'spanish':
            if c == 'h' and before not in ('c', 's') or c == 'u' and soft and before in ('q', 'g'): continue
            if c == 'j' or c == 'g' and soft: c = 'k'
            elif c == 'l' and after == 'l': c = 'y'; i += 1
        out.append(c)
    return ''.join(out)
def sounds(text, rules='english'):
    """The text's sounds in order: letters, th sh ch as one, a soft c as c+, a word's silent last e as e$, ',' and '.' for pauses, P at the end.
    rules: english, romanian, spanish, or general for every other language in Latin or Cyrillic letters (spelled)."""
    t = text.lower().replace('’', '').replace("'", '') if rules == 'english' else spelled(text, rules); letter = lambda c: 'a' <= c <= 'z'; out = []; i = 0
    while i < len(t):
        c = t[i]; after = t[i + 1] if i + 1 < len(t) else ' '
        if letter(c):
            if c + after in ('th', 'sh', 'ch'): out.append(c + after); i += 2; continue
            if c == 'e' and not letter(after) and i >= 2 and letter(t[i - 1]) and letter(t[i - 2]): out.append('e$')
            else: out.append('c+' if c == 'c' and after in 'eiy' else c)
        elif c in ',;:—': out.append(',')
        elif c in '.?!': out.append('.')
        i += 1
    return out + ['P']
def kind(s):
    """The sound's kind: a mark is its own, else V N S F T."""
    return s if s in (',', '.', 'P') else 'V' if s == 'e$' or s in 'aeiouy' else 'N' if s in _SOFT else 'S' if s in _HISS else 'F' if s in _WEAK else 'T'
def class_of(s):
    k = kind(s); return PAUSE if k in (',', '.', 'P') else HUSH if s in _HUSHED else {'V': VOWEL, 'N': SOFT, 'T': STOP, 'F': STOP, 'S': HISS}[k]

ROW = np.concatenate([np.array([1, 1, 1, 1, 1, 0], np.float32)[:, None], np.eye(6, dtype=np.float32)[:, :5]], 1)
class Picture:
    """The texts one after another. rows: the picture; starts: the frame each text begins at; classes: each frame's class (as the
    blurred picture has it); quiet: its pauses, as the laying takes them. ends: for each text whether a longer pause follows it, as after
    a paragraph (all of them, unless told)."""
    def __init__(self, texts, frames=None, ends=None):
        frames = frames or FRAMES; own = []; self.starts = []; at = 0; carry = 0.0
        for n, t in enumerate(texts):
            self.starts.append(at)
            for s in sounds(t) if ends is None or ends[n] else sounds(t)[:-1]:
                carry += frames[kind(s)]; m = int(carry); carry -= m; own.append(np.full(m, class_of(s), np.int8)); at += m
        r = ROW[np.concatenate(own)]; k = np.ones(3) / 3; self.rows = np.stack([np.convolve(r[:, c], k, mode='same') for c in range(6)], 1).astype(np.float32)
        self.starts = np.array(self.starts); self.classes = np.where(self.rows[:, 0] < 0.5, PAUSE, np.argmax(self.rows[:, 1:], 1)); self.quiet = self.rows[:, 0] < np.percentile(self.rows[:, 0], 18)
    def __len__(self): return len(self.rows)
