package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.chat.ChatChrome
import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineFiles
import com.ayar.agent.chat.OfflineImages
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.files.FileKinds
import com.ayar.agent.files.PdfText
import com.ayar.agent.runtime.LinuxRuntime
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.LoopGuard
import com.ayar.agent.runtime.Memory
import com.ayar.agent.runtime.MemoryBridge
import com.ayar.agent.chat.ThreadMemory
import com.ayar.agent.runtime.LocalModel
import com.ayar.agent.runtime.Toolkit
import com.ayar.agent.text.Markdown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 2.2 «گفتگوی آفلاین»: plain chat with the on-phone model straight through llama-server's OpenAI-compatible API, so it
 * works even when OpenCode is not running (no tools: questions, explanations, code snippets).
 *
 * 2.7: chats are saved (JSON in app storage: list, new, rename, delete, continue), text/code/PDF files can be attached
 * (📎, or «ارسال به گفتگوی آفلاین» in the file manager; the text goes into the message within the model's context),
 * long-press on a message: copy, select, regenerate the last answer, edit and resend the last question; answers show
 * code blocks with a copy button; optional per-chat «نقش» (instructions added to the system prompt).
 *
 * 2.8: pictures (gallery / file manager / Nova files) go to a model with vision (Qwen3.5 4B, Gemma 4 E4B) as
 * image_url data URLs (downscaled to 1024 px, JPEG), with thumbnails in chips and bubbles and a copy in app storage
 * for saved chats; «متن عکس (OCR)» when the toolkit's OCR is installed; 🎤 voice notes transcribed by whisper when the
 * toolkit's speech-to-text is installed (otherwise Android's speech input); optional thinking mode (menu).
 */
class OfflineChatActivity : BaseActivity(), StreamUi {
    private val llm get() = App.server.llm
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: android.widget.ImageView
    private lateinit var attachBtn: android.widget.ImageView
    private lateinit var micBtn: android.widget.ImageView
    private var shield: Composer35.Shield? = null // 3.5
    private var header: ChatHeader? = null // 3.1: title + offline model chip
    private lateinit var ocrBtn: TextView
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var chips: LinearLayout
    /** 3.4 «حالت پروژه»: the bar above the composer (project name, «بازگرداندن», «خروجی زیپ», …). */
    private lateinit var projectBox: LinearLayout
    /** 3.4: pictures found inside an attached zip (for a vision model), added after the zip chip. */
    private val zipPictures = java.util.Collections.synchronizedList(ArrayList<OfflineAttachment>())
    // 3.6: the chat, the composer's files, the draft and the streaming answer live in OfflineChatViewModel
    private lateinit var vm: OfflineChatViewModel
    private var chat: OfflineChat
        get() = vm.chat
        set(v) { vm.chat = v }
    private val pending get() = vm.pending
    private var job: Job?
        get() = vm.job
        set(v) { vm.job = v }
    /** 3.6: the answer box the streaming answer draws into on this screen. */
    private var streamBox: LinearLayout? = null
    private var interruptedBox: LinearLayout? = null
    private var readJob: Job? = null
    private val onChange: () -> Unit = { renderState() }
    private val chatsDir by lazy { File(filesDir, CHATS_DIR) }

    // 3.0 «حالت عامل»
    private val agentPanel by lazy { AgentPanel(this) }
    private val onAgent: () -> Unit = { renderAgent() }
    private var renderedSize = -1
    private val agentTick = object : Runnable {
        override fun run() {
            agentRun()?.takeIf { it.state == AgentRunner.State.RUNNING }?.let { agentPanel.tick(it); list.postDelayed(this, 1000) }
        }
    }

    // 4.0: the main chat (tabs, one ongoing offline thread); null for any other chat
    private var tabs: MainTabs? = null
    /** 4.0: this is the main offline thread (rolling summary, only the newest turns go to the model). */
    private val mainThread: Boolean get() = tabs != null && chat.id == hub.settings.mainOfflineChatId
    /** 4.1: this screen is a project's own offline chat ([ProjectChat]); null for the main / other chats. */
    private var projectDir: String? = null
    /** Chats whose project notes this screen already gave the model (read at chat start). */
    private val notesSent = HashSet<String>()

    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(MAX_FIRST_TOKEN_MS + 30_000L, TimeUnit.MILLISECONDS).build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm = androidx.lifecycle.ViewModelProvider(this)[OfflineChatViewModel::class.java]
        if (MainTabs.isMain(this)) tabs = MainTabs(this, com.ayar.agent.chat.ChatMode.OFFLINE) // 4.0
        else projectDir = intent.getStringExtra(ProjectChat.EXTRA_PROJECT)?.trimEnd('/')?.takeIf { it.isNotBlank() } // 4.1
        header = ChatHeader(this) { startActivity(Intent(this, OfflineModelActivity::class.java)) }.also { it.install(tabs?.bar) }
        projectDir?.let { header?.pinProject(ProjectChat.name(it)) } // 4.1: «📁 project» at the top of a project's chat
        title = getString(R.string.llm_chat_title)
        val root = vertical(this)
        // 4.0 main chat: header card at the top of the chat (the action bar holds the tabs) with the online/offline switch
        tabs?.let { t -> header?.let { h ->
            h.row.addView(t.modeChip(), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            root.addView(h.row, matchWrap())
            root.addView(t.nova, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(4); bottomMargin = dp(4)
            })
        } }
        // 3.5.2: no status strip under the header (the user asked for less clutter): the model name and its loading
        // state live only in the composer chip; agent / persona / private / thinking are the ⋮ menu's checkmarks.
        list = vertical(this).apply { setPadding(dp(12), dp(4), dp(12), dp(12)) }
        scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        // 3.5: «پرش به آخرین ↓» when scrolled up
        val frame = android.widget.FrameLayout(this)
        frame.addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1))
        val jump = jumpPill { scroll.fullScroll(View.FOCUS_DOWN) }.apply { visibility = View.GONE }
        frame.addView(jump, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(16), dp(8), dp(16), dp(10)) })
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            val child = scroll.getChildAt(0)
            val away = child != null && child.height - (y + scroll.height) > dp(240)
            if (away != (jump.visibility == View.VISIBLE)) { if (away) Motion.fadeIn(jump) else Motion.fadeOut(jump) }
            if (::vm.isInitialized && !bulk) vm.scrollAnchor = if (away) y else -1 // 3.6
        }
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        // 3.6: «پاسخ نیمه‌کاره» card (a stream cut by the process dying): «ادامه» / «تلاش دوباره»
        interruptedBox = vertical(this).apply { setPadding(dp(10), dp(4), dp(10), 0); visibility = View.GONE }
        root.addView(interruptedBox, matchWrap())

        projectBox = vertical(this).apply { setPadding(dp(10), dp(4), dp(10), 0); visibility = View.GONE }
        root.addView(projectBox, matchWrap())
        chips = horizontal(this).apply { setPadding(dp(10), dp(4), dp(10), 0) }
        chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips); visibility = View.GONE }
        root.addView(chipsScroll, matchWrap())
        // 2.8: «متن عکس (OCR)» for the picked pictures, only when the toolkit's OCR is installed
        ocrBtn = smallButton("🔤 " + getString(R.string.ochat_ocr)) { ocrPending() }.apply { visibility = View.GONE }
        root.addView(ocrBtn, wrapWrap().apply { marginStart = dp(10) })

        // 3.5 composer: one rounded card — text on top; ＋, approval shield, model chip ▾, mic and the round send under it
        val row = vertical(this).apply { setPadding(dp(10), dp(4), dp(10), dp(10)) }
        attachBtn = iconButton(R.drawable.ic_l_plus, getString(R.string.ochat_attach)) { chooseAttach() }
        input = EditText(this).apply {
            setHintTextColor(color(R.color.muted))
            setTextColor(color(R.color.text))
            background = null
            minHeight = dp(44)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 6
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, hub.settings.fontSize.sp(16f))
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        }
        sendBtn = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_l_arrow_up)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF), gradientOval(), null)
            glow(R.color.grad_mid, 3)
            contentDescription = getString(R.string.send)
            isClickable = true; isFocusable = true
            pressable()
            setOnClickListener { onSend() }
        }
        micBtn = iconButton(R.drawable.ic_l_mic, getString(R.string.voice_input)) { onMic() }
        shield = Composer35.Shield(this, online = false)
        val composer = Composer35.card(this, input, attachBtn, shield!!.view, header?.chip ?: View(this), micBtn, sendBtn)
        row.addView(composer, matchWrap())
        // 4.5: hands-free voice conversation
        Composer35.addVoice(this, composer, micBtn, iconButton(R.drawable.ic_l_audio_lines, getString(R.string.vc_open)) { VoiceModeView.open(this, voiceHost) })
        root.addView(row, matchWrap())
        setContentView(tabs?.wrap(root) ?: root) // 4.0

        // 3.6: a recreated screen (rotation, theme) keeps the ViewModel's chat as it is; after process death the session id
        // comes back from SavedStateHandle and the chat is read from its file again
        val fresh = !vm.loaded
        if (fresh) {
            val wanted = vm.sessionId ?: savedInstanceState?.getString(STATE_CHAT) ?: intent.getStringExtra(EXTRA_CHAT_ID)
                ?: if (tabs != null) hub.settings.mainOfflineChatId else projectDir?.let { hub.settings.projectOfflineChat(it) } // 4.0 / 4.1
            // 3.0: a running (or just finished) agent run keeps its chat object: reuse it so nothing is lost on recreation
            val live = AgentRunner.current?.takeIf { wanted != null && it.chat.id == wanted }
            if (live != null) chat = live.chat else wanted?.let { OfflineChatStore.load(chatsDir, it) }?.let { chat = it }
            if (pending.isEmpty()) pending.addAll(vm.restorePending())
            vm.loaded = true
            // 4.1: the main thread never stays in a project: a main chat that was put into one (4.0) becomes that
            // project's chat, and the main thread starts fresh
            if (tabs != null && chat.project.isNotBlank()) {
                if (hub.settings.projectOfflineChat(chat.project) == null) hub.settings.setProjectOfflineChat(chat.project, chat.id)
                chat = OfflineChat.new()
            }
            if (tabs != null) hub.settings.mainOfflineChatId = chat.id // 4.0 (a new chat id when there was none)
            projectDir?.let { d -> // 4.1: the project's one chat, attached to its folder
                if (chat.project != d) { chat.project = d; hub.settings.agentMode = true }
                hub.settings.setProjectOfflineChat(d, chat.id)
            }
        }
        val draft = vm.draft
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) { vm.draft = s?.toString().orEmpty() }
        })
        if (draft.isNotEmpty()) { input.setText(draft); input.setSelection(draft.length) }
        renderAll()
        renderChips()
        if (vm.streaming) attachStream()
        val anchor = vm.scrollAnchor
        if (anchor >= 0) scroll.post { scroll.scrollTo(0, anchor) }
        // 4.4 «اشتراک با نوا»: a shared item starts a new chat (the user presses send)
        if (intent.getBooleanExtra(EXTRA_NEW_CHAT, false)) { intent.removeExtra(EXTRA_NEW_CHAT); if (!chat.isEmpty) newChat() }
        handleFiles(intent)
        draftFrom(intent)
        if (tabs != null) MainTabs.entryCreate(this) // 4.0: what the 3.5 Home did as the app's entry
    }

    // ---------------------------------------------------------------- 3.6 ViewModel stream + interrupted answers

    /** A recreated screen while an answer streams: a box at its place, drawn with the last frame, gets the rest. */
    private fun attachStream() {
        vm.ui = this
        streamBox = answerBox(vm.streamIndex)
        vm.lastShown?.let { (t, st, e) -> renderAnswer(streamBox!!, t, st, e) }
    }

    override fun streamShow(index: Int, text: String, status: CharSequence?, error: Boolean) {
        val b = streamBox?.takeIf { it.parent === list } ?: answerBox(index).also { streamBox = it }
        renderAnswer(b, text, status, error)
    }
    override fun streamLoading() { header?.setLoading(true) }
    override fun streamScroll() { if (vm.scrollAnchor < 0) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }
    override fun streamState() = renderState()

    override fun onDestroy() {
        super.onDestroy()
        if (::vm.isInitialized && vm.ui === this) vm.ui = null
    }

    /** The answer cut by the process dying: its text marked «قطع شد» and the «ادامه» / «تلاش دوباره» card. */
    private fun renderInterrupted() {
        val box = interruptedBox ?: return
        box.removeAllViews()
        val i = vm.interrupted?.takeIf { it.sessionId == chat.id && job?.isActive != true }
        if (i == null) { box.visibility = View.GONE; return }
        if (i.partial.isNotBlank()) renderAnswer(answerBox(chat.messages.size), i.partial, "⚠️ " + getString(R.string.vm_interrupted_mark), error = true)
        box.addView(InterruptedCard.view(this, onContinue = { continueInterrupted(i) }, onRetry = { retryInterrupted() }), matchWrap())
        box.visibility = View.VISIBLE
    }

    /** «ادامه»: keep the partial answer and ask the model to go on from there (the model server restarts lazily). */
    private fun continueInterrupted(i: InterruptedRun) {
        vm.resolveInterrupted()
        if (i.partial.isNotBlank() && chat.messages.lastOrNull()?.role == "user") {
            chat.messages += com.ayar.agent.chat.OfflineMessage("assistant", i.partial, i.partial, emptyList(), System.currentTimeMillis())
            save()
        }
        renderAll()
        input.setText(getString(R.string.vm_continue_prompt))
        onSend()
    }

    /** «تلاش دوباره»: drop the partial answer and ask the last question again. */
    private fun retryInterrupted() {
        vm.resolveInterrupted()
        renderAll()
        if (chat.messages.lastOrNull()?.role == "user") { if (llm.ready() || llm.anyReady()) generate() else startActivity(Intent(this, OfflineModelActivity::class.java)) }
        else regenerate()
    }

    /** 3.4: «اجرای آزمایشی» of a skill opens the chat with the task typed in and agent mode on (the user presses send). */
    private fun draftFrom(i: Intent?) {
        val d = i?.getStringExtra(EXTRA_DRAFT)?.takeIf { it.isNotBlank() } ?: return
        i.removeExtra(EXTRA_DRAFT)
        if (!hub.settings.agentMode) { hub.settings.agentMode = true; renderState() }
        input.setText(d); input.setSelection(d.length); input.requestFocus()
    }

    override fun onTitleChanged(title: CharSequence?, color: Int) {
        super.onTitleChanged(title, color)
        header?.setTitle(title)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 3.0: the agent's notification opens its chat
        intent.getStringExtra(EXTRA_CHAT_ID)?.takeIf { it != chat.id }?.let { openChat(it) }
        if (intent.getBooleanExtra(EXTRA_NEW_CHAT, false)) { intent.removeExtra(EXTRA_NEW_CHAT); if (!chat.isEmpty) newChat() } // 3.5 Home ＋
        handleFiles(intent)
        draftFrom(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!chat.isEmpty) outState.putString(STATE_CHAT, chat.id)
    }

    override fun onStart() {
        super.onStart(); tabs?.let { MainTabs.entryStart(this); it.refresh() } // 4.0
        llm.addListener(onChange); renderState(); renderChips(); shield?.refresh()
        AgentRunner.addListener(onAgent); AgentRunner.visibleChat = chat.id; renderAgent()
    }
    override fun onStop() {
        super.onStop(); VoiceModeView.closeFor(this); llm.removeListener(onChange)
        AgentRunner.removeListener(onAgent); AgentRunner.visibleChat = null; list.removeCallbacks(agentTick); if (recorder?.recording == true) stopRecording(transcribe = false)
        maybeRemember(chat, leaving = true) // 2.9: summary + new memories when the chat is left
    }

    /** 3.5.2: the model is being loaded (the composer chip shows a spinner and «در حال بارگذاری…»). */
    internal fun modelLoading(): Boolean = llm.status == com.ayar.agent.runtime.ServerStatus.STARTING ||
        agentRun()?.let { it.state == AgentRunner.State.RUNNING && it.phase == "start" } == true

    private fun renderState() {
        vm.sessionId = chat.id // 3.6
        val m = llm.runningModel ?: llm.selected()
        header?.setLoading(modelLoading())
        renderNeedModel()
        val working = job?.isActive == true || agentRun()?.state == AgentRunner.State.RUNNING
        if (sendBtn.tag != working) {
            sendBtn.tag = working
            sendBtn.setImageResource(if (working) R.drawable.ic_l_square else R.drawable.ic_l_arrow_up)
            sendBtn.contentDescription = getString(if (working) R.string.stop else R.string.send)
            sendBtn.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF),
                if (working) rounded(color(R.color.stop_bg), 999) else gradientOval(), null)
        }
        header?.setModel(m.title, R.string.offline_model_chip_desc)
        // 5.1: Nova's face in the top-centre header, from the real offline status
        val nova = when {
            agentRun()?.state == AgentRunner.State.RUNNING -> NovaState.WORKING
            job?.isActive == true || modelLoading() -> NovaState.THINKING
            !llm.ready() && !llm.anyReady() -> NovaState.SLEEPING // no model awake on the phone
            chat.messages.lastOrNull()?.role == "assistant" -> NovaState.SUCCESS
            else -> NovaState.IDLE
        }
        tabs?.setNovaState(nova); header?.setNova(nova)
        header?.setSubtitle(chat.project.takeIf { it.isNotBlank() }?.substringAfterLast('/') ?: getString(R.string.h_place_offline))
        title = chat.title.ifBlank { getString(R.string.llm_chat_title) }
        renderProject()
    }

    // ---------------------------------------------------------------- 3.4 source-project mode

    private var projectKey: String? = null
    /** Files / undoable steps of the open project, counted off the main thread (at most every 3 s, or forced). */
    private var projectCounts: Triple<String, Int, Int>? = null
    private var countsAt = 0L
    @Volatile private var counting = false

    /** The project bar (only while this chat is in project mode); rebuilt only when its numbers change. */
    private fun renderProject(force: Boolean = false) {
        if (!::projectBox.isInitialized) return
        if (chat.project.isNotBlank() && runCatching { !App.server.runtime.guest(chat.project).exists() }.getOrDefault(false)) {
            chat.project = ""; save() // 4.0.2: the project folder was deleted, so the chat leaves it
        }
        val g = chat.project
        if (g.isBlank()) { if (projectBox.visibility != View.GONE) { projectBox.removeAllViews(); projectBox.visibility = View.GONE; projectKey = null }; return }
        val now = System.currentTimeMillis()
        if ((force || projectCounts?.first != g || now - countsAt > 3000) && !counting) {
            counting = true; countsAt = now
            val rt = App.server.runtime
            hub.scope.launch {
                val c = withContext(Dispatchers.IO) {
                    Triple(g, runCatching { com.ayar.agent.project.ProjectMode.files(rt, g) }.getOrDefault(0),
                        runCatching { com.ayar.agent.project.ProjectMode.steps(rt, g).size }.getOrDefault(0))
                }
                counting = false
                projectCounts = c
                if (!isFinishing && !isDestroyed) renderProject()
            }
        }
        val c = projectCounts?.takeIf { it.first == g }
        val files = c?.second ?: 0; val steps = c?.third ?: 0
        val key = "$g|$steps|$files"
        if (key == projectKey && projectBox.childCount > 0) return
        projectKey = key
        projectBox.removeAllViews()
        projectBox.addView(ProjectUi.projectBar(this, g.substringAfterLast('/'), files, steps,
            onUndo = { undoProject() }, onExport = { exportProject() },
            onFiles = { startActivity(Intent(this, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, com.ayar.agent.files.FsRoot.LINUX)
                .putExtra(FilesActivity.EXTRA_PATH, g.removePrefix(com.ayar.agent.project.ProjectMode.GUEST_DIR + "/"))) },
            onLeave = { chat.project = ""; save(); renderState(); Toast.makeText(this, R.string.pj_left, Toast.LENGTH_LONG).show() }), matchWrap())
        projectBox.visibility = View.VISIBLE
    }

    /** «باز کردن به‌عنوان پروژه»: guarded, atomic extraction to /root/projects/<name>, then agent mode on this project. */
    private fun openProject(a: OfflineAttachment) {
        val zip = a.zip?.let { File(it) }?.takeIf { it.isFile } ?: run { Toast.makeText(this, R.string.zp_gone, Toast.LENGTH_LONG).show(); return }
        val rt = App.server.runtime
        if (!runCatching { rt.isInstalled }.getOrDefault(false)) { AlertDialog.Builder(this).setMessage(R.string.zp_no_linux).setPositiveButton(R.string.ok, null).show(); return }
        if (AgentRunner.active) { Toast.makeText(this, R.string.agent_busy_other, Toast.LENGTH_LONG).show(); return }
        Toast.makeText(this, R.string.pj_opening, Toast.LENGTH_SHORT).show()
        hub.scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.ayar.agent.project.ProjectMode.open(rt, zip, a.name) } }
            r.onSuccess { g ->
                if (tabs != null) { // 4.1: the main chat stays the main chat; the project gets its own
                    ProjectChat.open(this@OfflineChatActivity, g, mode = com.ayar.agent.chat.ChatMode.OFFLINE)
                    return@onSuccess
                }
                chat.project = g
                hub.settings.agentMode = true
                save(); renderState()
                val n = runCatching { com.ayar.agent.project.ProjectMode.files(rt, g) }.getOrDefault(0)
                AlertDialog.Builder(this@OfflineChatActivity).setMessage(getString(R.string.pj_opened, g.substringAfterLast('/'), g, n))
                    .setPositiveButton(R.string.ok, null).show()
            }
            r.onFailure { e -> AlertDialog.Builder(this@OfflineChatActivity).setMessage(com.ayar.agent.project.ProjectMode.problemText(e, hub.settings.language == "fa")).setPositiveButton(R.string.ok, null).show() }
        }
    }

    private fun undoProject() {
        val g = chat.project.ifBlank { return }
        if (AgentRunner.current?.chat === chat && AgentRunner.active) { Toast.makeText(this, R.string.agent_busy_other, Toast.LENGTH_LONG).show(); return }
        val rt = App.server.runtime
        val last = com.ayar.agent.project.ProjectMode.steps(rt, g).lastOrNull() ?: run { Toast.makeText(this, R.string.pj_undo_none, Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle(R.string.pj_undo_q)
            .setMessage(getString(R.string.pj_undo_msg, last.label.take(120), last.files.take(12).joinToString("\n") { "• $it" }))
            .setPositiveButton(R.string.pj_undo) { _, _ ->
                hub.scope.launch {
                    val s = withContext(Dispatchers.IO) { runCatching { com.ayar.agent.project.ProjectMode.undo(rt, g) }.getOrNull() }
                    Toast.makeText(this@OfflineChatActivity, if (s != null) getString(R.string.pj_undo_done, s.files.joinToString(", ").take(200)) else getString(R.string.pj_undo_none), Toast.LENGTH_LONG).show()
                    projectKey = null; renderProject(force = true)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun exportProject() {
        val g = chat.project.ifBlank { return }
        val rt = App.server.runtime
        Toast.makeText(this, R.string.pj_exporting, Toast.LENGTH_SHORT).show()
        hub.scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.ayar.agent.project.ProjectMode.export(rt, g, rt.sharedFolderAllowed()) } }
            r.onSuccess { (f, s) ->
                AlertDialog.Builder(this@OfflineChatActivity).setMessage(getString(R.string.pj_exported, f.absolutePath,
                    s.changes.count { it.kind == com.ayar.agent.project.ProjectExport.Change.Kind.MODIFIED }, s.changes.count { it.kind == com.ayar.agent.project.ProjectExport.Change.Kind.ADDED },
                    s.changes.count { it.kind == com.ayar.agent.project.ProjectExport.Change.Kind.DELETED }))
                    .setPositiveButton(R.string.pj_share) { _, _ -> shareFile(f) }
                    .setNegativeButton(R.string.zp_close, null).show()
            }
            r.onFailure { e -> AlertDialog.Builder(this@OfflineChatActivity).setMessage(describe(e)).setPositiveButton(R.string.ok, null).show() }
        }
    }

    private fun shareFile(f: File) {
        runCatching {
            val uri = com.ayar.agent.files.SafeShare.uri(this, f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name))
        }.onFailure { Toast.makeText(this, describe(it), Toast.LENGTH_LONG).show() }
    }

    /** ⋮ «حالت پروژه»: switch this chat to a project already in /root/projects (or leave project mode). */
    private fun speedText(s: LocalLlm.Speed): String =
        getString(R.string.llm_speed, s.genPerSec.toInt().coerceAtLeast(0), s.promptPerSec.toInt().coerceAtLeast(0))

    private val rtlDefault get() = hub.settings.language == "fa"

    // ---------------------------------------------------------------- messages on screen

    private var bulk = false // 3.1: true while renderAll rebuilds the list (no per-message entrance animation then)

    private fun renderAll() {
        bulk = true
        list.removeAllViews()
        // 3.5.2: no intro paragraph any more (it is «راهنما» in the ⋮ menu); only the one actionable line when no model is there
        needModel = null
        renderNeedModel()
        val run = agentRun()
        chat.messages.forEachIndexed { i, m ->
            if (run != null && run.startIndex == i) attachAgentBox(run)
            if (m.role == "user") userBubble(OfflineFiles.shown(m.text, m.files), i, OfflineFiles.images(m.files))
            else answerBox(i).let { box -> renderAnswer(box, m.content); if (m.sources.isNotEmpty()) box.addView(WikiUi.sourcesRow(this, m.sources), matchWrap()) }
        }
        if (run != null && run.startIndex >= chat.messages.size) attachAgentBox(run)
        renderedSize = chat.messages.size
        bulk = false
        if (AgentRunner.visibleChat != null) AgentRunner.visibleChat = chat.id
        renderState()
        renderInterrupted() // 3.6
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private var needModel: TextView? = null

    /** «اول یک مدل آفلاین دانلود کنید» in an empty chat without any model (tap = the models screen); nothing otherwise. */
    private fun renderNeedModel() {
        if (!::list.isInitialized) return
        val show = chat.isEmpty && !llm.ready() && !llm.anyReady()
        if (show && needModel == null) {
            needModel = hint(getString(R.string.llm_chat_need_model)).apply {
                tag = "need-model"; setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { startActivity(Intent(this@OfflineChatActivity, OfflineModelActivity::class.java)) }
            }
            list.addView(needModel, 0, matchWrap())
        } else if (!show && needModel != null) { list.removeView(needModel); needModel = null }
    }

    /** 3.5.2 ⋮ «راهنما»: the old intro paragraph, on demand. */
    private fun showHelp() {
        AlertDialog.Builder(this).setTitle(R.string.ochat_help).setMessage(getString(R.string.llm_chat_intro))
            .setPositiveButton(R.string.ok, null).show()
    }

    private fun bubbleParams(user: Boolean) = LinearLayout.LayoutParams(-2, -2).apply {
        topMargin = dp(8); gravity = if (user) Gravity.END else Gravity.START
    }

    private fun userBubble(text: CharSequence, index: Int, images: List<OfflineAttachment> = emptyList()): TextView {
        if (images.isNotEmpty()) {
            // 2.8: the message's pictures as thumbnails above the text (tap = bigger, long-press = message menu)
            val strip = horizontal(this).apply { gravity = Gravity.END }
            for (a in images) strip.addView(thumbView(a, 84) { showImage(a) }.apply {
                setOnLongClickListener { messageMenu(index); true }
            }, LinearLayout.LayoutParams(dp(84), dp(84)).apply { marginStart = dp(6) })
            list.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, bubbleParams(true))
        }
        val t = textView(text, hub.settings.fontSize.sp(15.5f), R.color.bubble_user_text).apply {
            background = rounded(color(R.color.bubble_user), 24) // 3.1: soft solid tint, like the online chat
            setPadding(dp(14), dp(10), dp(14), dp(10))
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            isClickable = true
            setOnLongClickListener { messageMenu(index); true }
        }
        if (text.isNotEmpty() || images.isEmpty()) { list.addView(t, bubbleParams(true)); if (!bulk) Motion.enter(t) }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return t
    }

    // ---------------------------------------------------------------- 2.8 pictures

    private val thumbs = android.util.LruCache<String, android.graphics.Bitmap>(48)

    private fun imageFile(a: OfflineAttachment): File? = a.image?.let { OfflineImages.file(filesDir, it) }?.takeIf { it.isFile }

    /** A rounded thumbnail (decoded in the background) or «عکس پاک شده» when the stored copy is gone. */
    private fun thumbView(a: OfflineAttachment, sizeDp: Int, onClick: () -> Unit): View {
        val f = imageFile(a)
        if (f == null) return textView("🖼\n" + getString(R.string.ochat_image_gone), 11f, R.color.muted).apply {
            gravity = Gravity.CENTER; background = rounded(color(R.color.surface), 14)
        }
        val iv = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = rounded(color(R.color.surface), 14)
            clipToOutline = true
            contentDescription = a.name
            isClickable = true
            setOnClickListener { onClick() }
        }
        val key = a.image!!
        thumbs.get(key)?.let { iv.setImageBitmap(it) } ?: hub.scope.launch {
            val bm = withContext(Dispatchers.IO) { decodeSampled(f, dp(sizeDp)) }
            if (bm != null) { thumbs.put(key, bm); iv.setImageBitmap(bm) }
        }
        return iv
    }

    private fun decodeSampled(f: File, side: Int): android.graphics.Bitmap? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = OfflineImages.sampleSize(o.outWidth, o.outHeight, side) }
        android.graphics.BitmapFactory.decodeFile(f.path, opts)
    }.getOrNull()

    private fun showImage(a: OfflineAttachment) {
        val f = imageFile(a) ?: return
        val bm = decodeSampled(f, OfflineImages.MAX_SIDE) ?: return
        val iv = android.widget.ImageView(this).apply { setImageBitmap(bm); adjustViewBounds = true; contentDescription = a.name }
        AlertDialog.Builder(this).setTitle(FileKinds.displayName(a.name)).setView(iv)
            .setPositiveButton(R.string.ok, null)
            .apply { if (App.server.toolkit.ocrReady()) setNeutralButton(R.string.ochat_ocr) { _, _ -> ocrImages(listOf(a)) { r -> showOcrResult(r) } } }
            .show()
    }

    /**
     * Reads a picked picture: decoded at a reduced sample size, scaled to [OfflineImages.MAX_SIDE], rotated per EXIF,
     * stored as JPEG in the chat's picture folder (the folder is kept under its size cap).
     */
    private fun storeImage(p: Picked): OfflineAttachment {
        if (p.size > OfflineImages.MAX_SOURCE_BYTES) throw AttachProblem(getString(R.string.ochat_image_too_big, p.name))
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        p.open().use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw AttachProblem(getString(R.string.ochat_image_bad, p.name))
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = OfflineImages.sampleSize(bounds.outWidth, bounds.outHeight) }
        var bm = p.open().use { android.graphics.BitmapFactory.decodeStream(it, null, opts) } ?: throw AttachProblem(getString(R.string.ochat_image_bad, p.name))
        val rotation = runCatching { p.open().use {
            OfflineImages.exifDegrees(android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1))
        } }.getOrDefault(0)
        val (w, h) = OfflineImages.fitWithin(bm.width, bm.height)
        if (w != bm.width || h != bm.height || rotation != 0) {
            val mx = android.graphics.Matrix().apply { postScale(w.toFloat() / bm.width, h.toFloat() / bm.height); if (rotation != 0) postRotate(rotation.toFloat()) }
            val scaled = android.graphics.Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, mx, true)
            if (scaled !== bm) bm.recycle()
            bm = scaled
        }
        val out = java.io.ByteArrayOutputStream()
        // transparent PNGs would turn black in JPEG: paint them on white first
        val flat = if (bm.hasAlpha()) android.graphics.Bitmap.createBitmap(bm.width, bm.height, android.graphics.Bitmap.Config.ARGB_8888).also { c ->
            android.graphics.Canvas(c).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bm, 0f, 0f, null) }
        } else bm
        flat.compress(android.graphics.Bitmap.CompressFormat.JPEG, OfflineImages.JPEG_QUALITY, out)
        if (flat !== bm) flat.recycle()
        bm.recycle()
        val bytes = out.toByteArray()
        val name = OfflineImages.newName()
        val rel = OfflineImages.relPath(chat.id, name) ?: throw AttachProblem(getString(R.string.ochat_image_bad, p.name))
        val root = File(filesDir, OfflineImages.DIR)
        val stored = root.walkTopDown().filter { it.isFile }.map {
            OfflineImages.Stored(it.parentFile!!.name + "/" + it.name, it.length(), it.lastModified())
        }.toList()
        val protect = pending.mapNotNull { it.image }.toSet()
        for (r in OfflineImages.pruneOrder(stored, bytes.size.toLong(), protect = protect)) OfflineImages.file(filesDir, r)?.delete()
        val f = OfflineImages.file(filesDir, rel)!!
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        return OfflineAttachment(p.name, OfflineAttachment.Kind.IMAGE, "", bytes.size.toLong(), false, rel)
    }

    private fun dataUrlOf(rel: String): String? = OfflineImages.file(filesDir, rel)?.takeIf { it.isFile }?.let { OfflineImages.dataUrl(it.readBytes()) }

    /** The model that will answer: the running one, else the selected one. */
    private fun answeringModel(): LocalModel = llm.runningModel?.takeIf { llm.isRunning } ?: llm.selected()

    /**
     * A picture was attached but the model cannot see: switch to an installed vision model, download Qwen3.5 4B, or
     * read the picture's text with OCR (when installed). Returns false when the message must wait.
     */
    private fun visionCheck(onOk: () -> Unit) {
        val m = answeringModel()
        if (m.vision) { onOk(); return }
        val have = llm.readyVisionModel()
        val b = AlertDialog.Builder(this).setTitle(R.string.ochat_need_vision_title)
            .setMessage(getString(R.string.ochat_need_vision_body, m.title, LocalLlm.VISION_MODEL.title))
        if (have != null) b.setPositiveButton(getString(R.string.ochat_switch_to, have.title)) { _, _ ->
            hub.settings.offlineModel = have.id; renderState(); onOk()
        } else b.setPositiveButton(getString(R.string.ochat_get_model, LocalLlm.VISION_MODEL.title)) { _, _ ->
            startActivity(Intent(this, OfflineModelActivity::class.java).putExtra(OfflineModelActivity.EXTRA_SUGGEST, LocalLlm.VISION_MODEL.id))
        }
        if (App.server.toolkit.ocrReady()) b.setNeutralButton(R.string.ochat_ocr) { _, _ -> ocrPending() }
        b.setNegativeButton(R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- 2.8 OCR (toolkit)

    private class OcrResult(val name: String, val text: String?)

    /** Runs `armanx-ocr` on each picture (a copy in the guest's /tmp) and hands the texts to [done] on the main thread. */
    private fun ocrImages(images: List<OfflineAttachment>, done: (List<OcrResult>) -> Unit) {
        val tk = App.server.toolkit
        if (!tk.ocrReady()) return
        Toast.makeText(this, R.string.ochat_ocr_running, Toast.LENGTH_SHORT).show()
        hub.scope.launch {
            val results = ArrayList<OcrResult>()
            for (a in images) {
                val f = imageFile(a) ?: continue
                val guest = "/tmp/armanx-ocr-${System.nanoTime()}.jpg"
                val host = App.server.runtime.guest(guest)
                val text = try {
                    withContext(Dispatchers.IO) { host.parentFile?.mkdirs(); f.copyTo(host, overwrite = true) }
                    tk.runTool("armanx-ocr ${com.ayar.agent.runtime.GuestSetup.q(guest)}")
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null } finally { withContext(Dispatchers.IO) { host.delete() } }
                results += OcrResult(a.name, text?.trim())
            }
            done(results)
        }
    }

    /** OCR of the pending pictures: each text becomes a text attachment «<name>.txt (OCR)» next to the picture. */
    private fun ocrPending() {
        val pics = pending.filter { it.isImage }
        if (pics.isEmpty()) return
        ocrImages(pics) { rs ->
            var added = 0
            for (r in rs) {
                val t = r.text
                if (t.isNullOrBlank()) continue
                if (pending.size >= OfflineFiles.MAX_FILES) break
                val (text, cut) = OfflineFiles.decodeText(t.toByteArray())
                pending += OfflineAttachment(r.name.substringBeforeLast('.') + " (OCR).txt", OfflineAttachment.Kind.TEXT, text, text.length.toLong(), cut)
                added++
            }
            renderChips()
            Toast.makeText(this, if (added > 0) resources.getQuantityString(R.plurals.ochat_ocr_added, added, added) else getString(R.string.ochat_ocr_empty), Toast.LENGTH_LONG).show()
        }
    }

    private fun showOcrResult(rs: List<OcrResult>) {
        val t = rs.joinToString("\n\n") { it.text?.ifBlank { null } ?: getString(R.string.ochat_ocr_empty) }
        selectText(t)
    }

    // ---------------------------------------------------------------- 4.5 voice conversation

    private val voiceHost = object : VoiceHost {
        override val voiceOnline = false
        override fun voiceSend(text: String): Boolean {
            if (working() || readJob?.isActive == true) return false
            val draft = input.text.toString()
            input.setText(text)
            onSend()
            if (input.text.isNullOrEmpty() && draft.isNotEmpty()) input.setText(draft)
            return true
        }
        override fun voiceBusy(): Boolean = working()
        override fun voiceLastAnswer(): String? = chat.messages.lastOrNull { it.role == "assistant" }?.text
        override fun voiceApproval(): VoiceApproval? = agentRun()?.pending?.let { p ->
            val d = if (com.ayar.agent.phone.PhoneTools.isPhone(p.call.name)) com.ayar.agent.phone.PhoneUiText.describe(this@OfflineChatActivity, p.call)
                else (p.call.name + " " + com.ayar.agent.agent.AgentLoop.argsText(p.call).take(160)).trim()
            VoiceApproval(System.identityHashCode(p).toString(), d)
        }
        override fun voiceDecide(id: String, allow: Boolean) {
            val p = agentRun()?.pending ?: return
            if (System.identityHashCode(p).toString() != id) return
            AgentRunner.decide(com.ayar.agent.agent.Decision(allow))
        }
    }

    // ---------------------------------------------------------------- 2.8 voice notes

    private var recorder: VoiceRecorder? = null

    private fun onMic() {
        if (recorder?.recording == true) { stopRecording(transcribe = true); return }
        if (!App.server.toolkit.sttReady()) { androidSpeech(); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        startRecording()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (VoiceModeView.onPermission(this, requestCode, grantResults)) return // 4.5
        if (requestCode != REQ_MIC) return
        if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) startRecording()
        else { Toast.makeText(this, R.string.ochat_mic_denied, Toast.LENGTH_LONG).show(); androidSpeech() }
    }

    private fun startRecording() {
        val f = File(cacheDir, "voice-note.wav")
        val r = VoiceRecorder(f)
        if (!r.start()) { Toast.makeText(this, R.string.ochat_mic_failed, Toast.LENGTH_LONG).show(); return }
        recorder = r
        micBtn.setImageResource(R.drawable.ic_l_circle_stop)
        micBtn.imageTintList = android.content.res.ColorStateList.valueOf(color(R.color.error_text))
        micBtn.contentDescription = getString(R.string.ochat_mic_stop)
        Toast.makeText(this, R.string.ochat_mic_recording, Toast.LENGTH_SHORT).show()
    }

    private fun stopRecording(transcribe: Boolean) {
        val r = recorder ?: return
        recorder = null
        micBtn.setImageResource(R.drawable.ic_l_mic); micBtn.imageTintList = android.content.res.ColorStateList.valueOf(color(R.color.icon)); micBtn.contentDescription = getString(R.string.voice_input)
        val wav = r.stop()
        if (!transcribe || wav == null) return
        val tk = App.server.toolkit
        micBtn.isEnabled = false
        val busy = Toast.makeText(this, R.string.ochat_stt_running, Toast.LENGTH_LONG); busy.show()
        hub.scope.launch {
            val guest = "/tmp/armanx-voice-${System.nanoTime()}.wav"
            val host = App.server.runtime.guest(guest)
            val text = try {
                withContext(Dispatchers.IO) { host.parentFile?.mkdirs(); wav.copyTo(host, overwrite = true) }
                val lang = if (hub.settings.voiceLang == com.ayar.agent.data.VoiceLang.EN) "en" else "fa"
                tk.runTool("armanx-stt ${com.ayar.agent.runtime.GuestSetup.q(guest)} $lang")?.let { OfflineImages.cleanTranscript(it) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null } finally {
                withContext(Dispatchers.IO) { host.delete(); wav.delete() }
            }
            busy.cancel()
            micBtn.isEnabled = true
            if (text.isNullOrBlank()) { Toast.makeText(this@OfflineChatActivity, R.string.ochat_stt_empty, Toast.LENGTH_LONG).show(); return@launch }
            val res = com.ayar.agent.text.SpeechText.insert(input.text.toString(), input.selectionStart, input.selectionEnd, text)
            input.setText(res.text); input.setSelection(res.cursor.coerceIn(0, input.text.length)); input.requestFocus()
        }
    }

    /** Android's own speech input (the 2.7 behaviour), when whisper is not installed. */
    private fun androidSpeech() {
        val lang = hub.settings.voiceLang
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.tag)
            .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_SPEECH)
        } catch (_: Exception) {
            AlertDialog.Builder(this).setTitle(R.string.voice_input).setMessage(R.string.ochat_voice_unavailable)
                .setPositiveButton(R.string.ok, null).show()
        }
    }

    /** The assistant's bubble: a column of prose and code blocks, plus a status line at the end. */
    private fun answerBox(index: Int): LinearLayout {
        val box = vertical(this).apply {
            background = rounded(color(R.color.bubble_agent), 24, color(R.color.bubble_agent_border)) // 3.1: frosted card
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            setOnLongClickListener { messageMenu(index); true }
        }
        list.addView(box, bubbleParams(false).apply { width = -1 })
        if (!bulk) Motion.enter(box)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return box
    }

    private fun proseView(text: CharSequence): TextView = textView(text, hub.settings.fontSize.sp(15.5f), R.color.text).apply {
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        if (text is android.text.Spanned && text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java).isNotEmpty())
            movementMethod = android.text.method.LinkMovementMethod.getInstance() // 4.1: tappable links
    }

    /** Fenced code: language label and «کپی» in a header; monospace, LTR, scrolls sideways. */
    private fun codeBlock(lang: String, code: String): View {
        val card = vertical(this).apply {
            background = rounded(color(R.color.code_bg), 12, color(R.color.border))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val head = horizontal(this).apply { setPadding(dp(12), dp(2), dp(4), 0) }
        head.addView(textView(Markdown.langLabel(lang), 12f, R.color.muted).apply {
            textDirection = View.TEXT_DIRECTION_LTR; typeface = android.graphics.Typeface.MONOSPACE
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(smallButton("⧉ " + getString(R.string.copy)) { copyToClipboard(code) })
        card.addView(head, matchWrap())
        card.addView(View(this).apply { setBackgroundColor(color(R.color.border)) }, LinearLayout.LayoutParams(-1, 1))
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = true }
        scroller.addView(ltrText(code, hub.settings.fontSize.sp(13f)).apply {
            setHorizontallyScrolling(true)
            setPadding(dp(12), dp(8), dp(12), dp(10))
        })
        card.addView(scroller, matchWrap())
        return card
    }

    /** (Re)builds an answer bubble from Markdown; [status] is a short line under it (errors in red). */
    private fun renderAnswer(box: LinearLayout, text: String, status: CharSequence? = null, error: Boolean = false) {
        box.removeAllViews()
        for (seg in Markdown.segments(text)) when (seg) {
            is Markdown.Segment.Prose -> box.addView(proseView(MarkdownRenderer.render(this, seg.text, rtlDefault)), matchWrap())
            is Markdown.Segment.Code -> box.addView(codeBlock(seg.lang, seg.code), matchWrap().apply { topMargin = dp(6); bottomMargin = dp(6) })
            is Markdown.Segment.Table -> box.addView(proseView(MarkdownRenderer.render(this, Markdown.tableAsText(seg), rtlDefault)), matchWrap())
        }
        if (!error) AppLinks.chipRow(this, text)?.let { box.addView(it, matchWrap()) } // 4.1: in-chat buttons
        if (status != null) {
            box.addView(textView(status, 13.5f, if (error) R.color.error_text else R.color.muted).apply {
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                if (box.childCount > 0) setPadding(0, dp(8), 0, 0)
            }, matchWrap())
        }
    }

    // ---------------------------------------------------------------- long-press actions

    private fun messageMenu(index: Int) {
        val m = chat.messages.getOrNull(index) ?: return
        val busy = job?.isActive == true
        val lastUser = chat.messages.indexOfLast { it.role == "user" }
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += getString(R.string.copy) to { copyToClipboard(if (m.role == "user") m.text.ifBlank { m.content } else m.content) }
        opts += getString(R.string.ochat_select) to { selectText(if (m.role == "user") OfflineFiles.shown(m.text, m.files) else m.content) }
        if (!busy && lastUser >= 0 && index >= lastUser) opts += getString(R.string.ochat_regenerate) to { regenerate() }
        if (!busy && m.role == "user" && index == lastUser) opts += getString(R.string.ochat_edit_resend) to { editLast() }
        val pics = OfflineFiles.images(m.files).filter { imageFile(it) != null }
        if (pics.isNotEmpty() && App.server.toolkit.ocrReady()) opts += getString(R.string.ochat_ocr) to { ocrImages(pics) { showOcrResult(it) } }
        // 3.4: a message with a zip: its summary, «باز کردن به‌عنوان پروژه»
        for (z in m.files.filter { it.kind == OfflineAttachment.Kind.ZIP }) opts += "📦 " + z.name to { ProjectUi.zipSummary(this, z.name, z.zip?.let { File(it) }, { openProject(z) }, null) }
        AlertDialog.Builder(this).setItems(opts.map { it.first }.toTypedArray()) { _, i -> opts[i].second() }.show()
    }

    private fun selectText(text: String) {
        val t = textView(text, hub.settings.fontSize.sp(15f), R.color.text).apply {
            setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(t) }).setPositiveButton(R.string.ok, null).show()
    }

    /** Drops everything after the last question and asks again. */
    private fun regenerate() {
        if (job?.isActive == true) return
        val last = chat.messages.indexOfLast { it.role == "user" }
        if (last < 0) return
        while (chat.messages.size > last + 1) chat.messages.removeAt(chat.messages.size - 1)
        save()
        renderAll()
        generate()
    }

    /** Puts the last question (and its files) back in the box and removes it and its answer. */
    private fun editLast() {
        if (job?.isActive == true) return
        val last = chat.messages.indexOfLast { it.role == "user" }
        if (last < 0) return
        val m = chat.messages[last]
        while (chat.messages.size > last) chat.messages.removeAt(chat.messages.size - 1)
        save()
        renderAll()
        input.setText(m.text)
        input.setSelection(input.text.length)
        pending.clear(); pending.addAll(m.files)
        renderChips()
        input.requestFocus()
    }

    // ---------------------------------------------------------------- saved chats

    private fun save() {
        if (chat.isEmpty) return
        chat.updated = System.currentTimeMillis()
        val snapshot = chat.copy(messages = ArrayList(chat.messages))
        hub.scope.launch(Dispatchers.IO) { runCatching { OfflineChatStore.save(chatsDir, snapshot) } }
    }

    private fun newChat() {
        if (job?.isActive == true) { Toast.makeText(this, R.string.ochat_busy, Toast.LENGTH_SHORT).show(); return }
        maybeRemember(chat, leaving = true)
        chat = OfflineChat.new()
        if (tabs != null) { hub.settings.mainOfflineChatId = chat.id; MemoryBridge.clearRolling() } // 4.0 «موضوع تازه»
        projectDir?.let { d -> chat.project = d; hub.settings.setProjectOfflineChat(d, chat.id) } // 4.1: «گفتگوی تازه» in a project
        pending.clear(); renderChips()
        input.setText("")
        renderAll()
    }

    private fun openChat(id: String) {
        if (job?.isActive == true) { Toast.makeText(this, R.string.ochat_busy, Toast.LENGTH_SHORT).show(); return }
        hub.scope.launch {
            val c = withContext(Dispatchers.IO) { OfflineChatStore.load(chatsDir, id) }
            if (c == null) { Toast.makeText(this@OfflineChatActivity, R.string.ochat_load_failed, Toast.LENGTH_LONG).show(); return@launch }
            chat = AgentRunner.current?.chat?.takeIf { it.id == id } ?: c // 3.0: the live run's chat object
            if (tabs != null && hub.settings.mainOfflineChatId != id) { hub.settings.mainOfflineChatId = id; MemoryBridge.clearRolling() } // 4.0: continue that thread
            renderAll()
        }
    }

    private fun renameChat() {
        val e = EditText(this).apply { setSingleLine(); setText(chat.title); textDirection = View.TEXT_DIRECTION_FIRST_STRONG; selectAll() }
        val box = vertical(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e, matchWrap()) }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                chat.title = e.text.toString().trim().take(OfflineChatStore.TITLE_MAX)
                if (chat.isEmpty) Toast.makeText(this, R.string.ochat_saved_on_first, Toast.LENGTH_SHORT).show()
                save(); renderState()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun editPersona() {
        val e = EditText(this).apply {
            setText(chat.persona); hint = getString(R.string.ochat_persona_hint)
            minLines = 3; maxLines = 6; gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            filters = arrayOf(android.text.InputFilter.LengthFilter(OfflineFiles.PERSONA_MAX))
        }
        val box = vertical(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(hint(getString(R.string.ochat_persona_sub)), matchWrap())
            addView(e, matchWrap())
        }
        AlertDialog.Builder(this).setTitle(R.string.ochat_persona).setView(box)
            .setPositiveButton(R.string.save) { _, _ -> chat.persona = e.text.toString().trim(); save(); renderState() }
            .setNeutralButton(R.string.ochat_persona_clear) { _, _ -> chat.persona = ""; save(); renderState() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun deleteChat() {
        if (job?.isActive == true) { Toast.makeText(this, R.string.ochat_busy, Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(R.string.ochat_delete_q)
            .setPositiveButton(R.string.delete) { _, _ ->
                val id = chat.id
                hub.scope.launch(Dispatchers.IO) { OfflineChatStore.delete(chatsDir, id); OfflineChatStore.imagesDir(filesDir, id).deleteRecursively() }
                newChat()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** 4.2: the ⋮ menu shared with the online chat ([ChatMenu]: same order, labels and icons). */
    override fun menuBranches() = ChatMenu.branches()

    override fun onCreateOptionsMenu(menu: Menu): Boolean { ChatMenu.create(this, menu); return true }

    override fun branchMenuShown(): Boolean = tabs?.chatShowing ?: true // 4.0

    private fun working(): Boolean = job?.isActive == true || agentRun()?.state == AgentRunner.State.RUNNING

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        ChatMenu.prepare(this, menu, ChatChrome.MenuCtx(online = false, busy = working(), thinking = answeringModel().thinking, memory = memReady()),
            answeringModel().title, null) { e ->
            when (e) {
                ChatChrome.Entry.AGENT_MODE -> hub.settings.agentMode
                ChatChrome.Entry.THINKING -> hub.settings.offlineThinking
                ChatChrome.Entry.PRIVATE -> chat.privateMode
                else -> false
            }
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val e = ChatMenu.entry(item) ?: return super.onOptionsItemSelected(item)
        when (e) {
            ChatChrome.Entry.NEW_CHAT -> newChat()
            ChatChrome.Entry.STOP -> stopNow()
            ChatChrome.Entry.MODEL -> startActivity(Intent(this, OfflineModelActivity::class.java))
            ChatChrome.Entry.RENAME -> renameChat()
            ChatChrome.Entry.PERSONA -> editPersona()
            ChatChrome.Entry.SHARE -> shareLastAnswer()
            ChatChrome.Entry.DELETE -> deleteChat()
            ChatChrome.Entry.AGENT_MODE -> {
                hub.settings.agentMode = !hub.settings.agentMode
                Toast.makeText(this, if (hub.settings.agentMode) R.string.agent_mode_on_toast else R.string.agent_mode_off_toast, Toast.LENGTH_LONG).show()
                renderState()
            }
            ChatChrome.Entry.THINKING -> {
                hub.settings.offlineThinking = !hub.settings.offlineThinking
                Toast.makeText(this, if (hub.settings.offlineThinking) R.string.ochat_thinking_on_toast else R.string.ochat_thinking_off_toast, Toast.LENGTH_LONG).show()
                renderState()
            }
            ChatChrome.Entry.PRIVATE -> {
                chat.privateMode = !chat.privateMode
                if (chat.privateMode) chat.memTurns = chat.userTurns
                save(); renderState()
                Toast.makeText(this, if (chat.privateMode) R.string.mem_private_on_toast else R.string.mem_private_off_toast, Toast.LENGTH_LONG).show()
            }
            ChatChrome.Entry.AGENT_RUNS -> AgentPanel.runsDialog(this, chat.id)
            ChatChrome.Entry.HELP -> showHelp()
            ChatChrome.Entry.SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
            ChatChrome.Entry.UNDO, ChatChrome.Entry.COMPACT, ChatChrome.Entry.FILES, ChatChrome.Entry.AGENT, ChatChrome.Entry.REFRESH, ChatChrome.Entry.PRIVATE_MODE -> Unit // online only
        }
        return true
    }

    /** «توقف»: the same as ■ in the composer (the agent run, or the answer being written). */
    private fun stopNow() {
        if (agentRun()?.state == AgentRunner.State.RUNNING) { AgentRunner.stop(); return }
        if (job?.isActive == true) { stopReason = "user"; call?.cancel(); job?.cancel() }
    }

    /** «اشتراک آخرین پاسخ». */
    private fun shareLastAnswer() {
        val a = chat.messages.lastOrNull { it.role == "assistant" && it.content.isNotBlank() }?.content
        if (a == null) { Toast.makeText(this, R.string.no_answer, Toast.LENGTH_SHORT).show(); return }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, if (a.length > 200_000) a.take(200_000) + "\n…" else a)
        runCatching { startActivity(Intent.createChooser(send, getString(R.string.share))) }
            .onFailure { Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show() }
    }

    // ---------------------------------------------------------------- attachments

    private fun chooseAttach() {
        val items = arrayOf(getString(R.string.ochat_attach_gallery), getString(R.string.ochat_attach_phone), getString(R.string.ochat_attach_armanx))
        AlertDialog.Builder(this).setTitle(R.string.ochat_attach).setItems(items) { _, i ->
            when (i) {
                0 -> pickImages()
                1 -> pickDocuments()
                else -> startActivity(Intent(this, FilesActivity::class.java))
            }
        }.show()
    }

    /** 2.8: the gallery (any app that offers pictures), several at once. */
    private fun pickImages() {
        val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            @Suppress("DEPRECATION") startActivityForResult(Intent.createChooser(i, getString(R.string.ochat_attach_gallery)), REQ_PICK)
        } catch (_: Exception) {
            pickDocuments()
        }
    }

    private fun pickDocuments() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_PICK)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.files_no_app, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Activity result API needs androidx.activity; this screen is a plain Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SPEECH && resultCode == RESULT_OK && data != null) {
            val spoken = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
            val r = com.ayar.agent.text.SpeechText.insert(input.text.toString(), input.selectionStart, input.selectionEnd, spoken)
            input.setText(r.text); input.setSelection(r.cursor.coerceIn(0, input.text.length)); input.requestFocus()
            return
        }
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { uris += it } }
        if (uris.isEmpty()) data.data?.let { uris += it }
        readSources(uris.map { Source.FromUri(it) })
    }

    private fun handleFiles(i: Intent?) {
        val paths = i?.getStringArrayListExtra(EXTRA_FILES) ?: return
        i.removeExtra(EXTRA_FILES)
        if (paths.isNotEmpty()) readSources(paths.map { Source.FromFile(File(it)) })
    }

    private sealed class Source {
        data class FromUri(val uri: Uri) : Source()
        data class FromFile(val file: File) : Source()
    }

    private class Picked(val name: String, val size: Long, val mime: String?, val open: () -> InputStream)

    private fun describe(s: Source): Picked = when (s) {
        is Source.FromFile -> Picked(s.file.name, s.file.length(), FileKinds.mime(s.file.name)) { s.file.inputStream() }
        is Source.FromUri -> {
            var name = s.uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            var size = -1L
            runCatching {
                contentResolver.query(s.uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            }
            Picked(name, size, contentResolver.getType(s.uri)) { contentResolver.openInputStream(s.uri) ?: throw java.io.IOException("no stream") }
        }
    }

    /** Reads up to [max] bytes; the second value is true when the file had more. */
    private fun readCapped(open: () -> InputStream, max: Long): Pair<ByteArray, Boolean> = open().use { s ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var more = false
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            if (out.size() + n > max) { out.write(buf, 0, (max - out.size()).toInt()); more = true; break }
            out.write(buf, 0, n)
        }
        out.toByteArray() to more
    }

    /** 3.4: what the user has typed when attaching (zip entries that match it go first). */
    @Volatile private var zipQuery = ""

    private fun readSources(sources: List<Source>) {
        if (sources.isEmpty()) return
        zipQuery = input.text.toString()
        val wasBusy = readJob?.isActive == true
        val notice = Toast.makeText(this, R.string.ochat_reading, Toast.LENGTH_SHORT)
        if (!wasBusy) notice.show()
        val prev = readJob
        readJob = hub.scope.launch {
            prev?.join()
            val problems = ArrayList<String>()
            for (src in sources) {
                if (pending.size >= OfflineFiles.MAX_FILES) { problems += resources.getQuantityString(R.plurals.ochat_too_many, OfflineFiles.MAX_FILES, OfflineFiles.MAX_FILES); break }
                val r = try { withContext(Dispatchers.IO) { readOne(src) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Result.failure<OfflineAttachment>(e)
                }
                r.onSuccess { a -> pending += a; synchronized(zipPictures) { pending += zipPictures; zipPictures.clear() }; renderChips() }
                r.onFailure { e -> problems += (e as? AttachProblem)?.message ?: getString(R.string.ochat_read_failed, e.message ?: e.javaClass.simpleName) }
            }
            if (problems.isNotEmpty()) AlertDialog.Builder(this@OfflineChatActivity).setTitle(R.string.ochat_attach)
                .setMessage(problems.joinToString("\n\n")).setPositiveButton(R.string.ok, null).show()
            else if (pending.any { it.isImage } && !answeringModel().vision) visionCheck { }
        }
    }

    private class AttachProblem(msg: String) : Exception(msg)

    private suspend fun readOne(src: Source): Result<OfflineAttachment> {
        val p = describe(src)
        if (OfflineFiles.isZip(p.name, p.mime)) return readZip(p) // 3.4
        val (headBytes, _) = readCapped(p.open, 8192)
        val kind = OfflineFiles.kindOf(p.name, p.mime, FileKinds.looksLikeText(headBytes, headBytes.size))
        return when (kind) {
            OfflineFiles.Kind.IMAGE -> Result.success(storeImage(p))
            OfflineFiles.Kind.UNSUPPORTED -> Result.failure(AttachProblem(getString(R.string.ochat_unsupported, p.name)))
            OfflineFiles.Kind.TEXT -> {
                val (bytes, more) = readCapped(p.open, OfflineFiles.MAX_READ_BYTES)
                val (text, cut) = OfflineFiles.decodeText(bytes)
                Result.success(OfflineAttachment(p.name, OfflineAttachment.Kind.TEXT, text, if (p.size >= 0) p.size else bytes.size.toLong(), cut || more))
            }
            OfflineFiles.Kind.PDF -> {
                if (p.size > OfflineFiles.MAX_PDF_BYTES) return Result.failure(AttachProblem(getString(R.string.ochat_pdf_too_big, p.name)))
                val (bytes, more) = readCapped(p.open, OfflineFiles.MAX_PDF_BYTES)
                if (more) return Result.failure(AttachProblem(getString(R.string.ochat_pdf_too_big, p.name)))
                val text = pdfText(bytes, p.name)
                val (t, cut) = OfflineFiles.decodeText(text.toByteArray())
                Result.success(OfflineAttachment(p.name, OfflineAttachment.Kind.PDF, t, bytes.size.toLong(), cut))
            }
        }
    }

    /**
     * 3.4: a zip is kept (inside the Linux when installed, so zip_list / zip_read and «باز کردن به‌عنوان پروژه» reach it),
     * checked (encrypted, zip bomb, ../ paths, size) and summarised: tree first, then the readable entries by importance;
     * the message composer cuts that to the context budget. A vision model also gets up to two pictures from inside.
     */
    private fun readZip(p: Picked): Result<OfflineAttachment> {
        if (p.size > MAX_ZIP_BYTES) return Result.failure(AttachProblem(getString(R.string.zp_too_big, p.name, (MAX_ZIP_BYTES / 1048576).toInt())))
        val rt = App.server.runtime
        val linux = runCatching { rt.isInstalled }.getOrDefault(false)
        val safe = com.ayar.agent.project.ProjectOpen.nameFor(p.name) + ".zip"
        val stamp = System.currentTimeMillis().toString(36)
        val (dir, guest) = if (linux) rt.guest(ZIP_INBOX) to "$ZIP_INBOX/$stamp-$safe" else File(filesDir, "chat_zips") to null
        dir.mkdirs()
        val f = File(dir, "$stamp-$safe")
        val (bytesOk, more) = p.open().use { s -> f.outputStream().use { o ->
            val b = ByteArray(64 * 1024); var n = 0L; var over = false
            while (true) { val k = s.read(b); if (k < 0) break; n += k; if (n > MAX_ZIP_BYTES) { over = true; break }; o.write(b, 0, k) }
            n to over } }
        if (more) { f.delete(); return Result.failure(AttachProblem(getString(R.string.zp_too_big, p.name, (MAX_ZIP_BYTES / 1048576).toInt()))) }
        val l = com.ayar.agent.files.ZipInspect.list(f)
        if (l.problem != null) { f.delete(); return Result.failure(AttachProblem("📦 " + p.name + "\n" + com.ayar.agent.files.ZipInspect.message(l.problem, l.detail, hub.settings.language == "fa"))) }
        val ctx = com.ayar.agent.files.ZipInspect.context(f, p.name, OfflineFiles.MAX_TEXT_CHARS / 2, zipQuery) { b ->
            runCatching { PdfText.extract(b, 40_000).text.takeIf { it.isNotBlank() } }.getOrNull() }
        val text = ctx.text + (if (guest != null) "\n(zip kept at $guest — agent tools zip_list / zip_read read any file in it)" else "")
        if (answeringModel().vision) for ((name, bytes) in com.ayar.agent.files.ZipInspect.images(f, 2)) runCatching {
            zipPictures += storeImage(Picked(p.name.substringBeforeLast('.') + " › " + name.substringAfterLast('/'), bytes.size.toLong(), null) { bytes.inputStream() })
        }
        return Result.success(OfflineAttachment(p.name, OfflineAttachment.Kind.ZIP, text, if (p.size >= 0) p.size else bytesOk, ctx.shown < ctx.files,
            zip = f.absolutePath, zipFiles = ctx.files))
    }

    /** pdftotext of the built-in Linux when installed (best quality), otherwise the built-in reader. */
    private suspend fun pdfText(bytes: ByteArray, name: String): String {
        val rt = App.server.runtime
        val hasLinuxTool = runCatching { rt.isInstalled && rt.guest(PDFTOTEXT).exists() }.getOrDefault(false)
        if (hasLinuxTool) {
            val tmpName = "/tmp/armanx-chat-${System.nanoTime()}.pdf"
            val host = rt.guest(tmpName)
            try {
                host.parentFile?.mkdirs()
                host.writeBytes(bytes)
                val sb = StringBuilder()
                val s = hub.settings
                val r = rt.run("$PDFTOTEXT -enc UTF-8 -nopgbrk '$tmpName' - 2>/dev/null", LinuxRuntime.Prefs(s.link2symlink, s.sharedFolder, s.httpProxy.ifBlank { null }, phoneStorage = s.phoneStorageInLinux)) { line ->
                    if (sb.length < OfflineFiles.MAX_TEXT_CHARS + 1000) sb.append(line).append('\n')
                }
                if (r.ok && sb.isNotBlank()) return sb.toString()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // fall back to the built-in reader
            } finally {
                host.delete()
            }
        }
        val res = withContext(Dispatchers.Default) { PdfText.extract(bytes, OfflineFiles.MAX_TEXT_CHARS + 1000) }
        if (res.encrypted) throw AttachProblem(getString(R.string.ochat_pdf_encrypted, name))
        if (res.notPdf) throw AttachProblem(getString(R.string.ochat_pdf_bad, name))
        if (res.text.isBlank()) {
            val tip = if (runCatching { rt.isInstalled }.getOrDefault(false)) "\n" + getString(R.string.ochat_pdf_tip_linux) else ""
            throw AttachProblem(getString(R.string.ochat_pdf_no_text, name) + tip)
        }
        return res.text
    }

    private fun renderChips() {
        if (::vm.isInitialized) vm.savePending() // 3.6: the files survive process death (paths in SavedStateHandle)
        chips.removeAllViews()
        chipsScroll.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
        for (a in pending.toList()) {
            if (a.isImage) {
                // 2.8: thumbnail chip; ✕ removes it (and its stored copy, which no message uses yet)
                val box = horizontal(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(color(R.color.surface), 16)
                    setPadding(dp(4), dp(4), dp(8), dp(4))
                }
                box.addView(thumbView(a, 44) { showImage(a) }, LinearLayout.LayoutParams(dp(44), dp(44)))
                box.addView(textView("✕", 15f, R.color.muted).apply {
                    setPadding(dp(8), dp(4), dp(2), dp(4))
                    contentDescription = getString(R.string.ochat_remove_file, a.name)
                    isClickable = true
                    setOnClickListener { pending.remove(a); imageFile(a)?.delete(); renderChips() }
                }, wrapWrap())
                chips.addView(box, wrapWrap().apply { marginEnd = dp(6) })
                continue
            }
            if (a.kind == OfflineAttachment.Kind.ZIP) { // 3.4: «زیپ · N فایل»; tap = summary, open as project, remove
                chips.addView(ProjectUi.zipChip(this, a.name, a.zipFiles) {
                    ProjectUi.zipSummary(this, a.name, a.zip?.let { File(it) }, { openProject(a) }, { pending.remove(a); renderChips() })
                }, wrapWrap().apply { marginEnd = dp(6) })
                continue
            }
            val label = (if (a.kind == OfflineAttachment.Kind.PDF) "📕 " else "📎 ") + FileKinds.displayName(a.name) +
                " · " + size(a.size) + "   ✕"
            val c = chip(label) { pending.remove(a); renderChips() }
            c.contentDescription = getString(R.string.ochat_remove_file, a.name)
            chips.addView(c, wrapWrap().apply { marginEnd = dp(6) })
        }
        if (::ocrBtn.isInitialized) ocrBtn.visibility = if (pending.any { it.isImage } && App.server.toolkit.ocrReady()) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- 3.0 agent mode

    /** The agent run of this chat (running or the last one since the app started). */
    private fun agentRun(): AgentRunner.Run? = AgentRunner.current?.takeIf { it.chat === chat }

    private fun attachAgentBox(run: AgentRunner.Run) {
        (agentPanel.box.parent as? android.view.ViewGroup)?.removeView(agentPanel.box)
        list.addView(agentPanel.box, matchWrap().apply { topMargin = dp(6); bottomMargin = dp(6) })
        agentPanel.render(run)
    }

    private fun renderAgent() {
        val run = agentRun() ?: run { renderState(); return }
        if (agentPanel.box.parent == null || chat.messages.size != renderedSize) renderAll() else agentPanel.render(run)
        renderState()
        list.removeCallbacks(agentTick)
        if (run.state == AgentRunner.State.RUNNING) list.postDelayed(agentTick, 1000)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun startAgent(task: String) {
        AgentRunner.start(this, chat, task)
        renderAgent()
    }

    // ---------------------------------------------------------------- sending

    private var call: okhttp3.Call?
        get() = vm.call
        set(v) { vm.call = v }
    /** Why the current answer was cut: user / first / stall / total / loop (2.4.1). */
    private var stopReason: String?
        get() = vm.stopReason
        set(v) { vm.stopReason = v }
    private var firstAt: Long
        get() = vm.firstAt
        set(v) { vm.firstAt = v }
    private var lastAt: Long
        get() = vm.lastAt
        set(v) { vm.lastAt = v }
    private var pendingRender: Boolean
        get() = vm.pendingRender
        set(v) { vm.pendingRender = v }
    /** 2.8: characters of thinking received for the current answer (shown as progress, not as text). */
    private var thoughtChars: Int
        get() = vm.thoughtChars
        set(v) { vm.thoughtChars = v }

    private fun onSend() {
        if (agentRun()?.state == AgentRunner.State.RUNNING) { AgentRunner.stop(); return } // 3.0: ■ stops the agent
        if (hub.settings.agentMode && AgentRunner.active) { Toast.makeText(this, R.string.agent_busy_other, Toast.LENGTH_LONG).show(); return }
        if (job?.isActive == true) {
            // 2.4: cancel the call itself, otherwise the blocking read keeps going until the model finishes
            stopReason = "user"; call?.cancel(); job?.cancel(); return
        }
        if (readJob?.isActive == true) { Toast.makeText(this, R.string.ochat_reading, Toast.LENGTH_SHORT).show(); return }
        val text = input.text.toString().trim()
        if (text.isEmpty() && pending.isEmpty()) return
        if (!llm.ready() && !llm.anyReady()) {
            startActivity(Intent(this, OfflineModelActivity::class.java)); return
        }
        // 2.8: pictures need a model with vision
        if (pending.any { it.isImage } && !answeringModel().vision) { visionCheck { onSend() }; return }
        // 4.0 «یادت باشه …»: pinned memory at once (not in a private chat)
        ThreadMemory.rememberRequest(text)?.let { fact -> rememberNow(fact) }
        val files = pending.toList()
        val system = OfflineFiles.system(chat.persona)
        val picTokens = OfflineFiles.images(files).size * llm.imageTokens(answeringModel()).coerceAtLeast(64)
        val asked = text.ifEmpty { if (files.any { it.isImage } && files.all { it.isImage }) OfflineFiles.imageOnlyPrompt(hub.settings.language) else "" }
        val composed = OfflineFiles.compose(asked, files, (OfflineFiles.attachmentBudget(llm.ctx(), system, text) - picTokens).coerceAtLeast(200)) { name, pct ->
            getString(R.string.ochat_cut_note, name, pct)
        }
        input.setText("")
        pending.clear(); renderChips()
        val msg = OfflineMessage("user", composed.content, text, files, System.currentTimeMillis())
        chat.messages += msg
        if (chat.title.isBlank()) chat.title = OfflineChatStore.titleFrom(text).ifBlank { files.firstOrNull()?.name.orEmpty() }
        save()
        userBubble(OfflineFiles.shown(text, files), chat.messages.size - 1, OfflineFiles.images(files))
        if (composed.kept.any { it < 1.0 }) Toast.makeText(this, R.string.ochat_cut_toast, Toast.LENGTH_LONG).show()
        if (hub.settings.agentMode) { startAgent(composed.content); return } // 3.0
        generate()
    }

    /** Streams an answer to the conversation as it is (it ends with the user's question). */
    private fun generate() {
        val index = chat.messages.size
        val box = answerBox(index)
        streamBox = box; vm.ui = this; vm.streamIndex = index // 3.6: a recreated screen takes over the drawing
        fun show(text: String, status: CharSequence? = null, error: Boolean = false) = vm.show(index, text, status, error)
        show("", "…")
        val runId = vm.beginRun(chat.id, chat.messages.lastOrNull { it.role == "user" }?.text.orEmpty())
        stopReason = null
        val system = OfflineFiles.system(chat.persona)
        val chatAtStart = chat
        fun addAnswer(text: String) {
            if (chat !== chatAtStart) return
            chat.messages += OfflineMessage("assistant", text, text, emptyList(), System.currentTimeMillis())
            save()
        }
        job = hub.scope.launch {
            val sb = StringBuilder()
            var finish: String? = null
            var watchdog: Job? = null
            thoughtChars = 0
            try {
                val want = llm.selected().takeIf { llm.modelInstalled(it) } ?: llm.runningModel?.takeIf { llm.isRunning } ?: llm.installedModels().first()
                if (!llm.isRunning || llm.status != com.ayar.agent.runtime.ServerStatus.RUNNING || llm.runningModel?.id != want.id) {
                    show("", "…") // 3.5.2: the loading state shows only in the composer chip
                    vm.ui?.streamLoading()
                    if (!llm.start(want)) {
                        show("", startFailText(), error = true); return@launch
                    }
                }
                llm.touch()
                val m = llm.runningModel ?: llm.selected()
                // 2.9: profile + relevant memories from the shared memory (local), within a token budget
                // 4.0: + the rolling summary (main thread) and the project's notes, the same block the online chat gets
                val windowed = mainThread && !chatAtStart.privateMode
                if (memReady() && hub.settings.memoryUse) show("", getString(R.string.mem_recalling))
                val sys = withContext(Dispatchers.IO) { memorySystem(system, chatAtStart, windowed) }
                // 2.8: pictures as data URLs (read from app storage off the main thread), thinking per the menu switch
                // 4.0: the main thread sends only the newest turns (older ones are in the rolling summary)
                val turns = withContext(Dispatchers.IO) { chatAtStart.turns { rel -> if (m.vision) dataUrlOf(rel) else null } }
                    .let { all -> if (!windowed) all else all.drop(ThreadMemory.sendFrom(chatAtStart.messages.map { it.role }, chatAtStart.memTurns)) }
                val thinking = hub.settings.offlineThinking && m.thinking
                val imgTok = llm.imageTokens(m)
                val body = LocalLlm.chatRequestTurns(m, turns, llm.ctx(), sys, thinking = thinking, imageTokens = imgTok)
                // 2.7: a long prompt (attached files) takes the phone longer to read before the first word: allow
                // ~60 ms per prompt token beyond the usual 3 minutes (at most 10), and the same extra for the whole answer
                val fitted = LocalLlm.fitTurns(turns, llm.ctx(), sys, LocalLlm.CHAT_MAX_TOKENS, m.vision, imgTok)
                val promptTokens = fitted.sumOf { LocalLlm.estimateTokens(it.text) + it.images.size * imgTok.coerceAtLeast(64) } +
                    (if (thinking) LocalLlm.THINKING_EXTRA_TOKENS * 2 else 0) // thinking: the first visible word comes much later
                val firstLimit = (promptTokens * 60L).coerceIn(LocalLlm.FIRST_TOKEN_TIMEOUT_MS, MAX_FIRST_TOKEN_MS)
                val totalLimit = LocalLlm.ANSWER_TIMEOUT_MS + (firstLimit - LocalLlm.FIRST_TOKEN_TIMEOUT_MS)
                val t0 = System.currentTimeMillis()
                firstAt = 0L; lastAt = t0
                show("", getString(R.string.llm_chat_thinking, 0))
                // watchdog: a clear message instead of a spinner forever (and a live "reading…" counter until the first word)
                watchdog = hub.scope.launch {
                    while (true) {
                        kotlinx.coroutines.delay(1000)
                        val now = System.currentTimeMillis()
                        val why = when {
                            firstAt == 0L && now - t0 > firstLimit -> "first"
                            firstAt != 0L && now - lastAt > LocalLlm.STALL_TIMEOUT_MS -> "stall"
                            now - t0 > totalLimit -> "total"
                            else -> null
                        }
                        if (why != null) { stopReason = why; call?.cancel(); break }
                        if (firstAt == 0L) show("", getString(R.string.llm_chat_thinking, ((now - t0) / 1000).toInt()))
                        else if (thoughtChars > 0 && synchronized(sb) { sb.isEmpty() })
                            show("", getString(R.string.ochat_thinking_progress, thoughtChars, ((now - t0) / 1000).toInt()))
                    }
                }
                pendingRender = false
                val render = Runnable {
                    pendingRender = false
                    val now = synchronized(sb) { sb.toString() }
                    show(now); vm.progress(now) // 3.6: the partial answer survives process death
                    vm.ui?.streamScroll()
                }
                finish = withContext(Dispatchers.IO) {
                    stream(body) { delta ->
                        synchronized(sb) { sb.append(delta) }
                        // re-render at most ~6 times a second: rebuilding a long answer on every token made the UI lag
                        if (!pendingRender) { pendingRender = true; vm.main.postDelayed(render, 160) }
                        LoopGuard.looping(synchronized(sb) { sb.toString() })
                    }
                }
                watchdog.cancel()
                vm.main.removeCallbacks(render)
                var out = sb.toString()
                if (finish == "loop") out = LoopGuard.clean(out)
                if (out.isBlank() && stopReason == null) {
                    show("", getString(R.string.llm_chat_empty), error = true)
                } else {
                    show(out, note(finish))
                    addAnswer(out)
                    if (chat === chatAtStart) maybeRemember(chatAtStart, leaving = false)
                    chatAtStart.project.takeIf { it.isNotBlank() }?.let { dir -> // 4.0: a dated line in the project's notes
                        val q = chatAtStart.messages.lastOrNull { it.role == "user" }?.text.orEmpty()
                        hub.scope.launch(Dispatchers.IO) { MemoryBridge.appendNote(dir, "offline", q + " → " + out.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()) }
                    }
                }
                llm.touch()
            } catch (e: CancellationException) {
                watchdog?.cancel()
                val out = sb.toString()
                if (out.isNotBlank()) { addAnswer(out); show(out, "⏹") }
                else show("", getString(R.string.llm_chat_stopped))
                throw e
            } catch (e: Exception) {
                watchdog?.cancel()
                val out = sb.toString()
                val reason = stopReason
                val msg = when (reason) {
                    "user" -> getString(R.string.llm_chat_stopped)
                    "first" -> getString(R.string.llm_chat_timeout_first)
                    "stall" -> getString(R.string.llm_chat_timeout_stall)
                    "total" -> getString(R.string.llm_chat_timeout_total)
                    else -> if (!llm.healthy()) getString(R.string.llm_chat_server_gone) else getString(R.string.llm_chat_error, e.message ?: e.javaClass.simpleName)
                }
                if (out.isNotBlank()) {
                    addAnswer(out)
                    if (reason == "user") show(out, "⏹") else show(out, "⚠️ $msg", error = true)
                } else show("", msg, error = reason != "user")
            } finally {
                call = null
                vm.endRun(runId)
                vm.ui?.streamState()
            }
        }
        renderState()
    }

    // ---------------------------------------------------------------- 2.9 shared memory

    private fun memReady() = App.server.toolkit.memoryReady()

    /**
     * The system prompt with the context block (unchanged on any failure): profile + the memories relevant to the recent
     * topic (4.0: query from the conversation, not only the last two messages), the main thread's rolling summary when
     * [windowed], and the project's notes at the start of a project chat.
     */
    private suspend fun memorySystem(system: String, c: OfflineChat, windowed: Boolean): String {
        val msgs = c.messages
        val current = msgs.lastOrNull { it.role == "user" }?.let { it.text.ifBlank { it.content } }.orEmpty()
        val history = msgs.dropLast(1).map { it.role to (if (it.role == "user") it.text.ifBlank { it.content } else it.content) }
        val budget = Memory.budget(llm.ctx())
        val mem = if (memReady() && hub.settings.memoryUse && !current.isBlank()) MemoryBridge.recallBlock(ThreadMemory.buildQuery(current, history), budget) else null
        val rolling = if (windowed) MemoryBridge.rolling() else null
        val notes = c.project.takeIf { it.isNotBlank() && notesSent.add(c.id) }?.let { MemoryBridge.readNotes(it) }
        return Memory.withMemory(system, ThreadMemory.contextBlock(mem, rolling, notes, c.project.substringAfterLast('/').ifBlank { null }, budget / 2))
    }

    /** 4.0 «یادت باشه …»: a pinned memory at once (never from a private chat). */
    private fun rememberNow(fact: String) {
        if (chat.privateMode) { Toast.makeText(this, R.string.mem_pin_private, Toast.LENGTH_SHORT).show(); return }
        hub.scope.launch {
            val ok = MemoryBridge.pin(fact, "offline-chat")
            Toast.makeText(this@OfflineChatActivity, if (ok) R.string.mem_pinned_now else R.string.mem_pin_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Every few turns (4.0: 3, was 6) and when the chat is left: a short summary and candidate memories into the shared
     * memory (never for a private chat or with auto-remember off) and, for the main thread, into its rolling summary.
     * The on-phone model writes it when it is already running (never started just for this); 4.0: otherwise a plain
     * «user asked X → answer Y» note is stored instead of skipping, so nothing is lost.
     */
    private fun maybeRemember(c: OfflineChat, leaving: Boolean) {
        if (c.isEmpty) return
        val main = tabs != null && c.id == hub.settings.mainOfflineChatId && !c.privateMode
        val toMemory = !c.privateMode && hub.settings.memoryAuto && memReady()
        if (!main && !toMemory) return
        if (!Memory.shouldSummarize(c.userTurns, c.memTurns, leaving)) return
        if (job?.isActive == true && !leaving) return // the model is answering: next turn
        val start = ThreadMemory.windowStart(c.messages.map { it.role }, c.userTurns - c.memTurns)
        val turns = c.messages.subList(start, c.messages.size).map { it.role to (if (it.role == "user") it.text.ifBlank { it.content } else it.content) }
        val upTo = c.userTurns
        c.memTurns = upTo // at most one attempt per stretch of turns
        val source = "offline-chat:" + (llm.runningModel?.takeIf { llm.isRunning }?.id ?: "note")
        hub.scope.launch(Dispatchers.IO) {
            runCatching {
                MemoryBridge.summarize(c.id, upTo, c.title, source, turns, main, toMemory)
                c.updated = System.currentTimeMillis()
                OfflineChatStore.save(chatsDir, c.copy(messages = ArrayList(c.messages)))
            }
        }
    }

    /** A short line under an answer that was cut on purpose. */
    private fun note(finish: String?): String? = when (finish) {
        "loop" -> getString(R.string.llm_chat_loop)
        "length" -> getString(R.string.llm_chat_length)
        else -> null
    }

    fun startFailText(): String = describeLlmStart(llm.startError)

    /**
     * Streams one answer (2.4.1: the request is [LocalLlm.chatRequest]: chat roles, the model's own sampling, history cut to
     * the context, a 1 024-token cap). [onDelta] returns true when the answer has gone into a loop, which ends it.
     * Returns the finish reason ("stop", "length", "loop").
     */
    private fun stream(body: JSONObject, onDelta: (String) -> Boolean): String? {
        val req = Request.Builder().url(LocalLlm.baseUrl(hub.settings.offlinePort) + "/chat/completions")
            .header("Authorization", "Bearer " + hub.settings.ensureOfflineApiKey())
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val c = http.newCall(req)
        call = c
        if (stopReason != null) c.cancel()
        var finish: String? = null
        c.execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}: " + (r.body?.string()?.take(200) ?: ""))
            val src = r.body?.source() ?: return null
            while (true) {
                val line = src.readUtf8Line() ?: break
                if (LocalLlm.isDone(line)) break
                LocalLlm.streamTimings(line)?.let { llm.lastSpeed = it }
                LocalLlm.streamFinish(line)?.let { finish = it }
                LocalLlm.streamReasoning(line)?.let { r ->
                    val now = System.currentTimeMillis()
                    if (firstAt == 0L) firstAt = now
                    lastAt = now; thoughtChars += r.length
                }
                val d = LocalLlm.streamDelta(line) ?: continue
                val now = System.currentTimeMillis()
                if (firstAt == 0L) firstAt = now
                lastAt = now
                if (onDelta(d)) { finish = "loop"; c.cancel(); break } // closing the response stops generation on the server
            }
        }
        return finish
    }

    companion object {
        /** Absolute phone paths of files to attach (from the file manager). */
        const val EXTRA_FILES = "offline_files"
        const val EXTRA_CHAT_ID = "offline_chat"
        const val EXTRA_NEW_CHAT = "offline_new" // 3.5
        const val EXTRA_DRAFT = "offline_draft" // 3.4
        const val CHATS_DIR = "offline_chats"
        private const val STATE_CHAT = "chat_id"
        private const val REQ_PICK = 7
        private const val REQ_MIC = 8
        private const val REQ_SPEECH = 9
        private const val PDFTOTEXT = "/usr/bin/pdftotext"
        /** 3.4: zips up to this size are attached (kept as a copy; the context only gets the summary). */
        const val MAX_ZIP_BYTES = 300L * 1024 * 1024
        /** 3.4: where attached zips are kept inside the Linux (the agent's zip_list / zip_read reach them). */
        const val ZIP_INBOX = "/root/armanx-agent/.inbox/zips"
        /** Longest wait for the first word of an answer with big attachments (2.7). */
        private const val MAX_FIRST_TOKEN_MS = 10 * 60_000L

        /** Opens the offline chat (the one already open, when there is one) with [files] attached. */
        fun sendFiles(a: android.app.Activity, files: List<File>) {
            a.startActivity(Intent(a, OfflineChatActivity::class.java)
                .putStringArrayListExtra(EXTRA_FILES, ArrayList(files.map { it.absolutePath }))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
