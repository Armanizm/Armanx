package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_VIOLET
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_PINK
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_AMBER
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_SLATE
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_TEAL
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_CYAN
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_INDIGO
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_ROSE
import com.ayar.agent.ui.ToolsActivity.Companion.TILE_FILES

/**
 * 2.2 «ابزارها»: the one place for everything beyond chatting, so the main menu only holds «ابزارها» and «تنظیمات».
 * 2.3: the same tools as a colourful two-column card grid (gradient icon, name, one line), same order and same
 * conditions as 2.2.
 * 2.4: «فایل‌ها» (file manager) right after «ترمینال» (built-in Linux mode, like the terminal).
 * 2.5: «پروژهٔ جدید» (project templates) right after «فایل‌ها», built-in Linux mode only.
 * 2.8: «جعبه‌ابزار عامل» (Agent Toolkit) after «ساخت APK», built-in Linux mode only.
 */
class ToolsActivity : BaseActivity() {
    private lateinit var grid: GridLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.tools_title)
        val root = vertical(this, 12)
        root.addView(hint(getString(R.string.tools_intro)).apply { setPadding(dp(6), dp(4), dp(6), dp(6)) }, matchWrap())
        grid = GridLayout(this).apply { columnCount = 2; useDefaultMargins = false }
        root.addView(grid, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        ToolsGrid.fill(this, grid) // 4.0: the same grid is the main screen's «ابزارها» tab
    }

    companion object {
        // decorative tile gradients (white glyph only; the tile text sits on the plain surface)
        val TILE_VIOLET = intArrayOf(0xFF6366F1.toInt(), 0xFF8B5CF6.toInt())
        val TILE_PINK = intArrayOf(0xFFA855F7.toInt(), 0xFFEC4899.toInt())
        val TILE_AMBER = intArrayOf(0xFFF59E0B.toInt(), 0xFFF97316.toInt())
        val TILE_SLATE = intArrayOf(0xFF334155.toInt(), 0xFF4F46E5.toInt())
        val TILE_TEAL = intArrayOf(0xFF14B8A6.toInt(), 0xFF0EA5E9.toInt())
        val TILE_CYAN = intArrayOf(0xFF06B6D4.toInt(), 0xFF3B82F6.toInt())
        val TILE_INDIGO = intArrayOf(0xFF4F46E5.toInt(), 0xFF0E7490.toInt())
        val TILE_ROSE = intArrayOf(0xFFF43F5E.toInt(), 0xFFA855F7.toInt())
        // 2.4 «فایل‌ها»: warm folder gradient, white glyph ≥ 3:1 on both stops (decorative icon)
        val TILE_FILES = intArrayOf(0xFFEA580C.toInt(), 0xFFDB2777.toInt())
    }
}

/** 4.0: the «ابزارها» grid, shared by [ToolsActivity] and the main screen's «ابزارها» tab ([MainTabs]). */
object ToolsGrid {
    /** Fills [grid] with the tool tiles (same order and conditions as before); call again to refresh their marks. */
    fun fill(a: android.app.Activity, grid: GridLayout): Unit = with(a) {
        grid.removeAllViews()
        val hub = App.hub
        val builtin = hub.settings.mode == ServerMode.BUILTIN
        val llm = App.server.llm
        var i = 0
        fun tile(title: Int, sub: Int, glyph: Int, colors: IntArray, trailing: CharSequence?, cls: Class<*>) {
            val c = tileView(a, getString(title), getString(sub), glyph, colors, trailing) { startActivity(Intent(a, cls)) }
            grid.addView(c, GridLayout.LayoutParams(GridLayout.spec(i / 2), GridLayout.spec(i % 2, 1f)).apply {
                width = 0; height = GridLayout.LayoutParams.WRAP_CONTENT
                setMargins(dp(6), dp(6), dp(6), dp(6))
                setGravity(Gravity.FILL)
            })
            i++
        }
        tile(R.string.llm_title, R.string.tools_llm_sub, R.drawable.ic_t_model, TILE_VIOLET, when {
            llm.isRunning -> getString(R.string.llm_mark_on)
            llm.anyReady() -> "✓"
            else -> null
        }, OfflineModelActivity::class.java)
        if (llm.anyReady()) tile(R.string.llm_chat_title, R.string.llm_on_phone, R.drawable.ic_t_chat, TILE_PINK, null, OfflineChatActivity::class.java)
        tile(R.string.auto_title, R.string.tools_auto_sub, R.drawable.ic_t_schedule, TILE_AMBER, null, AutomationActivity::class.java)
        // 2.7: the file manager also browses the whole phone storage, so it is there without the built-in Linux too
        tile(R.string.files_title, R.string.tools_files_sub, R.drawable.ic_t_files, TILE_FILES, null, FilesActivity::class.java)
        if (builtin) {
            tile(R.string.term_title, R.string.tools_term_sub, R.drawable.ic_t_terminal, TILE_SLATE,
                com.ayar.agent.term.TermManager.liveCount().takeIf { it > 0 }?.let { getString(R.string.term_tabs_mark, it) }, TerminalActivity::class.java)
            tile(R.string.my_projects, R.string.tools_myproj_sub, R.drawable.ic_t_files, TILE_CYAN, null, ProjectsActivity::class.java) // 2.6.1
            tile(R.string.proj_new, R.string.tools_newproj_sub, R.drawable.ic_t_newproj, TILE_PINK, null, NewProjectActivity::class.java) // 2.5
            // 3.9 «یادگیری»: straight to a new SenPai Academy course
            grid.addView(tileView(a, getString(R.string.tools_learn), getString(R.string.tools_learn_sub), R.drawable.ic_t_notes, TILE_AMBER, null) {
                startActivity(Intent(a, NewProjectActivity::class.java).putExtra(NewProjectActivity.EXTRA_TEMPLATE, com.ayar.agent.runtime.ProjectTemplate.ACADEMY.id))
            }, GridLayout.LayoutParams(GridLayout.spec(i / 2), GridLayout.spec(i % 2, 1f)).apply {
                width = 0; height = GridLayout.LayoutParams.WRAP_CONTENT
                setMargins(dp(6), dp(6), dp(6), dp(6)); setGravity(Gravity.FILL)
            }); i++
            tile(R.string.tc_open, R.string.tools_tc_sub, R.drawable.ic_t_build, TILE_TEAL, if (App.server.toolchain.installed) "✓" else null, ToolchainActivity::class.java)
            tile(R.string.apk_title, R.string.tools_apk_sub, R.drawable.ic_t_apk, TILE_CYAN, null, ApkActivity::class.java)
            // 2.8 «جعبه‌ابزار عامل»: OCR, speech, Persian voice, offline Wikipedia, document tools for the agent
            tile(R.string.tk_title, R.string.tools_tk_sub, R.drawable.ic_t_build, TILE_VIOLET,
                App.server.toolkit.installedItems().size.takeIf { it > 0 }?.let { "$it/${com.ayar.agent.runtime.Toolkit.ITEMS.size}" }, ToolkitActivity::class.java)
            // 2.9 «حافظه»: the shared memory every model uses
            if (App.server.toolkit.memoryReady()) tile(R.string.mem_title, R.string.tools_mem_sub, R.drawable.ic_t_chat, TILE_PINK, null, MemoryActivity::class.java)
        }
        tile(R.string.srv_title, R.string.tools_linux_sub, R.drawable.ic_t_linux, TILE_INDIGO,
            if (builtin && App.server.isRunning) getString(R.string.llm_mark_on) else null, RuntimeActivity::class.java)
        if (!builtin) tile(R.string.settings, R.string.tools_connect_sub, R.drawable.ic_t_connect, TILE_ROSE, null, ConnectActivity::class.java)
    }

    private fun tileView(a: android.app.Activity, title: String, sub: String, glyph: Int, colors: IntArray, trailing: CharSequence?, onClick: () -> Unit): View = with(a) {
        val c = vertical(this).apply {
            setPadding(dp(14), dp(14), dp(14), dp(16))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), rounded(color(R.color.bubble_agent), 24, color(R.color.bubble_agent_border)), null) /* 3.1 frosted */
            glow(R.color.grad_mid, 2)
            minimumHeight = dp(150)
            isClickable = true; isFocusable = true
            contentDescription = listOfNotNull(title, trailing, sub).joinToString(getString(R.string.list_sep))
            setOnClickListener { onClick() }
            if (Motion.enabled()) setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                }
                false
            }
        }
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
        head.addView(glyphBadge(glyph, colors), LinearLayout.LayoutParams(dp(46), dp(46)))
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (trailing != null) head.addView(textView(trailing, 12.5f, R.color.accent, bold = true).apply {
            background = rounded(color(R.color.user_bubble), 12)
            setPadding(dp(9), dp(3), dp(9), dp(3))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, wrapWrap())
        c.addView(head, matchWrap())
        c.addView(textView(title, 15.5f, bold = true).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            matchWrap().apply { topMargin = dp(12) })
        c.addView(hint(sub).apply { maxLines = 3; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            matchWrap().apply { topMargin = dp(3) })
        c
    }
}
