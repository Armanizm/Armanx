package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.text.TextUtils
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.chat.AppLink
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.GuestSetup

/**
 * 4.1: the Android side of [AppLink]: `armanx://open/<screen>` / `armanx://do/<action>` links in an agent's answer
 * become chips under the answer (and the inline link itself is tappable). A tap opens the screen; an action asks first.
 */
object AppLinks {
    /** Opens [url]; false when it is not one of ours (or not valid). */
    fun open(ctx: Context, url: String): Boolean {
        val a = ctx.activity() ?: return false
        val t = AppLink.parse(url) ?: return false
        if (t.kind == "do") { action(a, t.name); return true }
        val builtin = App.hub.settings.mode == ServerMode.BUILTIN
        fun go(cls: Class<*>, f: Intent.() -> Unit = {}) = a.startActivity(Intent(a, cls).apply(f))
        when (t.name) {
            "project" -> {
                val dir = AppLink.safeProjectDir(t.params["dir"])
                    ?: t.params["name"]?.takeIf { GuestSetup.validProjectName(it) }?.let { GuestSetup.projectPath(it) }
                if (dir == null) { Toast.makeText(a, R.string.al_bad_link, Toast.LENGTH_SHORT).show(); return true }
                val exists = !builtin || runCatching { App.server.runtime.guest(dir).isDirectory }.getOrDefault(true)
                if (!exists) { Toast.makeText(a, a.getString(R.string.al_no_project, dir.substringAfterLast('/')), Toast.LENGTH_LONG).show(); return true }
                ProjectChat.open(a, dir)
            }
            "preview", "github-sync" -> {
                val dir = AppLink.safeProjectDir(t.params["dir"])
                if (dir == null) { Toast.makeText(a, R.string.al_bad_link, Toast.LENGTH_SHORT).show(); return true }
                go(if (t.name == "preview") PreviewActivity::class.java else GithubSyncActivity::class.java) {
                    putExtra(PreviewActivity.EXTRA_DIR, dir)
                }
            }
            "new-project" -> go(NewProjectActivity::class.java)
            "projects", "chat" -> MainTabs.openMain(a, if (t.name == "projects") com.ayar.agent.chat.TabNav.Tab.PROJECTS else com.ayar.agent.chat.TabNav.Tab.CHAT)
            "offline-model" -> go(OfflineModelActivity::class.java)
            "toolchain" -> go(ToolchainActivity::class.java)
            "apk" -> go(ApkActivity::class.java)
            "automation" -> go(AutomationActivity::class.java)
            "goals" -> go(GoalsActivity::class.java)
            "files" -> go(FilesActivity::class.java) {
                AppLink.safeProjectsPath(t.params["path"])?.let { putExtra(FilesActivity.EXTRA_ROOT, com.ayar.agent.files.FsRoot.LINUX); putExtra(FilesActivity.EXTRA_PATH, it) }
            }
            "terminal" -> go(TerminalActivity::class.java) {
                (AppLink.safeProjectDir(t.params["dir"]) ?: GuestSetup.PROJECTS.takeIf { t.params["dir"] == it })?.let { putExtra(TerminalActivity.EXTRA_CWD, it) }
            }
            "linux" -> go(RuntimeActivity::class.java)
            "toolkit" -> go(ToolkitActivity::class.java)
            "memory" -> go(MemoryActivity::class.java)
            "skills" -> go(SkillsActivity::class.java)
            "phone" -> go(PhoneAbilitiesActivity::class.java)
            // 4.2.1: the old tools screen is gone; its screens are on «Files & Linux»
            "tools" -> go(SettingsActivity::class.java) { putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_FILES) }
            "settings" -> go(SettingsActivity::class.java)
            "advanced" -> go(SettingsActivity::class.java) { putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_ADVANCED) }
            "models" -> go(SettingsActivity::class.java) { putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_MODELS) }
            else -> return false
        }
        return true
    }

    private fun action(a: Activity, name: String) {
        val builtin = App.hub.settings.mode == ServerMode.BUILTIN && runCatching { App.server.runtime.isInstalled }.getOrDefault(false)
        when (name) {
            "update-app" -> com.ayar.agent.update.AppUpdater.manualCheck(a)
            "update-opencode", "update-all" -> {
                if (!builtin) { Toast.makeText(a, R.string.al_needs_builtin, Toast.LENGTH_LONG).show(); return }
                val all = name == "update-all"
                AlertDialog.Builder(a).setTitle(if (all) R.string.al_update_all_title else R.string.al_update_oc_title)
                    .setMessage(if (all) R.string.al_update_all_msg else R.string.al_update_oc_msg)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.al_update_go) { _, _ ->
                        App.server.beginInstall(update = true)
                        if (all) a.startActivity(Intent(a, TerminalActivity::class.java)
                            .putExtra(TerminalActivity.EXTRA_CWD, "/root").putExtra(TerminalActivity.EXTRA_RUN, APT_UPGRADE))
                        else a.startActivity(Intent(a, RuntimeActivity::class.java))
                    }.show()
            }
        }
    }

    /** «همه رو آپدیت کن»: Linux packages (OpenCode itself updates through the app). */
    val APT_UPGRADE: String get() = "export DEBIAN_FRONTEND=noninteractive; ${GuestSetup.aptUpdate()} && apt-get upgrade -y && apt-get clean"

    private fun Context.activity(): Activity? {
        var c: Context? = this
        while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
        return null
    }

    /** Label for a chip whose link had none. */
    private fun label(ctx: Context, url: String): String {
        val t = AppLink.parse(url) ?: return url
        return when (t.name) {
            "project" -> ctx.getString(R.string.al_open_project, (t.params["dir"] ?: t.params["name"] ?: "").substringAfterLast('/'))
            "update-opencode" -> ctx.getString(R.string.al_update_oc_title)
            "update-all" -> ctx.getString(R.string.al_update_all_title)
            "update-app" -> ctx.getString(R.string.upd_check)
            "offline-model" -> ctx.getString(R.string.llm_title)
            "toolchain" -> ctx.getString(R.string.tc_open)
            "automation" -> ctx.getString(R.string.auto_title)
            "files" -> ctx.getString(R.string.files_title)
            "terminal" -> ctx.getString(R.string.term_title)
            "settings" -> ctx.getString(R.string.settings)
            else -> ctx.getString(R.string.al_open)
        }
    }

    /** A row of chips for the app links in [text]; null when there are none. */
    fun chipRow(ctx: Context, text: String): View? {
        val chips = AppLink.chips(text)
        if (chips.isEmpty()) return null
        val row = horizontal(ctx).apply { gravity = Gravity.CENTER_VERTICAL; tag = "app-links"; setPadding(0, ctx.dp(6), 0, ctx.dp(2)) }
        for (c in chips) {
            val text1 = c.label.ifBlank { label(ctx, c.url) }
            val chip = horizontal(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(14), ctx.dp(8))
                minimumHeight = ctx.dp(40)
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(ctx.color(R.color.accent_soft)),
                    ctx.rounded(ctx.color(R.color.user_bubble), Tok.PILL, ctx.color(R.color.accent)), null)
                isClickable = true; isFocusable = true
                contentDescription = text1
                addView(ctx.textView("↗ $text1", 13.5f, R.color.accent, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                setOnClickListener { open(ctx, c.url) }
            }
            row.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ctx.dp(8) })
        }
        return HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** The inline `[label](armanx://…)` link: opens in the app instead of asking Android (which knows no such scheme). */
    class Span(private val url: String, private val tint: Int) : ClickableSpan() {
        override fun onClick(widget: View) { open(widget.context, url) }
        override fun updateDrawState(ds: TextPaint) { ds.color = tint; ds.isUnderlineText = false; ds.isFakeBoldText = true }
    }
}
