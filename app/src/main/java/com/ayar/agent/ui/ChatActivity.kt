package com.ayar.agent.ui

import android.app.ActionBar
import android.content.ActivityNotFoundException
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.ImageView
import com.ayar.agent.api.FileAttachment
import com.ayar.agent.chat.AgentDisplay
import com.ayar.agent.chat.Attachments
import com.ayar.agent.chat.FastMode
import com.ayar.agent.data.VoiceLang
import com.ayar.agent.text.SpeechText
import com.ayar.agent.voice.InlineSpeechInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.ProgressBar
import android.widget.SimpleAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.AgentHub
import com.ayar.agent.R
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.App
import com.ayar.agent.api.AgentInfo
import com.ayar.agent.api.ApiException
import com.ayar.agent.api.CommandInfo
import com.ayar.agent.api.ContextUsage
import com.ayar.agent.api.FailureKind
import com.ayar.agent.chat.OfflineFallback
import com.ayar.agent.chat.ModelFallback
import com.ayar.agent.chat.FallbackCooling
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.QuotaInfo
import com.ayar.agent.api.ServerError
import com.ayar.agent.chat.ChatState
import com.ayar.agent.chat.ChatChrome
import com.ayar.agent.chat.ChatChrome.Entry
import com.ayar.agent.chat.SlashCommands
import com.ayar.agent.chat.UsageBar
import com.ayar.agent.chat.UsageMath
import com.ayar.agent.chat.ThreadMemory
import com.ayar.agent.runtime.Memory
import com.ayar.agent.runtime.MemoryBridge
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * One session: streaming chat, usage / quota bar, quick-action chips, slash commands, model sheet,
 * permissions, abort, compact, undo, new session.
 */
open class ChatActivity : BaseActivity(), ChatAdapter.Callbacks {
    // 3.6: session, messages, draft, attachments, scroll anchor and the in-flight run live in ChatViewModel
    private lateinit var vm: ChatViewModel
    private var sessionId: String
        get() = vm.sessionId.orEmpty()
        set(v) { vm.sessionId = v }
    private lateinit var state: ChatState
    private var interruptedBox: LinearLayout? = null
    private lateinit var adapter: ChatAdapter
    private lateinit var list: RecyclerView
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageView
    // 2.1: messenger look
    private lateinit var jumpFab: View // 3.5: «پرش به آخرین ↓» pill
    private var shield: Composer35.Shield? = null
    private lateinit var emptyState: View
    private lateinit var aurora: View
    /** 2.3: when the current run started (0 = not seen from its start), for the "long task finished" celebration. */
    private var busySince = 0L
    private var sendMode = -1
    private lateinit var statusLine: TextView

    // usage bar
    private lateinit var usageBox: LinearLayout
    private lateinit var usageProgress: ProgressBar
    private lateinit var usageLabel: TextView
    private lateinit var usageActions: LinearLayout
    private lateinit var linkLine: TextView
    private lateinit var unreachable: UnreachableCard
    private lateinit var snack: Snack

    // attachments & voice (1.3)
    private lateinit var attachStrip: LinearLayout
    private lateinit var attachScroll: HorizontalScrollView
    private lateinit var micBtn: ImageView
    private var speechInput: InlineSpeechInput? = null
    private val attachments get() = vm.attachments

    // toolbar (3.1: title + model chip; new chat, stop and «بیشتر…» moved from the bottom chip row into ⋮)
    private var header: ChatHeader? = null
    private var menuBusy: Boolean? = null

    private var models: List<ModelInfo> = emptyList()
    private var agents: List<AgentInfo> = emptyList()
    private var serverCommands: List<CommandInfo> = emptyList()
    private var quota: QuotaInfo? = null
    private var serverContext: ContextUsage? = null
    private var popup: ListPopupWindow? = null

    private val ui = Handler(Looper.getMainLooper())
    private var flushPosted = false
    private var stoppedOnce = false
    private var historyLoaded = false

    // 4.0: the main chat (tabs «چت · ابزارها · پروژه‌ها», one ongoing thread); null for any other chat
    private var tabs: MainTabs? = null
    /** Shared three-control header for historical/project chats; kept separate from main-thread navigation state. */
    private var headerControls: MainTabs? = null
    /** 4.0: this screen shows the main online thread (its context gets the rolling summary; it is compacted by itself). */
    private val mainThread: Boolean get() = tabs != null && sessionId.isNotEmpty() && sessionId == hub.settings.mainSessionId
    private var creatingMain = false
    /** 4.1: set when this screen is a project's own chat ([ProjectChat]): its folder; null for the main / other chats. */
    private var projectDir: String? = null

    private val onEvent: (AgentEvent) -> Unit = { ev -> handle(ev) }
    private val onLink: (AgentHub.Link) -> Unit = { l -> showLink(l); unreachable.onLink(l) }
    private var lastLink: AgentHub.Link? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm = androidx.lifecycle.ViewModelProvider(this)[ChatViewModel::class.java]
        val isMain = MainTabs.isMain(this)
        projectDir = if (isMain) null else intent.getStringExtra(ProjectChat.EXTRA_PROJECT)?.trimEnd('/')?.takeIf { it.isNotBlank() } // 4.1
        if (isMain) { tabs = MainTabs(this, com.ayar.agent.chat.ChatMode.ONLINE); useMainDirectory() } // 4.0
        val freshShare = isMain && intent.getBooleanExtra(EXTRA_NEW_CHAT, false) // 5.15: shared into a new chat
        if (freshShare) { intent.removeExtra(EXTRA_NEW_CHAT); vm.sessionId = null }
        val id = if (freshShare) null else vm.sessionId?.takeIf { it.isNotEmpty() } ?: intent.getStringExtra(EXTRA_SESSION) ?: if (isMain) hub.settings.mainSessionId else null
        if (id == null && !isMain && projectDir == null) { finish(); return }
        useDirectoryOf(intent)
        setupActionBar()
        build()
        if (id != null) openSession(id, intent.getStringExtra(EXTRA_TITLE) ?: hub.settings.lastSessionTitle?.takeIf { hub.settings.lastSessionId == id })
        else startMainSession() // 4.0: no main thread (4.1: or project chat) yet: an empty chat while the session is created
        if (isMain) MainTabs.entryCreate(this) // 4.0: what the 3.5 Home did as the app's entry
        // 3.6: the draft and the files come back after a rotation or process death
        if (attachments.isEmpty()) attachments.addAll(vm.restoreAttachments())
        renderAttachments()
        vm.draft.takeIf { it.isNotEmpty() }?.let { input.setText(it); input.setSelection(it.length) }
        renderInterrupted()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) { vm.draft = s?.toString().orEmpty() }
        })
        intent.getStringExtra(EXTRA_DRAFT)?.let { intent.removeExtra(EXTRA_DRAFT); useSuggestion(it) } // 2.4: «از عامل بپرس» in the file manager
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 4.1: a project's chat (or any other chat) never takes over the main chat: it opens on its own screen
        if (tabs != null && (intent.hasExtra(ProjectChat.EXTRA_PROJECT) || intent.getStringExtra(EXTRA_SESSION)?.let { it != hub.settings.mainSessionId } == true)) {
            startActivity(Intent(this, ChatPageActivity::class.java).putExtras(intent)); return
        }
        // 4.4 «اشتراک با نوا»: the main chat already open gets the shared text in its composer (no auto-send)
        // 5.15: or into a fresh main thread first, when the user picked «گفتگوی تازه» on the share sheet
        if (tabs != null && intent.getBooleanExtra(EXTRA_NEW_CHAT, false)) { intent.removeExtra(EXTRA_NEW_CHAT); onNewSession() }
        intent.getStringExtra(EXTRA_DRAFT)?.let { intent.removeExtra(EXTRA_DRAFT); useSuggestion(it) }
        val id = intent.getStringExtra(EXTRA_SESSION) ?: return
        useDirectoryOf(intent)
        if (id != sessionId) openSession(id, intent.getStringExtra(EXTRA_TITLE))
    }

    /**
     * 4.0: the main thread lives in the general folder (not a project: project chats stay per-project). Coming back to
     * it from a project chat switches the connection back, like [useDirectoryOf].
     */
    private fun useMainDirectory() {
        val s = hub.settings
        // 4.1: the built-in server's main thread always lives in /root/projects (never in a project folder)
        val dir = if (s.mode == com.ayar.agent.data.ServerMode.BUILTIN) com.ayar.agent.runtime.GuestSetup.PROJECTS.also { s.mainSessionDir = it }
        else {
            if (s.mainSessionId == null) s.mainSessionDir = s.activeDirectory.takeUnless { com.ayar.agent.chat.ThreadMemory.isProjectDir(it) }.orEmpty()
            s.mainSessionDir
        }
        if (dir != s.activeDirectory) {
            s.activeDirectory = dir
            hub.disconnect()
        }
    }

    /** 4.0: an empty chat state until the main session exists (created now, or once the server is reachable). */
    private fun startMainSession() {
        state = vm.stateFor("")
        adapter = ChatAdapter(state, this, hub.settings.fontSize.scale)
        list.adapter = adapter
        updateEmptyState()
        createMainSession()
    }

    private fun createMainSession() {
        if (creatingMain || (tabs == null && projectDir == null) || sessionId.isNotEmpty()) return
        creatingMain = true
        val project = projectDir
        hub.scope.launch {
            try {
                val s = hub.ensure().createSession((project ?: hub.settings.mainSessionDir).ifBlank { null })
                if (project != null) hub.settings.setProjectSession(project, s.id) // 4.1: the project's one chat
                else hub.settings.mainSessionId = s.id
                openSession(s.id, s.title)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure(e) // retried when the link comes back (showLink)
            } finally {
                creatingMain = false
            }
        }
    }

    /** 2.0: a chat opened from an automation lives in that task's project; OpenCode 1 scopes sessions per folder. */
    private fun useDirectoryOf(i: Intent) {
        val dir = i.getStringExtra(EXTRA_DIRECTORY) ?: return
        if (dir != hub.settings.activeDirectory) {
            hub.settings.activeDirectory = dir
            hub.disconnect()
        }
    }

    // ---------------------------------------------------------------- layout

    /** 3.1: title + model chip (✦ model ▾) in the header; the chip opens the model sheet. */
    private fun setupActionBar() {
        if (tabs == null) headerControls = MainTabs(this, com.ayar.agent.chat.ChatMode.ONLINE)
        header = ChatHeader(this) { openModelSheet() }.also {
            it.install((tabs ?: headerControls)?.bar) // shared three-control header for main and historical chats
            projectDir?.let { d -> it.pinProject(ProjectChat.name(d)) } ?: it.setSubtitle(projectLabel(hub.settings.activeDirectory)) // 4.1
        }
        renderPrivate()
    }

    /** 4.3: «🔒 خصوصی» in the header while private mode is on (it applies to every online chat). */
    private fun renderPrivate() { header?.setPrivate(hub.settings.privateMode) { PrivateModeUi.explain(this) { renderPrivate(); invalidateOptionsMenu() } } }

    override fun onTitleChanged(title: CharSequence?, color: Int) {
        super.onTitleChanged(title, color)
        header?.setTitle(title)
    }

    private fun build() {
        val root = vertical(this)
        // 5.8: clean split header — chat actions left, Nova controls right.
        (tabs ?: headerControls)?.let { t ->
            t.configureOwlActions(
                modelLabel = selectedModel()?.name ?: getString(R.string.default_model),
                onModel = { openModelSheet() },
                onQuota = { showUsageDetails() }
            )
            root.addView(t.bar, matchWrap())
            if (tabs == null) header?.row?.let { root.addView(it, matchWrap()) }
        }

        // ---- usage / quota (3.5.1): a thin line + small caption inside the header card, shown only when there is
        // something to say (no opaque full-width band). Quota errors / «فشرده‌سازی» actions get a card under the header.
        usageBox = vertical(this).apply {
            tag = "usage-line"
            isClickable = true; isFocusable = true
            setOnClickListener { showUsageDetails() }
        }
        val barRow = horizontal(this)
        usageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = false }
        usageLabel = textView("", 11.5f, R.color.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false; maxWidth = dp(150) }
        barRow.addView(usageProgress, LinearLayout.LayoutParams(dp(40), dp(3)).apply { marginEnd = dp(6) })
        barRow.addView(usageLabel, LinearLayout.LayoutParams(-2, -2))
        usageBox.addView(barRow, matchWrap())
        header?.usageSlot?.addView(usageBox, matchWrap()) ?: root.addView(usageBox, matchWrap())
        usageActions = horizontal(this).apply {
            visibility = View.GONE; tag = "usage-actions"
            setPadding(dp(12), dp(6), dp(8), dp(6))
            background = surfaceCard(Tok.R_M)
        }
        root.addView(usageActions, matchWrap().apply { setMargins(dp(Tok.GAP_L), dp(4), dp(Tok.GAP_L), dp(4)) })

        // 3.5.1: «در حال اتصال…» is a small centred pill on the canvas, not a full-width opaque band
        linkLine = textView("", 12.5f, R.color.tag_amber).apply {
            setPadding(dp(14), dp(5), dp(14), dp(5)); visibility = View.GONE; tag = "link-pill"
            background = rounded(color(R.color.warn_bg), Tok.PILL, outline())
            textAlignment = View.TEXT_ALIGNMENT_CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(linkLine, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4); bottomMargin = dp(4) })
        unreachable = UnreachableCard(this, hub)
        root.addView(unreachable.view, matchWrap().apply { setMargins(dp(10), dp(6), dp(10), dp(2)) })

        list = RecyclerView(this).apply {
            // 3.4: SafeLinearLayoutManager — a RecyclerView consistency error becomes a non-fatal report + list reset
            layoutManager = SafeLinearLayoutManager(this@ChatActivity).apply { stackFromEnd = true; onRecovered = { list.resetAfterLayoutError(); scrollToEnd() } }
            // inserts/removals fade (typing dots → answer, live card → summary); changes never animate, so streaming
            // text does not flicker. New rows get their own fade + slide in the adapter.
            itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
                supportsChangeAnimations = false; addDuration = 0; removeDuration = 160; moveDuration = 180
            }
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(8))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    updateJumpFab()
                    if (::vm.isInitialized && historyLoaded) vm.scrollAnchor = if (atBottom()) -1 else (layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() // 3.6
                }
            })
        }
        val listFrame = android.widget.FrameLayout(this)
        // 2.3: soft aurora behind the empty chat only (stops drawing while hidden)
        aurora = AuroraView(this).apply { visibility = View.GONE }
        listFrame.addView(aurora, android.widget.FrameLayout.LayoutParams(-1, -1))
        listFrame.addView(list, android.widget.FrameLayout.LayoutParams(-1, -1))
        emptyState = buildEmptyState()
        listFrame.addView(emptyState, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        jumpFab = jumpPill { smoothToEnd() }.apply { visibility = View.GONE }
        listFrame.addView(jumpFab, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(dp(16), dp(16), dp(16), dp(12))
        })
        root.addView(listFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        statusLine = textView("", 12f, R.color.muted).apply { setPadding(dp(16), dp(2), dp(16), dp(2)); visibility = View.GONE }
        root.addView(statusLine, matchWrap())

        snack = Snack(this)
        root.addView(snack.view, matchWrap().apply { setMargins(dp(10), dp(2), dp(10), dp(4)) })

        // 3.1: no chip row any more (the user asked for it): model is the header chip, «گفتگوی تازه», «توقف» and
        // «بیشتر…» are in the top ⋮ menu, so the bottom of the chat is only the composer.

        // 3.6: «پاسخ نیمه‌کاره» card when Android killed the app while the agent was answering
        interruptedBox = vertical(this).apply { setPadding(dp(10), dp(4), dp(10), 0); visibility = View.GONE }
        root.addView(interruptedBox, matchWrap())

        // ---- attachments waiting to be sent ----
        attachStrip = horizontal(this).apply { setPadding(dp(8), dp(4), dp(8), dp(2)) }
        attachScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(attachStrip); visibility = View.GONE }
        root.addView(attachScroll, matchWrap())

        // ---- composer (3.5: one rounded card — text on top; ＋, approval shield, model chip ▾, mic, send under it) ----
        val inputRow = vertical(this).apply { setPadding(dp(10), dp(4), dp(10), dp(10)) }
        input = EditText(this).apply {
            background = null
            setHintTextColor(color(R.color.muted))
            setTextColor(color(R.color.text))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 6
            minHeight = dp(44)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, hub.settings.fontSize.sp(16f))
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            imeOptions = EditorInfo.IME_ACTION_NONE
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    updateSlashPopup(s?.toString() ?: "")
                    if (::sendBtn.isInitialized) refreshSendButton()
                }
            })
        }
        sendBtn = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            isClickable = true; isFocusable = true
            stateListAnimator = null
            glow(R.color.grad_mid, 3)
            setOnClickListener { onSendOrStop() }
        }
        val attachBtn = iconButton(R.drawable.ic_l_plus, getString(R.string.attach)) { pickFiles() }
        micBtn = iconButton(R.drawable.ic_l_mic, getString(R.string.voice_input)) { startVoice() }.apply { tag = "composer-mic" }
        micBtn.setOnLongClickListener { chooseVoiceLanguage(); true }
        val sh = Composer35.Shield(this, online = true).also { shield = it }
        val composer = Composer35.card(this, input, attachBtn, sh.view, sendBtn, micBtn)
        inputRow.addView(composer, matchWrap())
        root.addView(inputRow, matchWrap())
        setContentView(tabs?.wrap(root) ?: root) // 4.0
    }

    /** Greeting + tappable suggestions shown while a chat has no messages yet. */
    private fun buildEmptyState(): View {
        val box = vertical(this).apply { gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE; setPadding(dp(Tok.GAP_L), dp(24), dp(Tok.GAP_L), dp(Tok.GAP_L)) }
        // Nova's small live avatar is already present in the persistent header; keep the empty state
        // focused on the greeting and useful first actions instead of repeating a large mascot.
        box.addView(textView(getString(R.string.empty_greeting), 21f, bold = true).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER },
            matchWrap().apply { topMargin = dp(Tok.GAP_L) })
        box.addView(textView(getString(R.string.empty_sub), 14f, R.color.muted).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER },
            matchWrap().apply { topMargin = dp(Tok.GAP); bottomMargin = dp(Tok.GAP) })
        // 3.5.1: the suggestions are a 2×2 grid of equal cards (icon + text) on the 8dp grid instead of uneven pills
        val icons = intArrayOf(R.drawable.ic_l_smartphone, R.drawable.ic_l_book_open_check, R.drawable.ic_l_alarm_clock, R.drawable.ic_l_flask_conical)
        val items = resources.getStringArray(R.array.chat_suggestions)
        val grid = vertical(this).apply { tag = "suggestions" }
        for (r in 0 until (items.size + 1) / 2) {
            val row = horizontal(this).apply { gravity = Gravity.TOP; isBaselineAligned = false }
            for (c in 0..1) {
                val i = r * 2 + c
                if (i >= items.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f)); continue }
                val s = items[i]
                val cardV = vertical(this).apply {
                    tag = "suggestion"
                    setPadding(dp(Tok.PAD), dp(10), dp(Tok.PAD), dp(10))
                    minimumHeight = dp(80)
                    background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), surfaceCard(Tok.R_M), null)
                    isClickable = true; isFocusable = true
                    contentDescription = s
                    setOnClickListener { useSuggestion(s) }
                    pressable()
                    addView(lucide(icons[i % icons.size], 18, color(R.color.accent)), LinearLayout.LayoutParams(dp(18), dp(18)))
                    addView(textView(s, 14f).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END },
                        matchWrap().apply { topMargin = dp(Tok.GAP) })
                }
                row.addView(cardV, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (c == 0) marginEnd = dp(Tok.GAP / 2) else marginStart = dp(Tok.GAP / 2)
                })
            }
            grid.addView(row, matchWrap().apply { topMargin = dp(Tok.GAP) })
        }
        box.addView(grid, matchWrap().apply { topMargin = dp(Tok.GAP) })
        return box
    }

    private fun useSuggestion(s: String) {
        input.setText(s)
        input.setSelection(input.text.length)
        input.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.showSoftInput(input, 0)
    }

    private fun updateEmptyState() {
        if (!::emptyState.isInitialized) return
        val show = historyLoaded && state.items.isEmpty() && !state.busy
        if (show == (emptyState.visibility == View.VISIBLE)) return
        if (show) {
            emptyState.alpha = 0f; emptyState.visibility = View.VISIBLE
            emptyState.animate().alpha(1f).setDuration(if (Motion.enabled()) 220 else 0).start()
            aurora.alpha = 0f; aurora.visibility = View.VISIBLE
            aurora.animate().alpha(1f).setDuration(if (Motion.enabled()) 600 else 0).start()
        } else { emptyState.visibility = View.GONE; aurora.visibility = View.GONE }
    }

    private fun atBottom(): Boolean = !list.canScrollVertically(1)

    private fun updateJumpFab() {
        if (!::jumpFab.isInitialized) return
        val show = adapter.rowCount > 0 && !atBottom()
        if (show == (jumpFab.visibility == View.VISIBLE)) return
        if (show) Motion.fadeIn(jumpFab) else Motion.fadeOut(jumpFab)
    }

    private fun smoothToEnd() {
        if (adapter.rowCount == 0) return
        val last = adapter.rowCount - 1
        val lm = list.layoutManager as LinearLayoutManager
        // far away: jump close first so the smooth scroll stays short
        if (last - lm.findLastVisibleItemPosition() > 12) list.scrollToPosition(last - 6)
        if (Motion.enabled()) list.smoothScrollToPosition(last) else list.scrollToPosition(last)
    }

    // ---------------------------------------------------------------- 3.6 interrupted run (process death)

    /** Shown after a restore when the agent was answering and the server is not busy with this chat any more. */
    private fun renderInterrupted() {
        val box = interruptedBox ?: return
        box.removeAllViews()
        var i = vm.interrupted?.takeIf { it.sessionId == sessionId }
        if (i != null && (state.busy || sessionId in hub.busySessions)) { vm.resolveInterrupted(); i = null } // still running on the server
        if (i == null) { box.visibility = View.GONE; return }
        box.addView(InterruptedCard.view(this, online = true, onContinue = {
            vm.resolveInterrupted(); renderInterrupted()
            val text = getString(R.string.vm_continue_prompt)
            sendWith(text) { api -> api.prompt(sessionId, text, sendModel(api), agentFor(selectedModel())) }
        }, onRetry = {
            vm.resolveInterrupted(); renderInterrupted()
            val text = i.prompt.ifBlank { getString(R.string.vm_continue_prompt) }
            sendWith(text) { api -> api.prompt(sessionId, text, sendModel(api), agentFor(selectedModel())) }
        }), matchWrap())
        box.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- session lifecycle

    private fun openSession(id: String, title: String?) {
        sessionId = id
        intent.putExtra(EXTRA_SESSION, id).putExtra(EXTRA_TITLE, title) // so a theme/font rebuild reopens this chat
        if (vm.state?.sessionId != id) vm.scrollAnchor = -1
        state = vm.stateFor(id) // 3.6: kept across rotation
        adapter = ChatAdapter(state, this, hub.settings.fontSize.scale)
        list.adapter = adapter
        serverContext = null
        historyLoaded = false
        this.title = title.orEmpty() // 3.5.1: ChatHeader shows placeholders («New session - <ISO>») as «گفتگوی تازه» / first words
        hub.settings.lastSessionId = id
        hub.settings.lastSessionTitle = title
        if (hub.visibleSession != null) hub.visibleSession = id
        refreshControls()
        loadHistory()
    }

    override fun onStart() {
        super.onStart()
        renderPrivate() // 4.3: may have changed in Settings
        JobConfirmUi.watch(this) // 4.6: jobs the model asked for wait for the user's Confirm
        tabs?.let { t -> if (stoppedOnce) useMainDirectory(); MainTabs.entryStart(this); t.refresh() } // 4.0
        projectDir?.let { d -> if (stoppedOnce && hub.settings.activeDirectory != d) { hub.settings.activeDirectory = d; hub.disconnect() } } // 4.1
        shield?.refresh() // 3.5
        hub.visibleSession = sessionId
        hub.addListener(onEvent)
        hub.addLinkListener(onLink)
        showLink(hub.link)
        unreachable.start()
        if (hub.api == null && (hub.settings.autoConnect || stoppedOnce)) hub.autoConnect()
        if (stoppedOnce) loadHistory() // events may have been missed while hidden
        loadPickers()
    }

    override fun onStop() {
        super.onStop()
        speechInput?.cancel(); speechInput = null
        if (::micBtn.isInitialized) renderVoiceButton(false)
        VoiceModeView.closeFor(this) // 4.5: nothing listens in the background
        JobConfirmUi.unwatch(this)
        hub.removeListener(onEvent)
        hub.removeLinkListener(onLink)
        popup?.dismiss()
        unreachable.stop()
        stoppedOnce = true
        if (hub.visibleSession == sessionId) hub.visibleSession = null
        if (::state.isInitialized && !state.busy) afterExchange(leaving = true) // 4.0: summary when the chat is left
    }

    private fun showLink(l: AgentHub.Link) {
        val prev = lastLink
        lastLink = l
        when (l) {
            AgentHub.Link.CONNECTED -> {
                linkLine.visibility = View.GONE
                // 5.25: one short notice after a remote → built-in fallback, then never again for it
                if (hub.remoteFallbackNotice) {
                    hub.remoteFallbackNotice = false
                    state.addNotice(getString(R.string.remote_fallback_notice)); adapter.refresh(); scrollToEnd()
                }
                // back after a drop: catch up on everything missed
                if (prev != null && prev != AgentHub.Link.CONNECTED) { loadHistory(); loadPickers() }
                if ((tabs != null || projectDir != null) && sessionId.isEmpty()) createMainSession() // 4.0 / 4.1
            }
            AgentHub.Link.CONNECTING -> {
                linkLine.visibility = View.VISIBLE; linkLine.text = getString(R.string.link_connecting)
            }
            AgentHub.Link.RECONNECTING -> {
                linkLine.visibility = View.VISIBLE; linkLine.text = getString(R.string.link_reconnecting)
            }
            AgentHub.Link.DISCONNECTED -> {
                linkLine.visibility = View.VISIBLE
                // 5.1: a start that never came up says why here (non-blocking) instead of a dialog every launch
                linkLine.text = when (hub.lastStreamError?.kind) {
                    FailureKind.NOT_OPENCODE -> getString(R.string.err_not_opencode)
                    FailureKind.VERSION_MISMATCH -> getString(R.string.err_version)
                    FailureKind.UNAUTHORIZED -> getString(R.string.err_unauthorized)
                    else -> getString(R.string.link_disconnected)
                }
            }
        }
        refreshNova()
    }

    /**
     * Network trouble is shown in the status line and retried automatically; everything else is a dialog.
     * 5.1: while the built-in server is still starting (history not loaded yet) a "not OpenCode" /
     * version / password answer is that same transient trouble — the port answers before the API is
     * ready — so it stays in the link pill and auto-connect keeps retrying; the dialog on every
     * launch is gone. An external server's wrong address still dialogs at once.
     */
    private fun handleFailure(e: Exception) {
        val builtin = hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN
        if (e is ApiException && (e.kind == FailureKind.UNREACHABLE ||
                com.ayar.agent.chat.StartupConnect.quiet(e.kind, builtin, historyLoaded))) {
            hub.autoConnect()
            linkLine.visibility = View.VISIBLE; linkLine.text = getString(R.string.link_reconnecting)
            refreshNova()
        } else showError(e)
    }

    private fun loadHistory() {
        val sid = sessionId
        if (sid.isEmpty()) return // 4.0: main thread still being created
        hub.scope.launch {
            try {
                val history = hub.ensure().messages(sid)
                if (sid != sessionId) return@launch
                state.loadHistory(history)
                if (sid in hub.busySessions) state.setBusy(true)
                hub.pendingPermissions.values.filter { it.sessionId == sid }.forEach { state.apply(AgentEvent.PermissionAsked(it)) }
                historyLoaded = true
                adapter.refresh()
                adapter.markAllSeen()
                updateEmptyState()
                scrollToEnd()
                // 3.6: back at the place the user was reading (once, after a restore)
                vm.scrollAnchor.takeIf { vm.restored && it in 0 until adapter.rowCount }?.let { list.scrollToPosition(it) }
                vm.restored = false
                renderInterrupted()
                refreshControls()
                refreshUsage()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.kind == FailureKind.NOT_FOUND && (!historyLoaded || tabs != null || projectDir != null)) { // 4.0.2: main thread also after a project switch
                    // the remembered session was deleted on the server (4.1: or it was an OpenCode 1 session)
                    if (hub.settings.lastSessionId == sid) hub.settings.lastSessionId = null
                    projectDir?.let { d -> // 4.1: the project's chat starts again
                        if (hub.settings.projectSession(d) == sid) hub.settings.setProjectSession(d, null)
                        sessionId = ""; startMainSession(); return@launch
                    }
                    if (tabs != null) { // 4.0: the main thread starts again instead of closing the app
                        if (hub.settings.mainSessionId == sid) hub.settings.mainSessionId = null
                        sessionId = ""; startMainSession(); return@launch
                    }
                    finish(); return@launch
                }
                handleFailure(e)
            }
        }
    }

    private fun loadPickers() {
        hub.scope.launch {
            try {
                val api = hub.ensure()
                models = try { api.models() } catch (e: CancellationException) { throw e } catch (_: Exception) { models }
                agents = try { api.agents() } catch (e: CancellationException) { throw e } catch (_: Exception) { agents }
                serverCommands = try { api.commands() } catch (e: CancellationException) { throw e } catch (_: Exception) { serverCommands }
                refreshControls()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.ayar.agent.crash.CrashReporter.nonFatal("chat controls", e)
            }
        }
    }

    /** Real quota (when the server reports it) and the server-measured context window (v2). */
    private fun refreshUsage() {
        val sid = sessionId
        if (sid.isEmpty()) return
        hub.scope.launch {
            try {
                val api = hub.ensure()
                val q = try { api.usageLimits() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                val c = try { api.contextUsage(sid) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (sid != sessionId) return@launch
                quota = q; serverContext = c
                renderUsage()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                renderUsage()
            }
        }
    }

    // ---------------------------------------------------------------- controls

    private fun selectedModel(): ModelInfo? = hub.settings.modelKey?.let { k -> models.firstOrNull { it.key == k } }
    /** 2.6.1: «پیش‌فرض» (no model picked) goes to the online default, never silently to the on-phone model. */
    private suspend fun sendModel(api: com.ayar.agent.api.OpenCodeApi): ModelInfo? = selectedModel() ?: api.onlineDefault()
    /** 4.2.1: the user's agent for online models; the offline agents (tools off) are never picked for them. */
    private fun selectedAgent(): AgentInfo? = hub.settings.agentId?.takeUnless { LocalLlm.isOfflineAgent(it) }
        ?.let { k -> agents.firstOrNull { it.id == k } }

    /** Model the conversation actually uses: last reply's model, else the chosen one. */
    private fun activeModel(): ModelInfo? {
        val p = state.lastProviderId
        val m = state.lastModelId
        val fromUsage = if (p != null && m != null) models.firstOrNull { it.providerId == p && it.modelId == m } else null
        return selectedModel() ?: fromUsage
    }


    /** 5.1: Nova's face in the top-centre header, from the run's real status (she left the message rows). */
    private fun refreshNova() {
        if (!::state.isInitialized) return
        val last = state.items.lastOrNull()
        val toolError = last is com.ayar.agent.chat.ChatItem.Error ||
            (last as? com.ayar.agent.chat.ChatItem.Assistant)?.blocks?.any {
                it.kind == com.ayar.agent.chat.LiveBlock.Kind.TOOL && it.toolStatus == com.ayar.agent.api.ToolStatus.ERROR
            } == true
        val nova = when {
            !state.busy && hub.link == AgentHub.Link.DISCONNECTED &&
                hub.lastStreamError?.kind in setOf(FailureKind.NOT_OPENCODE, FailureKind.VERSION_MISMATCH, FailureKind.UNAUTHORIZED) -> NovaState.ERROR
            !state.busy && hub.link != AgentHub.Link.CONNECTED -> NovaState.SLEEPING // server still waking / stopped
            else -> novaStateFor(state.busy, latest = true,
                runningTool = com.ayar.agent.chat.ChatLook.runningTool(state.items) != null,
                toolError = toolError,
                hasAnswer = (last as? com.ayar.agent.chat.ChatItem.Assistant)?.shownAnswer?.isNotEmpty() == true)
        }
        tabs?.setNovaState(nova); header?.setNova(nova)
    }

    private fun refreshControls() {
        if (!::state.isInitialized) return
        refreshNova()
        val m = selectedModel()
        header?.setModel(m?.name ?: getString(R.string.default_model), free = m?.free == true)
        header?.setFirstMessage(state.items.firstOrNull { it is com.ayar.agent.chat.ChatItem.User }?.let { (it as com.ayar.agent.chat.ChatItem.User).text })
        val busy = state.busy
        if (menuBusy != busy) { menuBusy = busy; invalidateOptionsMenu() } // «توقف» in ⋮ only while working
        refreshSendButton()
        val retry = state.retryMessage
        statusLine.visibility = if (busy && retry != null) View.VISIBLE else View.GONE // the typing dots / live card show plain "working"
        statusLine.text = if (retry != null) getString(R.string.retrying, retry) else getString(R.string.working)
        renderUsage()
    }

    /** Big round button: ■ stops while the agent works (empty composer), ➤ sends (also queues while busy). */
    private fun refreshSendButton() {
        if (!::state.isInitialized) return
        val empty = input.text.isNullOrBlank() && attachments.isEmpty()
        val stop = state.busy && empty
        // 0 = idle (nothing to send), 1 = send, 2 = stop
        val mode = if (stop) 2 else if (empty) 0 else 1
        // Dictation remains available for inserting speech into an existing draft.
        if (::micBtn.isInitialized) micBtn.visibility = View.VISIBLE
        if (mode == sendMode) return
        val first = sendMode == -1
        sendMode = mode
        val apply = {
            sendBtn.setImageResource(if (stop) R.drawable.ic_l_square else R.drawable.ic_l_arrow_up)
            sendBtn.contentDescription = getString(if (stop) R.string.stop else R.string.send)
            // 2.3: gradient send button; stop stays plainly red. 3.1: line icons + ripple
            val fill = if (stop) rounded(color(R.color.stop_bg), 999) else gradientOval()
            sendBtn.background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), fill, null)
            sendBtn.alpha = if (mode == 0) 0.55f else 1f
        }
        if (first || !Motion.enabled()) { apply(); return }
        sendBtn.animate().cancel()
        sendBtn.animate().scaleX(0.6f).scaleY(0.6f).rotation(if (mode == 2) -45f else 0f).setDuration(90).withEndAction {
            apply()
            sendBtn.rotation = 0f
            sendBtn.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
        }.start()
    }

    private fun usageState(): UsageBar.State {
        val limit = activeModel()?.contextLimit ?: 0L
        return UsageBar.compute(quota, serverContext, state.lastContextTokens, limit, state.totals(), state.totalCost(),
            state.quotaError, state.contextOverflow)
    }

    private fun renderUsage() {
        if (!::state.isInitialized) return
        val s = usageState()
        val parts = ArrayList<String>()
        val ctxText = s.contextPercent?.let { getString(R.string.ctx_fill, it) }
        when (s.kind) {
            UsageBar.Kind.QUOTA_ERROR -> {
                parts.add("⛔ " + getString(R.string.quota_out))
                s.error?.message?.let { parts.add(it) }
                s.error?.retryAfterMs?.takeIf { it > 0 }?.let { parts.add(getString(R.string.retry_after, ((it + 999) / 1000).toInt())) }
            }
            UsageBar.Kind.QUOTA -> {
                parts.add(getString(R.string.quota_used, s.percent ?: 0))
                s.quota?.resetsAt?.takeIf { it > System.currentTimeMillis() }?.let {
                    parts.add(getString(R.string.quota_resets, DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)))
                }
                ctxText?.let { parts.add(it) }
            }
            UsageBar.Kind.CONTEXT -> {
                // 3.5.1: compact caption for the header line («۱۲٪ پر · 24K/200K»); the full wording is in the details dialog
                parts.add(s.contextPercent?.let { getString(R.string.ctx_short, it) } ?: getString(R.string.ctx_unknown))
                if (s.contextLimit > 0) parts.add(Bidi.ltr(UsageMath.formatTokens(s.contextUsed) + "/" + UsageMath.formatTokens(s.contextLimit)))
            }
            UsageBar.Kind.HIDDEN -> parts.add(getString(R.string.ctx_unknown))
        }
        // 3.5.1: session totals and cost stay in the details dialog (tap the line); the header caption is one short line
        usageLabel.setLabel(parts.joinToString(" · "))

        val pct = s.percent
        usageProgress.visibility = if (pct == null) View.GONE else View.VISIBLE
        usageProgress.progress = pct ?: 0
        val barColor = when {
            s.kind == UsageBar.Kind.QUOTA_ERROR -> color(R.color.error_text)
            (pct ?: 0) > UsageBar.COMPACT_THRESHOLD -> color(R.color.error_text)
            (pct ?: 0) > 60 -> 0xFFF29900.toInt()
            else -> color(R.color.accent)
        }
        usageProgress.progressTintList = ColorStateList.valueOf(barColor)
        val err = s.kind == UsageBar.Kind.QUOTA_ERROR
        // 3.5.1: nothing at 0 % (a fresh chat); the line lives in the header card, so no background of its own
        val quiet = s.kind == UsageBar.Kind.HIDDEN || (s.kind == UsageBar.Kind.CONTEXT && (pct ?: 0) == 0 && s.totalTokens == 0L && !s.suggestCompact)
        header?.usageSlot?.visibility = if (quiet) View.GONE else View.VISIBLE
        usageActions.background = surfaceCard(Tok.R_M).also { if (err) it.setColor(color(R.color.error_bg)) }
        usageLabel.setTextColor(color(if (err) R.color.error_text else if (s.suggestCompact) R.color.text else R.color.muted))

        usageActions.removeAllViews()
        if (err) {
            // 4.1: never a dead end: one tap to the OpenRouter free backup (when a key is saved) or to the phone's model
            val backup = com.ayar.agent.api.V2Client.openRouterBackup(models).takeIf { hub.settings.openRouterKey.isNotBlank() }
                ?.takeIf { it.key != (selectedModel()?.key ?: "") }
            if (backup != null) usageActions.addView(smallButton(getString(R.string.quota_use_openrouter)) { useBackup(backup) })
            if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN && App.server.llm.anyReady()) usageActions.addView(smallButton(getString(R.string.quota_use_offline)) {
                if (tabs != null) MainTabs.switchMode(this) else startActivity(Intent(this, OfflineChatActivity::class.java))
            })
            usageActions.addView(smallButton(getString(R.string.switch_model)) { openModelSheet() })
            if (backup == null) usageActions.addView(smallButton(getString(R.string.new_session)) { onNewSession() })
        } else if (s.suggestCompact) {
            usageActions.addView(textView(getString(R.string.ctx_high_hint), 12f, R.color.error_text).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, -2, 1f))
            usageActions.addView(smallButton(getString(R.string.new_session)) { onNewSession() })
            usageActions.addView(smallButton(getString(R.string.compact)) { onCompact() })
        }
        usageActions.visibility = if (usageActions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun showUsageDetails() {
        val s = usageState()
        val lines = ArrayList<String>()
        val q = quota
        if (q != null) {
            lines.add(getString(R.string.usage_source_real))
            q.meters.forEach { m ->
                val name = when {
                    m.id == "rolling" -> getString(R.string.meter_rolling)
                    m.id == "weekly" -> getString(R.string.meter_weekly)
                    m.id == "monthly" -> getString(R.string.meter_monthly)
                    else -> getString(R.string.meter_budget)
                }
                lines.add("• " + getString(R.string.quota_meter_line, name, m.usedPercent.toInt()))
            }
        } else lines.add(getString(R.string.usage_source_ctx))
        lines.add("")
        lines.add(s.contextPercent?.let { getString(R.string.ctx_fill, it) } ?: getString(R.string.ctx_unknown))
        if (s.contextLimit > 0) lines.add(Bidi.ltr(UsageMath.formatTokens(s.contextUsed) + " / " + UsageMath.formatTokens(s.contextLimit)))
        lines.add(getString(if (serverContext != null) R.string.usage_ctx_server else R.string.usage_ctx_estimate))
        val t = state.totals()
        if (s.totalTokens > 0) {
            lines.add("")
            lines.add(getString(R.string.session_total, Bidi.ltr(UsageMath.formatTokens(s.totalTokens))))
            lines.add(Bidi.ltr("in " + UsageMath.formatTokens(t.input) + " · out " + UsageMath.formatTokens(t.output) +
                " · cache " + UsageMath.formatTokens(t.cacheRead + t.cacheWrite)))
        }
        UsageMath.formatCost(s.cost).takeIf { it.isNotEmpty() }?.let { lines.add(getString(R.string.cost_label, Bidi.ltr(it))) }
        s.error?.let { lines.add(""); lines.add(getString(R.string.err_server_said, it.message)) }
        val b = AlertDialog.Builder(this).setTitle(R.string.usage_details_title).setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.ok, null)
        if (s.suggestCompact || s.kind == UsageBar.Kind.QUOTA_ERROR) b.setNeutralButton(R.string.new_session) { _, _ -> onNewSession() }
        b.show()
    }

    // ---------------------------------------------------------------- events

    private fun handle(ev: AgentEvent) {
        if (ev.sessionId != null && ev.sessionId != sessionId) return
        if (ev is AgentEvent.Renamed) { title = ev.title; hub.settings.lastSessionTitle = ev.title; return }
        if (ev is AgentEvent.HistoryChanged) { loadHistory(); return }
        // 5.26: the provider says "no key" while a key is saved on the phone — it has not reached the
        // running server yet. Show «کلید هنوز به سرور نرسیده» with a restart button, not the raw error.
        if (ev is AgentEvent.Failed && maybeKeyNotReached(ev.error)) { refreshControls(); updateEmptyState(); return }
        val wasBusy = state.busy
        val atEnd = atBottom()
        when (val ch = state.apply(ev)) {
            // follow new rows only while the user is reading the end; otherwise the ↓ button appears
            is ChatState.Change.Inserted -> { adapter.refresh(); if (atEnd) scrollToEnd() else updateJumpFab() }
            is ChatState.Change.Updated -> scheduleFlush()
            ChatState.Change.Reset -> adapter.refresh()
            ChatState.Change.None -> if (wasBusy != state.busy) { adapter.refresh(); if (atEnd) scrollToEnd() }
        }
        refreshNova() // 5.1: header Nova follows tool/text deltas too, not only busy/idle edges
        if (state.busy && vm.interrupted != null) { vm.resolveInterrupted(); renderInterrupted() } // 3.6: the run is still going on the server
        if (!wasBusy && state.busy && busySince == 0L) busySince = android.os.SystemClock.elapsedRealtime()
        when (ev) {
            is AgentEvent.Usage -> { serverContext = null; renderUsage() }
            is AgentEvent.Idle -> {
                vm.endRun() // 3.6
                refreshControls(); refreshUsage()
                if (wasBusy && !ev.interrupted) afterExchange(leaving = false) // 4.0: shared memory, project notes, compaction
                if (wasBusy && !ev.interrupted) {
                    val ran = if (busySince > 0) android.os.SystemClock.elapsedRealtime() - busySince else 0L
                    // 2.3: a long job that finished gets a small celebration; short replies just the haptic tick
                    if (com.ayar.agent.data.Look.celebrateRun(ran, ev.interrupted)) Celebrate.burst(this, getString(R.string.celebrate_task))
                    else Motion.haptic(list, done = true)
                }
                busySince = 0L
            }
            is AgentEvent.Failed -> { refreshControls(); if (!chainSwitch(ev.error, immediate = false) && !maybeTarsKeyExpired(ev.error)) maybeFallback(ev.error) }
            is AgentEvent.Retry -> { refreshControls(); chainOnRetry(ev) }
            is AgentEvent.Busy -> refreshControls()
            is AgentEvent.TextDelta, is AgentEvent.TextSet, is AgentEvent.ReasoningDelta, is AgentEvent.ToolUpdate -> fb.output()
            else -> Unit
        }
        if (ev is AgentEvent.Idle) fb.pendingTrigger()?.let { t -> fb.clearPending(); doChainSwitch(t) }
        updateEmptyState()
    }

    /** Streaming deltas arrive many times a second; batch row refreshes to ~12 fps. */
    private fun scheduleFlush() {
        if (flushPosted) return
        flushPosted = true
        ui.postDelayed({
            flushPosted = false
            val atEnd = atBottom()
            adapter.refresh()
            if (atEnd) scrollToEnd() else updateJumpFab()
        }, 80)
    }

    private fun scrollToEnd() {
        if (adapter.rowCount > 0) list.post {
            if (adapter.rowCount > 0) list.scrollToPosition(adapter.rowCount - 1)
            updateJumpFab()
        }
    }

    // ---------------------------------------------------------------- composer & slash commands

    private fun updateSlashPopup(text: String) {
        val sugg = SlashCommands.suggestions(text, serverCommands)
        if (sugg.isEmpty()) { popup?.dismiss(); return }
        val data = sugg.map { s ->
            mapOf("t" to "/" + s.name, "d" to (s.builtin?.let { builtinDescription(it) } ?: s.description ?: getString(R.string.server_command)))
        }
        val p = popup ?: ListPopupWindow(this).also { popup = it }
        p.anchorView = input
        p.width = resources.displayMetrics.widthPixels - dp(16)
        p.height = if (sugg.size > 5) dp(260) else ListPopupWindow.WRAP_CONTENT
        p.isModal = false
        p.inputMethodMode = ListPopupWindow.INPUT_METHOD_NEEDED
        p.setAdapter(SimpleAdapter(this, data, android.R.layout.simple_list_item_2, arrayOf("t", "d"), intArrayOf(android.R.id.text1, android.R.id.text2)))
        p.setOnItemClickListener { _, _, pos, _ ->
            p.dismiss()
            val s = sugg[pos]
            val b = s.builtin
            if (b != null) {
                input.setText("")
                runBuiltin(b, "")
            } else {
                input.setText(getString(R.string.slash_prefix_fmt, s.name))
                input.setSelection(input.text.length)
            }
        }
        if (!p.isShowing) p.show()
    }

    private fun builtinDescription(b: SlashCommands.Builtin): String = getString(when (b) {
        SlashCommands.Builtin.NEW -> R.string.cmd_new
        SlashCommands.Builtin.MODELS -> R.string.cmd_models
        SlashCommands.Builtin.AGENT -> R.string.cmd_agent
        SlashCommands.Builtin.COMPACT -> R.string.cmd_compact
        SlashCommands.Builtin.UNDO -> R.string.cmd_undo
        SlashCommands.Builtin.FILES -> R.string.cmd_files
        SlashCommands.Builtin.HELP -> R.string.cmd_help
    })

    private fun onSendOrStop() {
        val text = input.text.toString().trim()
        if (sessionId.isEmpty()) { // 4.0: main thread not created yet (server still starting)
            Toast.makeText(this, R.string.link_connecting, Toast.LENGTH_SHORT).show(); createMainSession(); return
        }
        if (state.busy && text.isEmpty() && attachments.isEmpty()) { userStop(); return }
        if (text.isEmpty() && attachments.isEmpty()) return
        val history = state.turns() // 4.0: the conversation before this message (for the memory query)
        if (!text.startsWith("/")) ThreadMemory.rememberRequest(text)?.let { rememberNow(it) } // 4.0 «یادت باشه»
        if (attachments.isNotEmpty()) {
            val files = attachments.map { it.file }
            val kept = ArrayList(attachments)
            input.setText("")
            attachments.clear(); renderAttachments()
            sendWith(Attachments.shownText(text, files), onFail = {
                // nothing was sent: give the files back so the user can retry
                if (attachments.isEmpty()) { attachments.addAll(kept); renderAttachments() }
            }) { api -> api.prompt(sessionId, text, sendModel(api), agentFor(selectedModel(), text, hasAttachments = true), files, turnContext(text, history)) }
            return
        }
        when (val cmd = SlashCommands.parse(text, serverCommands.map { it.name })) {
            is SlashCommands.Parsed.Local -> { input.setText(""); runBuiltin(cmd.cmd, cmd.args); return }
            is SlashCommands.Parsed.Server -> { input.setText(""); runServerCommand(cmd.name, cmd.args, text); return }
            is SlashCommands.Parsed.Unknown -> {
                Toast.makeText(this, getString(R.string.unknown_command, cmd.name), Toast.LENGTH_SHORT).show()
                return
            }
            null -> Unit
        }
        input.setText("")
        sendWith(text) { api -> api.prompt(sessionId, text, sendModel(api), agentFor(selectedModel(), text), system = turnContext(text, history)) }
    }

    // ---------------------------------------------------------------- 4.0 shared memory (online)

    /** Project folders whose notes this screen already gave the model (notes are read at chat start). */
    private val notesSent = HashSet<String>()

    /** The folder this chat's session lives in. */
    private fun chatDirectory(): String = hub.connectedDirectory?.takeIf { it.isNotBlank() } ?: hub.settings.activeDirectory

    /** 5.3: the last context block sent in this session (hash), so an unchanged block is not re-sent every turn. */
    private var lastContext: Pair<String, Int>? = null

    /**
     * 4.0: the context for this one turn, sent as the message's `system` (OpenCode 1) or hidden text (OpenCode 2): the
     * same profile + relevant memories block the offline chat gets (query = the recent topic, not only this message),
     * the rolling summary of older turns (main thread) and, at the start of a project chat, the project's notes.
     * Null when there is nothing (memory off or not installed): the message goes as before.
     */
    private suspend fun turnContext(text: String, history: List<Pair<String, String>>): String? = try {
        val s = hub.settings
        // 5.3: online budget 300 tokens (was Memory.MAX_BUDGET = 700): the block is stored inside the message and
        // re-read by every later model call, so its size compounds; the offline chat keeps its own budget.
        val mem = if (s.memoryUse) MemoryBridge.recallBlock(ThreadMemory.buildQuery(text, history), ThreadMemory.ONLINE_MEMORY_BUDGET) else null
        val rolling = if (mainThread) MemoryBridge.rolling() else null
        val dir = chatDirectory()
        val notes = if (ThreadMemory.isProjectDir(dir) && notesSent.add(sessionId)) MemoryBridge.readNotes(dir) else null
        val block = ThreadMemory.contextBlock(mem, rolling, notes, dir.substringAfterLast('/'))
        // 5.3: identical to last turn's block = already in the history the model reads; sending it again only
        // grows the context. A changed block (new memories, new rolling summary) still goes.
        if (block != null && lastContext == sessionId to block.hashCode()) null
        else block.also { if (it != null) lastContext = sessionId to it.hashCode() }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    /** «یادت باشه …»: pinned memory at once (the message is still sent). */
    private fun rememberNow(fact: String) {
        hub.scope.launch {
            val ok = MemoryBridge.pin(fact, "online-chat")
            Toast.makeText(this@ChatActivity, if (ok) R.string.mem_pinned_now else R.string.mem_pin_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 4.0: after an exchange (and when the chat is left): every few user turns a summary + facts into the shared memory
     * (online model when it is free, else the on-phone model when it runs, else a plain note), the main thread's rolling
     * summary, a dated line in a project's notes.md, and — main thread only — an OpenCode compaction every
     * [ThreadMemory.COMPACT_EVERY] turns so only the newest turns plus summaries reach the model.
     */
    private fun afterExchange(leaving: Boolean) {
        val sid = sessionId
        if (sid.isEmpty() || !::state.isInitialized || !historyLoaded && leaving) return
        val s = hub.settings
        val turns = state.turns()
        val users = state.userTurns
        if (users == 0) return
        val dir = chatDirectory()
        if (!leaving && ThreadMemory.isProjectDir(dir)) {
            val q = turns.lastOrNull { it.first == "user" }?.second.orEmpty()
            val ans = turns.lastOrNull()?.takeIf { it.first == "assistant" }?.second?.lineSequence()?.firstOrNull { it.isNotBlank() }.orEmpty()
            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) { MemoryBridge.appendNote(dir, "online", q + if (ans.isNotBlank()) " → $ans" else "") }
        }
        val main = mainThread
        val toMemory = s.memoryAuto && MemoryBridge.ready()
        var done = MemoryBridge.summarized(sid)
        if (done > users) { done = users; MemoryBridge.setSummarized(sid, users) } // undo removed turns
        if ((main || toMemory) && ThreadMemory.shouldSummarize(users, done, leaving)) {
            MemoryBridge.setSummarized(sid, users) // at most one attempt per stretch of turns
            val start = ThreadMemory.windowStart(turns.map { it.first }, users - done)
            val fresh = turns.subList(start, turns.size).toList()
            val model = activeModel()
            val chatAgent = agents.firstOrNull { it.id == LocalLlm.CHAT_AGENT_ID }?.id
            val online: (suspend (String) -> String?)? = if (model != null && model.free && !isLocal(model)) { t ->
                hub.ensure().quickAnswer(sid, Memory.SUMMARY_SYSTEM, t, model, chatAgent) { hub.quietSessions.add(it) }
            } else null
            val chatTitle = title?.toString().orEmpty()
            hub.scope.launch {
                MemoryBridge.summarize(sid, users, chatTitle, "online-chat:" + (model?.key ?: "default"), fresh, main, toMemory, online)
            }
        }
        if (main && !leaving && ThreadMemory.shouldCompact(users, MemoryBridge.compactedAt(sid), serverContext?.measured)) autoCompact(sid, users)
    }

    /** 4.0: the main thread's own compaction (OpenCode summarises the old turns; the screen keeps showing them). */
    private fun autoCompact(sid: String, users: Int) {
        val m = activeModel()
        val provider = m?.providerId ?: state.lastProviderId ?: return
        val modelId = m?.modelId ?: state.lastModelId ?: return
        MemoryBridge.setCompactedAt(sid, users)
        hub.scope.launch {
            try {
                hub.ensure().compact(sid, provider, modelId)
                if (sid == sessionId) loadHistory()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { com.ayar.agent.crash.CrashReporter.nonFatal("chat compact", e) }
        }
    }

    /** Shows the user's line, marks busy and runs [call]; failures become an error card (quota → red bar). */
    private fun sendWith(
        shown: String,
        onFail: () -> Unit = {},
        echo: Boolean = true,
        model: ModelInfo? = selectedModel(),
        call: suspend (com.ayar.agent.api.OpenCodeApi) -> Unit,
    ) {
        if (echo) state.addLocalUser(shown)
        if (echo) fb.newTurn() // 4.3: a new turn starts a new fallback chain
        fb.sent(model)
        // 5.16: remember which provider this session talks to, for the daily quota counter
        com.ayar.agent.runtime.ProviderQuota.noteSession(sessionId, model?.providerId)
        scheduleTimeoutWatch()
        adapter.refresh()
        updateEmptyState()
        Motion.haptic(sendBtn, done = false)
        scrollToEnd()
        hub.markBusy(sessionId)
        val runId = vm.beginRun(sessionId, shown) // 3.6: an answer cut by process death is offered «ادامه» / «تلاش دوباره»
        if (busySince == 0L) busySince = android.os.SystemClock.elapsedRealtime()
        refreshControls()
        val sid = sessionId
        hub.scope.launch {
            try {
                if (!ensureLocalRunning(model)) {
                    state.setBusy(false); hub.busySessions.remove(sid); onFail(); refreshControls(); return@launch
                }
                // 2.4: a project without git gets a snapshot before the agent's first change (for «بازبینی تغییرها»)
                if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN) com.ayar.agent.files.ReviewStore.autoSnapshot(hub.settings.activeDirectory)
                call(hub.ensure())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.endRun(runId)
                if (sid != sessionId) return@launch
                onFail()
                state.setBusy(false)
                hub.busySessions.remove(sid)
                val err = (e as? ApiException)?.let {
                    if (it.kind == FailureKind.QUOTA || it.kind == FailureKind.SERVER) ServerError(it.kind.name, it.serverMessage ?: describe(it), it.httpStatus) else null
                }
                if (err != null) {
                    state.apply(AgentEvent.Failed(sid, err)); adapter.refresh(); scrollToEnd()
                    if (!chainSwitch(err, immediate = true) && !maybeTarsKeyExpired(err)) maybeFallback(err)
                } else handleFailure(e)
                refreshControls()
            }
        }
    }

    private fun runServerCommand(name: String, args: String, shown: String) {
        sendWith(shown) { api -> api.runCommand(sessionId, name, args, sendModel(api), agentFor(selectedModel())) }
    }

    private fun runBuiltin(b: SlashCommands.Builtin, args: String) {
        when (b) {
            SlashCommands.Builtin.NEW -> onNewSession()
            SlashCommands.Builtin.MODELS -> openModelSheet(args)
            SlashCommands.Builtin.AGENT -> {
                val a = agents.firstOrNull { it.id.equals(args, true) || it.name.equals(args, true) }
                if (a != null) { hub.settings.agentId = a.id; refreshControls() } else pickAgent()
            }
            SlashCommands.Builtin.COMPACT -> onCompact()
            SlashCommands.Builtin.UNDO -> confirmUndo()
            SlashCommands.Builtin.FILES -> openFiles()
            SlashCommands.Builtin.HELP -> showHelp()
        }
    }

    // ---------------------------------------------------------------- 2.2 offline model

    private fun isLocal(m: ModelInfo?): Boolean = LocalLlm.isLocalProvider(m?.providerId)

    /**
     * The agent for one turn. Offline model: the short-prompt offline agent when the setting is on. Online:
     * the user's own pick always wins; with no pick, plain conversation ([text] given, no attachments, not a
     * project chat) goes to the light fast agent and real work stays on the full default agent (5.3, FastMode).
     * Calls without [text] (retry, continue, fallback resend) keep the full agent, so nothing loses capability.
     */
    private fun agentFor(m: ModelInfo?, text: String? = null, hasAttachments: Boolean = false): AgentInfo? {
        if (!isLocal(m)) {
            selectedAgent()?.let { return it }
            if (text != null && FastMode.route(text, hasAttachments, ThreadMemory.isProjectDir(chatDirectory())) == FastMode.Route.FAST)
                return AgentInfo(FastMode.AGENT_ID, "fast", null)
            return null
        }
        // 2.4.1: the Coder models cannot run tools (they print the tool JSON as text and loop): chat-only agent, always
        val lm = LocalLlm.model(m?.modelId)
        if (lm != null && lm.chatOnly) return AgentInfo(LocalLlm.CHAT_AGENT_ID, "offline-chat", null)
        return if (hub.settings.offlineShortPrompt) AgentInfo(LocalLlm.AGENT_ID, "offline", null) else selectedAgent()
    }

    private var chatOnlyNoticeShown = false

    private fun offlineModelInfo(): ModelInfo {
        // 2.4.1: the fallback resends a real (often file) task, so an installed tool-capable model wins over a chat-only pick
        val lm = App.server.llm.let { l ->
            val inst = l.installedModels()
            inst.firstOrNull { it.id == l.selected().id && it.agentTools } ?: inst.firstOrNull { it.agentTools }
                ?: inst.firstOrNull { it.id == l.selected().id } ?: inst.first()
        }
        return models.firstOrNull { it.key == LocalLlm.modelKey(lm) }
            ?: ModelInfo(LocalLlm.PROVIDER_ID, lm.id, lm.title, LocalLlm.PROVIDER_NAME, free = true, contextLimit = App.server.llm.ctx().toLong())
    }

    /** Starts the on-phone model before a message goes to it (loading takes a few seconds to a minute). */
    private suspend fun ensureLocalRunning(m: ModelInfo?): Boolean {
        if (!isLocal(m)) return true
        val llm = App.server.llm
        LocalLlm.MODELS.firstOrNull { it.id == m?.modelId }?.let { if (llm.modelInstalled(it)) hub.settings.offlineModel = it.id }
        LocalLlm.model(m?.modelId)?.takeIf { it.chatOnly && !chatOnlyNoticeShown }?.let {
            chatOnlyNoticeShown = true
            state.addNotice(getString(R.string.llm_chat_only_notice, it.title, LocalLlm.DEFAULT_MODEL.title)); adapter.refresh(); scrollToEnd()
        }
        if (llm.status == com.ayar.agent.runtime.ServerStatus.RUNNING && llm.runningModel?.id == llm.selected().id) { llm.touch(); return true }
        state.addNotice(getString(R.string.llm_starting, llm.selected().title)); adapter.refresh(); scrollToEnd()
        // 2.4.1: start the model that was picked (ensureRunning() kept a different model that happened to be running)
        val ok = llm.start(llm.selected().takeIf { llm.modelInstalled(it) } ?: llm.installedModels().firstOrNull() ?: llm.selected())
        if (!ok) { state.addNotice(describeLlmStart(llm.startError)); adapter.refresh(); scrollToEnd() }
        return ok
    }

    private var fallbackTriedFor: String? = null

    /** An online model failed (quota / network): resend the same message to the offline model, once, with a notice. */
    private var keyNotReachedShownAt = 0L

    /**
     * 5.26: a saved key that never reached OpenCode (saved while work was running, before the pending
     * restart). The provider answers "no key" / 401 although the key is on the phone: say
     * «کلید هنوز به سرور نرسیده» and offer «الان ریستارت کن» instead of the raw English error.
     * An explicit no-key message wins over the Tars-expiry reading; a bare Tars 401 stays Tars expiry.
     */
    private fun maybeKeyNotReached(err: ServerError): Boolean {
        if (hub.settings.mode != com.ayar.agent.data.ServerMode.BUILTIN) return false
        val pid = fb.current?.providerId ?: selectedModel()?.providerId ?: state.lastProviderId ?: return false
        val s = hub.settings
        val saved = when {
            pid == com.ayar.agent.runtime.Tars.PROVIDER_ID -> s.tarsKey.isNotBlank()
            pid == "openrouter" -> s.openRouterKey.isNotBlank()
            else -> com.ayar.agent.runtime.FreeProviders.byId(pid)?.let { s.freeProviderKey(it).isNotBlank() } ?: false
        }
        if (!com.ayar.agent.runtime.KeyRestart.keyNotReached(err.status, err.message, saved)) return false
        if (pid == com.ayar.agent.runtime.Tars.PROVIDER_ID &&
            !com.ayar.agent.runtime.KeyRestart.saysNoKey(err.message)) return false
        val now = System.currentTimeMillis()
        if (now - keyNotReachedShownAt < 10_000L) return true // the same failure often arrives twice
        keyNotReachedShownAt = now
        state.addNotice(getString(R.string.fp_key_not_reached)); adapter.refresh(); scrollToEnd()
        AlertDialog.Builder(this).setMessage(R.string.fp_key_not_reached)
            .setPositiveButton(R.string.fp_restart_now) { _, _ -> hub.restartServerNow() }
            .setNegativeButton(R.string.cancel, null).show()
        return true
    }

    /** 4.2: a Tars model refused the key (they expire after 30 days): say so and offer Settings → online model. */
    private fun maybeTarsKeyExpired(err: ServerError): Boolean {
        val pid = selectedModel()?.providerId ?: state.lastProviderId
        if (!com.ayar.agent.runtime.Tars.isKeyError(pid, err.status, err.message)) return false
        state.addNotice(getString(R.string.tars_key_expired)); adapter.refresh(); scrollToEnd()
        AlertDialog.Builder(this).setMessage(R.string.tars_key_expired)
            .setPositiveButton(R.string.tars_open_settings) { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_MODELS))
            }
            .setNegativeButton(R.string.cancel, null).show()
        return true
    }

    // ---------------------------------------------------------------- 4.3 model fallback chain

    /** Per-screen state of the chain for the current turn (pure decisions live in [ModelFallback]). */
    private val fb = FallbackTurn()

    private class FallbackTurn {
        val tried = HashSet<String>()
        var current: ModelInfo? = null
        var sentAt = 0L
        var lastOutputAt = 0L
        private var pending: ModelFallback.Trigger? = null
        var stopped = false
        var watch = 0
        fun newTurn() { tried.clear(); current = null; pending = null; stopped = false }
        fun sent(m: ModelInfo?) { current = m; sentAt = System.currentTimeMillis(); lastOutputAt = 0L; watch++ }
        fun output() { lastOutputAt = System.currentTimeMillis() }
        fun setPending(t: ModelFallback.Trigger) { pending = t }
        fun pendingTrigger() = pending
        fun clearPending() { pending = null }
    }

    private fun chainOn(): Boolean = hub.settings.fallbackChain && hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN

    /** The Stop button (or ⋮ › Stop): the user's stop never triggers a fallback. */
    private fun userStop() {
        fb.stopped = true; fb.clearPending()
        abort()
    }

    /**
     * A failed turn: when the chain is on and the error qualifies, the same turn goes to the next model. With
     * [immediate] (the prompt call itself failed) it switches now, otherwise on the run's Idle (or after 3 s).
     */
    private fun chainSwitch(err: ServerError, immediate: Boolean): Boolean {
        if (!chainOn() || fb.stopped) return false
        val t = ModelFallback.trigger(err) ?: return false
        if (isLocal(fb.current ?: selectedModel())) return false // the on-phone model is the end of the chain
        if (immediate) { doChainSwitch(t); return true }
        fb.setPending(t)
        val w = fb.watch
        ui.postDelayed({ if (fb.watch == w && fb.pendingTrigger() == t) { fb.clearPending(); doChainSwitch(t) } }, 3000)
        return true
    }

    /** OpenCode retries a rate limit / provider error forever: after a few retries, stop it and move on. */
    private fun chainOnRetry(ev: AgentEvent.Retry) {
        if (!chainOn() || fb.stopped || fb.pendingTrigger() != null) return
        if (isLocal(fb.current ?: selectedModel())) return
        val t = ModelFallback.retryTrigger(ev.error, ev.attempt) ?: return
        fb.setPending(t)
        abort() // → Idle(interrupted) → doChainSwitch
    }

    /** 4.3: no output long after sending: treat as a timeout (checked every 15 s while busy). */
    private fun scheduleTimeoutWatch() {
        val w = fb.watch
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (fb.watch != w || !state.busy || fb.stopped || isDestroyed) return
                val waiting = hub.pendingPermissions.values.any { it.sessionId == sessionId }
                if (chainOn() && !isLocal(fb.current ?: selectedModel()) && fb.pendingTrigger() == null &&
                    ModelFallback.timedOut(fb.sentAt, fb.lastOutputAt, System.currentTimeMillis(), waiting)) {
                    fb.setPending(ModelFallback.Trigger.TIMEOUT); abort(); return
                }
                ui.postDelayed(this, 15_000)
            }
        }, 15_000)
    }

    private fun triggerText(t: ModelFallback.Trigger): String = getString(when (t) {
        ModelFallback.Trigger.QUOTA -> R.string.fb_why_quota
        ModelFallback.Trigger.GONE -> R.string.fb_why_gone
        ModelFallback.Trigger.PROVIDER -> R.string.fb_why_provider
        ModelFallback.Trigger.AUTH -> R.string.fb_why_auth
        ModelFallback.Trigger.TIMEOUT -> R.string.fb_why_timeout
        ModelFallback.Trigger.NETWORK -> R.string.fb_why_network
    })

    private fun doChainSwitch(t: ModelFallback.Trigger) {
        if (fb.stopped) return
        val text = state.lastUserText() ?: return
        val sid = sessionId
        hub.scope.launch {
            val fresh = try { hub.ensure().models() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (sid != sessionId || fb.stopped) return@launch
            if (fresh != null && fresh.isNotEmpty()) models = fresh
            val now = System.currentTimeMillis()
            val current = fb.current ?: selectedModel() ?: activeModel() ?: com.ayar.agent.api.V2Client.pickFreeDefault(models)
            current?.let { fb.tried.add(it.key); if (ModelFallback.cools(t)) FallbackCooling.map[it.key] = now + ModelFallback.COOLDOWN_MS }
            val llm = App.server.llm
            val offline = if (llm.anyReady()) runCatching { offlineModelInfo() }.getOrNull() else null
            val chain = ModelFallback.chain(models, current, ModelFallback.parseOrder(hub.settings.fallbackOrder),
                hub.settings.openRouterKey.isNotBlank(), hub.settings.tarsKey.isNotBlank(), offline,
                hub.settings.fallbackFreeProviderIds()) // 5.14: fresh health-check reds are skipped for a while
            val next = ModelFallback.next(chain, fb.tried, FallbackCooling.map, now)
            val from = current?.name?.let { ChatChrome.shortModelName(it) } ?: getString(R.string.default_model)
            if (next == null) {
                state.addNotice(getString(R.string.fb_none_left, from, triggerText(t))); adapter.refresh(); scrollToEnd()
                return@launch
            }
            fb.tried.add(next.key)
            state.clearQuotaError()
            state.addNotice(getString(R.string.fb_switched, from, triggerText(t), ChatChrome.shortModelName(next.name)))
            adapter.refresh(); scrollToEnd()
            // online fallbacks keep the online agent (`build` by default); only the on-phone model gets its own agent
            sendWith(text, echo = false, model = next) { api -> api.prompt(sessionId, text, next, agentFor(next)) }
        }
    }

    private fun maybeFallback(err: ServerError) {
        val llm = App.server.llm
        val text = state.lastUserText()
        val reason = OfflineFallback.decide(
            hub.settings.offlineFallback, hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN && llm.anyReady(),
            selectedModel()?.providerId ?: state.lastProviderId, err, fallbackTriedFor == text, text,
        ) ?: return
        fallbackTriedFor = text
        state.addNotice(getString(if (reason == OfflineFallback.Reason.QUOTA) R.string.fallback_quota else R.string.fallback_network))
        adapter.refresh(); scrollToEnd()
        val m = offlineModelInfo()
        sendWith(text!!, echo = false, model = m) { api -> api.prompt(sessionId, text, m, agentFor(m)) }
    }

    private fun showHelp() {
        val sb = StringBuilder()
        SlashCommands.Builtin.entries.forEach { sb.append('/').append(it.word).append(" — ").append(builtinDescription(it)).append('\n') }
        if (serverCommands.isNotEmpty()) {
            sb.append('\n').append(getString(R.string.server_commands)).append(":\n")
            serverCommands.forEach { c -> sb.append('/').append(c.name).append(c.description?.let { " — $it" } ?: "").append('\n') }
        }
        sb.append('\n').append(getString(R.string.help_long_press))
        AlertDialog.Builder(this).setTitle(R.string.help_commands_title).setMessage(sb.toString().trim())
            .setPositiveButton(R.string.ok, null).show()
    }

    // ---------------------------------------------------------------- actions

    private fun abort() {
        val sid = sessionId
        hub.scope.launch {
            try { hub.ensure().abort(sid) } catch (e: CancellationException) { throw e } catch (e: Exception) { handleFailure(e) }
        }
    }

    override fun onNewSession() {
        hub.scope.launch {
            try {
                val main = tabs != null
                val project = projectDir
                val s = hub.ensure().createSession((project ?: if (main) hub.settings.mainSessionDir else hub.settings.activeDirectory).ifBlank { null })
                if (main) { hub.settings.mainSessionId = s.id; MemoryBridge.clearRolling() } // 4.0 «موضوع تازه»: a new main thread
                if (project != null) hub.settings.setProjectSession(project, s.id) // 4.1: «گفتگوی تازه» in a project
                openSession(s.id, s.title)
                state.addNotice(getString(if (main) R.string.thread_new_topic_done else R.string.new_session_done))
                adapter.refresh()
                hub.visibleSession = s.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure(e)
            }
        }
    }

    override fun onSwitchModel() = openModelSheet()

    override fun onCompact() {
        val m = activeModel()
        val provider = m?.providerId ?: state.lastProviderId
        val modelId = m?.modelId ?: state.lastModelId
        val sid = sessionId
        state.addNotice(getString(R.string.compacting)); adapter.refresh(); scrollToEnd()
        hub.scope.launch {
            try {
                hub.ensure().compact(sid, provider, modelId)
                if (sid != sessionId) return@launch
                Toast.makeText(this@ChatActivity, R.string.compact_done, Toast.LENGTH_SHORT).show()
                loadHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.kind == FailureKind.BAD_RESPONSE && e.serverMessage == "no model") {
                    Toast.makeText(this@ChatActivity, R.string.compact_need_model, Toast.LENGTH_LONG).show()
                    openModelSheet()
                } else handleFailure(e)
            } catch (e: Exception) {
                handleFailure(e)
            }
        }
    }

    private fun confirmUndo() {
        AlertDialog.Builder(this).setTitle(R.string.undo).setMessage(R.string.undo_confirm)
            .setPositiveButton(R.string.undo) { _, _ -> undo() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun undo() {
        val sid = sessionId
        hub.scope.launch {
            try {
                val api = hub.ensure()
                val history = api.messages(sid)
                val target = ChatState.lastUserMessageId(history)
                if (target == null) {
                    Toast.makeText(this@ChatActivity, R.string.undo_nothing, Toast.LENGTH_SHORT).show(); return@launch
                }
                if (sid in hub.busySessions) try { api.abort(sid) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* already stopped: revert below still runs */ }
                api.revert(sid, target)
                if (sid != sessionId) return@launch
                // put the reverted message back in the composer, like the OpenCode TUI
                val text = history.firstOrNull { it is com.ayar.agent.api.HistoryItem.User && it.id == target }
                    ?.let { (it as com.ayar.agent.api.HistoryItem.User).text } ?: ""
                if (input.text.isEmpty() && text.isNotEmpty()) { input.setText(text); input.setSelection(input.text.length) }
                snack.show(getString(R.string.undo_done), getString(R.string.redo), 12_000L) { redo(sid, text) }
                loadHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure(e)
            }
        }
    }

    /** Redo after undo: v1 `unrevert`, v2 clears the staged revert. */
    private fun redo(sid: String, restoredText: String) {
        hub.scope.launch {
            try {
                hub.ensure().unrevert(sid)
                if (sid != sessionId) return@launch
                if (restoredText.isNotEmpty() && input.text.toString() == restoredText) input.setText("")
                Toast.makeText(this@ChatActivity, R.string.redo_done, Toast.LENGTH_SHORT).show()
                loadHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure(e)
            }
        }
    }

    // ---------------------------------------------------------------- attachments (1.3)

    private fun pickFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(i, REQ_ATTACH)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_file_picker, Toast.LENGTH_LONG).show()
        }
    }

    private fun addUris(uris: List<Uri>) {
        hub.scope.launch {
            for (uri in uris) {
                val (name, size, mime) = withContext(Dispatchers.IO) { describeUri(uri) }
                val reject = Attachments.check(attachments.map { it.file }, size ?: 0L)
                if (reject != null) { attachmentRejected(name, reject); continue }
                try {
                    val pf = withContext(Dispatchers.IO) {
                        val bytes = contentResolver.openInputStream(uri)?.use { readLimited(it) } ?: throw java.io.IOException("open")
                        val f = Attachments.create(name, mime, bytes)
                        ChatViewModel.Pending(f, if (Attachments.isImage(f.mime)) thumbnail(bytes) else null)
                    }
                    val again = Attachments.check(attachments.map { it.file }, pf.file.size)
                    if (again != null) { attachmentRejected(name, again); continue }
                    attachments.add(pf)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TooBig) {
                    attachmentRejected(name, Attachments.Reject.TOO_BIG)
                } catch (e: Exception) {
                    Toast.makeText(this@ChatActivity, getString(R.string.attach_failed, name), Toast.LENGTH_LONG).show()
                }
            }
            renderAttachments()
        }
    }

    private class TooBig : java.io.IOException("too big")

    private fun readLimited(ins: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > Attachments.MAX_FILE_BYTES) throw TooBig()
        }
        return out.toByteArray()
    }

    private fun describeUri(uri: Uri): Triple<String, Long?, String?> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size: Long? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { i -> c.getString(i)?.let { name = it } }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { i -> size = c.getLong(i) }
                }
            }
        } catch (e: Exception) {
            // size is only a hint for the attachment chip; the file is still attached
            com.ayar.agent.crash.CrashReporter.nonFatal("attachment size", e)
        }
        return Triple(name, size, contentResolver.getType(uri))
    }

    private fun thumbnail(bytes: ByteArray): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        val target = dp(56)
        while (o.outWidth / (sample * 2) >= target && o.outHeight / (sample * 2) >= target) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }

    private fun attachmentRejected(name: String, r: Attachments.Reject) {
        val msg = when (r) {
            Attachments.Reject.TOO_BIG -> getString(R.string.attach_too_big, name, Attachments.formatSize(Attachments.MAX_FILE_BYTES))
            Attachments.Reject.TOO_MANY -> resources.getQuantityString(R.plurals.attach_too_many, Attachments.MAX_FILES, Attachments.MAX_FILES)
            Attachments.Reject.TOTAL_TOO_BIG -> getString(R.string.attach_total_too_big, Attachments.formatSize(Attachments.MAX_TOTAL_BYTES))
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** Thumbnail / file chips above the composer, each with ✕ to remove it before sending. */
    private fun renderAttachments() {
        vm.saveAttachments() // 3.6: paths in SavedStateHandle
        attachStrip.removeAllViews()
        for (pf in attachments) {
            val chip = horizontal(this).apply {
                background = rounded(color(R.color.surface), 12, color(R.color.border))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            if (pf.thumb != null) {
                chip.addView(ImageView(this).apply {
                    setImageBitmap(pf.thumb); scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = pf.file.name
                    clipToOutline = true
                    background = rounded(color(R.color.code_bg), 8)
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            } else {
                chip.addView(textView("📄", 22f), wrapWrap())
            }
            val info = vertical(this).apply { setPadding(dp(6), 0, dp(2), 0) }
            info.addView(textView(Bidi.ltr(pf.file.name), 12.5f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; maxWidth = dp(140) })
            info.addView(textView(Bidi.ltr(Attachments.formatSize(pf.file.size)), 11f, R.color.muted))
            chip.addView(info, wrapWrap())
            chip.addView(textView("✕", 15f, R.color.muted).apply {
                setPadding(dp(8), dp(4), dp(6), dp(4))
                contentDescription = getString(R.string.remove)
                isClickable = true
                setOnClickListener { attachments.remove(pf); renderAttachments() }
            }, wrapWrap())
            attachStrip.addView(chip, wrapWrap().apply { marginEnd = dp(6) })
        }
        attachScroll.visibility = if (attachments.isEmpty()) View.GONE else View.VISIBLE
        refreshSendButton()
    }

    // ---------------------------------------------------------------- voice input (1.3)

    private fun startVoice() {
        if (speechInput != null) { speechInput?.stop(); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_VOICE_PERMISSION)
            return
        }
        val lang = hub.settings.voiceLang
        val recognizer = InlineSpeechInput(this, lang.tag,
            onResult = { spoken ->
                speechInput = null; renderVoiceButton(false)
                if (spoken.isNullOrBlank()) { Toast.makeText(this, R.string.voice_no_speech, Toast.LENGTH_SHORT).show(); return@InlineSpeechInput }
                val r = SpeechText.insert(input.text.toString(), input.selectionStart, input.selectionEnd, spoken)
                input.setText(r.text); input.setSelection(r.cursor.coerceIn(0, input.text.length)); input.requestFocus()
            },
            onError = {
                speechInput = null; renderVoiceButton(false)
                Toast.makeText(this, R.string.voice_error, Toast.LENGTH_LONG).show()
            })
        if (!recognizer.start()) { noRecognizer(); return }
        speechInput = recognizer
        renderVoiceButton(true)
    }

    private fun renderVoiceButton(active: Boolean) {
        micBtn.setImageResource(if (active) R.drawable.ic_l_circle_stop else R.drawable.ic_l_mic)
        micBtn.imageTintList = ColorStateList.valueOf(color(if (active) R.color.error_text else R.color.icon))
        micBtn.contentDescription = getString(if (active) R.string.stop else R.string.voice_input)
    }

    private fun noRecognizer() {
        AlertDialog.Builder(this).setTitle(R.string.voice_input).setMessage(R.string.voice_unavailable)
            .setPositiveButton(R.string.ok, null).show()
    }

    private fun chooseVoiceLanguage() {
        val next = hub.settings.voiceLang.other()
        hub.settings.voiceLang = next
        Toast.makeText(this, getString(R.string.voice_lang_now, getString(if (next == VoiceLang.FA) R.string.lang_fa else R.string.lang_en)), Toast.LENGTH_SHORT).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_ATTACH -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { c -> for (k in 0 until c.itemCount) c.getItemAt(k).uri?.let { uris.add(it) } }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
                if (uris.isNotEmpty()) addUris(uris)
            }
        }
    }

    private fun openFiles() {
        startActivity(Intent(this, DiffActivity::class.java).putExtra(EXTRA_SESSION, sessionId))
    }

    override fun onCopyText(text: CharSequence) = copyToClipboard(text)

    /** 5.12: memories behind the «از حافظه استفاده شد» badge — see them, fix or delete/mute on the spot. */
    override fun onMemoryBadge() {
        val used = MemoryBridge.lastUsed
        if (used.isEmpty() && !MemoryBridge.lastTasteUsed) return
        val labels = used.map { it.text }.toTypedArray()
        val msg = if (MemoryBridge.lastTasteUsed) getString(R.string.mem_used_taste) else null
        android.app.AlertDialog.Builder(this).setTitle(R.string.mem_used_title).setMessage(msg)
            .setItems(labels) { _, i ->
                val item = used[i]
                android.app.AlertDialog.Builder(this).setTitle(item.text)
                    .setItems(arrayOf(getString(R.string.mem_edit), getString(R.string.mem_mute), getString(R.string.delete))) { _, j ->
                        when (j) {
                            0 -> {
                                val e = android.widget.EditText(this).apply { setText(item.text); minLines = 3 }
                                android.app.AlertDialog.Builder(this).setTitle(R.string.mem_edit).setView(e)
                                    .setPositiveButton(R.string.save) { _, _ ->
                                        val t = e.text.toString().trim()
                                        if (t.isNotEmpty() && !com.ayar.agent.runtime.Memory.looksSecret(t))
                                            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                                App.server.toolkit.runTool(com.ayar.agent.runtime.Memory.editCommand(item.id, t, item.kind))
                                            }
                                    }.setNegativeButton(R.string.cancel, null).show()
                            }
                            1 -> hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                App.server.toolkit.runTool(com.ayar.agent.runtime.Memory.muteCommand(item.id, true))
                            }
                            else -> android.app.AlertDialog.Builder(this).setMessage(R.string.mem_delete_q)
                                .setPositiveButton(R.string.delete) { _, _ ->
                                    hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        App.server.toolkit.runTool(com.ayar.agent.runtime.Memory.forgetCommand(listOf(item.id)))
                                    }
                                }.setNegativeButton(R.string.cancel, null).show()
                        }
                    }.show()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    // 3.4: the text-selection toolbar (HyperOS floating action mode) is closed before the list changes under it
    private var actionMode: android.view.ActionMode? = null
    override fun onActionModeStarted(mode: android.view.ActionMode?) { super.onActionModeStarted(mode); actionMode = mode }
    override fun onActionModeFinished(mode: android.view.ActionMode?) { super.onActionModeFinished(mode); if (actionMode === mode) actionMode = null }
    override fun onBeforeListUpdate() { runCatching { actionMode?.finish() }; actionMode = null }

    private fun shareLastAnswer() {
        val a = state.lastAnswer()
        if (a == null) { Toast.makeText(this, R.string.no_answer, Toast.LENGTH_SHORT).show(); return }
        // 3.0.1: an Intent over ~1 MB crashed with TransactionTooLargeException; share at most 200 000 chars as text
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, if (a.length > 200_000) a.take(200_000) + "\n…" else a)
        runCatching { startActivity(Intent.createChooser(send, getString(R.string.share))) }
            .onFailure { Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show() }
    }

    // ---------------------------------------------------------------- 4.5 voice conversation

    private val voiceHost = object : VoiceHost {
        override val voiceOnline = true
        override fun voiceSend(text: String): Boolean {
            if (sessionId.isEmpty() || !::state.isInitialized || state.busy) return false
            val draft = input.text.toString()
            input.setText(text)
            onSendOrStop()
            if (input.text.isNullOrEmpty() && draft.isNotEmpty()) input.setText(draft)
            return true
        }
        override fun voiceBusy(): Boolean = ::state.isInitialized && state.busy
        override fun voiceLastAnswer(): String? = if (::state.isInitialized) state.lastAnswer() else null
        override fun voiceApproval(): VoiceApproval? = hub.pendingPermissions.values.firstOrNull { it.sessionId == sessionId }?.let { r ->
            VoiceApproval(r.id, r.message?.takeIf { it.isNotBlank() } ?: (r.action + " " + r.resources.take(2).joinToString(" ")).trim())
        }
        override fun voiceDecide(id: String, allow: Boolean) {
            val r = hub.pendingPermissions[id] ?: return
            onPermission(r, if (allow) PermissionDecision.ONCE else PermissionDecision.REJECT)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_VOICE_PERMISSION) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) startVoice()
            else Toast.makeText(this, R.string.voice_permission_denied, Toast.LENGTH_LONG).show()
            return
        }
        VoiceModeView.onPermission(this, requestCode, grantResults)
    }

    override fun onPermission(req: PermissionReq, decision: PermissionDecision) {
        val ch = state.answerPermission(req.id, decision)
        if (ch is ChatState.Change.Updated) adapter.refresh()
        hub.reply(req, decision) { e -> showError(e) }
    }

    /** 4.1: the free quota ran out: switch to the OpenRouter free backup and send the last message again. */
    private fun useBackup(m: ModelInfo) {
        hub.settings.modelKey = m.key
        state.clearQuotaError()
        refreshControls()
        val text = state.lastUserText() ?: return
        state.addNotice(getString(R.string.quota_switched, m.name)); adapter.refresh(); scrollToEnd()
        sendWith(text, echo = false, model = m) { api -> api.prompt(sessionId, text, m, agentFor(m)) }
    }

    private fun openModelSheet(query: String = "") {
        if (models.isEmpty()) {
            Toast.makeText(this, R.string.loading, Toast.LENGTH_SHORT).show()
            loadPickers(); return
        }
        ModelSheet(this, hub.settings, models, hub.settings.modelKey, query) { m ->
            hub.settings.modelKey = m?.key
            state.clearQuotaError()
            refreshControls()
        }.show()
    }

    private fun pickAgent() {
        if (agents.isEmpty()) { loadPickers(); return }
        val labels = ArrayList<CharSequence>()
        labels.add(getString(R.string.default_agent))
        val agents = agents.filterNot { LocalLlm.isOfflineAgent(it.id) } // 4.2.1
        // 5.16: known agents get a localized name/description; custom agents keep the server's own text
        agents.forEach { a ->
            val label = AgentDisplay.label(a.id)
            val name = label?.let { getString(it.nameRes) } ?: a.name
            val desc = label?.let { getString(it.descriptionRes) } ?: a.description
            labels.add(name + (desc?.let { "\n" + it.take(90) } ?: ""))
        }
        val cur = hub.settings.agentId?.let { id -> agents.indexOfFirst { it.id == id } + 1 } ?: 0
        AlertDialog.Builder(this).setTitle(R.string.agent)
            .setSingleChoiceItems(labels.toTypedArray(), cur) { d, w ->
                hub.settings.agentId = if (w == 0) null else agents[w - 1].id
                refreshControls()
                d.dismiss()
            }.show()
    }

    private fun rename() {
        val e = EditText(this).apply { setText(title); setSingleLine(); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(vertical(this, 16).apply { addView(e, matchWrap()) })
            .setPositiveButton(R.string.ok) { _, _ ->
                val t = e.text.toString().trim()
                if (t.isNotEmpty()) hub.scope.launch {
                    try { hub.ensure().renameSession(sessionId, t); title = t } catch (ex: CancellationException) { throw ex } catch (ex: Exception) { showError(ex) }
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** 4.2: the ⋮ menu shared with the offline chat ([ChatMenu]: same order, labels and icons). */
    override fun menuBranches() = ChatMenu.branches()

    override fun onCreateOptionsMenu(menu: Menu): Boolean { ChatMenu.create(this, menu); return true }

    override fun branchMenuShown(): Boolean = tabs?.chatShowing ?: true // 4.0

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val busy = ::state.isInitialized && state.busy
        ChatMenu.prepare(this, menu, ChatChrome.MenuCtx(online = true, busy = busy, agents = agents.isNotEmpty()),
            selectedModel()?.name ?: getString(R.string.default_model),
            selectedAgent()?.let { a -> AgentDisplay.label(a.id)?.let { getString(it.nameRes) } ?: a.name }
                ?: getString(R.string.default_agent)) { it == Entry.PRIVATE_MODE && hub.settings.privateMode }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val e = ChatMenu.entry(item) ?: return super.onOptionsItemSelected(item)
        when (e) {
            Entry.NEW_CHAT -> onNewSession()
            Entry.STOP -> userStop()
            Entry.MODEL -> openModelSheet()
            Entry.IMAGE_STUDIO -> startActivity(Intent(this, ImageStudioActivity::class.java))
            Entry.RENAME -> rename()
            Entry.UNDO -> confirmUndo()
            Entry.COMPACT -> onCompact()
            Entry.FILES -> openFiles()
            Entry.SHARE -> shareLastAnswer()
            Entry.DELETE -> confirmDeleteChat()
            Entry.PRIVATE_MODE -> PrivateModeUi.toggle(this, !hub.settings.privateMode) { renderPrivate(); invalidateOptionsMenu() }
            Entry.AGENT -> pickAgent()
            Entry.REFRESH -> { loadHistory(); loadPickers() }
            Entry.HELP -> showHelp()
            Entry.PERSONA, Entry.AGENT_MODE, Entry.THINKING, Entry.PRIVATE, Entry.AGENT_RUNS -> Unit // offline only
        }
        return true
    }

    /** 4.2 «حذف این گفتگو»: deletes this OpenCode session and starts a fresh one in the same place. */
    private fun confirmDeleteChat() {
        val sid = sessionId
        if (sid.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(R.string.ochat_delete_q)
            .setPositiveButton(R.string.delete) { _, _ ->
                hub.scope.launch {
                    try {
                        hub.ensure().deleteSession(sid)
                        val s = hub.settings
                        if (s.mainSessionId == sid) s.mainSessionId = null
                        if (s.lastSessionId == sid) s.lastSessionId = null
                        projectDir?.let { d -> if (s.projectSession(d) == sid) s.setProjectSession(d, null) }
                        if (tabs != null || projectDir != null) onNewSession() else finish()
                    } catch (ex: CancellationException) { throw ex } catch (ex: Exception) { handleFailure(ex) }
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        const val EXTRA_SESSION = "session"
        const val EXTRA_TITLE = "title"
        const val EXTRA_DIRECTORY = "directory"
        const val EXTRA_DRAFT = "draft"
        const val EXTRA_NEW_CHAT = "new_chat" // 5.15 share-to-Nova: open a fresh main thread for the shared draft
        private const val REQ_ATTACH = 41
        private const val REQ_VOICE_PERMISSION = 43
    }
}

/**
 * 4.1: a chat on its own screen above the main chat (a project's chat, a past chat from the history). ChatActivity is
 * singleTop for its main chat, so these get their own class (standard launch mode) and never replace the main thread.
 */
class ChatPageActivity : ChatActivity()
