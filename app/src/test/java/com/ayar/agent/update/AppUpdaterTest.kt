package com.ayar.agent.update

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 3.8: version.json parsing for the GitHub updater. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = com.ayar.agent.screens.ScreensApp::class)
class AppUpdaterTest {
    private val json = """{"versionCode":30,"versionName":"3.8","apk":"https://example.org/a.apk","sha256":"ABCD","notes_fa":"تازه","notes_en":"new"}"""

    @Test fun parsesFields() {
        val i = AppUpdater.parse(json, fa = false)
        assertEquals(30L, i.code); assertEquals("3.8", i.name); assertEquals("https://example.org/a.apk", i.apk)
        assertEquals("abcd", i.sha256); assertEquals("new", i.notes)
    }

    @Test fun picksPersianNotes() = assertEquals("تازه", AppUpdater.parse(json, fa = true).notes)

    @Test fun acceptsOnlyKnownGitHubDownloadHosts() {
        assertEquals(true, AppUpdater.urlAllowed("https://github.com/Armanizm/Nova_AI/releases/download/v5.34/Armanx-5.34.apk"))
        assertEquals(true, AppUpdater.urlAllowed("https://release-assets.githubusercontent.com/download/asset"))
        assertEquals(true, AppUpdater.urlAllowed("https://github-releases.githubusercontent.com/download/asset"))
        assertEquals(false, AppUpdater.urlAllowed("http://github.com/Armanizm/Nova_AI/a.apk"))
        assertEquals(false, AppUpdater.urlAllowed("https://evil.example/Armanx.apk"))
    }

    @Test fun fallsBackToPlainNotes() =
        assertEquals("x", AppUpdater.parse("""{"versionCode":1,"apk":"u","notes":"x"}""", fa = true).notes)

    @Test fun prefersLatestReleaseMetadata() {
        val calls = mutableListOf<String>()
        val info = AppUpdater.loadInfo(false) { url ->
            calls += url
            """{"versionCode":81,"versionName":"5.34","apk":"https://github.com/Armanizm/Nova_AI/releases/download/v5.34/Armanx-5.34.apk","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","notes_en":"release"}"""
        }
        assertEquals(81L, info.code)
        assertEquals(listOf(AppUpdater.RELEASE_VERSION_URL), calls)
    }

    @Test fun fallsBackToRawMainWhenReleaseMetadataIsUnavailable() {
        val calls = mutableListOf<String>()
        val info = AppUpdater.loadInfo(true) { url ->
            calls += url
            if (url == AppUpdater.RELEASE_VERSION_URL) error("release asset unavailable")
            """{"versionCode":80,"versionName":"5.33","apk":"https://github.com/Armanizm/Nova_AI/releases/download/v5.33/Armanx-5.33.apk","sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","notes_fa":"نسخهٔ پایدار"}"""
        }
        assertEquals(80L, info.code)
        assertEquals("نسخهٔ پایدار", info.notes)
        assertEquals(listOf(AppUpdater.RELEASE_VERSION_URL, AppUpdater.VERSION_URL), calls)
    }

    @Test fun fallsBackWhenReleaseMetadataFailsValidation() {
        val calls = mutableListOf<String>()
        val info = AppUpdater.loadInfo(false) { url ->
            calls += url
            if (url == AppUpdater.RELEASE_VERSION_URL) {
                """{"versionCode":81,"versionName":"5.34","apk":"https://evil.example/Armanx.apk","sha256":"bad"}"""
            } else {
                """{"versionCode":80,"versionName":"5.33","apk":"https://github.com/Armanizm/Nova_AI/releases/download/v5.33/Armanx-5.33.apk","sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}"""
            }
        }
        assertEquals(80L, info.code)
        assertEquals(listOf(AppUpdater.RELEASE_VERSION_URL, AppUpdater.VERSION_URL), calls)
    }
}
