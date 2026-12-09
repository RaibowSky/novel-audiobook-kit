# Generate chapters: every line is synthesised separately, then the lines are stitched into chN.mp3 with a
# timing file chN.json (begin/end of every line) so the player can highlight the line being read.
#   python tools/gen.py BOOK_ID [1 2 5-8]
#
# Backends (TTS_BACKEND):
#   sglang  your own Fish S2-Pro server (see server/run_s2_server.sh), TTS_URL default http://localhost:8000
#   fish    Fish Audio API (paid): FISH_API_KEY, FISH_MODEL (see Fish's model list)
#   openai  any OpenAI-compatible /v1/audio/speech: TTS_URL, TTS_API_KEY, TTS_MODEL, TTS_VOICE
# Voice: REF_WAV + REF_TEXT = a 10-30 s recording and its exact transcript to clone (use your own voice or one you
#   have the rights to). Without them the backend's default voice is used (sglang needs a reference).
# PAR = parallel requests (default 4; a 24 GB GPU running S2 handles ~16).
# Lines already generated are kept (work/BOOK/raw/chN/*.wav); delete a file to regenerate that line.
import os, re, sys, io, json, time, wave, base64, threading, subprocess, urllib.request, urllib.error
import concurrent.futures as cf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (load_entries, parse_chapters, raw_dir, silence, is_pause, read_mono, trim, write_chapter,
                    apply_fixes, load_fixes, SR)

BACKEND = os.environ.get('TTS_BACKEND', 'sglang'); PAR = int(os.environ.get('PAR', '4'))
REF_WAV = os.environ.get('REF_WAV'); REF_TEXT = os.environ.get('REF_TEXT', '')
if REF_WAV and not REF_TEXT: sys.exit('REF_TEXT (the exact words spoken in REF_WAV) is required with REF_WAV')

def to_wav(b):
    """Normalise whatever came back (wav with bogus sizes, mp3...) to a clean mono 16-bit wav."""
    pcm = subprocess.run(['ffmpeg', '-v', 'error', '-i', 'pipe:0', '-ac', '1', '-ar', str(SR), '-f', 's16le', 'pipe:1'], input=b, capture_output=True, check=True).stdout
    buf = io.BytesIO(); w = wave.open(buf, 'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm); w.close()
    return buf.getvalue()

def post(url, data, headers, timeout=600):
    try: return urllib.request.urlopen(urllib.request.Request(url, data, headers), timeout=timeout).read()
    except urllib.error.HTTPError as e: raise RuntimeError(f'{e.code} {e.read()[:300].decode("utf-8", "replace")}')

def call(text, seed):
    if BACKEND == 'sglang':
        if not REF_WAV: sys.exit('the sglang backend needs REF_WAV/REF_TEXT (a path the server can read)')
        body = {'model': 'fishaudio/s2-pro', 'input': text, 'response_format': 'wav', 'seed': seed,
                'references': [{'audio_path': REF_WAV, 'text': REF_TEXT}], 'max_new_tokens': max(256, min(1024, 12 * len(text) + 120))}
        return to_wav(post(os.environ.get('TTS_URL', 'http://localhost:8000') + '/v1/audio/speech', json.dumps(body).encode(), {'content-type': 'application/json'}, 900))
    if BACKEND == 'fish':
        import ormsgpack   # pip install ormsgpack
        body = {'text': text, 'format': 'wav', 'sample_rate': SR, 'normalize': True}
        if REF_WAV: body['references'] = [{'audio': open(REF_WAV, 'rb').read(), 'text': REF_TEXT}]
        return to_wav(post('https://api.fish.audio/v1/tts', ormsgpack.packb(body),
                           {'Authorization': 'Bearer ' + os.environ['FISH_API_KEY'], 'Content-Type': 'application/msgpack', 'model': os.environ.get('FISH_MODEL', 's2-pro')}))
    if BACKEND == 'openai':
        body = {'model': os.environ['TTS_MODEL'], 'input': text, 'voice': os.environ.get('TTS_VOICE', 'alloy'), 'response_format': 'wav'}
        if REF_WAV: body['input_references'] = [{'type': 'input_audio', 'input_audio': {'data': base64.b64encode(open(REF_WAV, 'rb').read()).decode(), 'format': 'wav'}}, {'type': 'text', 'text': REF_TEXT}]
        return to_wav(post(os.environ['TTS_URL'].rstrip('/') + '/audio/speech', json.dumps(body).encode(),
                           {'Authorization': 'Bearer ' + os.environ.get('TTS_API_KEY', ''), 'Content-Type': 'application/json'}))
    sys.exit('TTS_BACKEND must be sglang, fish or openai')

lock = threading.Lock()
def job(book, ch, i, e, out, fixes):
    f = f'{out}/{i:03d}_{e["id"]}.wav'
    if os.path.exists(f): return
    txt = apply_fixes(e.get('tts') or e['text'], fixes)
    data = silence() if is_pause(txt) else None
    for attempt, seed in enumerate([42, 7, 1234, 99, 5]):
        if data: break
        try:
            b = call(txt, seed); w = wave.open(io.BytesIO(b)); dur = w.getnframes() / w.getframerate()
            if dur <= 0.6 * len(e['text']) + 3: data = b   # far too long = the model rambled: try again
            else: print('WARN too long', ch, i, round(dur, 1), flush=True)
        except Exception as ex:
            if '429' in str(ex)[:4]: time.sleep(15); continue
            print('WARN request', ch, i, attempt, str(ex)[:160], flush=True); time.sleep(3 * (attempt + 1))
    if data is None:
        data = silence(); print('WARN silenced', ch, i, e['id'], flush=True)
        with lock: open(os.path.join(os.path.dirname(os.path.dirname(out)), 'silenced.txt'), 'a', encoding='utf-8').write(json.dumps({'ch': ch, 'id': e['id'], 'text': e['text']}, ensure_ascii=False) + '\n')
    open(f + '.tmp', 'wb').write(data); os.replace(f + '.tmp', f)

if __name__ == '__main__':
    book = sys.argv[1]; chs = parse_chapters(sys.argv[2:], book); fixes = load_fixes(book)
    for ch in chs:
        E = load_entries(book, ch); out = raw_dir(book, ch); os.makedirs(out, exist_ok=True); t0 = time.time()
        with cf.ThreadPoolExecutor(PAR) as ex:
            for fu in cf.as_completed([ex.submit(job, book, ch, i, e, out, fixes) for i, e in enumerate(E)]): fu.result()
        dur = write_chapter(book, ch, E, lambda k: trim(read_mono(f'{out}/{k:03d}_{E[k]["id"]}.wav')))
        print(f'ch{ch}: {len(E)} lines, {dur / 60:.1f} min audio, {time.time() - t0:.0f}s', flush=True)
