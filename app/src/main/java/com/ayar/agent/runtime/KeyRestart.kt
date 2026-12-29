package com.ayar.agent.runtime

/**
 * 5.26: a saved provider key reaches OpenCode only through the server environment at server start, so
 * saving a key while a chat or goal is running needs a restart that must not kill that work. The restart
 * is marked pending and runs by itself as soon as the last busy session ends; the user can also force it
 * now (with confirmation). Pure state machine; the hub owns the actual restart. Unit-tested in
 * KeyRestart526Test.
 */
object KeyRestart {
    enum class Decision { NONE, NOW, PENDING }

    /** One pending-restart flag: request while busy → pending; busy reaches zero → restart once. */
    class Tracker {
        @Volatile var pending = false
            private set

        @Synchronized
        fun request(serverRunning: Boolean, busySessions: Int): Decision = when {
            !serverRunning -> { pending = false; Decision.NONE }
            busySessions > 0 -> { pending = true; Decision.PENDING }
            else -> { pending = false; Decision.NOW }
        }

        /** True exactly once: a restart was pending and the last busy session just ended. */
        @Synchronized
        fun onBusyChanged(busySessions: Int): Boolean {
            if (!pending || busySessions > 0) return false
            pending = false
            return true
        }

        @Synchronized
        fun clear() { pending = false }
    }

    /**
     * The provider answered as if it had no key ("no key", a missing-key message, or 401) while a key is
     * saved on the phone: the saved key simply has not reached the running server yet, so the fix is a
     * restart, not a new key. Without a saved key this is an ordinary auth error and stays as it was.
     */
    fun keyNotReached(status: Int?, message: String?, keySaved: Boolean): Boolean {
        if (!keySaved) return false
        if (status == 401) return true
        val m = message?.lowercase() ?: return false
        return Regex(
            """no key|missing or invalid api key|missing api key|api key (is )?(missing|not (found|provided|set))|no api key|key not (found|provided)"""
        ).containsMatchIn(m)
    }

    /** An explicit no-key message (stronger than a bare 401, which can also mean an expired key). */
    fun saysNoKey(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return Regex("""no key|missing or invalid api key|missing api key|no api key""").containsMatchIn(m)
    }
}
