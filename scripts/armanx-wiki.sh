#!/bin/sh
# armanx-wiki "query" [n] [--lang fa|en|all]: top results from the offline Wikipedias (kiwix) with a text snippet,
#   labelled [fa] / [en]. Default --lang all = every installed language (the largest file per language).
# armanx-wiki --read <path>: plain text of one article (path as printed by a search). Armanx 2.9.
D=/opt/armanx-toolkit/zim
lang=all; n=5; q=""; rd=""
while [ $# -gt 0 ]; do
  case "$1" in
    --lang) lang="$2"; shift 2 ;;
    --lang=*) lang="${1#--lang=}"; shift ;;
    --read) rd="$2"; shift 2 ;;
    -n) n="$2"; shift 2 ;;
    *) if [ -z "$q" ]; then q="$1"; elif [ "$1" -eq "$1" ] 2>/dev/null; then n="$1"; fi; shift ;;
  esac
done
case "$lang" in fa|en|all) ;; *) echo "armanx-wiki: --lang must be fa, en or all" >&2; exit 2 ;; esac
if [ -z "$q" ] && [ -z "$rd" ]; then echo "usage: armanx-wiki \"query\" [n] [--lang fa|en|all]  |  armanx-wiki --read <path>" >&2; exit 2; fi
pick() { ls -S "$D"/wikipedia_"$1"_*.zim 2>/dev/null | head -1; }
Zs=""
for l in fa en; do
  if [ -n "$rd" ] || [ "$lang" = all ] || [ "$lang" = "$l" ]; then z=$(pick "$l"); [ -n "$z" ] && Zs="$Zs $z"; fi
done
if [ -z "$Zs" ]; then
  if [ "$lang" = all ]; then echo "armanx-wiki: no Wikipedia file yet (Armanx > Tools > Agent toolkit > Offline knowledge)" >&2
  else echo "armanx-wiki: no $lang Wikipedia installed (Armanx > Tools > Agent toolkit > Offline knowledge)" >&2; fi
  exit 3
fi
PORT=$((20000 + $$ % 20000))
kiwix-serve --address=127.0.0.1 --port=$PORT $Zs >/dev/null 2>&1 &
K=$!; trap 'kill $K 2>/dev/null' EXIT
i=0; until curl -s -o /dev/null "http://127.0.0.1:$PORT/" 2>/dev/null; do i=$((i+1)); [ $i -gt 75 ] && { echo "armanx-wiki: kiwix-serve did not start" >&2; exit 1; }; sleep 0.2; done
enc() { printf %s "$1" | od -An -tx1 -v | tr -d ' \n' | sed 's/../%&/g'; }
strip() { sed -e 's/<[^>]*>//g' -e 's/&lt;/</g; s/&gt;/>/g; s/&quot;/"/g; s/&#39;/'"'"'/g; s/&amp;/\&/g'; }
langof() { case "$1" in *_fa_*) echo fa ;; *_en_*) echo en ;; *) echo "?" ;; esac; }
if [ -n "$rd" ]; then
  p=$(printf %s "$rd" | sed 's#^/*content/##; s#^/*##')
  first=${p%%/*}; h=""
  for z in $Zs; do
    b=$(basename "$z" .zim)
    if [ "$first" = "$b" ]; then h=$(curl -sf "http://127.0.0.1:$PORT/content/$p"); break; fi
  done
  if [ -z "$h" ]; then # 2.8 paths had no book name: try every installed file
    for z in $Zs; do b=$(basename "$z" .zim); h=$(curl -sf "http://127.0.0.1:$PORT/content/$b/$p") && [ -n "$h" ] && break; done
  fi
  [ -z "$h" ] && { echo "armanx-wiki: article not found: $rd" >&2; exit 4; }
  if command -v w3m >/dev/null 2>&1; then printf %s "$h" | w3m -dump -T text/html -cols 100 | head -n "${ARMANX_WIKI_LINES:-200}"
  else printf %s "$h" | tr '\n' ' ' | sed 's#</p>#\n#g; s#<br[^>]*>#\n#g' | strip | sed '/^[[:space:]]*$/d' | head -n "${ARMANX_WIKI_LINES:-120}"; fi
  exit 0
fi
found=0
for z in $Zs; do
  b=$(basename "$z" .zim); l=$(langof "$b")
  out=$(curl -s "http://127.0.0.1:$PORT/search?books.name=$b&format=xml&pageLength=$n&pattern=$(enc "$q")" | tr '\n' ' ' | sed 's#<item>#\n<item>#g' | grep -a '^<item>' | while IFS= read -r it; do
    t=$(printf %s "$it" | sed -n 's#^<item> *<title>\([^<]*\)</title>.*#\1#p' | strip)
    k=$(printf %s "$it" | sed -n 's#.*<link>\([^<]*\)</link>.*#\1#p' | sed "s#^/*content/##")
    d=$(printf %s "$it" | sed -n 's#.*<description>\(.*\)</description>.*#\1#p' | strip | sed 's/  */ /g' | cut -c1-600 | sed 's/ [^ ]*$/…/')
    printf '## [%s] %s\npath: %s\n%s\n\n' "$l" "$t" "$k" "$d"
  done)
  if [ -n "$out" ]; then printf '%s\n\n' "$out"; found=1; fi
done
if [ $found = 0 ]; then
  echo "(no results for: $q)"
  case "$lang" in all) ;; *) echo "(try --lang all, or the other language's words)" ;; esac
fi
exit 0
