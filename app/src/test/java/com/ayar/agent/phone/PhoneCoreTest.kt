package com.ayar.agent.phone

import com.ayar.agent.agent.AgentPrompt
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolEnv
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** 3.3 «توانایی‌های گوشی»: catalog, argument validation, gating, approvals, exclusions, redaction, prompt, bridge. */
class PhoneCoreTest {
    private val now = LocalDateTime.of(2026, 12, 23, 23, 10)
    private fun call(name: String, json: String = "{}") = ToolCall("c1", name, JSONObject(json))
    private fun ok(name: String, json: String = "{}") = assertNull("$name $json", PhoneArgs.validate(call(name, json), now))
    private fun bad(name: String, json: String, contains: String = "") {
        val e = PhoneArgs.validate(call(name, json), now)
        assertNotNull("$name $json should fail", e)
        assertTrue(e!!, e.startsWith("Error: $name:"))
        if (contains.isNotEmpty()) assertTrue(e, e.contains(contains))
    }
    private val ALL_PERMS = PhonePerm.entries.toSet()
    private fun choices(vararg a: Ability, apps: Set<String> = setOf("com.whatsapp"), online: Boolean = false) =
        PhoneChoices(a.toSet(), apps, online)

    @After fun reset() { PersonalRedactor.enabled = true; PersonalRedactor.forgetAll() }

    // ---------------------------------------------------------------- catalog

    @Test fun catalog_unique_names_and_no_clash_with_agent_tools() {
        assertEquals(PhoneTools.ALL.size, PhoneTools.NAMES.size)
        assertTrue(AgentTools.ALL.none { PhoneTools.isPhone(it.name) })
        assertEquals(32, PhoneTools.ALL.size)
    }

    @Test fun every_ability_has_tools_and_tool_perms_are_within_its_ability_or_write_settings() {
        for (a in Ability.entries) {
            assertTrue(a.key, PhoneTools.of(a).isNotEmpty())
            for (t in PhoneTools.of(a)) assertTrue(t.name, (t.perms - a.perms.toSet() - PhonePerm.WRITE_SETTINGS).isEmpty())
        }
    }

    @Test fun every_tool_validates_and_has_json_schema() {
        for (t in PhoneTools.ALL) {
            val j = t.spec.json().getJSONObject("function")
            assertEquals(t.name, j.getString("name"))
            assertTrue(j.getJSONObject("parameters").has("properties"))
        }
    }

    @Test fun ability_keys_round_trip() { for (a in Ability.entries) assertEquals(a, Ability.from(a.key)); assertNull(Ability.from("nope")) }

    @Test fun agent_tools_spec_finds_phone_tools() {
        assertEquals(PhoneTools.SMS, AgentTools.spec(PhoneTools.SMS)!!.name)
        assertTrue(AgentTools.spec(PhoneTools.DEVICE_STATUS)!!.readOnly)
    }

    // ---------------------------------------------------------------- validation

    @Test fun notify_args() { ok(PhoneTools.NOTIFY, """{"title":"t","text":"x"}"""); bad(PhoneTools.NOTIFY, """{"title":"t"}""", "'text'"); bad(PhoneTools.NOTIFY, """{"text":"x"}""", "'title'") }
    @Test fun notify_too_long() = bad(PhoneTools.NOTIFY, JSONObject().put("title", "x".repeat(121)).put("text", "y").toString(), "too long")
    @Test fun read_notifications_args() {
        ok(PhoneTools.READ_NOTIFS); ok(PhoneTools.READ_NOTIFS, """{"app":"com.whatsapp","limit":5}""")
        bad(PhoneTools.READ_NOTIFS, """{"limit":0}""", "1-50"); bad(PhoneTools.READ_NOTIFS, """{"app":"whatsapp"}""", "package")
    }
    @Test fun alarm_args() {
        ok(PhoneTools.SET_ALARM, """{"hour":7,"minute":30}"""); ok(PhoneTools.SET_ALARM, """{"hour":"۷","minute":"05","days":"sat,sun"}""")
        bad(PhoneTools.SET_ALARM, """{"hour":24,"minute":0}""", "0-23"); bad(PhoneTools.SET_ALARM, """{"hour":7}""", "'minute'")
        bad(PhoneTools.SET_ALARM, """{"hour":7,"minute":61}"""); bad(PhoneTools.SET_ALARM, """{"hour":7,"minute":0,"days":"someday"}""", "days")
        bad(PhoneTools.SET_ALARM, """{"hour":"seven","minute":0}""", "number")
    }
    @Test fun alarm_days_parse_english_and_persian() {
        assertEquals(listOf(7, 1, 2), PhoneArgs.days("sat, Sunday ,mon"))
        assertEquals(listOf(7, 6), PhoneArgs.days("شنبه، جمعه"))
        assertEquals(emptyList<Int>(), PhoneArgs.days(""))
        assertNull(PhoneArgs.days("mon,xyz"))
        assertEquals(listOf(2), PhoneArgs.days("mon,monday"))
    }
    @Test fun timer_args() { ok(PhoneTools.SET_TIMER, """{"seconds":90}"""); bad(PhoneTools.SET_TIMER, """{"seconds":0}"""); bad(PhoneTools.SET_TIMER, "{}", "'seconds'") }
    @Test fun reminder_needs_exactly_one_time() {
        ok(PhoneTools.SET_REMINDER, """{"text":"call mom","in_minutes":30}""")
        ok(PhoneTools.SET_REMINDER, """{"text":"x","at":"2026-12-24 08:30"}""")
        bad(PhoneTools.SET_REMINDER, """{"text":"x"}""", "exactly one")
        bad(PhoneTools.SET_REMINDER, """{"text":"x","at":"2026-12-24 08:30","in_minutes":5}""", "exactly one")
        bad(PhoneTools.SET_REMINDER, """{"at":"2026-12-24 08:30"}""", "'text'")
    }
    @Test fun reminder_past_and_far_future_and_bad_format() {
        bad(PhoneTools.SET_REMINDER, """{"text":"x","at":"2026-12-23 22:00"}""", "past")
        bad(PhoneTools.SET_REMINDER, """{"text":"x","at":"2028-01-01 10:00"}""", "year")
        bad(PhoneTools.SET_REMINDER, """{"text":"x","at":"tomorrow 8"}""", "2026-01-31")
        bad(PhoneTools.SET_REMINDER, """{"text":"x","at":"2026-12-24"}""", "2026-01-31")
        bad(PhoneTools.SET_REMINDER, """{"text":"x","in_minutes":0}""", "1-525600")
    }
    @Test fun reminder_time_computed() {
        val (t, e) = PhoneArgs.reminderTime(call(PhoneTools.SET_REMINDER, """{"text":"x","in_minutes":"۹۰"}"""), now)
        assertNull(e); assertEquals(now.plusMinutes(90), t)
        assertEquals(LocalDateTime.of(2026, 12, 24, 8, 30), PhoneArgs.reminderTime(call(PhoneTools.SET_REMINDER, """{"text":"x","at":"2026-12-24T08:30"}"""), now).first)
    }
    @Test fun cancel_reminder_args() { ok(PhoneTools.CANCEL_REMINDER, """{"id":"r1"}"""); bad(PhoneTools.CANCEL_REMINDER, "{}") }
    @Test fun calendar_events_args_and_default_range() {
        ok(PhoneTools.CAL_EVENTS); ok(PhoneTools.CAL_EVENTS, """{"from":"2026-12-24","to":"2026-12-31","query":"meet"}""")
        bad(PhoneTools.CAL_EVENTS, """{"from":"2026-12-31","to":"2026-12-24"}""", "after")
        bad(PhoneTools.CAL_EVENTS, """{"from":"2026-01-01","to":"2027-06-01"}""", "too long")
        bad(PhoneTools.CAL_EVENTS, """{"from":"yesterday"}""")
        val (f, t) = PhoneArgs.eventsRange(call(PhoneTools.CAL_EVENTS), now)
        assertEquals(LocalDateTime.of(2026, 12, 23, 0, 0), f); assertEquals(LocalDateTime.of(2026, 12, 30, 0, 0), t)
        val (_, t2) = PhoneArgs.eventsRange(call(PhoneTools.CAL_EVENTS, """{"from":"2026-12-24","to":"2026-12-24"}"""), now)
        assertEquals(LocalDateTime.of(2026, 12, 25, 0, 0), t2) // a date-only "to" includes that day
    }
    @Test fun calendar_add_args() {
        ok(PhoneTools.CAL_ADD, """{"title":"Dentist","start":"2026-12-28 10:00","end":"2026-12-28 11:00"}""")
        ok(PhoneTools.CAL_ADD, """{"title":"Trip","start":"2026-12-28","all_day":true}""")
        bad(PhoneTools.CAL_ADD, """{"title":"X","start":"2026-12-28"}""", "start") // date only needs all_day
        bad(PhoneTools.CAL_ADD, """{"start":"2026-12-28 10:00"}""", "'title'")
        bad(PhoneTools.CAL_ADD, """{"title":"X","start":"2026-12-28 10:00","end":"2026-12-28 09:00"}""", "after")
        bad(PhoneTools.CAL_ADD, """{"title":"X","start":"2026-12-01 10:00","end":"2027-02-01 09:00"}""", "31 days")
        bad(PhoneTools.CAL_ADD, """{"title":"X","start":"2026-12-28 10:00","calendar_id":0}""")
    }
    @Test fun calendar_edit_args() {
        ok(PhoneTools.CAL_EDIT, """{"event_id":12,"title":"New"}""")
        bad(PhoneTools.CAL_EDIT, """{"event_id":12}""", "at least one")
        bad(PhoneTools.CAL_EDIT, """{"title":"x"}""", "'event_id'")
        bad(PhoneTools.CAL_EDIT, """{"event_id":12,"start":"2026-12-28"}""")
    }
    @Test fun contact_args() { ok(PhoneTools.FIND_CONTACT, """{"name":"Ali"}"""); bad(PhoneTools.FIND_CONTACT, "{}"); bad(PhoneTools.FIND_CONTACT, """{"name":"a","limit":50}""") }
    @Test fun sms_args() {
        ok(PhoneTools.SMS, """{"to":"+98 912 345 6789","text":"سلام"}""")
        ok(PhoneTools.SMS, """{"to":"۰۹۱۲۳۴۵۶۷۸۹","text":"hi"}""")
        bad(PhoneTools.SMS, """{"to":"Ali","text":"hi"}""", "phone number")
        bad(PhoneTools.SMS, """{"to":"*123#","text":"hi"}""", "no * or #")
        bad(PhoneTools.SMS, """{"to":"09123456789"}""", "'text'")
    }
    @Test fun dial_args() { ok(PhoneTools.DIAL, """{"number":"(021) 8888-7777"}"""); bad(PhoneTools.DIAL, """{"number":"*#06#"}"""); bad(PhoneTools.DIAL, "{}") }
    @Test fun phone_number_cleaning() {
        assertEquals("+989123456789", PhoneNumbers.clean("+98 912-345-6789"))
        assertEquals("09123456789", PhoneNumbers.clean("۰۹۱۲ ۳۴۵ ۶۷۸۹"))
        assertNull(PhoneNumbers.clean("12")); assertNull(PhoneNumbers.clean("1234567890123456")); assertNull(PhoneNumbers.clean("call me"))
    }
    @Test fun clipboard_share_url_app_settings_args() {
        ok(PhoneTools.CLIP_WRITE, """{"text":"x"}"""); bad(PhoneTools.CLIP_WRITE, "{}")
        ok(PhoneTools.SHARE, """{"text":"x"}"""); ok(PhoneTools.SHARE, """{"path":"/sdcard/Download/a.pdf"}"""); bad(PhoneTools.SHARE, "{}", "'text' or 'path'")
        ok(PhoneTools.OPEN_URL, """{"url":"https://example.com/a?b=1"}"""); bad(PhoneTools.OPEN_URL, """{"url":"javascript:alert(1)"}"""); bad(PhoneTools.OPEN_URL, """{"url":"file:///sdcard/x"}""")
        ok(PhoneTools.OPEN_APP, """{"package":"com.android.chrome"}"""); ok(PhoneTools.OPEN_APP, """{"name":"Chrome"}""")
        bad(PhoneTools.OPEN_APP, "{}"); bad(PhoneTools.OPEN_APP, """{"package":"chrome"}""")
        ok(PhoneTools.OPEN_SETTINGS, """{"page":"wifi"}"""); bad(PhoneTools.OPEN_SETTINGS, """{"page":"secret"}""")
        bad(PhoneTools.OPEN_SETTINGS, """{"page":"app_details"}""", "'package'"); ok(PhoneTools.OPEN_SETTINGS, """{"page":"app_details","package":"com.whatsapp"}""")
    }
    @Test fun settings_pages_map_to_android_actions() {
        assertEquals("android.settings.WIFI_SETTINGS", SettingsPages.ACTIONS["wifi"])
        assertTrue(SettingsPages.KEYS.containsAll(listOf("bluetooth", "battery", "location", "accessibility", "dnd")))
        assertTrue(SettingsPages.ACTIONS.values.all { it.startsWith("android.") })
    }
    @Test fun device_args() {
        ok(PhoneTools.DEVICE_STATUS)
        ok(PhoneTools.SET_VOLUME, """{"stream":"media","level":40}"""); bad(PhoneTools.SET_VOLUME, """{"stream":"bass","level":40}"""); bad(PhoneTools.SET_VOLUME, """{"stream":"ring","level":140}""")
        ok(PhoneTools.SET_BRIGHTNESS, """{"level":30}"""); ok(PhoneTools.SET_BRIGHTNESS, """{"auto":true}"""); bad(PhoneTools.SET_BRIGHTNESS, "{}", "auto")
        ok(PhoneTools.FLASHLIGHT, """{"on":true}"""); ok(PhoneTools.FLASHLIGHT, """{"on":"false"}"""); bad(PhoneTools.FLASHLIGHT, "{}"); bad(PhoneTools.FLASHLIGHT, """{"on":"maybe"}""")
    }
    @Test fun media_args() {
        ok(PhoneTools.MEDIA_SEARCH); ok(PhoneTools.MEDIA_SEARCH, """{"kind":"image","name":"IMG","after":"2026-12-01","min_size_kb":500,"limit":10}""")
        bad(PhoneTools.MEDIA_SEARCH, """{"kind":"pdf"}"""); bad(PhoneTools.MEDIA_SEARCH, """{"after":"last week"}"""); bad(PhoneTools.MEDIA_SEARCH, """{"limit":500}""")
        ok(PhoneTools.TAKE_PHOTO)
        ok(PhoneTools.MEDIA_CONTROL, """{"action":"play_pause"}"""); bad(PhoneTools.MEDIA_CONTROL, """{"action":"louder"}"""); bad(PhoneTools.MEDIA_CONTROL, "{}")
    }
    @Test fun speak_vibrate_location_args() {
        ok(PhoneTools.SPEAK, """{"text":"سلام"}"""); bad(PhoneTools.SPEAK, """{"text":"x","lang":"de"}"""); bad(PhoneTools.SPEAK, "{}")
        ok(PhoneTools.VIBRATE); ok(PhoneTools.VIBRATE, """{"ms":500}"""); bad(PhoneTools.VIBRATE, """{"ms":9000}""")
        ok(PhoneTools.LOCATION); ok(PhoneTools.LOCATION, """{"precise":true}""")
    }
    @Test fun screen_act_args() {
        ok(PhoneTools.SCREEN_ACT, """{"action":"tap","node":3}"""); ok(PhoneTools.SCREEN_ACT, """{"action":"tap","target":"Send"}""")
        ok(PhoneTools.SCREEN_ACT, """{"action":"tap","x":100,"y":300}"""); ok(PhoneTools.SCREEN_ACT, """{"action":"back"}""")
        bad(PhoneTools.SCREEN_ACT, """{"action":"tap"}""", "'node'"); bad(PhoneTools.SCREEN_ACT, """{"action":"tap","x":100}""")
        ok(PhoneTools.SCREEN_ACT, """{"action":"scroll","direction":"down"}"""); bad(PhoneTools.SCREEN_ACT, """{"action":"scroll"}""")
        ok(PhoneTools.SCREEN_ACT, """{"action":"type","text":"hello"}"""); bad(PhoneTools.SCREEN_ACT, """{"action":"type"}""")
        bad(PhoneTools.SCREEN_ACT, """{"action":"swipe_all"}"""); ok(PhoneTools.SCREEN_READ, """{"max_nodes":50}"""); bad(PhoneTools.SCREEN_READ, """{"max_nodes":0}""")
    }
    @Test fun unknown_tool_is_an_error() { assertNotNull(PhoneArgs.validate(call("format_phone"), now)) }

    @Test fun time_parsing() {
        assertEquals(LocalDateTime.of(2026, 1, 31, 14, 30), PhoneTime.parse("2026-01-31 14:30"))
        assertEquals(LocalDateTime.of(2026, 1, 31, 14, 30), PhoneTime.parse("۲۰۲۶/۰۱/۳۱ ۱۴:۳۰"))
        assertEquals(LocalDateTime.of(2026, 1, 31, 0, 0), PhoneTime.parse("2026-01-31"))
        assertNull(PhoneTime.parse("2026-01-31", dateOnlyOk = false)); assertNull(PhoneTime.parse("31.01.2026")); assertNull(PhoneTime.parse(""))
    }

    @Test fun package_and_url_rules() {
        assertTrue(PhoneArgs.validPackage("com.whatsapp")); assertFalse(PhoneArgs.validPackage("whatsapp")); assertFalse(PhoneArgs.validPackage("com..x"))
        assertTrue(PhoneArgs.validUrl("http://a.b/c")); assertFalse(PhoneArgs.validUrl("intent://x")); assertFalse(PhoneArgs.validUrl("https://a b"))
    }

    // ---------------------------------------------------------------- gating

    @Test fun nothing_exposed_by_default() {
        assertTrue(PhoneGate.exposed(PhoneChoices(), ALL_PERMS).isEmpty())
        assertTrue(AgentTools.available(ToolEnv()).none { PhoneTools.isPhone(it.name) })
    }

    @Test fun enabled_ability_with_permission_exposes_its_tools_only() {
        val t = PhoneGate.exposed(choices(Ability.DEVICE), ALL_PERMS).map { it.name }
        assertEquals(PhoneTools.of(Ability.DEVICE).map { it.name }, t)
    }

    @Test fun missing_permission_hides_the_tool() {
        val c = choices(Ability.CALENDAR)
        assertTrue(PhoneGate.exposed(c, emptySet()).isEmpty())
        val readOnly = PhoneGate.exposed(c, setOf(PhonePerm.READ_CALENDAR)).map { it.name }
        assertEquals(listOf(PhoneTools.CAL_LIST, PhoneTools.CAL_EVENTS), readOnly) // write needs WRITE_CALENDAR too
        assertEquals(PhoneGate.Status.NEEDS_PERMISSION, PhoneGate.status(Ability.CALENDAR, c, setOf(PhonePerm.READ_CALENDAR)))
        assertEquals(PhoneGate.Status.READY, PhoneGate.status(Ability.CALENDAR, c, ALL_PERMS))
        assertEquals(PhoneGate.Status.OFF, PhoneGate.status(Ability.CONTACTS, c, ALL_PERMS))
    }

    @Test fun brightness_needs_write_settings_rest_of_device_needs_nothing() {
        val t = PhoneGate.exposed(choices(Ability.DEVICE), emptySet()).map { it.name }
        assertFalse(PhoneTools.SET_BRIGHTNESS in t); assertTrue(PhoneTools.DEVICE_STATUS in t); assertTrue(PhoneTools.FLASHLIGHT in t)
        assertTrue(PhoneTools.SET_BRIGHTNESS in PhoneGate.exposed(choices(Ability.DEVICE), setOf(PhonePerm.WRITE_SETTINGS)).map { it.name })
    }

    @Test fun notification_reading_needs_listener_and_chosen_apps() {
        assertTrue(PhoneGate.exposed(choices(Ability.NOTIF_READ), emptySet()).isEmpty())
        assertTrue(PhoneGate.exposed(choices(Ability.NOTIF_READ, apps = emptySet()), ALL_PERMS).isEmpty())
        assertEquals(listOf(PhoneTools.READ_NOTIFS), PhoneGate.exposed(choices(Ability.NOTIF_READ), setOf(PhonePerm.NOTIFICATION_LISTENER)).map { it.name })
    }

    @Test fun screen_control_needs_the_accessibility_service() {
        assertTrue(PhoneGate.exposed(choices(Ability.SCREEN), ALL_PERMS - PhonePerm.ACCESSIBILITY).isEmpty())
        assertEquals(2, PhoneGate.exposed(choices(Ability.SCREEN), ALL_PERMS).size)
    }

    @Test fun online_models_get_nothing_without_the_switch() {
        val c = choices(*Ability.entries.toTypedArray())
        assertTrue(PhoneGate.exposed(c, ALL_PERMS, online = true).isEmpty())
        assertEquals(PhoneTools.ALL.size, PhoneGate.exposed(c, ALL_PERMS, online = false).size)
        assertEquals(PhoneTools.ALL.size, PhoneGate.exposed(c.copy(allowOnline = true), ALL_PERMS, online = true).size)
        assertEquals("online models are not allowed", PhoneGate.blocker(PhoneTools.get(PhoneTools.NOTIFY)!!, c, ALL_PERMS, online = true))
    }

    @Test fun available_tools_add_only_the_exposed_phone_specs() {
        val phone = PhoneGate.exposedSpecs(choices(Ability.ALARMS), ALL_PERMS)
        val av = AgentTools.available(ToolEnv(phone = phone)).map { it.name }
        assertTrue(av.containsAll(listOf(PhoneTools.SET_ALARM, PhoneTools.SET_REMINDER))); assertFalse(PhoneTools.SMS in av)
        assertTrue(AgentTools.RUN_SHELL in av)
    }

    // ---------------------------------------------------------------- approvals

    private fun needs(level: ApprovalLevel, name: String, json: String = "{}"): Boolean {
        val c = call(name, json)
        return Approval.needsApproval(level, Approval.classify(c, { true }, { false }), AgentTools.spec(name)!!.readOnly)
    }

    @Test fun sms_dial_and_screen_always_ask_even_in_auto() {
        for (n in listOf(PhoneTools.SMS, PhoneTools.DIAL, PhoneTools.SCREEN_ACT, PhoneTools.SCREEN_READ))
            for (lv in ApprovalLevel.entries) assertTrue("$n $lv", needs(lv, n))
    }

    @Test fun sensitive_tools_ask_in_sensitive_mode() {
        for (n in listOf(PhoneTools.CAL_ADD, PhoneTools.CAL_EDIT, PhoneTools.READ_NOTIFS, PhoneTools.CLIP_READ, PhoneTools.LOCATION)) {
            assertTrue(n, needs(ApprovalLevel.SENSITIVE, n)); assertTrue(n, needs(ApprovalLevel.ALWAYS, n)); assertFalse(n, needs(ApprovalLevel.AUTO, n))
        }
    }

    @Test fun alarm_creation_asks_only_in_always_ask() {
        for (n in listOf(PhoneTools.SET_ALARM, PhoneTools.SET_TIMER, PhoneTools.SET_REMINDER)) {
            assertTrue(n, needs(ApprovalLevel.ALWAYS, n)); assertFalse(n, needs(ApprovalLevel.SENSITIVE, n)); assertFalse(n, needs(ApprovalLevel.AUTO, n))
        }
    }

    @Test fun read_only_non_sensitive_tools_never_ask() {
        for (n in listOf(PhoneTools.DEVICE_STATUS, PhoneTools.CAL_EVENTS, PhoneTools.FIND_CONTACT, PhoneTools.MEDIA_SEARCH, PhoneTools.LIST_REMINDERS))
            for (lv in ApprovalLevel.entries) assertFalse("$n $lv", needs(lv, n))
    }

    @Test fun calendar_write_is_marked_sensitive_read_is_not() {
        assertTrue(PhoneApproval.classify(call(PhoneTools.CAL_ADD)).sensitive); assertFalse(PhoneApproval.classify(call(PhoneTools.CAL_EVENTS)).sensitive)
        assertTrue(PhoneApproval.classify(call(PhoneTools.SMS)).always); assertEquals("opens Messages with a text to send", PhoneApproval.classify(call(PhoneTools.SMS)).reason)
    }

    @Test fun older_tools_keep_their_3_0_classification() {
        val r = Approval.classify(ToolCall("x", "delete_path", JSONObject().put("path", "a")), { true }, { true })
        assertTrue(r.sensitive); assertFalse(r.always)
        assertFalse(Approval.needsApproval(ApprovalLevel.AUTO, r, false))
    }

    // ---------------------------------------------------------------- exclusion list

    @Test fun builtin_exclusions() {
        for (p in listOf("com.ayar.agent", "com.x8bit.bitwarden", "com.google.android.apps.authenticator2", "com.android.permissioncontroller", "com.samanpr.blu"))
            assertNotNull(p, ScreenGuard.blocked(p))
    }

    @Test fun keyword_exclusions_by_package_and_persian_label() {
        assertNotNull(ScreenGuard.blocked("ir.mellatbank.mobile"))
        assertNotNull(ScreenGuard.blocked("com.example.mywallet"))
        assertNotNull(ScreenGuard.blocked("com.example.app", "همراه بانک ملت"))
        assertNotNull(ScreenGuard.blocked("com.example.app", "My Password Vault"))
        assertNotNull(ScreenGuard.blocked("ir.shaparak.app"))
    }

    @Test fun ordinary_apps_allowed_and_user_exclusions_respected() {
        assertNull(ScreenGuard.blocked("com.android.chrome", "Chrome"))
        assertNull(ScreenGuard.blocked("org.telegram.messenger", "Telegram"))
        assertNotNull(ScreenGuard.blocked("org.telegram.messenger", "Telegram", setOf("org.telegram.messenger")))
        assertNotNull(ScreenGuard.blocked(null)); assertNotNull(ScreenGuard.blocked(""))
    }

    // ---------------------------------------------------------------- screen tree

    private val nodes = listOf(
        ScreenNode(0, 0, "android.widget.FrameLayout", null, null, null),
        ScreenNode(1, 1, "android.widget.TextView", "Inbox", null, null),
        ScreenNode(2, 1, "android.widget.EditText", "hunter2", null, null, editable = true, password = true, left = 0, top = 100, right = 200, bottom = 140),
        ScreenNode(3, 1, "android.widget.Button", "Send message", null, null, clickable = true, left = 10, top = 200, right = 110, bottom = 240),
        ScreenNode(4, 1, "android.widget.Button", "Send", "send", null, clickable = true),
        ScreenNode(5, 1, "android.widget.Switch", null, "Wi-Fi", null, clickable = true, checked = true),
    )

    @Test fun screen_render_hides_passwords_and_skips_empty_layout() {
        val t = ScreenText.render("com.example", nodes)
        assertFalse(t.contains("hunter2")); assertTrue(t.contains(ScreenText.PASSWORD))
        assertFalse(t.contains("[0]")); assertTrue(t.contains("[3] Button \"Send message\" (tap) @60,220"))
        assertTrue(t.contains("(tap,on)")); assertTrue(t.startsWith("app: com.example"))
    }

    @Test fun screen_render_caps_nodes() {
        val many = (0 until 50).map { ScreenNode(it, 0, "TextView", "line $it", null, null) }
        val t = ScreenText.render("p", many, max = 10)
        assertTrue(t.contains("more nodes cut")); assertFalse(t.contains("line 20"))
    }

    @Test fun screen_find_prefers_exact_then_prefix_never_password() {
        assertEquals(4, ScreenText.find(nodes, null, "send")!!.id)
        assertEquals(3, ScreenText.find(nodes, null, "send m")!!.id)
        assertEquals(5, ScreenText.find(nodes, null, "wi-fi")!!.id)
        assertNull(ScreenText.find(nodes, null, "hunter2"))
        assertEquals(2, ScreenText.find(nodes, 2, null)!!.id)
        assertNull(ScreenText.find(nodes, null, " "))
    }

    // ---------------------------------------------------------------- notifications / reminders

    @Test fun notification_filter_keeps_only_chosen_apps_when_on() {
        val c = choices(Ability.NOTIF_READ)
        assertTrue(NotifFilter.keep("com.whatsapp", c)); assertFalse(NotifFilter.keep("com.other", c))
        assertFalse(NotifFilter.keep("com.whatsapp", c.copy(enabled = emptySet())))
        assertFalse(NotifFilter.keep("com.ayar.agent", c.copy(notifApps = setOf("com.ayar.agent"))))
    }

    @Test fun notification_buffer_dedupes_caps_and_selects() {
        val buf = ArrayList<SeenNotification>()
        repeat(120) { NotifFilter.add(buf, SeenNotification("com.whatsapp", "WhatsApp", "t$it", "x".repeat(900), it.toLong())) }
        NotifFilter.add(buf, SeenNotification("com.whatsapp", "WhatsApp", "t119", "x".repeat(900), 999))
        assertEquals(NotifFilter.MAX_KEEP, buf.size); assertEquals(600, buf[0].text.length); assertEquals(999L, buf[0].time)
        assertEquals(1, buf.count { it.title == "t119" })
        val c = choices(Ability.NOTIF_READ)
        assertEquals(5, NotifFilter.select(buf, c, null, 5).size)
        assertTrue(NotifFilter.select(buf, c.copy(notifApps = emptySet()), null, 5).isEmpty())
        assertTrue(NotifFilter.select(buf, c, "com.telegram", 5).isEmpty())
    }

    @Test fun reminder_book_add_cancel_due_and_json() {
        var l = emptyList<Reminder>()
        val id1 = ReminderBook.newId(0, l); l = ReminderBook.add(l, Reminder(id1, "a", 2000, 0))
        val id2 = ReminderBook.newId(0, l); l = ReminderBook.add(l, Reminder(id2, "b", 1000, 0))
        assertEquals(listOf("r1", "r2"), listOf(id1, id2)); assertEquals("b", l.first().text)
        assertEquals(listOf("b"), ReminderBook.due(l, 1500).map { it.text }); assertEquals(listOf("a"), ReminderBook.pending(l, 1500).map { it.text })
        val (l2, ok) = ReminderBook.cancel(l, "r1"); assertTrue(ok); assertEquals(1, l2.size); assertFalse(ReminderBook.cancel(l2, "zz").second)
        assertEquals(l, ReminderBook.fromJson(ReminderBook.toJson(l))); assertTrue(ReminderBook.fromJson("garbage").isEmpty())
    }

    // ---------------------------------------------------------------- redaction

    @Test fun redacts_phone_numbers_in_many_shapes() {
        for (n in listOf("+98 912 345 6789", "09123456789", "0912-345-6789", "00989123456789", "(021) 8888 7777", "۰۹۱۲۳۴۵۶۷۸۹"))
            assertEquals(n, "call ${PersonalRedactor.PHONE} now", PersonalRedactor.text("call $n now"))
    }

    @Test fun does_not_redact_dates_sizes_or_versions() {
        val s = "2026-12-23 14:05:22 wrote 1048576 bytes, version 3.3, port 4096, run-1734951234567"
        assertEquals(s, PersonalRedactor.text(s))
    }

    @Test fun redacts_emails_and_remembered_names() {
        PersonalRedactor.remember("Sara Ahmadi")
        assertEquals("mail ${PersonalRedactor.EMAIL} to ${PersonalRedactor.NAME}", PersonalRedactor.text("mail sara@example.com to Sara Ahmadi"))
    }

    @Test fun redaction_off_keeps_everything() {
        PersonalRedactor.enabled = false
        assertEquals("09123456789 x@y.com", PersonalRedactor.text("09123456789 x@y.com"))
        assertEquals("{\"to\":\"0912\"}", PersonalRedactor.args(PhoneTools.SMS, "{\"to\":\"0912\"}"))
    }

    @Test fun sms_args_and_message_text_are_hidden() {
        val a = PersonalRedactor.args(PhoneTools.SMS, """{"to":"09123456789","text":"I love you"}""")
        assertFalse(a.contains("0912")); assertFalse(a.contains("love")); assertTrue(a.contains(PersonalRedactor.PHONE)); assertTrue(a.contains(PersonalRedactor.TEXT))
        assertTrue(PersonalRedactor.args(PhoneTools.FIND_CONTACT, """{"name":"Ali"}""").contains(PersonalRedactor.NAME))
        assertTrue(PersonalRedactor.args(PhoneTools.SCREEN_ACT, """{"action":"type","text":"secret note"}""").contains(PersonalRedactor.TEXT))
        assertEquals("""{"hour":7}""", PersonalRedactor.args(PhoneTools.SET_ALARM, """{"hour":7}"""))
    }

    @Test fun personal_results_hidden_errors_kept() {
        assertEquals("‹18 chars of personal data hidden›", PersonalRedactor.result(PhoneTools.FIND_CONTACT, "- Ali: 09123456789"))
        assertTrue(PersonalRedactor.result(PhoneTools.LOCATION, "lat 35.7, lng 51.4").contains("hidden"))
        assertEquals("Error: permission missing", PersonalRedactor.result(PhoneTools.FIND_CONTACT, "Error: permission missing"))
        assertEquals("battery: 80%", PersonalRedactor.result(PhoneTools.DEVICE_STATUS, "battery: 80%"))
        assertEquals("wrote to ${PersonalRedactor.PHONE}", PersonalRedactor.result("run_shell", "wrote to 09123456789"))
    }

    @Test fun log_lines_cut_personal_arguments() {
        val l = PersonalRedactor.logLine("12:00:01 step 3: approval asked (opens Messages) compose_sms {\"to\":\"0912 345 6789\",\"text\":\"hi\"}")
        assertTrue(l.endsWith("compose_sms ‹arguments hidden›")); assertFalse(l.contains("0912"))
        assertEquals("12:00:02 step 4: set_alarm ok (20 chars)", PersonalRedactor.logLine("12:00:02 step 4: set_alarm ok (20 chars)"))
    }

    @Test fun crash_redactor_also_masks_personal_data() {
        val r = com.ayar.agent.crash.Redactor.redact("dial 09123456789 token=abcdef123")
        assertFalse(r.contains("0912")); assertFalse(r.contains("abcdef123"))
    }

    // ---------------------------------------------------------------- prompt

    @Test fun prompt_block_empty_without_phone_tools() {
        assertEquals("", PhonePrompt.block(AgentTools.ALL, "now"))
        val sys = AgentPrompt.system(AgentTools.ALL, "/root/armanx-agent", 15, null, now = "2026-12-23 23:10 Wed, Asia/Tehran")
        assertFalse(sys.contains("PHONE ABILITIES"))
    }

    @Test fun prompt_lists_only_enabled_tools_with_exact_schemas() {
        val specs = PhoneGate.exposedSpecs(choices(Ability.ALARMS, Ability.COMMS), ALL_PERMS)
        val b = PhonePrompt.block(specs, "2026-12-23 23:10 Wed, Asia/Tehran")
        assertTrue(b.contains("PHONE ABILITIES")); assertTrue(b.contains("- alarms: ")); assertTrue(b.contains("- comms: "))
        assertTrue(b.contains("""set_alarm {"hour": integer*, "minute": integer*, "label": string, "days": string}"""))
        assertTrue(b.contains("""compose_sms {"to": string*, "text": string*}"""))
        assertTrue(b.contains("only OPEN the app")); assertFalse(b.contains("Screen control:")); assertFalse(b.contains("device_status"))
        assertTrue(b.contains("Phone local time now: 2026-12-23 23:10 Wed, Asia/Tehran"))
    }

    @Test fun system_prompt_includes_phone_block_for_available_phone_tools() {
        val tools = AgentTools.available(ToolEnv(phone = PhoneGate.exposedSpecs(choices(Ability.SCREEN), ALL_PERMS)))
        val sys = AgentPrompt.system(tools, "/root/armanx-agent", 15, null, now = "N")
        assertTrue(sys.contains("screen_act {")); assertTrue(sys.contains("banking, payment and password apps are blocked"))
        assertTrue(sys.contains("Tools: ") && sys.contains("screen_read"))
    }

    @Test fun signature_marks_required_params() {
        assertEquals("""flashlight {"on": boolean*}""", PhonePrompt.signature(PhoneTools.get(PhoneTools.FLASHLIGHT)!!.spec))
        assertEquals("device_status {}", PhonePrompt.signature(PhoneTools.get(PhoneTools.DEVICE_STATUS)!!.spec))
    }

    @Test fun agents_section_for_online_models() {
        assertEquals("", PhonePrompt.agentsSection(emptyList()))
        val s = PhonePrompt.agentsSection(PhoneGate.exposedSpecs(choices(Ability.DEVICE), ALL_PERMS))
        assertTrue(s.contains("armanx-phone call")); assertTrue(s.contains("`device_status {}`"))
    }

    // ---------------------------------------------------------------- bridge protocol

    private fun req(head: String, body: String = "") = BridgeProtocol.parseHead(head, body)!!

    @Test fun bridge_rejects_a_bad_token() {
        val r = BridgeProtocol.route(req("GET /tools HTTP/1.1\r\nX-Armanx-Token: nope\r\n"), "secret", emptySet())
        assertEquals(401, (r as BridgeProtocol.Route.Fail).status)
        assertEquals(401, (BridgeProtocol.route(req("GET /tools HTTP/1.1\r\n"), "", emptySet()) as BridgeProtocol.Route.Fail).status)
    }

    @Test fun bridge_routes_tools_and_calls() {
        val h = "\r\nx-armanx-token: secret\r\n"
        assertEquals(BridgeProtocol.Route.Tools, BridgeProtocol.route(req("GET /tools HTTP/1.1$h"), "secret", emptySet()))
        val c = BridgeProtocol.route(req("POST /call/device_status HTTP/1.1$h", "{}"), "secret", setOf("device_status"))
        assertEquals("device_status", (c as BridgeProtocol.Route.Call).tool)
        assertEquals(403, (BridgeProtocol.route(req("POST /call/compose_sms HTTP/1.1$h", "{}"), "secret", setOf("device_status")) as BridgeProtocol.Route.Fail).status)
        assertEquals(404, (BridgeProtocol.route(req("POST /call/run_shell HTTP/1.1$h", "{}"), "secret", setOf("run_shell")) as BridgeProtocol.Route.Fail).status)
        assertEquals(400, (BridgeProtocol.route(req("POST /call/device_status HTTP/1.1$h", "[1,2"), "secret", setOf("device_status")) as BridgeProtocol.Route.Fail).status)
        assertEquals(404, (BridgeProtocol.route(req("DELETE /x HTTP/1.1$h"), "secret", emptySet()) as BridgeProtocol.Route.Fail).status)
    }

    @Test fun bridge_tools_json_and_response() {
        val j = org.json.JSONArray(BridgeProtocol.toolsJson(PhoneGate.exposedSpecs(choices(Ability.SPEAK), ALL_PERMS)))
        assertEquals(listOf("speak", "vibrate"), (0 until j.length()).map { j.getJSONObject(it).getString("name") })
        val r = String(BridgeProtocol.response(200, "ok ✓"))
        assertTrue(r.startsWith("HTTP/1.1 200 OK\r\n")); assertTrue(r.contains("Content-Length: 6\r\n")); assertTrue(r.endsWith("\r\n\r\nok ✓"))
    }

    @Test fun cli_script_reads_its_config_and_needs_the_switch() {
        assertTrue(BridgeProtocol.CLI.startsWith("#!/bin/bash"))
        assertTrue(BridgeProtocol.CLI.contains("/root/.armanx/phone.json")); assertTrue(BridgeProtocol.CLI.contains("X-Armanx-Token"))
        assertTrue(BridgeProtocol.CLI.contains("--noproxy '*'")); assertFalse(BridgeProtocol.CLI.contains("\${'"))
    }
}
