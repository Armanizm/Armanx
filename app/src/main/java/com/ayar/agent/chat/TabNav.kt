package com.ayar.agent.chat

/**
 * 4.0: the three top tabs of the main screen («چت» · «ابزارها» · «پروژه‌ها») and what Back does with them (pure,
 * unit-tested in TabNavTest). Back on «ابزارها» or «پروژه‌ها» returns to «چت»; Back on «چت» leaves the app. The tabs
 * are not a stack: going Tools → Projects → Back still lands on Chat, like the Hark app.
 */
class TabNav(initial: Tab = Tab.CHAT) {
    enum class Tab(val key: String) {
        CHAT("chat"), TOOLS("tools"), PROJECTS("projects");
        companion object { fun of(key: String?): Tab = entries.firstOrNull { it.key == key } ?: CHAT }
    }

    var current: Tab = initial
        private set

    /** Selects [t]; true when the tab changed (the screen then swaps its views). */
    fun select(t: Tab): Boolean {
        if (t == current) return false
        current = t
        return true
    }

    /** True while Back is ours to handle (a tab other than Chat is showing). */
    val handlesBack: Boolean get() = current != Tab.CHAT

    /** Back: from Tools / Projects to Chat (true = handled); on Chat false (the activity finishes, i.e. the app exits). */
    fun back(): Boolean {
        if (current == Tab.CHAT) return false
        current = Tab.CHAT
        return true
    }
}

/** 4.0: online (OpenCode) or offline (on-phone model) main chat; switched only by the user (never automatically). */
enum class ChatMode(val key: String) {
    ONLINE("online"), OFFLINE("offline");
    val other: ChatMode get() = if (this == ONLINE) OFFLINE else ONLINE
    companion object { fun of(key: String?): ChatMode = entries.firstOrNull { it.key == key } ?: ONLINE }
}
