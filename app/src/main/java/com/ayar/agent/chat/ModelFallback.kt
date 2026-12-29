package com.ayar.agent.chat

import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.V2Client
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.FreeProviders
import com.ayar.agent.runtime.Tars

/**
 * 4.3 «زنجیرهٔ جایگزین»: when the online model of a turn fails (quota / rate limit, model removed, provider error, key
 * rejected, no answer, network), the same turn is sent again to the next model of the chain:
 *   other free OpenCode Zen models (read from the server's current list, never hard-coded) → the free providers with
 *   a saved key (Kilo → Gemini → Z.ai → NVIDIA → Groq → Cloudflare → Requesty → FreeModel → Cohere → SambaNova, 5.8) → OpenRouter free (with the backup key) → Tars (with its
 *   key) → the on-phone model.
 * The user can turn it off and reorder the groups (Settings → Advanced → «زنجیرهٔ مدل جایگزین»).
 * Never on Stop or a declined permission (those end the step as "interrupted", which is not a failure).
 * Pure; unit-tested (ModelFallbackTest).
 */
object ModelFallback {
    /** Why a model was left. */
    enum class Trigger { QUOTA, GONE, PROVIDER, AUTH, TIMEOUT, NETWORK }

    /** The chain's groups, in the user's order. */
    enum class Group(val id: String) {
        ZEN("zen"), KILO("kilo-free"), GEMINI("gemini-free"), ZAI("zai-free"), NVIDIA("nvidia-free"), GROQ("groq-free"),
        CLOUDFLARE("cloudflare-free"), REQUESTY("requesty-free"), FREEMODEL("freemodel-free"), COHERE("cohere-free"), SAMBANOVA("sambanova-free"),
        OPENROUTER("openrouter"), TARS("tars"), OFFLINE("offline");

        companion object { fun of(id: String): Group? = entries.firstOrNull { it.id == id.trim().lowercase() } }
    }

    val DEFAULT_ORDER = listOf(Group.ZEN, Group.KILO, Group.GEMINI, Group.ZAI, Group.NVIDIA, Group.GROQ, Group.CLOUDFLARE, Group.REQUESTY, Group.FREEMODEL, Group.COHERE, Group.SAMBANOVA, Group.OPENROUTER, Group.TARS, Group.OFFLINE)

    /** No first output for this long after sending → [Trigger.TIMEOUT]. */
    const val TIMEOUT_MS = 150_000L
    /** A model that ran out (quota, removed, key) is skipped as a fallback target for this long. */
    const val COOLDOWN_MS = 30 * 60_000L

    // ---- order setting ("zen,openrouter,tars,offline")

    /**
     * Parses the stored order; unknown ids are dropped and missing groups (e.g. the 5.8 free providers in an order
     * saved before them) are inserted at their default place, keeping the user's own ordering of the rest.
     */
    fun parseOrder(s: String?): List<Group> {
        val out = s.orEmpty().split(',').mapNotNull { Group.of(it) }.distinct().toMutableList()
        for (g in DEFAULT_ORDER) if (g !in out) {
            // Insert right after the nearest preceding group in DEFAULT_ORDER that is already
            // present (e.g. KILO after ZEN); with none present, at the start. Anchoring to the
            // predecessor keeps the user's own ordering: "offline,zen" stays offline-first even
            // though OFFLINE is last in DEFAULT_ORDER.
            val anchor = DEFAULT_ORDER.subList(0, DEFAULT_ORDER.indexOf(g)).lastOrNull { it in out }
            if (anchor == null) out.add(0, g) else out.add(out.indexOf(anchor) + 1, g)
        }
        return out
    }

    fun encodeOrder(order: List<Group>): String = parseOrder(order.joinToString(",") { it.id }).joinToString(",") { it.id }

    /** Moves [g] one place up (-1) or down (+1); unchanged at the ends. */
    fun move(order: List<Group>, g: Group, delta: Int): List<Group> {
        val l = parseOrder(encodeOrder(order)).toMutableList()
        val i = l.indexOf(g)
        val j = i + delta
        if (i < 0 || j !in l.indices) return l
        l[i] = l[j].also { l[j] = l[i] }
        return l
    }

    // ---- triggers

    private val INTERRUPTION = Regex("abort|interrupt|cancel", RegexOption.IGNORE_CASE)
    private val PERMISSION = Regex("permission|denied by user|rejected by user", RegexOption.IGNORE_CASE)
    private val GONE = Regex(
        "model[ _-]?not[ _-]?found|no such model|unknown model|model .*(does not exist|not available|is unavailable|" +
            "removed|deprecated|decommissioned|no longer)|not a valid model|invalid model|no endpoints found|" +
            "provider not found|ProviderModelNotFound",
        RegexOption.IGNORE_CASE,
    )
    private val AUTH = Regex(
        "provider\\.auth|unauthori[sz]ed|invalid (api )?key|api key|authentication|forbidden|expired key|key expired|" +
            "no auth|missing (api )?key",
        RegexOption.IGNORE_CASE,
    )
    private val PROVIDER = Regex(
        "provider\\.(internal|overloaded|unavailable|server)|overloaded|internal server error|bad gateway|" +
            "service unavailable|upstream|server error|temporarily unavailable",
        RegexOption.IGNORE_CASE,
    )
    private val TIMEOUT = Regex("timed? ?out|timeout|deadline exceeded", RegexOption.IGNORE_CASE)

    /**
     * What a failed turn means (null = a real error to show, e.g. a too-long context, a tool error, Stop, or a
     * declined permission). Checked against the 2.6.7 error types: provider.rate-limit (429), provider.invalid-request
     * (404 "Model not found"), provider.auth (401), provider.internal (500).
     */
    fun trigger(e: ServerError): Trigger? {
        val all = e.type + " " + e.message
        if (INTERRUPTION.containsMatchIn(e.type) || e.message.contains("Step interrupted", true)) return null
        if (PERMISSION.containsMatchIn(all)) return null
        // a too-long chat is the chat's problem, not the model's (compact / new chat instead)
        if (e.type.contains("ContextOverflow", true) || e.message.contains("context length", true) || e.message.contains("context window", true)) return null
        return when {
            e.isQuota || e.type.contains("rate-limit", true) -> Trigger.QUOTA
            e.status == 401 || e.status == 403 || AUTH.containsMatchIn(all) -> Trigger.AUTH
            e.status == 404 || e.status == 410 || GONE.containsMatchIn(all) -> Trigger.GONE
            e.status == 408 || e.status == 524 || (TIMEOUT.containsMatchIn(all) && OfflineFallback.reason(e) == null) -> Trigger.TIMEOUT
            e.status in 500..599 && e.status != 501 || PROVIDER.containsMatchIn(all) -> Trigger.PROVIDER
            OfflineFallback.reason(e) == OfflineFallback.Reason.NETWORK -> Trigger.NETWORK
            else -> null
        }
    }

    /**
     * OpenCode 2 retries a rate limit or a provider error by itself, without end (`session.retry.scheduled`, attempt
     * 1, 2, 3 …). The chain stops that loop: a quota after the 2nd retry, a provider / network error after the 3rd.
     */
    fun retryTrigger(e: ServerError?, attempt: Int): Trigger? {
        val t = e?.let { trigger(it) } ?: return null
        val need = when (t) {
            Trigger.QUOTA -> 2
            Trigger.PROVIDER, Trigger.NETWORK, Trigger.TIMEOUT -> 3
            Trigger.GONE, Trigger.AUTH -> 1
        }
        return if (attempt >= need) t else null
    }

    /** No output yet [TIMEOUT_MS] after sending (and no approval card waiting for the user). */
    fun timedOut(sentAt: Long, lastOutputAt: Long, now: Long, waitingForUser: Boolean): Boolean =
        sentAt > 0 && !waitingForUser && lastOutputAt < sentAt && now - sentAt >= TIMEOUT_MS

    // ---- the chain

    /** OpenCode Zen's free models, best first (the preferred order, then by name). */
    fun zenFree(models: List<ModelInfo>): List<ModelInfo> {
        val zen = models.filter { it.providerId == "opencode" && it.free }
        val pref = V2Client.PREFERRED_FREE
        return zen.sortedWith(compareBy<ModelInfo> { pref.indexOf(it.modelId).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            .thenBy { it.name.lowercase() })
    }

    /**
     * Every model the chain may use, in order, without [current]. [offline] is the installed on-phone model (null =
     * none). OpenRouter only with its key; Tars only with its key (first model of the key's list); a free provider
     * (5.8) only when active (key saved), contributing its models in catalogue order.
     */
    fun chain(
        models: List<ModelInfo>,
        current: ModelInfo?,
        order: List<Group>,
        openRouterKey: Boolean,
        tarsKey: Boolean,
        offline: ModelInfo?,
        activeFreeProviders: Set<String> = emptySet(),
    ): List<ModelInfo> {
        val out = ArrayList<ModelInfo>()
        for (g in parseOrder(encodeOrder(order))) when (g) {
            Group.ZEN -> out += zenFree(models)
            Group.KILO, Group.GEMINI, Group.ZAI, Group.NVIDIA, Group.GROQ, Group.CLOUDFLARE, Group.REQUESTY,
            Group.FREEMODEL, Group.COHERE, Group.SAMBANOVA ->
                if (g.id in activeFreeProviders) out += freeProviderModels(models, g.id)
            Group.OPENROUTER -> if (openRouterKey) V2Client.openRouterBackup(models)?.let { out += it }
            Group.TARS -> if (tarsKey) models.firstOrNull { it.providerId == Tars.PROVIDER_ID }?.let { out += it }
            Group.OFFLINE -> offline?.let { out += it }
        }
        return out.distinctBy { it.key }.filter { it.key != current?.key }
    }

    /** A free provider's models as the server lists them, catalogue order first, then the rest by name. */
    fun freeProviderModels(models: List<ModelInfo>, providerId: String): List<ModelInfo> {
        val mine = models.filter { it.providerId == providerId }
        val pref = FreeProviders.byId(providerId)?.models?.map { it.id } ?: emptyList()
        return mine.sortedWith(compareBy<ModelInfo> { pref.indexOf(it.modelId).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            .thenBy { it.name.lowercase() })
    }

    /** The next model to try: not tried in this turn and not cooling down (the on-phone model never cools down). */
    fun next(chain: List<ModelInfo>, tried: Set<String>, cooling: Map<String, Long>, now: Long): ModelInfo? =
        chain.firstOrNull { m -> m.key !in tried && (LocalLlm.isLocalProvider(m.providerId) || !coolingDown(cooling, m.key, now)) }

    fun coolingDown(cooling: Map<String, Long>, key: String, now: Long): Boolean = (cooling[key] ?: 0L) > now

    /** Triggers that mean "this model will not work for a while" (a provider hiccup or timeout does not). */
    fun cools(t: Trigger): Boolean = t == Trigger.QUOTA || t == Trigger.GONE || t == Trigger.AUTH

    /** Online fallbacks keep the user's online agent (null = OpenCode's `build`); never an offline agent. */
    fun onlineAgentId(selected: String?): String = selected?.takeUnless { it.isBlank() || LocalLlm.isOfflineAgent(it) } ?: V2Client.DEFAULT_AGENT
}

/** 4.3: models that ran out recently (key → until, epoch ms), shared by every chat screen of the process. */
object FallbackCooling {
    val map: MutableMap<String, Long> = java.util.concurrent.ConcurrentHashMap()
}
