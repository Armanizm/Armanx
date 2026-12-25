package com.ayar.agent.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentCommands
import com.ayar.agent.agent.WikiGrounding
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.launch

/**
 * 3.5.2 «منابع / Sources»: a small row under a wiki-grounded answer with the offline Wikipedia articles it used; a tap
 * opens the article in [WikiArticleActivity] (read from the ZIM inside the built-in Linux, no internet).
 */
object WikiUi {
    fun sourcesRow(a: Context, sources: List<WikiGrounding.Source>): View {
        val row = vertical(a).apply { tag = "wiki-sources"; setPadding(0, a.dp(10), 0, 0) }
        row.addView(a.textView(a.getString(R.string.wiki_sources), 12f, R.color.muted, bold = true), matchWrap())
        val flow = horizontal(a).apply { isBaselineAligned = false }
        val scroll = android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(flow) }
        for (s in sources) {
            // the article's language only when it differs from the app's («Honey bee · EN» in a Persian chat)
            val ui = a.resources.configuration.locales[0].language
            val label = Bidi.isolate(s.title) + (if (s.lang.isNotBlank() && s.lang != ui) " · " + s.lang.uppercase() else "")
            val chip = a.textView(label, 12.5f, R.color.accent).apply {
                tag = "wiki-source"
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(220)
                setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4))
                background = a.rounded(a.color(R.color.chip_bg), Tok.PILL, a.outline())
                contentDescription = a.getString(R.string.wiki_open_desc, s.title)
                isClickable = true; isFocusable = true
                setOnClickListener { open(a, s) }
            }
            chip.pressable()
            flow.addView(chip, wrapWrap().apply { marginEnd = a.dp(6); topMargin = a.dp(4) })
        }
        row.addView(scroll, matchWrap())
        return row
    }

    fun open(a: Context, s: WikiGrounding.Source) {
        a.startActivity(Intent(a, WikiArticleActivity::class.java)
            .putExtra(WikiArticleActivity.EXTRA_PATH, s.path).putExtra(WikiArticleActivity.EXTRA_TITLE, s.title))
    }
}

/** 3.5.2: offline Wikipedia article viewer (plain text of the article via `armanx-wiki --read`). */
class WikiArticleActivity : BaseActivity() {
    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TITLE = "title"
    }

    private lateinit var body: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE)?.ifBlank { null } ?: WikiGrounding.titleFromPath(path)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.wiki_viewer_sub, Bidi.ltr(path))).apply { textDirection = View.TEXT_DIRECTION_LOCALE }, matchWrap())
        progress = ProgressBar(this).apply { isIndeterminate = true }
        root.addView(progress, LinearLayout.LayoutParams(dp(32), dp(32)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(24) })
        body = textView("", 15f).apply {
            setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setLineSpacing(0f, 1.25f)
        }
        root.addView(body, matchWrap().apply { topMargin = dp(8) })
        setContentView(ScrollView(this).apply { addView(root) })
        load(path)
    }

    private fun load(path: String) {
        val tk = App.server.toolkit
        if (path.isBlank() || !tk.installed(com.ayar.agent.runtime.Toolkit.WIKI)) { show(getString(R.string.wiki_viewer_missing)); return }
        hub.scope.launch {
            val out = runCatching { tk.exec("ARMANX_WIKI_LINES=600 " + AgentCommands.wikiRead(path), cap = 300_000) }.getOrNull()
            if (isFinishing || isDestroyed) return@launch
            show(out?.takeIf { it.first == 0 && it.second.isNotBlank() }?.second ?: getString(R.string.wiki_viewer_failed))
        }
    }

    private fun show(text: String) { progress.visibility = View.GONE; body.text = text.trim() }
}
