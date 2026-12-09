# Optional: add inline [emotion] tags with an LLM so an expressive TTS (Fish S2/S3) reads dialogue with feeling.
#   python tools/tag.py BOOK_ID [1 2 5-8]
# Any OpenAI-compatible chat API:  LLM_BASE_URL (e.g. https://api.deepseek.com/v1), LLM_API_KEY, LLM_MODEL.
# The displayed text is never changed: the tool checks that removing the tags gives back exactly what speak(text) produced.
import os, re, sys, json, time, urllib.request
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import load_entries, save_entries, parse_chapters, speak, clean_tag

BASE = os.environ.get('LLM_BASE_URL', '').rstrip('/'); KEY = os.environ.get('LLM_API_KEY', ''); MODEL = os.environ.get('LLM_MODEL', '')
if not (BASE and KEY and MODEL): sys.exit('set LLM_BASE_URL, LLM_API_KEY and LLM_MODEL')
book = sys.argv[1]; chs = parse_chapters(sys.argv[2:], book)

PROMPT = """You are preparing a Chinese novel chapter for an expressive TTS model that accepts inline English emotion tags in square brackets.
For each numbered line, give a short English tone tag (1-3 descriptors, comma separated, lowercase), e.g. "annoyed", "whisper, suspicious", "deadpan", "warm, gentle".
Leave plain neutral narration untagged. Tag dialogue and lines with clear emotion. Line 0 (the chapter title) is always "calm, storytelling".
Never use sounds as tags (no sigh, laugh, gasp, cough...): only tones of voice.
Output ONLY a JSON object mapping line number (string) to tag, no prose, no code fences.

Lines:
"""

def ask(prompt):
    body = {'model': MODEL, 'messages': [{'role': 'user', 'content': prompt}], 'temperature': 0.3}
    req = urllib.request.Request(BASE + '/chat/completions', json.dumps(body).encode(), {'Authorization': 'Bearer ' + KEY, 'Content-Type': 'application/json'})
    out = json.loads(urllib.request.urlopen(req, timeout=600).read())['choices'][0]['message']['content']
    return json.loads(re.search(r'\{.*\}', out, re.S).group(0))

def compose(text, tag):
    x = speak(text)
    if not tag: return x
    m = re.search(r'^([^“「]{1,30})：[“「]', x)   # "名字：「……」" -> put the tag right before the quote
    return x[:m.end() - 1] + f'[{tag}] ' + x[m.end() - 1:] if m else f'[{tag}] ' + x

for ch in chs:
    E = load_entries(book, ch); t0 = time.time()
    lines = '\n'.join(f'{i}|{e["text"]}' for i, e in enumerate(E))
    for attempt in range(3):
        try: tags = ask(PROMPT + lines); break
        except Exception as ex: print('retry', ch, attempt, str(ex)[:200]); tags = None; time.sleep(5)
    if tags is None: print('FAILED', ch); continue
    used = 0
    for i, e in enumerate(E):
        tg = clean_tag(tags.get(str(i), '')) if tags.get(str(i)) else None
        e['tts'] = compose(e['text'], tg); used += bool(tg)
        assert re.sub(r'\[[^\]]*\]\s*', '', e['tts']) == speak(e['text'])
    save_entries(book, ch, E)
    print(f'ch{ch} lines={len(E)} tagged={used} {time.time() - t0:.0f}s', flush=True)
