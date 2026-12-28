#!/usr/bin/env python3
# armanx-mcp: Armanx tools for the online model, as a local MCP server (stdio, JSON-RPC 2.0, one JSON per line).
# Python 3 standard library only. Wraps the Agent Toolkit commands (armanx-wiki, armanx-mem, armanx-ocr, armanx-stt,
# armanx-tts); a tool whose part is not installed answers with a clear message instead of failing. Armanx 4.4.
# 4.6: schedule_create / schedule_list / schedule_delete write requests to ARMANX_JOBS_DIR (default /root/armanx/jobs);
#   the app shows a confirmation card and only saves (or deletes) the job after the user taps Confirm.
# Environment: ARMANX_PRIVATE=1 → ocr_image / transcribe_audio refuse the phone's personal folders (4.3 private mode);
#   ARMANX_PRIVATE_ROOTS / ARMANX_PRIVATE_FOLDERS (':'-separated) override the lists; ARMANX_BIN, ARMANX_ZIM_DIR,
#   ARMANX_OUT_DIR for tests.
import json, os, subprocess, sys, time

VERSION = '4.6'
JOBS_DIR = os.environ.get('ARMANX_JOBS_DIR', '/root/armanx/jobs')
DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun']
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
    {'name': 'schedule_create', 'description': 'Propose a scheduled job (a task Armanx runs later by itself in a fresh session, e.g. '
     '"every night at 23:00 check the free storage and report"). Nothing is saved until the user taps Confirm on the card Armanx '
     'shows. Give the schedule as structured fields (preferred) or as plain words in "when". Tell the user to confirm the card.',
     'inputSchema': {'type': 'object', 'properties': {
         'title': {'type': 'string', 'description': 'Short name, in the user\'s language'},
         'prompt': {'type': 'string', 'description': 'What the job should do each time (a full instruction for a fresh session)'},
         'schedule': {'type': 'string', 'enum': ['once', 'daily', 'weekly', 'every_hours']},
         'time': {'type': 'string', 'description': 'HH:MM, 24-hour, phone local time (once/daily/weekly)'},
         'date': {'type': 'string', 'description': 'YYYY-MM-DD for once (default: next time it is that hour)'},
         'days': {'type': 'array', 'items': {'type': 'string', 'enum': DAYS}, 'description': 'weekly'},
         'hours': {'type': 'integer', 'minimum': 1, 'maximum': 168, 'description': 'every_hours'},
         'when': {'type': 'string', 'description': 'Plain words if not structured, e.g. "هر شب ساعت ۱۱"'},
         'mode': {'type': 'string', 'enum': ['online', 'offline'], 'description': 'online (default, with the fallback chain) or the offline model'},
         'permissions': {'type': 'array', 'items': {'type': 'string', 'enum': ['read', 'edit', 'bash', 'web', 'tools']},
                         'description': 'What the job may do without asking: read files, edit files, run commands, web access, Armanx tools. Anything else asks the user by notification; deletions are always declined.'},
         'max_minutes': {'type': 'integer', 'minimum': 1, 'maximum': 120}},
         'required': ['title', 'prompt']}},
    {'name': 'schedule_list', 'description': 'List the scheduled jobs (id, title, schedule, next run, last result) and requests still waiting for the user.',
     'inputSchema': {'type': 'object', 'properties': {}}},
    {'name': 'schedule_delete', 'description': 'Ask to delete a scheduled job by id (from schedule_list). The user confirms on a card.',
     'inputSchema': {'type': 'object', 'properties': {'id': {'type': 'string'}}, 'required': ['id']}},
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


def _hhmm(t):
    t = str(t or '').strip().translate(str.maketrans('۰۱۲۳۴۵۶۷۸۹٠١٢٣٤٥٦٧٨٩', '01234567890123456789'))
    try:
        h, m = (t.split(':') + ['0'])[:2]
        h, m = int(h), int(m)
    except ValueError:
        return None
    return '%02d:%02d' % (h, m) if 0 <= h < 24 and 0 <= m < 60 else None


def _request(kind, body):
    pend = os.path.join(JOBS_DIR, 'pending')
    os.makedirs(pend, exist_ok=True)
    rid = '%s-%s' % (time.strftime('%Y%m%d%H%M%S'), os.urandom(3).hex())
    body = dict(body, op=kind, request=rid, created=int(time.time() * 1000))
    tmp = os.path.join(pend, rid + '.tmp')
    with open(tmp, 'w', encoding='utf-8') as f:
        json.dump(body, f, ensure_ascii=False)
    os.replace(tmp, os.path.join(pend, rid + '.json'))
    return rid


def schedule_create(a):
    title = str(a.get('title', '')).strip()[:80]
    prompt = str(a.get('prompt', '')).strip()
    if not title or not prompt:
        return False, 'title and prompt are required'
    if len(prompt) > 4000:
        return False, 'prompt is too long (max 4000 characters)'
    kind = a.get('schedule') or ''
    body = {'title': title, 'prompt': prompt}
    if kind:
        if kind not in ('once', 'daily', 'weekly', 'every_hours'):
            return False, 'schedule must be once, daily, weekly or every_hours'
        sch = {'type': kind}
        if kind in ('once', 'daily', 'weekly'):
            t = _hhmm(a.get('time'))
            if not t:
                return False, 'time (HH:MM, 24-hour) is required for %s' % kind
            sch['time'] = t
        if kind == 'once' and a.get('date'):
            d = str(a.get('date')).strip()
            if len(d) != 10 or d[4] != '-' or d[7] != '-':
                return False, 'date must be YYYY-MM-DD'
            sch['date'] = d
        if kind == 'weekly':
            days = [str(x).lower()[:3] for x in (a.get('days') or [])]
            if not days or any(x not in DAYS for x in days):
                return False, 'weekly needs days from: %s' % ', '.join(DAYS)
            sch['days'] = sorted(set(days), key=DAYS.index)
        if kind == 'every_hours':
            try:
                h = int(a.get('hours'))
            except (TypeError, ValueError):
                return False, 'hours (1-168) is required for every_hours'
            if not 1 <= h <= 168:
                return False, 'hours must be 1-168'
            sch['hours'] = h
        body['schedule'] = sch
    elif str(a.get('when', '')).strip():
        body['when'] = str(a.get('when')).strip()[:200]
    else:
        return False, 'give schedule (+ time/days/hours) or when'
    mode = a.get('mode') or 'online'
    body['mode'] = mode if mode in ('online', 'offline') else 'online'
    perms = [p for p in (a.get('permissions') or []) if p in ('read', 'edit', 'bash', 'web', 'tools')]
    body['permissions'] = sorted(set(perms))
    if a.get('max_minutes'):
        try:
            body['max_minutes'] = max(1, min(120, int(a.get('max_minutes'))))
        except (TypeError, ValueError):
            pass
    rid = _request('create', body)
    return True, ('Job request %s sent. Armanx now shows the user a confirmation card; the job is saved only after they tap '
                  'Confirm. Tell the user to check the card (it is also in Settings > Scheduled jobs).' % rid)


def schedule_list(a):
    out = []
    try:
        with open(os.path.join(JOBS_DIR, 'jobs.json'), encoding='utf-8') as f:
            jobs = json.load(f)
    except (OSError, ValueError):
        jobs = []
    for j in jobs if isinstance(jobs, list) else []:
        out.append('- %s | %s | %s | %s | next: %s | last: %s' % (
            j.get('id'), j.get('title'), j.get('when'), 'on' if j.get('enabled') else 'off', j.get('next') or '-',
            j.get('last') or '-'))
    pend = os.path.join(JOBS_DIR, 'pending')
    waiting = sorted(f for f in (os.listdir(pend) if os.path.isdir(pend) else []) if f.endswith('.json'))
    if not out and not waiting:
        return True, 'No scheduled jobs.'
    s = 'Scheduled jobs (id | title | when | on/off | next | last):\n' + ('\n'.join(out) if out else '(none)')
    if waiting:
        s += '\n%d request(s) waiting for the user to confirm.' % len(waiting)
    return True, s


def schedule_delete(a):
    jid = str(a.get('id', '')).strip()
    if not jid:
        return False, 'id is required'
    rid = _request('delete', {'id': jid})
    return True, 'Delete request %s sent; the user confirms it on a card in Armanx.' % rid


def call(name, a):
    if name in ('schedule_create', 'schedule_list', 'schedule_delete'):
        return globals()[name](a)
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
