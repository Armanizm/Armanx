package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ayar.agent.R
import com.ayar.agent.data.Settings
import com.ayar.agent.runtime.RootfsImage
import com.ayar.agent.runtime.MavenMirror
import com.ayar.agent.runtime.RuntimeSources
import com.ayar.agent.runtime.Toolchain

/** Mirror / proxy fields (for users in Iran where GitHub and some CDNs are slow or blocked). Blank = default. */
object MirrorFields {
    private fun Context.field(label: Int, hintText: String, value: String, onChange: (String) -> Unit, parent: LinearLayout): EditText {
        parent.addView(textView(getString(label), 13.5f), matchWrap().apply { topMargin = dp(8) })
        val e = EditText(this).apply {
            setSingleLine(); hint = hintText; setText(value); textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
            setOnFocusChangeListener { _, has -> if (!has) onChange(text.toString()) }
        }
        parent.addView(e, matchWrap())
        return e
    }

    /** Adds the fields; values are saved when a field loses focus and by the returned save function. */
    fun addTo(ctx: Context, parent: LinearLayout, s: Settings): () -> Unit = with(ctx) {
        parent.addView(hint(getString(R.string.mirror_intro)), matchWrap())
        val a = field(R.string.mirror_rootfs, RootfsImage.DEFAULT_BASE, s.rootfsMirror, { s.rootfsMirror = it }, parent)
        val b = field(R.string.mirror_npm, RuntimeSources.NPM_REGISTRY, s.npmRegistry, { s.npmRegistry = it }, parent)
        parent.addView(smallButton(getString(R.string.mirror_npm_preset)) { b.setText(RuntimeSources.NPM_MIRROR_PRESET); s.npmRegistry = RuntimeSources.NPM_MIRROR_PRESET }, wrapWrap())
        val c = field(R.string.mirror_apt, "http://ports.ubuntu.com/ubuntu-ports/", s.aptMirror, { s.aptMirror = it }, parent)
        val d = field(R.string.mirror_proxy, "127.0.0.1:10809", s.httpProxy, { s.httpProxy = it }, parent)
        parent.addView(hint(getString(R.string.mirror_proxy_hint)), matchWrap())
        // 2.1: APK build toolchain
        parent.addView(textView(getString(R.string.tc_title), 14f, R.color.muted, bold = true), matchWrap().apply { topMargin = dp(14) })
        parent.addView(hint(getString(R.string.mirror_build_hint)), matchWrap())
        val e = field(R.string.mirror_sdk, Toolchain.GOOGLE_BASE, s.sdkMirror, { s.sdkMirror = it }, parent)
        val f = field(R.string.mirror_gradle, Toolchain.GRADLE_BASE, s.gradleMirror, { s.gradleMirror = it }, parent)
        val g = field(R.string.mirror_github, Toolchain.GITHUB_MIRROR_PRESET, s.githubMirror, { s.githubMirror = it }, parent)
        val h = field(R.string.mirror_maven, "aliyun", s.mavenMirror, { s.mavenMirror = it }, parent)
        parent.addView(smallButton(getString(R.string.mirror_presets) + ": Tencent SDK/Gradle · ghfast · aliyun") {
            e.setText(Toolchain.SDK_MIRROR_PRESET); f.setText(Toolchain.GRADLE_MIRROR_PRESET)
            g.setText(Toolchain.GITHUB_MIRROR_PRESET); h.setText(MavenMirror.ALIYUN.key)
        }, wrapWrap())
        // 2.2: offline model files (Hugging Face); the engine comes from GitHub (field above)
        parent.addView(textView(getString(R.string.llm_title), 14f, R.color.muted, bold = true), matchWrap().apply { topMargin = dp(14) })
        val i = field(R.string.llm_mirror, com.ayar.agent.runtime.LocalLlm.HF_BASE, s.hfMirror, { s.hfMirror = it }, parent)
        parent.addView(smallButton("hf-mirror.com") { i.setText(com.ayar.agent.runtime.LocalLlm.HF_MIRROR_PRESET) }, wrapWrap())
        return@with {
            s.rootfsMirror = a.text.toString(); s.npmRegistry = b.text.toString(); s.aptMirror = c.text.toString(); s.httpProxy = d.text.toString()
            s.sdkMirror = e.text.toString(); s.gradleMirror = f.text.toString(); s.githubMirror = g.text.toString(); s.mavenMirror = h.text.toString()
            s.hfMirror = i.text.toString()
        }
    }

    fun dialog(ctx: Context, s: Settings, onSaved: () -> Unit = {}) {
        val box = vertical(ctx, 16)
        val save = addTo(ctx, box, s)
        AlertDialog.Builder(ctx).setTitle(R.string.onb_mirrors)
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton(R.string.save) { _, _ -> save(); onSaved() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
