# Generate chapters: every line is synthesised separately, then the lines are stitched into chN.mp3 with a
# timing file chN.json (begin/end of every line) so the player can highlight the line being read.
#   python tools/gen.py BOOK_ID [1 2 5-8]
#
# Backends (TTS_BACKEND):
#   sglang  your own Fish S2-Pro server (see server/run_s2_server.sh), TTS_URL default http://localhost:8000
#   fish    Fish Audio API (paid): FISH_API_KEY, FISH_MODEL (see Fish's model list)
#   openai  any OpenAI-compatible /v1/audio/speech: TTS_URL, TTS_API_KEY, TTS_MODEL, TTS_VOICE
# Voice: REF_WAV + REF_TEXT = a 10-30 s recording and its exact transcript to clone (use your own voice or one you
#   have the rights to). Without them the backend's default voice is used (sglang needs a reference) -- but a
#   default voice is NOT fixed: Fish picks a different speaker on every request. To keep one voice, pick a line
#   you like from work/BOOK/raw/ and save it as work/BOOK/voice.wav with its text in voice.txt: it is then used
#   as the reference automatically (python tools/gen.py BOOK --lock-voice CH:ID does that for you).
# S2_DIR = the server's folder (default ~/s2) when gen.py runs on the same machine as the sglang server.
# PAR = parallel requests (default 4; a 24 GB GPU running S2 handles ~16).
# Lines already generated are kept (work/BOOK/raw/chN/*.wav); delete a file to regenerate that line.
import os, re, sys, io, json, time, wave, base64, shutil, threading, subprocess, urllib.request, urllib.error, urllib.parse
import concurrent.futures as cf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (load_entries, parse_chapters, raw_dir, silence, is_pause, read_mono, trim, write_chapter,
                    apply_fixes, load_fixes, SR, WORK)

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
        return to_wav(post(os.environ.get('TTS_URL', 'http://localhost:8000').rstrip('/') + '/v1/audio/speech', json.dumps(body).encode(), {'content-type': 'application/json'}, 900))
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
SEEDS = [42, 7, 1234, 99, 5]
def job(book, ch, i, e, out, fixes, seeds=None):
    f = f'{out}/{i:03d}_{e["id"]}.wav'
    if os.path.exists(f): return
    txt = apply_fixes(e.get('tts') or e['text'], fixes)
    data = silence() if is_pause(txt) else None
    for attempt, seed in enumerate(seeds or SEEDS):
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

def use_book_voice(book):
    global REF_WAV, REF_TEXT
    v = os.path.join(WORK, book, 'voice.wav')
    if not REF_WAV and os.path.exists(v):
        REF_WAV, REF_TEXT = v, open(v[:-4] + '.txt', encoding='utf-8').read().strip()
        if BACKEND == 'sglang':   # the server only reads files under its own folder (run_s2_server.sh WORKDIR)
            host = urllib.parse.urlparse(os.environ.get('TTS_URL', 'http://localhost:8000')).hostname
            if host not in ('localhost', '127.0.0.1', '::1') and not os.environ.get('S2_DIR'):
                sys.exit(f'TTS_URL is a remote server: copy {v} to the server and set REF_WAV to its path there '
                         '(and REF_TEXT to the contents of voice.txt), or set S2_DIR if that folder is shared with the server')
            d = os.path.join(os.path.expanduser(os.environ.get('S2_DIR', '~/s2')), 'voices'); os.makedirs(d, exist_ok=True)
            REF_WAV = os.path.join(d, book + '.wav'); shutil.copy2(v, REF_WAV)
        print('voice:', REF_WAV, flush=True)

if __name__ == '__main__':
    book = sys.argv[1]
    if len(sys.argv) > 3 and sys.argv[2] == '--lock-voice':   # save one generated line as the book's fixed voice
        ch, lid = sys.argv[3].split(':'); ch = int(ch)
        E = load_entries(book, ch); k = next((i for i, e in enumerate(E) if e['id'] == lid), None)
        if k is None: sys.exit(f'no line {lid} in chapter {ch}')
        src = f'{raw_dir(book, ch)}/{k:03d}_{lid}.wav'
        if not os.path.exists(src): sys.exit(f'{src} does not exist: generate chapter {ch} first')
        spoken = apply_fixes(E[k].get('tts') or E[k]['text'], load_fixes(book))   # exactly what the TTS was given
        w = wave.open(src); dur = w.getnframes() / w.getframerate(); w.close()
        if is_pause(spoken) or dur < 4: sys.exit(f'{lid} is {dur:.1f} s: pick a spoken line of 5-30 s (a longer narration line is best)')
        shutil.copy2(src, os.path.join(WORK, book, 'voice.wav'))
        open(os.path.join(WORK, book, 'voice.txt'), 'w', encoding='utf-8').write(re.sub(r'\[[^\]]*\]\s*', '', spoken))
        print(f'saved work/{book}/voice.wav ({dur:.1f} s); delete work/{book}/raw/ and run gen.py again to re-voice the book with it')
        sys.exit(0)
    chs = parse_chapters(sys.argv[2:], book); fixes = load_fixes(book); use_book_voice(book)
    for ch in chs:
        E = load_entries(book, ch); out = raw_dir(book, ch); os.makedirs(out, exist_ok=True); t0 = time.time()
        with cf.ThreadPoolExecutor(PAR) as ex:
            for fu in cf.as_completed([ex.submit(job, book, ch, i, e, out, fixes) for i, e in enumerate(E)]): fu.result()
        dur = write_chapter(book, ch, E, lambda k: trim(read_mono(f'{out}/{k:03d}_{E[k]["id"]}.wav')))
        print(f'ch{ch}: {len(E)} lines, {dur / 60:.1f} min audio, {time.time() - t0:.0f}s', flush=True)
