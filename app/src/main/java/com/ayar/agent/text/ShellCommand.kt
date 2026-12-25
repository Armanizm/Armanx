package com.ayar.agent.text

/** Builds the Omalauncher terminal command that starts OpenCode in the background (pure, unit tested). */
object ShellCommand {
    const val PLACEHOLDER = "YOUR_PASSWORD"

    /** POSIX single-quote quoting: safe for any password (spaces, $, quotes, Persian letters). */
    fun quote(s: String): String =
        if (s.isNotEmpty() && s.all { it.isLetterOrDigit() && it.code < 128 || it in "_-.,:@%+=/" }) s
        else "'" + s.replace("'", "'\\''") + "'"

    fun startInBackground(password: String, port: Int = 4096): String {
        val pw = if (password.isEmpty()) PLACEHOLDER else quote(password)
        return "export OPENCODE_PASSWORD=$pw OPENCODE_SERVER_PASSWORD=$pw; " +
            "setsid nohup opencode serve --port $port > ~/opencode.log 2>&1 &"
    }

    /** Same command with the password hidden, for showing on screen. */
    fun masked(password: String, port: Int = 4096): String =
        startInBackground(if (password.isEmpty()) "" else "••••••", port).let {
            if (password.isEmpty()) it else it.replace("'••••••'", "••••••")
        }
}
