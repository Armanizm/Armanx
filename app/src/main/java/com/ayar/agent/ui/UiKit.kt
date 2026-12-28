package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.ApiException
import com.ayar.agent.api.FailureKind
import com.ayar.agent.api.ServerError

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
/** Every colour goes through [Brand] (2.3), so Material You reaches all screens. */
fun Context.color(id: Int): Int = Brand.color(this, id)

fun Context.rounded(fill: Int, radiusDp: Int = 14, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = if (radiusDp >= 999) 10_000f else dp(Tok.snapRadius(radiusDp)).toFloat() // 3.1: 999 = full pill
        if (stroke != null) setStroke(dp(1), stroke)
    }

fun Context.textView(
    text: CharSequence = "",
    sizeSp: Float = 15f,
    colorRes: Int = R.color.text,
    bold: Boolean = false,
    mono: Boolean = false,
): TextView = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color(colorRes))
    if (mono) typeface = Typeface.MONOSPACE else Brand.font(this@textView)?.let { typeface = it }
    if (bold) setTypeface(typeface, Typeface.BOLD)
    textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    textAlignment = View.TEXT_ALIGNMENT_TEXT_START
    setLineSpacing(0f, 1.15f)
}

/** A TextView for code, paths and commands: always left-to-right. */
fun Context.ltrText(text: CharSequence, sizeSp: Float = 13f, colorRes: Int = R.color.code_text): TextView =
    textView(text, sizeSp, colorRes, mono = true).apply {
        textDirection = View.TEXT_DIRECTION_LTR
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

fun Context.smallButton(label: CharSequence, onClick: () -> Unit): Button = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
    text = label
    isAllCaps = false
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    setTextColor(color(R.color.accent))
    minHeight = 0; minimumHeight = 0
    setPadding(dp(12), dp(6), dp(12), dp(6))
    // 3.1: pill-shaped ripple (no fill, so it stays quiet next to text)
    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), null,
        rounded(android.graphics.Color.WHITE, 999))
    stateListAnimator = null
    setOnClickListener { onClick() }
}

/** Sets display text built at runtime (icons, numbers, server names). */
fun TextView.setLabel(cs: CharSequence) {
    text = cs
}

/** Rounded one-tap action ("chip"), used for quick actions and filter tabs. 3.1: frosted pill with a hairline edge. */
fun Context.chip(label: CharSequence, onClick: () -> Unit): TextView = textView(label, 13.5f, R.color.text).apply {
    setPadding(dp(14), dp(8), dp(14), dp(8))
    maxLines = 1
    isClickable = true; isFocusable = true
    background = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), pillBg(), null)
    setOnClickListener { onClick() }
}

/** 3.1: unselected pill: frosted fill + hairline border (readable on the gradient canvas in both themes). */
fun Context.pillBg(): GradientDrawable = rounded(color(R.color.glass), 999, color(R.color.border))

/** 3.1 pill tabs: the selected one is a solid ink pill (pill_on_bg / pill_on_text, ≥ 4.5:1), the rest frosted. */
fun Context.styleChip(t: TextView, selected: Boolean) {
    val fill = if (selected) rounded(color(R.color.pill_on_bg), 999) else pillBg()
    t.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), fill, null)
    t.setTextColor(color(if (selected) R.color.pill_on_text else R.color.text))
    t.isSelected = selected
}

/**
 * 3.1: round icon button with a Lucide line icon (res/drawable/ic_l_*), circular ripple, press scale and a spoken
 * label. [tint] defaults to the theme's icon colour.
 */
fun Context.iconButton(icon: Int, desc: CharSequence, tint: Int = color(R.color.icon), onClick: () -> Unit): android.widget.ImageView =
    android.widget.ImageView(this).apply {
        setImageResource(icon)
        imageTintList = android.content.res.ColorStateList.valueOf(tint)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        contentDescription = desc
        isClickable = true; isFocusable = true
        val ripple = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(android.graphics.Color.WHITE) })
        background = ripple
        pressable()
        setOnClickListener { onClick() }
    }

/** 3.1: a round floating button (frosted, hairline edge, soft shadow) holding one line icon. */
fun Context.roundFab(icon: Int, desc: CharSequence, onClick: () -> Unit): android.widget.ImageView =
    iconButton(icon, desc, onClick = onClick).apply {
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(R.color.fab_bg)); setStroke(dp(1), color(R.color.border)) }, null)
        elevation = dp(6).toFloat()
        if (Build.VERSION.SDK_INT >= 28) { outlineSpotShadowColor = 0x33000000; outlineAmbientShadowColor = 0x22000000 }
    }

/** 3.1: buttons dip to 94 % while pressed and spring back (skipped when the system turned animations off). */
@android.annotation.SuppressLint("ClickableViewAccessibility")
fun View.pressable(): View = apply {
    setOnTouchListener { v, e ->
        if (!Motion.enabled()) return@setOnTouchListener false
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
        }
        false // never consume: clicks, long-clicks and ripples work as before
    }
}

/** 3.1: Vazirmatn Medium (500) for titles on Android 9+, bold elsewhere. */
fun TextView.medium(): TextView = apply {
    val f = Brand.font(context)
    if (Build.VERSION.SDK_INT >= 28 && f != null) typeface = android.graphics.Typeface.create(f, 500, false)
    else setTypeface(f ?: typeface, android.graphics.Typeface.BOLD)
}

fun vertical(ctx: Context, padDp: Int = 0): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    if (padDp > 0) setPadding(ctx.dp(padDp), ctx.dp(padDp), ctx.dp(padDp), ctx.dp(padDp))
}

fun horizontal(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
fun wrapWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

fun Context.copyToClipboard(text: CharSequence) {
    val cm = getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText("ayar", text))
    Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
}

/** Clear, localized description of any failure. Server text is quoted verbatim when there is one. */
fun Context.describe(t: Throwable): String {
    val e = t as? ApiException ?: return getString(R.string.err_server) + ": " + (t.message ?: t.javaClass.simpleName)
    val base = when (e.kind) {
        FailureKind.UNREACHABLE -> getString(R.string.err_unreachable)
        FailureKind.UNAUTHORIZED -> getString(R.string.err_unauthorized)
        FailureKind.NOT_OPENCODE -> getString(R.string.err_not_opencode)
        FailureKind.VERSION_MISMATCH -> getString(R.string.err_version)
        FailureKind.NOT_FOUND -> getString(R.string.err_not_found)
        FailureKind.QUOTA -> getString(R.string.err_quota_title) + "\n\n" + getString(R.string.err_quota_tips)
        FailureKind.BAD_RESPONSE -> getString(R.string.err_bad_response)
        FailureKind.SERVER -> getString(R.string.err_server) + (e.httpStatus?.let { " ($it)" } ?: "")
    }
    val said = e.serverMessage?.takeIf { it.isNotBlank() && e.kind != FailureKind.UNREACHABLE }
    return if (said != null) base + "\n\n" + getString(R.string.err_server_said, said) else base
}

fun ApiException.asServerError(): ServerError = ServerError(kind.name, serverMessage ?: kind.name, httpStatus)

fun Activity.showError(t: Throwable) {
    if (isFinishing) return
    AlertDialog.Builder(this).setTitle(R.string.error_title).setMessage(describe(t)).setPositiveButton(R.string.ok, null).show()
}

/** Base for all screens: applies the in-app language (Persian by default, RTL). */
/** 3.6: a ComponentActivity (ViewModel + SavedStateHandle owner); behaviour otherwise as before. */
abstract class BaseActivity : androidx.activity.ComponentActivity() {
    companion object { const val BRANCH_ID = 0x7f35 }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(App.localized(newBase))
    }

    val hub get() = App.hub

    /** Language, theme and chat font this screen was built with; a change made in Settings rebuilds it on return. */
    private var lookKey: String? = null
    private fun currentLook(): String = hub.settings.let { it.language + "|" + it.themeMode.key + "|" + it.fontSize.key + "|" + it.dynamicColor }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // 2.3: Material You accent for the platform widgets (switches, radios, dialogs) before any view exists
        Brand.refresh()
        if (Brand.dynamic) theme.applyStyle(R.style.DynamicAccent, true)
        super.onCreate(savedInstanceState)
        lookKey = currentLook()
        Brand.decorate(this)
    }

    // ---- 3.5 branched ⋮ menu ----------------------------------------------------------------------------------

    /** One category of the ⋮ sheet: its title, icon and the option-menu item ids it holds (in order). */
    class Branch(val title: Int, val icon: Int, val ids: List<Int>)

    /** Screens that return categories get one ⋮ button that opens [BranchMenu] instead of the long platform list. */
    protected open fun menuBranches(): List<Branch>? = null

    /** 4.0: false while the screen shows something the ⋮ does not belong to (the main chat's other tabs). */
    protected open fun branchMenuShown(): Boolean = true

    /**
     * 5.6: in the main chat the ⋮ lives inside the custom tab bar (opposite the settings gear), so Nova can sit
     * at the exact centre of the screen under the camera; the platform action-bar item is hidden there.
     */
    protected open fun branchMenuInCustomBar(): Boolean = intent?.getBooleanExtra("main_chat", false) == true

    private var branchMenu: android.view.Menu? = null
    private val branchVisible = HashMap<Int, Boolean>()

    override fun onCreatePanelMenu(featureId: Int, menu: android.view.Menu): Boolean {
        val r = super.onCreatePanelMenu(featureId, menu)
        if (featureId == android.view.Window.FEATURE_OPTIONS_PANEL && menuBranches() != null && menu.findItem(BRANCH_ID) == null) {
            branchMenu = menu
            menu.add(0, BRANCH_ID, 1000, R.string.mn_desc).apply {
                setIcon(R.drawable.ic_l_ellipsis_vertical)
                icon?.mutate()?.setTint(color(R.color.icon))
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
        }
        return r
    }

    override fun onPreparePanel(featureId: Int, view: View?, menu: android.view.Menu): Boolean {
        val r = super.onPreparePanel(featureId, view, menu)
        if (featureId == android.view.Window.FEATURE_OPTIONS_PANEL && branchMenu === menu) {
            hideBranchItems(menu)
            menu.findItem(BRANCH_ID)?.isVisible = branchMenuShown() && !branchMenuInCustomBar() // 4.0/5.6: no platform ⋮ on other tabs, nor beside the centred Nova
        }
        return r
    }

    private fun hideBranchItems(menu: android.view.Menu) {
        for (i in 0 until menu.size()) {
            val it = menu.getItem(i)
            if (it.itemId == BRANCH_ID) continue
            if (it.isVisible) branchVisible[it.itemId] = true else if (branchVisible[it.itemId] == null) branchVisible[it.itemId] = false
            it.isVisible = false
        }
    }

    override fun onMenuItemSelected(featureId: Int, item: android.view.MenuItem): Boolean {
        if (item.itemId == BRANCH_ID) { showBranchMenu(); return true }
        return super.onMenuItemSelected(featureId, item)
    }

    /** Opens the ⋮ sheet (also used by tests). */
    fun showBranchMenu(): android.app.Dialog? {
        val menu = branchMenu ?: return null
        val branches = menuBranches() ?: return null
        // let the screen decide visibility / checks, then read them and hide the platform items again
        for (i in 0 until menu.size()) menu.getItem(i).let { if (it.itemId != BRANCH_ID) it.isVisible = true }
        branchVisible.clear()
        onPrepareOptionsMenu(menu)
        for (i in 0 until menu.size()) menu.getItem(i).let { if (it.itemId != BRANCH_ID) branchVisible[it.itemId] = it.isVisible }
        hideBranchItems(menu)
        fun node(id: Int): MenuNode? {
            val it = menu.findItem(id) ?: return null
            if (branchVisible[id] != true) return null
            return MenuNode(it.title ?: "", checked = if (it.isCheckable) it.isChecked else null) { onOptionsItemSelected(it) }
        }
        val used = HashSet<Int>()
        val nodes = ArrayList<MenuNode>()
        for (b in branches) {
            val kids = b.ids.mapNotNull { id -> used.add(id); node(id) }
            // 4.2: a category with one entry is that entry, keeping the category's icon (no one-item sub-sheet)
            if (kids.size == 1) kids[0].let { k -> nodes += MenuNode(k.title, b.icon, checked = k.checked, action = k.action) }
            else if (kids.isNotEmpty()) nodes += MenuNode(getString(b.title), b.icon, kids.joinToString(" · ") { it.title }.take(80), children = kids)
        }
        val rest = (0 until menu.size()).map { menu.getItem(it).itemId }.filter { it != BRANCH_ID && it !in used }.mapNotNull { node(it) }
        if (rest.isNotEmpty()) nodes += MenuNode(getString(R.string.mn_more), R.drawable.ic_l_layers, rest.joinToString(" · ") { it.title }.take(80), children = rest)
        return BranchMenu.show(this, title ?: getString(R.string.mn_desc), nodes)
    }

    override fun onRestart() {
        super.onRestart()
        if (lookKey != null && lookKey != currentLook()) recreate()
    }

    override fun onResume() {
        super.onResume()
        SharedFolderUi.onResume(this) // 2.3.1: Download/Armanx move + one-time notice
        // 3.0.1: breadcrumb for crash reports + «برنامه به‌طور غیرمنتظره بسته شد» after a crash
        com.ayar.agent.crash.CrashReporter.screen(javaClass.simpleName)
        CrashUi.maybeShowPending(this)
    }

    /**
     * Edge-to-edge (Android 11+; forced on 15+): keep the content below the gradient header (status bar + action bar)
     * and clear of the navigation bar and keyboard. 2.3.1: the top is measured ([InsetMath]) instead of assumed,
     * so it is right whether or not the system already placed the content below the header (no double padding).
     */
    override fun setContentView(view: View) {
        super.setContentView(view)
        // 3.5.2: every scrolling screen (Toolbox, Settings, Skills, Models, Goals, abilities, …) ends 16dp above the
        // navigation bar: bottom padding = nav-bar inset + 16dp, clipToPadding=false so the list scrolls under the bar
        // and its last card still stops above it (the bar covered the last Toolbox card on the phone).
        val scrolling = InsetMath.isScrollingList(view)
        if (scrolling) (view as ViewGroup).clipToPadding = false
        val extra = if (scrolling) dp(InsetMath.LIST_EXTRA_DP) else 0
        if (Build.VERSION.SDK_INT < 30) { if (extra > 0) view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom + extra); return }
        val l = view.paddingLeft; val t = view.paddingTop; val r = view.paddingRight; val b = view.paddingBottom
        var status = 0; var cutTop = 0; var bottom = 0; var left = 0; var right = 0
        fun applyPad() {
            val top = InsetMath.topPadding(InsetMath.headerBottom(status, cutTop, actionBarBottom(maxOf(status, cutTop))), topInWindow(view))
            val pl = l + left; val pt = t + top; val pr = r + right; val pb = b + bottom
            if (view.paddingLeft != pl || view.paddingTop != pt || view.paddingRight != pr || view.paddingBottom != pb) view.setPadding(pl, pt, pr, pb)
        }
        view.setOnApplyWindowInsetsListener { _, ins ->
            val nav = ins.getInsets(WindowInsets.Type.navigationBars())
            val cut = ins.getInsets(WindowInsets.Type.displayCutout())
            val ime = ins.getInsets(WindowInsets.Type.ime())
            status = ins.getInsets(WindowInsets.Type.statusBars()).top
            cutTop = cut.top
            @Suppress("DEPRECATION") val legacyBottom = if (ins.isConsumed) 0 else ins.systemWindowInsetBottom
            bottom = InsetMath.listBottomPadding(nav.bottom, ime.bottom, legacyBottom, extra)
            left = InsetMath.sidePadding(nav.left, cut.left); right = InsetMath.sidePadding(nav.right, cut.right)
            Brand.updateBand(this, status)
            applyPad()
            ins
        }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyPad() }
        view.requestApplyInsets()
    }

    /** Window y of [v] from the layout positions (animations/translations ignored on purpose). */
    private fun topInWindow(v: View): Int {
        var y = 0
        var cur: View? = v
        val decor = window.decorView
        while (cur != null && cur !== decor) { y += cur.top; cur = cur.parent as? View }
        return y
    }

    /** Bottom of the platform action bar in window coordinates, or null when there is none / it is hidden. */
    private fun actionBarBottom(statusTop: Int): Int? {
        val ab = actionBar ?: return null
        if (!ab.isShowing) return null
        val frame = findViewById<View>(android.R.id.content) ?: return null
        val overlay = frame.parent as? ViewGroup ?: return null
        for (i in 0 until overlay.childCount) {
            val c = overlay.getChildAt(i)
            if (c === frame || c.visibility != View.VISIBLE || c.height == 0) continue
            if (!c.javaClass.name.contains("ActionBarContainer")) continue
            if (c.top > overlay.height / 2) continue // a split bar at the bottom
            return topInWindow(c) + c.height
        }
        // not found (unusual skin): the bar sits right below the status bar
        return if (ab.height > 0) statusTop + ab.height else null
    }
}
