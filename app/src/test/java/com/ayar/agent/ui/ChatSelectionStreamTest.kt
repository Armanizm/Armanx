package com.ayar.agent.ui

import android.app.Activity
import android.os.Looper
import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.ChatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.time.Duration

/**
 * 3.4 crash fix («Called attach on a child which is not detached», Android 16 / HyperOS 3): text is selected in a chat
 * bubble and in the composer, then the list gets hundreds of streaming updates, new rows, tool rows and removals with
 * layout passes in between. Nothing may throw, the selection is cleared before an update (and the selection toolbar
 * callback runs), and the safe layout manager never needs to recover.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = com.ayar.agent.screens.ScreensApp::class)
class ChatSelectionStreamTest {
    private fun idle(ms: Long = 16) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun layout(root: View, w: Int, h: Int) {
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
    }

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    @Test fun selection_in_bubble_and_composer_survives_streaming() = stream(chatActivityAnimator = false)

    /** Same with ChatActivity's item animator (no change animations, moves 180 ms, removals 160 ms). */
    @Test fun same_with_the_chat_screens_item_animator() = stream(chatActivityAnimator = true)

    private fun stream(chatActivityAnimator: Boolean) {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val state = ChatState("ses")
        var beforeUpdate = 0
        val adapter = ChatAdapter(state, object : ChatAdapter.Callbacks {
            override fun onPermission(req: PermissionReq, decision: PermissionDecision) {}
            override fun onNewSession() {}
            override fun onSwitchModel() {}
            override fun onCompact() {}
            override fun onCopyText(text: CharSequence) {}
            override fun onBeforeListUpdate() { beforeUpdate++ }
        })
        val caught = ArrayList<Throwable>()
        val lm = SafeLinearLayoutManager(a).apply { stackFromEnd = true; onRecovered = { caught += it } }
        val rv = RecyclerView(a).apply { layoutManager = lm; this.adapter = adapter
            if (chatActivityAnimator) itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
                supportsChangeAnimations = false; addDuration = 0; removeDuration = 160; moveDuration = 180 } }
        val composer = EditText(a).apply { setText("پیش‌نویس پیام در جعبهٔ نوشتن") }
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        root.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(composer, LinearLayout.LayoutParams(-1, -2))
        a.setContentView(root)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels

        state.addLocalUser("سلام، این متن را انتخاب می‌کنم و جواب در حال آمدن است")
        state.apply(AgentEvent.TextDelta("ses", "m1", "t0", "شروع پاسخ. "))
        adapter.refresh(); idle(); layout(root, w, h)
        val before = SafeLinearLayoutManager.total

        var selections = 0
        for (i in 1..240) {
            // every few updates: select text in a visible bubble (focus + selection = transient state) and in the composer
            if (i % 7 == 1) {
                val tv = texts(rv).firstOrNull { it.text.length > 4 }
                if (tv != null) {
                    tv.setTextIsSelectable(true); tv.requestFocus()
                    (tv.text as? Spannable)?.let { Selection.setSelection(it, 0, minOf(4, it.length)); selections++ }
                }
                composer.requestFocus(); composer.setSelection(0, minOf(6, composer.text.length))
            }
            val msg = "m" + (1 + i / 60) // a new assistant message every 60 updates
            state.apply(AgentEvent.TextDelta("ses", msg, "t0", "کلمه $i "))
            if (i % 25 == 0) state.apply(AgentEvent.ToolUpdate("ses", msg, "c$i", "bash", ToolStatus.RUNNING, "command: ls $i", null))
            if (i % 25 == 3) state.apply(AgentEvent.ToolUpdate("ses", msg, "c${i - 3}", null, ToolStatus.COMPLETED, null, "ok $i"))
            if (i % 60 == 59) { state.apply(AgentEvent.Idle("ses")); state.addLocalUser("سؤال بعدی $i") }
            adapter.refresh()
            if (i % 3 == 0) { idle(); layout(root, w, h) }
            if (i % 40 == 0) rv.scrollBy(0, -h / 3)
        }
        state.apply(AgentEvent.Idle("ses")); adapter.refresh(); idle(50); layout(root, w, h)

        assertTrue(selections >= 10)
        assertTrue("selection toolbar callback ran", beforeUpdate > 0)
        assertEquals("the safe layout manager had to recover: " + (lm.lastError?.stackTraceToString()?.take(3000) ?: "") + caught.size, before, SafeLinearLayoutManager.total)
        assertEquals(adapter.rowCount, adapter.itemCount)
        assertTrue(rv.childCount > 0)
        // the composer keeps its text and selection
        assertEquals("پیش‌نویس پیام در جعبهٔ نوشتن", composer.text.toString())
    }

    private fun tagged(v: View, tag: String, out: MutableList<View> = ArrayList()): List<View> {
        if (v.tag == tag) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) tagged(v.getChildAt(i), tag, out)
        return out
    }

    /**
     * 3.5: the same stress with the step timeline: narration text before tools, tools that run and finish, the
     * answer after the last tool, and the timeline headers tapped open and shut (each tap refreshes the list) while
     * text is selected. Nothing may throw and the safe layout manager must never recover.
     */
    @Test fun timeline_toggles_while_streaming_with_selection() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val state = ChatState("ses")
        val adapter = ChatAdapter(state, object : ChatAdapter.Callbacks {
            override fun onPermission(req: PermissionReq, decision: PermissionDecision) {}
            override fun onNewSession() {}
            override fun onSwitchModel() {}
            override fun onCompact() {}
            override fun onCopyText(text: CharSequence) {}
        })
        val caught = ArrayList<Throwable>()
        val lm = SafeLinearLayoutManager(a).apply { stackFromEnd = true; onRecovered = { caught += it } }
        val rv = RecyclerView(a).apply { layoutManager = lm; this.adapter = adapter
            itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
                supportsChangeAnimations = false; addDuration = 0; removeDuration = 160; moveDuration = 180 } }
        a.setContentView(rv)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        state.addLocalUser("چرا پخش‌کننده روی تلویزیون بسته می‌شود؟")
        adapter.refresh(); idle(); layout(rv, w, h)
        val before = SafeLinearLayoutManager.total
        var toggles = 0
        for (i in 1..180) {
            val msg = "m" + (1 + i / 45)
            when (i % 9) {
                1 -> state.apply(AgentEvent.TextDelta("ses", msg, "n$i", "اول آزمون‌ها را اجرا می‌کنم. "))
                2 -> state.apply(AgentEvent.ToolUpdate("ses", msg, "c$i", "bash", ToolStatus.RUNNING, "{\"command\":\"npm test $i\"}", null))
                4 -> state.apply(AgentEvent.ToolUpdate("ses", msg, "c${i - 2}", null, ToolStatus.COMPLETED, null, "ok $i"))
                5 -> state.apply(AgentEvent.ToolUpdate("ses", msg, "e$i", "edit", ToolStatus.COMPLETED, "{\"filePath\":\"src/p$i.kt\"}", "done"))
                7 -> state.apply(AgentEvent.TextDelta("ses", msg, "a$i", "نتیجه: کدک درست تنظیم نشده بود. "))
                else -> state.apply(AgentEvent.TextDelta("ses", msg, "a${i - i % 9 + 7}", "ادامه $i "))
            }
            if (i % 45 == 44) { state.apply(AgentEvent.Idle("ses")); state.addLocalUser("بعدی $i") }
            adapter.refresh()
            if (i % 3 == 0) { idle(); layout(rv, w, h) }
            if (i % 6 == 0) {
                // select some text, then tap a timeline header (open / close) and a group line inside it
                texts(rv).firstOrNull { it.text.length > 4 }?.let { tv ->
                    tv.setTextIsSelectable(true); tv.requestFocus(); (tv.text as? Spannable)?.let { Selection.setSelection(it, 0, 3) }
                }
                tagged(rv, "tl-head").lastOrNull()?.let { it.performClick(); toggles++ }
                idle(); layout(rv, w, h)
                tagged(rv, "timeline").lastOrNull()?.let { tl ->
                    // the second line of an open timeline is a group line: open it too (nested steps)
                    ((tl as? ViewGroup)?.getChildAt(1) as? ViewGroup)?.getChildAt(0)?.takeIf { it.isClickable }?.performClick()
                }
            }
            if (i % 40 == 0) rv.scrollBy(0, -h / 3)
        }
        state.apply(AgentEvent.Idle("ses")); adapter.refresh(); idle(50); layout(rv, w, h)
        assertTrue(toggles >= 10)
        assertEquals("the safe layout manager had to recover: " + (lm.lastError?.stackTraceToString()?.take(3000) ?: "") + caught.size, before, SafeLinearLayoutManager.total)
        assertEquals(adapter.rowCount, adapter.itemCount)
        assertTrue("a timeline is drawn", tagged(rv, "timeline").isNotEmpty())
        // the answer after the last tool is shown as a bubble, the narration is not repeated in it
        rv.scrollToPosition(adapter.itemCount - 1); idle(); layout(rv, w, h)
        val shown = texts(rv).joinToString("\n") { it.text.toString() }
        assertTrue(shown.contains("نتیجه: کدک"))
    }

    @Test fun text_selections_helper_clears_nested_selection() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val box = LinearLayout(a)
        val t = TextView(a).apply { text = "متن قابل انتخاب"; setTextIsSelectable(true) }
        box.addView(LinearLayout(a).apply { addView(t) })
        a.setContentView(box); idle()
        t.requestFocus(); Selection.setSelection(t.text as Spannable, 0, 3)
        assertTrue(TextSelections.active(box))
        assertEquals(1, TextSelections.clear(box))
        assertTrue(!t.hasSelection())
    }
}
