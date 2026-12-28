package com.ayar.agent.goals

import com.ayar.agent.data.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.2: the status chips are readable in both themes; strings, components and version are in place. */
class Goals32LookTest {
    private fun f(path: String): File = listOf(File("src/main/$path"), File("app/src/main/$path"), File(path), File("app/$path")).first { it.exists() }
    private fun palette(dir: String): Map<String, Int> =
        Regex("""<color name="(\w+)">#(\w+)</color>""").findAll(f("res/$dir/colors.xml").readText()).associate { m ->
            val hex = m.groupValues[2]
            m.groupValues[1] to java.lang.Long.parseLong(if (hex.length == 6) "FF$hex" else hex, 16).toInt()
        }

    private fun chips(dir: String) {
        val c = palette(dir)
        for (k in listOf("pending", "running", "approval", "paused", "done", "failed")) {
            val bg = c.getValue("goal_${k}_bg") and 0xFFFFFF; val fg = c.getValue("goal_${k}_text") and 0xFFFFFF
            val r = Look.contrast(fg, bg)
            assertTrue("$dir: goal_$k chip = $r", r >= 4.5)
        }
        // the approval card puts normal text on the amber background too
        assertTrue("$dir: text on approval card", Look.contrast(c.getValue("text") and 0xFFFFFF, c.getValue("goal_approval_bg") and 0xFFFFFF) >= 4.5)
    }

    @Test fun chips_light() = chips("values")
    @Test fun chips_dark() = chips("values-night")

    @Test fun every_goal_string_has_both_languages() {
        fun names(dir: String) = Regex("""<string name="(goal\w*)"""").findAll(f("res/$dir/strings.xml").readText()).map { it.groupValues[1] }.toSet()
        val fa = names("values"); val en = names("values-en")
        assertTrue(fa.size > 100)
        assertEquals(fa, en)
        val faText = f("res/values/strings.xml").readText()
        for (s in listOf("در انتظار", "در حال اجرا", "منتظر اجازه", "متوقف", "انجام شد", "ناموفق", "اهداف", "نتایج",
            "هر شب پوشهٔ Download رو مرتب کن و گزارش بده", "هر صبح خلاصهٔ فایل‌های جدید رو توی حافظه ذخیره کن")) assertTrue(s, s in faText)
    }

    @Test fun manifest_and_version() {
        val m = f("AndroidManifest.xml").readText()
        for (c in listOf(".ui.GoalsActivity", ".ui.GoalEditActivity", ".ui.GoalResultsActivity", ".goals.GoalAlarmReceiver", ".goals.GoalActionReceiver",
            "android.intent.action.BOOT_COMPLETED")) assertTrue(c, c in m)
        val g = listOf(File("build.gradle"), File("app/build.gradle")).first { it.exists() }.readText()
        assertTrue((Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt()) >= 21) // 3.3: later releases count up
        // 4.9: versions live in the Gradle version catalog
        val catalog = listOf(File("gradle/libs.versions.toml"), File("app/gradle/libs.versions.toml")).first { it.exists() }.readText()
        assertTrue("androidx.work:work-runtime-ktx" in catalog && "libs.androidx.work.runtime.ktx" in g)
    }

    @Test fun new_line_icons_exist() {
        for (i in listOf("target", "play", "pause", "clock", "inbox", "circle_check", "file_text", "external_link", "battery_charging"))
            assertTrue(i, f("res/drawable/ic_l_$i.xml").readText().contains("@color/icon"))
    }
}
