package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.R
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.ChatState
import com.ayar.agent.data.Look
import com.ayar.agent.phone.Ability
import com.ayar.agent.phone.PhoneSettings
import com.ayar.agent.phone.PhoneUiText
import com.ayar.agent.selftest.CheckResult
import com.ayar.agent.selftest.CheckStatus
import com.ayar.agent.selftest.Outcome
import com.ayar.agent.selftest.SelfTestOptions
import com.ayar.agent.selftest.SelfTestReport
import com.ayar.agent.selftest.SelfTestRun
import com.ayar.agent.selftest.TestLevel
import kotlinx.coroutines.delay

/**
 * 3.4 «خودآزمایی»: one button runs the checklist with live status (✓ قبول / ⚠ هشدار / ✗ ناموفق / ⏭ رد شد) and times,
 * «سریع» or «کامل»; at the end «کپی گزارش» (short, ≤ 12 000 chars) and «اشتراک‌گذاری» (the full file). Reached from
 * Settings, the main ⋮ menu and «گزارش خطاها». Also the host of the two UI checks (chat stress, light/dark render).
 */
class SelfTestActivity : BaseActivity(), SelfTestRun.Host {
    private lateinit var body: LinearLayout
    private lateinit var stressBox: FrameLayout
    private var level = TestLevel.QUICK
    private val ticked = HashSet<String>()
    private val expanded = HashSet<String>()
    private val onChange: () -> Unit = { render() }
    private var ticker: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.st_title)
        level = SelfTestRun.level
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.st_intro)), matchWrap())
        body = vertical(this)
        root.addView(body, matchWrap())
        stressBox = FrameLayout(this).apply { visibility = View.GONE; background = rounded(color(R.color.surface), 18, color(R.color.border)) }
        root.addView(stressBox, matchWrap().apply { topMargin = dp(10) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        SelfTestRun.host = this
        SelfTestRun.addListener(onChange)
        render()
        ticker = object : Runnable { override fun run() { if (SelfTestRun.running) render(); window?.decorView?.postDelayed(this, 1000) } }.also { window?.decorView?.postDelayed(it, 1000) }
    }

    override fun onStop() {
        super.onStop()
        SelfTestRun.removeListener(onChange)
        if (SelfTestRun.host === this) SelfTestRun.host = null
        ticker?.let { window?.decorView?.removeCallbacks(it) }
    }

    // ---------------------------------------------------------------- render

    fun render() {
        if (isFinishing) return
        body.removeAllViews()
        val running = SelfTestRun.running
        val results = SelfTestRun.results
        if (!running) body.addView(setupCard(), matchWrap().apply { topMargin = dp(12) })
        else body.addView(progressCard(results), matchWrap().apply { topMargin = dp(12) })
        SelfTestRun.report?.takeIf { !running }?.let { body.addView(resultCard(it), matchWrap().apply { topMargin = dp(12) }) }
        if (results.isNotEmpty()) {
            body.addView(sectionTitle(getString(R.string.st_details)), matchWrap())
            val box = card().apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
            results.forEachIndexed { i, r ->
                if (i > 0) box.addView(View(this).apply { setBackgroundColor(color(R.color.border)) }, LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(48); marginEnd = dp(8) })
                box.addView(row(r), matchWrap())
            }
            body.addView(box, matchWrap().apply { topMargin = dp(4) })
        }
    }

    private fun setupCard(): View {
        val c = card()
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(glyphBadge(R.drawable.ic_l_stethoscope, brandColors(), 40).apply { imageTintList = ColorStateList.valueOf(Color.WHITE) },
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        head.addView(textView(getString(R.string.st_level), 15.5f).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(head, matchWrap())
        val chips = horizontal(this).apply { setPadding(0, dp(10), 0, 0); isBaselineAligned = false }
        val q = chip(getString(R.string.st_level_quick)) { level = TestLevel.QUICK; render() }
        val f = chip(getString(R.string.st_level_full)) { level = TestLevel.FULL; render() }
        styleChip(q, level == TestLevel.QUICK); styleChip(f, level == TestLevel.FULL)
        chips.addView(q, wrapWrap().apply { marginEnd = dp(8) }); chips.addView(f, wrapWrap())
        c.addView(chips, matchWrap())
        c.addView(textView(getString(if (level == TestLevel.QUICK) R.string.st_level_quick_hint else R.string.st_level_full_hint), 13.5f, R.color.muted),
            matchWrap().apply { topMargin = dp(8) })
        // sensitive abilities that are on: read-only checks only when ticked
        val sens = PhoneSettings(this).enabled.filter { it in SENSITIVE }
        if (sens.isNotEmpty()) {
            c.addView(textView(getString(R.string.st_sensitive_title), 14f).medium(), matchWrap().apply { topMargin = dp(12) })
            c.addView(hint(getString(R.string.st_sensitive_hint)), matchWrap())
            for (a in sens) c.addView(CheckBox(this).apply {
                text = getString(PhoneUiText.title(a)); isChecked = a.key in ticked; setTextColor(color(R.color.text))
                setOnCheckedChangeListener { _, v -> if (v) ticked += a.key else ticked -= a.key }
            }, matchWrap())
        }
        c.addView(mainAction((if (SelfTestRun.report != null) "↻  " + getString(R.string.st_again) else getString(R.string.st_start))) { start() }, matchWrap().apply { topMargin = dp(14) })
        c.addView(hint(getString(R.string.st_keep_open)), matchWrap().apply { topMargin = dp(6) })
        return c
    }

    private fun progressCard(results: List<CheckResult>): View {
        val c = card()
        val done = results.count { it.status.finished }
        val cur = results.firstOrNull { it.status == CheckStatus.RUNNING }
        val secs = ((System.currentTimeMillis() - SelfTestRun.started) / 1000).toInt()
        c.addView(textView(getString(R.string.st_running, done, results.size, cur?.let { if (hub.settings.language == "fa") it.fa else it.en } ?: "…"), 15f).medium(), matchWrap())
        c.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = results.size.coerceAtLeast(1); progress = done; progressTintList = ColorStateList.valueOf(color(R.color.accent))
        }, matchWrap().apply { topMargin = dp(8) })
        c.addView(hint(String.format(java.util.Locale.US, "%d:%02d · ", secs / 60, secs % 60) + counts(results) + " · " + getString(if (SelfTestRun.level == TestLevel.FULL) R.string.st_level_full else R.string.st_level_quick)),
            matchWrap().apply { topMargin = dp(6) })
        c.addView(GoalUi.pill(this, R.drawable.ic_l_circle_stop, getString(R.string.st_stop)) { SelfTestRun.stop() }, wrapWrap().apply { topMargin = dp(10) })
        return c
    }

    private fun counts(rs: List<CheckResult>) = getString(R.string.st_counts, rs.count { it.status == CheckStatus.PASS }, rs.count { it.status == CheckStatus.WARN },
        rs.count { it.status == CheckStatus.FAIL }, rs.count { it.status == CheckStatus.SKIP })

    private fun resultCard(rep: SelfTestReport): View {
        val c = card()
        val fail = rep.count(CheckStatus.FAIL); val warn = rep.count(CheckStatus.WARN)
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val (icon, bg, fg) = when {
            fail > 0 -> Triple(R.drawable.ic_l_circle_x, R.color.goal_failed_bg, R.color.goal_failed_text)
            warn > 0 -> Triple(R.drawable.ic_l_circle_alert, R.color.goal_approval_bg, R.color.goal_approval_text)
            else -> Triple(R.drawable.ic_l_circle_check, R.color.goal_done_bg, R.color.goal_done_text)
        }
        head.addView(ImageView(this).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(color(fg)); background = rounded(color(bg), 999); setPadding(dp(8), dp(8), dp(8), dp(8))
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val texts = vertical(this)
        texts.addView(textView(getString(if (rep.stopped) R.string.st_stopped_title else R.string.st_done_title), 16f).medium(), matchWrap())
        texts.addView(textView(counts(rep.results) + " · " + SelfTestReport.secs(rep.ended - rep.started), 13f, R.color.muted), matchWrap())
        head.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(head, matchWrap())
        c.addView(textView(getString(R.string.st_send_hint), 13.5f), matchWrap().apply { topMargin = dp(10) })
        val row = horizontal(this).apply { setPadding(0, dp(10), 0, 0); isBaselineAligned = false }
        row.addView(GoalUi.pill(this, R.drawable.ic_l_copy, getString(R.string.st_copy), primary = true) { copyReport(rep) }, wrapWrap().apply { marginEnd = dp(8) })
        row.addView(GoalUi.pill(this, R.drawable.ic_l_share_2, getString(R.string.st_share)) { SelfTestRun.reportFile?.let { CrashUi.share(this, it) } }, wrapWrap().apply { marginEnd = dp(8) })
        c.addView(row, matchWrap())
        c.addView(GoalUi.pill(this, R.drawable.ic_l_file_text, getString(R.string.st_view)) { SelfTestRun.reportFile?.let { CrashUi.view(this, it) } }, wrapWrap().apply { topMargin = dp(8) })
        return c
    }

    private fun row(r: CheckResult): View {
        val v = horizontal(this).apply { gravity = Gravity.TOP; setPadding(dp(8), dp(10), dp(8), dp(10)); isBaselineAligned = false }
        val (icon, fg, bg) = when (r.status) {
            CheckStatus.PASS -> Triple(R.drawable.ic_l_circle_check, R.color.goal_done_text, R.color.goal_done_bg)
            CheckStatus.WARN -> Triple(R.drawable.ic_l_circle_alert, R.color.goal_approval_text, R.color.goal_approval_bg)
            CheckStatus.FAIL -> Triple(R.drawable.ic_l_circle_x, R.color.goal_failed_text, R.color.goal_failed_bg)
            CheckStatus.SKIP -> Triple(R.drawable.ic_l_skip_forward, R.color.goal_paused_text, R.color.goal_paused_bg)
            CheckStatus.RUNNING -> Triple(R.drawable.ic_l_hourglass, R.color.goal_running_text, R.color.goal_running_bg)
            CheckStatus.PENDING -> Triple(R.drawable.ic_l_clock, R.color.muted, R.color.code_bg)
        }
        v.addView(ImageView(this).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(color(fg)); background = rounded(color(bg), 999); setPadding(dp(6), dp(6), dp(6), dp(6))
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
        val texts = vertical(this)
        val titleRow = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(textView(if (hub.settings.language == "fa") r.fa else r.en, 14.5f, if (r.status == CheckStatus.PENDING) R.color.muted else R.color.text).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        val time = when {
            r.status == CheckStatus.RUNNING -> "…"
            r.durationMs > 0 -> SelfTestReport.secs(r.durationMs)
            else -> ""
        }
        if (time.isNotEmpty()) titleRow.addView(textView(time, 12f, R.color.muted).apply { textDirection = View.TEXT_DIRECTION_LTR }, wrapWrap().apply { marginStart = dp(8) })
        texts.addView(titleRow, matchWrap())
        val status = getString(statusLabel(r.status))
        val sub = if (r.detail.isNotBlank()) "$status · " + r.detail.lineSequence().first() else status
        texts.addView(textView(sub, 12.5f, if (r.status == CheckStatus.FAIL) R.color.goal_failed_text else R.color.muted).apply {
            maxLines = if (r.id in expanded) 40 else 2; ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }, matchWrap().apply { topMargin = dp(2) })
        if (r.id in expanded) {
            val more = (r.detail.lines().drop(1) + r.notes.map { "· $it" } + listOfNotNull(r.error)).joinToString("\n")
            if (more.isNotBlank()) texts.addView(ltrText(com.ayar.agent.selftest.SelfTestRedact.text(more).take(6000), 11.5f).apply {
                background = rounded(color(R.color.code_bg), 12); setPadding(dp(8), dp(6), dp(8), dp(6)); setTextIsSelectable(true)
            }, matchWrap().apply { topMargin = dp(6) })
        }
        v.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        v.isClickable = true
        v.setOnClickListener { if (!expanded.add(r.id)) expanded.remove(r.id); render() }
        return v
    }

    private fun statusLabel(s: CheckStatus) = when (s) {
        CheckStatus.PASS -> R.string.st_status_pass; CheckStatus.WARN -> R.string.st_status_warn; CheckStatus.FAIL -> R.string.st_status_fail
        CheckStatus.SKIP -> R.string.st_status_skip; CheckStatus.RUNNING -> R.string.st_status_running; CheckStatus.PENDING -> R.string.st_status_pending
    }

    // ---------------------------------------------------------------- actions

    private fun start() {
        if (com.ayar.agent.agent.AgentRunner.active || com.ayar.agent.goals.GoalRunner.active) { Toast.makeText(this, R.string.st_busy, Toast.LENGTH_LONG).show(); return }
        val opts = SelfTestOptions(level, ticked.toSet())
        if (level == TestLevel.FULL) AlertDialog.Builder(this).setTitle(R.string.st_full_q).setMessage(R.string.st_full_warn)
            .setPositiveButton(R.string.st_full_go) { _, _ -> SelfTestRun.start(this, opts); expanded.clear(); render() }
            .setNegativeButton(R.string.cancel, null).show()
        else { SelfTestRun.start(this, opts); expanded.clear(); render() }
    }

    private fun copyReport(rep: SelfTestReport) {
        val text = SelfTestRun.reportFile?.let { runCatching { CrashUi.shortText(it) }.getOrNull() } ?: rep.short()
        copyToClipboard(text)
        Toast.makeText(this, getString(R.string.st_copied, text.length), Toast.LENGTH_LONG).show()
    }

    // ---------------------------------------------------------------- UI checks (SelfTestRun.Host)

    /** Swallows (and records) what a RecyclerView throws in layout/draw, so the stress test can report it instead of closing the app. */
    private class SafeRecycler(ctx: Context) : RecyclerView(ctx) {
        val errors = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { try { super.onLayout(changed, l, t, r, b) } catch (e: Throwable) { errors += e } }
        override fun onMeasure(w: Int, h: Int) { try { super.onMeasure(w, h) } catch (e: Throwable) { errors += e; setMeasuredDimension(0, 0) } }
        override fun dispatchDraw(c: Canvas) { try { super.dispatchDraw(c) } catch (e: Throwable) { errors += e } }
        override fun scrollToPosition(p: Int) { try { super.scrollToPosition(p) } catch (e: Throwable) { errors += e } }
    }

    override suspend fun chatStress(ms: Long, note: (String) -> Unit): Outcome {
        val sid = "selftest-stress"
        val state = ChatState(sid)
        val adapter = ChatAdapter(state, object : ChatAdapter.Callbacks {
            override fun onPermission(req: PermissionReq, decision: PermissionDecision) {}
            override fun onNewSession() {}
            override fun onSwitchModel() {}
            override fun onCompact() {}
            override fun onCopyText(text: CharSequence) {}
        })
        // same list setup as the chat (3.4 guard layout manager); a caught layout error counts as a failure here
        val lm = SafeLinearLayoutManager(this).apply { stackFromEnd = true }
        val rv = SafeRecycler(this).apply { layoutManager = lm; this.adapter = adapter
            itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply { supportsChangeAnimations = false; addDuration = 0; removeDuration = 160; moveDuration = 180 } }
        lm.onRecovered = { rv.resetAfterLayoutError() }
        var selections = 0
        stressBox.removeAllViews()
        stressBox.addView(textView(getString(R.string.st_stress), 12.5f, R.color.muted).apply { setPadding(dp(12), dp(8), dp(12), 0) })
        stressBox.addView(rv, FrameLayout.LayoutParams(-1, dp(260)).apply { topMargin = dp(28) })
        stressBox.visibility = View.VISIBLE
        val t0 = System.currentTimeMillis()
        var updates = 0; var turns = 0; var thrown: Throwable? = null
        try {
            while (System.currentTimeMillis() - t0 < ms) {
                turns++
                val mid = "m$turns"
                state.addLocalUser("پیام آزمایشی $turns — test message")
                state.apply(AgentEvent.Busy(sid))
                adapter.refresh()
                for (i in 0 until 10) {
                    state.apply(AgentEvent.ReasoningDelta(sid, mid, "r", "فکر $i "))
                    state.apply(AgentEvent.TextDelta(sid, mid, "t", if (i == 1) "متن:\n```\nselectable code $turns\n```\n" else "کلمهٔ $i word $i "))
                    if (i == 2) state.apply(AgentEvent.ToolUpdate(sid, mid, "c$turns", "bash", ToolStatus.RUNNING, "{\"command\":\"ls -la\"}", null))
                    if (i == 6) state.apply(AgentEvent.ToolUpdate(sid, mid, "c$turns", "bash", ToolStatus.COMPLETED, null, "total 8\nfile.txt"))
                    // 3.4: the 3.3 crash came with a text selection active in a row: select text, then keep updating
                    if (i == 4 && selectSomething(rv)) selections++
                    adapter.refresh(); updates++
                    rv.scrollToPosition((adapter.itemCount - 1).coerceAtLeast(0))
                    delay(12)
                }
                state.apply(AgentEvent.Idle(sid))
                adapter.refresh(); updates++
                delay(15)
            }
            delay(200) // let the last layout pass run
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            thrown = e
        } finally {
            stressBox.removeAllViews(); stressBox.visibility = View.GONE
        }
        val errs = rv.errors.toList()
        note("rows ${adapter.itemCount} · turns $turns · updates $updates · text selections made $selections · guard recoveries ${lm.recovered}")
        errs.take(3).forEach { note("layout error: " + it.javaClass.simpleName + ": " + (it.message ?: "").take(200)) }
        return when {
            thrown != null -> Outcome.fail("thrown while streaming: ${thrown.javaClass.simpleName}: ${thrown.message}", thrown)
            lm.recovered > 0 -> Outcome.warn("${lm.recovered} layout errors were caught by the 3.4 guard (no crash) — please send this report")
            errs.isNotEmpty() -> Outcome.fail("${errs.size} RecyclerView errors (first: ${errs.first().javaClass.simpleName}: ${errs.first().message?.take(200)})", errs.first())
            else -> Outcome.pass("$turns streamed answers with tool cards, $updates updates, ${adapter.itemCount} rows, $selections with a text selection active, 0 errors")
        }
    }

    /** Selects a few characters in the first selectable TextView on screen (as a long-press would). */
    private fun selectSomething(root: View): Boolean {
        fun find(v: View): TextView? = when {
            v is TextView && v.isTextSelectable && v.text.length > 3 -> v
            v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        val t = find(root) ?: return false
        return runCatching { t.requestFocus(); (t.text as? android.text.Spannable)?.let { android.text.Selection.setSelection(it, 0, minOf(4, it.length)) }; t.hasSelection() }.getOrDefault(false)
    }

    override fun themeCheck(note: (String) -> Unit): Outcome {
        val lines = ArrayList<String>(); var bad = 0
        for (night in listOf(false, true)) {
            val cfg = Configuration(resources.configuration).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO) }
            val cx = android.view.ContextThemeWrapper(createConfigurationContext(cfg), R.style.AppTheme)
            val text = cx.color(R.color.text); val muted = cx.color(R.color.muted); val surface = cx.color(R.color.surface); val bg = cx.color(R.color.bg)
            val c1 = Look.contrast(text and 0xFFFFFF, surface and 0xFFFFFF); val c2 = Look.contrast(muted and 0xFFFFFF, surface and 0xFFFFFF)
            val box = cx.card().apply { addView(cx.textView("آرمانکس · Armanx ✓", 15f).medium(), matchWrap()); addView(cx.hint("خودآزمایی · self-test"), matchWrap()) }
            val w = dp(320); box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            box.layout(0, 0, w, box.measuredHeight.coerceAtLeast(1))
            val bmp = Bitmap.createBitmap(w, box.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            Canvas(bmp).apply { drawColor(bg); box.draw(this) }
            val colors = HashSet<Int>(); var y = 0
            while (y < bmp.height) { var x = 0; while (x < bmp.width) { colors += bmp.getPixel(x, y); x += 3 }; y += 3 }
            bmp.recycle()
            val ok = c1 >= 4.5 && c2 >= 3.0 && colors.size > 8 && (Brand.isNight(cx) == night)
            if (!ok) bad++
            lines += String.format(java.util.Locale.US, "%s %s: text %.1f:1 · muted %.1f:1 · %d colours drawn · night=%s", if (ok) "✓" else "✗", if (night) "dark" else "light", c1, c2, colors.size, Brand.isNight(cx))
        }
        lines += "app now: " + (if (Brand.isNight(this)) "dark" else "light") + " · theme setting " + hub.settings.themeMode.key
        lines.forEach(note)
        return if (bad == 0) Outcome.pass(lines.take(2).joinToString("\n")) else Outcome.fail(lines.joinToString("\n"))
    }

    /** 3.5: the new Home pieces with sample data, drawn off-screen in light and dark (nothing is saved or sent). */
    override fun homeCheck(note: (String) -> Unit): Outcome {
        val lines = ArrayList<String>(); var bad = 0
        val now = System.currentTimeMillis()
        val sample = listOf(
            com.ayar.agent.chat.HomeModel.Conv("a", com.ayar.agent.chat.HomeModel.Kind.ONLINE, "اجرای آزمون‌ها", "armanx", "", now - 300_000,
                com.ayar.agent.chat.HomeModel.Live.NEEDS_YOU, com.ayar.agent.chat.HomeModel.Ask.Agent("run_shell ls")),
            com.ayar.agent.chat.HomeModel.Conv("b", com.ayar.agent.chat.HomeModel.Kind.GOAL, "مرتب کردن دانلودها", null, "در حال خواندن فهرست…", now, com.ayar.agent.chat.HomeModel.Live.WORKING),
            com.ayar.agent.chat.HomeModel.Conv("c", com.ayar.agent.chat.HomeModel.Kind.OFFLINE, "سلام", null, "سلام! چه کمکی از من برمی‌آید؟", now - 86_400_000L * 2),
            com.ayar.agent.chat.HomeModel.Conv("d", com.ayar.agent.chat.HomeModel.Kind.PROJECT, "تحلیل سورس", "site", "فهرست فایل‌ها آماده است.", now - 86_400_000L * 3),
        )
        val sec = com.ayar.agent.chat.HomeModel.sections(sample, com.ayar.agent.chat.HomeModel.Filter())
        if (sec.now.size != 2 || sec.recent.size != 2 || sec.running != 2) { bad++; lines += "✗ grouping: now ${sec.now.size} recent ${sec.recent.size} running ${sec.running}" }
        val tl = com.ayar.agent.chat.StepTimeline.build(listOf(
            com.ayar.agent.chat.StepTimeline.Piece.Tool(com.ayar.agent.chat.StepTimeline.Step("1", com.ayar.agent.chat.StepTimeline.Kind.COMMAND, "bash", "npm test", com.ayar.agent.chat.StepTimeline.State.OK, 2400)),
            com.ayar.agent.chat.StepTimeline.Piece.Say("2", "دو یافته: آزمون پخش‌کننده شکست می‌خورد."),
            com.ayar.agent.chat.StepTimeline.Piece.Tool(com.ayar.agent.chat.StepTimeline.Step("3", com.ayar.agent.chat.StepTimeline.Kind.EDIT, "edit_file", "src/main.kt", com.ayar.agent.chat.StepTimeline.State.OK, 800)),
        ))
        for (night in listOf(false, true)) {
            try {
                val cfg = Configuration(resources.configuration).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO) }
                val cx = android.view.ContextThemeWrapper(createConfigurationContext(cfg), R.style.AppTheme)
                val box = vertical(cx).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
                box.addView(cx.sectionLabel(cx.getString(R.string.h_now)))
                box.addView(HomeRows.card(cx, sec.now) { c -> HomeRows.row(cx, c, true, {}, {}) { _, _ -> } }, matchWrap())
                box.addView(cx.sectionLabel(cx.getString(R.string.h_recent)))
                box.addView(HomeRows.card(cx, sec.recent) { c -> HomeRows.row(cx, c, true, {}, {}) { _, _ -> } }, matchWrap())
                val open = setOf("run", tl.first().key)
                box.addView(TimelineUi.build(cx, "run", tl, { it in open }, {}) { null }, matchWrap())
                box.addView(cx.categoryRow(R.drawable.ic_l_cpu, cx.getString(R.string.set_models), cx.getString(R.string.set_models_sub)) {}, matchWrap())
                val w = dp(360); box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                val hgt = box.measuredHeight.coerceAtLeast(1)
                box.layout(0, 0, w, hgt)
                val bmp = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888)
                Canvas(bmp).apply { drawColor(cx.color(R.color.bg)); box.draw(this) }
                val colors = HashSet<Int>(); var y = 0
                while (y < bmp.height) { var x = 0; while (x < bmp.width) { colors += bmp.getPixel(x, y); x += 4 }; y += 4 }
                bmp.recycle()
                val amber = Look.contrast(cx.color(R.color.tag_amber) and 0xFFFFFF, cx.color(R.color.surface) and 0xFFFFFF)
                val ok = hgt > dp(300) && colors.size > 12 && amber >= 3.0
                if (!ok) bad++
                lines += String.format(java.util.Locale.US, "%s %s: home %d px tall · %d colours · «منتظر شما» %.1f:1", if (ok) "✓" else "✗", if (night) "dark" else "light", hgt, colors.size, amber)
            } catch (e: Throwable) {
                bad++; lines += "✗ " + (if (night) "dark" else "light") + ": " + e.javaClass.simpleName + " " + (e.message ?: "").take(160)
            }
        }
        // the real lists (read only)
        runCatching {
            val chats = com.ayar.agent.chat.OfflineChatStore.briefs(java.io.File(filesDir, OfflineChatActivity.CHATS_DIR)).size
            val goals = com.ayar.agent.goals.GoalEngine.store(this).all().size
            lines += "your home: $chats offline chats · $goals goals (online chats load when connected)"
        }
        lines.forEach(note)
        return if (bad == 0) Outcome.pass(lines.take(2).joinToString("\n")) else Outcome.fail(lines.joinToString("\n"))
    }

    companion object {
        val SENSITIVE = setOf(Ability.LOCATION, Ability.CONTACTS, Ability.CALENDAR, Ability.NOTIF_READ, Ability.COMMS, Ability.SCREEN)
    }
}
