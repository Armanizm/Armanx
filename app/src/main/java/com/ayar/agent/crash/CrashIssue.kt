package com.ayar.agent.crash

import java.net.URLEncoder

/**
 * 5.16 «گزارش کرش یک‌ضربه‌ای»: builds the prepared GitHub issue link for a saved crash report — title and body
 * with the app version, the phone model and the redacted log — so one tap in the after-crash dialog opens it.
 *
 * Building the link sends nothing: the dialog opens it only when the user confirms, and dismissing the offer
 * clears the pending marker so it does not come back. The report was already redacted when saved; the whole
 * issue text is redacted again here with the currently known secrets (keys, tokens) before it can leave the
 * phone. If the encoded URL would pass [MAX_URL], the log is shortened step by step and the body says so.
 * Pure; unit-tested in QuotaCrash516Test.
 */
object CrashIssue {
    const val REPO = "Armanizm/Nova_AI"
    /** Safe ceiling for a browser/GitHub issue URL; the log shrinks to fit, never the other way round. */
    const val MAX_URL = 6_000
    private const val TITLE_MAX = 120

    data class Prepared(val title: String, val body: String, val url: String, val truncated: Boolean)

    /**
     * [doc] is the saved report; [version] and [device] are fallbacks for reports that lack those sections.
     * [known] are the app's own secrets, masked wherever they appear (same list CrashReporter uses).
     */
    fun prepare(doc: ReportDoc, version: String, device: String, known: Collection<String> = emptyList()): Prepared {
        val v = sectionLine(doc, "app", "version:")?.removePrefix("version:")?.trim()?.ifBlank { null } ?: version
        val d = sectionLine(doc, "device", "device:")?.removePrefix("device:")?.trim()?.ifBlank { null } ?: device
        val headline = Redactor.redact(doc.headline.replace(Regex("\\s+"), " ").trim(), known)
        val title = ReportText.cut("Nova $v crash: $headline", TITLE_MAX).replace("\n", " ")
        var cap = ReportText.COMPACT_CAP
        while (true) {
            val log = Redactor.redact(doc.compact(cap), known)
            val truncated = cap < ReportText.COMPACT_CAP
            val body = buildString {
                append("Nova version: ").append(v).append('\n')
                append("Phone: ").append(d).append('\n')
                append("Kind: ").append(doc.kind.key).append(" · ").append(ReportText.stamp(doc.time)).append("\n\n")
                append(headline).append("\n\n")
                if (truncated) append("(The log was shortened to fit the issue link; the full report stays in the app under crash reports.)\n\n")
                append("```\n").append(log.replace("```", "'''")).append("\n```\n")
            }
            val url = url(title, body)
            if (url.length <= MAX_URL || cap <= 600) return Prepared(title, body, url, truncated)
            cap = (cap * 2 / 3).coerceAtLeast(600)
        }
    }

    fun url(title: String, body: String): String =
        "https://github.com/$REPO/issues/new?title=" + enc(title) + "&body=" + enc(body)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun sectionLine(doc: ReportDoc, section: String, prefix: String): String? =
        doc.sections.firstOrNull { it.first == section }?.second?.lines()?.firstOrNull { it.startsWith(prefix) }
}
