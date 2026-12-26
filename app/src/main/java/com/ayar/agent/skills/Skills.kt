package com.ayar.agent.skills

import android.content.Context
import com.ayar.agent.App
import com.ayar.agent.agent.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 3.4 «مهارت‌ها»: the app side (store in filesDir/skills, Linux mirror, switches, selection at run start). */
object Skills {
    @Volatile private var storeRef: SkillStore? = null
    @Volatile var mirror: SkillMirror? = null; private set

    fun store(ctx: Context): SkillStore = storeRef ?: synchronized(this) {
        storeRef ?: run {
            val m = SkillMirror { runCatching { App.server.runtime.rootfs }.getOrNull() }
            mirror = m
            SkillStore(File(ctx.applicationContext.filesDir, "skills"), m).also { s ->
                storeRef = s
                runCatching { s.seedStarters(runCatching { App.hub.settings.language != "en" }.getOrDefault(true)) } // 4.2: in the app language
            }
        }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("ayar", Context.MODE_PRIVATE)
    /** Skills for the agent at all (names in the prompt, the tools). */
    fun on(ctx: Context) = prefs(ctx).getBoolean("skills_on", true)
    fun setOn(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("skills_on", v).apply()
    /** The agent may propose «ذخیره به‌عنوان مهارت» (skill_save / skill_update; always with approval). */
    fun proposals(ctx: Context) = prefs(ctx).getBoolean("skills_propose", true)
    fun setProposals(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("skills_propose", v).apply()

    /** Counts loads made by online models through `armanx-skill load`. */
    fun collectUses(ctx: Context) {
        val s = store(ctx)
        mirror?.takeUses()?.forEach { (n, k) -> repeat(k.coerceAtMost(50)) { s.recordUse(n) } }
    }

    data class ForRun(val tools: List<ToolSpec>, val block: String?, val names: List<String>, val how: String)

    /**
     * What a run starts with: the skill tools the model may use and the names/descriptions of the relevant skills
     * (never the steps; the model calls skill_load). Ranks by keywords; when the skills do not all fit in the budget and
     * an embedding model is installed, also by vectors (armanx_skill.py, ≤ 60 s, keyword-only on any failure).
     */
    suspend fun forRun(ctx: Context, task: String, ctxTokens: Int): ForRun {
        if (!on(ctx)) return ForRun(emptyList(), null, emptyList(), "off")
        val st = store(ctx)
        val enabled = withContext(Dispatchers.IO) { st.all().filter { it.enabled && it.reviewed } }
        val budget = SkillSelect.budget(ctxTokens)
        var vectors = emptyMap<String, Double>()
        var how = "keywords"
        if (enabled.isNotEmpty() && !SkillSelect.allFit(enabled, budget)) {
            val tk = App.server.toolkit
            if (tk.memoryReady() && tk.installedEmbeds().isNotEmpty()) {
                vectors = withContext(Dispatchers.IO) {
                    runCatching {
                        st.syncAll()
                        val out = tk.exec("timeout 60 python3 ${SkillMirror.SELECT_PY} select " + com.ayar.agent.runtime.Memory.q(task.take(1500)) + " 2>/dev/null").second
                        val o = com.ayar.agent.runtime.Memory.jsonOf(out)
                        if (o?.optBoolean("ok") == true) o.optJSONObject("scores")?.let { sc -> sc.keys().asSequence().associateWith { k -> norm(sc.optDouble(k)) } } else null
                    }.getOrNull() ?: emptyMap()
                }
                if (vectors.isNotEmpty()) how = "keywords+vectors"
            }
        }
        val picked = SkillSelect.select(enabled, task, budget, vectors)
        val tools = SkillTools.exposed(enabled.size, true, proposals(ctx))
        return ForRun(tools, SkillSelect.block(picked, tools.any { it.name == SkillTools.SAVE }, enabled.size), picked.map { it.name }, how)
    }

    /** EmbeddingGemma cosines sit around 0.2 (unrelated) … 0.7 (close): map to 0..1. */
    fun norm(c: Double): Double = ((c - 0.25) / 0.45).coerceIn(0.0, 1.0)

    fun exec(ctx: Context) = SkillExec(store(ctx))

    /** The current text of a skill script inside the Linux (run_shell approval check). */
    fun scriptText(guestPath: String): String? = mirror?.scriptText(guestPath)
}
