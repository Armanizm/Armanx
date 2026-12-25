package com.ayar.agent.phone

import android.content.Context
import com.ayar.agent.R
import com.ayar.agent.agent.ToolCall

/** 3.3: Persian names, explanations, icons of the abilities and a Persian one-line summary of a phone tool call. */
object PhoneUiText {
    fun title(a: Ability): Int = when (a) {
        Ability.NOTIFY -> R.string.ph_a_notify; Ability.NOTIF_READ -> R.string.ph_a_notif_read; Ability.ALARMS -> R.string.ph_a_alarms
        Ability.CALENDAR -> R.string.ph_a_calendar; Ability.CONTACTS -> R.string.ph_a_contacts; Ability.COMMS -> R.string.ph_a_comms
        Ability.APPS -> R.string.ph_a_apps; Ability.DEVICE -> R.string.ph_a_device; Ability.MEDIA -> R.string.ph_a_media
        Ability.LOCATION -> R.string.ph_a_location; Ability.SPEAK -> R.string.ph_a_speak; Ability.SCREEN -> R.string.ph_a_screen
    }

    fun desc(a: Ability): Int = when (a) {
        Ability.NOTIFY -> R.string.ph_a_notify_d; Ability.NOTIF_READ -> R.string.ph_a_notif_read_d; Ability.ALARMS -> R.string.ph_a_alarms_d
        Ability.CALENDAR -> R.string.ph_a_calendar_d; Ability.CONTACTS -> R.string.ph_a_contacts_d; Ability.COMMS -> R.string.ph_a_comms_d
        Ability.APPS -> R.string.ph_a_apps_d; Ability.DEVICE -> R.string.ph_a_device_d; Ability.MEDIA -> R.string.ph_a_media_d
        Ability.LOCATION -> R.string.ph_a_location_d; Ability.SPEAK -> R.string.ph_a_speak_d; Ability.SCREEN -> R.string.ph_a_screen_d
    }

    fun icon(a: Ability): Int = when (a) {
        Ability.NOTIFY -> R.drawable.ic_l_bell; Ability.NOTIF_READ -> R.drawable.ic_l_inbox; Ability.ALARMS -> R.drawable.ic_l_alarm_clock
        Ability.CALENDAR -> R.drawable.ic_l_calendar; Ability.CONTACTS -> R.drawable.ic_l_contact; Ability.COMMS -> R.drawable.ic_l_message_square
        Ability.APPS -> R.drawable.ic_l_clipboard; Ability.DEVICE -> R.drawable.ic_l_smartphone; Ability.MEDIA -> R.drawable.ic_l_image
        Ability.LOCATION -> R.drawable.ic_l_map_pin; Ability.SPEAK -> R.drawable.ic_l_volume_2; Ability.SCREEN -> R.drawable.ic_l_scan_eye
    }

    /**
     * Persian summary of what the call does, for the approval card. With [private] (notifications on the lock screen)
     * no number, message text or name is shown.
     */
    fun describe(ctx: Context, call: ToolCall, private: Boolean = false): String {
        fun num(k: String) = if (private) ctx.getString(R.string.ph_hidden_number) else (PhoneNumbers.clean(call.str(k)) ?: call.str(k))
        return when (call.name) {
            PhoneTools.NOTIFY -> ctx.getString(R.string.ph_d_notify, call.str("title").take(60))
            PhoneTools.READ_NOTIFS -> ctx.getString(R.string.ph_d_read_notifs)
            PhoneTools.SET_ALARM -> ctx.getString(R.string.ph_d_alarm, String.format(java.util.Locale.US, "%02d:%02d", call.int("hour", 0), call.int("minute", 0)))
            PhoneTools.SET_TIMER -> ctx.getString(R.string.ph_d_timer, call.int("seconds", 0))
            PhoneTools.SET_REMINDER -> ctx.getString(R.string.ph_d_reminder, if (private) "…" else call.str("text").take(80))
            PhoneTools.CAL_ADD -> ctx.getString(R.string.ph_d_cal_add, if (private) "…" else call.str("title").take(60), call.str("start"))
            PhoneTools.CAL_EDIT -> ctx.getString(R.string.ph_d_cal_edit, call.str("event_id"))
            PhoneTools.FIND_CONTACT -> ctx.getString(R.string.ph_d_contact)
            PhoneTools.SMS -> ctx.getString(R.string.ph_d_sms, num("to"))
            PhoneTools.DIAL -> ctx.getString(R.string.ph_d_dial, num("number"))
            PhoneTools.CLIP_READ -> ctx.getString(R.string.ph_d_clip_read)
            PhoneTools.CLIP_WRITE -> ctx.getString(R.string.ph_d_clip_write)
            PhoneTools.SHARE -> ctx.getString(R.string.ph_d_share)
            PhoneTools.OPEN_URL -> ctx.getString(R.string.ph_d_open_url)
            PhoneTools.OPEN_APP -> ctx.getString(R.string.ph_d_open_app, call.str("name").ifBlank { call.str("package") })
            PhoneTools.OPEN_SETTINGS -> ctx.getString(R.string.ph_d_settings, call.str("page"))
            PhoneTools.SET_VOLUME -> ctx.getString(R.string.ph_d_volume, call.str("stream"), call.int("level", 0))
            PhoneTools.SET_BRIGHTNESS -> ctx.getString(R.string.ph_d_brightness)
            PhoneTools.FLASHLIGHT -> ctx.getString(R.string.ph_d_flash)
            PhoneTools.TAKE_PHOTO -> ctx.getString(R.string.ph_d_photo)
            PhoneTools.MEDIA_CONTROL -> ctx.getString(R.string.ph_d_media, call.str("action"))
            PhoneTools.LOCATION -> ctx.getString(R.string.ph_d_location)
            PhoneTools.SPEAK -> ctx.getString(R.string.ph_d_speak)
            PhoneTools.VIBRATE -> ctx.getString(R.string.ph_d_vibrate)
            PhoneTools.SCREEN_READ -> ctx.getString(R.string.ph_d_screen_read)
            PhoneTools.SCREEN_ACT -> ctx.getString(R.string.ph_d_screen_act, call.str("action") +
                (call.str("target").takeIf { it.isNotBlank() && !private }?.let { " «${it.take(40)}»" } ?: "") +
                (call.str("node").takeIf { it.isNotBlank() }?.let { " #$it" } ?: ""))
            else -> ctx.getString(R.string.ph_d_other, call.name)
        }
    }
}
