package com.ayar.agent.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.share.ShareIntake
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/**
 * 4.4 «اشتراک با نوا» (Share to Nova), completed in 5.15: the share-sheet target for text, links, PDFs, images and
 * other files. The user picks a ready-made instruction (summarize / translate / explain / keep in memory), the chat
 * (online or offline) and a new or the current conversation; files are copied into the built-in Linux under
 * /root/armanx/inbox/<date>/ with size and count caps, and the chat opens with the composer filled in. Nothing is
 * sent by itself. Before setup is done the content waits on the phone ([SharePending]) instead of being lost.
 */
class ShareActivity : BaseActivity() {
    private lateinit var preview: android.widget.TextView
    private lateinit var open: android.widget.Button
    private var body = ""
    private var mode = ChatMode.ONLINE
    private var newChat = true
    private var action = ShareIntake.Action.NONE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.share_title)
        val shared = read(intent)
        if (shared.first.isEmpty) { Toast.makeText(this, R.string.share_nothing, Toast.LENGTH_LONG).show(); finish(); return }
        mode = hub.settings.chatMode
        val root = vertical(this, 20).apply { tag = "share-sheet" }
        root.addView(textView(getString(R.string.share_title), 20f, bold = true))
        root.addView(hint(getString(R.string.share_sub)), matchWrap().apply { topMargin = dp(4) })

        root.addView(sectionTitle(getString(R.string.share_action)), matchWrap().apply { topMargin = dp(16) })
        val actions = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; tag = "share-actions" }
        val actionIds = ShareIntake.Action.entries.associateWith { a ->
            RadioButton(this).apply {
                id = View.generateViewId(); tag = "share-action-${a.name.lowercase()}"; textSize = 15.5f
                text = getString(when (a) {
                    ShareIntake.Action.NONE -> R.string.share_action_none
                    ShareIntake.Action.SUMMARIZE -> R.string.share_action_summarize
                    ShareIntake.Action.TRANSLATE -> R.string.share_action_translate
                    ShareIntake.Action.EXPLAIN -> R.string.share_action_explain
                    ShareIntake.Action.REMEMBER -> R.string.share_action_remember
                })
            }.also { actions.addView(it) }.id
        }
        actions.check(actionIds.getValue(ShareIntake.Action.NONE))
        actions.setOnCheckedChangeListener { _, id ->
            action = actionIds.entries.firstOrNull { it.value == id }?.key ?: ShareIntake.Action.NONE
            refresh()
        }
        root.addView(actions, matchWrap())

        root.addView(sectionTitle(getString(R.string.share_send_to)), matchWrap().apply { topMargin = dp(16) })
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; tag = "share-mode" }
        val online = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_online); tag = "share-online"; textSize = 15.5f }
        val offline = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_offline); tag = "share-offline"; textSize = 15.5f }
        group.addView(online); group.addView(offline)
        group.check(if (mode == ChatMode.OFFLINE) offline.id else online.id)
        group.setOnCheckedChangeListener { _, id -> mode = if (id == offline.id) ChatMode.OFFLINE else ChatMode.ONLINE }
        root.addView(group, matchWrap())

        val dest = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL; tag = "share-dest" }
        val fresh = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_new_chat); tag = "share-new"; textSize = 15.5f }
        val current = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_current_chat); tag = "share-current"; textSize = 15.5f }
        dest.addView(fresh); dest.addView(current)
        dest.check(fresh.id)
        dest.setOnCheckedChangeListener { _, id -> newChat = id == fresh.id }
        root.addView(dest, matchWrap())

        root.addView(sectionTitle(getString(R.string.share_preview)), matchWrap().apply { topMargin = dp(16) })
        preview = textView(getString(if (shared.second.isEmpty()) R.string.share_nothing else R.string.share_copying), 14f).apply { tag = "share-preview" }
        root.addView(preview, matchWrap().apply { topMargin = dp(4) })
        open = mainAction(getString(R.string.share_open)) { go() }.apply { tag = "share-open"; isEnabled = false }
        root.addView(open, matchWrap().apply { topMargin = dp(20) })
        root.addView(android.widget.Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.cancel); tag = "share-cancel"; setOnClickListener { finish() }
        }, matchWrap())
        setContentView(ScrollView(this).apply { addView(root); isFillViewport = true })

        val text = shared.first.text
        if (shared.second.isEmpty()) show(ShareIntake.composer(text, emptyList(), ::hintFor))
        else Thread {
            val (files, note) = copy(shared.second, shared.first.items)
            runOnUiThread {
                if (!isFinishing) show(ShareIntake.composer(
                    listOfNotNull(text, note).joinToString("\n").ifBlank { null }, files, ::hintFor))
            }
        }.start()
    }

    private fun instruction(): String = getString(when (action) {
        ShareIntake.Action.NONE -> R.string.share_action_none
        ShareIntake.Action.SUMMARIZE -> R.string.share_do_summarize
        ShareIntake.Action.TRANSLATE -> R.string.share_do_translate
        ShareIntake.Action.EXPLAIN -> R.string.share_do_explain
        ShareIntake.Action.REMEMBER -> R.string.share_do_remember
    }).takeIf { action != ShareIntake.Action.NONE }.orEmpty()

    private fun draft(): String = ShareIntake.withAction(body, instruction())

    private fun refresh() { if (::preview.isInitialized) preview.text = draft().ifBlank { getString(R.string.share_nothing) } }

    private fun show(text: String) {
        body = text
        refresh()
        open.isEnabled = text.isNotBlank()
    }

    private fun go() {
        hub.settings.chatMode = mode // «last used» for the next share and the main chat
        if (!SharePending.ready(this) || draft().contains("{{pending:")) {
            // Setup is not done: keep the draft (files already wait in share-pending) and go finish setup.
            val st = hub.settings
            st.pendingShareDraft = draft()
            st.pendingShareOffline = mode == ChatMode.OFFLINE
            st.pendingShareNewChat = newChat
            Toast.makeText(this, R.string.share_pending_saved, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish(); return
        }
        val i = MainTabs.intent(this, mode).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (mode == ChatMode.OFFLINE) {
            if (newChat) i.putExtra(OfflineChatActivity.EXTRA_NEW_CHAT, true)
            i.putExtra(OfflineChatActivity.EXTRA_DRAFT, draft())
        } else {
            if (newChat) i.putExtra(ChatActivity.EXTRA_NEW_CHAT, true)
            i.putExtra(ChatActivity.EXTRA_DRAFT, draft())
        }
        startActivity(i)
        finish()
    }

    private fun hintFor(k: ShareIntake.Kind, many: Boolean): String = getString(when (k) {
        ShareIntake.Kind.IMAGE -> if (many) R.string.share_hint_images else R.string.share_hint_image
        ShareIntake.Kind.AUDIO -> if (many) R.string.share_hint_audios else R.string.share_hint_audio
        ShareIntake.Kind.VIDEO -> R.string.share_hint_video
        ShareIntake.Kind.PDF -> R.string.share_hint_pdf
        ShareIntake.Kind.TEXT -> R.string.share_hint_text
        ShareIntake.Kind.FILE -> if (many) R.string.share_hint_files else R.string.share_hint_file
    })

    /** The shared text and items, plus the content URIs of the items (only content://, never file://). */
    private fun read(i: Intent): Pair<ShareIntake.Shared, List<Uri>> {
        val uris = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        }
        if (uris.isEmpty()) i.clipData?.let { c -> for (n in 0 until c.itemCount) c.getItemAt(n).uri?.let { uris += it } }
        val ok = uris.filter { it.scheme == "content" }.distinct()
        val items = ok.map { u -> ShareIntake.Item(displayName(u), runCatching { contentResolver.getType(u) }.getOrNull() ?: i.type) }
        val text = ShareIntake.text(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
        return ShareIntake.Shared(text, items) to ok
    }

    private fun displayName(u: Uri): String? = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: u.lastPathSegment

    private fun sizeOf(u: Uri): Long? = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    /** Copy with a hard byte cap; false when the stream runs past it (the partial file is removed by the caller). */
    private fun copyCapped(inp: InputStream, out: OutputStream, cap: Long): Boolean {
        val buf = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val n = inp.read(buf); if (n < 0) return true
            total += n; if (total > cap) return false
            out.write(buf, 0, n)
        }
    }

    /**
     * Copies the accepted files into the guest inbox — or, before setup, into the app-private pending folder with
     * {{pending:<name>}} markers in the draft. Returns (path, kind) per copied file and a note about anything skipped.
     */
    private fun copy(uris: List<Uri>, items: List<ShareIntake.Item>): Pair<List<Pair<String, ShareIntake.Kind>>, String?> {
        val plan = ShareIntake.plan(items.mapIndexed { n, item -> ShareIntake.Sized(item, sizeOf(uris[n])) })
        val installed = App.server.runtime.isInstalled
        val dirPath = ShareIntake.inboxDir(LocalDate.now())
        val dir = if (installed) App.server.runtime.guest(dirPath).apply { mkdirs() } else SharePending.dir(this)
        val out = ArrayList<Pair<String, ShareIntake.Kind>>()
        var failed = 0
        for (n in plan.accepted) {
            val item = items[n]
            val name = ShareIntake.unique(ShareIntake.safeName(item.name, item.mime, n)) { File(dir, it).exists() }
            val ok = runCatching {
                contentResolver.openInputStream(uris[n])!!.use { inp ->
                    File(dir, name).outputStream().use { o -> copyCapped(inp, o, ShareIntake.MAX_FILE_BYTES) }
                }
            }.getOrDefault(false)
            if (ok) out += (if (installed) "$dirPath/$name" else "{{pending:$name}}") to ShareIntake.kindOf(item.name, item.mime)
            else { failed++; File(dir, name).delete() }
        }
        val notes = ArrayList<String>()
        if (plan.unsupported > 0) notes += getString(R.string.share_unsupported, plan.unsupported)
        if (plan.tooBig > 0) notes += getString(R.string.share_too_big, plan.tooBig)
        if (plan.overCount > 0) notes += getString(R.string.share_too_many, ShareIntake.MAX_FILES)
        if (failed > 0) notes += getString(R.string.share_failed, failed)
        if (!installed && out.isNotEmpty()) notes += getString(R.string.share_pending_note)
        return out to notes.joinToString("\n").ifBlank { null }
    }
}
