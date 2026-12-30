package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.LinuxRuntime
import com.ayar.agent.term.ExtraKeys
import com.ayar.agent.term.TabRegistry
import com.ayar.agent.term.TermFont
import com.ayar.agent.term.TermManager
import com.ayar.agent.term.TermTheme
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.util.Properties

/**
 * 2.4 full terminal: real PTY shells (bash -l) inside the built-in Linux, drawn by Termux's VT100/xterm emulator and
 * view (colours, cursor, alternate screen: vim, nano, htop, less work), several tabs, 5 000 lines of scrollback,
 * long-press selection with copy/paste, pinch to zoom, an extra-keys row (ESC TAB CTRL ALT arrows | / - ~ …).
 * Tabs live in [TermManager] and keep running while the app is in the background (foreground service).
 *
 * Replaces the 2.0 one-command-at-a-time terminal.
 */
class TerminalActivity : BaseActivity(), TerminalSessionClient, TerminalViewClient {
    private var term: TerminalView? = null
    private lateinit var tabsRow: LinearLayout
    private lateinit var keysRow: LinearLayout
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private val mods = ExtraKeys.Modifiers()
    private val keyViews = HashMap<ExtraKeys.Key, TextView>()
    private var fontSize = TermFont.DEFAULT
    private var scale = 1f
    private val prefs get() = getSharedPreferences("ayar", Context.MODE_PRIVATE)

    private val current: TerminalSession? get() = TermManager.tabs.currentTab()?.item

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.term_title)
        val rt = App.server.runtime
        if (hub.settings.mode != ServerMode.BUILTIN || !rt.isInstalled) {
            val box = vertical(this, 16)
            box.addView(emptyState(R.drawable.ill_error, getString(R.string.term_not_installed), getString(R.string.term_need_linux)), matchWrap())
            setContentView(box)
            return
        }
        fontSize = TermFont.clamp(prefs.getInt(PREF_FONT, TermFont.DEFAULT))
        build()
        val asked = intent.getStringExtra(EXTRA_CWD)
        if (asked != null && savedInstanceState == null) openTab(asked, intent.getStringExtra(EXTRA_RUN))
        else if (TermManager.tabs.size == 0) openTab(defaultCwd())
        attachCurrent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_CWD)?.let { if (term != null) { openTab(it, intent.getStringExtra(EXTRA_RUN)); attachCurrent() } }
    }

    private fun defaultCwd() = hub.settings.builtinDirectory.ifBlank { GuestSetup.PROJECTS }

    private fun linuxPrefs() = hub.settings.let { LinuxRuntime.Prefs(it.link2symlink, it.sharedFolder, it.httpProxy.ifBlank { null }, phoneStorage = it.phoneStorageInLinux) }

    // ---------------------------------------------------------------- layout

    private fun build() {
        val night = Brand.isNight(this)
        val colors = TermTheme.colors(night)
        val bg = android.graphics.Color.parseColor(colors.getValue("background"))
        val root = vertical(this).apply { setBackgroundColor(color(R.color.bg)) }

        tabsRow = horizontal(this).apply { setPadding(dp(8), dp(6), dp(8), dp(6)) }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(tabsRow)
        }, matchWrap())

        val t = TerminalView(this, null).apply {
            setTerminalViewClient(this@TerminalActivity)
            setTextSize(dp(fontSize))
            setTypeface(Typeface.MONOSPACE)
            isFocusable = true; isFocusableInTouchMode = true
            keepScreenOn = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            textDirection = View.TEXT_DIRECTION_LTR
            setBackgroundColor(bg)
            contentDescription = getString(R.string.term_title)
        }
        term = t
        val frame = FrameLayout(this).apply { setBackgroundColor(bg); setPadding(dp(4), dp(2), dp(4), 0) }
        frame.addView(t, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        // shown when a tab's shell exited
        banner = horizontal(this).apply {
            setPadding(dp(14), dp(8), dp(8), dp(8)); visibility = View.GONE
            background = rounded(color(R.color.warn_bg), 0)
        }
        bannerText = textView("", 13.5f)
        banner.addView(bannerText, LinearLayout.LayoutParams(0, -2, 1f))
        banner.addView(smallButton(getString(R.string.term_restart)) { restartCurrent() })
        banner.addView(smallButton(getString(R.string.term_close_tab)) { current?.let { closeTab(it, ask = false) } })
        root.addView(banner, matchWrap())

        keysRow = horizontal(this).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        for (k in ExtraKeys.ROW) {
            val v = textView(k.label, if (k.label.length > 2) 12f else 16f, mono = true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(46); minHeight = dp(40)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                isClickable = true; isFocusable = false
                contentDescription = k.desc
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), rounded(color(R.color.surface), 10), null)
                setOnClickListener { onExtraKey(k) }
                if (ExtraKeys.isModifier(k)) setOnLongClickListener { mods.lock(k); paintModifiers(); true }
                else if (k in REPEATING) setOnTouchListener(Repeater { onExtraKey(k) })
            }
            keyViews[k] = v
            keysRow.addView(v, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(color(R.color.bg))
            addView(keysRow)
        }, matchWrap())
        setContentView(root)
        applyColors(colors)
    }

    /** The app theme decides the palette (all tabs share it). */
    private fun applyColors(colors: Map<String, String>) {
        val p = Properties()
        colors.forEach { (k, v) -> p[k] = v }
        TerminalColors.COLOR_SCHEME.updateWith(p)
        TermManager.tabs.all().forEach { it.item.emulator?.mColors?.reset() }
        term?.invalidate()
    }

    private fun renderTabs() {
        tabsRow.removeAllViews()
        val fa = resources.configuration.locales[0].language == "fa"
        val all = TermManager.tabs.all()
        all.forEachIndexed { i, tab ->
            val s = tab.item
            val label = TermManager.tabs.label(tab, s.title, fa) + if (TermManager.isFinished(s)) " ✕" else ""
            val c = chip(label) { TermManager.tabs.select(i); attachCurrent() }
            c.layoutDirection = View.LAYOUT_DIRECTION_LTR
            c.textDirection = View.TEXT_DIRECTION_LTR
            styleChip(c, i == TermManager.tabs.current)
            c.setOnLongClickListener { tabMenu(s); true }
            tabsRow.addView(c, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        if (!TermManager.tabs.isFull) tabsRow.addView(chip("＋") { openTab(currentCwd() ?: defaultCwd()); attachCurrent() }.apply {
            contentDescription = getString(R.string.term_new_tab)
        })
    }

    private fun paintModifiers() {
        fun paint(k: ExtraKeys.Key, st: ExtraKeys.Modifiers.State) {
            val v = keyViews[k] ?: return
            when (st) {
                ExtraKeys.Modifiers.State.OFF -> { v.background = rounded(color(R.color.surface), 10); v.setTextColor(color(R.color.text)) }
                ExtraKeys.Modifiers.State.ONCE -> { v.background = rounded(color(R.color.accent_soft), 10); v.setTextColor(color(R.color.accent)) }
                ExtraKeys.Modifiers.State.LOCKED -> { v.background = gradient(10, gradientOrientation()); v.setTextColor(android.graphics.Color.WHITE) }
            }
        }
        paint(ExtraKeys.Key.CTRL, mods.ctrl)
        paint(ExtraKeys.Key.ALT, mods.alt)
    }

    // ---------------------------------------------------------------- tabs

    /** [run]: 2.5 «اجرای سریع» — a command typed into the new shell (as if the user typed it and pressed Enter). */
    private fun openTab(cwd: String, run: String? = null) {
        val s = try {
            TermManager.open(this, linuxPrefs(), cwd)
        } catch (e: Exception) {
            showError(e); null
        }
        if (s != null && !run.isNullOrBlank()) typeWhenStarted(s, run + "\r", 0)
        if (s == null && TermManager.tabs.isFull) android.widget.Toast.makeText(this, R.string.term_max_tabs, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** The shell starts once the view has a size; Termux drops input written before that, so wait for its pid (≤ 15 s). */
    private fun typeWhenStarted(s: TerminalSession, text: String, tries: Int) {
        if (s.pid > 0) { s.write(text); return }
        if (tries < 150 && !TermManager.isFinished(s)) window.decorView.postDelayed({ typeWhenStarted(s, text, tries + 1) }, 100)
    }

    private fun attachCurrent() {
        val t = term ?: return
        val s = current
        if (s == null) { renderTabs(); return }
        t.attachSession(s)
        s.emulator?.mColors?.reset()
        t.onScreenUpdated()
        t.requestFocus()
        renderTabs()
        updateBanner()
    }

    /** Folder the current tab started in (a new tab opens there too). */
    private fun currentCwd(): String? = current?.let { TermManager.startDir(it) }

    private fun updateBanner() {
        val s = current
        if (s != null && TermManager.isFinished(s)) {
            bannerText.text = getString(R.string.term_session_ended, s.exitStatus)
            banner.visibility = View.VISIBLE
        } else banner.visibility = View.GONE
    }

    private fun restartCurrent() {
        val s = current ?: return
        val cwd = TermManager.startDir(s) ?: defaultCwd()
        TermManager.close(this, s)
        openTab(cwd)
        attachCurrent()
    }

    private fun closeTab(s: TerminalSession, ask: Boolean) {
        if (ask && !TermManager.isFinished(s)) {
            AlertDialog.Builder(this).setTitle(R.string.term_close_tab).setMessage(R.string.term_close_confirm)
                .setPositiveButton(R.string.term_close_tab) { _, _ -> closeTab(s, ask = false) }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        TermManager.close(this, s)
        if (TermManager.tabs.size == 0) { finish(); return }
        attachCurrent()
    }

    private fun tabMenu(s: TerminalSession) {
        val items = arrayOf(getString(R.string.rename), getString(R.string.term_close_tab))
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> renameTab(s)
                1 -> closeTab(s, ask = true)
            }
        }.show()
    }

    private fun renameTab(s: TerminalSession) {
        val e = EditText(this).apply { setSingleLine(); setText(TermManager.tabs.all().firstOrNull { it.item === s }?.name ?: "") }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(e)
            .setPositiveButton(R.string.ok) { _, _ -> TermManager.tabs.rename(s, e.text.toString()); renderTabs() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun chooseFolder() {
        val dirs = listOf("/root", GuestSetup.PROJECTS) + (App.server.runtime.guest(GuestSetup.PROJECTS).listFiles()
            ?.filter { it.isDirectory }?.map { GuestSetup.PROJECTS + "/" + it.name }?.sorted() ?: emptyList())
        AlertDialog.Builder(this).setTitle(R.string.term_open_in)
            .setItems(dirs.toTypedArray()) { _, i -> openTab(dirs[i]); attachCurrent() }
            .show()
    }

    // ---------------------------------------------------------------- keys

    private fun onExtraKey(k: ExtraKeys.Key) {
        val s = current ?: return
        term?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (ExtraKeys.isModifier(k)) { mods.tap(k); paintModifiers(); return }
        if (TermManager.isFinished(s)) return
        val ctrl = mods.consumeCtrl(); val alt = mods.consumeAlt()
        paintModifiers()
        val out = ExtraKeys.bytes(k, ctrl, alt, s.emulator?.isCursorKeysApplicationMode == true)
        if (out.isNotEmpty()) {
            val b = out.toByteArray(Charsets.UTF_8)
            s.write(b, 0, b.size)
        }
    }

    private fun showKeyboard() {
        val t = term ?: return
        t.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(t, 0)
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onResume() {
        super.onResume()
        if (term == null) return
        TermManager.ui = this
        applyColors(TermTheme.colors(Brand.isNight(this)))
        if (current == null && TermManager.tabs.size > 0) TermManager.tabs.select(0)
        attachCurrent()
    }

    override fun onPause() {
        if (TermManager.ui === this) TermManager.ui = null
        super.onPause()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (term == null) return false
        menu.add(0, 1, 0, R.string.term_new_tab)
        menu.add(0, 2, 0, R.string.term_open_in)
        menu.add(0, 3, 0, R.string.term_paste)
        menu.add(0, 4, 0, R.string.term_copy_all)
        menu.add(0, 5, 0, R.string.term_font_bigger)
        menu.add(0, 6, 0, R.string.term_font_smaller)
        menu.add(0, 7, 0, R.string.term_compat_keyboard).isCheckable = true
        menu.add(0, 8, 0, R.string.rename)
        menu.add(0, 9, 0, R.string.term_close_tab)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(7)?.isChecked = prefs.getBoolean(PREF_COMPAT_KB, false)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val s = current
        when (item.itemId) {
            1 -> { openTab(currentCwd() ?: defaultCwd()); attachCurrent() }
            2 -> chooseFolder()
            3 -> s?.let { onPasteTextFromClipboard(it) }
            4 -> s?.emulator?.screen?.transcriptTextWithFullLinesJoined?.let { copyToClipboard(it.trimEnd()) }
            5 -> setFont(fontSize + 1)
            6 -> setFont(fontSize - 1)
            7 -> {
                prefs.edit().putBoolean(PREF_COMPAT_KB, !prefs.getBoolean(PREF_COMPAT_KB, false)).apply()
                term?.let { getSystemService(InputMethodManager::class.java)?.restartInput(it) }
            }
            8 -> s?.let { renameTab(it) }
            9 -> s?.let { closeTab(it, ask = true) }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun setFont(size: Int) {
        val v = TermFont.clamp(size)
        if (v == fontSize) return
        fontSize = v
        prefs.edit().putInt(PREF_FONT, v).apply()
        term?.setTextSize(dp(v))
    }

    // ---------------------------------------------------------------- TerminalSessionClient

    override fun onTextChanged(changedSession: TerminalSession) {
        if (changedSession === current) term?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) = renderTabs()

    override fun onSessionFinished(finishedSession: TerminalSession) {
        renderTabs()
        if (finishedSession === current) updateBanner()
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        if (!text.isNullOrEmpty()) copyToClipboard(text)
    }

    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        if (text.isNotEmpty()) session?.emulator?.paste(text)
    }

    override fun onBell(session: TerminalSession) { term?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    override fun onColorsChanged(session: TerminalSession) { term?.invalidate() }
    override fun onTerminalCursorStateChange(state: Boolean) = Unit
    override fun getTerminalCursorStyle(): Int? = null

    // ---------------------------------------------------------------- TerminalViewClient

    override fun onScale(scale: Float): Float {
        val (size, keep) = TermFont.onScale(fontSize, scale)
        if (size != fontSize) setFont(size)
        this.scale = keep
        return keep
    }

    override fun onSingleTapUp(e: MotionEvent?) = showKeyboard()
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = prefs.getBoolean(PREF_COMPAT_KB, false)
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
        if (session != null && TermManager.isFinished(session) && keyCode == KeyEvent.KEYCODE_ENTER) { restartCurrent(); return true }
        return false
    }

    override fun onKeyUp(keyCode: Int, e: KeyEvent?) = false
    override fun onLongPress(event: MotionEvent?) = false

    override fun readControlKey(): Boolean = mods.consumeCtrl().also { if (it) term?.post { paintModifiers() } }
    override fun readAltKey(): Boolean = mods.consumeAlt().also { if (it) term?.post { paintModifiers() } }
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?) = false
    override fun onEmulatorSet() {
        current?.emulator?.mColors?.reset()
    }

    override fun logError(tag: String?, message: String?) = Unit
    override fun logWarn(tag: String?, message: String?) = Unit
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
    override fun logStackTrace(tag: String?, e: Exception?) = Unit

    /** Arrow keys and friends repeat while held. */
    private class Repeater(private val action: () -> Unit) : View.OnTouchListener {
        private var fired = false
        private val tick = object : Runnable {
            override fun run() { fired = true; action(); view?.postDelayed(this, 60) }
        }
        private var view: View? = null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { view = v; fired = false; v.isPressed = true; v.postDelayed(tick, 400) }
                MotionEvent.ACTION_UP -> { v.removeCallbacks(tick); v.isPressed = false; if (!fired) v.performClick() }
                MotionEvent.ACTION_CANCEL -> { v.removeCallbacks(tick); v.isPressed = false }
            }
            return true
        }
    }

    companion object {
        /** Linux folder for a new tab ("open in terminal here" from the file manager). */
        const val EXTRA_CWD = "cwd"
        /** 2.5: command to type into that new tab (template «اجرای سریع»). */
        const val EXTRA_RUN = "run"
        private const val PREF_FONT = "term_font"
        private const val PREF_COMPAT_KB = "term_compat_kb"
        private val REPEATING = setOf(ExtraKeys.Key.LEFT, ExtraKeys.Key.RIGHT, ExtraKeys.Key.UP, ExtraKeys.Key.DOWN,
            ExtraKeys.Key.PGUP, ExtraKeys.Key.PGDN)
    }
}
