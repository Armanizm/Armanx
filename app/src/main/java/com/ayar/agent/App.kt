package com.ayar.agent

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import com.ayar.agent.data.ThemeMode
import java.util.Locale

open class App : Application() { // open only so the screenshot renders can set a native lib dir (Robolectric has none)
    lateinit var hub: AgentHub
        private set
    lateinit var server: com.ayar.agent.runtime.ServerController
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 3.0.1: crash reports (local only; copied/shared by the user from «گزارش خطاها»)
        com.ayar.agent.crash.CrashReporter.install(this)
        hub = AgentHub(this)
        server = com.ayar.agent.runtime.ServerController(this, hub.settings)
        com.ayar.agent.data.LangSync.onStart(this, hub.settings) // 3.5.1: keep the in-app language and Android 13+ per-app language in step
        // 2.0: once the built-in server answers, connect the chat to it
        server.addListener { st ->
            if (st == com.ayar.agent.runtime.ServerStatus.RUNNING && hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN) hub.retryNow()
        }
        com.ayar.agent.auto.AutoScheduler.rescheduleAll(this)
        // 3.2: goals a killed process left running resume from their checkpoint; plans are made again
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { com.ayar.agent.goals.GoalEngine.recover(this, "app start"); com.ayar.agent.goals.GoalEngine.kick(this) } }, 2500)
        // 3.4 «مهارت‌ها»: starter skills once, and the Linux copy + armanx-skill command (off the main thread)
        Thread({ runCatching { com.ayar.agent.skills.Skills.store(this).syncAll() } }, "skills-sync").apply { isDaemon = true; start() }
        Thread({ runCatching { server.toolkit.refreshMemScript() } }, "mem-script-refresh").apply { isDaemon = true; start() } // 3.5
        Notifier.createChannels(localized(this))
        // 3.3 «توانایی‌های گوشی»: log redaction switch, notification channels, the online bridge (only when allowed)
        com.ayar.agent.phone.PersonalRedactor.enabled = com.ayar.agent.phone.PhoneSettings(this).redactLogs
        runCatching { com.ayar.agent.phone.PhoneNotes.channels(this) }
        if (com.ayar.agent.phone.PhoneSettings(this).allowOnline) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { com.ayar.agent.phone.PhoneBridge.sync(this) } }, 3000)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: Activity) { started++; foreground = started > 0 }
            override fun onActivityStopped(a: Activity) { started--; foreground = started > 0 }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    /** 3.0.1: memory pressure is a breadcrumb in crash reports (llama-server + embeddings + the app can exhaust RAM). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) com.ayar.agent.crash.CrashReporter.event("onTrimMemory level $level" + if (com.ayar.agent.agent.AgentRunner.active) " (agent running)" else "")
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        @Suppress("DEPRECATION") super.onLowMemory()
        com.ayar.agent.crash.CrashReporter.event("onLowMemory")
    }

    companion object {
        lateinit var instance: App
            private set
        @Volatile var foreground = false
            private set

        val hub: AgentHub get() = instance.hub
        val server: com.ayar.agent.runtime.ServerController get() = instance.server

        /** Context whose resources follow the in-app language choice (Persian by default). */
        fun localized(base: Context): Context {
            val lang = base.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("lang", "fa") ?: "fa"
            val locale = Locale(lang)
            Locale.setDefault(locale)
            val cfg = Configuration(base.resources.configuration)
            cfg.setLocale(locale)
            cfg.setLayoutDirection(locale)
            // in-app theme choice: force the night/notnight resource qualifiers (values-night holds the dark palette)
            val mode = ThemeMode.from(base.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("theme", null))
            val systemNight = (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            val night = if (mode.isNight(systemNight)) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            return base.createConfigurationContext(cfg)
        }
    }
}
