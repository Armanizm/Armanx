package com.ayar.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.RuntimeSources
import com.ayar.agent.runtime.ServerStatus
import com.ayar.agent.runtime.ToolchainInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 5.10 «راهنمای راه‌اندازی»: the full setup guide for a new user, in the same screen that used
 * to be the 3-step wizard. Welcome with Nova and the three honest numbers, a live checklist of
 * the install (real markers + [com.ayar.agent.runtime.InstallProgress], plain words, raw log
 * folded away), then the optional steps — free model/key, notifications, shared folder, battery,
 * offline model, toolbox, app-building tools — each «انجام بده» / «فعلاً رد کن», ticked from the
 * phone's real state when the user comes back. Returning users reach it from Settings
 * ([EXTRA_GUIDE]) and are never thrown back into it.
 */
class OnboardingActivity : BaseActivity() {
    private val server get() = App.server
    private lateinit var choosePage: LinearLayout
    private lateinit var installPage: LinearLayout
    private lateinit var readyPage: LinearLayout
    private lateinit var nova: NovaView
    private lateinit var stepText: TextView
    private lateinit var detailText: TextView
    private lateinit var lineText: TextView
    private lateinit var bar: ProgressRing
    private lateinit var checklistBox: LinearLayout
    private lateinit var optionalBox: LinearLayout
    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var cancelBtn: View
    private lateinit var goBtn: View
    private lateinit var stepLabelView: TextView
    private lateinit var titleView: TextView
    private var builtin = true
    private var finishing = false
    private var fromSettings = false

    private val onInstall: () -> Unit = { render() }
    private val onServer: (ServerStatus) -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.guide_title)
        fromSettings = intent.getBooleanExtra(EXTRA_GUIDE, false)
        val root = vertical(this, 16)
        choosePage = vertical(this, 20).apply { background = glass(28) }
        installPage = vertical(this, 20).apply { background = glass(28); visibility = View.GONE }
        readyPage = vertical(this, 20).apply { background = glass(28); visibility = View.GONE }
        root.addView(choosePage, matchWrap()); root.addView(installPage, matchWrap()); root.addView(readyPage, matchWrap())
        buildChoose(); buildInstall(); buildReady()
        val frame = android.widget.FrameLayout(this)
        frame.addView(AuroraView(this), android.widget.FrameLayout.LayoutParams(-1, -1))
        frame.addView(ScrollView(this).apply { addView(root); isFillViewport = true }, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        when {
            server.installing || builtin && intent.getBooleanExtra(EXTRA_INSTALL, false) -> showInstall()
            fromSettings && server.runtime.isInstalled -> showReady()
            fromSettings -> showInstall() // opened from Settings before installing: the checklist shows what is left
        }
    }

    override fun onStart() {
        super.onStart()
        server.addInstallListener(onInstall); server.addListener(onServer)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::optionalBox.isInitialized && readyPage.visibility == View.VISIBLE) buildOptional()
    }

    override fun onStop() {
        super.onStop()
        server.removeInstallListener(onInstall); server.removeListener(onServer)
    }

    // ---- welcome ---------------------------------------------------------------------------------

    private fun novaBadge(sizeDp: Int): NovaView = NovaView(this, circular = true).apply {
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private fun buildChoose() {
        val rt = server.runtime
        val dl = rt.abi?.let { RuntimeSources.totalDownload(it) } ?: 0
        choosePage.addView(hint(getString(R.string.guide_title)), matchWrap())
        nova = novaBadge(152)
        choosePage.addView(nova)
        choosePage.addView(textView(getString(R.string.onb_welcome), 23f, bold = true).apply { gravity = Gravity.CENTER }, matchWrap().apply { topMargin = dp(10) })
        choosePage.addView(textView(getString(R.string.guide_welcome_body), 15.5f), matchWrap().apply { topMargin = dp(10) })
        // the three honest numbers, before anything starts
        val nums = vertical(this)
        for (n in listOf(R.string.guide_num_download, R.string.guide_num_space, R.string.guide_num_time)) {
            nums.addView(textView("•  " + getString(n), 15f, bold = true), matchWrap().apply { topMargin = dp(6) })
        }
        choosePage.addView(nums, matchWrap().apply { topMargin = dp(12) })
        choosePage.addView(hint(getString(R.string.onb_simple_intro, size(dl))), matchWrap().apply { topMargin = dp(10) })
        val free = rt.freeBytes()
        choosePage.addView(hint(getString(R.string.onb_free_now, if (free >= 0) size(free) else "?")), matchWrap().apply { topMargin = dp(6) })
        if (!rt.isSupported) {
            builtin = false
            val only32 = !com.ayar.agent.runtime.Abi.has64Bit(Build.SUPPORTED_ABIS.toList())
            choosePage.addView(textView(if (only32) getString(R.string.onb_32bit, Build.SUPPORTED_ABIS.joinToString())
                else getString(R.string.inst_err_abi, Build.SUPPORTED_ABIS.joinToString()), 13.5f, R.color.error_text),
                matchWrap().apply { topMargin = dp(8) })
        }
        if (builtin) {
            choosePage.addView(mainAction(getString(R.string.guide_start)) { startBuiltin() }, matchWrap().apply { topMargin = dp(24) })
        }
        choosePage.addView(smallButton(getString(R.string.onb_have_server)) { useExternal() }, wrapWrap().apply { topMargin = dp(10) })
        // advanced: download sources and proxy (Iran: GitHub/CDNs may be slow or blocked)
        val adv = advancedSection(choosePage)
        saveMirrors = MirrorFields.addTo(this, adv, hub.settings)
    }

    private var saveMirrors: () -> Unit = {}

    private fun startBuiltin() {
        saveMirrors()
        hub.settings.mode = ServerMode.BUILTIN
        showInstall()
        if (!server.runtime.isInstalled) server.beginInstall() else afterInstall()
    }

    private fun useExternal() {
        saveMirrors()
        hub.settings.mode = ServerMode.EXTERNAL
        startActivity(Intent(this, ConnectActivity::class.java)); finish()
    }

    // ---- live checklist --------------------------------------------------------------------------

    private fun buildInstall() {
        stepLabelView = hint(getString(R.string.guide_main_title))
        installPage.addView(stepLabelView, matchWrap())
        installPage.addView(novaBadge(96).also { installNova = it })
        titleView = textView(getString(R.string.inst_title), 21f, bold = true)
        installPage.addView(titleView, matchWrap().apply { topMargin = dp(8) })
        installPage.addView(hint(getString(R.string.inst_keep_open)), matchWrap().apply { topMargin = dp(4) })
        stepText = textView("", 16f, bold = true).apply { setPadding(0, dp(18), 0, dp(4)) }
        installPage.addView(stepText, matchWrap())
        bar = ProgressRing(this).apply { max = 1000 }
        installPage.addView(bar, matchWrap().apply { topMargin = dp(6); bottomMargin = dp(6) })
        detailText = hint("")
        installPage.addView(detailText, matchWrap())
        checklistBox = vertical(this)
        installPage.addView(checklistBox, matchWrap().apply { topMargin = dp(14) })
        // raw log only inside the folded «جزئیات»
        val adv = advancedSection(installPage)
        adv.addView(hint(getString(R.string.guide_details)), matchWrap())
        lineText = ltrText("", 11.5f).apply { maxLines = 3; setPadding(0, dp(6), 0, 0) }
        adv.addView(lineText, matchWrap())

        errorCard = vertical(this, 14).apply {
            background = rounded(color(R.color.error_bg), 20)
            visibility = View.GONE
        }
        errorText = textView("", 14f, R.color.error_text)
        errorCard.addView(errorText, matchWrap())
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.try_again)) { if (builtin) server.beginInstall() })
        row.addView(smallButton(getString(R.string.onb_mirrors)) { MirrorFields.dialog(this, hub.settings) })
        row.addView(smallButton(getString(R.string.copy)) { copyToClipboard(errorText.text) })
        errorCard.addView(row, matchWrap())
        installPage.addView(errorCard, matchWrap().apply { topMargin = dp(12) })

        cancelBtn = smallButton(getString(R.string.cancel)) { server.cancelInstall() }
        installPage.addView(cancelBtn, wrapWrap().apply { topMargin = dp(12) })
        installPage.addView(smallButton(getString(R.string.onb_use_external)) {
            server.cancelInstall()
            hub.settings.mode = ServerMode.EXTERNAL
            startActivity(Intent(this, ConnectActivity::class.java)); finish()
        }, wrapWrap())
        buildChecklist()
    }

    private lateinit var installNova: NovaView
    private lateinit var readyNova: NovaView

    private fun showInstall() {
        choosePage.visibility = View.GONE
        readyPage.visibility = View.GONE
        installPage.visibility = View.VISIBLE
        render()
    }

    private fun showReady() {
        choosePage.visibility = View.GONE
        installPage.visibility = View.GONE
        readyPage.visibility = View.VISIBLE
        readyNova.setState(NovaState.SUCCESS)
        buildOptional()
    }

    private fun stepTitle(step: GuideStep): String = getString(when (step) {
        GuideStep.CHECK -> R.string.guide_step_check
        GuideStep.DOWNLOAD_LINUX -> R.string.guide_step_download_linux
        GuideStep.EXTRACT_LINUX -> R.string.guide_step_extract_linux
        GuideStep.BASE_PACKAGES -> R.string.guide_step_base_packages
        GuideStep.OPENCODE -> R.string.guide_step_opencode
        GuideStep.START_SERVER -> R.string.guide_step_start_server
        GuideStep.FIRST_CHAT -> R.string.guide_step_first_chat
        GuideStep.MODEL_KEY -> R.string.guide_step_model_key
        GuideStep.NOTIFICATIONS -> R.string.guide_step_notifications
        GuideStep.SHARED_FOLDER -> R.string.guide_step_shared_folder
        GuideStep.BATTERY -> R.string.guide_step_battery
        GuideStep.OFFLINE_MODEL -> R.string.guide_step_offline_model
        GuideStep.TOOLKIT -> R.string.guide_step_toolkit
        GuideStep.APK_TOOLS -> R.string.guide_step_apk_tools
    })

    private fun stepDesc(step: GuideStep): String = getString(when (step) {
        GuideStep.CHECK -> R.string.guide_step_check_desc
        GuideStep.DOWNLOAD_LINUX -> R.string.guide_step_download_linux_desc
        GuideStep.EXTRACT_LINUX -> R.string.guide_step_extract_linux_desc
        GuideStep.BASE_PACKAGES -> R.string.guide_step_base_packages_desc
        GuideStep.OPENCODE -> R.string.guide_step_opencode_desc
        GuideStep.START_SERVER -> R.string.guide_step_start_server_desc
        GuideStep.FIRST_CHAT -> R.string.guide_step_first_chat_desc
        GuideStep.MODEL_KEY -> R.string.guide_step_model_key_desc
        GuideStep.NOTIFICATIONS -> R.string.guide_step_notifications_desc
        GuideStep.SHARED_FOLDER -> R.string.guide_step_shared_folder_desc
        GuideStep.BATTERY -> R.string.guide_step_battery_desc
        GuideStep.OFFLINE_MODEL -> R.string.guide_step_offline_model_desc
        GuideStep.TOOLKIT -> R.string.guide_step_toolkit_desc
        GuideStep.APK_TOOLS -> R.string.guide_step_apk_tools_desc
    })

    private fun statusWord(status: GuideStatus): String = getString(when (status) {
        GuideStatus.DONE -> R.string.guide_status_done
        GuideStatus.CURRENT -> R.string.guide_status_current
        GuideStatus.WAITING -> R.string.guide_status_waiting
        GuideStatus.ERROR -> R.string.guide_status_error
        GuideStatus.SKIPPED -> R.string.guide_skipped
        GuideStatus.OPTIONAL -> R.string.guide_status_optional
    })

    private fun statusMark(status: GuideStatus): String = when (status) {
        GuideStatus.DONE -> "✓"
        GuideStatus.CURRENT -> "◐"
        GuideStatus.ERROR -> "!"
        GuideStatus.SKIPPED -> "–"
        else -> "○"
    }

    /** One card per step, 5.6 style: separate card, hairline-free, status readable at a glance. */
    private fun stepCard(item: GuideItem, extra: String? = null, actions: LinearLayout.() -> Unit = {}): LinearLayout {
        val c = card()
        val head = horizontal(this)
        val markColor = when (item.status) {
            GuideStatus.DONE, GuideStatus.CURRENT -> R.color.accent
            GuideStatus.ERROR -> R.color.error_text
            else -> R.color.muted
        }
        head.addView(textView(statusMark(item.status), 18f, markColor, bold = true), wrapWrap())
        val texts = vertical(this)
        texts.addView(textView(stepTitle(item.step), 16f, bold = item.status == GuideStatus.CURRENT), matchWrap())
        texts.addView(hint(stepDesc(item.step)), matchWrap())
        if (!extra.isNullOrBlank()) texts.addView(hint(extra), matchWrap().apply { topMargin = dp(4) })
        head.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        c.addView(head, matchWrap())
        c.actions()
        c.contentDescription = stepTitle(item.step) + " — " + statusWord(item.status)
        return c
    }

    private fun items(): List<GuideItem> = SetupGuide.checklist(
        doneMarkers = runCatching { server.installer.doneMarkers() }.getOrDefault(emptySet()),
        current = if (server.installing) server.installProgress?.step else null,
        failed = server.installError != null && !server.installing,
        installed = server.runtime.isInstalled,
        serverRunning = server.isRunning,
        firstChatDone = hub.settings.onboardingDone,
        optionalDone = if (::readyPage.isInitialized && readyPage.visibility == View.VISIBLE) optionalDone() else emptySet(),
        skipped = hub.settings.guideSkipped,
    )

    private fun buildChecklist() {
        if (!::checklistBox.isInitialized) return
        checklistBox.removeAllViews()
        for (item in items().filter { !it.step.optional }) {
            checklistBox.addView(stepCard(item), matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun render() {
        if (!::installPage.isInitialized || installPage.visibility != View.VISIBLE) return
        val p = server.installProgress
        val err = server.installError
        if (p != null) {
            stepText.text = getString(R.string.inst_step_of, p.index + 1, p.count, stepLabel(p.step))
            val f = p.fraction
            bar.isIndeterminate = f == null || f <= 0f && p.bytes == 0L
            if (f != null) bar.progress = (f * 1000).toInt()
            detailText.text = when {
                p.total != null && p.total > 0 -> getString(R.string.inst_bytes, size(p.bytes), size(p.total))
                p.bytes > 0 && p.step == com.ayar.agent.runtime.InstallStep.EXTRACT_ROOTFS -> resources.getQuantityString(R.plurals.inst_files, p.bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), p.bytes)
                p.bytes > 0 -> size(p.bytes)
                else -> ""
            }
            lineText.text = p.line ?: ""
        }
        cancelBtn.gone(!server.installing)
        errorCard.gone(err == null || server.installing)
        installNova.setState(when {
            err != null && !server.installing -> NovaState.ERROR
            server.installing -> NovaState.WORKING
            else -> NovaState.IDLE
        })
        if (err != null && !server.installing) {
            errorText.text = describeInstall(err)
            bar.isIndeterminate = false
        }
        buildChecklist()
        if (!server.installing && err == null && server.runtime.isInstalled && !fromSettings) afterInstall()
    }

    /** Installed: start the server, then the optional steps and the first chat. */
    private fun afterInstall() {
        if (finishing) return
        finishing = true
        stepText.text = getString(R.string.inst_starting_server)
        bar.isIndeterminate = true
        installNova.setState(NovaState.WORKING)
        hub.scope.launch {
            val ok = server.start()
            if (!ok) {
                finishing = false
                errorCard.gone(false)
                installNova.setState(NovaState.ERROR)
                errorText.text = getString(R.string.srv_start_failed) + "\n\n" + server.log.snapshot().takeLast(8).joinToString("\n")
                buildChecklist()
                return@launch
            }
            hub.settings.onboardingDone = true
            Celebrate.burst(this@OnboardingActivity, getString(R.string.onb_ready_title))
            showReady()
        }
    }

    // ---- optional steps + finish -----------------------------------------------------------------

    private fun buildReady() {
        readyPage.addView(hint(getString(R.string.guide_optional_title)), matchWrap())
        readyNova = novaBadge(120)
        readyPage.addView(readyNova)
        readyPage.addView(textView(getString(R.string.onb_ready_title), 22f, bold = true).apply { gravity = Gravity.CENTER }, matchWrap().apply { topMargin = dp(10) })
        readyPage.addView(textView(getString(R.string.guide_optional_body), 15f), matchWrap().apply { topMargin = dp(8) })
        optionalBox = vertical(this)
        readyPage.addView(optionalBox, matchWrap().apply { topMargin = dp(6) })
        val sample = card()
        sample.addView(textView(getString(R.string.guide_sample_title), 16f, bold = true), matchWrap())
        sample.addView(textView(getString(R.string.guide_sample), 15f), matchWrap().apply { topMargin = dp(6) })
        sample.addView(smallButton(getString(R.string.guide_copy_sample)) { copyToClipboard(getString(R.string.guide_sample)) }, wrapWrap().apply { topMargin = dp(8) })
        readyPage.addView(sample, matchWrap().apply { topMargin = dp(14) })
        goBtn = mainAction(getString(R.string.onb_go_chat)) { openFirstChat() }
        readyPage.addView(goBtn, matchWrap().apply { topMargin = dp(20) })
    }

    /** What is already true on this phone, so finished optional steps tick themselves on return. */
    private fun optionalDone(): Set<GuideStep> {
        val s = hub.settings
        val done = mutableSetOf<GuideStep>()
        if (s.modelKey != null || s.openRouterKey.isNotBlank() || s.tarsKey.isNotBlank() ||
            s.activeFreeProviderIds().isNotEmpty()) done += GuideStep.MODEL_KEY
        if (NotificationManagerCompat.from(this).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED))
            done += GuideStep.NOTIFICATIONS
        if (server.runtime.sharedFolderAllowed()) done += GuideStep.SHARED_FOLDER
        if (isBatteryExempt()) done += GuideStep.BATTERY
        if (runCatching { LocalLlm.MODELS.any { server.llm.modelInstalled(it) } }.getOrDefault(false)) done += GuideStep.OFFLINE_MODEL
        if (runCatching { server.toolkit.installedItems().isNotEmpty() }.getOrDefault(false)) done += GuideStep.TOOLKIT
        if (runCatching { ToolchainInstaller.present(server.runtime) }.getOrDefault(false)) done += GuideStep.APK_TOOLS
        return done
    }

    private fun buildOptional() {
        if (!::optionalBox.isInitialized) return
        optionalBox.removeAllViews()
        for (item in items().filter { it.step.optional }) {
            optionalBox.addView(stepCard(item) {
                if (item.status != GuideStatus.DONE) {
                    val row = horizontal(this@OnboardingActivity)
                    row.addView(smallButton(getString(R.string.guide_do)) { doOptional(item.step) })
                    if (item.status != GuideStatus.SKIPPED) {
                        row.addView(smallButton(getString(R.string.guide_skip)) {
                            hub.settings.guideSkipped = hub.settings.guideSkipped + item.step.key
                            buildOptional()
                        })
                    }
                    addView(row, matchWrap().apply { topMargin = dp(8) })
                }
            }, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun doOptional(step: GuideStep) {
        // doing it un-skips it; the tick itself comes from the phone's real state on return
        hub.settings.guideSkipped = hub.settings.guideSkipped - step.key
        when (step) {
            GuideStep.MODEL_KEY -> startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_MODELS))
            GuideStep.NOTIFICATIONS ->
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 510)
                else buildOptional()
            GuideStep.SHARED_FOLDER -> requestAllFiles()
            GuideStep.BATTERY -> askBatteryExemption(force = true)
            GuideStep.OFFLINE_MODEL -> startActivity(Intent(this, OfflineModelActivity::class.java))
            GuideStep.TOOLKIT -> startActivity(Intent(this, ToolkitActivity::class.java))
            GuideStep.APK_TOOLS -> startActivity(Intent(this, ToolchainActivity::class.java))
            else -> Unit
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (readyPage.visibility == View.VISIBLE) buildOptional()
    }

    private fun openFirstChat() {
        hub.scope.launch {
            try {
                hub.disconnect()
                val api = hub.connect()
                val s = api.createSession(hub.settings.builtinDirectory, null)
                // 4.0: the first chat becomes the main thread and the app opens on it (tabs, no list in between)
                hub.settings.mainSessionId = s.id
                hub.settings.mainSessionDir = hub.settings.builtinDirectory.takeUnless { com.ayar.agent.chat.ThreadMemory.isProjectDir(it) }.orEmpty()
                hub.settings.chatMode = com.ayar.agent.chat.ChatMode.ONLINE
                MainTabs.openMain(this@OnboardingActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MainTabs.openMain(this@OnboardingActivity) // 4.0
            }
        }
    }

    companion object {
        const val EXTRA_INSTALL = "install"
        /** Opened from Settings by a returning user: show the checklist, never restart onboarding. */
        const val EXTRA_GUIDE = "setup_guide"
    }
}
