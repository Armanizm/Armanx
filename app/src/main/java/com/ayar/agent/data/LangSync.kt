package com.ayar.agent.data

import android.content.Context
import android.os.Build

/**
 * 3.5.1: the in-app language choice («ظاهر › زبان», Persian / English) is the source of truth and is saved in the app's
 * preferences (it survives restarts and updates; it is never reset). On Android 13+ it is mirrored to the system's
 * per-app language (Settings › Apps › Armanx › Language, offered because of res/xml/locales_config.xml), and a change
 * made there is adopted the next time the app starts. Pure decision in [decide] (LangSyncTest).
 */
object LangSync {
    /** What to do given the saved choice and the system per-app language ("" = not set). */
    sealed class Action {
        object None : Action()
        data class PushToSystem(val lang: String) : Action()
        data class AdoptFromSystem(val lang: String) : Action()
    }

    /** [lastPushed] = what we last wrote to the system (so a different system value means the user changed it there). */
    fun decide(saved: String, system: String, lastPushed: String?): Action {
        val sys = system.substringBefore('-').substringBefore('_').lowercase()
        return when {
            sys == saved -> Action.None
            sys in setOf("fa", "en") && lastPushed != null && sys != lastPushed -> Action.AdoptFromSystem(sys)
            else -> Action.PushToSystem(saved)
        }
    }

    fun onStart(ctx: Context, settings: Settings) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val lm = ctx.getSystemService(android.app.LocaleManager::class.java) ?: return
            val prefs = ctx.getSharedPreferences("ayar", Context.MODE_PRIVATE)
            val sys = lm.applicationLocales.takeIf { !it.isEmpty }?.get(0)?.language.orEmpty()
            when (val a = decide(settings.language, sys, prefs.getString("lang_pushed", null))) {
                is Action.None -> Unit
                is Action.AdoptFromSystem -> { settings.language = a.lang; prefs.edit().putString("lang_pushed", a.lang).apply() }
                is Action.PushToSystem -> push(ctx, a.lang)
            }
        }
    }

    /** Mirrors a choice made in the app to the system per-app language (Android 13+). */
    fun push(ctx: Context, lang: String) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val lm = ctx.getSystemService(android.app.LocaleManager::class.java) ?: return
            ctx.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putString("lang_pushed", lang).apply()
            val want = android.os.LocaleList.forLanguageTags(lang)
            if (lm.applicationLocales != want) lm.applicationLocales = want
        }
    }
}
