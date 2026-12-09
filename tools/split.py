# Split a novel (.txt / .md) into chapters and lines.
#   python tools/split.py BOOK_ID novel.txt ["--title=書名"] [--pattern=REGEX]
# Chapters start at lines matching --pattern (default: 第N章 / 第N回 / Chapter N). Every non-empty line after
# the heading becomes one entry (one paragraph). Writes work/BOOK_ID/tags/chN.json and registers the book on the site.
import os, re, sys, json
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import save_entries, speak, register_book, WORK

args = [a for a in sys.argv[1:] if not a.startswith('--')]
opts = dict(a[2:].split('=', 1) for a in sys.argv[1:] if a.startswith('--') and '=' in a)
if len(args) != 2: sys.exit(__doc__ or 'usage: split.py BOOK_ID novel.txt [--title=...] [--pattern=...]')
book, src = args
if not re.fullmatch(r'[a-z0-9]{1,20}', book): sys.exit('BOOK_ID: 1-20 lowercase letters or digits')
# a heading is short and does not end like a sentence, so body lines such as 「第二回合開始了。」 are not split on
PAT = opts.get('pattern', r'^\s*#*\s*(第\s*[0-9０-９零〇一二三四五六七八九十百千兩两]+\s*[章回節节](?:[^\n。！？!?…」』]{0,40})|Chapter\s+\d+[^\n]{0,60})\s*$')

raw = open(src, 'rb').read()
for enc in ('utf-8-sig', 'gb18030', 'big5'):
    try: text = raw.decode(enc); break
    except UnicodeDecodeError: continue
else: sys.exit('cannot decode the file (tried utf-8, gb18030, big5)')

parts = re.split(PAT, text.replace('\r\n', '\n'), flags=re.M)
if len(parts) < 3: sys.exit('no chapter headings found; pass --pattern=REGEX')
n = 0
for i in range(1, len(parts), 2):
    title = re.sub(r'\s+', ' ', parts[i].strip()).lstrip('#').strip()
    lines = [l.strip().replace('　', '') for l in parts[i + 1].split('\n') if l.strip()]
    lines = [l.lstrip('#').strip() for l in lines if l.strip('#').strip()]
    if not lines: continue
    n += 1
    E = [{'id': 'title', 'p': -1, 'text': title, 'tts': speak(title)}]
    E += [{'id': f's{k}', 'p': k, 'text': x, 'tts': speak(x)} for k, x in enumerate(lines)]
    save_entries(book, n, E)
register_book(book, opts.get('title') or os.path.splitext(os.path.basename(src))[0])
print(f'{book}: {n} chapters -> {os.path.join(WORK, book, "tags")}')
