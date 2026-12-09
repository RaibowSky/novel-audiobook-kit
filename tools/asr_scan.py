# Find misread characters with speech recognition: transcribe each chapter, line it up with the text by pinyin,
# and count which characters keep coming out as a different syllable. A TTS that misreads a word does it every
# time (乾脆 read as qián cuì, a rare name read wrong), so systematic misreads rise to the top of the list.
#   python tools/asr_scan.py BOOK_ID [chapters]      -> work/BOOK/asr_scan.jsonl + a summary
# Needs a CUDA GPU:  pip install faster-whisper pypinyin cn2an zhconv
# Whisper itself confuses some syllables (in/ing, zh/z, n/l): those are folded, but read the examples before fixing.
# Fix a real misread by adding 'WRONG=SAY' (a homophone or the simplified character) to work/BOOK/fixes.txt, then
#   python tools/fix.py BOOK_ID --word WRONG
import os, re, sys, json, difflib, collections, subprocess
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import parse_chapters, media_dir, WORK
from pypinyin import lazy_pinyin

book = sys.argv[1]; chs = parse_chapters(sys.argv[2:], book)
out = os.path.join(WORK, book, 'asr_scan.jsonl')
done = {json.loads(l)['ch'] for l in open(out, encoding='utf-8')} if os.path.exists(out) else set()

try:
    import zhconv
    def simp(s): return zhconv.convert(s, 'zh-cn')   # Whisper writes simplified; pypinyin also reads simplified better (乾脆 -> 干脆 gan)
except ImportError:
    def simp(s): return s

def han(s):
    try:
        import cn2an; s = cn2an.transform(s, 'an2cn')
    except Exception: pass
    return re.sub(r'[^一-鿿]', '', s)

todo = [c for c in chs if c not in done and os.path.exists(f'{media_dir(book)}/ch{c}.mp3')]
if todo:
    if os.name == 'nt':   # Windows: CUDA libraries from the pip packages nvidia-cublas-cu12 / nvidia-cudnn-cu12
        try:
            import glob, nvidia
            for b in glob.glob(os.path.join(list(nvidia.__path__)[0], '*', 'bin')): os.add_dll_directory(b); os.environ['PATH'] = b + os.pathsep + os.environ['PATH']
        except ImportError: pass
    from faster_whisper import WhisperModel, BatchedInferencePipeline
    wm = WhisperModel(os.environ.get('WHISPER_MODEL', 'large-v3-turbo'), device='cuda', compute_type='float16'); m = BatchedInferencePipeline(wm)
    fo = open(out, 'a', encoding='utf-8')
    for ch in todo:
        d = json.load(open(f'{media_dir(book)}/ch{ch}.json', encoding='utf-8'))
        a = np.frombuffer(subprocess.run(['ffmpeg', '-v', 'error', '-i', f'{media_dir(book)}/ch{ch}.mp3', '-f', 'f32le', '-ac', '1', '-ar', '16000', '-'],
                                         capture_output=True, check=True).stdout, np.float32)
        segs, _ = m.transcribe(a, language='zh', batch_size=16, word_timestamps=True)
        W = [(w.start, w.end, w.word) for s in segs for w in (s.words or [])]
        subs = []
        for e in d['entries']:
            T = han(e['text'])
            if len(T) < 2: continue
            H = han(''.join(w for s, en, w in W if e['begin'] - 0.15 <= (s + en) / 2 <= e['end'] + 0.15))
            S = simp(T)
            if len(S) != len(T): S = T
            A, B = lazy_pinyin(S), lazy_pinyin(H)
            sm = difflib.SequenceMatcher(None, A, B, autojunk=False)
            if sm.ratio() < 0.6: continue   # garbled or misaligned line, not a single misread
            for op, i1, i2, j1, j2 in sm.get_opcodes():
                if op == 'replace' and i2 - i1 == j2 - j1:
                    for k in range(i2 - i1):
                        if S[i1 + k] == H[j1 + k]: continue   # same character, only the script differs
                        subs.append({'id': e['id'], 'c': T[i1 + k], 'exp': A[i1 + k], 'got': B[j1 + k], 'heard': H[j1 + k], 'ctx': T[max(0, i1 + k - 4):i1 + k + 5]})
        fo.write(json.dumps({'ch': ch, 'n': len(d['entries']), 'subs': subs}, ensure_ascii=False) + '\n'); fo.flush()
        print(f'ch{ch}: {len(subs)} differences', flush=True)

def norm(p):   # syllable differences Whisper itself gets wrong all the time
    p = re.sub(r'ing$', 'in', p); p = re.sub(r'eng$', 'en', p); p = re.sub(r'^([zcs])h', r'\1', p); return re.sub(r'^n', 'l', p)
if not os.path.exists(out): sys.exit('no chapters with audio to scan')
bad = collections.Counter(); ex = collections.defaultdict(list)
for l in open(out, encoding='utf-8'):
    d = json.loads(l)
    for s in d['subs']:
        if s['c'] in '的地得了着' or norm(s['exp']) == norm(s['got']): continue
        k = (s['c'], s['got'], s['heard']); bad[k] += 1
        if len(ex[k]) < 3: ex[k].append(f"ch{d['ch']}:{s['ctx']}")
print('\nmost frequent (character -> heard as):')
for (c, got, heard), n in bad.most_common(40):
    if n < 3: break
    print(f'  {c} -> {heard} ({got}) x{n}   ' + ' | '.join(ex[(c, got, heard)]))
