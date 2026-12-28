package com.ayar.agent.ui

import com.ayar.agent.runtime.InstallStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.10 setup guide: step order, status from real markers, skipped optional steps, returning users. */
class SetupGuideTest {
    private fun items(
        markers: Set<String> = emptySet(),
        current: InstallStep? = null,
        failed: Boolean = false,
        installed: Boolean = false,
        running: Boolean = false,
        firstChat: Boolean = false,
        optionalDone: Set<GuideStep> = emptySet(),
        skipped: Set<String> = emptySet(),
    ) = SetupGuide.checklist(markers, current, failed, installed, running, firstChat, optionalDone, skipped)

    private fun status(items: List<GuideItem>, step: GuideStep) = items.first { it.step == step }.status

    @Test fun orderIsMainThenOptional() {
        assertEquals(
            listOf(
                GuideStep.CHECK, GuideStep.DOWNLOAD_LINUX, GuideStep.EXTRACT_LINUX, GuideStep.BASE_PACKAGES,
                GuideStep.OPENCODE, GuideStep.START_SERVER, GuideStep.FIRST_CHAT,
                GuideStep.MODEL_KEY, GuideStep.NOTIFICATIONS, GuideStep.SHARED_FOLDER, GuideStep.BATTERY,
                GuideStep.OFFLINE_MODEL, GuideStep.TOOLKIT, GuideStep.APK_TOOLS,
            ),
            items().map { it.step },
        )
    }

    @Test fun freshPhoneWaitsOnEverything() {
        val items = items()
        assertTrue(items.filter { !it.step.optional }.all { it.status == GuideStatus.WAITING })
        assertTrue(items.filter { it.step.optional }.all { it.status == GuideStatus.OPTIONAL })
        assertEquals(SetupGuide.OPTIONAL_STEPS, SetupGuide.remainingOptional(items))
    }

    @Test fun markersTickFinishedStepsAndCurrentRuns() {
        val items = items(
            markers = setOf("rootfs-download", "rootfs-extract", "configure"),
            current = InstallStep.APT_BASICS,
        )
        assertEquals(GuideStatus.DONE, status(items, GuideStep.CHECK))
        assertEquals(GuideStatus.DONE, status(items, GuideStep.DOWNLOAD_LINUX))
        assertEquals(GuideStatus.DONE, status(items, GuideStep.EXTRACT_LINUX))
        assertEquals(GuideStatus.CURRENT, status(items, GuideStep.BASE_PACKAGES))
        assertEquals(GuideStatus.WAITING, status(items, GuideStep.OPENCODE))
        assertEquals(GuideStatus.WAITING, status(items, GuideStep.START_SERVER))
    }

    @Test fun extractNeedsBothMarkers() {
        val items = items(markers = setOf("rootfs-download", "rootfs-extract"), current = InstallStep.CONFIGURE)
        assertEquals(GuideStatus.CURRENT, status(items, GuideStep.EXTRACT_LINUX))
    }

    @Test fun failureMarksTheRunningStep() {
        val items = items(markers = setOf("rootfs-download"), failed = true)
        assertEquals(GuideStatus.DONE, status(items, GuideStep.DOWNLOAD_LINUX))
        assertEquals(GuideStatus.ERROR, status(items, GuideStep.EXTRACT_LINUX))
        assertEquals(GuideStatus.WAITING, status(items, GuideStep.BASE_PACKAGES))
    }

    @Test fun installedTicksInstallAndServerAndChatFollow() {
        val starting = items(installed = true)
        assertTrue(starting.filter { !it.step.optional && it.step != GuideStep.START_SERVER && it.step != GuideStep.FIRST_CHAT }
            .all { it.status == GuideStatus.DONE })
        assertEquals(GuideStatus.CURRENT, status(starting, GuideStep.START_SERVER))
        val ready = items(installed = true, running = true, firstChat = true)
        assertTrue(ready.filter { !it.step.optional }.all { it.status == GuideStatus.DONE })
    }

    @Test fun skippedOptionalStaysSkippedUntilDone() {
        val skipped = items(installed = true, running = true, firstChat = true, skipped = setOf("battery", "toolkit"))
        assertEquals(GuideStatus.SKIPPED, status(skipped, GuideStep.BATTERY))
        assertEquals(GuideStatus.SKIPPED, status(skipped, GuideStep.TOOLKIT))
        assertFalse(GuideStep.BATTERY in SetupGuide.remainingOptional(skipped))
        // done on the phone wins over an old skip, so returning from Settings ticks it
        val done = items(installed = true, running = true, firstChat = true,
            optionalDone = setOf(GuideStep.BATTERY), skipped = setOf("battery"))
        assertEquals(GuideStatus.DONE, status(done, GuideStep.BATTERY))
    }

    @Test fun returningUserIsNotThrownBackIntoTheGuide() {
        assertTrue(SetupGuide.shouldAutoShow(onboardingDone = false))
        assertFalse(SetupGuide.shouldAutoShow(onboardingDone = true))
    }

    @Test fun installerStepsMapToGuideCards() {
        assertEquals(GuideStep.EXTRACT_LINUX, SetupGuide.guideStepOf(InstallStep.CONFIGURE))
        assertEquals(GuideStep.OPENCODE, SetupGuide.guideStepOf(InstallStep.VERIFY))
        assertEquals(GuideStep.BASE_PACKAGES, SetupGuide.guideStepOf(InstallStep.APT_BASICS))
    }
}
