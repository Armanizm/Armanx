package com.ayar.agent.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.FileAttachment
import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.data.ServerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.time.Duration

/**
 * 3.6: chat state in ViewModels. SavedStateHandle restore (session, draft, attachments), ActivityScenario.recreate keeps
 * the draft and the session, and a simulated process death (a new ViewModel built only from the saved state, no live
 * run in the new process) marks the cut answer and shows «ادامه» / «تلاش دوباره» (Continue / Retry).
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = com.ayar.agent.screens.ScreensApp::class)
class ViewModel36Test {
    private fun idle(ms: Long = 300) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val app get() = App.instance as Application

    @Before fun prefs() {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", "en").putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.EXTERNAL
        LiveRuns.clear()
    }

    /** What Android keeps for a killed process: the handle's bundle, read back into a new handle. */
    private fun afterDeath(h: SavedStateHandle): SavedStateHandle {
        val b = h.savedStateProvider().saveState()
        val parcel = android.os.Parcel.obtain()
        parcel.writeBundle(b); parcel.setDataPosition(0)
        val back = parcel.readBundle(javaClass.classLoader)!!
        parcel.recycle()
        LiveRuns.clear()
        return SavedStateHandle.createHandle(back, null)
    }

    private fun <T> priv(o: Any, name: String): T {
        var c: Class<*>? = o.javaClass
        while (c != null) { runCatching { return c!!.getDeclaredField(name).apply { isAccessible = true }.get(o) as T }; c = c.superclass }
        error("no field $name")
    }

    private fun all(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out
    }

    // ---------------------------------------------------------------- 1. SavedStateHandle

    @Test fun offline_view_model_restores_session_draft_and_attachments() {
        val h = SavedStateHandle()
        val vm = OfflineChatViewModel(app, h)
        vm.chat = com.ayar.agent.chat.OfflineChat.new()
        val id = vm.chat.id
        vm.draft = "سلام، این پیش‌نویس است"
        vm.pending += OfflineAttachment("notes.txt", OfflineAttachment.Kind.TEXT, "line one\nline two", 17)
        vm.pending += OfflineAttachment("pic.jpg", OfflineAttachment.Kind.IMAGE, "", 2048, image = "img/pic.jpg")
        vm.savePending()
        vm.scrollAnchor = 420
        val back = OfflineChatViewModel(app, afterDeath(h))
        assertEquals(id, back.sessionId)
        assertEquals("سلام، این پیش‌نویس است", back.draft)
        assertEquals(420, back.scrollAnchor)
        assertEquals(2, back.attachmentPaths.size)
        assertTrue(back.attachmentPaths.all { File(it).isFile })
        val files = back.restorePending()
        assertEquals(listOf("notes.txt", "pic.jpg"), files.map { it.name })
        assertEquals("line one\nline two", files[0].text)
        assertEquals("img/pic.jpg", files[1].image)
        assertNull(back.interrupted)
    }

    @Test fun online_view_model_restores_session_draft_and_attachments() {
        val h = SavedStateHandle()
        val vm = ChatViewModel(app, h)
        vm.sessionId = "ses_36"
        vm.draft = "fix the build"
        vm.attachments += ChatViewModel.Pending(FileAttachment("a.kt", "text/plain", "data:text/plain;base64,Zm9v", 3), null)
        vm.saveAttachments()
        val back = ChatViewModel(app, afterDeath(h))
        assertEquals("ses_36", back.sessionId)
        assertEquals("fix the build", back.draft)
        val a = back.restoreAttachments().single()
        assertEquals("a.kt", a.file.name); assertEquals("data:text/plain;base64,Zm9v", a.file.dataUrl)
    }

    @Test fun run_in_flight_is_interrupted_only_after_process_death() {
        val h = SavedStateHandle()
        val vm = OfflineChatViewModel(app, h)
        vm.chat = com.ayar.agent.chat.OfflineChat.new()
        val run = vm.beginRun(vm.chat.id, "Why is the sky blue?")
        vm.progress("Because of Rayleigh scattering")
        // same process (activity destroyed, run still alive): not interrupted
        assertNull(OfflineChatViewModel(app, SavedStateHandle.createHandle(h.savedStateProvider().saveState(), null)).interrupted)
        val dead = OfflineChatViewModel(app, afterDeath(h))
        val i = dead.interrupted
        assertNotNull(i)
        assertEquals(run, i!!.runId); assertEquals(vm.chat.id, i.sessionId)
        assertEquals("Because of Rayleigh scattering", i.partial); assertEquals("Why is the sky blue?", i.prompt)
        dead.resolveInterrupted()
        assertNull(dead.interrupted); assertNull(dead.runId)
        // a finished run leaves nothing behind
        val h2 = SavedStateHandle(); val v2 = ChatViewModel(app, h2)
        val r2 = v2.beginRun("ses", "q"); v2.endRun(r2)
        assertNull(ChatViewModel(app, afterDeath(h2)).interrupted)
    }

    // ---------------------------------------------------------------- 2. recreate (configuration change)

    @Test fun offline_recreate_keeps_draft_and_session() {
        ActivityScenario.launch<OfflineChatActivity>(Intent(App.instance, OfflineChatActivity::class.java)).use { sc ->
            var id = ""
            sc.onActivity { a ->
                val vm = priv<OfflineChatViewModel>(a, "vm")
                vm.chat.messages += OfflineMessage("user", "q", "What is a ViewModel?")
                id = vm.chat.id
                priv<EditText>(a, "input").setText("my unsent draft")
            }
            sc.recreate()
            sc.onActivity { a ->
                assertEquals("my unsent draft", priv<EditText>(a, "input").text.toString())
                val vm = priv<OfflineChatViewModel>(a, "vm")
                assertEquals(id, vm.chat.id)
                assertEquals(1, vm.chat.messages.size)
            }
        }
    }

    @Test fun online_recreate_keeps_draft_and_session() {
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_36a")
        ActivityScenario.launch<ChatActivity>(i).use { sc ->
            sc.onActivity { a -> priv<EditText>(a, "input").setText("draft for the agent") }
            sc.recreate()
            sc.onActivity { a ->
                assertEquals("draft for the agent", priv<EditText>(a, "input").text.toString())
                assertEquals("ses_36a", priv<ChatViewModel>(a, "vm").sessionId)
            }
        }
    }

    // ---------------------------------------------------------------- 3. process death

    @Test fun offline_process_death_marks_interrupted_answer_with_continue_and_retry() {
        val intent = Intent(App.instance, OfflineChatActivity::class.java)
        val c = Robolectric.buildActivity(OfflineChatActivity::class.java, intent).setup(); idle()
        val a = c.get()
        val vm = priv<OfflineChatViewModel>(a, "vm")
        vm.chat.messages += OfflineMessage("user", "q", "Why is the sky blue?")
        vm.chat.title = "Sky"
        OfflineChatStore.save(File(a.filesDir, OfflineChatActivity.CHATS_DIR), vm.chat)
        priv<EditText>(a, "input").setText("and at sunset?")
        vm.beginRun(vm.chat.id, "Why is the sky blue?")
        vm.progress("Sunlight is scattered by the air; blue light is scattered the most because")
        val b = Bundle()
        c.pause().stop().saveInstanceState(b).destroy()
        LiveRuns.clear() // the new process has no running stream
        val c2 = Robolectric.buildActivity(OfflineChatActivity::class.java, intent).setup(b); idle()
        val a2 = c2.get()
        val vm2 = priv<OfflineChatViewModel>(a2, "vm")
        assertTrue(vm2 !== vm)
        assertEquals(vm.chat.id, vm2.chat.id)
        assertEquals("and at sunset?", priv<EditText>(a2, "input").text.toString())
        assertNotNull(vm2.interrupted)
        val texts = all(a2.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.any { it.contains("blue light is scattered the most") })
        assertTrue(texts.any { it.contains(a2.getString(R.string.vm_interrupted_mark)) })
        assertEquals("Continue", a2.findViewById<TextView>(R.id.vm_continue_btn).text.toString())
        assertEquals("Retry", a2.findViewById<TextView>(R.id.vm_retry_btn).text.toString())
        assertEquals(View.VISIBLE, (a2.findViewById<View>(R.id.vm_continue_btn).parent.parent.parent as View).visibility)
    }

    @Test fun online_process_death_offers_continue_and_retry() {
        val intent = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_36b")
        val c = Robolectric.buildActivity(ChatActivity::class.java, intent).setup(); idle()
        val vm = priv<ChatViewModel>(c.get(), "vm")
        vm.beginRun("ses_36b", "Refactor the parser")
        priv<EditText>(c.get(), "input").setText("next step")
        val b = Bundle()
        c.pause().stop().saveInstanceState(b).destroy()
        LiveRuns.clear()
        App.hub.busySessions.clear()
        val a2 = Robolectric.buildActivity(ChatActivity::class.java, intent).setup(b).get(); idle()
        val vm2 = priv<ChatViewModel>(a2, "vm")
        assertEquals("ses_36b", vm2.sessionId)
        assertEquals("Refactor the parser", vm2.interrupted?.prompt)
        assertEquals("next step", priv<EditText>(a2, "input").text.toString())
        assertNotNull(a2.findViewById<View>(R.id.vm_continue_btn))
        assertNotNull(a2.findViewById<View>(R.id.vm_retry_btn))
    }

    @Test fun persian_strings_use_the_agent_word_and_both_languages_exist() {
        val fa = File("src/main/res/values/strings.xml").readText()
        val en = File("src/main/res/values-en/strings.xml").readText()
        for (k in listOf("vm_interrupted_title", "vm_interrupted_body", "vm_interrupted_online", "vm_interrupted_mark", "vm_continue", "vm_retry", "vm_continue_prompt")) {
            assertTrue(k, fa.contains("name=\"$k\"")); assertTrue(k, en.contains("name=\"$k\""))
        }
        assertTrue(fa.contains("<string name=\"vm_continue\">ادامه</string>"))
        assertTrue(fa.contains("<string name=\"vm_retry\">تلاش دوباره</string>"))
        assertTrue(Regex("name=\"vm_interrupted_online\">[^<]*عامل").containsMatchIn(fa))
    }
}
