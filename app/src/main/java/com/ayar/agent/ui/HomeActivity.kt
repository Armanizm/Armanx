package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import com.ayar.agent.App

/**
 * The launcher entry (4.2: only a router). First run → the setup wizard; an external server not set up yet → the
 * connect screen; otherwise the main chat ([MainTabs.openMain]). The 3.5 «گفتگوها» list and «همهٔ گفتگوها» are gone:
 * past chats of every mode and folder are one list in the «پروژه‌ها» tab ([HistoryList]).
 */
class HomeActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val st = hub.settings
        val server = App.server
        when {
            st.mode == com.ayar.agent.data.ServerMode.BUILTIN && (!st.onboardingDone || !server.runtime.isInstalled) -> {
                startActivity(Intent(this, OnboardingActivity::class.java)); finish()
            }
            st.mode == com.ayar.agent.data.ServerMode.EXTERNAL && !st.configured -> {
                startActivity(Intent(this, ConnectActivity::class.java)); finish()
            }
            else -> MainTabs.openMain(this)
        }
    }
}
