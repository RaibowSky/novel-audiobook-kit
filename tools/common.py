# Shared helpers: paths, the "entries" format, what the TTS reads, and stitching lines into a chapter.
#
# Entries format (one JSON file per chapter, work/<book>/tags/chN.json):
#   [{"id": "title", "p": -1, "text": "第1章 ……", "tts": "[calm, storytelling] 第1章 ……"},
#    {"id": "s0", "p": 0, "text": "第一段……", "tts": "第一段……"}, ...]
#   id   stable line id (used by reports and fixes)
#   p    paragraph number (-1 = chapter title); one entry per paragraph line of the source text
#   text what the reader sees on the site (never changed by any tool)
#   tts  what the TTS reads: text cleaned up, optionally with an inline [emotion] tag
import os, re, io, json, glob, wave, subprocess
import numpy as np, soundfile as sf

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORK = os.environ.get('KIT_WORK') or os.path.join(ROOT, 'work')
SITE = os.environ.get('KIT_SITE') or os.path.join(ROOT, 'site', 'public')
SR = 44100
MAX_ASSET = 24 * 1048576   # Cloudflare Workers static assets: 25 MiB per file


def tags_dir(book): return os.path.join(WORK, book, 'tags')
def raw_dir(book, ch): return os.path.join(WORK, book, 'raw', f'ch{ch}')
def media_dir(book): return os.path.join(SITE, 'media', book)
def load_entries(book, ch): return json.load(open(os.path.join(tags_dir(book), f'ch{ch}.json'), encoding='utf-8'))
def save_entries(book, ch, E):
    os.makedirs(tags_dir(book), exist_ok=True)
    json.dump(E, open(os.path.join(tags_dir(book), f'ch{ch}.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
def chapter_nums(book):
    return sorted(int(re.search(r'\d+', os.path.basename(f)).group()) for f in glob.glob(os.path.join(tags_dir(book), 'ch*.json')))
def parse_chapters(args, book):
    """'1 2 5-8' -> [1, 2, 5, 6, 7, 8]; nothing -> every chapter of the book."""
    out = []
    for a in args:
        if '-' in a: x, y = a.split('-'); out += range(int(x), int(y) + 1)
        else: out.append(int(a))
    return out or chapter_nums(book)


# ---- what the TTS reads ----
KAO = re.compile(r'[(（][^()（）一-鿿A-Za-z0-9]{1,16}[)）]')        # kaomoji like (^_^)
PAREN = re.compile(r'[（(]([^（）()]{1,12})[）)]')                    # short stage directions: read as plain words
def speak(text):
    y = KAO.sub('', text).replace('[', '').replace(']', '').replace('【', '“').replace('】', '”')
    y = PAREN.sub(r'\1', y)
    return y if re.search(r'[一-鿿가-힣A-Za-z0-9]', y) else '……'   # symbol-only lines (scene breaks) become a pause

# Expressive TTS models act these out as real sounds (sighs, laughs...) instead of a tone of voice: never pass them as tags
SFX = re.compile(r'\b(sigh\w*|yawn\w*|breath\w*|laugh\w*|chuckl\w*|giggl\w*|gasp\w*|cough\w*|sniff\w*|sob\w*|cry\w*|cries|'
                 r'scream\w*|groan\w*|hum\w*|clap\w*|bang\w*|knock\w*|sound\w*|noise\w*|whimper\w*|sneez\w*|moan\w*)\b', re.I)
def clean_tag(tag):
    keep = [d.strip().lower() for d in str(tag).split(',') if d.strip() and not SFX.search(d) and '[' not in d and ']' not in d]
    return ', '.join(keep)[:60] or None

def apply_fixes(t, fixes):
    """Pronunciation fixes: [('旼炡', '民征'), ('乾脆', '干脆')] — the reader still sees the original text."""
    for w, r in fixes: t = t.replace(w, r)
    return t

def load_fixes(book):
    """work/<book>/fixes.txt, one 'WRONG=SAY' per line (# comments allowed)."""
    p = os.path.join(WORK, book, 'fixes.txt')
    if not os.path.exists(p): return []
    out = []
    for l in open(p, encoding='utf-8'):
        l = l.split('#', 1)[0].strip()
        if '=' in l: w, r = l.split('=', 1); out.append((w.strip(), r.strip()))
    return out


# ---- audio ----
def silence(sec=0.6):
    buf = io.BytesIO(); w = wave.open(buf, 'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes(np.zeros(int(SR * sec), np.int16).tobytes()); w.close(); return buf.getvalue()

def is_pause(tts):
    return not re.search(r'[一-鿿가-힣A-Za-z0-9]', re.sub(r'\[[^\]]*\]', '', tts))

def read_mono(path):
    y, sr = sf.read(path, dtype='float32')
    if y.ndim > 1: y = y.mean(1)
    if sr != SR: y = np.interp(np.arange(0, len(y), sr / SR), np.arange(len(y)), y).astype(np.float32)
    return y

def trim(y, th=-50, pre=0.12, post=0.10):
    idx = np.where(np.abs(y) > 10 ** (th / 20))[0]
    if len(idx) == 0: return y
    a = max(0, idx[0] - int(SR * pre)); b = min(len(y), idx[-1] + int(SR * post)); y = y[a:b].copy()
    fo = min(len(y), int(SR * .03)); y[-fo:] *= np.linspace(1, 0, fo); return y

def gap_after(E, k):
    """Silence after line k: longer after the title, medium between paragraphs, short inside one."""
    if k >= len(E) - 1: return 0
    return 0.70 if E[k]['p'] < 0 else (0.60 if E[k + 1]['p'] != E[k]['p'] else 0.40)

def decode_mp3(path):
    pcm = subprocess.run(['ffmpeg', '-v', 'error', '-i', path, '-ac', '1', '-ar', str(SR), '-f', 'f32le', 'pipe:1'], capture_output=True, check=True).stdout
    return np.frombuffer(pcm, np.float32)

def write_chapter(book, ch, E, parts_of_line, extra=None):
    """parts_of_line(k) -> float32 mono audio of line k (already trimmed). Writes chN.mp3 + chN.json into the site and updates index.json."""
    out = media_dir(book); os.makedirs(out, exist_ok=True)
    parts = [np.zeros(int(SR * .25), np.float32)]; t = .25; tim = []
    for k, e in enumerate(E):
        y = parts_of_line(k)
        tim.append({'id': e['id'], 'p': e['p'], 'text': e['text'], 'begin': round(t, 3), 'end': round(t + len(y) / SR, 3)})
        parts.append(y); t += len(y) / SR
        g = gap_after(E, k)
        if g: parts.append(np.zeros(int(SR * g), np.float32)); t += g
    wav = os.path.join(out, f'ch{ch}.tmp.wav'); sf.write(wav, np.concatenate(parts), SR)
    mp3 = os.path.join(out, f'ch{ch}.tmp.mp3')
    subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', wav, '-ac', '1', '-b:a', '96k', '-ar', str(SR), mp3], check=True)
    if os.path.getsize(mp3) > MAX_ASSET:   # very long chapter: lower the bitrate so it still fits
        kbps = max(32, int(MAX_ASSET * 8 / t / 1000 * 0.95) // 8 * 8)
        subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', wav, '-ac', '1', '-b:a', f'{kbps}k', '-ar', str(SR), mp3], check=True)
    os.remove(wav)
    meta = {'num': ch, 'title': E[0]['text'], 'duration': round(t, 3), **(extra or {}), 'entries': tim}
    json.dump(meta, open(os.path.join(out, f'ch{ch}.tmp.json'), 'w', encoding='utf-8'), ensure_ascii=False)
    os.replace(mp3, os.path.join(out, f'ch{ch}.mp3')); os.replace(os.path.join(out, f'ch{ch}.tmp.json'), os.path.join(out, f'ch{ch}.json'))
    rebuild_index(book)
    return t

def rebuild_index(book):
    out = media_dir(book); idx = []
    for j in glob.glob(os.path.join(out, 'ch*.json')):
        if not re.fullmatch(r'ch\d+\.json', os.path.basename(j)) or not os.path.exists(j[:-5] + '.mp3'): continue
        d = json.load(open(j, encoding='utf-8')); idx.append({'num': d['num'], 'title': d['title'], 'duration': d['duration']})
    idx.sort(key=lambda x: x['num'])
    json.dump(idx, open(os.path.join(out, 'index.json'), 'w', encoding='utf-8'), ensure_ascii=False)

def register_book(book, title):
    """Add the book to site/public/books.json (the player's book list) if it is not there yet."""
    p = os.path.join(SITE, 'books.json')
    books = json.load(open(p, encoding='utf-8')) if os.path.exists(p) else []
    if not any(b['id'] == book for b in books):
        books.append({'id': book, 'title': title, 'base': f'media/{book}/'})
        os.makedirs(SITE, exist_ok=True)
        json.dump(books, open(p, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
