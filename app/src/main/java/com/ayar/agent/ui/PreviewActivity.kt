package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import com.ayar.agent.R
import com.ayar.agent.files.ReviewStore
import com.ayar.agent.project.WebPreview
import java.io.File
import java.io.FileInputStream

/**
 * 5.23 «پیش‌نمایش زنده»: the web project the user just built, shown inside Nova (the idea of Anvex, MIT;
 * own implementation). The WebView only ever receives files from inside this project folder, served by
 * [WebPreview] under a made-up origin; there is no JavaScript bridge to Android, file access from the
 * page is off, and a link that leaves the preview opens only after the user says so.
 */
class PreviewActivity : BaseActivity() {
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dir = intent.getStringExtra(EXTRA_DIR) ?: run { finish(); return }
        title = getString(R.string.preview_title)
        val project = ReviewStore.hostFor(dir)
        val entry = project?.let { WebPreview.entryUrl(it) }
        if (project == null || entry == null) {
            val root = vertical(this, 16)
            root.addView(textView(getString(R.string.preview_none), 15f), matchWrap())
            root.addView(hint(getString(R.string.preview_none_hint)), matchWrap())
            setContentView(root)
            return
        }
        val root = vertical(this)
        val bar = horizontal(this).apply { setPadding(dp(12), dp(6), dp(12), dp(6)) }
        bar.addView(ltrText(dir, 12.5f, R.color.muted), LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(smallButton(getString(R.string.preview_reload)) { web?.reload() })
        root.addView(bar, matchWrap())
        web = WebView(this).apply {
            settings.javaScriptEnabled = true // the project's own page; no bridge is exposed to it
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val f = WebPreview.fileFor(project, request.url.toString())
                        ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(),
                            "not in this project".byteInputStream())
                    return WebResourceResponse(WebPreview.mime(f.name), "utf-8", FileInputStream(f))
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url.toString()
                    if (!WebPreview.isExternal(url)) return false
                    AlertDialog.Builder(this@PreviewActivity)
                        .setTitle(R.string.preview_external_title)
                        .setMessage(getString(R.string.preview_external_msg, url))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.preview_external_open) { _, _ ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }.show()
                    return true
                }
            }
            loadUrl(entry)
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object { const val EXTRA_DIR = "dir" }
}
