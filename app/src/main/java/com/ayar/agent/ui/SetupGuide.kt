package com.ayar.agent.ui

import com.ayar.agent.runtime.InstallStep

/**
 * 5.10 «راهنمای راه‌اندازی»: the pure checklist model behind [OnboardingActivity].
 * Real state in (install markers, the running install step, what is already set up on the
 * phone, steps the user said «بعداً» to), checklist out — so the order and the status of
 * every step are unit-tested without a device.
 */
enum class GuideStep(val key: String, val optional: Boolean) {
    CHECK("check", false),
    DOWNLOAD_LINUX("download_linux", false),
    EXTRACT_LINUX("extract_linux", false),
    BASE_PACKAGES("base_packages", false),
    OPENCODE("opencode", false),
    START_SERVER("start_server", false),
    FIRST_CHAT("first_chat", false),
    MODEL_KEY("model_key", true),
    NOTIFICATIONS("notifications", true),
    SHARED_FOLDER("shared_folder", true),
    BATTERY("battery", true),
    OFFLINE_MODEL("offline_model", true),
    TOOLKIT("toolkit", true),
    APK_TOOLS("apk_tools", true);

    companion object {
        fun of(key: String): GuideStep? = entries.firstOrNull { it.key == key }
    }
}

enum class GuideStatus { DONE, CURRENT, WAITING, ERROR, SKIPPED, OPTIONAL }

data class GuideItem(val step: GuideStep, val status: GuideStatus)

object SetupGuide {
    val MAIN_STEPS: List<GuideStep> = GuideStep.entries.filter { !it.optional }
    val OPTIONAL_STEPS: List<GuideStep> = GuideStep.entries.filter { it.optional }

    /** Which guide card an installer step belongs to (configure rides along with unpacking). */
    fun guideStepOf(step: InstallStep): GuideStep = when (step) {
        InstallStep.CHECK -> GuideStep.CHECK
        InstallStep.DOWNLOAD_ROOTFS -> GuideStep.DOWNLOAD_LINUX
        InstallStep.EXTRACT_ROOTFS, InstallStep.CONFIGURE -> GuideStep.EXTRACT_LINUX
        InstallStep.APT_BASICS -> GuideStep.BASE_PACKAGES
        InstallStep.DOWNLOAD_OPENCODE, InstallStep.INSTALL_OPENCODE, InstallStep.VERIFY -> GuideStep.OPENCODE
    }

    /** Install markers that prove a main step finished (CHECK/VERIFY leave none; later markers prove them). */
    private fun markersOf(step: GuideStep): List<String> = when (step) {
        GuideStep.DOWNLOAD_LINUX -> listOf(InstallStep.DOWNLOAD_ROOTFS.marker)
        GuideStep.EXTRACT_LINUX -> listOf(InstallStep.EXTRACT_ROOTFS.marker, InstallStep.CONFIGURE.marker)
        GuideStep.BASE_PACKAGES -> listOf(InstallStep.APT_BASICS.marker)
        GuideStep.OPENCODE -> listOf(InstallStep.DOWNLOAD_OPENCODE.marker, InstallStep.INSTALL_OPENCODE.marker)
        else -> emptyList()
    }

    /**
     * The whole checklist. [doneMarkers] are the installer's real marker files, [current] the
     * install step running now (null when idle), [failed] an install error is showing,
     * [installed] Linux+OpenCode are in place, [serverRunning] the server answered,
     * [firstChatDone] onboarding already produced the first chat, [optionalDone] the optional
     * steps already true on this phone, [skipped] the optional steps the user put off.
     */
    fun checklist(
        doneMarkers: Set<String>,
        current: InstallStep?,
        failed: Boolean,
        installed: Boolean,
        serverRunning: Boolean,
        firstChatDone: Boolean,
        optionalDone: Set<GuideStep>,
        skipped: Set<String>,
    ): List<GuideItem> {
        val currentGuide = current?.let { guideStepOf(it) }
        fun mainDone(step: GuideStep): Boolean = when (step) {
            GuideStep.CHECK -> installed || currentGuide != null && currentGuide != GuideStep.CHECK ||
                MAIN_STEPS.any { markersOf(it).any { m -> m in doneMarkers } }
            GuideStep.START_SERVER -> serverRunning || firstChatDone
            GuideStep.FIRST_CHAT -> firstChatDone
            else -> installed || markersOf(step).all { it in doneMarkers }
        }
        val firstOpen = MAIN_STEPS.firstOrNull { !mainDone(it) }
        val main = MAIN_STEPS.map { step ->
            val status = when {
                mainDone(step) -> GuideStatus.DONE
                failed && step == (currentGuide ?: firstOpen) -> GuideStatus.ERROR
                step == currentGuide -> GuideStatus.CURRENT
                current == null && step == firstOpen && installed -> GuideStatus.CURRENT // starting the server / first chat
                else -> GuideStatus.WAITING
            }
            GuideItem(step, status)
        }
        val optional = OPTIONAL_STEPS.map { step ->
            val status = when {
                step in optionalDone -> GuideStatus.DONE
                step.key in skipped -> GuideStatus.SKIPPED
                else -> GuideStatus.OPTIONAL
            }
            GuideItem(step, status)
        }
        return main + optional
    }

    /** Optional steps still worth offering (not done, not put off). */
    fun remainingOptional(items: List<GuideItem>): List<GuideStep> =
        items.filter { it.step.optional && it.status == GuideStatus.OPTIONAL }.map { it.step }

    /** A returning user is never thrown back into the wizard; the guide lives in Settings for them. */
    fun shouldAutoShow(onboardingDone: Boolean): Boolean = !onboardingDone
}
