package com.ayar.agent.runtime

import com.ayar.agent.api.ConnectionConfig
import com.ayar.agent.api.FailureKind
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 5.25 «سرور راه دور»: an OpenCode server on a remote Linux box (for example Arman's free Altare
 * sandbox behind its HTTPS tunnel) instead of the built-in proot Linux. Off by default; the built-in
 * server stays the default and the automatic fallback. Pure logic, unit tested.
 *
 * Security shape: https only (the password travels as HTTP basic auth, so plain http would expose
 * it), no credentials inside the URL, the password itself is stored Keystore-encrypted in Settings
 * like the other keys and is never logged. Phone abilities and the offline model never run remote:
 * the remote config carries no phone bridge, and [phoneToolsAllowed] is the one gate callers check.
 */
object RemoteServer {
    data class Parsed(val host: String, val port: Int, val pathPrefix: String)

    /** Parses a remote server URL; null unless it is a clean https URL with a host. */
    fun parseUrl(raw: String): Parsed? {
        val t = raw.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val url = t.toHttpUrlOrNull() ?: return null
        if (!url.isHttps) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.query != null || url.fragment != null) return null
        if (url.host.isBlank()) return null
        val path = url.encodedPath.trimEnd('/')
        return Parsed(url.host, url.port, if (path == "/") "" else path)
    }

    fun validUrl(raw: String): Boolean = parseUrl(raw) != null

    /** The connection for a saved remote URL + password, or null when the URL is not usable. */
    fun connection(url: String, password: String, directory: String? = DEFAULT_DIRECTORY): ConnectionConfig? {
        val p = parseUrl(url) ?: return null
        return ConnectionConfig(
            host = "https://" + p.host,
            port = p.port,
            password = password,
            username = "opencode",
            directory = directory?.ifBlank { null },
            remote = true,
            pathPrefix = p.pathPrefix,
        )
    }

    /** Should a failed remote attempt fall back to the built-in server? Timeout/unreachable and 5xx yes;
     *  a wrong password or a non-OpenCode answer is the user's to fix, so it is reported, not hidden. */
    fun fallbackable(kind: FailureKind, httpStatus: Int?): Boolean =
        kind == FailureKind.UNREACHABLE || (httpStatus != null && httpStatus >= 500)

    /** Phone abilities (contacts, location, screen control, notifications) stay on the phone, always. */
    fun phoneToolsAllowed(remoteInUse: Boolean): Boolean = !remoteInUse

    /** Where projects live on the remote box (the setup script creates it). */
    const val DEFAULT_DIRECTORY = "/root/projects"

    /** How long a dead remote is skipped before it is tried again (the built-in server serves meanwhile). */
    const val DOWN_SKIP_MS = 5 * 60_000L
}
