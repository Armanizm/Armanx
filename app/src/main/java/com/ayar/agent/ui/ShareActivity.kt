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
import java.time.LocalDate

/**
 * 4.4 «اشتراک با آرمانکس» (Share to Armanx): the share-sheet target for text, images, audio and other files. Files are
 * copied into the built-in Linux under /root/armanx/inbox/<date>/; the user picks the online or offline chat (default:
 * the last one used) and the new chat opens with the composer filled in. Nothing is sent by itself.
 */
class ShareActivity : BaseActivity() {
    private lateinit var preview: android.widget.TextView
    private lateinit var open: android.widget.Button
    private var draft = ""
    private var mode = ChatMode.ONLINE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.share_title)
        val shared = read(intent)
        if (shared.first.isEmpty) { Toast.makeText(this, R.string.share_nothing, Toast.LENGTH_LONG).show(); finish(); return }
        mode = hub.settings.chatMode
        val root = vertical(this, 20).apply { tag = "share-sheet" }
        root.addView(textView(getString(R.string.share_title), 20f, bold = true))
        root.addView(hint(getString(R.string.share_sub)), matchWrap().apply { topMargin = dp(4) })
        root.addView(sectionTitle(getString(R.string.share_send_to)), matchWrap().apply { topMargin = dp(16) })
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; tag = "share-mode" }
        val online = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_online); tag = "share-online"; textSize = 15.5f }
        val offline = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.share_offline); tag = "share-offline"; textSize = 15.5f }
        group.addView(online); group.addView(offline)
        group.check(if (mode == ChatMode.OFFLINE) offline.id else online.id)
        group.setOnCheckedChangeListener { _, id -> mode = if (id == offline.id) ChatMode.OFFLINE else ChatMode.ONLINE }
        root.addView(group, matchWrap())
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
            runOnUiThread { if (!isFinishing) show(ShareIntake.composer(listOfNotNull(text, note).joinToString("\n").ifBlank { null }, files, ::hintFor)) }
        }.start()
    }

    private fun show(text: String) {
        draft = text
        preview.text = text.ifBlank { getString(R.string.share_nothing) }
        open.isEnabled = text.isNotBlank()
    }

    private fun go() {
        hub.settings.chatMode = mode // «last used» for the next share and the main chat
        val i = MainTabs.intent(this, mode).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (mode == ChatMode.OFFLINE) i.putExtra(OfflineChatActivity.EXTRA_NEW_CHAT, true).putExtra(OfflineChatActivity.EXTRA_DRAFT, draft)
        else i.putExtra(ChatActivity.EXTRA_DRAFT, draft)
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

    /** Copies into the guest inbox; returns (guest path, kind) per copied file and a note when something was skipped. */
    private fun copy(uris: List<Uri>, items: List<ShareIntake.Item>): Pair<List<Pair<String, ShareIntake.Kind>>, String?> {
        val rt = App.server.runtime
        if (!rt.isInstalled) return emptyList<Pair<String, ShareIntake.Kind>>() to getString(R.string.share_no_linux)
        val dirPath = ShareIntake.inboxDir(LocalDate.now())
        val dir = rt.guest(dirPath).apply { mkdirs() }
        val out = ArrayList<Pair<String, ShareIntake.Kind>>()
        var failed = 0
        uris.forEachIndexed { n, u ->
            val item = items[n]
            val name = ShareIntake.unique(ShareIntake.safeName(item.name, item.mime, n)) { File(dir, it).exists() }
            val ok = runCatching {
                contentResolver.openInputStream(u)!!.use { inp -> File(dir, name).outputStream().use { o -> inp.copyTo(o) } }
            }.isSuccess
            if (ok) out += "$dirPath/$name" to ShareIntake.kindOf(item.name, item.mime) else { failed++; File(dir, name).delete() }
        }
        return out to (if (failed > 0) getString(R.string.share_failed, failed) else null)
    }
}
