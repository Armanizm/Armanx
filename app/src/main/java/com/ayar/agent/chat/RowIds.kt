package com.ayar.agent.chat

/**
 * 3.0.1: stable ids for the chat list that can never collide.
 *
 * The 3.0 crash on the phone («IllegalArgumentException: Called attach on a child which is not detached»
 * in RecyclerView's ChildHelper while ChatActivity streamed a DeepSeek answer) came from ids made as
 * `row.id.hashCode()`: the transient rows «@typing» and «@working» are removed and added again many times a second
 * while tools run, so a new row got the *same* stable id as the holder still fading out (DefaultItemAnimator remove
 * animation), and RecyclerView re-attached that holder a second time. Ids were also independent of the view type and
 * could collide by hash.
 *
 * Now: an id belongs to (view type, row id) for as long as the row stays in the list; a row that leaves and comes back
 * (typing dots, live tool card, a Single that turns into a group) gets a fresh, never-used id. Ids are a monotonic
 * Long counter, so two rows of one list never share an id, even with duplicate row ids.
 */
class RowIds {
    private var current = HashMap<String, Long>()
    private var next = 1L

    /** Ids for one list snapshot ([keys] = [key] of each row, in order). */
    fun assign(keys: List<String>): LongArray {
        val fresh = HashMap<String, Long>(keys.size * 2)
        val out = LongArray(keys.size)
        for ((i, k) in keys.withIndex()) {
            // a duplicate key inside one list (should not happen, but must not crash): give it its own id
            val id = if (k in fresh) next++ else current[k] ?: next++
            if (k !in fresh) fresh[k] = id
            out[i] = id
        }
        current = fresh
        return out
    }

    companion object {
        /** The identity of a row for RecyclerView: its id plus its view type (a type change = a different item). */
        fun key(viewType: Int, rowId: String) = "$viewType|$rowId"
    }
}

/** View types of the chat list, decided from an immutable snapshot of the items (never from the live state). */
object ChatRows {
    const val USER = 0; const val ASSISTANT = 1; const val PERMISSION = 2; const val ERROR = 3; const val NOTICE = 4
    const val GROUP = 5; const val TYPING = 6; const val WORKING = 7

    fun viewType(r: DisplayRow, items: List<ChatItem>): Int = when (r) {
        is DisplayRow.ToolGroup -> GROUP
        is DisplayRow.Typing -> TYPING
        is DisplayRow.Working -> WORKING
        is DisplayRow.Single -> when (items.getOrNull(r.index)) {
            is ChatItem.User -> USER
            is ChatItem.Assistant -> ASSISTANT
            is ChatItem.Permission -> PERMISSION
            is ChatItem.Error -> ERROR
            is ChatItem.Notice, null -> NOTICE
        }
    }

    /** One consistent snapshot: rows, their types and keys, all from the same copy of the items. */
    class Snapshot(val items: List<ChatItem>, val rows: List<DisplayRow>) {
        val types = IntArray(rows.size) { viewType(rows[it], items) }
        val keys = List(rows.size) { RowIds.key(types[it], rows[it].id) }
    }

    fun snapshot(items: List<ChatItem>, busy: Boolean): Snapshot {
        val copy = ArrayList(items) // the live list keeps changing while a frame is laid out; the adapter never reads it
        return Snapshot(copy, ChatLook.rows(copy, busy))
    }
}
