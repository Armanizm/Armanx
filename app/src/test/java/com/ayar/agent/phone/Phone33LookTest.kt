package com.ayar.agent.phone

import com.ayar.agent.data.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.3: manifest parts, permissions, the accessibility config, strings in both languages, icons, chip contrast, version. */
class Phone33LookTest {
    private fun f(path: String): File = listOf(File("src/main/$path"), File("app/src/main/$path"), File(path), File("app/$path")).first { it.exists() }

    @Test fun manifest_declares_services_receivers_and_permissions() {
        val m = f("AndroidManifest.xml").readText()
        for (c in listOf(".ui.PhoneAbilitiesActivity", ".phone.ReminderReceiver", ".phone.PhoneAskReceiver", ".phone.ScreenStopReceiver",
            ".phone.NotifListener", ".phone.ScreenControlService", "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.BIND_ACCESSIBILITY_SERVICE", "@xml/screen_control")) assertTrue(c, c in m)
        for (p in listOf("READ_CALENDAR", "WRITE_CALENDAR", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "WRITE_SETTINGS", "VIBRATE", "SET_ALARM", "READ_MEDIA_IMAGES"))
            assertTrue(p, p in m)
    }

    @Test fun never_asks_for_sending_permissions() {
        val m = f("AndroidManifest.xml").readText()
        // compose_sms / dial only open the system apps: no permission that could send or call silently
        for (p in listOf("SEND_SMS", "CALL_PHONE", "READ_SMS", "READ_CALL_LOG", "ACCESS_BACKGROUND_LOCATION", "SYSTEM_ALERT_WINDOW", "QUERY_ALL_PACKAGES", "android.permission.CAMERA\""))
            assertFalse(p, p in m)
    }

    @Test fun accessibility_config() {
        val x = f("res/xml/screen_control.xml").readText()
        assertTrue("canRetrieveWindowContent=\"true\"" in x); assertTrue("canPerformGestures=\"true\"" in x)
        assertTrue("@string/ph_screen_service_desc" in x)
    }

    @Test fun every_phone_string_has_both_languages_and_formats_match() {
        fun all(dir: String) = Regex("""<string name="(ph_\w*)">(.*?)</string>""").findAll(f("res/$dir/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        val fa = all("values"); val en = all("values-en")
        assertTrue(fa.size > 100)
        assertEquals(fa.keys, en.keys)
        val fmt = Regex("%\\d\\$[sd]")
        for ((k, v) in fa) assertEquals(k, fmt.findAll(v).map { it.value }.toSet(), fmt.findAll(en.getValue(k)).map { it.value }.toSet())
        val faText = f("res/values/strings.xml").readText()
        for (s in listOf("توانایی‌های گوشی", "اجازه دادن", "اجازه به مدل آنلاین", "کنترل صفحه", "حساس", "همیشه اجازه می‌خواهد")) assertTrue(s, s in faText)
    }

    @Test fun every_ability_icon_exists() {
        for (i in listOf("bell", "alarm_clock", "calendar", "contact", "message_square", "clipboard", "smartphone", "image", "map_pin", "volume_2", "scan_eye", "shield_alert"))
            assertTrue(i, f("res/drawable/ic_l_$i.xml").readText().contains("@color/icon"))
    }

    @Test fun reused_chip_colours_stay_readable() {
        for (dir in listOf("values", "values-night")) {
            val c = Regex("""<color name="(\w+)">#(\w+)</color>""").findAll(f("res/$dir/colors.xml").readText()).associate { m ->
                val hex = m.groupValues[2]; m.groupValues[1] to java.lang.Long.parseLong(if (hex.length == 6) "FF$hex" else hex, 16).toInt()
            }
            for (k in listOf("done", "approval", "paused", "failed", "running"))
                assertTrue("$dir $k", Look.contrast(c.getValue("goal_${k}_text") and 0xFFFFFF, c.getValue("goal_${k}_bg") and 0xFFFFFF) >= 4.5)
        }
    }

    @Test fun version_is_3_3() {
        val g = listOf(File("build.gradle"), File("app/build.gradle")).first { it.exists() }.readText()
        assertTrue((Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt()) >= 22) // 3.4: later releases count up
    }
}
