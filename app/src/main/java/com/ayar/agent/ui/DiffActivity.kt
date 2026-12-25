package com.ayar.agent.ui

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.R
import com.ayar.agent.api.FileDiff
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Changed files of a session (unified diff per file, tap a file to expand). */
class DiffActivity : BaseActivity() {
    private val diffs = ArrayList<FileDiff>()
    private val expanded = HashSet<Int>()
    private lateinit var empty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.changes)
        val sid = intent.getStringExtra(ChatActivity.EXTRA_SESSION) ?: run { finish(); return }
        val root = vertical(this)
        // 2.4: built-in Linux → the file-level review (accept / revert each change) of this chat's project
        if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN && com.ayar.agent.App.server.runtime.isInstalled) {
            val dir = hub.settings.activeDirectory.ifBlank { com.ayar.agent.runtime.GuestSetup.PROJECTS }
            root.addView(mainAction(getString(R.string.review_open)) {
                startActivity(android.content.Intent(this, ReviewActivity::class.java).putExtra(ReviewActivity.EXTRA_DIR, dir))
            }, matchWrap().apply { setMargins(dp(12), dp(10), dp(12), dp(2)) })
        }
        empty = textView(getString(R.string.loading), 15f, R.color.muted).apply { setPadding(dp(24), dp(24), dp(24), dp(8)) }
        root.addView(empty, matchWrap())
        val list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@DiffActivity) }
        val adapter = Adapter()
        list.adapter = adapter
        root.addView(list, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        hub.scope.launch {
            try {
                diffs.clear(); diffs.addAll(hub.ensure().diff(sid))
                if (diffs.size == 1) expanded.add(0)
                adapter.notifyDataSetChanged()
                empty.text = getString(R.string.no_changes)
                empty.visibility = if (diffs.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                empty.text = describe(e)
            }
        }
    }

    private fun colored(patch: String): CharSequence = coloredPatch(patch)

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = diffs.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = vertical(parent.context, 12).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(10), dp(4), dp(10), dp(4)) }
                background = rounded(color(R.color.bubble_agent), 16, color(R.color.bubble_agent_border))
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val box = holder.itemView as android.widget.LinearLayout
            box.removeAllViews()
            val d = diffs[position]
            val status = when (d.status) {
                "added" -> getString(R.string.file_added)
                "deleted" -> getString(R.string.file_deleted)
                else -> getString(R.string.file_modified)
            }
            box.addView(ltrText(d.file, 14f, R.color.text).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
            box.addView(textView(status + "  " + Bidi.ltr("+${d.additions} −${d.deletions}"), 12f, R.color.muted))
            if (position in expanded && d.patch.isNotEmpty()) {
                val sc = HorizontalScrollView(this@DiffActivity)
                sc.addView(ltrText(colored(d.patch), 12f).apply { setHorizontallyScrolling(true); setTextIsSelectable(true) })
                box.addView(sc, matchWrap().apply { topMargin = dp(6) })
            }
            box.setOnClickListener {
                if (!expanded.add(position)) expanded.remove(position)
                notifyItemChanged(position)
            }
        }
    }
}

/** Unified diff with green/red/blue line backgrounds (git's and the snapshot review's). */
fun android.content.Context.coloredPatch(patch: String): CharSequence {
    val sb = SpannableStringBuilder()
    val add = color(R.color.diff_add)
    val del = color(R.color.diff_del)
    val hunk = color(R.color.diff_hunk)
    for (line in patch.lines()) {
        if (line.startsWith("Index:") || line.startsWith("====") || line.startsWith("diff ")) continue
        val s = sb.length
        sb.append(line).append('\n')
        val bg = when {
            line.startsWith("+++") || line.startsWith("---") -> null
            line.startsWith("@@") -> hunk
            line.startsWith("+") -> add
            line.startsWith("-") -> del
            else -> null
        }
        if (bg != null) sb.setSpan(BackgroundColorSpan(bg), s, sb.length - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return sb
}
