package com.ayar.agent.chat

import com.ayar.agent.api.ContextUsage
import com.ayar.agent.api.QuotaInfo
import com.ayar.agent.api.QuotaMeter
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.TokenUsage
import java.util.Locale
import kotlin.math.roundToInt

/** Number helpers for the usage bar (pure, unit tested). */
object UsageMath {
    /** used ÷ limit as a whole percent, clamped to 0..100; null when the limit is unknown. */
    fun percent(used: Long, limit: Long): Int? {
        if (limit <= 0) return null
        return (used.coerceAtLeast(0) * 100.0 / limit).roundToInt().coerceIn(0, 100)
    }

    /** 950 → "950", 12 300 → "12.3K", 128 000 → "128K", 1 000 000 → "1M". Always ASCII (shown left-to-right). */
    fun formatTokens(n: Long): String {
        fun trim(v: Double): String {
            val s = String.format(Locale.US, "%.1f", v)
            return if (s.endsWith(".0")) s.dropLast(2) else s
        }
        return when {
            n >= 1_000_000 -> trim(n / 1_000_000.0) + "M"
            n >= 1_000 -> if (n >= 100_000) (n / 1000).toString() + "K" else trim(n / 1000.0) + "K"
            else -> n.coerceAtLeast(0).toString()
        }
    }

    /** "$0.0123" style; empty when the cost is zero (free models). */
    fun formatCost(usd: Double): String = when {
        usd <= 0.0 -> ""
        usd < 0.01 -> String.format(Locale.US, "$%.4f", usd)
        else -> String.format(Locale.US, "$%.2f", usd)
    }

    /** The most constraining real quota meter (highest percent used). */
    fun worstMeter(q: QuotaInfo?): QuotaMeter? = q?.meters?.maxByOrNull { if (it.limited) 1000.0 else it.usedPercent }
}

/** What the slim bar under the toolbar shows. Computed without Android so it can be unit tested. */
object UsageBar {
    enum class Kind { HIDDEN, QUOTA, CONTEXT, QUOTA_ERROR }

    data class State(
        val kind: Kind,
        /** Fill of the progress bar, 0..100 (null = no bar, label only). */
        val percent: Int?,
        val contextPercent: Int?,
        val contextUsed: Long,
        val contextLimit: Long,
        val totalTokens: Long,
        val cost: Double,
        val quota: QuotaMeter?,
        val error: ServerError?,
        /** Context above 80% (or overflowed): suggest a new session / compact. */
        val suggestCompact: Boolean,
    )

    const val COMPACT_THRESHOLD = 80

    fun compute(
        quota: QuotaInfo?,
        serverContext: ContextUsage?,
        lastContextTokens: Long,
        modelContextLimit: Long,
        totals: TokenUsage,
        cost: Double,
        quotaError: ServerError?,
        contextOverflow: Boolean = false,
    ): State {
        val used: Long
        val limit: Long
        if (serverContext != null && serverContext.limit > 0) {
            used = serverContext.measured; limit = serverContext.limit
        } else {
            used = lastContextTokens; limit = modelContextLimit
        }
        val ctxPct = if (contextOverflow) 100 else UsageMath.percent(used, limit)
        val meter = UsageMath.worstMeter(quota)
        val total = totals.input + totals.output + totals.reasoning + totals.cacheRead + totals.cacheWrite
        val suggest = contextOverflow || (ctxPct != null && ctxPct > COMPACT_THRESHOLD)
        val (kind, pct) = when {
            quotaError != null -> Kind.QUOTA_ERROR to 100
            meter != null -> Kind.QUOTA to meter.usedPercent.roundToInt().coerceIn(0, 100)
            ctxPct != null -> Kind.CONTEXT to ctxPct
            total > 0 || used > 0 -> Kind.CONTEXT to null
            else -> Kind.HIDDEN to null
        }
        return State(kind, pct, ctxPct, used, limit, total, cost, meter, quotaError, suggest)
    }
}
