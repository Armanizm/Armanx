#!/usr/bin/env python3
# armanx-mcp: Armanx tools for the online model, as a local MCP server (stdio, JSON-RPC 2.0, one JSON per line).
# Python 3 standard library only. Wraps the Agent Toolkit commands (armanx-wiki, armanx-mem, armanx-ocr, armanx-stt,
# armanx-tts); a tool whose part is not installed answers with a clear message instead of failing. Armanx 4.4.
# Environment: ARMANX_PRIVATE=1 → ocr_image / transcribe_audio refuse the phone's personal folders (4.3 private mode);
#   ARMANX_PRIVATE_ROOTS / ARMANX_PRIVATE_FOLDERS (':'-separated) override the lists; ARMANX_BIN, ARMANX_ZIM_DIR,
#   ARMANX_OUT_DIR for tests.
import json, os, subprocess, sys, time

VERSION = '4.4'
BIN = os.environ.get('ARMANX_BIN', '/usr/local/bin')
ZIM_DIR = os.environ.get('ARMANX_ZIM_DIR', '/opt/armanx-toolkit/zim')
OUT_DIR = os.environ.get('ARMANX_OUT_DIR', '/root/armanx/tts')
ROOTS = [r for r in os.environ.get('ARMANX_PRIVATE_ROOTS', '/sdcard:/storage/emulated/0:/root/storage:/storage/self/primary').split(':') if r]
FOLDERS = [f for f in os.environ.get('ARMANX_PRIVATE_FOLDERS', 'DCIM:Pictures:Download:Documents:WhatsApp:Telegram:Android').split(':') if f]
MAX_OUT = 20000

TOOLS = [
    {'name': 'wiki_search', 'description': 'Search the offline Wikipedia on this phone (Persian and/or English, whichever is installed). '
     'Returns titles, snippets and a path for wiki_read.',
     'inputSchema': {'type': 'object', 'properties': {'query': {'type': 'string'}, 'lang': {'type': 'string', 'enum': ['fa', 'en', 'all']},
                                                      'n': {'type': 'integer', 'minimum': 1, 'maximum': 20}}, 'required': ['query']}},
    {'name': 'wiki_read', 'description': 'Plain text of one offline Wikipedia article (path as printed by wiki_search).',
     'inputSchema': {'type': 'object', 'properties': {'path': {'type': 'string'}}, 'required': ['path']}},
    {'name': 'memory_search', 'description': "Search the user's shared long-term memory (armanx-mem).",
     'inputSchema': {'type': 'object', 'properties': {'query': {'type': 'string'}, 'k': {'type': 'integer', 'minimum': 1, 'maximum': 30}},
                     'required': ['query']}},
    {'name': 'memory_save', 'description': "Remember something in the user's shared long-term memory (only what the user would want kept).",
     'inputSchema': {'type': 'object', 'properties': {'text': {'type': 'string'},
                                                      'kind': {'type': 'string', 'enum': ['fact', 'preference', 'project', 'event', 'note']}},
                     'required': ['text']}},
    {'name': 'ocr_image', 'description': 'Text of an image or scanned PDF in the built-in Linux (tesseract, Persian + English).',
     'inputSchema': {'type': 'object', 'properties': {'path': {'type': 'string'}, 'lang': {'type': 'string'}}, 'required': ['path']}},
    {'name': 'transcribe_audio', 'description': 'Speech to text of an audio file in the built-in Linux (whisper, offline).',
     'inputSchema': {'type': 'object', 'properties': {'path': {'type': 'string'}, 'lang': {'type': 'string', 'enum': ['fa', 'en', 'auto']}},
                     'required': ['path']}},
    {'name': 'speak_text', 'description': 'Persian text to speech (piper). Returns the path of the .wav file it wrote.',
     'inputSchema': {'type': 'object', 'properties': {'text': {'type': 'string'}, 'out': {'type': 'string'}}, 'required': ['text']}},
]

NOT_INSTALLED = {
    'wiki': 'Offline Wikipedia is not installed. Install it in Armanx: Settings > Advanced > Agent toolkit > Offline knowledge.',
    'zim': 'No offline Wikipedia file is downloaded yet. Download one in Armanx: Settings > Advanced > Agent toolkit > Offline knowledge.',
    'mem': 'Shared memory (armanx-mem) is not installed. Install it in Armanx: Settings > Advanced > Agent toolkit > Shared memory.',
    'ocr': 'OCR is not installed. Install it in Armanx: Settings > Advanced > Agent toolkit > OCR.',
    'stt': 'Speech to text is not installed. Install it in Armanx: Settings > Advanced > Agent toolkit > Speech to text.',
    'tts': 'Text to speech is not installed. Install it in Armanx: Settings > Advanced > Agent toolkit > Text to speech.',
}


def private_on():
    return os.environ.get('ARMANX_PRIVATE', '') == '1'


def blocked(path):
    # True when [path] (as given or after resolving links) is inside a private-mode folder or is a storage root.
    cands = {os.path.normpath(path)}
    try:
        cands.add(os.path.realpath(path))
    except Exception:
        pass
    roots = list(ROOTS)
    for r in ROOTS:
        try:
            roots.append(os.path.realpath(r))
        except Exception:
            pass
    for c in cands:
        for r in roots:
            r = r.rstrip('/')
            if c.lower() == r.lower():
                return True
            for f in FOLDERS:
                p = (r + '/' + f).lower()
                if c.lower() == p or c.lower().startswith(p + '/'):
                    return True
    return False


def run(cmd, timeout, stdin=None):
    try:
        p = subprocess.run(cmd, input=stdin, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return False, '%s took longer than %d s and was stopped.' % (os.path.basename(cmd[0]), timeout)
    except OSError as e:
        return False, '%s could not run: %s' % (os.path.basename(cmd[0]), e)
    out = (p.stdout or '').strip()
    err = (p.stderr or '').strip()
    if p.returncode != 0:
        return False, (err or out or 'failed (exit %d)' % p.returncode)[:MAX_OUT]
    if len(out) > MAX_OUT:
        out = out[:MAX_OUT] + '\n… (cut at %d characters)' % MAX_OUT
    return True, out or '(no text)'


def tool(name):
    return os.path.join(BIN, name)


def have(name):
    return os.path.isfile(tool(name)) and os.access(tool(name), os.X_OK)


def need_file(path, what):
    if not path:
        return 'path is required'
    if private_on() and blocked(path):
        return ('Private mode is on: %s cannot read files in the phone\'s personal folders (%s). '
                'Ask the user to copy the file into /root/armanx or turn private mode off.' % (what, ', '.join(FOLDERS)))
    if not os.path.isfile(path):
        return 'No such file: %s' % path
    return None


def call(name, a):
    if name == 'wiki_search':
        if not have('armanx-wiki'):
            return False, NOT_INSTALLED['wiki']
        if not any(f.endswith('.zim') for f in (os.listdir(ZIM_DIR) if os.path.isdir(ZIM_DIR) else [])):
            return False, NOT_INSTALLED['zim']
        q = str(a.get('query', '')).strip()
        if not q:
            return False, 'query is required'
        lang = a.get('lang') or 'all'
        if lang not in ('fa', 'en', 'all'):
            lang = 'all'
        n = max(1, min(20, int(a.get('n') or 5)))
        return run([tool('armanx-wiki'), q, str(n), '--lang', lang], 120)
    if name == 'wiki_read':
        if not have('armanx-wiki'):
            return False, NOT_INSTALLED['wiki']
        p = str(a.get('path', '')).strip()
        if not p:
            return False, 'path is required'
        return run([tool('armanx-wiki'), '--read', p], 120)
    if name == 'memory_search':
        if not have('armanx-mem'):
            return False, NOT_INSTALLED['mem']
        q = str(a.get('query', '')).strip()
        if not q:
            return False, 'query is required'
        return run([tool('armanx-mem'), 'search', q, '-k', str(max(1, min(30, int(a.get('k') or 8))))], 60)
    if name == 'memory_save':
        if not have('armanx-mem'):
            return False, NOT_INSTALLED['mem']
        t = str(a.get('text', '')).strip()
        if not t:
            return False, 'text is required'
        kind = a.get('kind') or 'note'
        if kind not in ('fact', 'preference', 'project', 'event', 'note'):
            kind = 'note'
        return run([tool('armanx-mem'), 'add', t, '--kind', kind, '--source', 'online-model'], 60)
    if name == 'ocr_image':
        if not have('armanx-ocr'):
            return False, NOT_INSTALLED['ocr']
        p = str(a.get('path', '')).strip()
        e = need_file(p, 'OCR')
        if e:
            return False, e
        return run([tool('armanx-ocr'), p, str(a.get('lang') or 'fas+eng')], 300)
    if name == 'transcribe_audio':
        if not have('armanx-stt'):
            return False, NOT_INSTALLED['stt']
        p = str(a.get('path', '')).strip()
        e = need_file(p, 'Transcription')
        if e:
            return False, e
        lang = a.get('lang') or 'fa'
        if lang not in ('fa', 'en', 'auto'):
            lang = 'fa'
        return run([tool('armanx-stt'), p, lang], 900)
    if name == 'speak_text':
        if not have('armanx-tts'):
            return False, NOT_INSTALLED['tts']
        t = str(a.get('text', '')).strip()
        if not t:
            return False, 'text is required'
        out = str(a.get('out') or '').strip()
        if not out:
            os.makedirs(OUT_DIR, exist_ok=True)
            out = os.path.join(OUT_DIR, 'speech-%s.wav' % time.strftime('%Y%m%d-%H%M%S'))
        ok, msg = run([tool('armanx-tts'), '-', out], 180, stdin=t)
        if ok:
            return True, 'Audio written to %s' % out
        return False, msg
    return False, 'Unknown tool: %s' % name


def handle(msg):
    m = msg.get('method')
    mid = msg.get('id')
    if mid is None:
        return None  # notification (notifications/initialized, cancelled …)
    if m == 'initialize':
        pv = (msg.get('params') or {}).get('protocolVersion') or '2024-11-05'
        res = {'protocolVersion': pv, 'capabilities': {'tools': {'listChanged': False}},
               'serverInfo': {'name': 'armanx', 'version': VERSION}}
    elif m == 'ping':
        res = {}
    elif m == 'tools/list':
        res = {'tools': TOOLS}
    elif m == 'tools/call':
        p = msg.get('params') or {}
        try:
            ok, text = call(p.get('name'), p.get('arguments') or {})
        except Exception as e:  # never let one bad call end the server
            ok, text = False, 'error: %s' % e
        res = {'content': [{'type': 'text', 'text': text}], 'isError': not ok}
    elif m in ('resources/list', 'prompts/list'):
        res = {m.split('/')[0]: []}
    else:
        return {'jsonrpc': '2.0', 'id': mid, 'error': {'code': -32601, 'message': 'Method not found: %s' % m}}
    return {'jsonrpc': '2.0', 'id': mid, 'result': res}


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            r = {'jsonrpc': '2.0', 'id': None, 'error': {'code': -32700, 'message': 'Parse error'}}
        else:
            r = handle(msg) if isinstance(msg, dict) else None
        if r is not None:
            sys.stdout.write(json.dumps(r, ensure_ascii=False) + '\n')
            sys.stdout.flush()


if __name__ == '__main__':
    main()
