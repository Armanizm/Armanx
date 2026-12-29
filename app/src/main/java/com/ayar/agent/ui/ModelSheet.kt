package com.ayar.agent.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.R
import com.ayar.agent.api.ModelInfo
import com.ayar.agent.chat.ModelCatalog
import com.ayar.agent.chat.ModelCatalog.Row
import com.ayar.agent.chat.UsageMath
import com.ayar.agent.data.Settings
import com.ayar.agent.text.Bidi

/**
 * Bottom sheet for choosing the model: search, filter tabs (free first), recent and starred sections,
 * provider groups with context size. Stars and recents are saved in [Settings].
 */
class ModelSheet(
    private val act: Activity,
    private val settings: Settings,
    private val models: List<ModelInfo>,
    private val currentKey: String?,
    initialQuery: String = "",
    private val onPick: (ModelInfo?) -> Unit,
) {
    private val dialog = Dialog(act)
    private var filter = ModelCatalog.defaultFilter(models).let { f ->
        // keep the current non-free model visible when the sheet opens
        val cur = models.firstOrNull { it.key == currentKey }
        if (cur != null && !cur.free) ModelCatalog.Filter.ALL else f
    }
    private var query = initialQuery
    private val tabs = HashMap<ModelCatalog.Filter, TextView>()
    private val adapter = RowAdapter()
    private lateinit var empty: TextView

    fun show() {
        val ctx = act
        val root = vertical(ctx).apply {
            background = GradientDrawable().apply {
                setColor(ctx.color(R.color.surface))
                val r = ctx.dp(Tok.R_L).toFloat() // 3.5.1: sheets use the large radius of the scale
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
        }
        // drag handle look
        root.addView(View(ctx).apply { background = ctx.rounded(ctx.color(R.color.border), 3) },
            LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ctx.dp(6) })

        val head = horizontal(ctx)
        head.addView(ctx.textView(ctx.getString(R.string.model_sheet_title), 17f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(ctx.smallButton(ctx.getString(R.string.default_model)) { pick(null) })
        root.addView(head, matchWrap())

        val search = EditText(ctx).apply {
            hint = ctx.getString(R.string.search_models)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) { query = s?.toString() ?: ""; update() }
            })
        }
        root.addView(search, matchWrap())

        val tabRow = horizontal(ctx).apply { setPadding(0, ctx.dp(4), 0, ctx.dp(4)) }
        for ((f, label) in listOf(
            ModelCatalog.Filter.FREE to R.string.free,
            ModelCatalog.Filter.ALL to R.string.filter_all,
            ModelCatalog.Filter.STARRED to R.string.filter_starred,
        )) {
            val t = ctx.chip(ctx.getString(label)) { filter = f; update() }
            tabs[f] = t
            tabRow.addView(t, wrapWrap().apply { marginEnd = ctx.dp(6) })
        }
        root.addView(tabRow, matchWrap())

        val list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@ModelSheet.adapter
            itemAnimator = null
        }
        empty = ctx.textView(ctx.getString(R.string.no_models_match), 14f, R.color.muted).apply {
            textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(0, ctx.dp(24), 0, ctx.dp(24)); visibility = View.GONE
        }
        root.addView(empty, matchWrap())
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        // 2.3.1: never under the navigation bar or keyboard (insets are 0 where the system already keeps it clear)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val pb = root.paddingBottom
            root.setOnApplyWindowInsetsListener { v, ins ->
                val nav = ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                val ime = ins.getInsets(android.view.WindowInsets.Type.ime()).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, pb + InsetMath.bottomPadding(nav, ime))
                ins
            }
        }
        dialog.setContentView(root)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val h = (ctx.resources.displayMetrics.heightPixels * 0.82f).toInt()
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h)
            w.setGravity(Gravity.BOTTOM)
            w.setWindowAnimations(R.style.SheetAnimation) // 2.1: slides up / down (instant when animations are off)
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        update()
        dialog.show()
    }

    private fun update() {
        tabs.forEach { (f, t) -> act.styleChip(t, f == filter) }
        // 5.13: a provider hidden from afar leaves the picker (its saved key stays in Settings)
        val visible = com.ayar.agent.runtime.ProviderStatus.visibleModels(models, settings.providerStatusMap())
        val rows = ModelCatalog.arrange(visible, query, filter, settings.favoriteModels, settings.recentModels, currentKey)
        adapter.submitList(rows)
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun pick(m: ModelInfo?) {
        if (m != null) settings.recentModels = ModelCatalog.pushRecent(settings.recentModels, m.key)
        dialog.dismiss()
        onPick(m)
    }

    private fun contentKey(r: Row): String = when (r) {
        is Row.Header -> r.id
        is Row.Item -> r.id + r.starred + r.current
    }

    private inner class RowAdapter : ListAdapter<Row, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row) = contentKey(a) == contentKey(b)
    }) {
        override fun getItemViewType(position: Int) = if (getItem(position) is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            val v: View = if (viewType == 0) {
                ctx.textView("", 13f, R.color.accent, bold = true).apply { setPadding(ctx.dp(6), ctx.dp(12), ctx.dp(6), ctx.dp(4)) }
            } else {
                horizontal(ctx).apply {
                    setPadding(ctx.dp(4), ctx.dp(8), ctx.dp(4), ctx.dp(8))
                    isClickable = true; isFocusable = true
                    val star = ctx.textView("", 22f, R.color.accent).apply {
                        tag = "star"; gravity = Gravity.CENTER; setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
                        contentDescription = ctx.getString(R.string.star_desc)
                    }
                    val texts = vertical(ctx)
                    texts.addView(ctx.textView("", 15f).apply { tag = "name"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    texts.addView(ctx.textView("", 12f, R.color.muted).apply { tag = "sub"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(star, LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(44)))
                }
            }
            v.layoutParams = RecyclerView.LayoutParams(-1, -2)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ctx = holder.itemView.context
            when (val r = getItem(position)) {
                is Row.Header -> (holder.itemView as TextView).text = when (r.section) {
                    ModelCatalog.Section.RECENT -> ctx.getString(R.string.recent_models)
                    ModelCatalog.Section.STARRED -> ctx.getString(R.string.filter_starred)
                    ModelCatalog.Section.PROVIDER -> when {
                        r.title == com.ayar.agent.runtime.LocalLlm.PROVIDER_NAME -> ctx.getString(R.string.offline_provider_label)
                        r.title.equals(com.ayar.agent.runtime.Tars.PROVIDER_ID, true) -> ctx.getString(R.string.tars_section) // 4.2: «Tars · paid»
                        // 5.8: free providers by name, marked free; 5.13: degraded ones carry a badge;
                        // 5.14: the health dot and response time sit beside the provider while fresh
                        com.ayar.agent.runtime.FreeProviders.byId(r.title) != null ->
                            (if (settings.providerStatusMap()[r.title]?.status ==
                                com.ayar.agent.runtime.ProviderStatus.Status.DEGRADED)
                                ctx.getString(R.string.fp_section_degraded,
                                    com.ayar.agent.runtime.FreeProviders.byId(r.title)!!.displayName)
                            else ctx.getString(R.string.fp_section,
                                com.ayar.agent.runtime.FreeProviders.byId(r.title)!!.displayName)) +
                                healthBadge(r.title)
                        else -> Bidi.ltr(r.title)
                    }
                }
                is Row.Item -> {
                    val v = holder.itemView
                    val m = r.model
                    v.findViewWithTag<TextView>("name").text = modelTitle(m, r.current)
                    v.findViewWithTag<TextView>("sub").text = modelSubtitle(ctx, m)
                    v.findViewWithTag<TextView>("star").apply {
                        setLabel(if (r.starred) "★" else "☆")
                        setOnClickListener {
                            settings.favoriteModels = ModelCatalog.toggle(settings.favoriteModels, m.key)
                            update()
                        }
                    }
                    v.background = if (r.current) ctx.rounded(ctx.color(R.color.user_bubble), 10) else null
                    v.setOnClickListener { pick(m) }
                }
            }
        }
    }

    /** 5.14: « · 🟢 850ms» beside a free provider, while its health result is fresh. */
    private fun healthBadge(providerId: String): String {
        val entry = settings.providerHealthMap()[providerId]
        if (!com.ayar.agent.runtime.ProviderHealth.displayable(entry, System.currentTimeMillis())) return ""
        entry!!
        val dot = when (entry.level) {
            com.ayar.agent.runtime.ProviderHealth.Level.GREEN -> "🟢"
            com.ayar.agent.runtime.ProviderHealth.Level.YELLOW -> "🟡"
            com.ayar.agent.runtime.ProviderHealth.Level.RED -> "🔴"
        }
        val latency = if (entry.latencyMs < 1_000L) "${entry.latencyMs}ms"
            else String.format(java.util.Locale.US, "%.1fs", entry.latencyMs / 1_000.0)
        return " · " + dot + " " + Bidi.ltr(latency)
    }

    companion object {
        fun modelTitle(m: ModelInfo, current: Boolean): String = (if (current) "✓ " else "") + Bidi.ltr(com.ayar.agent.chat.ChatChrome.localSuffixless(m.name))

        fun modelSubtitle(ctx: android.content.Context, m: ModelInfo): String {
            val parts = ArrayList<String>()
            if (com.ayar.agent.runtime.LocalLlm.isLocalProvider(m.providerId)) {
                parts.add(ctx.getString(R.string.llm_on_phone))
                if (com.ayar.agent.runtime.LocalLlm.model(m.modelId)?.chatOnly == true) parts.add(ctx.getString(R.string.llm_badge_chat))
            } else if (m.free) parts.add(ctx.getString(R.string.free))
            if (m.contextLimit > 0) parts.add(ctx.getString(R.string.ctx_size, Bidi.ltr(UsageMath.formatTokens(m.contextLimit))))
            parts.add(Bidi.ltr(m.providerId + "/" + m.modelId))
            return parts.joinToString(" · ")
        }
    }
}
