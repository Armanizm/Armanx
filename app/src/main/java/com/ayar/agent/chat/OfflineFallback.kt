package com.ayar.agent.chat

import com.ayar.agent.api.ServerError
import com.ayar.agent.runtime.LocalLlm

/**
 * 2.2: when an online model fails because of its quota or the network, the chat can resend the same message to the
 * offline model (setting «اگر مدل آنلاین نشد، آفلاین»). Pure; unit-tested.
 */
object OfflineFallback {
    enum class Reason { QUOTA, NETWORK }

    private val NETWORK = Regex(
        "ECONNREFUSED|ECONNRESET|ENOTFOUND|ETIMEDOUT|EAI_AGAIN|ENETUNREACH|EHOSTUNREACH|getaddrinfo|fetch failed|" +
            "unable to connect|cannot connect|connection (error|refused|reset|closed)|socket hang ?up|network ?error|" +
            "timed? ?out|APIConnectionError|certificate|TLS|SSL|DNS|offline|no internet|Load failed",
        RegexOption.IGNORE_CASE,
    )

    /** Why the error qualifies (null = a real error the user should see, e.g. a bad request or a tool failure). */
    fun reason(e: ServerError): Reason? = when {
        e.isQuota -> Reason.QUOTA
        e.status == 502 || e.status == 503 || e.status == 504 -> Reason.NETWORK
        NETWORK.containsMatchIn(e.type) || NETWORK.containsMatchIn(e.message) -> Reason.NETWORK
        else -> null
    }

    /**
     * Resend to the offline model only when: the setting is on, an offline model is installed, the failing model was
     * not already the offline one, this message has not been retried yet (no loops), and there is text to resend.
     */
    fun decide(
        enabled: Boolean,
        offlineReady: Boolean,
        failedProvider: String?,
        error: ServerError,
        alreadyRetried: Boolean,
        lastUserText: String?,
    ): Reason? {
        if (!enabled || !offlineReady || alreadyRetried) return null
        if (LocalLlm.isLocalProvider(failedProvider)) return null
        if (lastUserText.isNullOrBlank()) return null
        return reason(error)
    }
}
