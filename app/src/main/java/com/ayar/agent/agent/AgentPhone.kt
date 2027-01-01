package com.ayar.agent.agent

/**
 * 3.0.1: phone storage for the agent. In 3.0 the agent said it had no access to Downloads: run_shell could not see
 * /sdcard at all (proot did not bind it) and, without Android's "All files access", the file tools just failed with
 * "cannot read". Now proot binds the storage at /sdcard, /storage/emulated/0 and /root/storage when access is granted,
 * the prompt names the exact paths, and without the permission every phone path gets this clear message (and the chat
 * shows the «اجازهٔ دسترسی به همهٔ فایل‌ها» button).
 */
object AgentPhone {
    private val PATH_ARGS = listOf("path", "src", "dest", "out")
    private val MENTION = Regex("""(^|[\s'"=:(<>|;&])(/sdcard|/storage|~/storage|/root/storage)(/|$|(?=[\s'" ;|&<>,:)\]]))""")

    /** The first phone path among a tool call's path arguments (resolved), or null. */
    fun phonePathIn(call: ToolCall, ws: String = AgentPaths.WORKSPACE): String? {
        if (call.name == AgentTools.RUN_SHELL || call.name == AgentTools.PYTHON) return null
        for (k in PATH_ARGS) {
            val v = call.str(k)
            if (v.isBlank()) continue
            val abs = AgentPaths.resolve(v, ws)
            if (AgentPaths.isPhone(abs)) return abs
        }
        return null
    }

    /** A shell command / python code that touches the phone storage. */
    fun mentionsPhone(text: String): Boolean = MENTION.containsMatchIn(text)

    /** Returns the user-facing denial when either independent gate is closed; null means access is allowed. */
    fun accessDeniedMessage(path: String, wholePhoneOptIn: Boolean, allFilesAccess: Boolean): String? = when {
        !wholePhoneOptIn -> optInDeniedMessage(path)
        !allFilesAccess -> deniedMessage(path)
        else -> null
    }

    /** Whole-phone access is a separate opt-in from Android's broad-storage permission. */
    fun optInDeniedMessage(path: String): String =
        "Error: whole-phone storage access is disabled ($path). The user must explicitly enable " +
            "\"کل حافظهٔ گوشی داخل لینوکس\" in Nova's advanced settings before this path can be used. " +
            "The shared Download/Armanx folder remains available separately. Do not retry this path in this run."

    fun deniedMessage(path: String): String =
        "Error: no permission for phone storage ($path). Android's \"All files access\" is not granted to Nova, so " +
            "/sdcard (Downloads = /sdcard/Download) cannot be read or written. Tell the user in Persian: " +
            "«برای دسترسی به حافظهٔ گوشی (مثل پوشهٔ Download) روی دکمهٔ «اجازهٔ دسترسی به همهٔ فایل‌ها» بزنید و نوا را مجاز کنید، بعد دوباره بخواهید.» " +
            "Do not retry phone paths in this run."
}
