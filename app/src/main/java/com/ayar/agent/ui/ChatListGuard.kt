package com.ayar.agent.ui

import android.content.Context
import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/*
 * 3.4: the chat list crash «Called attach on a child which is not detached» came back on 3.3 (Android 16 / HyperOS 3,
 * ChatActivity, no streaming, a text-selection toolbar shown seconds before). A TextView with an active selection (or
 * insertion handle) gives its row view *transient state*; RecyclerView will not recycle such a view and, together
 * with stable ids and change scrap, could hand the same holder back to layout while it was never detached. 3.4:
 * no stable ids (DiffUtil only), selections cleared before every list update and whenever a row is rebound, detached
 * or recycled, onFailedToRecycleView → true, and this layout manager catches the error so it can never close the app.
 */

/** Text selections inside chat rows. */
object TextSelections {
    /** True when any TextView under [root] has a selection / cursor (the source of transient state). */
    fun active(root: View?): Boolean {
        root ?: return false
        if (root is TextView) return root.hasSelection() || (root.isTextSelectable && root.isFocused)
        if (root is ViewGroup) for (i in 0 until root.childCount) if (active(root.getChildAt(i))) return true
        return false
    }

    /** Removes selections (and focus) under [root]; returns how many TextViews had one. Safe on any view tree. */
    fun clear(root: View?): Int {
        root ?: return 0
        var n = 0
        if (root is TextView) {
            val had = root.hasSelection() || (root.isTextSelectable && root.isFocused)
            if (had) {
                (root.text as? Spannable)?.let { runCatching { Selection.removeSelection(it) } }
                runCatching { root.clearFocus() }
                n++
            }
        } else if (root is ViewGroup) for (i in 0 until root.childCount) n += clear(root.getChildAt(i))
        return n
    }
}

/**
 * LinearLayoutManager that turns RecyclerView's internal consistency errors (attach of a non-detached child,
 * "Inconsistency detected") into a non-fatal report and a list reset instead of a crash.
 */
class SafeLinearLayoutManager(ctx: Context) : LinearLayoutManager(ctx) {
    /** Called (posted, outside layout) after an error was caught; the screen resets its adapter there. */
    var onRecovered: ((Throwable) -> Unit)? = null
    @Volatile var recovered = 0; private set
    private var lastAt = 0L
    private var burst = 0

    override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
        try { super.onLayoutChildren(recycler, state) } catch (e: IllegalArgumentException) { caught(e) } catch (e: IndexOutOfBoundsException) { caught(e) } catch (e: IllegalStateException) { caught(e) }
    }

    override fun scrollVerticallyBy(dy: Int, recycler: RecyclerView.Recycler?, state: RecyclerView.State?): Int =
        try { super.scrollVerticallyBy(dy, recycler, state) } catch (e: IllegalArgumentException) { caught(e); 0 } catch (e: IndexOutOfBoundsException) { caught(e); 0 }

    // predictive animations re-run layout with old positions; off = one less path into the bug (inserts still fade)
    override fun supportsPredictiveItemAnimations(): Boolean = false

    /** The last error caught (self-test and tests show it). */
    @Volatile var lastError: Throwable? = null; private set

    private fun caught(e: Throwable) {
        recovered++; total++; lastError = e
        val now = System.currentTimeMillis()
        burst = if (now - lastAt < 10_000) burst + 1 else 1
        lastAt = now
        runCatching { com.ayar.agent.crash.CrashReporter.nonFatal("chat list layout (recovered)", e) }
        if (burst <= 3) onRecovered?.let { cb -> android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { cb(e) } } }
    }

    companion object {
        /** Recoveries in this process (self-test, crash reports). */
        @Volatile var total = 0
    }
}

/** Resets a chat list after a caught layout error: selections off, pool cleared, adapter re-attached (new holders). */
fun RecyclerView.resetAfterLayoutError() {
    TextSelections.clear(this)
    stopScroll()
    recycledViewPool.clear()
    val a = adapter
    adapter = null
    adapter = a
    (a as? ChatAdapter)?.refresh()
}
