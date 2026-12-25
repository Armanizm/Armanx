package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.R
import com.ayar.agent.files.ChangedFile
import com.ayar.agent.files.GitReview
import com.ayar.agent.files.ReviewStore
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 2.4 «بازبینی تغییرها»: what the agent changed in a project folder, file by file, with «پذیرفتن» (keep it) and
 * «برگرداندن» (undo it). Git projects: working tree vs index (accept = git add, revert = restore from the index).
 * Other projects: the snapshot taken before the agent's first prompt there.
 */
class ReviewActivity : BaseActivity() {
    private lateinit var dir: String
    private val files = ArrayList<ChangedFile>()
    private val gitEntries = HashMap<String, GitReview.Entry>()
    private var gitMode = false
    private val expanded = HashSet<String>()
    private lateinit var header: TextView
    private lateinit var actions: LinearLayout
    private lateinit var list: RecyclerView
    private val adapter = Adapter()
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.review_title)
        dir = intent.getStringExtra(EXTRA_DIR) ?: run { finish(); return }
        val root = vertical(this)
        val top = vertical(this, 12)
        top.addView(ltrText(dir, 12.5f, R.color.muted), matchWrap())
        header = textView(getString(R.string.loading), 14.5f).apply { setPadding(0, dp(6), 0, dp(4)) }
        top.addView(header, matchWrap())
        actions = horizontal(this)
        top.addView(actions, matchWrap())
        root.addView(top, matchWrap())
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ReviewActivity)
            adapter = this@ReviewActivity.adapter
            clipToPadding = false
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        load()
    }

    private fun load() {
        hub.scope.launch {
            busy = true
            header.text = getString(R.string.loading)
            actions.removeAllViews()
            try {
                when (val r = ReviewStore.load(dir)) {
                    is ReviewStore.Result.Git -> {
                        gitMode = true
                        gitEntries.clear(); r.entries.forEach { gitEntries[it.path] = it }
                        show(r.files, getString(R.string.review_git_mode))
                    }
                    is ReviewStore.Result.Snapshot -> {
                        gitMode = false
                        if (r.takenAt == null) showNoSnapshot()
                        else show(r.files, getString(R.string.review_snapshot_mode,
                            android.text.format.DateUtils.getRelativeTimeSpanString(r.takenAt)))
                    }
                    is ReviewStore.Result.Failed -> { files.clear(); adapter.notifyDataSetChanged(); header.text = getString(R.string.review_failed, r.message) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                header.text = describe(e)
            } finally {
                busy = false
            }
        }
    }

    private fun show(changed: List<ChangedFile>, mode: String) {
        files.clear(); files.addAll(changed)
        if (files.size == 1) expanded += files[0].path
        @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged()
        header.text = if (files.isEmpty()) getString(R.string.review_none) + "\n" + mode
        else resources.getQuantityString(R.plurals.review_count, files.size, files.size) + "\n" + mode
        actions.removeAllViews()
        if (files.isNotEmpty()) {
            actions.addView(chip(getString(R.string.review_accept_all)) { acceptAll() }, wrapWrap().apply { marginEnd = dp(8); topMargin = dp(6) })
            actions.addView(chip(getString(R.string.review_revert_all)) { revertAll() }, wrapWrap().apply { topMargin = dp(6) })
        }
        actions.addView(chip("⟳") { load() }.apply { contentDescription = getString(R.string.refresh) },
            wrapWrap().apply { marginStart = dp(8); topMargin = dp(6) })
    }

    private fun showNoSnapshot() {
        files.clear()
        @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged()
        header.text = getString(R.string.review_no_snapshot)
        actions.removeAllViews()
        actions.addView(chip(getString(R.string.review_take_snapshot)) {
            hub.scope.launch { ReviewStore.takeSnapshot(dir); load() }
        }, wrapWrap().apply { topMargin = dp(6) })
    }

    private fun accept(f: ChangedFile) {
        if (busy) return
        hub.scope.launch {
            busy = true
            val ok = ReviewStore.accept(dir, f, gitEntries[f.path].takeIf { gitMode })
            busy = false
            if (!ok) android.widget.Toast.makeText(this@ReviewActivity, R.string.review_action_failed, android.widget.Toast.LENGTH_SHORT).show()
            load()
        }
    }

    private fun revert(f: ChangedFile, ask: Boolean = true) {
        if (busy) return
        if (ask) {
            val msg = if (f.status == ChangedFile.Status.ADDED || f.status == ChangedFile.Status.UNTRACKED) R.string.review_revert_new_confirm else R.string.review_revert_confirm
            AlertDialog.Builder(this).setTitle(f.path).setMessage(msg)
                .setPositiveButton(R.string.review_revert) { _, _ -> revert(f, ask = false) }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        hub.scope.launch {
            busy = true
            val ok = ReviewStore.revert(dir, f, gitEntries[f.path].takeIf { gitMode })
            busy = false
            if (!ok) android.widget.Toast.makeText(this@ReviewActivity, R.string.review_action_failed, android.widget.Toast.LENGTH_SHORT).show()
            load()
        }
    }

    private fun acceptAll() {
        if (busy) return
        hub.scope.launch {
            busy = true
            files.toList().forEach { ReviewStore.accept(dir, it, gitEntries[it.path].takeIf { gitMode }) }
            busy = false
            android.widget.Toast.makeText(this@ReviewActivity, R.string.review_all_accepted, android.widget.Toast.LENGTH_SHORT).show()
            load()
        }
    }

    private fun revertAll() {
        if (busy) return
        AlertDialog.Builder(this).setTitle(R.string.review_revert_all).setMessage(resources.getQuantityString(R.plurals.review_revert_all_confirm, files.size, files.size))
            .setPositiveButton(R.string.review_revert) { _, _ ->
                hub.scope.launch {
                    busy = true
                    files.filter { it.revertible }.forEach { ReviewStore.revert(dir, it, gitEntries[it.path].takeIf { gitMode }) }
                    busy = false
                    load()
                }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun statusLabel(s: ChangedFile.Status) = getString(when (s) {
        ChangedFile.Status.ADDED, ChangedFile.Status.UNTRACKED -> R.string.file_added
        ChangedFile.Status.DELETED -> R.string.file_deleted
        ChangedFile.Status.RENAMED -> R.string.review_renamed
        ChangedFile.Status.MODIFIED -> R.string.file_modified
    })

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = files.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = card().apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(6), dp(12), dp(6)) }
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val box = holder.itemView as LinearLayout
            box.removeAllViews()
            val f = files[position]
            box.addView(ltrText(f.path, 14f, R.color.text).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }, matchWrap())
            val counts = if (f.additions + f.deletions > 0) "  " + Bidi.ltr("+${f.additions} −${f.deletions}") else ""
            box.addView(textView(statusLabel(f.status) + counts, 12.5f, R.color.muted), matchWrap())
            if (f.path in expanded) {
                if (f.patch.isNotEmpty()) {
                    val sc = HorizontalScrollView(this@ReviewActivity).apply { background = rounded(color(R.color.code_bg), 12) }
                    sc.addView(ltrText(coloredPatch(f.patch), 12f).apply {
                        setHorizontallyScrolling(true); setTextIsSelectable(true); setPadding(dp(10), dp(8), dp(10), dp(8))
                    })
                    box.addView(sc, matchWrap().apply { topMargin = dp(8) })
                } else box.addView(hint(getString(R.string.review_no_text_diff)), matchWrap().apply { topMargin = dp(6) })
            }
            val row = horizontal(this@ReviewActivity).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
            row.addView(View(this@ReviewActivity), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(smallButton(getString(R.string.review_accept)) { accept(f) })
            if (f.revertible) row.addView(smallButton(getString(R.string.review_revert)) { revert(f) }.apply { setTextColor(color(R.color.error_text)) })
            if (f.status != ChangedFile.Status.DELETED) row.addView(smallButton(getString(R.string.files_open)) { openFile(f) })
            box.addView(row, matchWrap().apply { topMargin = dp(4) })
            box.setOnClickListener {
                if (!expanded.add(f.path)) expanded.remove(f.path)
                notifyItemChanged(holder.bindingAdapterPosition)
            }
        }
    }

    private fun openFile(f: ChangedFile) {
        val host = ReviewStore.hostFor(dir.trimEnd('/') + "/" + f.path) ?: return
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_FILE, host.absolutePath))
    }

    override fun onRestart() {
        super.onRestart()
        load()
    }

    companion object {
        /** Linux path of the project folder. */
        const val EXTRA_DIR = "dir"
    }
}
