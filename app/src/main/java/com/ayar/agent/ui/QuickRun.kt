package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.runtime.ProjectTemplate
import com.ayar.agent.runtime.ProjectTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * 2.5 «اجرای سریع» for template projects, on top of the existing terminal: a new tab in the project folder with the
 * template's command typed in (Android → `./build-apk.sh`, which builds the debug APK into Download/Armanx/APKs;
 * Python → `python3 main.py`; Web → `python3 -m http.server <free port>`, then the page opens in the browser once the
 * port answers). No previewer of its own.
 */
object QuickRun {
    /** proot shares the phone's network: a port free here is free inside Linux. Tries 8080… first (easy to remember). */
    fun freePort(): Int {
        for (p in 8080..8099) {
            try { ServerSocket().use { it.reuseAddress = false; it.bind(InetSocketAddress("127.0.0.1", p)) }; return p } catch (_: Exception) { /* port taken: try the next one */ }
        }
        return ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    fun start(a: Activity, guestDir: String, t: ProjectTemplate) {
        if (t.isAndroid && !App.server.toolchain.installed) {
            AlertDialog.Builder(a).setTitle(R.string.tpl_quick_run).setMessage(R.string.tpl_need_toolchain)
                .setPositiveButton(R.string.tc_open) { _, _ -> a.startActivity(Intent(a, ToolchainActivity::class.java)) }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        val web = t.family == ProjectTemplate.Family.WEB
        val port = if (web) freePort() else 0
        val cmd = ProjectTemplates.quickRunCommand(t, if (port == 0) 8080 else port) ?: return
        a.startActivity(Intent(a, TerminalActivity::class.java).putExtra(TerminalActivity.EXTRA_CWD, guestDir)
            .putExtra(TerminalActivity.EXTRA_RUN, cmd).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        if (web) openWhenUp(port)
    }

    /** Waits (up to 3 minutes: python3 may be installing first) for the server, then opens it in the browser. */
    private fun openWhenUp(port: Int) {
        val app = App.instance
        App.hub.scope.launch(Dispatchers.IO) {
            repeat(180) {
                val up = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess
                if (up) {
                    launch(Dispatchers.Main) {
                        try {
                            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:$port/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(app, app.getString(R.string.tpl_no_browser, "http://127.0.0.1:$port"), Toast.LENGTH_LONG).show()
                        }
                    }
                    return@launch
                }
                delay(1000)
            }
        }
    }
}
