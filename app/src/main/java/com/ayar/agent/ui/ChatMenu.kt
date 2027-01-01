package com.ayar.agent.ui

import android.content.Context
import android.view.Menu
import android.view.MenuItem
import com.ayar.agent.R
import com.ayar.agent.chat.ChatChrome
import com.ayar.agent.chat.ChatChrome.Entry
import com.ayar.agent.chat.ChatChrome.Slot

/**
 * 4.2: the ⋮ menu of both chats, drawn from [ChatChrome] so online and offline share one order, one set of labels
 * and one set of icons. The screens only say what each entry does.
 */
object ChatMenu {
    const val BASE = 100

    fun id(e: Entry) = BASE + e.ordinal
    fun entry(item: MenuItem): Entry? = Entry.entries.getOrNull(item.itemId - BASE)

    fun label(ctx: Context, e: Entry): String = ctx.getString(when (e) {
        Entry.NEW_CHAT -> R.string.new_session
        Entry.STOP -> R.string.stop
        Entry.MODEL -> R.string.switch_model
        Entry.IMAGE_STUDIO -> R.string.image_studio
        Entry.RENAME -> R.string.rename
        Entry.PERSONA -> R.string.ochat_persona
        Entry.UNDO -> R.string.undo
        Entry.COMPACT -> R.string.compact
        Entry.FILES -> R.string.files
        Entry.SHARE -> R.string.share_answer
        Entry.DELETE -> R.string.ochat_delete
        Entry.AGENT -> R.string.agent_label
        Entry.AGENT_MODE -> R.string.agent_mode
        Entry.THINKING -> R.string.ochat_thinking
        Entry.PRIVATE -> R.string.mem_private
        Entry.PRIVATE_MODE -> R.string.pm_title
        Entry.AGENT_RUNS -> R.string.agent_runs
        Entry.REFRESH -> R.string.refresh
        Entry.HELP -> R.string.ochat_help
    })

    fun checkable(e: Entry) = e == Entry.AGENT_MODE || e == Entry.THINKING || e == Entry.PRIVATE || e == Entry.PRIVATE_MODE

    private fun slotTitle(s: Slot) = when (s) {
        Slot.NEW_CHAT -> R.string.new_session
        Slot.STOP -> R.string.stop
        Slot.MODEL -> R.string.mn_model
        Slot.IMAGE_STUDIO -> R.string.image_studio
        Slot.THIS_CHAT -> R.string.mn_session
        Slot.MORE -> R.string.mn_more
    }

    private fun slotIcon(s: Slot) = when (s) {
        Slot.NEW_CHAT -> R.drawable.ic_l_square_pen
        Slot.STOP -> R.drawable.ic_l_x
        Slot.MODEL -> R.drawable.ic_l_cpu
        Slot.IMAGE_STUDIO -> R.drawable.ic_l_image
        Slot.THIS_CHAT -> R.drawable.ic_l_message_square
        Slot.MORE -> R.drawable.ic_l_layers
    }

    /** onCreateOptionsMenu: every entry (visibility is set in [prepare]). */
    fun create(ctx: Context, menu: Menu) {
        for ((i, e) in Entry.entries.withIndex()) menu.add(0, id(e), i, label(ctx, e)).apply { if (checkable(e)) isCheckable = true }
    }

    /** onPrepareOptionsMenu: shows what [ChatChrome.visible] allows, with the model's name and the toggles' state. */
    fun prepare(ctx: Context, menu: Menu, c: ChatChrome.MenuCtx, model: String, agent: String?, checked: (Entry) -> Boolean) {
        val shown = ChatChrome.visible(c).toSet()
        for (e in Entry.entries) menu.findItem(id(e))?.let { item ->
            item.isVisible = e in shown
            if (checkable(e)) item.isChecked = checked(e)
        }
        menu.findItem(id(Entry.MODEL))?.title = ctx.getString(R.string.menu_model, model)
        if (agent != null) menu.findItem(id(Entry.AGENT))?.title = ctx.getString(R.string.agent_label) + ": " + agent
    }

    /** The ⋮ sheet's categories (single-entry slots show as that entry, with the slot's icon). */
    fun branches(): List<BaseActivity.Branch> = Slot.entries.map { s -> BaseActivity.Branch(slotTitle(s), slotIcon(s), s.entries.map { id(it) }) }
}
