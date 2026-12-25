package com.ayar.agent.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.ayar.agent.App
import com.ayar.agent.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 3.3 «کنترل صفحه» (optional, OFF by default): an accessibility service the user turns on in Android's accessibility
 * settings after a strong warning. It reads the screen's text tree and taps / scrolls / types / goes back or home —
 * only when the agent asks AND the user approved that one action (every action asks, in every approval mode).
 * Banking, payment, wallet, password-manager and authenticator apps, Android's permission screens and Armanx itself
 * are never read or touched; password fields are never read or typed into. While it is on, a small pill
 * «● آرمانکس صفحه را کنترل می‌کند  ✕» stays on screen and an ongoing notification has «توقف»; either one turns it off at once.
 */
class ScreenControlService : AccessibilityService() {
    private var overlay: View? = null
    private var lastNodes: List<ScreenNode> = emptyList()
    private val infos = HashMap<Int, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        instance = this
        if (!PhoneSettings(this).choices().on(Ability.SCREEN)) { stopNow(this); return }
        showIndicator()
        com.ayar.agent.crash.CrashReporter.event("screen control connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean { cleanup(); return super.onUnbind(intent) }
    override fun onDestroy() { cleanup(); super.onDestroy() }

    private fun cleanup() {
        if (instance === this) instance = null
        hideIndicator()
        PhoneNotes.cancel(this, NOTE_ID)
    }

    // ---------------------------------------------------------------- indicator

    private fun showIndicator() {
        val c = App.localized(this)
        runCatching {
            val wm = getSystemService(WindowManager::class.java)
            val d = resources.displayMetrics.density
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 999f; setColor(0xE6B42318.toInt()) }
                setPadding((12 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                addView(TextView(this@ScreenControlService).apply { text = c.getString(R.string.ph_screen_pill); setTextColor(0xFFFFFFFF.toInt()); textSize = 12f })
                addView(TextView(this@ScreenControlService).apply {
                    text = "  ✕"; setTextColor(0xFFFFFFFF.toInt()); textSize = 15f; contentDescription = c.getString(R.string.ph_screen_stop)
                    setOnClickListener { stopNow(this@ScreenControlService) }
                })
            }
            val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; lp.y = (34 * d).toInt()
            wm.addView(pill, lp); overlay = pill
        }
        val stop = PendingIntent.getBroadcast(this, 3321, Intent(this, ScreenStopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        PhoneNotes.post(this, NOTE_ID, NotificationCompat.Builder(this, PhoneNotes.CH_SCREEN).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(c.getString(R.string.ph_screen_note_title)).setContentText(c.getString(R.string.ph_screen_note_text))
            .setOngoing(true).setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, c.getString(R.string.ph_screen_stop), stop))
    }

    private fun hideIndicator() {
        overlay?.let { v -> runCatching { getSystemService(WindowManager::class.java).removeView(v) } }
        overlay = null
    }

    // ---------------------------------------------------------------- reading

    private fun currentPackage(): String? = rootInActiveWindow?.packageName?.toString()

    /** Why the current app may not be read / touched (null = allowed). */
    fun blockedHere(): String? {
        val pkg = currentPackage()
        return ScreenGuard.blocked(pkg, pkg?.let { PhoneAccess.label(this, it) }, PhoneSettings(this).screenExcluded)
    }

    fun read(max: Int): String {
        blockedHere()?.let { return "Refused: $it. The screen control never reads or touches banking, payment, password or Armanx screens." }
        val root = rootInActiveWindow ?: return "Error: no screen content (the screen may be locked or showing a protected window)."
        val pkg = root.packageName?.toString().orEmpty()
        val nodes = ArrayList<ScreenNode>()
        infos.clear()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || nodes.size >= 600) return
            if (!n.isVisibleToUser) return
            val r = Rect(); n.getBoundsInScreen(r)
            val id = nodes.size
            val pw = n.isPassword
            nodes += ScreenNode(id, depth, n.className?.toString() ?: "View", if (pw) null else n.text?.toString(), if (pw) null else n.contentDescription?.toString(),
                n.viewIdResourceName, n.isClickable, n.isEditable, n.isScrollable, pw, n.isFocused, if (n.isCheckable) n.isChecked else null, r.left, r.top, r.right, r.bottom)
            infos[id] = n
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        lastNodes = nodes
        return ScreenText.render(pkg, nodes, max)
    }

    // ---------------------------------------------------------------- acting

    suspend fun act(action: String, node: Int?, target: String?, x: Int?, y: Int?, direction: String?, text: String?): String {
        blockedHere()?.let { return "Refused: $it." }
        when (action) {
            "back" -> return if (performGlobalAction(GLOBAL_ACTION_BACK)) "ok: back" else "Error: back failed"
            "home" -> return if (performGlobalAction(GLOBAL_ACTION_HOME)) "ok: home" else "Error: home failed"
            "recents" -> return if (performGlobalAction(GLOBAL_ACTION_RECENTS)) "ok: recents" else "Error: recents failed"
        }
        if (lastNodes.isEmpty() || (node == null && target != null)) read(300)
        val hit = ScreenText.find(lastNodes, node, target)
        val info = hit?.let { infos[it.id] }
        return when (action) {
            "tap", "long_tap" -> {
                val long = action == "long_tap"
                if (hit?.password == true) return "Refused: that is a password field."
                if (info != null) {
                    var n: AccessibilityNodeInfo? = info
                    while (n != null && !(if (long) n.isLongClickable else n.isClickable)) n = n.parent
                    if (n != null && n.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)) return "ok: ${action} node ${hit.id}"
                    return gesture((hit.left + hit.right) / 2f, (hit.top + hit.bottom) / 2f, long)
                }
                if (x != null && y != null) gesture(x.toFloat(), y.toFloat(), long) else "Error: nothing matched (call screen_read and use a node number)."
            }
            "scroll" -> {
                val fwd = direction == "down" || direction == "right"
                var n: AccessibilityNodeInfo? = info ?: infos.values.firstOrNull { it.isScrollable }
                while (n != null && !n.isScrollable) n = n.parent
                if (n != null && n.performAction(if (fwd) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) "ok: scrolled $direction"
                else swipe(direction ?: "down")
            }
            "type" -> {
                val field = info ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (field == null) return "Error: no text field (tap one first or give its node number)."
                if (field.isPassword) return "Refused: Armanx never types into password fields."
                if (!field.isEditable) return "Error: that node is not a text field."
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.orEmpty()) }
                if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok: typed ${text.orEmpty().length} characters" else "Error: typing failed"
            }
            else -> "Error: unknown action $action"
        }.also { lastNodes = emptyList(); infos.clear() } // the screen changed: read again before the next action
    }

    private suspend fun gesture(x: Float, y: Float, long: Boolean): String {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, if (long) 700 else 60)).build()
        return if (dispatch(g)) "ok: ${if (long) "long tap" else "tap"} at ${x.toInt()},${y.toInt()}" else "Error: the tap was cancelled"
    }

    private suspend fun swipe(direction: String): String {
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2f; val cy = m.heightPixels / 2f; val dy = m.heightPixels * 0.3f; val dx = m.widthPixels * 0.3f
        val p = Path()
        when (direction) {
            "down" -> { p.moveTo(cx, cy + dy); p.lineTo(cx, cy - dy) }
            "up" -> { p.moveTo(cx, cy - dy); p.lineTo(cx, cy + dy) }
            "right" -> { p.moveTo(cx + dx, cy); p.lineTo(cx - dx, cy) }
            else -> { p.moveTo(cx - dx, cy); p.lineTo(cx + dx, cy) }
        }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 350)).build()
        return if (dispatch(g)) "ok: swiped $direction" else "Error: the swipe was cancelled"
    }

    private suspend fun dispatch(g: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    companion object {
        const val NOTE_ID = 3320
        @Volatile var instance: ScreenControlService? = null

        fun component(ctx: Context) = ComponentName(ctx, ScreenControlService::class.java)

        /** Whether the user turned the service on in Android's accessibility settings. */
        fun enabledInSettings(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return instance != null
            val me = component(ctx)
            return list.split(':').any { ComponentName.unflattenFromString(it) == me } || instance != null
        }

        /** «توقف» (pill, notification, abilities screen): ability off and the service turns itself off at once. */
        fun stopNow(ctx: Context) {
            PhoneSettings(ctx).set(Ability.SCREEN, false)
            val s = instance
            s?.hideIndicator()
            PhoneNotes.cancel(ctx, NOTE_ID)
            if (s != null) runCatching { if (Build.VERSION.SDK_INT >= 24) s.disableSelf() }
            com.ayar.agent.crash.CrashReporter.event("screen control stopped")
        }
    }
}

class ScreenStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = ScreenControlService.stopNow(context)
}
