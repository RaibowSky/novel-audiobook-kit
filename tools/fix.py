# Re-voice only some lines and splice them into the finished chapter (the other lines are cut from the current mp3).
#   python tools/fix.py BOOK_ID --word 旼炡 [chapters]     lines containing a word (after adding 'WRONG=SAY' to work/BOOK/fixes.txt)
#   python tools/fix.py BOOK_ID --ids reports.json        lines listed in a reports export (see reports.py)
#   python tools/fix.py BOOK_ID --ids 3:s12,3:s40         chapter:id pairs
# The new takes go to work/BOOK/raw/chN/ (replacing the old take of that line); the old mp3/json are kept in work/BOOK/backup/.
import os, sys, json, shutil, random
import concurrent.futures as cf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import load_entries, parse_chapters, raw_dir, media_dir, read_mono, trim, decode_mp3, write_chapter, load_fixes, WORK, SR
import gen

args = sys.argv[1:]; book = args.pop(0)
mode, val = args.pop(0), args.pop(0)
fixes = load_fixes(book); gen.use_book_voice(book)
targets = {}   # ch -> set of line ids
if mode == '--word':
    for ch in parse_chapters(args, book):
        ids = {e['id'] for e in load_entries(book, ch) if val in e['text'] or val in (e.get('tts') or '')}
        if ids: targets[ch] = ids
elif mode == '--ids':
    items = json.load(open(val, encoding='utf-8')) if val.endswith('.json') else [dict(zip(('ch', 'id'), x.split(':', 1))) for x in val.split(',')]
    for r in items: targets.setdefault(int(r['ch']), set()).add(str(r['id']))
else: sys.exit('use --word WORD or --ids FILE|ch:id,...')

bak = os.path.join(WORK, book, 'backup'); os.makedirs(bak, exist_ok=True)
for ch, ids in sorted(targets.items()):
    E = load_entries(book, ch); md = media_dir(book)
    old = json.load(open(f'{md}/ch{ch}.json', encoding='utf-8')); OE = old['entries']
    assert [e['id'] for e in OE] == [e['id'] for e in E], f'ch{ch}: the text changed since the chapter was made; regenerate it with gen.py'
    fix = [k for k, e in enumerate(E) if e['id'] in ids]
    out = raw_dir(book, ch); os.makedirs(out, exist_ok=True)
    for k in fix:
        f = f'{out}/{k:03d}_{E[k]["id"]}.wav'
        if os.path.exists(f): os.replace(f, f + '.old')   # gen.job skips existing files
    with cf.ThreadPoolExecutor(gen.PAR) as ex:
        for fu in cf.as_completed([ex.submit(gen.job, book, ch, k, E[k], out, fixes, random.sample(range(1, 100000), 5)) for k in fix]): fu.result()
    for x in ('mp3', 'json'):
        if not os.path.exists(f'{bak}/ch{ch}.{x}'): shutil.copy2(f'{md}/ch{ch}.{x}', f'{bak}/ch{ch}.{x}')
    y0 = decode_mp3(f'{md}/ch{ch}.mp3')
    def line(k):
        if k in fix: return trim(read_mono(f'{out}/{k:03d}_{E[k]["id"]}.wav'))
        return y0[int(OE[k]['begin'] * SR):int(OE[k]['end'] * SR)]
    extra = {k: v for k, v in old.items() if k not in ('num', 'title', 'duration', 'entries')}
    dur = write_chapter(book, ch, E, line, extra)
    print(f'ch{ch}: re-voiced {len(fix)} lines, {dur / 60:.1f} min', flush=True)
