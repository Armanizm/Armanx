#!/usr/bin/env python3
# Armanx 3.4: vector similarity between a task and the enabled skills, reusing armanx-mem's offline embedder
# (EmbeddingGemma through llama-server --embedding). Used by the app at the start of an agent run only when the skills
# do not all fit in the prompt budget. Output: {"ok": true, "model": ..., "scores": {name: cosine}} or {"ok": false}.
# Usage: python3 /usr/local/lib/armanx/armanx_skill.py select '<task>'
import hashlib, json, os, sys
sys.path.insert(0, '/usr/local/lib/armanx')
D = os.path.expanduser('~/.armanx/skills')


def main(argv):
    if len(argv) < 3 or argv[1] != 'select':
        sys.stderr.write('usage: armanx_skill.py select <task>\n')
        return 2
    task = argv[2][:2000]
    try:
        idx = json.load(open(os.path.join(D, 'index.json'), encoding='utf-8'))
    except Exception:
        print(json.dumps({'ok': False, 'error': 'no index'}))
        return 0
    import armanx_mem as m
    e = m.embedder()
    if not e.available:
        print(json.dumps({'ok': False, 'error': 'no embedding model'}))
        return 0
    cache_path = os.path.join(D, '.vectors.json')
    try:
        cache = json.load(open(cache_path))
    except Exception:
        cache = {}
    todo, keys = [], []
    for s in idx:
        text = '%s. %s. %s' % (s.get('title', ''), s.get('description', ''), s.get('trigger', ''))
        h = hashlib.sha1(((e.model or '') + '|' + text).encode('utf-8')).hexdigest()
        s['_h'] = h
        if h not in cache:
            todo.append(text)
            keys.append(h)
    if todo:
        vecs = e.embed(todo, 'passage')
        if vecs is None:
            print(json.dumps({'ok': False, 'error': 'embedding failed'}))
            return 0
        for k, v in zip(keys, vecs):
            cache[k] = list(v)
    q = e.embed([task], 'query')
    if q is None:
        print(json.dumps({'ok': False, 'error': 'embedding failed'}))
        return 0
    scores = {s['name']: round(m.cosine(q[0], cache[s['_h']]), 4) for s in idx}
    keep = set(s['_h'] for s in idx)
    try:
        json.dump(dict((k, cache[k]) for k in keep), open(cache_path, 'w'))
    except Exception:
        pass
    print(json.dumps({'ok': True, 'model': e.model, 'scores': scores}))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
