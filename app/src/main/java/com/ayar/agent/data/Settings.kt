package com.ayar.agent.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ayar.agent.api.ConnectionConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * App settings. The server password / pairing token is encrypted with an AES-256-GCM key that lives in the
 * Android Keystore (never leaves secure hardware where available); everything else is plain preferences.
 */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("ayar", Context.MODE_PRIVATE)

    init {
        // 5.11 migration: a free provider dropped from the catalogue leaves its saved key and custom
        // model behind in prefs; delete any fp_key_/fp_model_ entry whose provider id no longer exists,
        // so the key is gone and never reaches the server environment or opencode.json again.
        val known = com.ayar.agent.runtime.FreeProviders.Provider.entries.map { it.id }.toSet()
        val stale = prefs.all.keys.filter { k ->
            (k.startsWith("fp_key_") || k.startsWith("fp_model_")) &&
                k.removePrefix("fp_key_").removePrefix("fp_model_") !in known
        }
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    var host: String
        get() = prefs.getString("host", DEFAULT_HOST) ?: DEFAULT_HOST
        set(v) = prefs.edit().putString("host", v).apply()
    var port: Int
        get() = prefs.getInt("port", DEFAULT_PORT)
        set(v) = prefs.edit().putInt("port", v).apply()
    var username: String
        get() = prefs.getString("user", "opencode") ?: "opencode"
        set(v) = prefs.edit().putString("user", v).apply()
    var directory: String
        get() = prefs.getString("dir", "") ?: ""
        set(v) = prefs.edit().putString("dir", v).apply()
    var language: String
        get() = prefs.getString("lang", "fa") ?: "fa"
        set(v) = prefs.edit().putString("lang", v).apply()
    var modelKey: String?
        get() = prefs.getString("model", null)
        set(v) = prefs.edit().putString("model", v).apply()
    var agentId: String?
        get() = prefs.getString("agent", null)
        set(v) = prefs.edit().putString("agent", v).apply()
    val configured: Boolean get() = prefs.getBoolean("configured", false)

    /** Starred models (provider/model keys). */
    var favoriteModels: Set<String>
        get() = prefs.getStringSet("fav_models", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("fav_models", HashSet(v)).apply()
    /** Recently chosen models, newest first. */
    var recentModels: List<String>
        get() = prefs.getString("recent_models", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) = prefs.edit().putString("recent_models", v.joinToString("\n")).apply()
    /** Last opened chat, reopened on launch. */
    var lastSessionId: String?
        get() = prefs.getString("last_session", null)
        set(v) = prefs.edit().putString("last_session", v).apply()
    var lastSessionTitle: String?
        get() = prefs.getString("last_session_title", null)
        set(v) = prefs.edit().putString("last_session_title", v).apply()

    // ---- 1.3: look & behaviour ----
    var themeMode: ThemeMode
        get() = ThemeMode.from(prefs.getString("theme", null))
        set(v) = prefs.edit().putString("theme", v.key).apply()
    var fontSize: FontSize
        get() = FontSize.from(prefs.getString("font_size", null))
        set(v) = prefs.edit().putString("font_size", v.key).apply()
    /** "Task done", error and permission alerts (the ongoing "working" notification is required by Android). */
    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notify", true)
        set(v) = prefs.edit().putBoolean("notify", v).apply()
    /** Connect to the saved server (and reopen the last chat) when the app opens. */
    var autoConnect: Boolean
        get() = prefs.getBoolean("auto_connect", true)
        set(v) = prefs.edit().putBoolean("auto_connect", v).apply()
    var voiceLang: VoiceLang
        get() = VoiceLang.from(prefs.getString("voice_lang", null))
        set(v) = prefs.edit().putString("voice_lang", v.tag).apply()

    var password: String
        get() = prefs.getString("pw", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("pw", if (v.isEmpty()) null else encrypt(v)).apply()

    /** 5.23: the user's own GitHub token for project backup; encrypted like the keys, entered in the app only. */
    var githubToken: String
        get() = prefs.getString("gh_token", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("gh_token", if (v.isBlank()) null else encrypt(v.trim())).apply()

    /** Pollinations user-authorized image-generation token; encrypted with Android Keystore and never sent to OpenCode. */
    var pollinationsToken: String
        get() = prefs.getString("pollinations_token", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("pollinations_token", if (v.isBlank()) null else encrypt(v.trim())).apply()
    /** Pollinations BYOP token expiry (epoch millis); expired credentials are never reused. */
    var pollinationsTokenExpiresAt: Long
        get() = prefs.getLong("pollinations_token_expires_at", 0L)
        set(v) = prefs.edit().putLong("pollinations_token_expires_at", v).apply()
    fun clearPollinationsToken() {
        prefs.edit().remove("pollinations_token").remove("pollinations_token_expires_at").apply()
    }

    /** 5.23: the GitHub repository ("owner/repo") a project backs up to; not a secret. */
    fun githubRepoFor(dir: String): String = prefs.getString("gh_repo_" + dir.trimEnd('/'), "") ?: ""
    fun setGithubRepoFor(dir: String, repo: String) =
        prefs.edit().putString("gh_repo_" + dir.trimEnd('/'), repo.trim()).apply()

    fun markConfigured() = prefs.edit().putBoolean("configured", true).apply()

    // ---- 2.0: built-in Linux server ----
    /** BUILTIN = OpenCode runs inside the app's own Linux; EXTERNAL = the 1.x behaviour (a server you run yourself). */
    var mode: ServerMode
        get() = ServerMode.from(prefs.getString("mode", null), configured)
        set(v) = prefs.edit().putString("mode", v.key).apply()
    /** Generated once; protects the built-in server from other apps on the phone. Keystore-encrypted like [password]. */
    /** 4.1: OpenRouter key (backup free models); stored encrypted, handed to OpenCode only through its environment. */
    var openRouterKey: String
        get() = prefs.getString("or_key", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("or_key", if (v.isBlank()) null else encrypt(v.trim())).apply()

    /** 4.2: Tars key (paid models); stored encrypted, handed to OpenCode only as TARS_API_KEY in its environment. */
    var tarsKey: String
        get() = prefs.getString("tars_key", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("tars_key", if (v.isBlank()) null else encrypt(v.trim())).apply()
    /** 4.2: the last good Tars model list (JSON, see [com.ayar.agent.runtime.Tars.encode]); kept when a refresh fails. */
    var tarsModels: String
        get() = prefs.getString("tars_models", "") ?: ""
        set(v) = prefs.edit().putString("tars_models", v).apply()

    // ---- 5.8 «مرکز ارائه‌دهنده‌های رایگان»: Gemini / Groq / Cloudflare / Z.ai keys, encrypted like the others ----
    fun freeProviderKey(p: com.ayar.agent.runtime.FreeProviders.Provider): String =
        prefs.getString("fp_key_" + p.id, null)?.let { decrypt(it) } ?: ""
    fun setFreeProviderKey(p: com.ayar.agent.runtime.FreeProviders.Provider, v: String) =
        prefs.edit().putString("fp_key_" + p.id, if (v.isBlank()) null else encrypt(v.trim())).apply()
    /** Cloudflare account id (goes in the base URL; kept encrypted too, it identifies the account). */
    var cloudflareAccountId: String
        get() = prefs.getString("fp_cf_account", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("fp_cf_account", if (v.isBlank()) null else encrypt(v.trim())).apply()
    /** One optional user-typed extra model id per free provider (free catalogues rotate). */
    fun freeProviderCustomModel(p: com.ayar.agent.runtime.FreeProviders.Provider): String =
        prefs.getString("fp_model_" + p.id, "") ?: ""
    fun setFreeProviderCustomModel(p: com.ayar.agent.runtime.FreeProviders.Provider, v: String) =
        prefs.edit().putString("fp_model_" + p.id, v.trim()).apply()
    /** Saved state of every free provider, for config writing and the fallback chain. */
    fun freeProvidersSaved(): Map<com.ayar.agent.runtime.FreeProviders.Provider, com.ayar.agent.runtime.FreeProviders.Saved> =
        com.ayar.agent.runtime.FreeProviders.Provider.entries.associateWith {
            com.ayar.agent.runtime.FreeProviders.Saved(freeProviderKey(it).isNotBlank(), cloudflareAccountId, freeProviderCustomModel(it))
        }
    fun activeFreeProviderIds(): Set<String> =
        com.ayar.agent.runtime.ProviderStatus.activeIds(
            freeProvidersSaved().filter { (p, s) -> s.active(p) }.keys.map { it.id }.toSet(),
            providerStatusMap())

    // ---- 5.13 «فهرست ارائه‌دهنده‌ها از راه دور»: cached providers.json + last daily check.
    // The cache only ever hides/degrades a known provider; saved keys above are never touched by it. ----
    var providersStatusCache: String
        get() = prefs.getString("providers_status", "") ?: ""
        set(v) = prefs.edit().putString("providers_status", v).apply()
    var providersStatusCheckedAt: Long
        get() = prefs.getLong("providers_status_at", 0L)
        set(v) = prefs.edit().putLong("providers_status_at", v).apply()
    fun providerStatusMap(): Map<String, com.ayar.agent.runtime.ProviderStatus.Entry> =
        com.ayar.agent.runtime.ProviderStatus.cached(this)

    // ---- 5.14 «چک سلامت ارائه‌دهنده‌ها»: last probe result per provider (level/reason/latency/time only,
    // never a key). A fresh red leaves the fallback chain for a while; the picker and manual picks stay. ----
    var providerHealthCache: String
        get() = prefs.getString("provider_health", "") ?: ""
        set(v) = prefs.edit().putString("provider_health", v).apply()
    fun providerHealthMap(): Map<String, com.ayar.agent.runtime.ProviderHealth.Entry> =
        com.ayar.agent.runtime.ProviderHealth.decode(providerHealthCache)
    /** Merges fresh probe results over the stored ones and saves. */
    fun saveProviderHealth(fresh: Map<String, com.ayar.agent.runtime.ProviderHealth.Entry>) {
        if (fresh.isEmpty()) return
        providerHealthCache = com.ayar.agent.runtime.ProviderHealth.encode(providerHealthMap() + fresh)
    }
    /** The fallback chain's providers: active, not hidden from afar, and not fresh-red from the health check. */
    fun fallbackFreeProviderIds(now: Long = System.currentTimeMillis()): Set<String> =
        com.ayar.agent.runtime.ProviderHealth.fallbackIds(activeFreeProviderIds(), providerHealthMap(), now)

    // ---- 5.16 «شمارندهٔ سهمیه»: today's requests/tokens per free provider (local date; a new day resets).
    // Only provider id + counters are stored: never a key, never an error body. ----
    var providerQuotaCache: String
        get() = prefs.getString("provider_quota", "") ?: ""
        set(v) = prefs.edit().putString("provider_quota", v).apply()
    fun providerQuotaToday(now: Long = System.currentTimeMillis()): Map<String, com.ayar.agent.runtime.ProviderQuota.Entry> =
        com.ayar.agent.runtime.ProviderQuota.decode(providerQuotaCache, com.ayar.agent.runtime.ProviderQuota.dayKey(now))
    /** Adds one use (a model step, a health probe, a connection test) to today's counter. */
    fun recordProviderUsage(providerId: String?, requests: Long, tokens: Long, approx: Boolean = false) {
        if (!com.ayar.agent.runtime.ProviderQuota.known(providerId)) return
        synchronized(QUOTA_LOCK) {
            val now = System.currentTimeMillis()
            val today = com.ayar.agent.runtime.ProviderQuota.dayKey(now)
            val fresh = com.ayar.agent.runtime.ProviderQuota.record(providerQuotaToday(now), providerId!!, requests, tokens, approx)
            providerQuotaCache = com.ayar.agent.runtime.ProviderQuota.encode(today, fresh)
        }
    }

    var builtinPassword: String
        get() = prefs.getString("builtin_pw", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("builtin_pw", if (v.isEmpty()) null else encrypt(v)).apply()
    var builtinPort: Int
        get() = prefs.getInt("builtin_port", DEFAULT_PORT)
        set(v) = prefs.edit().putInt("builtin_port", v).apply()
    /** Project folder used for new chats in built-in mode (kept apart from the external server's folder). */
    var builtinDirectory: String
        get() = prefs.getString("builtin_dir", "/root/projects") ?: "/root/projects"
        set(v) = prefs.edit().putString("builtin_dir", v).apply()
    /**
     * «تأیید خودکار دستورها»: OpenCode config allows bash/edit/external_directory without asking (built-in only);
     * `webfetch` follows this switch too; only `websearch` is always allowed.
     * Security fix (#37): OFF by default on a fresh install, and an existing install that never made an
     * explicit choice reads as off until the one-time choice dialog is answered ([AutoApproveChoiceUi]);
     * only an explicit user choice (that dialog, Settings, or the composer) can turn it on.
     */
    var autoApprove: Boolean
        get() = SecurityDefaults.effectiveAutoApprove(autoApproveStored, autoApproveChoiceDone)
        set(v) = prefs.edit().putBoolean("auto_approve", v).putBoolean("auto_approve_choice_done", true).apply()
    /** The raw stored value, or null when the user never touched the switch (the old default was on). */
    val autoApproveStored: Boolean?
        get() = if (prefs.contains("auto_approve")) prefs.getBoolean("auto_approve", false) else null
    /** The one-time explicit choice after the #37 update was answered (or never needed). */
    var autoApproveChoiceDone: Boolean
        get() = prefs.getBoolean("auto_approve_choice_done", false)
        set(v) = prefs.edit().putBoolean("auto_approve_choice_done", v).apply()
    /**
     * #37: the WHOLE phone storage (/sdcard, /storage/emulated/0) inside the guest Linux is its own
     * opt-in, separate from the shared Download/Armanx folder. Off by default; also needs Android's
     * "All files access" before anything is bound.
     */
    var phoneStorageInLinux: Boolean
        get() = prefs.getBoolean("phone_storage_linux", false)
        set(v) = prefs.edit().putBoolean("phone_storage_linux", v).apply()
    var wakeLock: Boolean
        get() = prefs.getBoolean("wake_lock", false)
        set(v) = prefs.edit().putBoolean("wake_lock", v).apply()
    /** Start the built-in server when the app opens. */
    var autoStartServer: Boolean
        get() = prefs.getBoolean("auto_start_server", true)
        set(v) = prefs.edit().putBoolean("auto_start_server", v).apply()
    var link2symlink: Boolean
        get() = prefs.getBoolean("l2s", true)
        set(v) = prefs.edit().putBoolean("l2s", v).apply()
    /** 2.3.1: on by default (Download/Armanx); still needs Android's "All files" access to be mounted. */
    var sharedFolder: Boolean
        get() = prefs.getBoolean("shared_folder", true)
        set(v) = prefs.edit().putBoolean("shared_folder", v).apply()
    /** 2.3.1: custom shared-folder path from «پیشرفته» (blank = /sdcard/Download/Armanx). */
    var sharedRoot: String
        get() = prefs.getString("shared_root", "") ?: ""
        set(v) = prefs.edit().putString("shared_root", v.trim()).apply()
    /** 2.3.1: old /sdcard/Armanx|Ayar contents moved (or nothing to move). */
    var storageMigrated: Boolean
        get() = prefs.getBoolean("storage_migrated_231", false)
        set(v) = prefs.edit().putBoolean("storage_migrated_231", v).apply()
    /** 2.3.1: one-time notice about the new folder; [storageReport] holds a migration summary still to show. */
    var storageNoticeShown: Boolean
        get() = prefs.getBoolean("storage_notice_231", false)
        set(v) = prefs.edit().putBoolean("storage_notice_231", v).apply()
    var storageReport: String
        get() = prefs.getString("storage_report_231", "") ?: ""
        set(v) = prefs.edit().putString("storage_report_231", v).apply()
    /** Mirrors (blank = defaults): rootfs base URL or file URL, npm registry, Ubuntu apt mirror, HTTP proxy host:port. */
    var rootfsMirror: String
        get() = prefs.getString("m_rootfs", "") ?: ""
        set(v) = prefs.edit().putString("m_rootfs", v.trim()).apply()
    var npmRegistry: String
        get() = prefs.getString("m_npm", "") ?: ""
        set(v) = prefs.edit().putString("m_npm", v.trim()).apply()
    var aptMirror: String
        get() = prefs.getString("m_apt", "") ?: ""
        set(v) = prefs.edit().putString("m_apt", v.trim()).apply()
    var httpProxy: String
        get() = prefs.getString("proxy", "") ?: ""
        set(v) = prefs.edit().putString("proxy", v.trim()).apply()
    // ---- 2.1: APK toolchain mirrors (blank = official source); every file stays SHA-256-pinned ----
    var sdkMirror: String
        get() = prefs.getString("m_sdk", "") ?: ""
        set(v) = prefs.edit().putString("m_sdk", v.trim()).apply()
    var gradleMirror: String
        get() = prefs.getString("m_gradle", "") ?: ""
        set(v) = prefs.edit().putString("m_gradle", v.trim()).apply()
    var githubMirror: String
        get() = prefs.getString("m_github", "") ?: ""
        set(v) = prefs.edit().putString("m_github", v.trim()).apply()
    /** "" = none, "aliyun", or a repository URL used for Google Maven + Maven Central + plugin portal. */
    var mavenMirror: String
        get() = prefs.getString("m_maven", "") ?: ""
        set(v) = prefs.edit().putString("m_maven", v.trim()).apply()
    /** APK paths already announced with a notification (so each build is announced once). */
    var announcedApks: Set<String>
        get() = prefs.getStringSet("apks_seen", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("apks_seen", HashSet(v.toList().takeLast(200))).apply()
    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(v) = prefs.edit().putBoolean("onboarded", v).apply()
    /** 5.10 setup guide: optional steps the user put off with «بعداً» (guide step keys, see SetupGuide).
     *  Kept apart from [onboardingDone] so a returning user is never sent back into the wizard. */
    var guideSkipped: Set<String>
        get() = prefs.getStringSet("guide_skipped", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("guide_skipped", HashSet(v)).apply()
    /** 5.15 share-to-Nova before setup finished: the composer draft ({{pending:<name>}} file markers), its mode and
     *  whether it should open a new chat. Delivered to the chat once setup is done; files wait in filesDir/share-pending. */
    var pendingShareDraft: String?
        get() = prefs.getString("pending_share_draft", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("pending_share_draft", v).apply()
    var pendingShareOffline: Boolean
        get() = prefs.getBoolean("pending_share_offline", false)
        set(v) = prefs.edit().putBoolean("pending_share_offline", v).apply()
    var pendingShareNewChat: Boolean
        get() = prefs.getBoolean("pending_share_new", true)
        set(v) = prefs.edit().putBoolean("pending_share_new", v).apply()
    var terminalHistory: List<String>
        get() = prefs.getString("term_hist", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) = prefs.edit().putString("term_hist", v.takeLast(50).joinToString("\n")).apply()

    // ---- 2.2: offline model (llama.cpp on the phone) ----
    /** Chosen catalog model (see LocalLlm.MODELS); nothing saved = the catalog default. */
    var offlineModel: String
        get() = prefs.getString("llm_model", null) ?: com.ayar.agent.runtime.LocalLlm.DEFAULT_MODEL.id
        set(v) = prefs.edit().putString("llm_model", v).apply()
    /** 2.8: the saved choice only (null = never chosen), for the update-safe selection in LocalLlm.resolveSelected. */
    val offlineModelSaved: String? get() = prefs.getString("llm_model", null)
    /** 2.8: thinking mode in the offline chat (models that have one; off = short answers, faster). */
    /** 2.9: shared memory: use it in the offline chat (profile + relevant memories in the prompt). */
    var memoryUse: Boolean
        get() = prefs.getBoolean("mem_use", true)
        set(v) = prefs.edit().putBoolean("mem_use", v).apply()
    /** 2.9: shared memory: save chat summaries and new facts automatically (off = only what the user adds). */
    var memoryAuto: Boolean
        get() = prefs.getBoolean("mem_auto", true)
        set(v) = prefs.edit().putBoolean("mem_auto", v).apply()
    /** 5.24 «جست‌وجوی فایل‌های من»: off by default; only folders the user picks are indexed, on the phone. */
    var fileSearch: Boolean
        get() = prefs.getBoolean("file_search", false)
        set(v) = prefs.edit().putBoolean("file_search", v).apply()
    /** 5.24: the SAF tree URIs the user explicitly allowed for file search (one per line). */
    var fileSearchFolders: List<String>
        get() = (prefs.getString("file_search_folders", "") ?: "").lines().filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("file_search_folders", v.distinct().joinToString("\n")).apply()
    /** 4.0: the main chat's mode (online OpenCode / offline on-phone model), switched only by the user. */
    var chatMode: com.ayar.agent.chat.ChatMode
        get() = com.ayar.agent.chat.ChatMode.of(prefs.getString("chat_mode", null))
        set(v) = prefs.edit().putString("chat_mode", v.key).apply()
    /** 4.0: the one ongoing online thread (an OpenCode session) and the folder it lives in. */
    var mainSessionId: String?
        get() = prefs.getString("main_session", null)
        set(v) = prefs.edit().putString("main_session", v).apply()
    var mainSessionDir: String
        get() = prefs.getString("main_session_dir", "") ?: ""
        set(v) = prefs.edit().putString("main_session_dir", v).apply()
    /** 4.0: the one ongoing offline thread (an offline chat id). */
    var mainOfflineChatId: String?
        get() = prefs.getString("main_offline_chat", null)
        set(v) = prefs.edit().putString("main_offline_chat", v).apply()

    // 4.1: one continuous chat per project (online session / offline chat id), keyed by the project folder
    fun projectSession(dir: String): String? = prefs.getString("proj_s:" + dir.trimEnd('/'), null)
    fun setProjectSession(dir: String, id: String?) = prefs.edit().putString("proj_s:" + dir.trimEnd('/'), id).apply()
    fun projectOfflineChat(dir: String): String? = prefs.getString("proj_o:" + dir.trimEnd('/'), null)
    fun setProjectOfflineChat(dir: String, id: String?) = prefs.edit().putString("proj_o:" + dir.trimEnd('/'), id).apply()

    /** 4.1: weekly OpenCode update check (quiet; applied by itself only while the agent is idle). */
    var openCodeAutoUpdate: Boolean
        get() = prefs.getBoolean("oc_auto_update", true)
        set(v) = prefs.edit().putBoolean("oc_auto_update", v).apply()
    var lastOpenCodeCheck: Long
        get() = prefs.getLong("oc_last_check", 0L)
        set(v) = prefs.edit().putLong("oc_last_check", v).apply()
    /** 3.0 «حالت عامل» in the offline chat. */
    var agentMode: Boolean
        get() = prefs.getBoolean("agent_mode", false)
        set(v) = prefs.edit().putBoolean("agent_mode", v).apply()
    /** 3.0: approvals: always / sensitive (default) / auto. */
    var agentApproval: String
        get() = prefs.getString("agent_approval", "sensitive") ?: "sensitive"
        set(v) = prefs.edit().putString("agent_approval", v).apply()
    var agentMaxSteps: Int
        get() = prefs.getInt("agent_steps", 15)
        set(v) = prefs.edit().putInt("agent_steps", v).apply()
    /** 3.0: seconds one model step may take. */
    var agentStepTimeout: Int
        get() = prefs.getInt("agent_step_to", 240)
        set(v) = prefs.edit().putInt("agent_step_to", v).apply()
    /** 3.0: the agent may fetch web pages (only when the phone is online). Off by default. */
    var agentNetwork: Boolean
        get() = prefs.getBoolean("agent_net", false)
        set(v) = prefs.edit().putBoolean("agent_net", v).apply()
    var offlineThinking: Boolean
        get() = prefs.getBoolean("llm_think", false)
        set(v) = prefs.edit().putBoolean("llm_think", v).apply()
    /** 2.8: picture detail (image tokens per picture); 0 = the model's default. */
    var offlineImageTokens: Int
        get() = prefs.getInt("llm_img_tok", 0)
        set(v) = prefs.edit().putInt("llm_img_tok", v).apply()
    /** 2.8: the one-time «Qwen3.5 4B» suggestion on the offline-model screen was closed. */
    var llmUpgradeHintDone: Boolean
        get() = prefs.getBoolean("llm_up_hint", false)
        set(v) = prefs.edit().putBoolean("llm_up_hint", v).apply()
    /** 2.8: the «delete the old model to free space» hint was closed. */
    var llmDeleteOldHintDone: Boolean
        get() = prefs.getBoolean("llm_del_hint", false)
        set(v) = prefs.edit().putBoolean("llm_del_hint", v).apply()
    /** CPU threads; 4 = the performance cores of a Dimensity 8300. */
    var offlineThreads: Int
        get() = prefs.getInt("llm_threads", com.ayar.agent.runtime.LocalLlm.DEFAULT_THREADS)
        set(v) = prefs.edit().putInt("llm_threads", v).apply()
    var offlineContext: Int
        get() = prefs.getInt("llm_ctx", com.ayar.agent.runtime.LocalLlm.DEFAULT_CTX)
        set(v) = prefs.edit().putInt("llm_ctx", v).apply()
    /** Stop the model after this many idle minutes (0 = never). */
    var offlineIdleMinutes: Int
        get() = prefs.getInt("llm_idle", com.ayar.agent.runtime.LocalLlm.DEFAULT_IDLE_MIN)
        set(v) = prefs.edit().putInt("llm_idle", v).apply()
    var offlinePort: Int
        get() = prefs.getInt("llm_port", com.ayar.agent.runtime.LocalLlm.DEFAULT_PORT)
        set(v) = prefs.edit().putInt("llm_port", v).apply()
    /** When an online model fails with a quota or network error, resend the message to the offline model. */
    var offlineFallback: Boolean
        get() = prefs.getBoolean("llm_fallback", false)
        set(v) = prefs.edit().putBoolean("llm_fallback", v).apply()
    /** 4.3 «زنجیرهٔ مدل جایگزین»: a failed online turn is sent again to the next model (on by default). */
    var fallbackChain: Boolean
        get() = prefs.getBoolean("fb_chain", true)
        set(v) = prefs.edit().putBoolean("fb_chain", v).apply()
    /** 4.3: the chain's order, e.g. "zen,openrouter,tars,offline" ([com.ayar.agent.chat.ModelFallback.parseOrder]). */
    var fallbackOrder: String
        get() = prefs.getString("fb_order", "") ?: ""
        set(v) = prefs.edit().putString("fb_order", v).apply()
    /** 4.3 «حالت خصوصی»: online models kept out of personal folders, deletions always ask (off by default). */
    /** 4.5 voice conversation: listen again by itself after the answer is spoken (on by default). */
    var voiceAutoListen: Boolean
        get() = prefs.getBoolean("voice_auto_listen", true)
        set(v) = prefs.edit().putBoolean("voice_auto_listen", v).apply()
    /** 4.5: quiet time that ends what the user said (ms). */
    var voiceSilenceMs: Int
        get() = prefs.getInt("voice_silence_ms", 1200)
        set(v) = prefs.edit().putInt("voice_silence_ms", v).apply()
    /** 4.5: speaking speed (0.85 / 1.0 / 1.2). */
    var voiceSpeed: Float
        get() = prefs.getFloat("voice_speed", 1.0f)
        set(v) = prefs.edit().putFloat("voice_speed", v).apply()
    /** 4.5: "auto" (piper when installed) or "phone" (Android's text-to-speech). */
    var voiceTts: String
        get() = prefs.getString("voice_tts", "auto") ?: "auto"
        set(v) = prefs.edit().putString("voice_tts", v).apply()
    /** 4.5: the microphone explanation was shown once before Android's own permission question. */
    var voiceMicExplained: Boolean
        get() = prefs.getBoolean("voice_mic_explained", false)
        set(v) = prefs.edit().putBoolean("voice_mic_explained", v).apply()
    /** 4.6: at most this many automatic job runs a day (all jobs together). */
    var jobsDailyCap: Int
        get() = prefs.getInt("jobs_daily_cap", com.ayar.agent.auto.JobCaps.DEFAULT_DAILY_CAP)
        set(v) = prefs.edit().putInt("jobs_daily_cap", v).apply()
    /**
     * 4.3 «حالت خصوصی». #37: with "All files access" granted it defaults ON until the user explicitly
     * turns it off (the stored value always wins); without that access it defaults off.
     */
    var privateMode: Boolean
        get() = SecurityDefaults.privateModeDefault(
            if (prefs.contains("private_mode")) prefs.getBoolean("private_mode", false) else null,
            Build.VERSION.SDK_INT >= 30 && runCatching { Environment.isExternalStorageManager() }.getOrDefault(false))
        set(v) = prefs.edit().putBoolean("private_mode", v).apply()
    /** 4.4: Nova tools (wiki, memory, OCR, speech) offered to the online model through MCP (on by default). */
    var armanxTools: Boolean
        get() = prefs.getBoolean("armanx_tools", true)
        set(v) = prefs.edit().putBoolean("armanx_tools", v).apply()
    /** Use the short-prompt agent with the offline model (≈2 700 instead of ≈7 200 prompt tokens). */
    var offlineShortPrompt: Boolean
        get() = prefs.getBoolean("llm_short", true)
        set(v) = prefs.edit().putBoolean("llm_short", v).apply()
    /** Hugging Face mirror ("" = huggingface.co), e.g. https://hf-mirror.com/ */
    var hfMirror: String
        get() = prefs.getString("m_hf", "") ?: ""
        set(v) = prefs.edit().putString("m_hf", v.trim()).apply()
    /** Generated once; the local model server only answers requests that carry it. Keystore-encrypted. */
    var offlineApiKey: String
        get() = prefs.getString("llm_key", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("llm_key", if (v.isEmpty()) null else encrypt(v)).apply()

    fun ensureOfflineApiKey(): String = offlineApiKey.ifEmpty {
        com.ayar.agent.runtime.Passwords.random().also { offlineApiKey = it }
    }

    // ---- 5.25 «سرور راه دور»: an OpenCode server on a remote Linux box over https. Off by default;
    // the built-in Linux stays the default and the fallback. The password is Keystore-encrypted like
    // the other keys and is never logged. Works on armeabi-v7a phones too (no built-in Linux needed). ----
    var remoteEnabled: Boolean
        get() = prefs.getBoolean("remote_on", false)
        set(v) = prefs.edit().putBoolean("remote_on", v).apply()
    var remoteUrl: String
        get() = prefs.getString("remote_url", "") ?: ""
        set(v) = prefs.edit().putString("remote_url", v.trim()).apply()
    var remotePassword: String
        get() = prefs.getString("remote_pw", null)?.let { decrypt(it) } ?: ""
        set(v) = prefs.edit().putString("remote_pw", if (v.isEmpty()) null else encrypt(v)).apply()
    /** The remote connection when it is on and the URL is a clean https URL, else null. */
    fun remoteConnection(): ConnectionConfig? =
        if (remoteEnabled) com.ayar.agent.runtime.RemoteServer.connection(remoteUrl, remotePassword) else null

    /** Something to connect to: the remote server when on, a saved external server, or the built-in one. */
    val canConnect: Boolean get() = remoteConnection() != null ||
        if (mode == ServerMode.BUILTIN) onboardingDone else configured

    /** Generates the built-in password on first use. */
    fun ensureBuiltinPassword(): String = builtinPassword.ifEmpty {
        com.ayar.agent.runtime.Passwords.random().also { builtinPassword = it }
    }

    fun connection(): ConnectionConfig =
        remoteConnection()
            ?: if (mode == ServerMode.BUILTIN) builtinConnection()
            else ConnectionConfig(host, port, password, username, directory.ifBlank { null })

    fun builtinConnection(directory: String? = builtinDirectory): ConnectionConfig =
        ConnectionConfig("127.0.0.1", builtinPort, ensureBuiltinPassword(), "opencode", directory?.ifBlank { null })

    /** The folder new chats use in the current mode. */
    var activeDirectory: String
        get() = if (remoteConnection() != null) com.ayar.agent.runtime.RemoteServer.DEFAULT_DIRECTORY
            else if (mode == ServerMode.BUILTIN) builtinDirectory else directory
        set(v) { if (mode == ServerMode.BUILTIN) builtinDirectory = v else directory = v }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = try {
        val (iv, ct) = stored.split(':', limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (_: Exception) {
        null // key lost (e.g. backup restored on another device): user re-enters the password
    }

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 4096
        private const val ALIAS = "ayar_server_secret"
        /** 5.16: one lock for the quota counter, whichever Settings instance records a use. */
        private val QUOTA_LOCK = Any()
    }
}

enum class ServerMode(val key: String) {
    BUILTIN("builtin"), EXTERNAL("external");

    companion object {
        /** No choice saved yet: 1.x users who already connected keep their external server. */
        fun from(v: String?, configured: Boolean): ServerMode =
            entries.firstOrNull { it.key == v } ?: if (configured) EXTERNAL else BUILTIN
    }
}
