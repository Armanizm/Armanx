package com.ayar.agent.chat

/**
 * 3.1: what the chat screens show in their header (model chip) and in the top ⋮ menu. The bottom chip row of
 * 3.0.1 (model, «گفتگوی تازه», «بیشتر», stop) is gone: the bottom of a chat is only the composer, and those actions
 * live here. Pure Kotlin so the order and visibility rules are unit-tested (ChatChromeTest).
 */
object ChatChrome {
    enum class Entry { MODEL, NEW_CHAT, STOP, MORE, RENAME, SESSIONS, SETTINGS }

    /**
     * Online chat (ChatActivity) ⋮ menu, top to bottom: the model and «گفتگوی تازه» first (what the chip row had in
     * front), «توقف» only while the agent works, «بیشتر…» (the old «⋯ بیشتر» list: agent, undo, compact, files, copy,
     * share, commands, help, refresh, offline chat), then the 3.0.1 essentials.
     */
    fun onlineMenu(busy: Boolean): List<Entry> = buildList {
        add(Entry.MODEL); add(Entry.NEW_CHAT)
        if (busy) add(Entry.STOP)
        add(Entry.MORE); add(Entry.RENAME); add(Entry.SESSIONS); add(Entry.SETTINGS)
    }

    /**
     * Model chip text: drops a "provider/" prefix (the provider shows in the model sheet anyway) and shortens long
     * names in the middle, so both the family and the size/variant stay readable ("qwen3.5-4b-…-q4_k_m").
     */
    fun chipLabel(name: String, max: Int = 24): String {
        var n = name.trim()
        val slash = n.lastIndexOf('/')
        if (slash in 0 until n.length - 1) n = n.substring(slash + 1)
        if (n.length <= max || max < 5) return n
        val keep = max - 1
        val head = (keep + 1) / 2
        val tail = keep - head
        return n.substring(0, head) + "…" + n.substring(n.length - tail)
    }

    /**
     * 3.5.1 model chip text: a short display name, e.g. "DeepSeek: DeepSeek V3.1 Terminus (free) 1214" → "DeepSeek V3.1
     * Terminus" → at most [max] chars cut at a word boundary ("DeepSeek V3.1"). Drops the provider prefix, brackets,
     * "free" markers (shown as a separate «رایگان» tag), date/build stamps, GGUF quantisation and file suffixes. Never
     * inserts an ellipsis itself; the chip's TextView adds one «…» at the end only if the slot is still too narrow.
     */
    fun shortModelName(name: String, max: Int = 18): String {
        var n = localSuffixless(name.trim())
        val slash = n.lastIndexOf('/')
        if (slash in 0 until n.length - 1) n = n.substring(slash + 1)
        val colon = n.indexOf(": ") // OpenRouter style "Vendor: Model"
        if (colon in 1..20 && colon < n.length - 3) n = n.substring(colon + 2)
        n = n.replace(Regex("""\.gguf$""", RegexOption.IGNORE_CASE), "")
        n = n.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ")
        n = n.replace(Regex("""(?i)[:_\-\s]*\bfree\b"""), " ")
        n = n.replace(Regex("""(?i)[-_.](q\d(_k)?(_[a-z0-9]+)*|iq\d\w*|f16|bf16|fp16|fp8|int4|int8)$"""), "")
        val words = n.split(Regex("""\s+""")).filter { it.isNotBlank() }
            .filterIndexed { i, w -> i == 0 || !w.matches(Regex("""\d{4}([-.]?\d{2}){0,2}|\d{6,8}""")) }
            .filter { it != "-" && it != "·" }
        if (words.isEmpty()) return name.trim().take(max)
        val out = StringBuilder()
        for (w in words) {
            val next = if (out.isEmpty()) w else "$out $w"
            if (next.length > max && out.isNotEmpty()) break
            out.clear(); out.append(next)
        }
        return out.toString().trim(' ', '-', '_', ':')
    }

    /** 3.5.1: drops the « · آفلاین» tag OpenCode's config gives local models (the section header already says so). */
    fun localSuffixless(name: String): String = name.removeSuffix(" · آفلاین").trim()

    /** True when the provider marks the model free or its name / id says so (the chip shows «رایگان»). */
    fun looksFree(name: String): Boolean = Regex("""(?i)(\bfree\b|:free)""").containsMatchIn(name)
}
