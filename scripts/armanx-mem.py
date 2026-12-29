#!/usr/bin/env python3
# armanx-mem: Nova shared long-term memory ("one mind, many bodies"). Nova 2.9.
# Every model (offline Qwen/Gemma, online OpenCode models) reads and writes the same store:
#   ~/.armanx/memory/profile.md      user facts and preferences (plain text, editable)
#   ~/.armanx/memory/memory.sqlite   items, conversation summaries, indexed file chunks (+ FTS5, + embeddings)
# Search is hybrid: SQLite FTS5 keywords + vectors from a small multilingual embedding model (llama.cpp
# llama-server --embedding), fused by reciprocal rank. Without an embedding model it is keyword-only.
# Everything stays on the phone. Python 3 standard library only (numpy is used when present).
# Generated into Kotlin (runtime/MemoryScripts.kt) by scripts/gen_mem_kt.py; edit this file, then regenerate.
import argparse, array, atexit, glob, hashlib, json, math, os, re, shutil, socket, sqlite3, subprocess, sys, time, unicodedata, urllib.request, zipfile

VERSION = '5.12'
HOME = os.environ.get('ARMANX_MEM_DIR') or os.path.join(os.path.expanduser('~'), '.armanx', 'memory')
DB_PATH = os.path.join(HOME, 'memory.sqlite')
PROFILE = os.path.join(HOME, 'profile.md')
EMBED_DIR = os.environ.get('ARMANX_EMBED_DIR', '/opt/armanx-toolkit/embed')
LLAMA_DIRS = '/opt/armanx-llm/llama-b*'
KINDS = ('fact', 'preference', 'project', 'event', 'note')
RRF_K = 60
PROFILE_TEMPLATE = (
    '# Profile\n'
    '<!-- Nova memory: facts and preferences every model should know about the user. Edit freely, keep it short. -->\n'
    '- Language: Persian (فارسی)\n'
)
# 5.12 taste profile: structured sections inside profile.md. Nova fills them from chats; the user edits them in the
# app. Auto extraction only ever appends new lines, it never rewrites or deletes a line that is already there, so a
# manual correction always wins.
TASTE_SECTIONS = ('tone', 'format', 'interests', 'projects', 'dislikes')
TASTE_HEADINGS = {'tone': 'Tone & language', 'format': 'Answer format', 'interests': 'Interests',
                  'projects': 'Projects', 'dislikes': 'Dislikes'}
TASTE_MAX_LINES = 8
# Light consolidation: past this many preference items, the next summarize-chat promotes the strongest ones into
# the taste profile and drops the promoted items (no extra model call, no background job).
CONSOLIDATE_AT = 20
# A long digit run counts as a card only when it stands alone; glued to an identifier (armanx-selftest-<millis>) it is
# a timestamp, not a secret — the phone self-test stores exactly that marker as a memory.
_SECRET = re.compile(r'(?i)(password|passwd|رمز|پسورد|api[ _-]?key|token|secret|کد تایید|otp|cvv|(?<![\w-])\d{12,19}(?![\w-])|sk-[a-z0-9]{10,})')
_NEG = set('نه نیست نمی نمیخواهم نمی‌خواهم دیگر هیچوقت هرگز not no never dont dislike hate'.split())


def looks_secret(text):
    return bool(_SECRET.search(text or ''))


def parse_taste(profile):
    # {section: [lines]} from the '## Taste: <section>' blocks of profile.md (empty sections omitted).
    out, cur = {}, None
    for line in (profile or '').splitlines():
        m = re.match(r'##\s*Taste:\s*(\w+)\s*$', line.strip())
        if m:
            cur = m.group(1).lower() if m.group(1).lower() in TASTE_SECTIONS else None
            continue
        if line.strip().startswith('#'):
            cur = None
            continue
        if cur:
            t = line.strip().lstrip('-').strip()
            if t:
                out.setdefault(cur, []).append(t)
    return out


def apply_taste(profile, taste):
    # taste: {section: [lines]} or [{'section':..,'text':..}]. Appends only lines that are not already there
    # (similar() counts as there) and never touches existing lines: manual edits win. Returns (profile, added).
    if isinstance(taste, list):
        d = {}
        for e in taste:
            if isinstance(e, dict) and e.get('section') in TASTE_SECTIONS and e.get('text'):
                d.setdefault(e['section'], []).append(str(e['text']))
        taste = d
    if not isinstance(taste, dict) or not taste:
        return profile, 0
    current = parse_taste(profile)
    added = 0
    lines = (profile or '').rstrip('\n').splitlines()
    for section in TASTE_SECTIONS:
        want = [str(x).strip() for x in taste.get(section, []) if str(x).strip()]
        have = current.get(section, [])
        fresh = []
        for t in want:
            t = t.lstrip('-').strip()[:200]
            if len(t) < 3 or looks_secret(t):
                continue
            if any(similar(h, t) for h in have + fresh):
                continue
            if len(have) + len(fresh) >= TASTE_MAX_LINES:
                break
            fresh.append(t)
        if not fresh:
            continue
        heading = '## Taste: ' + section
        idx = next((i for i, l in enumerate(lines) if l.strip() == heading), None)
        if idx is None:
            lines += ['', heading]
            idx = len(lines) - 1
        # insert after the section's existing lines
        j = idx + 1
        while j < len(lines) and not lines[j].strip().startswith('#'):
            j += 1
        while j > idx + 1 and not lines[j - 1].strip():
            j -= 1
        for t in fresh:
            lines.insert(j, '- ' + t)
            j += 1
            added += 1
    if not added:
        return profile, 0
    return '\n'.join(lines).rstrip() + '\n', added

TEXT_EXT = ('.txt', '.md', '.markdown', '.rst', '.csv', '.tsv', '.json', '.yaml', '.yml', '.toml', '.ini', '.xml', '.html', '.htm',
            '.py', '.kt', '.kts', '.java', '.js', '.ts', '.tsx', '.jsx', '.c', '.h', '.cpp', '.hpp', '.go', '.rs', '.sh', '.sql',
            '.gradle', '.properties', '.css', '.dart', '.swift', '.rb', '.php', '.lua', '.tex', '.org', '.log', '.srt')


# ------------------------------------------------------------------ text

_DIAC = re.compile('[\u064b-\u065f\u0670\u06d6-\u06ed]')
_SPACE = re.compile(r'\s+')
_TRANS = str.maketrans({'\u064a': '\u06cc', '\u0649': '\u06cc', '\u0643': '\u06a9', '\u0640': None, '\u200c': ' ', '\u200d': None,
                        '\u06c0': '\u0647', '\u0629': '\u0647', '\u0623': '\u0627', '\u0625': '\u0627', '\u0622': '\u0627'})
for _i in range(10):
    _TRANS[0x06f0 + _i] = str(_i)
    _TRANS[0x0660 + _i] = str(_i)


def normalize(s):
    s = unicodedata.normalize('NFKC', s or '').translate(_TRANS)
    s = _DIAC.sub('', s).lower()
    return _SPACE.sub(' ', s).strip()


def tokens(s):
    return re.findall(r'\w+', normalize(s))


def similar(a, b):
    # Duplicate test shared with the app (Memory.similar in Kotlin): same normalized text, one contains the other
    # (both at least 12 chars), or token Jaccard >= 0.8.
    na, nb = normalize(a), normalize(b)
    if not na or not nb:
        return False
    if na == nb:
        return True
    if min(len(na), len(nb)) >= 12 and (na in nb or nb in na):
        return True
    ta, tb = set(tokens(na)), set(tokens(nb))
    if not ta or not tb:
        return False
    return len(ta & tb) / float(len(ta | tb)) >= 0.8


# Words too common to count as a keyword match (memories are all about "the user", so that word is one too).
STOP = set('''و در به از که این آن است را با برای یک می ها های چه چی چیست چیه کجا کی آیا هست بود شد هم یا تا اما
کاربر من تو او ما شما دارد دارم داری دارند داشت باشد شود کند کرد کنم میکند
the a an of to in on at for is are was were be do does did have has what which who where when how and or it this that
my me i you user users'''.split())


def keywords(q):
    return [t for t in tokens(q) if t not in STOP] or tokens(q)


def coverage(query_tokens, norm_text):
    # Share of the query's keywords found in a text (prefix match, so Persian suffixes still count).
    # 3.5: words are \w+ tokens, not whitespace pieces ("armanx-selftest-17:" is three words, "می‌خواهم" two),
    # so a hyphenated or ZWNJ-joined query is covered by the same text it was saved from.
    if not query_tokens:
        return 0.0
    words = tokens(norm_text)
    hit = 0
    for t in query_tokens:
        if any(w.startswith(t) for w in words):
            hit += 1
    return hit / float(len(query_tokens))


def fts_query(q):
    out = []
    for t in keywords(q)[:24]:
        t = t.replace('"', '')
        if t:
            out.append('"%s"*' % t if len(t) >= 3 else '"%s"' % t)
    return ' OR '.join(out)


def now():
    return int(time.time())


# ------------------------------------------------------------------ store

def connect():
    os.makedirs(HOME, exist_ok=True)
    if not os.path.exists(PROFILE):
        with open(PROFILE, 'w', encoding='utf-8') as f:
            f.write(PROFILE_TEMPLATE)
    db = sqlite3.connect(DB_PATH)
    db.row_factory = sqlite3.Row
    db.executescript(
        'PRAGMA journal_mode=WAL;'
        'CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT);'
        'CREATE TABLE IF NOT EXISTS items(id INTEGER PRIMARY KEY, kind TEXT NOT NULL, text TEXT NOT NULL, source TEXT,'
        ' created INTEGER, updated INTEGER, pinned INTEGER DEFAULT 0, embedding BLOB, emb_model TEXT);'
        'CREATE VIRTUAL TABLE IF NOT EXISTS items_fts USING fts5(norm, tokenize="unicode61 remove_diacritics 2");'
        'CREATE TABLE IF NOT EXISTS summaries(id INTEGER PRIMARY KEY, chat_id TEXT, title TEXT, summary TEXT NOT NULL,'
        ' source TEXT, created INTEGER, embedding BLOB, emb_model TEXT);'
        'CREATE VIRTUAL TABLE IF NOT EXISTS summaries_fts USING fts5(norm, tokenize="unicode61 remove_diacritics 2");'
        'CREATE TABLE IF NOT EXISTS files(id INTEGER PRIMARY KEY, path TEXT NOT NULL, hash TEXT, chunk_no INTEGER, chunk TEXT,'
        ' indexed INTEGER, embedding BLOB, emb_model TEXT);'
        'CREATE INDEX IF NOT EXISTS files_path ON files(path);'
        'CREATE VIRTUAL TABLE IF NOT EXISTS files_fts USING fts5(norm, tokenize="unicode61 remove_diacritics 2");'
    )
    # 5.12 migration: confidence / last_used / muted on items (older stores gain the columns in place).
    cols = [r[1] for r in db.execute('PRAGMA table_info(items)')]
    if 'confidence' not in cols:
        db.execute('ALTER TABLE items ADD COLUMN confidence REAL DEFAULT 0.7')
    if 'last_used' not in cols:
        db.execute('ALTER TABLE items ADD COLUMN last_used INTEGER')
    if 'muted' not in cols:
        db.execute('ALTER TABLE items ADD COLUMN muted INTEGER DEFAULT 0')
    db.execute("INSERT OR IGNORE INTO meta(key, value) VALUES('schema', '2')")
    db.commit()
    return db


def fts_put(db, table, rowid, text):
    db.execute('DELETE FROM %s_fts WHERE rowid=?' % table, (rowid,))
    db.execute('INSERT INTO %s_fts(rowid, norm) VALUES(?, ?)' % table, (rowid, normalize(text)))


def fts_del(db, table, rowid):
    db.execute('DELETE FROM %s_fts WHERE rowid=?' % table, (rowid,))


def item_dict(r, score=None):
    d = {'id': r['id'], 'kind': r['kind'], 'text': r['text'], 'source': r['source'] or '', 'created': r['created'],
         'updated': r['updated'], 'pinned': bool(r['pinned']),
         'confidence': r['confidence'] if r['confidence'] is not None else 0.7,
         'last_used': r['last_used'], 'muted': bool(r['muted'])}
    if score is not None:
        d['score'] = round(score, 5)
    return d


# ------------------------------------------------------------------ embeddings

def pack(v):
    return array.array('f', v).tobytes()


def unpack(b):
    a = array.array('f')
    a.frombytes(b)
    return a


def unit(v):
    n = math.sqrt(sum(x * x for x in v)) or 1.0
    return [x / n for x in v]


class Embedder(object):
    # Offline embeddings: llama-server --embedding on a free local port, started on first use and stopped at exit.
    # ARMANX_EMBED_URL reuses a server that already runs. ARMANX_MEM_FAKE_EMBED=1: hashed bag of words (tests only).
    def __init__(self):
        self.model = None
        self.url = None
        self.proc = None
        self.failed = False
        self.fake = os.environ.get('ARMANX_MEM_FAKE_EMBED') == '1'
        if self.fake:
            self.model = 'fake'
            return
        if os.environ.get('ARMANX_MEM_NO_EMBED') == '1':
            return
        # EmbeddingGemma first when several are installed (the tested default), then by name
        models = sorted(glob.glob(os.path.join(EMBED_DIR, '*.gguf')), key=lambda p: (0 if 'embeddinggemma' in p.lower() else 1, p))
        want = os.environ.get('ARMANX_EMBED_MODEL')
        if want:
            models = [m for m in models if os.path.basename(m) == want] or models
        if models:
            self.path = models[0]
            self.model = os.path.basename(self.path)

    @property
    def available(self):
        return self.model is not None and not self.failed and (self.fake or self.server_bin() is not None or bool(os.environ.get('ARMANX_EMBED_URL')))

    def server_bin(self):
        for d in sorted(glob.glob(LLAMA_DIRS), reverse=True):
            p = os.path.join(d, 'llama-server')
            if os.path.isfile(p):
                return p
        return None

    def pooling(self):
        # EmbeddingGemma and bge-m3: the GGUF's own pooling (mean + dense layers, CLS). e5: mean.
        m = (self.model or '').lower()
        return ['--pooling', 'mean'] if 'e5' in m else []

    def prefix(self, kind):
        m = (self.model or '').lower()
        if 'embeddinggemma' in m:
            return 'task: search result | query: ' if kind == 'query' else 'title: none | text: '
        if 'e5' in m:
            return 'query: ' if kind == 'query' else 'passage: '
        return ''

    def _start(self):
        env_url = os.environ.get('ARMANX_EMBED_URL')
        if env_url:
            self.url = env_url.rstrip('/')
            return
        exe = self.server_bin()
        if exe is None:
            raise RuntimeError('no llama.cpp engine (install the offline model engine first)')
        s = socket.socket()
        s.bind(('127.0.0.1', 0))
        port = s.getsockname()[1]
        s.close()
        env = dict(os.environ)
        env['LD_LIBRARY_PATH'] = os.path.dirname(exe)
        env.pop('LLAMA_API_KEY', None)
        cmd = [exe, '-m', self.path, '--embedding', '--host', '127.0.0.1', '--port', str(port), '-c', '2048', '-b', '2048',
               '-ub', '2048', '-t', os.environ.get('ARMANX_THREADS', '4'), '--no-webui'] + self.pooling()
        self.proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=env)
        atexit.register(self.stop)
        self.url = 'http://127.0.0.1:%d' % port
        t0 = time.time()
        while time.time() - t0 < 90:
            if self.proc.poll() is not None:
                raise RuntimeError('llama-server (embedding) exited with %s' % self.proc.returncode)
            try:
                with urllib.request.urlopen(self.url + '/health', timeout=2) as r:
                    if r.status == 200:
                        return
            except Exception:
                pass
            time.sleep(0.25)
        raise RuntimeError('embedding server did not start')

    def stop(self):
        if self.proc is not None and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(5)
            except Exception:
                self.proc.kill()
        self.proc = None

    def embed(self, texts, kind='passage'):
        if not texts:
            return []
        if self.fake:
            out = []
            for t in texts:
                v = [0.0] * 64
                for tok in tokens(t):
                    h = int(hashlib.md5(tok.encode('utf-8')).hexdigest(), 16)
                    v[h % 64] += 1.0
                out.append(unit(v))
            return out
        try:
            if self.url is None:
                self._start()
            out = []
            for i in range(0, len(texts), 16):
                batch = [self.prefix(kind) + t[:2000] for t in texts[i:i + 16]]
                req = urllib.request.Request(self.url + '/v1/embeddings', data=json.dumps({'input': batch}).encode('utf-8'),
                                             headers={'Content-Type': 'application/json'})
                with urllib.request.urlopen(req, timeout=120) as r:
                    data = json.loads(r.read().decode('utf-8'))['data']
                data.sort(key=lambda d: d.get('index', 0))
                out.extend(unit(d['embedding']) for d in data)
            return out
        except Exception as e:
            self.failed = True
            sys.stderr.write('armanx-mem: embeddings off (%s); keyword search only\n' % e)
            return None


EMB = None


def embedder():
    global EMB
    if EMB is None:
        EMB = Embedder()
    return EMB


def cosine(a, b):
    return sum(x * y for x, y in zip(a, b))


def backfill(db, table, textcol, limit=256):
    # Embeds rows that have no vector for the current model (new rows, imports, a model switch).
    e = embedder()
    if not e.available:
        return
    rows = db.execute('SELECT id, %s AS t FROM %s WHERE emb_model IS NULL OR emb_model != ? LIMIT ?' % (textcol, table),
                      (e.model, limit)).fetchall()
    if not rows:
        return
    vecs = e.embed([r['t'] for r in rows], 'passage')
    if not vecs:
        return
    for r, v in zip(rows, vecs):
        db.execute('UPDATE %s SET embedding=?, emb_model=? WHERE id=?' % table, (pack(v), e.model, r['id']))
    db.commit()


def vec_min(model):
    # Similarity a hit needs from the vectors alone (measured in the sandbox for EmbeddingGemma: related >= 0.46,
    # unrelated <= 0.37 across Persian/English; e5 scores everything high; bge-m3 is spread wider).
    m = (model or '').lower()
    if 'embeddinggemma' in m:
        return 0.40
    if 'e5' in m:
        return 0.82
    if 'bge' in m:
        return 0.50
    return 0.35


def dup_min(model):
    # Similarity above which a new memory is the same as a stored one (EmbeddingGemma, measured: a paraphrase 0.95,
    # "cat" vs "dog" 0.89, "tea" vs "coffee" 0.78).
    m = (model or '').lower()
    if 'embeddinggemma' in m:
        return 0.93
    if 'e5' in m:
        return 0.97
    if 'bge' in m:
        return 0.93
    return 0.999


# ------------------------------------------------------------------ hybrid search

def rrf(fts_ids, vec_ids, k=RRF_K):
    # Reciprocal rank fusion of two ranked id lists: score = sum 1/(k + rank) (rank from 1).
    score = {}
    for lst in (fts_ids, vec_ids):
        for rank, i in enumerate(lst, 1):
            score[i] = score.get(i, 0.0) + 1.0 / (k + rank)
    return sorted(score.items(), key=lambda kv: (-kv[1], kv[0]))


def ranked(db, table, textcol, query, k, where='', args=()):
    q = fts_query(query)
    fts = []
    if q:
        try:
            sql = ('SELECT t.id, f.norm FROM %s_fts f JOIN %s t ON t.id=f.rowid WHERE %s_fts MATCH ? %s ORDER BY bm25(%s_fts) LIMIT ?'
                   % (table, table, table, where, table))
            fts = [(r[0], r[1]) for r in db.execute(sql, (q,) + tuple(args) + (max(k * 4, 20),))]
        except sqlite3.OperationalError:
            fts = []
    kw = keywords(query)
    if not fts and kw:
        # 3.5: keyword fallback when FTS5 finds nothing (or the MATCH syntax failed): a plain scan of the normalized
        # text, so a row added a moment ago is always findable even without an embedding model.
        try:
            conds = ' OR '.join(['f.norm LIKE ?'] * min(len(kw), 12))
            sql = ('SELECT t.id, f.norm FROM %s_fts f JOIN %s t ON t.id=f.rowid WHERE (%s) %s LIMIT ?'
                   % (table, table, conds, where))
            fts = [(r[0], r[1]) for r in db.execute(sql, tuple('%' + t + '%' for t in kw[:12]) + tuple(args) + (max(k * 4, 20),))]
        except sqlite3.OperationalError:
            fts = []
    cov = dict((i, coverage(kw, n)) for i, n in fts)
    vec_ids = []
    e = embedder()
    mode = 'keyword'
    if e.available:
        backfill(db, table, textcol)
        qv = e.embed([query], 'query') if e.available else None
        if qv:
            mode = 'hybrid'
            qv = qv[0]
            sims = []
            sql = 'SELECT id, embedding FROM %s t WHERE emb_model=? %s' % (table, where)
            for r in db.execute(sql, (e.model,) + tuple(args)):
                sims.append((cosine(qv, unpack(r['embedding'])), r['id']))
            sims.sort(reverse=True)
            floor = vec_min(e.model)
            vec_ids = [i for s, i in sims[:max(k * 4, 20)] if s >= floor]
    if mode == 'hybrid':
        # a keyword-only hit must carry at least half of the query's keywords (one common word is not enough)
        fts_ids = [i for i, _ in fts if i in vec_ids or cov.get(i, 0) >= 0.5]
    else:
        fts_ids = [i for i, _ in fts if cov.get(i, 0) >= 0.34 or len(kw) == 1]
    return rrf(fts_ids, vec_ids)[:k], mode


def rank_adjust(score, confidence, last_used, updated, at=None):
    # 5.12: relevance stays first, but a trusted, recently used memory beats a stale, doubted one of similar
    # relevance. Pure, so the app mirrors it (Memory.rankScore) and tests pin both.
    at = at or now()
    conf = 0.7 if confidence is None else max(0.0, min(1.0, confidence))
    stamp = last_used or updated or at
    age_days = max(0.0, (at - stamp) / 86400.0)
    fresh = 1.0 / (1.0 + age_days / 90.0)  # halves about every three months untouched
    return score * (0.6 + 0.8 * conf) * (0.75 + 0.25 * fresh)


def search_items(db, query, k=8, kind=None):
    where, args = 'AND COALESCE(t.muted,0)=0', ()
    if kind:
        where += ' AND t.kind=?'
        args = (kind,)
    hits, mode = ranked(db, 'items', 'text', query, k, where, args)
    out = []
    for i, s in hits:
        r = db.execute('SELECT * FROM items WHERE id=?', (i,)).fetchone()
        if r is not None and not r['muted']:
            out.append(item_dict(r, rank_adjust(s, r['confidence'], r['last_used'], r['updated'])))
    out.sort(key=lambda d: -d['score'])
    return out[:k], mode


def search_summaries(db, query, k=3):
    hits, _ = ranked(db, 'summaries', 'summary', query, k)
    out = []
    for i, s in hits:
        r = db.execute('SELECT * FROM summaries WHERE id=?', (i,)).fetchone()
        if r is not None:
            out.append({'id': r['id'], 'chat_id': r['chat_id'] or '', 'title': r['title'] or '', 'summary': r['summary'],
                        'created': r['created'], 'score': round(s, 5)})
    return out


def search_files(db, query, k=3):
    hits, _ = ranked(db, 'files', 'chunk', query, k)
    out = []
    for i, s in hits:
        r = db.execute('SELECT * FROM files WHERE id=?', (i,)).fetchone()
        if r is not None:
            out.append({'id': r['id'], 'path': r['path'], 'chunk_no': r['chunk_no'], 'text': r['chunk'], 'score': round(s, 5)})
    return out


# ------------------------------------------------------------------ writes

def find_duplicate(db, text):
    cands = []
    q = fts_query(text)
    if q:
        try:
            cands = [r[0] for r in db.execute('SELECT rowid FROM items_fts WHERE items_fts MATCH ? ORDER BY bm25(items_fts) LIMIT 30', (q,))]
        except sqlite3.OperationalError:
            cands = []
    for i in cands:
        r = db.execute('SELECT * FROM items WHERE id=?', (i,)).fetchone()
        if r is not None and similar(r['text'], text):
            return r
    # same meaning in other words (or the other language): vectors, when an embedding model is there
    e = embedder()
    if e.available:
        backfill(db, 'items', 'text')
        v = e.embed([text], 'passage') if e.available else None
        if v:
            best, best_id = 0.0, None
            for r in db.execute('SELECT id, embedding FROM items WHERE emb_model=?', (e.model,)):
                c = cosine(v[0], unpack(r['embedding']))
                if c > best:
                    best, best_id = c, r['id']
            if best_id is not None and best >= dup_min(e.model):
                return db.execute('SELECT * FROM items WHERE id=?', (best_id,)).fetchone()
    return None


def demote_conflicts(db, text, kind):
    # 5.12: a newer memory about the same thing with the opposite polarity («دیگر دوست ندارد») does not delete the
    # older one; it lowers its confidence so ranking and the memory screen can surface it for the user to decide.
    neg_new = bool(set(tokens(text)) & _NEG)
    nt = set(tokens(text)) - STOP
    if len(nt) < 2:
        return 0
    n = 0
    for r in db.execute('SELECT * FROM items WHERE kind=? AND COALESCE(muted,0)=0', (kind,)).fetchall():
        if similar(r['text'], text):
            continue
        ot = set(tokens(r['text'])) - STOP
        if not ot:
            continue
        overlap = len(nt & ot) / float(min(len(nt), len(ot)))
        if overlap >= 0.5 and bool(ot & _NEG) != neg_new:
            db.execute('UPDATE items SET confidence=MIN(COALESCE(confidence,0.7), 0.3) WHERE id=?', (r['id'],))
            n += 1
    return n


def add_item(db, text, kind='note', source='', pinned=False, force=False, confidence=0.7):
    text = (text or '').strip()
    if not text:
        raise ValueError('empty text')
    if looks_secret(text):
        raise ValueError('secrets are never stored as memories')
    if kind not in KINDS:
        raise ValueError('kind must be one of ' + ', '.join(KINDS))
    if not force:
        dup = find_duplicate(db, text)
        if dup is not None:
            db.execute('UPDATE items SET updated=?, pinned=MAX(pinned, ?), confidence=MAX(COALESCE(confidence,0.7), ?) WHERE id=?',
                       (now(), 1 if pinned else 0, confidence, dup['id']))
            db.commit()
            return dup['id'], True
    demote_conflicts(db, text, kind)
    t = now()
    cur = db.execute('INSERT INTO items(kind, text, source, created, updated, pinned, confidence) VALUES(?,?,?,?,?,?,?)',
                     (kind, text[:4000], source[:200], t, t, 1 if pinned else 0, confidence))
    fts_put(db, 'items', cur.lastrowid, text)
    db.commit()
    return cur.lastrowid, False


def consolidate(db):
    # 5.12 light consolidation, run inside summarize-chat (the call that already happens): too many loose
    # preference items -> the strongest unpinned ones move into the taste profile and leave the item list.
    rows = db.execute("SELECT * FROM items WHERE kind='preference' AND pinned=0 AND COALESCE(muted,0)=0"
                      ' ORDER BY COALESCE(confidence,0.7) DESC, updated DESC').fetchall()
    if len(rows) <= CONSOLIDATE_AT:
        return 0
    promote = rows[:5]
    with open(PROFILE, encoding='utf-8') as f:
        prof = f.read()
    prof, added = apply_taste(prof, {'interests': [r['text'] for r in promote]})
    if added:
        with open(PROFILE, 'w', encoding='utf-8') as f:
            f.write(prof)
    for r in promote:
        fts_del(db, 'items', r['id'])
        db.execute('DELETE FROM items WHERE id=?', (r['id'],))
    db.commit()
    return len(promote)


def add_summary(db, summary, chat_id='', title='', source=''):
    summary = (summary or '').strip()
    if not summary:
        return None
    if chat_id:
        # one summary per chat: a newer one replaces it
        for r in db.execute('SELECT id FROM summaries WHERE chat_id=?', (chat_id,)).fetchall():
            fts_del(db, 'summaries', r['id'])
        db.execute('DELETE FROM summaries WHERE chat_id=?', (chat_id,))
    cur = db.execute('INSERT INTO summaries(chat_id, title, summary, source, created) VALUES(?,?,?,?,?)',
                     (chat_id, title[:200], summary[:4000], source[:200], now()))
    fts_put(db, 'summaries', cur.lastrowid, (title or '') + ' ' + summary)
    db.commit()
    return cur.lastrowid


# ------------------------------------------------------------------ files

def file_text(path):
    low = path.lower()
    if low.endswith('.pdf'):
        try:
            return subprocess.run(['pdftotext', '-enc', 'UTF-8', path, '-'], capture_output=True, timeout=300).stdout.decode('utf-8', 'replace')
        except Exception:
            return None
    if low.endswith(('.png', '.jpg', '.jpeg', '.webp', '.bmp', '.gif')):
        # 5.24: screenshot/image text via the optional OCR toolkit (Persian+English); absent = skipped honestly
        if not shutil.which('armanx-ocr'):
            return None
        try:
            return subprocess.run(['armanx-ocr', path, 'fas+eng'], capture_output=True, timeout=300).stdout.decode('utf-8', 'replace')
        except Exception:
            return None
    if low.endswith(('.docx', '.odt', '.epub')):
        try:
            return subprocess.run(['pandoc', path, '-t', 'plain'], capture_output=True, timeout=300).stdout.decode('utf-8', 'replace')
        except Exception:
            return None
    if low.endswith(TEXT_EXT) or '.' not in os.path.basename(path):
        with open(path, 'rb') as f:
            b = f.read(4 * 1024 * 1024)
        if b'\0' in b[:4096]:
            return None
        return b.decode('utf-8', 'replace')
    return None


def chunks(text, size=900, overlap=120):
    text = text.replace('\r\n', '\n').strip()
    out, i = [], 0
    while i < len(text):
        end = min(len(text), i + size)
        if end < len(text):
            cut = text.rfind('\n', i + size // 2, end)
            if cut < 0:
                cut = text.rfind(' ', i + size // 2, end)
            if cut > i:
                end = cut
        piece = text[i:end].strip()
        if piece:
            out.append(piece)
        if end >= len(text):
            break
        i = max(end - overlap, i + 1)
    return out


def index_path(db, root, max_mb=20):
    done, skipped, removed = [], [], 0
    paths = []
    if os.path.isdir(root):
        for d, dirs, fs in os.walk(root):
            dirs[:] = [x for x in dirs if not x.startswith('.') and x not in ('node_modules', 'build', '__pycache__', 'venv')]
            for f in fs:
                if not f.startswith('.'):
                    paths.append(os.path.join(d, f))
    elif os.path.isfile(root):
        paths = [root]
    else:
        raise ValueError('not found: ' + root)
    for p in sorted(paths)[:2000]:
        p = os.path.abspath(p)
        try:
            if os.path.getsize(p) > max_mb * 1024 * 1024:
                skipped.append(p)
                continue
            with open(p, 'rb') as f:
                h = hashlib.sha256(f.read()).hexdigest()
        except OSError:
            skipped.append(p)
            continue
        old = db.execute('SELECT hash FROM files WHERE path=? LIMIT 1', (p,)).fetchone()
        if old is not None and old['hash'] == h:
            continue
        text = file_text(p)
        if not text or not text.strip():
            skipped.append(p)
            continue
        removed += unindex(db, p, commit=False)
        t = now()
        for n, c in enumerate(chunks(text)[:400]):
            cur = db.execute('INSERT INTO files(path, hash, chunk_no, chunk, indexed) VALUES(?,?,?,?,?)', (p, h, n, c, t))
            fts_put(db, 'files', cur.lastrowid, os.path.basename(p) + ' ' + c)
        done.append(p)
    db.commit()
    backfill(db, 'files', 'chunk', limit=5000)
    return done, skipped


def index_text(db, display_path, text):
    # 5.24: already-extracted text (a phone file or its OCR) under a display path like phone://Screenshots/a.png,
    # in the same chunk store as guest files, so one search covers both. Re-indexing replaces the old chunks.
    text = (text or '').strip()
    if not text:
        return 0
    h = hashlib.sha256(text.encode('utf-8')).hexdigest()
    old = db.execute('SELECT hash FROM files WHERE path=? LIMIT 1', (display_path,)).fetchone()
    if old is not None and old['hash'] == h:
        return 0
    unindex(db, display_path, commit=False)
    t = now()
    n = 0
    for n, c in enumerate(chunks(text[:400000])[:400]):
        cur = db.execute('INSERT INTO files(path, hash, chunk_no, chunk, indexed) VALUES(?,?,?,?,?)',
                         (display_path, h, n, c, t))
        fts_put(db, 'files', cur.lastrowid, os.path.basename(display_path) + ' ' + c)
    db.commit()
    backfill(db, 'files', 'chunk', limit=5000)
    return n + 1


def unindex(db, path, commit=True):
    if '://' not in path:
        path = os.path.abspath(path)
    rows = db.execute('SELECT id FROM files WHERE path=? OR path LIKE ?', (path, path.rstrip('/') + '/%')).fetchall()
    for r in rows:
        fts_del(db, 'files', r['id'])
        db.execute('DELETE FROM files WHERE id=?', (r['id'],))
    if commit:
        db.commit()
    return len(rows)


# ------------------------------------------------------------------ export / import

def dump(db):
    items = [item_dict(r) for r in db.execute('SELECT * FROM items ORDER BY id')]
    sums = [{'chat_id': r['chat_id'] or '', 'title': r['title'] or '', 'summary': r['summary'], 'source': r['source'] or '',
             'created': r['created']} for r in db.execute('SELECT * FROM summaries ORDER BY id')]
    files = [{'path': r['path'], 'hash': r['hash'], 'chunk_no': r['chunk_no'], 'chunk': r['chunk'], 'indexed': r['indexed']}
             for r in db.execute('SELECT * FROM files ORDER BY path, chunk_no')]
    with open(PROFILE, encoding='utf-8') as f:
        profile = f.read()
    return {'format': 'armanx-memory', 'version': 1, 'exported': now(), 'profile': profile, 'items': items,
            'summaries': sums, 'files': files}


def export(db, out):
    data = dump(db)
    if out.lower().endswith('.zip'):
        with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
            z.writestr('memory.json', json.dumps(data, ensure_ascii=False, indent=1))
            z.writestr('profile.md', data['profile'])
    else:
        with open(out, 'w', encoding='utf-8') as f:
            json.dump(data, f, ensure_ascii=False, indent=1)
    return {'path': out, 'items': len(data['items']), 'summaries': len(data['summaries']), 'files': len(data['files'])}


def clear(db):
    for t in ('items', 'summaries', 'files'):
        db.execute('DELETE FROM %s' % t)
        db.execute('DELETE FROM %s_fts' % t)
    db.commit()


def do_import(db, src, replace=False):
    if src.lower().endswith('.zip'):
        with zipfile.ZipFile(src) as z:
            data = json.loads(z.read('memory.json').decode('utf-8'))
    else:
        with open(src, encoding='utf-8') as f:
            data = json.load(f)
    if data.get('format') != 'armanx-memory':
        raise ValueError('not a Nova memory export')
    if replace:
        clear(db)
    added = dup = 0
    for it in data.get('items', []):
        kind = it.get('kind') if it.get('kind') in KINDS else 'note'
        i, d = add_item(db, it.get('text', ''), kind, it.get('source', 'import'), bool(it.get('pinned')))
        if d:
            dup += 1
        else:
            added += 1
            if it.get('created'):
                db.execute('UPDATE items SET created=? WHERE id=?', (int(it['created']), i))
            if it.get('confidence') is not None or it.get('muted'):
                db.execute('UPDATE items SET confidence=?, muted=? WHERE id=?',
                           (float(it.get('confidence', 0.7)), 1 if it.get('muted') else 0, i))
    for s in data.get('summaries', []):
        if not db.execute('SELECT 1 FROM summaries WHERE summary=?', (s.get('summary', ''),)).fetchone():
            add_summary(db, s.get('summary', ''), s.get('chat_id', ''), s.get('title', ''), s.get('source', 'import'))
    for c in data.get('files', []):
        if not db.execute('SELECT 1 FROM files WHERE path=? AND chunk_no=? AND hash=?', (c['path'], c['chunk_no'], c.get('hash'))).fetchone():
            cur = db.execute('INSERT INTO files(path, hash, chunk_no, chunk, indexed) VALUES(?,?,?,?,?)',
                             (c['path'], c.get('hash'), c['chunk_no'], c['chunk'], c.get('indexed') or now()))
            fts_put(db, 'files', cur.lastrowid, os.path.basename(c['path']) + ' ' + c['chunk'])
    prof = data.get('profile')
    if prof and (replace or open(PROFILE, encoding='utf-8').read().strip() == PROFILE_TEMPLATE.strip()):
        with open(PROFILE, 'w', encoding='utf-8') as f:
            f.write(prof)
    db.commit()
    return {'added': added, 'duplicates': dup}


# ------------------------------------------------------------------ cli

def emit(args, obj, human):
    if args.json:
        sys.stdout.write(json.dumps(obj, ensure_ascii=False) + '\n')
    else:
        sys.stdout.write(human if human.endswith('\n') else human + '\n')


def fmt_items(items):
    if not items:
        return '(nothing)'
    return '\n'.join('#%d [%s]%s %s' % (i['id'], i['kind'], ' *' if i['pinned'] else '', i['text']) for i in items)


def read_text(v):
    if v == '-':
        return sys.stdin.read()
    return v


def main(argv=None):
    p = argparse.ArgumentParser(prog='armanx-mem', description='Nova shared long-term memory (local, all models).')
    p.add_argument('--json', action='store_true', help='JSON output')
    sub = p.add_subparsers(dest='cmd')
    a = sub.add_parser('add', help='remember something');
    a.add_argument('text'); a.add_argument('--kind', default='note', choices=KINDS); a.add_argument('--source', default='')
    a.add_argument('--pin', action='store_true'); a.add_argument('--force', action='store_true', help='skip the duplicate check')
    s = sub.add_parser('search', help='hybrid search'); s.add_argument('query'); s.add_argument('-k', type=int, default=8)
    s.add_argument('--kind', choices=KINDS); s.add_argument('--all', action='store_true', help='also summaries and indexed files')
    r = sub.add_parser('recall', help='profile + relevant memories for a prompt (JSON for the app)')
    r.add_argument('query'); r.add_argument('-k', type=int, default=6)
    l = sub.add_parser('list'); l.add_argument('--kind', choices=KINDS); l.add_argument('--pinned', action='store_true')
    l.add_argument('--limit', type=int, default=200); l.add_argument('--offset', type=int, default=0)
    g = sub.add_parser('get'); g.add_argument('id', type=int)
    e = sub.add_parser('edit'); e.add_argument('id', type=int); e.add_argument('--text'); e.add_argument('--kind', choices=KINDS)
    f = sub.add_parser('forget', help='delete items (or --summary ids)'); f.add_argument('ids', type=int, nargs='+')
    f.add_argument('--summary', action='store_true')
    for n in ('pin', 'unpin', 'mute', 'unmute'):
        x = sub.add_parser(n); x.add_argument('id', type=int)
    pu = sub.add_parser('prune', help='old, low-confidence items (delete only with --yes)')
    pu.add_argument('--days', type=int, default=180); pu.add_argument('--max-confidence', type=float, default=0.4)
    pu.add_argument('--yes', action='store_true')
    pr = sub.add_parser('profile', help='profile show | edit | set (stdin) | path'); pr.add_argument('action', nargs='?', default='show',
                                                                                                     choices=('show', 'edit', 'set', 'path'))
    sc = sub.add_parser('summarize-chat', help='save a chat summary + candidate memories (JSON {"summary","memories":[{kind,text}]} or text)')
    sc.add_argument('input', help='file or - for stdin'); sc.add_argument('--chat-id', default=''); sc.add_argument('--title', default='')
    sc.add_argument('--source', default='')
    sm = sub.add_parser('summaries'); sm.add_argument('--limit', type=int, default=50)
    ix = sub.add_parser('index', help='index a file or folder for search'); ix.add_argument('path'); ix.add_argument('--max-mb', type=int, default=20)
    ux = sub.add_parser('unindex'); ux.add_argument('path')
    it = sub.add_parser('index-text', help='index extracted text under a display path (phone files, OCR)')
    it.add_argument('--path', required=True); it.add_argument('--file', required=True)
    sub.add_parser('files', help='indexed files')
    ex = sub.add_parser('export'); ex.add_argument('out', help='file.zip or file.json')
    im = sub.add_parser('import'); im.add_argument('src'); im.add_argument('--replace', action='store_true')
    sub.add_parser('stats')
    sub.add_parser('reembed', help='recompute all vectors with the current embedding model')
    cl = sub.add_parser('clear', help='delete everything except the profile'); cl.add_argument('--yes', action='store_true')
    args = p.parse_args(argv)
    if not args.cmd:
        p.print_help()
        return 2
    db = connect()
    c = args.cmd
    try:
        if c == 'add':
            i, dup = add_item(db, read_text(args.text), args.kind, args.source, args.pin, args.force)
            backfill(db, 'items', 'text', limit=32)
            emit(args, {'id': i, 'duplicate': dup}, ('already known as #%d' if dup else 'saved #%d') % i)
        elif c == 'search':
            items, mode = search_items(db, args.query, args.k, args.kind)
            res = {'mode': mode, 'items': items}
            human = fmt_items(items)
            if args.all:
                res['summaries'] = search_summaries(db, args.query, 3)
                res['files'] = search_files(db, args.query, 3)
                human += ''.join('\n~ chat "%s": %s' % (x['title'], x['summary'][:300]) for x in res['summaries'])
                human += ''.join('\n@ %s: %s' % (x['path'], x['text'][:300].replace('\n', ' ')) for x in res['files'])
            emit(args, res, human)
        elif c == 'recall':
            items, mode = search_items(db, args.query, args.k)
            seen = set(i['id'] for i in items)
            pinned = [item_dict(r) for r in db.execute('SELECT * FROM items WHERE pinned=1 AND COALESCE(muted,0)=0 ORDER BY updated DESC LIMIT 12') if r['id'] not in seen]
            used = [i['id'] for i in items] + [i['id'] for i in pinned]
            if used:
                db.execute('UPDATE items SET last_used=? WHERE id IN (%s)' % ','.join('?' * len(used)), [now()] + used)
                db.commit()
            with open(PROFILE, encoding='utf-8') as fh:
                prof = fh.read()
            res = {'mode': mode, 'profile': prof, 'pinned': pinned, 'items': items,
                   'summaries': search_summaries(db, args.query, 2), 'files': search_files(db, args.query, 2)}
            emit(args, res, json.dumps(res, ensure_ascii=False, indent=1))
        elif c == 'list':
            q, a2 = 'SELECT * FROM items WHERE 1=1', []
            if args.kind:
                q += ' AND kind=?'; a2.append(args.kind)
            if args.pinned:
                q += ' AND pinned=1'
            q += ' ORDER BY pinned DESC, updated DESC LIMIT ? OFFSET ?'
            items = [item_dict(r) for r in db.execute(q, a2 + [args.limit, args.offset])]
            emit(args, {'items': items, 'total': db.execute('SELECT COUNT(*) FROM items').fetchone()[0]}, fmt_items(items))
        elif c == 'get':
            r = db.execute('SELECT * FROM items WHERE id=?', (args.id,)).fetchone()
            if r is None:
                raise ValueError('no item #%d' % args.id)
            emit(args, item_dict(r), fmt_items([item_dict(r)]))
        elif c == 'edit':
            r = db.execute('SELECT * FROM items WHERE id=?', (args.id,)).fetchone()
            if r is None:
                raise ValueError('no item #%d' % args.id)
            text = read_text(args.text).strip() if args.text is not None else r['text']
            if not text:
                raise ValueError('empty text')
            db.execute('UPDATE items SET text=?, kind=?, updated=?, embedding=CASE WHEN ?=text THEN embedding ELSE NULL END,'
                       ' emb_model=CASE WHEN ?=text THEN emb_model ELSE NULL END WHERE id=?',
                       (text, args.kind or r['kind'], now(), text, text, args.id))
            fts_put(db, 'items', args.id, text)
            db.commit()
            emit(args, {'id': args.id, 'ok': True}, 'updated #%d' % args.id)
        elif c == 'forget':
            t = 'summaries' if args.summary else 'items'
            n = 0
            for i in args.ids:
                n += db.execute('DELETE FROM %s WHERE id=?' % t, (i,)).rowcount
                fts_del(db, t, i)
            db.commit()
            emit(args, {'deleted': n}, 'forgot %d' % n)
        elif c in ('pin', 'unpin'):
            n = db.execute('UPDATE items SET pinned=? WHERE id=?', (1 if c == 'pin' else 0, args.id)).rowcount
            db.commit()
            emit(args, {'id': args.id, 'ok': n == 1}, ('%sned #%d' % (c, args.id)) if n else 'no item')
        elif c in ('mute', 'unmute'):
            # «این را دیگر یادآوری نکن»: kept in the store and the memory screen, never recalled again.
            n = db.execute('UPDATE items SET muted=? WHERE id=?', (1 if c == 'mute' else 0, args.id)).rowcount
            db.commit()
            emit(args, {'id': args.id, 'ok': n == 1, 'muted': c == 'mute'}, ('%sd #%d' % (c, args.id)) if n else 'no item')
        elif c == 'prune':
            cutoff = now() - args.days * 86400
            rows = db.execute('SELECT * FROM items WHERE pinned=0 AND COALESCE(confidence,0.7)<=?'
                              ' AND COALESCE(last_used, updated, created, 0)<? ORDER BY updated', (args.max_confidence, cutoff)).fetchall()
            items = [item_dict(r) for r in rows]
            if args.yes:
                for r in rows:
                    fts_del(db, 'items', r['id'])
                    db.execute('DELETE FROM items WHERE id=?', (r['id'],))
                db.commit()
            emit(args, {'items': items, 'deleted': len(items) if args.yes else 0},
                 ('deleted %d' if args.yes else '%d old low-confidence item(s)') % len(items))
        elif c == 'profile':
            if args.action == 'path':
                emit(args, {'path': PROFILE}, PROFILE)
            elif args.action == 'set':
                text = sys.stdin.read()
                with open(PROFILE, 'w', encoding='utf-8') as fh:
                    fh.write(text)
                emit(args, {'ok': True}, 'profile saved')
            elif args.action == 'edit':
                return subprocess.call([os.environ.get('EDITOR') or ('nano' if os.path.exists('/usr/bin/nano') else 'vi'), PROFILE])
            else:
                with open(PROFILE, encoding='utf-8') as fh:
                    prof = fh.read()
                emit(args, {'profile': prof}, prof)
        elif c == 'summarize-chat':
            raw = read_text(args.input) if args.input == '-' else open(args.input, encoding='utf-8').read()
            try:
                data = json.loads(raw)
            except ValueError:
                data = {'summary': raw}
            sid = add_summary(db, data.get('summary', ''), args.chat_id, args.title or data.get('title', ''), args.source)
            added, dups = [], []
            for m in data.get('memories', [])[:12]:
                text = (m.get('text') if isinstance(m, dict) else str(m)) or ''
                kind = m.get('kind') if isinstance(m, dict) and m.get('kind') in KINDS else 'fact'
                if len(text.strip()) < 4:
                    continue
                i, d = add_item(db, text, kind, args.source or 'chat')
                (dups if d else added).append(i)
            taste_added = 0
            if data.get('taste'):
                with open(PROFILE, encoding='utf-8') as fh:
                    prof = fh.read()
                prof, taste_added = apply_taste(prof, data['taste'])
                if taste_added:
                    with open(PROFILE, 'w', encoding='utf-8') as fh:
                        fh.write(prof)
            promoted = consolidate(db)
            backfill(db, 'items', 'text', limit=64)
            backfill(db, 'summaries', 'summary', limit=16)
            emit(args, {'summary_id': sid, 'added': added, 'duplicates': dups, 'taste_added': taste_added, 'promoted': promoted},
                 'summary #%s, %d new, %d already known' % (sid, len(added), len(dups)))
        elif c == 'summaries':
            rows = [{'id': r['id'], 'chat_id': r['chat_id'] or '', 'title': r['title'] or '', 'summary': r['summary'], 'created': r['created']}
                    for r in db.execute('SELECT * FROM summaries ORDER BY created DESC LIMIT ?', (args.limit,))]
            emit(args, {'summaries': rows}, '\n'.join('#%d %s: %s' % (x['id'], x['title'], x['summary']) for x in rows) or '(nothing)')
        elif c == 'index':
            done, skipped = index_path(db, args.path, args.max_mb)
            emit(args, {'indexed': done, 'skipped': skipped}, 'indexed %d file(s), skipped %d' % (len(done), len(skipped)))
        elif c == 'index-text':
            with open(args.file, encoding='utf-8', errors='replace') as fh:
                n = index_text(db, args.path, fh.read())
            emit(args, {'path': args.path, 'chunks': n}, 'indexed %d chunk(s) for %s' % (n, args.path))
        elif c == 'unindex':
            n = unindex(db, args.path)
            emit(args, {'removed_chunks': n}, 'removed %d chunk(s)' % n)
        elif c == 'files':
            rows = [{'path': r[0], 'chunks': r[1], 'indexed': r[2]} for r in db.execute('SELECT path, COUNT(*), MAX(indexed) FROM files GROUP BY path ORDER BY path')]
            emit(args, {'files': rows}, '\n'.join('%s (%d)' % (x['path'], x['chunks']) for x in rows) or '(nothing)')
        elif c == 'export':
            res = export(db, args.out)
            emit(args, res, 'exported %d items to %s' % (res['items'], res['path']))
        elif c == 'import':
            res = do_import(db, args.src, args.replace)
            emit(args, res, 'imported %d new, %d already known' % (res['added'], res['duplicates']))
        elif c == 'stats':
            e = embedder()
            res = {'items': db.execute('SELECT COUNT(*) FROM items').fetchone()[0],
                   'pinned': db.execute('SELECT COUNT(*) FROM items WHERE pinned=1').fetchone()[0],
                   'summaries': db.execute('SELECT COUNT(*) FROM summaries').fetchone()[0],
                   'files': db.execute('SELECT COUNT(DISTINCT path) FROM files').fetchone()[0],
                   'chunks': db.execute('SELECT COUNT(*) FROM files').fetchone()[0],
                   'embedding_model': e.model or '', 'vector_search': bool(e.available),
                   'embedded': db.execute('SELECT COUNT(*) FROM items WHERE emb_model=?', (e.model or '',)).fetchone()[0],
                   'db_bytes': os.path.getsize(DB_PATH), 'dir': HOME, 'version': VERSION}
            emit(args, res, '\n'.join('%s: %s' % kv for kv in res.items()))
        elif c == 'reembed':
            for t in ('items', 'summaries', 'files'):
                db.execute('UPDATE %s SET embedding=NULL, emb_model=NULL' % t)
            db.commit()
            for t, col in (('items', 'text'), ('summaries', 'summary'), ('files', 'chunk')):
                backfill(db, t, col, limit=100000)
            emit(args, {'ok': embedder().available, 'model': embedder().model or ''}, 'done' if embedder().available else 'no embedding model; keyword search only')
        elif c == 'clear':
            if not args.yes:
                raise ValueError('add --yes to delete every memory (the profile stays)')
            clear(db)
            emit(args, {'ok': True}, 'cleared')
    except (ValueError, OSError, KeyError) as ex:
        if args.json:
            sys.stdout.write(json.dumps({'error': str(ex)}, ensure_ascii=False) + '\n')
        sys.stderr.write('armanx-mem: %s\n' % ex)
        return 1
    finally:
        if EMB is not None:
            EMB.stop()
    return 0


if __name__ == '__main__':
    sys.exit(main())
