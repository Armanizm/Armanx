package com.ayar.agent.chat

import com.ayar.agent.text.Bidi

/**
 * 3.5 Home «گفتگوها»: every conversation of the app in one calm list (online OpenCode sessions, offline chats, goals,
 * project chats), grouped into «همین حالا» (running work and approvals waiting for the user) and «اخیر», filtered by
 * place (آنلاین / آفلاین), project and «در حال اجرا». Pure (no Android) and unit tested; the screen only draws it.
 */
object HomeModel {
    enum class Kind { ONLINE, OFFLINE, GOAL, PROJECT }
    enum class Place { ALL, ONLINE, OFFLINE }
    enum class Live { NEEDS_YOU, WORKING }

    /** What an inline «اجازهٔ یک‌بار» / «رد» answers. */
    sealed class Ask {
        abstract val text: String
        /** OpenCode permission request (hub.reply). */
        data class Online(val requestId: String, override val text: String) : Ask()
        /** The offline agent run in a chat (AgentRunner.decide). */
        data class Agent(override val text: String) : Ask()
        /** A goal waiting for approval (GoalEngine.answer). */
        data class Goal(val goalId: String, override val text: String) : Ask()
    }

    data class Conv(
        val id: String,
        val kind: Kind,
        val title: String,
        val project: String? = null,
        val lastLine: String = "",
        val updated: Long = 0L,
        val live: Live? = null,
        val ask: Ask? = null,
        /** Goals can use either model. */
        val onlineGoal: Boolean = false,
    ) {
        val online get() = kind == Kind.ONLINE || (kind == Kind.GOAL && onlineGoal)
    }

    data class Filter(val place: Place = Place.ALL, val project: String? = null, val runningOnly: Boolean = false, val query: String = "")

    data class Sections(val now: List<Conv>, val recent: List<Conv>, val total: Int, val running: Int, val projects: List<String>)

    const val RECENT_MAX = 8

    private fun norm(s: String): String =
        Bidi.toAsciiDigits(s).lowercase().replace('ي', 'ی').replace('ك', 'ک').replace('ۀ', 'ه').replace("\u200C", " ").trim()

    fun placeOf(c: Conv): Place = if (c.online) Place.ONLINE else Place.OFFLINE

    fun matches(c: Conv, f: Filter): Boolean {
        if (f.place != Place.ALL && placeOf(c) != f.place) return false
        if (f.project != null && c.project != f.project) return false
        if (f.runningOnly && c.live == null) return false
        val words = norm(f.query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = norm(c.title + " " + (c.project ?: "") + " " + c.lastLine)
        return words.all { hay.contains(it) }
    }

    fun filter(all: List<Conv>, f: Filter): List<Conv> = all.filter { matches(it, f) }

    /** Projects by their latest activity (newest first). */
    fun projects(all: List<Conv>): List<String> =
        all.filter { !it.project.isNullOrBlank() }.groupBy { it.project!! }.mapValues { e -> e.value.maxOf { it.updated } }
            .entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key }

    fun sections(all: List<Conv>, f: Filter, recentMax: Int = RECENT_MAX): Sections {
        val list = filter(all, f)
        val now = list.filter { it.live != null }
            .sortedWith(compareBy<Conv> { if (it.live == Live.NEEDS_YOU) 0 else 1 }.thenByDescending { it.updated })
        val recent = list.filter { it.live == null }.sortedByDescending { it.updated }.take(recentMax)
        // the «در حال اجرا · N» chip counts what is live within the place/project choice, whatever the chip itself says
        val running = filter(all, f.copy(runningOnly = false, query = "")).count { it.live != null }
        return Sections(now, recent, list.size, running, projects(all))
    }

    /** All conversations for «همهٔ گفتگوها», newest first (live ones on top). */
    fun everything(all: List<Conv>, f: Filter): List<Conv> =
        filter(all, f).sortedWith(compareBy<Conv> { if (it.live != null) 0 else 1 }.thenByDescending { it.updated })

    /** Merges conversations, keeping the first of each id (the caller lists live data first). */
    fun merge(vararg lists: List<Conv>): List<Conv> {
        val seen = HashSet<String>(); val out = ArrayList<Conv>()
        for (l in lists) for (c in l) if (seen.add(c.kind.name + ":" + c.id)) out += c
        return out
    }

    /** Short relative time: «همین حالا», «۵ دقیقه», «۲ ساعت», «دیروز», «۳ روز», «۲ هفته», then «۴ ماه». */
    fun ago(then: Long, now: Long, fa: Boolean = true): String {
        if (then <= 0) return ""
        val d = ((now - then) / 1000).coerceAtLeast(0)
        fun n(v: Long) = if (fa) Bidi.toPersianDigits(v.toString()) else v.toString()
        return when {
            d < 60 -> if (fa) "همین حالا" else "just now"
            d < 3600 -> n(d / 60) + if (fa) " دقیقه" else "m"
            d < 86_400 -> n(d / 3600) + if (fa) " ساعت" else "h"
            d < 2 * 86_400 -> if (fa) "دیروز" else "1d"
            d < 7 * 86_400 -> n(d / 86_400) + if (fa) " روز" else "d"
            d < 30 * 86_400 -> n(d / (7 * 86_400)) + if (fa) " هفته" else "w"
            else -> n(d / (30 * 86_400)) + if (fa) " ماه" else "mo"
        }
    }

    /** A stable colour slot (0 until [slots]) for a project's dot. */
    fun colorSlot(project: String?, slots: Int = 8): Int {
        if (project.isNullOrBlank()) return 0
        var h = 0
        for (ch in project) h = h * 31 + ch.code
        return Math.floorMod(h, slots)
    }

    /** The «پروژه · آخرین خط» line under a title. */
    fun subline(c: Conv): String = listOfNotNull(c.project?.takeIf { it.isNotBlank() }, c.lastLine.takeIf { it.isNotBlank() }).joinToString(" · ")

    /** Last line of a chat for the list: one line, no markdown fences, at most [max] chars. */
    fun lastLine(text: String, max: Int = 90): String {
        var fence = false
        var l = ""
        for (raw in text.lineSequence()) {
            val t = raw.trim()
            if (t.startsWith("```")) { fence = !fence; continue }
            if (fence) continue
            val c = t.trimStart('#', '>', '-', '*', ' ')
            if (c.isNotEmpty() && !c.startsWith("📎")) { l = c; break }
        }
        val c = l.replace(Regex("[*_`]+"), "").replace(Regex("\\s+"), " ").trim()
        return if (c.length <= max) c else c.take(max - 1).trimEnd() + "…"
    }
}
