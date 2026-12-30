package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.FontSize
import com.ayar.agent.data.ServerMode
import com.ayar.agent.data.ThemeMode
import com.ayar.agent.data.VoiceLang
import com.ayar.agent.runtime.ToolchainInstaller
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * 3.5: a root of categories (مدل‌ها، عامل و تأییدها، مهارت‌ها، اهداف، توانایی‌های گوشی، حافظه، فایل‌ها و لینوکس، ظاهر،
 * خودآزمایی و گزارش خطاها، درباره), each opening its own page ([EXTRA_BRANCH]); nothing was removed, only regrouped.
 * Before: 2.2 settings, simplified: what people change (look, language, notifications, asking before actions, the offline
 * model) is visible; everything technical (where the agent runs, start-up behaviour, emulation switches, download
 * sources and proxy, storage, battery) sits in one collapsed «پیشرفته» section.
 */
class SettingsActivity : BaseActivity() {
    companion object {
        const val EXTRA_BRANCH = "settings_branch"
        const val B_MODELS = "models"; const val B_AGENT = "agent"; const val B_FILES = "files"
        const val B_LOOK = "look"; const val B_ABOUT = "about"
        const val B_VOICE = "voice"; const val B_ADVANCED = "advanced" // 4.1
        const val B_PRIVACY = "privacy"; const val B_FALLBACK = "fallback"; const val B_STORAGE = "storage" // 4.3
        /** 5.16: approximate tokens of one 1-token probe («ping» + the single reply token), for the quota counter. */
        const val PROBE_TOKENS = 10L
    }

    private var saveMirrors: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val branch = intent.getStringExtra(EXTRA_BRANCH)
        val root = vertical(this, 16).apply { tag = "settings-" + (branch ?: "root") }
        when (branch) {
            null -> buildRoot(root)
            B_MODELS -> { title = getString(R.string.set_models); buildModels(root) }
            B_AGENT -> { title = getString(R.string.set_agent); buildAgent(root) }
            B_FILES -> { title = getString(R.string.set_files); buildFiles(root) }
            B_LOOK -> { title = getString(R.string.set_look); buildLook(root) }
            B_ABOUT -> { title = getString(R.string.set_about); buildAbout(root) }
            B_VOICE -> { title = getString(R.string.pref_voice); buildVoice(root) }
            B_ADVANCED -> { title = getString(R.string.advanced); buildAdvancedList(root) }
            B_PRIVACY -> { title = getString(R.string.set_privacy); buildPrivacy(root) }
            B_FALLBACK -> { title = getString(R.string.fb_title); buildFallback(root) }
            B_STORAGE -> { title = getString(R.string.st_storage_title); buildStorage(root) }
            else -> buildRoot(root)
        }
        separateSettings(root) // 5.6: every setting/group sits in its own card, controls split by hairlines
        setContentView(ScrollView(this).apply { addView(root); isFillViewport = true })
    }

    // ---- 3.5 root: categories, each opening its own page --------------------------------------------------------

    private fun open(branch: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_BRANCH, branch))
    private fun open(cls: Class<*>) = startActivity(Intent(this, cls))

    private fun cards(root: LinearLayout, vararg groups: List<Triple<Int, Pair<Int, CharSequence>, () -> Unit>>) {
        for ((gi, g) in groups.withIndex()) {
            val card = groupCard()
            g.forEachIndexed { i, (icon, ts, go) ->
                if (i > 0) card.addView(divider())
                card.addView(categoryRow(icon, getString(ts.first), ts.second) { go() }.apply { tag = "cat-" + ts.first }, matchWrap())
            }
            root.addView(card, matchWrap().apply { topMargin = dp(if (gi == 0) 4 else 14) })
        }
    }

    /**
     * 4.1: five things at the top (online model + key, offline model, voice, look & language, about & update); every
     * other page sits in one collapsed «پیشرفته» list. The agent opens most of those screens from the chat anyway.
     */
    private fun buildRoot(root: LinearLayout) {
        title = getString(R.string.app_settings)
        cards(root,
            listOf(
                // 5.10: back into the setup guide any time; finished steps tick themselves
                Triple(R.drawable.ic_l_list_checks, R.string.guide_title to getString(R.string.guide_sub)) {
                    startActivity(Intent(this, OnboardingActivity::class.java).putExtra(OnboardingActivity.EXTRA_GUIDE, true))
                },
                Triple(R.drawable.ic_l_cloud, R.string.set_online_model to getString(R.string.set_online_model_sub)) { open(B_MODELS) },
                Triple(R.drawable.ic_l_smartphone, R.string.llm_title to getString(R.string.tools_llm_sub)) { open(OfflineModelActivity::class.java) },
                Triple(R.drawable.ic_l_mic, R.string.pref_voice to getString(R.string.set_voice_sub)) { open(B_VOICE) },
                Triple(R.drawable.ic_l_palette, R.string.set_look_lang to getString(R.string.set_look_sub)) { open(B_LOOK) },
                Triple(R.drawable.ic_l_info, R.string.set_about_update to getString(R.string.set_about_sub, versionName())) { open(B_ABOUT) },
            ),
        )
        val adv = advancedSection(root)
        adv.tag = "settings-advanced"
        buildAdvancedList(adv)
    }

    /** 4.1 «پیشرفته»: everything else, as one list of pages. */
    private fun buildAdvancedList(root: LinearLayout) {
        // 4.2: three short groups instead of one list of 14; «ابزارها» (a second list of the same screens) is gone and
        // the two diagnostics pages sit here directly (the agent still opens every screen with armanx:// buttons)
        fun row(icon: Int, t: Int, sub: Int, go: () -> Unit) = Triple(icon, getString(t) as CharSequence to getString(sub) as CharSequence?, go)
        root.addView(section(R.string.adv_agent))
        linkCard(root, listOf(
            row(R.drawable.ic_l_shield_check, R.string.set_agent, R.string.set_agent_sub) { open(B_AGENT) },
            row(R.drawable.ic_l_shield, R.string.set_privacy, R.string.set_privacy_sub) { open(B_PRIVACY) }, // 4.3
            row(R.drawable.ic_l_list_checks, R.string.fb_title, R.string.fb_sub) { open(B_FALLBACK) }, // 4.3
            row(R.drawable.ic_l_book_open_check, R.string.sk_title, R.string.sk_sub) { open(SkillsActivity::class.java) },
            row(R.drawable.ic_l_target, R.string.goals_title, R.string.set_goals_sub) { open(GoalsActivity::class.java) },
            row(R.drawable.ic_l_clock, R.string.auto_title, R.string.tools_auto_sub) { open(AutomationActivity::class.java) },
            row(R.drawable.ic_l_smartphone, R.string.ph_title, R.string.ph_sub) { open(PhoneAbilitiesActivity::class.java) },
            row(R.drawable.ic_l_brain, R.string.mem_title, R.string.set_memory_sub) { open(MemoryActivity::class.java) },
        ))
        // 4.4: Nova tools (offline Wikipedia, memory, OCR, speech) for the online model through a local MCP server
        root.addView(switchRow(getString(R.string.mcp_title), getString(R.string.mcp_hint), hub.settings.armanxTools) { on ->
            if (on != hub.settings.armanxTools) setArmanxTools(on)
        }.apply { tag = "armanx-tools-switch" }, matchWrap().apply { topMargin = dp(10) })
        root.addView(section(R.string.adv_linux))
        // 4.2.1: one row; Built-in Linux, Terminal, APK builds, built apps and the toolkit all live on that page
        linkCard(root, listOf(
            row(R.drawable.ic_l_folder_open, R.string.set_files, R.string.set_files_sub) { open(B_FILES) },
            row(R.drawable.ic_l_database, R.string.st_storage_title, R.string.st_storage_sub) { open(B_STORAGE) }, // 4.3
        ))
        root.addView(section(R.string.set_diag))
        linkCard(root, listOf(
            row(R.drawable.ic_l_flask_conical, R.string.st_title, R.string.st_sub) { open(SelfTestActivity::class.java) },
            row(R.drawable.ic_l_bug, R.string.crash_reports, R.string.crash_reports_sub) { open(CrashReportsActivity::class.java) },
        ))
    }

    /** 4.4: rewrites OpenCode's config with or without the Nova MCP server and restarts an idle server. */
    private fun setArmanxTools(on: Boolean) {
        hub.settings.armanxTools = on
        val server = App.server
        if (server.runtime.isInstalled) {
            runCatching { server.installer.writeOpenCodeConfig(hub.settings.autoApprove) }
            if (server.isRunning && hub.busySessions.isEmpty()) hub.scope.launch { server.restart() }
        }
        android.widget.Toast.makeText(this, if (on) R.string.mcp_on_toast else R.string.mcp_off_toast, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun linkCard(root: LinearLayout, rows: List<Triple<Int, Pair<CharSequence, CharSequence?>, () -> Unit>>) {
        val card = groupCard()
        rows.forEachIndexed { i, (icon, ts, go) ->
            if (i > 0) card.addView(divider())
            card.addView(categoryRow(icon, ts.first, ts.second) { go() }, matchWrap())
        }
        root.addView(card, matchWrap().apply { topMargin = dp(6) })
    }

    // ---- «مدل آنلاین و کلید API» (4.1) ----
    private fun buildModels(root: LinearLayout) {
        title = getString(R.string.set_online_model)
        root.addView(hint(getString(R.string.set_online_model_intro)), matchWrap())
        // OpenRouter: the free backup brain (optional); the key is kept encrypted and reaches OpenCode only in its environment
        root.addView(section(R.string.or_title))
        root.addView(hint(getString(R.string.or_hint)), matchWrap())
        val s = hub.settings
        val field = android.widget.EditText(this).apply {
            setSingleLine(); hint = getString(R.string.or_key_hint); tag = "or-key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR
            if (s.openRouterKey.isNotBlank()) setText(s.openRouterKey)
        }
        root.addView(field, matchWrap())
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.save)) {
            val v = field.text.toString().trim()
            if (v.isNotEmpty() && !v.startsWith("sk-or-")) android.widget.Toast.makeText(this, R.string.or_key_odd, android.widget.Toast.LENGTH_LONG).show()
            s.openRouterKey = v
            applyServerEnv()
            android.widget.Toast.makeText(this, if (v.isEmpty()) R.string.or_key_removed else R.string.or_key_saved, android.widget.Toast.LENGTH_LONG).show()
        })
        row.addView(smallButton(getString(R.string.or_get_key)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://openrouter.ai/keys"))) }
        })
        root.addView(row, matchWrap())
        root.addView(keyRestartRow(), matchWrap()) // 5.26: pending key restart note + restart now
        addTars(root)
        addFreeProviders(root) // 5.8: Gemini/Groq/Cloudflare/Z.ai/NVIDIA/Cohere/SambaNova/Kilo/Requesty
        addRemoteServer(root) // 5.25: «سرور راه دور» (https only, off by default, built-in fallback)
        root.addView(section(R.string.set_online))
        addConnection(root)
    }

    /**
     * 4.2 «کلید تارس» (paid models from tars.chat): kept encrypted, handed to OpenCode only as TARS_API_KEY; saving it
     * reads the key's model list (GET /v1/models) and writes the `tars` provider into opencode.json.
     */
    private fun addTars(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.tars_title))
        root.addView(hint(getString(R.string.tars_hint)), matchWrap())
        val field = android.widget.EditText(this).apply {
            setSingleLine(); hint = getString(R.string.tars_key_hint); tag = "tars-key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR
            if (s.tarsKey.isNotBlank()) setText(s.tarsKey)
        }
        root.addView(field, matchWrap())
        val status = hint(tarsStatus()).apply { tag = "tars-status" }
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.save)) {
            val v = field.text.toString().trim()
            s.tarsKey = v
            if (v.isEmpty()) {
                s.tarsModels = ""
                if (App.server.runtime.isInstalled) runCatching { App.server.installer.writeOpenCodeConfig(s.autoApprove) }
                applyServerEnv()
                status.text = tarsStatus()
                android.widget.Toast.makeText(this, R.string.tars_key_removed, android.widget.Toast.LENGTH_LONG).show()
                return@smallButton
            }
            status.text = getString(R.string.tars_checking)
            hub.scope.launch {
                val r = withContext(Dispatchers.IO) { App.server.refreshTars(15_000) }
                applyServerEnv()
                status.text = tarsStatus()
                val msg = when (r) {
                    is com.ayar.agent.runtime.Tars.Fetch.Ok -> getString(R.string.tars_saved_n, r.models.size)
                    com.ayar.agent.runtime.Tars.Fetch.BadKey -> getString(R.string.tars_key_expired)
                    else -> getString(R.string.tars_saved_offline)
                }
                android.widget.Toast.makeText(this@SettingsActivity, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        })
        row.addView(smallButton(getString(R.string.tars_get_key)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(com.ayar.agent.runtime.Tars.KEYS_URL))) }
        })
        root.addView(row, matchWrap())
        root.addView(status, matchWrap())
        root.addView(keyRestartRow(), matchWrap()) // 5.26
    }


    /**
     * 5.8 «مرکز ارائه‌دهنده‌های رایگان»: one card per provider (separateSettings cards each section), key kept
     * encrypted and handed to OpenCode only through its environment, «آزمایش اتصال» probes with one token, and a
     * short Persian note on the free cap and its catch. Saving rewrites opencode.json and restarts an idle server.
     */
    private fun addFreeProviders(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.fp_title))
        root.addView(hint(getString(R.string.fp_intro)), matchWrap())
        // 5.14 «چک سلامت همه»: one 1-token probe per active provider, a few at a time; the result lands
        // beside each card below (green/yellow/red + response time) and is kept on the phone.
        root.addView(hint(getString(R.string.fp_health_intro)), matchWrap())
        val healthSummary = hint("").apply { tag = "fp-health-summary" }
        val statusViews = HashMap<String, TextView>()
        val keyFields = HashMap<String, android.widget.EditText>()
        val accountFields = HashMap<String, android.widget.EditText>()
        val customFields = HashMap<String, android.widget.EditText>()
        val healthButton = smallButton(getString(R.string.fp_health_all)) {
            val saved = com.ayar.agent.runtime.FreeProviders.Provider.entries.associateWith { p ->
                com.ayar.agent.runtime.FreeProviders.Saved(
                    keyFields[p.id]?.text?.toString()?.isNotBlank() == true,
                    accountFields[p.id]?.text?.toString() ?: s.cloudflareAccountId,
                    customFields[p.id]?.text?.toString().orEmpty())
            }
            val targets = com.ayar.agent.runtime.ProviderHealth.checkable(saved, s.providerStatusMap())
            if (targets.isEmpty()) {
                healthSummary.text = getString(R.string.fp_health_none)
                return@smallButton
            }
            healthSummary.text = getString(R.string.fp_health_checking)
            targets.forEach { statusViews[it.id]?.text = getString(R.string.fp_health_checking) }
            // read the fields here, on the UI thread; the probes below run in the background
            val inputs = targets.associate { p -> p.id to Triple(
                keyFields[p.id]?.text?.toString().orEmpty(),
                accountFields[p.id]?.text?.toString() ?: s.cloudflareAccountId,
                customFields[p.id]?.text?.toString()) }
            hub.scope.launch {
                val fresh = withContext(Dispatchers.IO) {
                    com.ayar.agent.runtime.ProviderHealth.checkAll(targets.map { it.id }) { id ->
                        val p = com.ayar.agent.runtime.FreeProviders.byId(id)!!
                        val input = inputs.getValue(id)
                        val probe = com.ayar.agent.runtime.FreeProviders.probe(
                            p, input.first, input.second, input.third,
                            com.ayar.agent.runtime.ProviderHealth.TIMEOUT_MS)
                        com.ayar.agent.runtime.ProviderHealth.classify(
                            id, probe.test, probe.latencyMs, System.currentTimeMillis())
                    }
                }
                s.saveProviderHealth(fresh)
                // 5.16: each health probe is one real request against the day's quota
                targets.forEach { s.recordProviderUsage(it.id, 1L, PROBE_TOKENS, approx = true) }
                targets.forEach { statusViews[it.id]?.text = providerStatus(it) }
                healthSummary.text = getString(R.string.fp_health_summary,
                    fresh.values.count { it.level == com.ayar.agent.runtime.ProviderHealth.Level.GREEN },
                    fresh.values.count { it.level == com.ayar.agent.runtime.ProviderHealth.Level.YELLOW },
                    fresh.values.count { it.level == com.ayar.agent.runtime.ProviderHealth.Level.RED })
            }
        }.apply { tag = "fp-health-all" }
        root.addView(healthButton, matchWrap())
        root.addView(healthSummary, matchWrap())
        for (p in com.ayar.agent.runtime.FreeProviders.Provider.entries) {
            root.addView(sectionText(p.displayName))
            root.addView(hint(getString(providerHint(p))), matchWrap())
            val field = passwordField(getString(R.string.fp_key_hint, p.displayName), "fp-key-" + p.id, s.freeProviderKey(p))
            root.addView(field, matchWrap())
            val account = if (p.needsAccountId) android.widget.EditText(this).apply {
                setSingleLine(); hint = getString(R.string.fp_cf_account_hint); tag = "fp-account-" + p.id
                textDirection = View.TEXT_DIRECTION_LTR
                if (s.cloudflareAccountId.isNotBlank()) setText(s.cloudflareAccountId)
            } else null
            if (account != null) root.addView(account, matchWrap())
            val custom = android.widget.EditText(this).apply {
                setSingleLine(); hint = getString(R.string.fp_custom_model_hint); tag = "fp-model-" + p.id
                textDirection = View.TEXT_DIRECTION_LTR
                val v = s.freeProviderCustomModel(p); if (v.isNotBlank()) setText(v)
            }
            root.addView(custom, matchWrap())
            val status = hint(providerStatus(p)).apply { tag = "fp-status-" + p.id }
            keyFields[p.id] = field; customFields[p.id] = custom; statusViews[p.id] = status
            if (account != null) accountFields[p.id] = account
            val row = horizontal(this)
            row.addView(smallButton(getString(R.string.save)) {
                s.setFreeProviderKey(p, field.text.toString())
                if (account != null) s.cloudflareAccountId = account.text.toString()
                s.setFreeProviderCustomModel(p, custom.text.toString())
                if (App.server.runtime.isInstalled) runCatching { App.server.installer.writeOpenCodeConfig(s.autoApprove) }
                applyServerEnv()
                status.text = providerStatus(p)
                android.widget.Toast.makeText(this, if (field.text.isBlank()) R.string.fp_key_removed else R.string.fp_key_saved,
                    android.widget.Toast.LENGTH_LONG).show()
            })
            row.addView(smallButton(getString(R.string.fp_show_key)) { togglePassword(field) })
            row.addView(smallButton(getString(R.string.fp_test)) {
                status.text = getString(R.string.fp_testing)
                hub.scope.launch {
                    val probe = withContext(Dispatchers.IO) {
                        com.ayar.agent.runtime.FreeProviders.probe(
                            p, field.text.toString(), account?.text?.toString() ?: s.cloudflareAccountId, custom.text.toString(),
                            com.ayar.agent.runtime.ProviderHealth.TIMEOUT_MS)
                    }
                    // 5.14: a single test is a health result too, kept beside the card
                    s.saveProviderHealth(mapOf(p.id to com.ayar.agent.runtime.ProviderHealth.classify(
                        p.id, probe.test, probe.latencyMs, System.currentTimeMillis())))
                    // 5.16: the connection test is one real request against the day's quota
                    s.recordProviderUsage(p.id, 1L, PROBE_TOKENS, approx = true)
                    val r = probe.test
                    status.text = when (r) {
                        com.ayar.agent.runtime.FreeProviders.Test.Ok -> getString(R.string.fp_test_ok)
                        com.ayar.agent.runtime.FreeProviders.Test.BadKey -> getString(R.string.fp_test_bad_key)
                        com.ayar.agent.runtime.FreeProviders.Test.Quota -> getString(R.string.fp_test_quota)
                        com.ayar.agent.runtime.FreeProviders.Test.Busy -> getString(R.string.fp_test_busy)
                        is com.ayar.agent.runtime.FreeProviders.Test.Failed -> getString(R.string.fp_test_failed, r.why)
                    } + healthLine(p)?.let { "\n" + it }.orEmpty() + quotaLine(p)?.let { "\n" + it }.orEmpty()
                }
            })
            row.addView(smallButton(getString(R.string.fp_get_key)) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(p.keysUrl))) }
            })
            root.addView(row, matchWrap())
            root.addView(status, matchWrap())
            root.addView(keyRestartRow(), matchWrap()) // 5.26
        }
    }

    /**
     * 5.25 «سرور راه دور»: OpenCode on a remote Linux box over https (for example the free Altare
     * sandbox behind its tunnel). Off by default; https only; the password is stored encrypted like
     * the other keys and never logged. When it is on but unreachable, chat falls back to the built-in
     * server by itself (AgentHub) with one short notice.
     */
    private fun addRemoteServer(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.remote_title))
        root.addView(hint(getString(R.string.remote_hint)), matchWrap())
        root.addView(switchRow(getString(R.string.remote_on), getString(R.string.remote_on_hint), s.remoteEnabled) { on ->
            s.remoteEnabled = on
            hub.disconnect()
            if (on) hub.autoConnect()
        }.apply { tag = "remote-switch" }, matchWrap())
        val urlField = android.widget.EditText(this).apply {
            setSingleLine(); hint = getString(R.string.remote_url_hint); tag = "remote-url"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            textDirection = View.TEXT_DIRECTION_LTR
            if (s.remoteUrl.isNotBlank()) setText(s.remoteUrl)
        }
        root.addView(urlField, matchWrap())
        val pwField = passwordField(getString(R.string.remote_pw_hint), "remote-pw", s.remotePassword)
        root.addView(pwField, matchWrap())
        val status = hint("").apply { tag = "remote-status" }
        fun save(): Boolean {
            val url = urlField.text.toString().trim()
            if (url.isNotEmpty() && !com.ayar.agent.runtime.RemoteServer.validUrl(url)) {
                status.text = getString(R.string.remote_bad_url)
                return false
            }
            s.remoteUrl = url
            s.remotePassword = pwField.text.toString()
            return true
        }
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.save)) {
            if (save()) {
                hub.disconnect()
                if (s.remoteEnabled) hub.autoConnect()
                android.widget.Toast.makeText(this, R.string.remote_saved, android.widget.Toast.LENGTH_LONG).show()
            }
        })
        row.addView(smallButton(getString(R.string.test_connection)) {
            if (!save()) return@smallButton
            val cfg = com.ayar.agent.runtime.RemoteServer.connection(s.remoteUrl, s.remotePassword)
            if (cfg == null) {
                status.text = getString(R.string.remote_bad_url)
                return@smallButton
            }
            status.text = getString(R.string.remote_testing)
            hub.scope.launch {
                status.text = try {
                    com.ayar.agent.api.Detector.detect(cfg)
                    getString(R.string.remote_test_ok)
                } catch (e: com.ayar.agent.api.ApiException) {
                    getString(if (e.kind == com.ayar.agent.api.FailureKind.UNAUTHORIZED) R.string.remote_test_bad_pw else R.string.remote_test_fail)
                } catch (_: Exception) {
                    getString(R.string.remote_test_fail)
                }
            }
        })
        root.addView(row, matchWrap())
        root.addView(status, matchWrap())
    }

    private fun sectionText(label: String): TextView = textView(label, 13.5f, R.color.muted, bold = true).apply {
        tag = "settings-section"; setPadding(0, dp(18), 0, dp(4))
    }

    private fun passwordField(hintText: String, tag: String, value: String) = android.widget.EditText(this).apply {
        setSingleLine(); hint = hintText; this.tag = tag
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        textDirection = View.TEXT_DIRECTION_LTR
        if (value.isNotBlank()) setText(value)
    }

    private fun togglePassword(field: android.widget.EditText) {
        val shown = field.inputType and android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD != 0
        field.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            if (shown) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            else android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        field.setSelection(field.text.length)
    }

    private fun providerHint(p: com.ayar.agent.runtime.FreeProviders.Provider): Int = when (p) {
        com.ayar.agent.runtime.FreeProviders.Provider.GEMINI -> R.string.fp_hint_gemini
        com.ayar.agent.runtime.FreeProviders.Provider.GROQ -> R.string.fp_hint_groq
        com.ayar.agent.runtime.FreeProviders.Provider.CLOUDFLARE -> R.string.fp_hint_cloudflare
        com.ayar.agent.runtime.FreeProviders.Provider.ZAI -> R.string.fp_hint_zai
        com.ayar.agent.runtime.FreeProviders.Provider.NVIDIA -> R.string.fp_hint_nvidia
        com.ayar.agent.runtime.FreeProviders.Provider.COHERE -> R.string.fp_hint_cohere
        com.ayar.agent.runtime.FreeProviders.Provider.SAMBANOVA -> R.string.fp_hint_sambanova
        com.ayar.agent.runtime.FreeProviders.Provider.KILO -> R.string.fp_hint_kilo
        com.ayar.agent.runtime.FreeProviders.Provider.REQUESTY -> R.string.fp_hint_requesty
        com.ayar.agent.runtime.FreeProviders.Provider.FREEMODEL -> R.string.fp_hint_freemodel
    }

    private fun providerStatus(p: com.ayar.agent.runtime.FreeProviders.Provider): String {
        // 5.13: remote status first — hidden/degraded with its reason; the saved key below is untouched
        val remote = hub.settings.providerStatusMap()[p.id]
        val fa = hub.settings.language == "fa"
        when (remote?.status) {
            com.ayar.agent.runtime.ProviderStatus.Status.HIDDEN ->
                return getString(R.string.fp_status_hidden, remote.reason(fa)) + quotaLine(p)?.let { "\n" + it }.orEmpty()
            com.ayar.agent.runtime.ProviderStatus.Status.DEGRADED ->
                return getString(R.string.fp_status_degraded, remote.reason(fa)) + quotaLine(p)?.let { "\n" + it }.orEmpty()
            else -> Unit
        }
        val saved = hub.settings.freeProvidersSaved()[p]
        val base = if (saved != null && saved.active(p)) getString(
            if (p.keyOptional && !saved.hasKey) R.string.fp_status_keyless else R.string.fp_status_ready, p.models.size)
        else getString(R.string.fp_status_none)
        return base + healthLine(p)?.let { "\n" + it }.orEmpty() + quotaLine(p)?.let { "\n" + it }.orEmpty()
    }

    /**
     * 5.16 «شمارندهٔ سهمیه»: «امروز: ۱۲ درخواست · حدود ۴۵٬۰۰۰ توکن» beside the card, plus what is left of a
     * known shared daily cap where one exists. Tokens are labelled approximate: providers bill cache
     * differently and probes are estimated. Nothing shown before the first use of the day.
     */
    private fun quotaLine(p: com.ayar.agent.runtime.FreeProviders.Provider): String? {
        val entry = hub.settings.providerQuotaToday()[p.id] ?: return null
        if (entry.requests == 0L && entry.tokens == 0L) return null
        val base = getString(R.string.fp_quota_today,
            digits(entry.requests.toString()), digits("%,d".format(java.util.Locale.US, entry.tokens)))
        val leftReq = com.ayar.agent.runtime.ProviderQuota.remainingRequests(p.id, entry)
        val capReq = com.ayar.agent.runtime.ProviderQuota.CAPS[p.id]?.requestsPerDay
        return if (leftReq != null && capReq != null)
            base + "\n" + getString(R.string.fp_quota_left_requests, digits(leftReq.toString()), digits(capReq.toString()))
        else base
    }

    /** 5.14: «🟢 سالم است · پاسخ در ۸۵۰ میلی‌ثانیه · همین حالا بررسی شد», while the result is fresh. */
    private fun healthLine(p: com.ayar.agent.runtime.FreeProviders.Provider): String? {
        val entry = hub.settings.providerHealthMap()[p.id]
        if (!com.ayar.agent.runtime.ProviderHealth.displayable(entry, System.currentTimeMillis())) return null
        entry!!
        val dot = when (entry.level) {
            com.ayar.agent.runtime.ProviderHealth.Level.GREEN -> "🟢"
            com.ayar.agent.runtime.ProviderHealth.Level.YELLOW -> "🟡"
            com.ayar.agent.runtime.ProviderHealth.Level.RED -> "🔴"
        }
        val reason = getString(when (entry.reason) {
            com.ayar.agent.runtime.ProviderHealth.Reason.OK -> R.string.fp_health_ok
            com.ayar.agent.runtime.ProviderHealth.Reason.SLOW -> R.string.fp_health_slow
            com.ayar.agent.runtime.ProviderHealth.Reason.QUOTA -> R.string.fp_health_quota
            com.ayar.agent.runtime.ProviderHealth.Reason.BUSY -> R.string.fp_health_busy
            com.ayar.agent.runtime.ProviderHealth.Reason.BAD_KEY -> R.string.fp_health_bad_key
            com.ayar.agent.runtime.ProviderHealth.Reason.SERVER -> R.string.fp_health_server
            com.ayar.agent.runtime.ProviderHealth.Reason.NETWORK -> R.string.fp_health_network
            com.ayar.agent.runtime.ProviderHealth.Reason.TIMEOUT -> R.string.fp_health_timeout
            com.ayar.agent.runtime.ProviderHealth.Reason.FAILED -> R.string.fp_health_failed
        })
        return getString(R.string.fp_health_line, dot, reason, latencyText(entry.latencyMs), agoText(entry.checkedAt))
    }

    private fun digits(n: String): String =
        if (hub.settings.language == "fa") com.ayar.agent.runtime.Sizes.toPersianDigits(n) else n

    private fun latencyText(ms: Long): String =
        if (ms < 1_000L) getString(R.string.fp_health_ms, digits(ms.toString()))
        else getString(R.string.fp_health_sec, digits(String.format(java.util.Locale.US, "%.1f", ms / 1_000.0)))

    private fun agoText(checkedAt: Long): String {
        val ageMin = ((System.currentTimeMillis() - checkedAt) / 60_000L).coerceAtLeast(0L)
        return when {
            ageMin < 1L -> getString(R.string.fp_health_just_now)
            ageMin < 60L -> getString(R.string.fp_health_minutes_ago, digits(ageMin.toString()))
            else -> getString(R.string.fp_health_hours_ago, digits((ageMin / 60L).toString()))
        }
    }

    private fun tarsStatus(): String {
        val s = hub.settings
        if (s.tarsKey.isBlank()) return getString(R.string.tars_status_none)
        val n = com.ayar.agent.runtime.Tars.decode(s.tarsModels).size
        return if (n > 0) getString(R.string.tars_status_n, n) else getString(R.string.tars_status_unknown)
    }

    /**
     * 4.1/5.26: provider keys live in the server's environment, so a running built-in server restarts to
     * pick a saved key up. While a chat or goal is running the restart is marked pending instead of
     * killing that work (or silently never happening): it runs by itself when the last session ends,
     * and the card shows «کلید ذخیره شد؛ بعد از تمام شدن کار فعلی فعال می‌شود» with a restart-now button.
     */
    private fun applyServerEnv() {
        hub.requestKeyRestart()
        refreshKeyRestartRows()
    }

    private val keyRestartRows = mutableListOf<View>()

    /** 5.26: the pending-restart note + «الان ریستارت کن» (with confirmation) shown on a key card. */
    private fun keyRestartRow(): LinearLayout {
        val row = vertical(this, 0).apply { tag = "fp-key-restart" }
        row.addView(hint(getString(R.string.fp_key_pending)), matchWrap())
        row.addView(smallButton(getString(R.string.fp_restart_now)) {
            android.app.AlertDialog.Builder(this)
                .setTitle(R.string.fp_restart_now)
                .setMessage(R.string.fp_restart_confirm)
                .setPositiveButton(R.string.fp_restart_now) { _, _ ->
                    hub.restartServerNow()
                    refreshKeyRestartRows()
                    android.widget.Toast.makeText(this, R.string.fp_restarting, android.widget.Toast.LENGTH_LONG).show()
                }
                .setNegativeButton(R.string.cancel, null).show()
        }, matchWrap())
        row.gone(!hub.keyRestartPending)
        keyRestartRows += row
        return row
    }

    private fun refreshKeyRestartRows() {
        keyRestartRows.forEach { it.gone(!hub.keyRestartPending) }
    }

    // ---- 4.3 «حریم خصوصی» ----
    private fun buildPrivacy(root: LinearLayout) {
        val s = hub.settings
        root.addView(textView(getString(R.string.privacy_note), 14.5f).apply { tag = "privacy-note" }, matchWrap().apply { topMargin = dp(6) })
        root.addView(section(R.string.pm_title))
        root.addView(switchRow(getString(R.string.pm_title), getString(R.string.pm_hint), s.privateMode) { on ->
            if (on != s.privateMode) PrivateModeUi.set(this, on)
        }.apply { tag = "private-mode-switch" })
        root.addView(hint(getString(R.string.pm_explain)), matchWrap().apply { topMargin = dp(4) })
    }

    // ---- 4.3 «زنجیرهٔ مدل جایگزین» ----
    private fun buildFallback(root: LinearLayout) {
        val s = hub.settings
        root.addView(hint(getString(R.string.fb_intro)), matchWrap())
        root.addView(switchRow(getString(R.string.fb_switch), getString(R.string.fb_switch_hint), s.fallbackChain) { s.fallbackChain = it }
            .apply { tag = "fb-switch" })
        root.addView(section(R.string.fb_order))
        val list = vertical(this).apply { tag = "fb-order" }
        root.addView(list, matchWrap())
        fun render() {
            list.removeAllViews()
            val order = com.ayar.agent.chat.ModelFallback.parseOrder(s.fallbackOrder)
            val card = groupCard()
            order.forEachIndexed { i, g ->
                if (i > 0) card.addView(divider())
                val trailing = horizontal(this).apply {
                    addView(iconButton(R.drawable.ic_l_arrow_up, getString(R.string.fb_up)) {
                        s.fallbackOrder = com.ayar.agent.chat.ModelFallback.encodeOrder(com.ayar.agent.chat.ModelFallback.move(order, g, -1)); render()
                    }.apply { isEnabled = i > 0; alpha = if (i > 0) 1f else 0.3f })
                    addView(iconButton(R.drawable.ic_l_arrow_down, getString(R.string.fb_down)) {
                        s.fallbackOrder = com.ayar.agent.chat.ModelFallback.encodeOrder(com.ayar.agent.chat.ModelFallback.move(order, g, +1)); render()
                    }.apply { isEnabled = i < order.size - 1; alpha = if (i < order.size - 1) 1f else 0.3f })
                }
                card.addView(categoryRow(null, (i + 1).let { n -> (if (s.language == "fa") com.ayar.agent.runtime.Sizes.toPersianDigits(n.toString()) else n.toString()) + ". " + groupTitle(g) },
                    groupSub(g), trailing, chevron = false) {}.apply { tag = "fb-" + g.id }, matchWrap())
            }
            list.addView(card, matchWrap().apply { topMargin = dp(6) })
        }
        render()
        root.addView(hint(getString(R.string.fb_never)), matchWrap().apply { topMargin = dp(10) })
    }

    private fun iconButton(res: Int, desc: String, onClick: () -> Unit) = android.widget.ImageButton(this).apply {
        setImageResource(res); contentDescription = desc
        imageTintList = android.content.res.ColorStateList.valueOf(color(R.color.icon))
        background = null; setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { onClick() }
    }

    private fun groupTitle(g: com.ayar.agent.chat.ModelFallback.Group): String = getString(when (g) {
        com.ayar.agent.chat.ModelFallback.Group.ZEN -> R.string.fb_g_zen
        com.ayar.agent.chat.ModelFallback.Group.KILO -> R.string.fb_g_kilo
        com.ayar.agent.chat.ModelFallback.Group.GEMINI -> R.string.fb_g_gemini
        com.ayar.agent.chat.ModelFallback.Group.ZAI -> R.string.fb_g_zai
        com.ayar.agent.chat.ModelFallback.Group.NVIDIA -> R.string.fb_g_nvidia
        com.ayar.agent.chat.ModelFallback.Group.GROQ -> R.string.fb_g_groq
        com.ayar.agent.chat.ModelFallback.Group.CLOUDFLARE -> R.string.fb_g_cloudflare
        com.ayar.agent.chat.ModelFallback.Group.REQUESTY -> R.string.fb_g_requesty
        com.ayar.agent.chat.ModelFallback.Group.FREEMODEL -> R.string.fb_g_freemodel
        com.ayar.agent.chat.ModelFallback.Group.COHERE -> R.string.fb_g_cohere
        com.ayar.agent.chat.ModelFallback.Group.SAMBANOVA -> R.string.fb_g_sambanova
        com.ayar.agent.chat.ModelFallback.Group.OPENROUTER -> R.string.fb_g_openrouter
        com.ayar.agent.chat.ModelFallback.Group.TARS -> R.string.fb_g_tars
        com.ayar.agent.chat.ModelFallback.Group.OFFLINE -> R.string.fb_g_offline
    })

    private fun groupSub(g: com.ayar.agent.chat.ModelFallback.Group): String {
        val s = hub.settings
        return when (g) {
            com.ayar.agent.chat.ModelFallback.Group.ZEN -> getString(R.string.fb_g_zen_sub)
            com.ayar.agent.chat.ModelFallback.Group.KILO, com.ayar.agent.chat.ModelFallback.Group.GEMINI,
            com.ayar.agent.chat.ModelFallback.Group.ZAI,
            com.ayar.agent.chat.ModelFallback.Group.NVIDIA, com.ayar.agent.chat.ModelFallback.Group.GROQ,
            com.ayar.agent.chat.ModelFallback.Group.CLOUDFLARE, com.ayar.agent.chat.ModelFallback.Group.REQUESTY,
            com.ayar.agent.chat.ModelFallback.Group.FREEMODEL,
            com.ayar.agent.chat.ModelFallback.Group.COHERE, com.ayar.agent.chat.ModelFallback.Group.SAMBANOVA -> {
                val remote = s.providerStatusMap()[g.id]
                when (remote?.status) {
                    com.ayar.agent.runtime.ProviderStatus.Status.HIDDEN ->
                        getString(R.string.fb_g_hidden, remote.reason(s.language == "fa"))
                    com.ayar.agent.runtime.ProviderStatus.Status.DEGRADED ->
                        getString(R.string.fb_g_degraded, remote.reason(s.language == "fa"))
                    // 5.14: a fresh health-check red is skipped by the chain for a while
                    else -> if (g.id in com.ayar.agent.runtime.ProviderHealth.redSkipIds(
                            s.providerHealthMap(), System.currentTimeMillis()))
                        getString(R.string.fb_g_health_red)
                    else getString(if (g.id in s.activeFreeProviderIds()) R.string.fb_g_ready else R.string.fb_g_needs_key)
                }
            }
            com.ayar.agent.chat.ModelFallback.Group.OPENROUTER -> getString(if (s.openRouterKey.isNotBlank()) R.string.fb_g_ready else R.string.fb_g_needs_key)
            com.ayar.agent.chat.ModelFallback.Group.TARS -> getString(if (s.tarsKey.isNotBlank()) R.string.fb_g_ready else R.string.fb_g_needs_key)
            com.ayar.agent.chat.ModelFallback.Group.OFFLINE -> getString(if (runCatching { App.server.llm.anyReady() }.getOrDefault(false)) R.string.fb_g_ready else R.string.fb_g_not_installed)
        }
    }

    // ---- 4.3 «فضای ذخیره‌سازی» ----
    private fun buildStorage(root: LinearLayout) {
        val server = App.server
        val sizeText = textView(getString(R.string.env_size_calc), 14f).apply { tag = "storage-size" }
        root.addView(sizeText, matchWrap().apply { topMargin = dp(6) })
        root.addView(section(R.string.st_wiki))
        val wiki = vertical(this).apply { tag = "storage-wiki" }
        root.addView(wiki, matchWrap())
        root.addView(section(R.string.st_caches))
        root.addView(hint(getString(R.string.st_caches_hint)), matchWrap())
        fun refresh() {
            hub.scope.launch(Dispatchers.IO) {
                val used = runCatching { com.ayar.agent.runtime.treeSize(server.runtime.baseDir) }.getOrDefault(0L)
                val free = runCatching { server.runtime.freeBytes() }.getOrDefault(0L)
                val zims = runCatching { com.ayar.agent.runtime.StorageInfo.zims(server.runtime.guest(com.ayar.agent.runtime.Toolkit.ZIM_DIR)) }.getOrDefault(emptyList())
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    sizeText.text = getString(R.string.env_size, size(used), size(free.coerceAtLeast(0)))
                    renderWiki(wiki, zims) { refresh() }
                }
            }
        }
        root.addView(smallButton(getString(R.string.st_clear_caches)) {
            android.app.AlertDialog.Builder(this).setTitle(R.string.st_clear_caches).setMessage(R.string.st_caches_hint)
                .setPositiveButton(R.string.st_clear) { _, _ ->
                    hub.scope.launch(Dispatchers.IO) {
                        val freed = if (server.installing) 0L else runCatching { server.installer.freeSpace(includeTmp = !server.isRunning) }.getOrDefault(0L)
                        runOnUiThread {
                            android.widget.Toast.makeText(this@SettingsActivity, getString(R.string.env_freed, size(freed)), android.widget.Toast.LENGTH_LONG).show()
                            refresh()
                        }
                    }
                }.setNegativeButton(R.string.cancel, null).show()
        }.apply { tag = "storage-clear" }, wrapWrap())
        refresh()
    }

    private fun renderWiki(box: LinearLayout, zims: List<com.ayar.agent.runtime.StorageInfo.Zim>, after: () -> Unit) {
        box.removeAllViews()
        if (zims.isEmpty()) { box.addView(hint(getString(R.string.st_wiki_none)), matchWrap()); return }
        val card = groupCard()
        zims.forEachIndexed { i, z ->
            if (i > 0) card.addView(divider())
            val lang = getString(when (z.lang) { "fa" -> R.string.st_wiki_fa; "en" -> R.string.st_wiki_en; else -> R.string.st_wiki_other })
            val del = iconButton(R.drawable.ic_l_trash, getString(R.string.st_delete)) {
                android.app.AlertDialog.Builder(this).setTitle(R.string.st_delete_title)
                    .setMessage(getString(R.string.st_delete_msg, lang, size(z.bytes)))
                    .setPositiveButton(R.string.st_delete) { _, _ ->
                        hub.scope.launch(Dispatchers.IO) {
                            com.ayar.agent.runtime.StorageInfo.delete(java.io.File(z.path))
                            App.server.toolkit.notifyChanged()
                            runOnUiThread { after() }
                        }
                    }.setNegativeButton(R.string.cancel, null).show()
            }.apply { tag = "zim-delete-" + z.lang }
            card.addView(categoryRow(R.drawable.ic_l_book_open_check, lang + " · " + size(z.bytes), z.name, del, chevron = false) {}, matchWrap())
        }
        box.addView(card, matchWrap().apply { topMargin = dp(6) })
    }

    // ---- «صدا» (4.1: its own page) ----
    private fun buildVoice(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.vc_input_lang))
        root.addView(radios(listOf(R.string.lang_fa, R.string.lang_en), VoiceLang.entries.indexOf(s.voiceLang)) { i -> s.voiceLang = VoiceLang.entries[i] })
        root.addView(hint(getString(R.string.pref_voice_hint)), matchWrap())
        // 4.5: voice conversation (hands-free)
        root.addView(section(R.string.vc_settings))
        root.addView(switchRow(getString(R.string.vc_auto_listen), getString(R.string.vc_auto_listen_hint), s.voiceAutoListen) { s.voiceAutoListen = it })
        root.addView(section(R.string.vc_silence))
        val sil = com.ayar.agent.voice.Vad.SILENCE_CHOICES
        root.addView(radios(listOf(R.string.vc_silence_short, R.string.vc_silence_normal, R.string.vc_silence_long),
            sil.indexOf(s.voiceSilenceMs).let { if (it < 0) 1 else it }) { i -> s.voiceSilenceMs = sil[i] })
        root.addView(section(R.string.vc_speed))
        val sp = com.ayar.agent.voice.VoiceFallback.SPEEDS
        root.addView(radios(listOf(R.string.vc_speed_slow, R.string.vc_speed_normal, R.string.vc_speed_fast),
            sp.indexOfFirst { kotlin.math.abs(it - s.voiceSpeed) < 0.01f }.let { if (it < 0) 1 else it }) { i -> s.voiceSpeed = sp[i] })
        root.addView(section(R.string.vc_voice))
        val prefs = listOf(com.ayar.agent.voice.VoiceFallback.PREF_AUTO, com.ayar.agent.voice.VoiceFallback.PREF_PHONE)
        root.addView(radios(listOf(R.string.vc_voice_auto, R.string.vc_voice_phone), prefs.indexOf(s.voiceTts).coerceAtLeast(0)) { i -> s.voiceTts = prefs[i] })
        root.addView(hint(getString(R.string.vc_voice_hint)), matchWrap())
    }

    // ---- «عامل و تأییدها» ----
    private fun buildAgent(root: LinearLayout) {
        val s = hub.settings
        val server = App.server
        root.addView(section(R.string.set_offline_agent))
        linkCard(root, listOf(Triple(R.drawable.ic_l_shield_check, getString(R.string.agent_settings) as CharSequence to getString(R.string.set_offline_agent_sub) as CharSequence?) {
            AgentPanel.settingsDialog(this) }))
        root.addView(section(R.string.set_online_agent))
        root.addView(switchRow(getString(R.string.pref_auto_approve), getString(R.string.pref_auto_approve_hint), s.autoApprove) { on ->
            fun apply() {
                s.autoApprove = on
                if (server.runtime.isInstalled) {
                    runCatching { server.installer.writeOpenCodeConfig(on) }
                    if (server.isRunning) hub.scope.launch { server.restart() }
                }
            }
            if (on) android.app.AlertDialog.Builder(this).setTitle(R.string.pref_auto_approve).setMessage(R.string.auto_approve_warning)
                .setPositiveButton(R.string.ok) { _, _ -> apply() }.setNegativeButton(R.string.cancel) { _, _ -> recreate() }.show()
            else apply()
        })
        root.addView(switchRow(getString(R.string.pref_wakelock), getString(R.string.pref_wakelock_hint), s.wakeLock) {
            s.wakeLock = it; com.ayar.agent.AgentService.refresh(this)
        })
    }

    // ---- «فایل‌ها و لینوکس» ----
    private fun buildFiles(root: LinearLayout) {
        val builtin = hub.settings.mode == ServerMode.BUILTIN
        sharedRow = categoryRow(R.drawable.ic_l_folder_open, getString(R.string.shared_folder_title), SharedFolderUi.displayRoot()) { openShared() }
        val card = groupCard()
        card.addView(sharedRow, matchWrap())
        card.addView(divider())
        card.addView(categoryRow(R.drawable.ic_l_folder, getString(R.string.files_title), getString(R.string.tools_files_sub)) { open(FilesActivity::class.java) }, matchWrap())
        if (builtin) { // 4.2.1: «My projects» is the Projects tab
            card.addView(divider())
            card.addView(categoryRow(R.drawable.ic_l_terminal, getString(R.string.term_title), getString(R.string.tools_term_sub)) { open(TerminalActivity::class.java) }, matchWrap())
        }
        root.addView(card, matchWrap().apply { topMargin = dp(6) })
        root.addView(section(R.string.set_linux))
        val rows = arrayListOf(
            Triple(R.drawable.ic_l_database, getString(R.string.srv_title) as CharSequence to getString(R.string.tools_linux_sub) as CharSequence?) { open(RuntimeActivity::class.java) },
        )
        if (builtin) {
            rows += Triple(R.drawable.ic_l_wrench, getString(R.string.tk_title) as CharSequence to getString(R.string.tools_tk_sub) as CharSequence?) { open(ToolkitActivity::class.java) }
            rows += Triple(R.drawable.ic_l_hammer, getString(R.string.tc_open) as CharSequence to getString(R.string.tools_tc_sub) as CharSequence?) { open(ToolchainActivity::class.java) }
            rows += Triple(R.drawable.ic_l_download, getString(R.string.apk_title) as CharSequence to getString(R.string.tools_apk_sub) as CharSequence?) { open(ApkActivity::class.java) }
        }
        linkCard(root, rows)
        val adv = advancedSection(root)
        addAdvanced(adv)
    }

    // ---- «ظاهر» ----
    private fun buildLook(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.pref_theme))
        root.addView(radios(listOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark), ThemeMode.entries.indexOf(s.themeMode)) { i ->
            val m = ThemeMode.entries[i]
            if (m != s.themeMode) { s.themeMode = m; recreate() }
        })
        root.addView(section(R.string.pref_font))
        val preview = textView(MarkdownRenderer.render(this, getString(R.string.font_preview), s.language == "fa"), s.fontSize.sp(15f)).apply {
            background = rounded(color(R.color.bubble_agent), 18, color(R.color.bubble_agent_border))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(radios(listOf(R.string.font_small, R.string.font_medium, R.string.font_large), FontSize.entries.indexOf(s.fontSize)) { i ->
            s.fontSize = FontSize.entries[i]
            preview.textSize = s.fontSize.sp(15f)
        })
        root.addView(preview, matchWrap().apply { topMargin = dp(4) })
        root.addView(section(R.string.pref_language))
        root.addView(radios(listOf(R.string.lang_fa, R.string.lang_en), if (s.language == "fa") 0 else 1) { i ->
            val l = if (i == 0) "fa" else "en"
            if (l != s.language) { s.language = l; com.ayar.agent.data.LangSync.push(this, l); recreate() }
        })
        root.addView(section(R.string.pref_general))
        root.addView(switchRow(getString(R.string.pref_notifications), getString(R.string.pref_notifications_hint), s.notificationsEnabled) { s.notificationsEnabled = it })
    }

    // ---- «درباره» ----
    private fun buildAbout(root: LinearLayout) {
        root.addView(textView(getString(R.string.version_line, versionName()), 17f).apply { medium() }, matchWrap().apply { topMargin = dp(8) })
        // 4.2: the installed OpenCode (the online agent), read again every time this page is shown ([refreshAbout])
        root.addView(textView("", 14.5f, R.color.muted).apply { tag = "about-opencode"; visibility = View.GONE; textDirection = View.TEXT_DIRECTION_LOCALE },
            matchWrap().apply { topMargin = dp(2) })
        root.addView(textView(getString(R.string.set_about_text), 14.5f), matchWrap().apply { topMargin = dp(8) })
        root.addView(section(R.string.set_whatsnew))
        root.addView(textView(getString(R.string.set_whatsnew_text), 14.5f), matchWrap())
        // 5.9: creator card (name, email, GitHub) instead of the old 3.5 look credit line
        linkCard(root, listOf(
            Triple(R.drawable.ic_l_contact, getString(R.string.about_creator) as CharSequence to getString(R.string.about_creator_name) as CharSequence?) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/Armanizm"))) } },
            Triple(R.drawable.ic_l_message_square, getString(R.string.about_email) as CharSequence to getString(R.string.about_email_address) as CharSequence?) {
                runCatching { startActivity(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:arman.zamani68@gmail.com"))) } },
            Triple(R.drawable.ic_l_globe, getString(R.string.about_github) as CharSequence to getString(R.string.about_github_address) as CharSequence?) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/Armanizm"))) } },
        ))
        // 3.5.2: third-party code (proot GPL-2.0, talloc LGPL-3.0 with source links) and model / data notices
        linkCard(root, listOf(Triple(R.drawable.ic_l_scroll_text, getString(R.string.lic_title) as CharSequence to getString(R.string.lic_sub) as CharSequence?) {
            open(LicensesActivity::class.java) }))
        // 3.8: in-app update from GitHub
        linkCard(root, listOf(Triple(R.drawable.ic_l_download, getString(R.string.upd_check) as CharSequence to getString(R.string.upd_check_sub) as CharSequence?) {
            com.ayar.agent.update.AppUpdater.manualCheck(this) }))
        // 4.1: OpenCode (the online agent) updates: now, and a quiet weekly check
        if (hub.settings.mode == ServerMode.BUILTIN && App.server.runtime.isInstalled) {
            val v = App.server.runtime.installedOpenCodeVersion().orEmpty()
            linkCard(root, listOf(Triple(R.drawable.ic_l_cloud, getString(R.string.oc_update_now) as CharSequence to getString(R.string.oc_update_now_sub, v.ifBlank { "?" }) as CharSequence?) {
                AppLinks.open(this, "armanx://do/update-opencode") }))
            ocUpdateSub = (root.getChildAt(root.childCount - 1) as? android.view.ViewGroup)?.let { findSub(it, getString(R.string.oc_update_now_sub, v.ifBlank { "?" })) }
            root.addView(switchRow(getString(R.string.oc_auto_update), getString(R.string.oc_auto_update_hint), hub.settings.openCodeAutoUpdate) { hub.settings.openCodeAutoUpdate = it })
        }
    }

    private var ocUpdateSub: TextView? = null

    private fun findSub(v: View, text: String): TextView? {
        if (v is TextView && v.text.toString() == text) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findSub(v.getChildAt(i), text)?.let { return it }
        return null
    }

    override fun onResume() {
        super.onResume()
        if (intent.getStringExtra(EXTRA_BRANCH) == B_ABOUT) refreshAbout()
    }

    /** 4.2: «OpenCode 2.x» under the app version, read from the installed runtime now (an update may just have run). */
    private fun refreshAbout() {
        val line = window.decorView.findViewWithTag<TextView>("about-opencode") ?: return
        if (hub.settings.mode != ServerMode.BUILTIN || !App.server.runtime.isInstalled) { line.visibility = View.GONE; return }
        hub.scope.launch {
            val v = withContext(Dispatchers.IO) { runCatching { App.server.runtime.installedOpenCodeVersion() }.getOrNull() }.orEmpty()
            line.text = if (v.isBlank()) getString(R.string.about_opencode_unknown) else getString(R.string.about_opencode, v.removePrefix("v"))
            line.visibility = View.VISIBLE
            ocUpdateSub?.text = getString(R.string.oc_update_now_sub, v.ifBlank { "?" })
        }
    }

    /** Online connection (built-in / external, connect screen, auto connect, auto start). */
    private fun addConnection(adv: LinearLayout) {
        val s = hub.settings
        val server = App.server
        adv.addView(radios(listOf(R.string.mode_builtin, R.string.mode_external), if (s.mode == ServerMode.BUILTIN) 0 else 1) { i ->
            val m = if (i == 0) ServerMode.BUILTIN else ServerMode.EXTERNAL
            if (m == s.mode) return@radios
            s.mode = m
            hub.disconnect()
            if (m == ServerMode.BUILTIN) {
                if (!server.runtime.isInstalled) startActivity(Intent(this, OnboardingActivity::class.java))
                else { s.onboardingDone = true; server.startAsync() }
            } else {
                server.stop()
                if (!s.configured) startActivity(Intent(this, ConnectActivity::class.java)) else hub.autoConnect()
            }
        })
        adv.addView(smallButton(getString(R.string.settings)) { startActivity(Intent(this, ConnectActivity::class.java)) }, wrapWrap())
        adv.addView(switchRow(getString(R.string.pref_auto_connect), getString(R.string.pref_auto_connect_hint), s.autoConnect) { s.autoConnect = it })
        adv.addView(switchRow(getString(R.string.pref_autostart), getString(R.string.pref_autostart_hint), s.autoStartServer) { s.autoStartServer = it })
    }

    private var sharedRow: LinearLayout? = null

    private fun refreshSharedRow() {
        val row = sharedRow ?: return
        row.findViewWithTag<TextView>("sub")?.text = SharedFolderUi.displayRoot()
    }

    private fun askAllFiles() {
        android.app.AlertDialog.Builder(this).setTitle(R.string.pref_shared).setMessage(R.string.shared_explain)
            .setPositiveButton(R.string.shared_grant) { _, _ -> requestAllFiles() }.setNegativeButton(R.string.later, null).show()
    }

    private fun openShared() {
        if (!App.server.runtime.sharedFolderAllowed()) { askAllFiles(); return }
        SharedFolderUi.open(this)
    }

    override fun onPause() {
        super.onPause()
        val save = saveMirrors ?: return
        save()
        val server = App.server
        server.runtime.abi?.let { abi -> if (server.runtime.rootfs.isDirectory) runCatching { server.installer.configure(abi) } }
        if (ToolchainInstaller.present(server.runtime)) runCatching { server.toolchain.writeConfig() }
    }

    private fun addAdvanced(adv: LinearLayout) {
        val s = hub.settings
        val server = App.server

        adv.addView(switchRow(getString(R.string.pref_shared), getString(R.string.pref_shared_hint), s.sharedFolder) { on ->
            s.sharedFolder = on
            if (on && !server.runtime.sharedFolderAllowed()) askAllFiles()
            if (server.isRunning) hub.scope.launch { server.restart() }
        })
        // #37: the whole phone storage inside the guest Linux is a separate opt-in from the shared folder
        adv.addView(switchRow(getString(R.string.pref_phone_storage), getString(R.string.pref_phone_storage_hint), s.phoneStorageInLinux) { on ->
            fun apply() {
                s.phoneStorageInLinux = on
                if (on && !server.runtime.sharedFolderAllowed()) askAllFiles()
                if (server.isRunning) hub.scope.launch { server.restart() } // binds are set at server start
            }
            if (on) android.app.AlertDialog.Builder(this).setTitle(R.string.pref_phone_storage).setMessage(R.string.phone_storage_warning)
                .setPositiveButton(R.string.ok) { _, _ -> apply() }.setNegativeButton(R.string.cancel) { _, _ -> recreate() }.show()
            else apply()
        })
        // 2.3.1: where it is, and a way to change it
        val pathText = hint(SharedFolderUi.layoutText(this)).apply { setPadding(0, dp(2), 0, dp(4)) }
        adv.addView(pathText, matchWrap())
        val pathRow = horizontal(this)
        pathRow.addView(smallButton(getString(R.string.shared_open)) { openShared() })
        pathRow.addView(smallButton(getString(R.string.shared_change)) {
            SharedFolderUi.changePath(this) { pathText.text = SharedFolderUi.layoutText(this); refreshSharedRow() }
        })
        adv.addView(pathRow, matchWrap())
        adv.addView(switchRow(getString(R.string.pref_l2s), getString(R.string.pref_l2s_hint), s.link2symlink) { s.link2symlink = it })

        adv.addView(section(R.string.pref_downloads))
        saveMirrors = MirrorFields.addTo(this, adv, s)

        adv.addView(section(R.string.pref_storage))
        val sizeText = textView(getString(R.string.env_size_calc), 14f)
        adv.addView(sizeText, matchWrap())
        fun refreshSize() {
            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val used = com.ayar.agent.runtime.treeSize(server.runtime.baseDir)
                val free = server.runtime.freeBytes()
                runOnUiThread { sizeText.text = getString(R.string.env_size, size(used), size(free.coerceAtLeast(0))) }
            }
        }
        refreshSize()
        adv.addView(smallButton(getString(R.string.env_free)) {
            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val freed = if (server.installing) 0L else server.installer.freeSpace(includeTmp = !server.isRunning)
                runOnUiThread {
                    android.widget.Toast.makeText(this@SettingsActivity, getString(R.string.env_freed, size(freed)), android.widget.Toast.LENGTH_LONG).show()
                    refreshSize()
                }
            }
        }, wrapWrap())
        adv.addView(smallButton(getString(R.string.battery_title)) { askBatteryExemption(force = true) }, wrapWrap())
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun section(label: Int): TextView = textView(getString(label), 13.5f, R.color.muted, bold = true).apply {
        tag = "settings-section"
        setPadding(0, dp(18), 0, dp(4))
    }

    /**
     * 5.6: separate every setting from the next one. The builders above add a flat list (section label, then its
     * radios / switches / fields / hints); this regroups that list into cards — one card per section (or per
     * leading intro block), a hairline between distinct controls inside a card, hints staying with their control.
     * Existing group cards and the collapsed «پیشرفته» head/content keep their own shape (content is regrouped
     * recursively), and a section label above an existing group card stays a label above that card.
     */
    private fun separateSettings(container: LinearLayout) {
        val children = (0 until container.childCount).map { container.getChildAt(it) }
        if (children.any { it.tag == "settings-card" }) return
        container.removeAllViews()
        var card: LinearLayout? = null
        var prev: View? = null
        fun newCard(): LinearLayout {
            val c = vertical(this).apply {
                tag = "settings-card"
                background = surfaceCard(Tok.R_L)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            container.addView(c, matchWrap().apply { topMargin = dp(if (container.childCount == 0) 4 else 12) })
            card = c; prev = null
            return c
        }
        fun standalone(v: View) {
            card = null; prev = null
            container.addView(v, v.layoutParams as? LinearLayout.LayoutParams ?: matchWrap())
        }
        fun needsDivider(before: View, child: View): Boolean {
            if (before.tag == "settings-section" || child.visibility == View.GONE) return false
            if (child is TextView && before is RadioGroup) return false // hint/preview belongs to the radios above it
            if (child.tag == "setting-switch") return before.tag == "setting-switch" || before is RadioGroup
            if (child is RadioGroup) return before.tag == "setting-switch"
            if (child is android.widget.EditText || before is android.widget.EditText) return false
            if (child is TextView && before is TextView) return true
            if (child is LinearLayout && before !is TextView) return true
            return false
        }
        children.forEachIndexed { i, child ->
            when {
                child.tag == "advanced-content" || child.tag == "settings-advanced" -> { separateSettings(child as LinearLayout); standalone(child) }
                child.tag == "advanced-head" || child.tag == "group-card" -> standalone(child)
                child.tag == "settings-section" && children.getOrNull(i + 1)?.tag == "group-card" -> {
                    card = null; prev = null
                    (child as TextView).setPadding(dp(6), dp(18), dp(6), dp(4))
                    container.addView(child, matchWrap())
                }
                else -> {
                    if (child.tag == "settings-section" && prev != null) { card = null; prev = null } // each section, its own card
                    val c = card ?: newCard()
                    if (child.tag == "settings-section") (child as TextView).setPadding(0, dp(2), 0, dp(8))
                    val before = prev
                    if (before != null && needsDivider(before, child)) c.addView(divider(0).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2 + 1))
                            .apply { topMargin = dp(8); bottomMargin = dp(8) }
                    })
                    c.addView(child, child.layoutParams as? LinearLayout.LayoutParams ?: matchWrap())
                    if (child.visibility != View.GONE) prev = child
                }
            }
        }
    }

    private fun radios(labels: List<Int>, selected: Int, onPick: (Int) -> Unit): RadioGroup {
        val g = RadioGroup(this).apply { tag = "setting-radios"; orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, l ->
            g.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = getString(l)
                textSize = 14.5f
                setTextColor(color(R.color.text))
                textDirection = View.TEXT_DIRECTION_LOCALE // 3.5.1: «فارسی» in an English row sits next to its button
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                isChecked = i == selected
                setOnCheckedChangeListener { _, on -> if (on) onPick(i) }
            }, RadioGroup.LayoutParams(0, -2, 1f))
        }
        return g
    }
}
