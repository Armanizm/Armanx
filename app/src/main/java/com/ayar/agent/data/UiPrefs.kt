package com.ayar.agent.data

/** App look & behaviour preferences (pure values; stored by [Settings]). */
enum class ThemeMode(val key: String) {
    SYSTEM("system"), LIGHT("light"), DARK("dark");

    /** Whether the dark palette applies, given whether the phone itself is in dark mode. */
    fun isNight(systemNight: Boolean): Boolean = when (this) {
        SYSTEM -> systemNight
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun from(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class FontSize(val key: String, val scale: Float) {
    SMALL("small", 0.87f), MEDIUM("medium", 1.0f), LARGE("large", 1.2f);

    /** Chat text size in sp for a base size designed for MEDIUM. */
    fun sp(base: Float): Float = base * scale

    companion object {
        fun from(key: String?): FontSize = entries.firstOrNull { it.key == key } ?: MEDIUM
    }
}

/** Speech recognizer language tags offered for voice input. */
enum class VoiceLang(val tag: String) {
    FA("fa-IR"), EN("en-US");

    fun other(): VoiceLang = if (this == FA) EN else FA

    companion object {
        fun from(tag: String?): VoiceLang = entries.firstOrNull { it.tag == tag } ?: FA
    }
}

/**
 * 2.3 look decisions kept pure so they are unit tested: WCAG contrast, when Material You applies, when a finished
 * job earns the small celebration, and the gentle aurora motion path.
 */
object Look {
    /** Material You needs Android 12 (API 31) for the system palette. */
    fun dynamicActive(pref: Boolean, sdk: Int): Boolean = pref && sdk >= 31

    /** Relative luminance of an opaque 0xRRGGBB colour (WCAG 2.x). */
    fun luminance(rgb: Int): Double {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((rgb shr 16) and 0xFF) + 0.7152 * ch((rgb shr 8) and 0xFF) + 0.0722 * ch(rgb and 0xFF)
    }

    /** WCAG contrast ratio between two opaque colours (1..21). */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Alpha-blend [fg] (with alpha) over opaque [bg]. */
    fun over(fg: Int, bg: Int): Int {
        val a = ((fg ushr 24) and 0xFF) / 255.0
        fun m(sh: Int) = (((fg shr sh) and 0xFF) * a + ((bg shr sh) and 0xFF) * (1 - a)).toInt().coerceIn(0, 255)
        return (m(16) shl 16) or (m(8) shl 8) or m(0)
    }

    /** A chat run earns confetti only when it was long enough to wait for (and was not stopped). */
    const val CELEBRATE_AFTER_MS = 45_000L
    fun celebrateRun(busyMs: Long, interrupted: Boolean): Boolean = !interrupted && busyMs >= CELEBRATE_AFTER_MS

    /** A download / install celebrates on the running → finished-without-error edge only, never on screen open. */
    fun celebrateEdge(wasRunning: Boolean, running: Boolean, ok: Boolean): Boolean = wasRunning && !running && ok

    /**
     * Aurora blob centre at time [t] seconds, as fractions of the view (0..1): slow Lissajous drift around a home
     * point; [i] staggers the blobs. Period ≥ 18 s so it reads as "breathing", not moving.
     */
    fun auroraCenter(i: Int, t: Double): Pair<Double, Double> {
        val homes = arrayOf(0.25 to 0.30, 0.78 to 0.38, 0.50 to 0.78)
        val (hx, hy) = homes[i % homes.size]
        val w = 2 * Math.PI / (18.0 + 5 * i)
        return (hx + 0.12 * Math.sin(w * t + i)).coerceIn(0.0, 1.0) to (hy + 0.09 * Math.cos(w * 0.8 * t + 2 * i)).coerceIn(0.0, 1.0)
    }

    /** A freshly built APK (newer than the last one shown, built in the last 30 min) is worth a cheer. */
    fun celebrateApk(newestModified: Long, lastSeen: Long, now: Long): Boolean =
        newestModified > lastSeen && lastSeen >= 0 && now - newestModified in 0..30 * 60_000L

    /** Chat initials: calm two-stop gradients; a white letter stays ≥ 4.5:1 on both stops (tested). */
    val AVATARS: List<IntArray> = listOf(
        intArrayOf(0xFF4F46E5.toInt(), 0xFF7C3AED.toInt()), intArrayOf(0xFF7C3AED.toInt(), 0xFFBE185D.toInt()),
        intArrayOf(0xFF0E7490.toInt(), 0xFF4F46E5.toInt()), intArrayOf(0xFFB45309.toInt(), 0xFFBE185D.toInt()),
        intArrayOf(0xFF047857.toInt(), 0xFF0E7490.toInt()), intArrayOf(0xFF4338CA.toInt(), 0xFF0E7490.toInt()))

    /** Same chat → same colour every time. */
    fun avatarGradient(id: String): IntArray = AVATARS[Math.floorMod(id.hashCode(), AVATARS.size)]

    /** Progress fraction (0..1) shown by a ring; null/negative = indeterminate. */
    fun ringFraction(progress: Int, max: Int): Float = if (max <= 0) 0f else (progress.toFloat() / max).coerceIn(0f, 1f)
}
