package com.ayar.agent.runtime

/** Last [capacity] lines of the server's output (thread-safe). */
class LogRing(private val capacity: Int = 500) {
    private val lines = ArrayDeque<String>(capacity)
    private var version = 0L

    @Synchronized fun add(line: String) {
        // keep huge single lines (minified JSON) from eating the buffer
        lines.addLast(if (line.length > 2000) line.take(2000) + " …" else line)
        while (lines.size > capacity) lines.removeFirst()
        version++
    }

    @Synchronized fun snapshot(): List<String> = lines.toList()
    @Synchronized fun text(): String = lines.joinToString("\n")
    @Synchronized fun clear() { lines.clear(); version++ }
    @Synchronized fun size(): Int = lines.size
    val changeCount: Long @Synchronized get() = version
}

enum class ServerStatus { STOPPED, STARTING, RUNNING, STOPPING, CRASHED, FAILED }

/**
 * Auto-restart after a crash: back off 2 s, 4 s, 8 s … 60 s; give up after [maxCrashes] crashes within [windowMs]
 * (a server that dies on start would otherwise loop forever and drain the battery).
 */
class RestartPolicy(private val maxCrashes: Int = 5, private val windowMs: Long = 10 * 60_000L) {
    private val crashes = ArrayDeque<Long>()

    /** Records a crash at [now]; returns the delay before restarting, or null to give up. */
    fun onCrash(now: Long): Long? {
        crashes.addLast(now)
        while (crashes.isNotEmpty() && now - crashes.first() > windowMs) crashes.removeFirst()
        if (crashes.size > maxCrashes) return null
        return (2000L shl (crashes.size - 1).coerceIn(0, 5)).coerceAtMost(60_000L)
    }

    /** A run that stayed healthy for a while clears the history. */
    fun onHealthy() = crashes.clear()

    val recentCrashes: Int get() = crashes.size
}

/** Classifies why a start failed, for a clear Persian message. */
object StartFailure {
    enum class Kind { PORT_IN_USE, NOT_INSTALLED, EXEC_DENIED, CRASHED, TIMEOUT }

    fun classify(logTail: List<String>, exitCode: Int?): Kind {
        val text = logTail.takeLast(40).joinToString("\n").lowercase()
        return when {
            "eaddrinuse" in text || "address already in use" in text || "port 4096 is in use" in text || "failed to start server on port" in text -> Kind.PORT_IN_USE
            "no such file or directory" in text && "opencode" in text -> Kind.NOT_INSTALLED
            "permission denied" in text && ("proot" in text || "execve" in text) -> Kind.EXEC_DENIED
            exitCode == null -> Kind.TIMEOUT
            else -> Kind.CRASHED
        }
    }
}

/** Generates the server password (stored encrypted with the Keystore key). */
object Passwords {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

    fun random(length: Int = 32, rnd: java.security.SecureRandom = java.security.SecureRandom()): String =
        buildString { repeat(length) { append(ALPHABET[rnd.nextInt(ALPHABET.length)]) } }
}

/** Human-readable sizes in Persian or English digits. */
object Sizes {
    fun format(bytes: Long, persian: Boolean): String {
        val (v, unit) = when {
            bytes >= 1_000_000_000L -> bytes / 1e9 to if (persian) "گیگابایت" else "GB"
            bytes >= 1_000_000L -> bytes / 1e6 to if (persian) "مگابایت" else "MB"
            bytes >= 1_000L -> bytes / 1e3 to if (persian) "کیلوبایت" else "KB"
            else -> bytes.toDouble() to if (persian) "بایت" else "B"
        }
        val num = if (v >= 100 || bytes < 1000) "%.0f".format(java.util.Locale.ROOT, v) else decimal(v)
        return (if (persian) toPersianDigits(num) else num) + " " + unit
    }

    /** 3.5.2: one decimal only when it is not zero ("30" not "30.0", "1.5" stays); ASCII digits, '.' separator. */
    fun decimal(v: Double): String {
        val r = Math.round(v * 10.0)
        return if (r % 10L == 0L) (r / 10L).toString() else "%.1f".format(java.util.Locale.ROOT, r / 10.0)
    }

    fun toPersianDigits(s: String): String = buildString {
        for (c in s) append(if (c in '0'..'9') '۰' + (c - '0') else if (c == '.') '٫' else c)
    }
}
