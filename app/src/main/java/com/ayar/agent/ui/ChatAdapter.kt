package com.ayar.agent.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.R
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.ChatItem
import com.ayar.agent.chat.ChatLook
import com.ayar.agent.chat.ChatState
import com.ayar.agent.chat.DisplayRow
import com.ayar.agent.chat.LiveBlock
import com.ayar.agent.chat.ToolGrouping
import com.ayar.agent.chat.StepTimeline
import com.ayar.agent.text.Bidi
import com.ayar.agent.text.Markdown
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Chat list over [ChatState], drawn like a messenger (2.1): the user's bubbles on the right in the accent colour,
 * the agent's answers in left bubbles next to the Armanx avatar, consecutive messages grouped, small times, an
 * animated typing indicator and a live "what I'm doing now" card while a tool runs.
 *
 * Rows are [DisplayRow]s from [ChatLook.rows]. Updates go through DiffUtil. While an answer streams, the row's views
 * are updated in place (same structure ⇒ only the text changes), so the bubble grows without being rebuilt.
 */
@android.annotation.SuppressLint("RtlHardcoded") // agent left / user right on purpose (requested messenger layout)
class ChatAdapter(private val state: ChatState, private val cb: Callbacks, private val textScale: Float = 1f) : RecyclerView.Adapter<ChatAdapter.Holder>() {
    interface Callbacks {
        fun onPermission(req: PermissionReq, decision: PermissionDecision)
        fun onNewSession()
        fun onSwitchModel()
        fun onCompact()
        fun onCopyText(text: CharSequence)
        /** 3.4: the list is about to change while a text selection is active (finish the selection toolbar). */
        fun onBeforeListUpdate() {}
    }

    class Holder(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        var renderedKey: Int = 0
        var rowId: String? = null
        /** Structure signature of an agent bubble; equal ⇒ [updaters] can refresh the text in place. */
        var structure: String? = null
        var updaters: List<(Markdown.Segment) -> Unit> = emptyList()
    }

    /** Chat text size (Settings → font size). */
    private fun sp(base: Float) = base * textScale

    private var rows: List<DisplayRow> = emptyList()
    private var looks: List<ChatLook.RowLook> = emptyList()
    private var keys: IntArray = IntArray(0)
    private val expandedGroups = HashSet<String>()
    private val expandedItems = HashSet<String>()
    private val expandedSteps = HashSet<String>()

    /** Rows already shown once: only rows that arrive later get the entry animation. */
    private val seen = HashSet<String>()
    private var animateNew = false
    /** When each running tool was first seen (for the live card's elapsed time). */
    private val toolStart = HashMap<String, Long>()

    // 3.4: no stable ids. DiffUtil already tells RecyclerView exactly what changed; stable ids + a row whose TextView
    // holds a selection (transient state) let RecyclerView re-attach a holder that was never detached (crash on 3.3).
    init { setHasStableIds(false) }

    /** 3.4: a row with an active selection cannot be recycled by default; clear it and let RecyclerView recycle. */
    override fun onFailedToRecycleView(holder: Holder): Boolean { TextSelections.clear(holder.box); return true }
    override fun onViewRecycled(holder: Holder) { TextSelections.clear(holder.box) }
    override fun onViewDetachedFromWindow(holder: Holder) { TextSelections.clear(holder.box) }

    val rowCount: Int get() = rows.size

    /** After loading history: everything currently in the list counts as seen; later rows animate in. */
    fun markAllSeen() {
        rows.forEach { seen.add(it.id) }
        animateNew = true
    }

    /** 3.0.1: immutable copy of the items the current [rows] were computed from (the live list is never read here). */
    private var items: List<ChatItem> = emptyList()
    private var types: IntArray = IntArray(0)
    private var rowKeys: List<String> = emptyList()
    private var ids: LongArray = LongArray(0)
    private val rowIds = com.ayar.agent.chat.RowIds()
    private var recycler: RecyclerView? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var refreshPosted = false

    override fun onAttachedToRecyclerView(rv: RecyclerView) { recycler = rv }
    override fun onDetachedFromRecyclerView(rv: RecyclerView) { if (recycler === rv) recycler = null }

    /** Recomputes rows from the state and dispatches only the real changes (main thread, never during a layout pass). */
    fun refresh() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper() || recycler?.isComputingLayout == true) {
            if (!refreshPosted) { refreshPosted = true; mainHandler.post { refreshPosted = false; refresh() } }
            return
        }
        val snap = com.ayar.agent.chat.ChatRows.snapshot(state.items, state.busy)
        val newRows = snap.rows
        val newItems = snap.items
        val newLooks = ChatLook.looks(newRows, newItems)
        val newKeys = IntArray(newRows.size) { renderKey(newRows[it], newLooks[it], newItems) * 31 + novaStateForRow(newRows[it], newItems).ordinal }
        (newRows.lastOrNull() as? DisplayRow.Working)?.let { w -> toolStart.getOrPut(w.key) { System.currentTimeMillis() } }
        val oldKeys = keys
        val oldRowKeys = rowKeys
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldRowKeys.size
            override fun getNewListSize() = snap.keys.size
            override fun areItemsTheSame(o: Int, n: Int) = oldRowKeys[o] == snap.keys[n]
            override fun areContentsTheSame(o: Int, n: Int) = oldKeys[o] == newKeys[n]
        }, false)
        rows = newRows
        items = newItems
        looks = newLooks
        keys = newKeys
        types = snap.types
        rowKeys = snap.keys
        ids = rowIds.assign(snap.keys)
        // 3.4: never change rows under an active text selection (transient state): clear it and close its toolbar first
        val changed = oldRowKeys != snap.keys || !oldKeys.contentEquals(newKeys)
        if (changed) recycler?.let { rv -> if (TextSelections.active(rv)) { runCatching { cb.onBeforeListUpdate() }; TextSelections.clear(rv) } }
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemId(position: Int): Long = ids[position]
    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = types[position]

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val box = vertical(parent.context)
        box.layoutParams = RecyclerView.LayoutParams(-1, -2)
        return Holder(box)
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val row = rows[position]
        val look = looks[position]
        val key = keys[position]
        if (h.renderedKey == key && h.box.childCount > 0 && h.rowId == row.id) return
        // streaming: same agent bubble, same structure ⇒ just update the text views
        if (row is DisplayRow.Single && h.rowId == row.id && h.box.childCount > 0) {
            val item = items[row.index]
            if (item is ChatItem.Assistant && h.structure != null && h.structure == structureOf(item, look, novaStateForRow(row, items))) {
                val segs = Markdown.segments(item.shownAnswer)
                if (segs.size == h.updaters.size) {
                    segs.forEachIndexed { i, s -> h.updaters[i](s) }
                    h.renderedKey = key
                    return
                }
            }
        }
        h.renderedKey = key
        h.rowId = row.id
        h.structure = null
        h.updaters = emptyList()
        // 3.4 root cause of «Called attach on a child which is not detached» (reproduced in ChatSelectionStreamTest):
        // the holder's own ViewPropertyAnimator belongs to the ItemAnimator (move / add / change). Cancelling it here,
        // while a rebind runs inside a layout pass and the holder sits tmp-detached in the scrap, fired the animator's
        // finish callback, which removes the "detached" view (RecyclerView.removeDetachedView clears FLAG_TMP_DETACHED)
        // although the holder is still in the scrap list; the next fill re-attached it → crash. Never touch
        // h.box.animate() / alpha / translation here; the entrance animation only animates the row's content.
        TextSelections.clear(h.box) // 3.4: a selected TextView must not be removed while it holds transient state
        h.box.removeAllViews()
        h.box.setOnLongClickListener(null)
        h.box.isLongClickable = false
        h.box.setPadding(0, 0, 0, 0)
        val ctx = h.box.context
        when (row) {
            is DisplayRow.ToolGroup -> agentRow(ctx, h.box, look, bubble = false, nova = novaStateForRow(row, items)) { col -> bindGroup(ctx, col, row) }
            is DisplayRow.Typing -> agentRow(ctx, h.box, look, bubble = false, nova = NovaState.THINKING) { col -> col.addView(typingBubble(ctx), wrapWrap()) }
            is DisplayRow.Working -> agentRow(ctx, h.box, look, bubble = false, nova = NovaState.WORKING) { col -> col.addView(workingCard(ctx, row), matchWrap()) }
            is DisplayRow.Single -> when (val item = items[row.index]) {
                is ChatItem.User -> bindUser(ctx, h.box, item, look)
                is ChatItem.Assistant -> {
                    agentRow(ctx, h.box, look, bubble = item.shownAnswer.isNotEmpty(), time = item.time, nova = novaStateForRow(row, items)) { col -> h.updaters = bindAssistant(ctx, h.box, col, item) }
                    h.structure = structureOf(item, look, novaStateForRow(row, items))
                }
                is ChatItem.Permission -> bindPermission(ctx, h.box, item)
                is ChatItem.Error -> bindError(ctx, h.box, item)
                is ChatItem.Notice -> bindNotice(ctx, h.box, item)
            }
        }
        if (row.id !in seen) {
            seen.add(row.id)
            if (animateNew && Motion.enabled()) {
                // animate the row's content, not the holder: RecyclerView's item animator owns the holder's alpha
                val v = h.box.getChildAt(0) ?: h.box
                // 3.1: a little longer and softer (fade + 12dp glide + 98 % → 100 % scale)
                v.alpha = 0f
                v.translationY = ctx.dp(12).toFloat()
                v.scaleX = 0.98f; v.scaleY = 0.98f
                v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(260)
                    .setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
    }

    // ---- fingerprints (so unchanged rows are not rebuilt while streaming) ----

    private fun blockKey(owner: String, b: LiveBlock): Int {
        var k = b.key.hashCode()
        k = k * 31 + b.text.length
        k = k * 31 + b.toolStatus.ordinal
        k = k * 31 + (b.toolOutput?.length ?: 0) + (b.toolInput?.length ?: 0) + (b.toolName?.hashCode() ?: 0)
        k = k * 31 + if (stepKey(owner, b) in expandedSteps) 1 else 0
        k = k * 31 + b.durationMs.hashCode()
        return k
    }

    private fun itemKey(item: ChatItem): Int = when (item) {
        is ChatItem.Assistant -> {
            var k = item.stableId.hashCode() * 31 + if (item.stableId in expandedItems) 1 else 0
            k = k * 31 + tlSig(item.stableId)
            for (b in item.blocks) k = k * 31 + blockKey(item.stableId, b)
            k
        }
        is ChatItem.Permission -> item.stableId.hashCode() * 31 + (item.answered?.ordinal ?: -1)
        else -> item.hashCode()
    }

    private fun renderKey(r: DisplayRow, look: ChatLook.RowLook, items: List<ChatItem>): Int = look.hashCode() * 31 + when (r) {
        is DisplayRow.Single -> itemKey(items[r.index])
        is DisplayRow.ToolGroup -> {
            var k = r.id.hashCode() * 31 + (if (r.id in expandedGroups) 1 else 0) + tlSig(r.id) * 7
            for (i in r.indices) k = k * 31 + itemKey(items[i])
            k
        }
        is DisplayRow.Typing -> 1
        is DisplayRow.Working -> r.hashCode()
    }

    /** Everything about an agent bubble except the answer's text: steps, expansion, segment kinds, grouping. */
    private fun structureOf(item: ChatItem.Assistant, look: ChatLook.RowLook, nova: NovaState): String {
        val sb = StringBuilder()
        sb.append(look.first).append(look.last).append(nova.ordinal).append(item.stableId in expandedItems).append(tlSig(item.stableId))
        for (b in item.steps) sb.append('|').append(blockKey(item.stableId, b))
        sb.append('#')
        for (s in Markdown.segments(item.shownAnswer)) sb.append(when (s) {
            is Markdown.Segment.Prose -> 'p'
            is Markdown.Segment.Code -> 'c'
            is Markdown.Segment.Table -> 't' + s.rows.size.toString() + "x" + s.header.size // tables rebuild when they grow
        })
        return sb.toString()
    }

    private fun stepKey(owner: String, b: LiveBlock) = owner + "|" + b.key

    private fun toggle(set: HashSet<String>, key: String) {
        if (!set.remove(key)) set.add(key)
        refresh()
    }

    /** Nova's face for a row: thinking/working while the run is live, success/error at its end, idle in history. */
    private fun novaStateForRow(row: DisplayRow, items: List<ChatItem>): NovaState = when (row) {
        is DisplayRow.Typing -> NovaState.THINKING
        is DisplayRow.Working -> NovaState.WORKING
        is DisplayRow.ToolGroup -> {
            val blocks = row.indices.flatMap { (items[it] as? ChatItem.Assistant)?.blocks.orEmpty() }
            novaStateFor(state.busy, row.indices.lastOrNull() == items.lastIndex,
                blocks.any { ToolGrouping.isRunning(it) },
                blocks.any { it.kind == LiveBlock.Kind.TOOL && it.toolStatus == ToolStatus.ERROR }, hasAnswer = false)
        }
        is DisplayRow.Single -> when (val item = items.getOrNull(row.index)) {
            is ChatItem.Assistant -> novaStateFor(state.busy, row.index == items.lastIndex,
                item.blocks.any { ToolGrouping.isRunning(it) },
                item.blocks.any { it.kind == LiveBlock.Kind.TOOL && it.toolStatus == ToolStatus.ERROR },
                item.shownAnswer.isNotEmpty())
            is ChatItem.Error -> NovaState.ERROR
            else -> NovaState.IDLE
        }
    }

    // ---- messenger frame ----

    private fun timeText(ctx: Context, t: Long): String? {
        if (t <= 0) return null
        val loc = ctx.resources.configuration.locales[0]
        return SimpleDateFormat("HH:mm", loc).format(Date(t))
    }

    private fun timeView(ctx: Context, t: Long, endAligned: Boolean): View? {
        val s = timeText(ctx, t) ?: return null
        return ctx.textView(s, 10.5f, R.color.muted).apply {
            setPadding(ctx.dp(6), ctx.dp(2), ctx.dp(6), 0)
            gravity = if (endAligned) Gravity.RIGHT else Gravity.LEFT
            textAlignment = View.TEXT_ALIGNMENT_GRAVITY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun bubbleBg(ctx: Context, side: ChatLook.Side, look: ChatLook.RowLook): GradientDrawable = GradientDrawable().apply {
        cornerRadii = ChatLook.radii(side, rtl = false, first = look.first, last = look.last, big = ctx.dp(24).toFloat(), small = ctx.dp(8).toFloat())
        // 3.1 (Hark-like): the user's bubble is a soft solid tint (bubble_user_text ≥ 4.5:1), the agent's a frosted
        // white/translucent card with a hairline edge over the gradient canvas
        if (side == ChatLook.Side.USER) setColor(ctx.color(R.color.bubble_user))
        else { setColor(ctx.color(R.color.bubble_agent)); setStroke(ctx.dp(1).coerceAtLeast(1) / 2 + 1, ctx.color(R.color.bubble_agent_border)) }
    }

    /** Nova as the agent avatar: circular clip (see [NovaView]), face from the run's real status. */
    private fun avatar(ctx: Context, nova: NovaState): View = NovaView(ctx, circular = true, animate = nova == NovaState.THINKING || nova == NovaState.WORKING).apply {
        setState(nova)
        glow(R.color.grad_mid, 2)
    }

    /**
     * Agent row: avatar column (Nova on the first row of a run, empty space after) + content column. With [bubble]
     * the content sits in a rounded card; tool summaries, typing dots and the live card draw their own.
     * The row is laid out left-to-right on purpose (agent left, user right, as asked), while the content column keeps
     * the app's direction so Persian text, buttons and lists still read right-to-left.
     */
    private fun agentRow(ctx: Context, box: LinearLayout, look: ChatLook.RowLook, bubble: Boolean, time: Long = 0L, nova: NovaState = NovaState.IDLE, fill: (LinearLayout) -> Unit) {
        val row = horizontal(ctx).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.TOP
            setPadding(ctx.dp(8), ctx.dp(if (look.first) 8 else 2), ctx.dp(28), ctx.dp(if (look.last) 4 else 1))
        }
        val size = ctx.dp(30)
        if (look.avatar) row.addView(avatar(ctx, nova), LinearLayout.LayoutParams(size, size).apply { marginEnd = ctx.dp(6); topMargin = ctx.dp(2) })
        else row.addView(View(ctx), LinearLayout.LayoutParams(size, 1).apply { marginEnd = ctx.dp(6) })
        val col = vertical(ctx).apply { layoutDirection = View.LAYOUT_DIRECTION_LOCALE }
        if (bubble) {
            col.background = bubbleBg(ctx, ChatLook.Side.AGENT, look)
            col.setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(10))
            col.elevation = 0f // 3.1: flat frosted card (hairline edge), no shadow
        }
        fill(col)
        val outer = vertical(ctx).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        outer.addView(col, matchWrap())
        if (look.time) timeView(ctx, time, endAligned = false)?.let { outer.addView(it, matchWrap()) }
        row.addView(outer, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row, matchWrap())
    }

    // ---- rows ----

    private fun bindUser(ctx: Context, box: LinearLayout, item: ChatItem.User, look: ChatLook.RowLook) {
        val rtl = Bidi.isMostlyRtl(item.text)
        val wrap = vertical(ctx).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.RIGHT
            setPadding(ctx.dp(56), ctx.dp(if (look.first) 8 else 2), ctx.dp(10), ctx.dp(if (look.last) 4 else 1))
        }
        val t = ctx.textView(item.text, sp(15f), R.color.bubble_user_text).apply {
            background = bubbleBg(ctx, ChatLook.Side.USER, look)
            setPadding(ctx.dp(14), ctx.dp(9), ctx.dp(14), ctx.dp(10))
            textDirection = if (rtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_FIRST_STRONG
            setLinkTextColor(ctx.color(R.color.bubble_user_text))
            setOnLongClickListener { cb.onCopyText(item.text); true }
        }
        wrap.addView(t, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.RIGHT; bottomMargin = ctx.dp(1) })
        if (look.time) timeView(ctx, item.time, endAligned = true)?.let { wrap.addView(it, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.RIGHT }) }
        box.addView(wrap, matchWrap())
    }

    /** Three dots that rise and fade in turn (static when the system turned animations off). */
    private fun typingBubble(ctx: Context): View {
        val bubble = horizontal(ctx).apply {
            background = ctx.rounded(ctx.color(R.color.bubble_agent), 999, ctx.color(R.color.bubble_agent_border)) // 3.1 pill
            setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
            elevation = 0f
            contentDescription = ctx.getString(R.string.typing_desc)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val dots = (0 until 3).map {
            View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ctx.color(R.color.muted)) } }
                .also { d -> bubble.addView(d, LinearLayout.LayoutParams(ctx.dp(7), ctx.dp(7)).apply { marginEnd = if (it < 2) ctx.dp(5) else 0 }) }
        }
        if (Motion.enabled()) {
            val anim = ValueAnimator.ofFloat(0f, 3f).apply {
                duration = 1100; repeatCount = ValueAnimator.INFINITE; interpolator = null
                addUpdateListener { a ->
                    val v = a.animatedValue as Float
                    dots.forEachIndexed { i, d ->
                        val phase = ((v - i * 0.35f) % 3f + 3f) % 3f
                        val k = if (phase < 1f) kotlin.math.sin(phase * Math.PI).toFloat() else 0f
                        d.translationY = -ctx.dp(4) * k
                        d.alpha = 0.35f + 0.65f * k
                    }
                }
            }
            bubble.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = anim.start()
                override fun onViewDetachedFromWindow(v: View) = anim.cancel()
            })
        }
        return bubble
    }

    private fun workTitle(ctx: Context, k: ChatLook.WorkKind): String = ctx.getString(when (k) {
        ChatLook.WorkKind.COMMAND -> R.string.work_command
        ChatLook.WorkKind.BUILD -> R.string.work_build
        ChatLook.WorkKind.INSTALL -> R.string.work_install
        ChatLook.WorkKind.EDIT -> R.string.work_edit
        ChatLook.WorkKind.READ -> R.string.work_read
        ChatLook.WorkKind.SEARCH -> R.string.work_search
        ChatLook.WorkKind.WEB -> R.string.work_web
        ChatLook.WorkKind.TODO -> R.string.work_todo
        ChatLook.WorkKind.TASK -> R.string.work_task
        ChatLook.WorkKind.OTHER -> R.string.work_other
    })

    /** Live card: spinner, what is happening, the command/file, elapsed time and a moving progress line. */
    private fun workingCard(ctx: Context, w: DisplayRow.Working): View {
        val card = vertical(ctx).apply {
            background = ctx.rounded(ctx.color(R.color.bubble_agent), 22, ctx.color(R.color.accent_soft))
            elevation = 0f
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val top = horizontal(ctx)
        top.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(ctx.color(R.color.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(18)).apply { marginEnd = ctx.dp(8) })
        val title = workTitle(ctx, w.kind)
        top.addView(ctx.textView(title, sp(14f), R.color.text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, -2, 1f))
        val clock = ctx.textView("", 12f, R.color.muted).apply { typeface = android.graphics.Typeface.MONOSPACE; textDirection = View.TEXT_DIRECTION_LTR }
        top.addView(clock, wrapWrap())
        card.addView(top, matchWrap())
        w.detail?.let { d ->
            card.addView(ctx.ltrText(d, 12f, R.color.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, ctx.dp(4), 0, 0) }, matchWrap())
        }
        card.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(ctx.color(R.color.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, ctx.dp(4)).apply { topMargin = ctx.dp(8) })
        card.contentDescription = title + (w.detail?.let { " · $it" } ?: "")
        val start = toolStart[w.key] ?: System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                clock.text = ChatLook.elapsed(System.currentTimeMillis() - start)
                clock.postDelayed(this, 1000)
            }
        }
        clock.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { clock.removeCallbacks(tick); tick.run() }
            override fun onViewDetachedFromWindow(v: View) { clock.removeCallbacks(tick) }
        })
        return card
    }

    private fun headerLabel(ctx: Context, expanded: Boolean, tools: Int, errors: Int, running: Boolean, hasReasoning: Boolean): String {
        val main = if (tools > 0) ctx.getString(R.string.tools_ran, tools) else if (hasReasoning) ctx.getString(R.string.thinking) else ""
        val err = if (errors > 0) " · " + ctx.getString(R.string.tools_errors, errors) else ""
        val icon = if (tools > 0) "🛠 " else "💭 "
        return (if (expanded) "▾ " else "▸ ") + icon + main + err + if (running) " …" else ""
    }

    private fun header(ctx: Context, label: String, onClick: () -> Unit): TextView =
        ctx.textView(label, 13f, R.color.muted).apply {
            setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(6))
            background = ctx.rounded(ctx.color(R.color.code_bg), 10)
            setOnClickListener { onClick() }
        }

    private fun lastToolLine(ctx: Context, b: LiveBlock): TextView =
        ctx.textView(toolTitle(b), 12f, R.color.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(ctx.dp(10), ctx.dp(2), ctx.dp(10), 0)
        }

    /** Expanded list: one tappable line per step; a tapped line opens its input / output card. */
    private fun stepList(ctx: Context, owner: String, steps: List<LiveBlock>): LinearLayout {
        val list = vertical(ctx).apply { setPadding(ctx.dp(8), ctx.dp(4), 0, ctx.dp(4)) }
        for (b in steps) {
            val open = stepKey(owner, b) in expandedSteps
            val line = if (b.kind == LiveBlock.Kind.REASONING) "💭 " + ctx.getString(R.string.thinking) else toolTitle(b)
            list.addView(ctx.textView((if (open) "▾ " else "▸ ") + line, 12.5f, if (b.toolStatus == ToolStatus.ERROR) R.color.error_text else R.color.muted).apply {
                maxLines = if (open) 3 else 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(ctx.dp(6), ctx.dp(5), ctx.dp(6), ctx.dp(5))
                setOnClickListener { toggle(expandedSteps, stepKey(owner, b)) }
            }, matchWrap())
            if (open) list.addView(stepView(ctx, b), matchWrap().apply { bottomMargin = ctx.dp(4) })
        }
        return list
    }

    // ---- 3.5 step timeline ----

    /** Expanded timeline keys, "owner|key" (owner = the message or group id). */
    private val tlOpen = HashSet<String>()
    private fun tlSig(owner: String): Int = tlOpen.filter { it.startsWith("$owner|") }.sorted().hashCode()

    private fun timeline(ctx: Context, owner: String, pieces: List<StepTimeline.Piece>, blocks: List<LiveBlock>): View {
        val byKey = blocks.associateBy { it.key }
        return TimelineUi.build(ctx, "run", StepTimeline.build(pieces), open = { "$owner|$it" in tlOpen }, toggle = { toggle(tlOpen, "$owner|$it") }) { st ->
            byKey[st.key]?.let { stepView(ctx, it) }
        }
    }

    private fun bindGroup(ctx: Context, col: LinearLayout, g: DisplayRow.ToolGroup) {
        val all = g.indices.map { items[it] as ChatItem.Assistant }
        val blocks = all.flatMap { it.blocks }
        col.addView(timeline(ctx, g.id, all.flatMap { StepTimeline.pieces(it.blocks) }, blocks), matchWrap())
    }

    /** Fills an agent bubble; returns one in-place updater per answer segment (for streaming). */
    private fun bindAssistant(ctx: Context, box: LinearLayout, col: LinearLayout, item: ChatItem.Assistant): List<(Markdown.Segment) -> Unit> {
        val steps = item.steps
        if (item.hasTools) {
            // 3.5: tools (and the narration between them) as one folding timeline
            col.addView(timeline(ctx, item.stableId, StepTimeline.pieces(item.blocks), item.blocks), matchWrap().apply { bottomMargin = ctx.dp(2) })
        } else if (steps.isNotEmpty()) {
            val expanded = item.stableId in expandedItems
            val tools = steps.count { it.kind == LiveBlock.Kind.TOOL }
            val errors = steps.count { it.kind == LiveBlock.Kind.TOOL && it.toolStatus == ToolStatus.ERROR }
            val running = steps.any { ToolGrouping.isRunning(it) }
            col.addView(header(ctx, headerLabel(ctx, expanded, tools, errors, running, steps.any { it.kind == LiveBlock.Kind.REASONING })) {
                toggle(expandedItems, item.stableId)
            }, wrapWrap())
            if (expanded) col.addView(stepList(ctx, item.stableId, steps), matchWrap())
            else steps.lastOrNull { it.kind == LiveBlock.Kind.TOOL }?.let { col.addView(lastToolLine(ctx, it), matchWrap()) }
        }
        val answer = item.shownAnswer
        if (answer.isEmpty()) return emptyList()
        // the copy action reads the live text, so it stays right while the answer streams in place
        val copy = View.OnLongClickListener { cb.onCopyText(item.answerText); true }
        box.setOnLongClickListener(copy)
        col.setOnLongClickListener(copy)
        val updaters = ArrayList<(Markdown.Segment) -> Unit>()
        val defaultRtl = Bidi.isMostlyRtl(answer)
        for (seg in Markdown.segments(answer)) when (seg) {
            is Markdown.Segment.Prose -> {
                val tv = ctx.textView(MarkdownRenderer.render(ctx, seg.text, defaultRtl), sp(15f)).apply {
                    movementMethod = LinkMovementMethod.getInstance()
                    setOnLongClickListener(copy)
                    setPadding(ctx.dp(2), ctx.dp(3), ctx.dp(2), ctx.dp(2))
                }
                var last = seg.text
                col.addView(tv, matchWrap())
                updaters += { s ->
                    val p = s as Markdown.Segment.Prose
                    if (p.text != last) { last = p.text; tv.text = MarkdownRenderer.render(ctx, p.text, Bidi.isMostlyRtl(item.shownAnswer)) }
                }
            }
            is Markdown.Segment.Code -> {
                val v = codeBlock(ctx, seg.lang, seg.code, seg.closed)
                col.addView(v, matchWrap().apply { topMargin = ctx.dp(6); bottomMargin = ctx.dp(2) })
                var last = seg
                updaters += { s ->
                    val c = s as Markdown.Segment.Code
                    if (c != last) {
                        last = c
                        (v.findViewWithTag<TextView>(TAG_CODE))?.text = c.code
                        (v.findViewWithTag<TextView>(TAG_LABEL))?.text = codeLabel(ctx, c.lang, c.code, c.closed)
                    }
                }
            }
            is Markdown.Segment.Table -> {
                col.addView(tableView(ctx, seg), matchWrap().apply { topMargin = ctx.dp(6) })
                updaters += { _ -> }
            }
        }
        // 4.1: `armanx://` links in the answer as tappable chips («باز کردن پروژه», «به‌روزرسانی OpenCode», …)
        AppLinks.chipRow(ctx, answer)?.let { col.addView(it, matchWrap()) }
        return updaters
    }

    private fun codeLabel(ctx: Context, lang: String, code: String, closed: Boolean): String {
        val lines = if (code.isEmpty()) 0 else code.count { it == '\n' } + 1
        return Markdown.langLabel(lang) + (if (lines > 1) " · " + Bidi.isolate(ctx.resources.getQuantityString(R.plurals.code_lines, lines, lines)) else "") + (if (!closed) " …" else "")
    }

    private fun toolTitle(b: LiveBlock): String {
        val icon = when (b.toolStatus) {
            ToolStatus.PENDING -> "⏳"
            ToolStatus.RUNNING -> "⚙️"
            ToolStatus.COMPLETED -> "✓"
            ToolStatus.ERROR -> "✗"
        }
        val firstArg = b.toolInput?.lineSequence()?.firstOrNull()?.take(80)
        return "$icon " + Bidi.ltr((b.toolName ?: "tool") + (firstArg?.let { "  $it" } ?: ""))
    }

    private fun stepView(ctx: Context, b: LiveBlock): View {
        if (b.kind == LiveBlock.Kind.REASONING) {
            return ctx.textView(b.text.toString().trim(), 13f, R.color.muted).apply {
                setTextIsSelectable(true); setPadding(ctx.dp(10), 0, ctx.dp(10), ctx.dp(4))
            }
        }
        val card = vertical(ctx).apply {
            background = ctx.rounded(ctx.color(R.color.surface), 10, ctx.color(R.color.border))
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
        }
        card.addView(ctx.textView(toolTitle(b).substringBefore("  "), 13f, if (b.toolStatus == ToolStatus.ERROR) R.color.error_text else R.color.text, bold = true))
        b.toolInput?.let {
            card.addView(ctx.textView(ctx.getString(R.string.tool_input), 11f, R.color.muted), matchWrap().apply { topMargin = ctx.dp(4) })
            card.addView(ctx.ltrText(it, 12f).apply { setTextIsSelectable(true) })
        }
        b.toolOutput?.let {
            val out = if (it.length > 1500) it.take(1500) + "\n…" else it
            card.addView(ctx.textView(ctx.getString(R.string.tool_output), 11f, R.color.muted), matchWrap().apply { topMargin = ctx.dp(4) })
            card.addView(ctx.ltrText(out, 12f, if (b.toolStatus == ToolStatus.ERROR) R.color.error_text else R.color.code_text).apply {
                setTextIsSelectable(true); maxLines = 30
            })
        }
        return card
    }

    /** Fenced code: language label, line count and "کپی" in a header; monospace, LTR, scrolls sideways. */
    private fun codeBlock(ctx: Context, lang: String, code: String, closed: Boolean = true): View {
        val card = vertical(ctx).apply {
            background = ctx.rounded(ctx.color(R.color.code_bg), 12, ctx.color(R.color.border))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val head = horizontal(ctx).apply { setPadding(ctx.dp(12), ctx.dp(2), ctx.dp(4), 0) }
        head.addView(ctx.textView(codeLabel(ctx, lang, code, closed), 12f, R.color.muted).apply {
            textDirection = View.TEXT_DIRECTION_LTR; typeface = android.graphics.Typeface.MONOSPACE; tag = TAG_LABEL
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(ctx.smallButton("⧉ " + ctx.getString(R.string.copy)) { cb.onCopyText(code) })
        card.addView(head, matchWrap())
        card.addView(View(ctx).apply { setBackgroundColor(ctx.color(R.color.border)) }, LinearLayout.LayoutParams(-1, 1))
        val scroller = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = true }
        scroller.addView(ctx.ltrText(code, sp(13f)).apply {
            tag = TAG_CODE
            setTextIsSelectable(true)
            setHorizontallyScrolling(true)
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(10))
        })
        card.addView(scroller, matchWrap())
        return card
    }

    /** Pipe table as a real grid; Persian tables run right-to-left, English ones left-to-right; scrolls sideways. */
    private fun tableView(ctx: Context, t: Markdown.Segment.Table): View {
        val rtl = Markdown.tableRtl(t)
        val grid = TableLayout(ctx).apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = ctx.rounded(ctx.color(R.color.surface), 10, ctx.color(R.color.border))
            setPadding(ctx.dp(2), ctx.dp(2), ctx.dp(2), ctx.dp(2))
        }
        fun row(cells: List<String>, header: Boolean) {
            val r = TableRow(ctx)
            if (header) r.setBackgroundColor(ctx.color(R.color.code_bg))
            cells.forEachIndexed { i, c ->
                r.addView(ctx.textView(MarkdownRenderer.renderInline(ctx, c), sp(13.5f), bold = header).apply {
                    setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(6))
                    maxWidth = ctx.dp(260)
                    textAlignment = when (t.aligns.getOrNull(i)) {
                        Markdown.Align.CENTER -> View.TEXT_ALIGNMENT_CENTER
                        Markdown.Align.END -> View.TEXT_ALIGNMENT_VIEW_END
                        else -> View.TEXT_ALIGNMENT_VIEW_START
                    }
                    movementMethod = LinkMovementMethod.getInstance()
                })
            }
            grid.addView(r)
        }
        row(t.header, true)
        t.rows.forEach { row(it, false) }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = true
            layoutDirection = grid.layoutDirection
            addView(grid)
        }
    }

    private fun bindPermission(ctx: Context, box: LinearLayout, item: ChatItem.Permission) {
        box.setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
        // 3.5.1: a surface card like the rest (amber-tinted, outline, large radius, 16dp padding) with Home's pill buttons
        val card = vertical(ctx, Tok.PAD).apply { tag = "approval-card"; background = ctx.rounded(ctx.color(R.color.warn_bg), Tok.R_L, ctx.outline()) }
        card.addView(horizontal(ctx).apply {
            addView(ctx.lucide(R.drawable.ic_l_shield_alert, 20, ctx.color(R.color.tag_amber)), LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply { marginEnd = ctx.dp(Tok.GAP) })
            addView(ctx.textView(ctx.getString(R.string.perm_title), 15f).apply { medium() }, LinearLayout.LayoutParams(0, -2, 1f))
        }, matchWrap())
        item.request.message?.let { card.addView(ctx.textView(it, 14f), matchWrap().apply { topMargin = ctx.dp(4) }) }
        val detail = (listOf(item.request.action) + item.request.resources).filter { it.isNotBlank() }.joinToString("\n")
        if (detail.isNotEmpty()) card.addView(ctx.ltrText(detail, 12f).apply {
            background = ctx.rounded(ctx.color(R.color.code_bg), Tok.R_S); setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8)); setTextIsSelectable(true)
        }, matchWrap().apply { topMargin = ctx.dp(Tok.GAP) })
        val answered = item.answered
        if (answered == null) {
            val row = horizontal(ctx)
            with(HomeRows) {
                row.addView(ctx.pillButton(ctx.getString(R.string.perm_once), primary = true) { cb.onPermission(item.request, PermissionDecision.ONCE) }.apply { tag = "perm-once" },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ctx.dp(Tok.GAP) })
                row.addView(ctx.pillButton(ctx.getString(R.string.perm_always), primary = false) { cb.onPermission(item.request, PermissionDecision.ALWAYS) },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ctx.dp(Tok.GAP) })
                row.addView(ctx.pillButton(ctx.getString(R.string.perm_reject), primary = false) { cb.onPermission(item.request, PermissionDecision.REJECT) }.apply {
                    setTextColor(ctx.color(R.color.error_text))
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            card.addView(row, matchWrap().apply { topMargin = ctx.dp(12) })
        } else {
            val label = when (answered) {
                PermissionDecision.ONCE -> R.string.perm_answered_once
                PermissionDecision.ALWAYS -> R.string.perm_answered_always
                PermissionDecision.REJECT -> R.string.perm_answered_reject
            }
            card.addView(ctx.textView(ctx.getString(label), 13f, R.color.muted), matchWrap().apply { topMargin = ctx.dp(6) })
        }
        box.addView(card, matchWrap())
    }

    private fun bindError(ctx: Context, box: LinearLayout, item: ChatItem.Error) {
        val e = item.error
        val card = vertical(ctx, 12).apply { background = ctx.rounded(ctx.color(R.color.error_bg), 14) }
        val title = if (e.isQuota) R.string.err_quota_title else R.string.error_title
        card.addView(ctx.textView("⚠️ " + ctx.getString(title), 15f, R.color.error_text, bold = true))
        // the server's own words, verbatim
        val said = ctx.getString(R.string.err_server_said, e.message)
        card.addView(ctx.textView(said, 14f).apply { setOnLongClickListener { cb.onCopyText(e.message); true } },
            matchWrap().apply { topMargin = ctx.dp(4) })
        val overflow = e.type.contains("ContextOverflow", true)
        if (e.isQuota || overflow) {
            if (e.isQuota) card.addView(ctx.textView(ctx.getString(R.string.err_quota_tips), 14f), matchWrap().apply { topMargin = ctx.dp(6) })
            val row = horizontal(ctx)
            row.addView(ctx.smallButton(ctx.getString(R.string.new_session)) { cb.onNewSession() })
            row.addView(ctx.smallButton(ctx.getString(R.string.switch_model)) { cb.onSwitchModel() })
            if (overflow) row.addView(ctx.smallButton(ctx.getString(R.string.compact)) { cb.onCompact() })
            card.addView(row, matchWrap())
        }
        agentRow(ctx, box, ChatLook.RowLook(ChatLook.Side.AGENT, first = true, last = true), bubble = false, nova = NovaState.ERROR) { col ->
            col.addView(card, matchWrap())
        }
    }

    private fun bindNotice(ctx: Context, box: LinearLayout, item: ChatItem.Notice) {
        val text = if (item.text == ChatState.INTERRUPTED) ctx.getString(R.string.interrupted) else item.text
        val t: TextView = ctx.textView(text, 13f, R.color.muted).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER }
        box.setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
        box.addView(t, matchWrap())
    }

    companion object {
        private const val TAG_CODE = "code"
        private const val TAG_LABEL = "label"
    }
}
