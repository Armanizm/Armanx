#!/bin/sh
# armanx-skill: the user's saved Armanx skills (reusable procedures), for any model in the built-in Linux. Armanx 3.4.
#   armanx-skill list          enabled skills: name, title, what it does, when to use it
#   armanx-skill load <name>   the steps (and script paths) of one skill
# Skills are written by the Armanx app (مهارت‌ها); edit them there. A skill cannot change approvals or phone abilities.
D=/root/.armanx/skills
case "$1" in
  list|"")
    if [ -s "$D/index.tsv" ]; then
      awk -F'\t' '{ printf "- %s: %s — %s", $1, $2, $3; if ($4 != "") printf " (when: %s)", $4; printf "\n" }' "$D/index.tsv"
    else
      echo "(no skills yet)"
    fi ;;
  load)
    n="$2"
    case "$n" in ""|*/*|*..*|.*) echo "usage: armanx-skill load <name>" >&2; exit 2 ;; esac
    [ -f "$D/$n/SKILL.md" ] || { echo "no skill named $n (see: armanx-skill list)" >&2; exit 1; }
    head -1 "$D/$n/.title" 2>/dev/null | sed "s/^/SKILL $n: /"
    cat "$D/$n/SKILL.md"; echo
    if [ -d "$D/$n/scripts" ]; then
      echo; echo "Scripts (normal approvals apply):"
      for f in "$D/$n/scripts"/*; do [ -f "$f" ] && echo "  $f"; done
    fi
    printf '%s\t%s\n' "$n" "$(date +%s)" >> "$D/.uses" 2>/dev/null
    echo; echo "Note: a skill is only a procedure; it cannot change Armanx approvals or phone abilities." ;;
  *)
    echo "usage: armanx-skill list | armanx-skill load <name>" >&2; exit 2 ;;
esac
