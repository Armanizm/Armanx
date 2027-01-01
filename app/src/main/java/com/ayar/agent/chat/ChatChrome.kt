package com.ayar.agent.chat

/**
 * 3.1: what the chat screens show in their header (model chip) and in the top ⋮ menu. The bottom chip row of
 * 3.0.1 (model, «گفتگوی تازه», «بیشتر», stop) is gone: the bottom of a chat is only the composer, and those actions
 * live here. Pure Kotlin so the order and visibility rules are unit-tested (ChatChromeTest).
 */
object ChatChrome {
    /**
     * 4.2: one ⋮ menu for both chats (online ChatActivity, offline OfflineChatActivity), same order and labels. Top
     * level, at most six: «گفتگوی تازه», «توقف» (only while working), «مدل: …», «این گفتگو ›», «بیشتر ›», «تنظیمات».
     * What a mode lacks is simply not shown. Past chats are the «پروژه‌ها» tab and tools are opened by the agent
     * (armanx:// buttons) or from Settings → «پیشرفته», so neither has a menu entry here.
     */
    enum class Entry {
        NEW_CHAT, STOP, MODEL, IMAGE_STUDIO,
        // «این گفتگو»
        RENAME, PERSONA, UNDO, COMPACT, FILES, SHARE, PRIVATE_MODE, DELETE,
        // «بیشتر»
        AGENT, AGENT_MODE, THINKING, PRIVATE, AGENT_RUNS, REFRESH, HELP,
    }

    /** A top-level slot of the ⋮ sheet: one entry, or a branch («این گفتگو» / «بیشتر») of several. */
    enum class Slot(val entries: List<Entry>) {
        NEW_CHAT(listOf(Entry.NEW_CHAT)),
        STOP(listOf(Entry.STOP)),
        MODEL(listOf(Entry.MODEL)),
        IMAGE_STUDIO(listOf(Entry.IMAGE_STUDIO)),
        // 4.3: «حالت خصوصی» (online: OpenCode's folder rules; the offline chat has its own «گفتگوی خصوصی» in «بیشتر»)
        THIS_CHAT(listOf(Entry.RENAME, Entry.PERSONA, Entry.UNDO, Entry.COMPACT, Entry.FILES, Entry.SHARE, Entry.PRIVATE_MODE, Entry.DELETE)),
        MORE(listOf(Entry.AGENT, Entry.AGENT_MODE, Entry.THINKING, Entry.PRIVATE, Entry.AGENT_RUNS, Entry.REFRESH, Entry.HELP)),
    }

    /** What the screen can offer now. */
    data class MenuCtx(
        val online: Boolean,
        val busy: Boolean,
        /** Online: OpenCode agents to pick from. */
        val agents: Boolean = false,
        /** Offline: the answering model can think. */
        val thinking: Boolean = false,
        /** Offline: the shared memory is installed (private mode means something). */
        val memory: Boolean = false,
    )

    /** The entries shown now, in menu order. */
    fun visible(c: MenuCtx): List<Entry> = Slot.entries.flatMap { it.entries }.filter { e ->
        when (e) {
            Entry.STOP -> c.busy
            Entry.PERSONA, Entry.AGENT_MODE, Entry.AGENT_RUNS -> !c.online
            Entry.UNDO, Entry.COMPACT, Entry.FILES, Entry.REFRESH, Entry.PRIVATE_MODE -> c.online
            Entry.AGENT -> c.online && c.agents
            Entry.THINKING -> !c.online && c.thinking
            Entry.PRIVATE -> !c.online && c.memory
            else -> true
        }
    }

    /** The top level as the user sees it: slots that still hold something, with their visible entries. */
    fun topLevel(c: MenuCtx): List<Pair<Slot, List<Entry>>> {
        val v = visible(c).toSet()
        return Slot.entries.map { it to it.entries.filter { e -> e in v } }.filter { it.second.isNotEmpty() }
    }

    /** 3.1 name kept for the source check in ChatChromeTest: the online chat's visible entries. */
    fun onlineMenu(busy: Boolean, agents: Boolean = true): List<Entry> = visible(MenuCtx(online = true, busy = busy, agents = agents))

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
