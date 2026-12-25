#!/usr/bin/env python3
"""Armanx 2.3: strings for the new look (fa = values, en = values-en). Idempotent: existing names replaced, new appended."""
import re, os
RES = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'res')

def esc(s):
    s = s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    return s.replace("'", "\\'").replace('"', '\\"')

S = {
 'pref_dynamic': ('رنگ‌ها از تصویر زمینه', 'Colours from wallpaper'),
 'pref_dynamic_hint': ('رنگ برنامه با تصویر زمینهٔ گوشی هماهنگ می‌شود (Material You). خاموش: رنگ‌های خود آرمانکس.',
                       'Match the app to your wallpaper (Material You). Off: the Armanx colours.'),
 'celebrate_task': ('کار تمام شد! 🎉', 'All done! 🎉'),
 'celebrate_model': ('مدل آفلاین آماده است! 🎉', 'The offline model is ready! 🎉'),
 'celebrate_apk': ('یک اپ تازه ساخته شد! 🎉', 'A new app was built! 🎉'),
}

def apply(path, idx):
    s = open(path, encoding='utf-8').read()
    for name, pair in S.items():
        line = '    <string name="%s">%s</string>' % (name, esc(pair[idx]))
        pat = re.compile(r'    <string name="%s"( [^>]*)?>.*?</string>' % re.escape(name), re.S)
        if pat.search(s): s = pat.sub(lambda m: line, s, count=1)
        else: s = s.replace('</resources>', line + '\n</resources>')
    open(path, 'w', encoding='utf-8').write(s)

apply(os.path.join(RES, 'values', 'strings.xml'), 0)
apply(os.path.join(RES, 'values-en', 'strings.xml'), 1)
print('ok', len(S))
