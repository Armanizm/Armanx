package com.ayar.agent.agent

/** 3.0: the shell lines the agent's tools run inside the built-in Linux (pure, unit tested). */
object AgentCommands {
    fun q(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    const val MAX_TIMEOUT = 900
    fun timeout(sec: Int, def: Int = 120) = (if (sec <= 0) def else sec).coerceIn(5, MAX_TIMEOUT)

    fun shell(cmd: String, timeoutSec: Int, ws: String = AgentPaths.WORKSPACE): String =
        "mkdir -p ${q(ws)} && cd ${q(ws)} && timeout -k 5 ${timeout(timeoutSec)} bash -c ${q(cmd)} 2>&1"

    fun python(script: String, timeoutSec: Int, ws: String = AgentPaths.WORKSPACE): String =
        "cd ${q(ws)} && timeout -k 5 ${timeout(timeoutSec, 180)} python3 ${q(script)} 2>&1"

    fun search(query: String, path: String, content: Boolean, rg: Boolean, fd: Boolean): String = when {
        content && rg -> "rg -n -i -S --max-count 5 --max-columns 300 -- ${q(query)} ${q(path)} 2>&1 | head -200"
        content -> "grep -rniI -m 5 -- ${q(query)} ${q(path)} 2>/dev/null | cut -c1-300 | head -200"
        fd -> "fd -H -i --max-results 200 --fixed-strings -- ${q(query)} ${q(path)} 2>&1"
        else -> "find ${q(path)} -iname ${q("*$query*")} 2>/dev/null | head -200"
    }

    fun wikiSearch(query: String, lang: String): String {
        val l = lang.trim().lowercase().takeIf { it in setOf("fa", "en", "all") } ?: "all"
        return "timeout 180 armanx-wiki ${q(query)} 6 --lang $l 2>&1"
    }
    fun wikiRead(path: String) = "timeout 180 armanx-wiki --read ${q(path)} 2>&1"
    fun memSearch(query: String) = "timeout 90 armanx-mem search -k 8 -- ${q(query)} 2>&1"
    fun memAdd(text: String, kind: String): String {
        val k = kind.trim().lowercase().takeIf { it in setOf("fact", "preference", "project", "event", "note") } ?: "fact"
        return "timeout 90 armanx-mem add --kind $k --source agent -- ${q(text)} 2>&1"
    }
    fun ocr(path: String, lang: String) = "timeout 600 armanx-ocr ${q(path)} " + q(lang.ifBlank { "fas+eng" }.filter { it.isLetter() || it == '+' }.ifBlank { "fas+eng" }) + " 2>&1"
    fun tts(text: String, out: String) = "timeout 600 armanx-tts ${q(text)} ${q(out)} 2>&1 && ls -l ${q(out)}"
    fun stt(path: String, lang: String) = "timeout 900 armanx-stt ${q(path)} " + (lang.trim().lowercase().takeIf { it in setOf("fa", "en", "auto") } ?: "auto") + " 2>&1"

    fun validUrl(u: String) = Regex("^https?://[^\\s'\"]+$").matches(u.trim())
    fun fetch(url: String) = "timeout 60 curl -sSL --max-time 45 --max-filesize 5000000 -A 'Armanx/3.0' ${q(url.trim())} | head -c 600000 | " +
        "(if command -v w3m >/dev/null 2>&1; then w3m -dump -T text/html -cols 100; else sed -e 's/<[^>]*>//g' | tr -s ' \\n'; fi)"
}
