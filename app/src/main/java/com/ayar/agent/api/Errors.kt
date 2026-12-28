package com.ayar.agent.api

/** What went wrong talking to the server, so the UI can show a clear Persian message. */
enum class FailureKind { UNREACHABLE, UNAUTHORIZED, NOT_OPENCODE, VERSION_MISMATCH, NOT_FOUND, QUOTA, SERVER, BAD_RESPONSE }

class ApiException(
    val kind: FailureKind,
    val serverMessage: String?,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(serverMessage ?: kind.name, cause)

object ErrorClassifier {
    private val QUOTA = Regex(
        "quota|rate[ _-]?limit|too many requests|usage limit|limit (exceeded|reached)|exceeded.*limit|" +
            "insufficient[ _-]?(credit|balance|funds|quota)|out of credits|no credits|freeusage|free usage|" +
            "resource[ _-]?exhausted|billing|429|payment required",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 5.5: the server does not know the agent we asked for («Agent not found: "armanx-fast"») — e.g. it started
     * with a config written before that agent existed. Callers retry once with the full default agent so the
     * user never sees this error.
     */
    fun isAgentNotFound(e: ApiException): Boolean =
        e.serverMessage?.contains("agent not found", ignoreCase = true) == true ||
            e.message?.contains("agent not found", ignoreCase = true) == true

    fun isQuota(e: ServerError): Boolean {
        if (e.status == 429 || e.status == 402) return true
        return QUOTA.containsMatchIn(e.type) || QUOTA.containsMatchIn(e.message)
    }

    /** Builds an [ApiException] from a non-2xx HTTP response body (both versions' error shapes). */
    fun fromHttp(status: Int, body: String?): ApiException {
        val msg = Json.errorMessage(body)
        val kind = when {
            status == 401 || status == 403 -> FailureKind.UNAUTHORIZED
            status == 404 -> FailureKind.NOT_FOUND
            status == 429 || status == 402 -> FailureKind.QUOTA
            msg != null && isQuota(ServerError("", msg, status)) -> FailureKind.QUOTA
            else -> FailureKind.SERVER
        }
        return ApiException(kind, msg ?: body?.take(300), status)
    }
}
