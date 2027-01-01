package com.ayar.agent.ui

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.ayar.agent.R
import com.ayar.agent.runtime.PollinationsImageApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 5.35: standalone image studio. Anonymous Classic needs no account or API key. */
class ImageStudioActivity : BaseActivity() {
    private val api = PollinationsImageApi()
    private lateinit var prompt: EditText
    private lateinit var shape: Spinner
    private lateinit var generate: android.widget.Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var save: android.widget.Button
    private var imageBytes: ByteArray? = null
    private var imageMime: String = "image/jpeg"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.image_studio)
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val root = vertical(this, 16)
        root.addView(textView(getString(R.string.image_studio), 21f, bold = true), matchWrap())
        root.addView(hint(getString(R.string.image_studio_intro)), matchWrap().apply { topMargin = dp(6) })

        prompt = EditText(this).apply {
            hint = getString(R.string.image_prompt_hint)
            minLines = 4
            maxLines = 8
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(color(R.color.composer_bg), 14, color(R.color.composer_stroke))
            Brand.font(this@ImageStudioActivity)?.let { typeface = it }
        }
        root.addView(prompt, matchWrap().apply { topMargin = dp(16) })

        root.addView(textView(getString(R.string.image_preview), 13f, R.color.muted), matchWrap().apply { topMargin = dp(14) })
        shape = Spinner(this).apply {
            adapter = ArrayAdapter(this@ImageStudioActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.image_square), getString(R.string.image_portrait), getString(R.string.image_landscape)))
        }
        root.addView(shape, matchWrap().apply { topMargin = dp(4) })

        generate = primaryButton(getString(R.string.image_generate)) { generateImage() }
        root.addView(generate, matchWrap().apply { topMargin = dp(14) })
        progress = ProgressBar(this).apply { isIndeterminate = true; visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(dp(32), dp(32)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL; topMargin = dp(12) })
        status = textView("", 13f, R.color.muted)
        root.addView(status, matchWrap().apply { topMargin = dp(8) })

        preview = ImageView(this).apply {
            contentDescription = getString(R.string.image_preview)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(color(R.color.glass), 14, color(R.color.border))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            visibility = View.GONE
        }
        root.addView(preview, matchWrap().apply { topMargin = dp(14) })
        save = primaryButton(getString(R.string.image_save)) { saveImage() }.apply { visibility = View.GONE }
        root.addView(save, matchWrap().apply { topMargin = dp(10); bottomMargin = dp(20) })
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun primaryButton(label: String, action: () -> Unit): android.widget.Button =
        android.widget.Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(android.graphics.Color.WHITE)
            textSize = 15f
            minHeight = dp(48)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF),
                rounded(color(R.color.accent), 14),
                null)
            setOnClickListener { action() }
        }

    private fun generateImage() {
        val text = prompt.text.toString().trim()
        if (text.isBlank()) {
            Toast.makeText(this, R.string.image_prompt_required, Toast.LENGTH_SHORT).show()
            return
        }
        val (width, height) = when (shape.selectedItemPosition) {
            1 -> 576 to 768
            2 -> 768 to 576
            else -> 768 to 768
        }
        generate.isEnabled = false
        progress.visibility = View.VISIBLE
        status.text = getString(R.string.image_generating)
        save.visibility = View.GONE
        preview.visibility = View.GONE
        imageBytes = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { api.generateClassic(text, width, height) }
            progress.visibility = View.GONE
            generate.isEnabled = true
            when (result) {
                is PollinationsImageApi.GenerateResult.Ready -> {
                    val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(result.bytes, 0, result.bytes.size) }
                    if (bitmap == null) {
                        status.text = getString(R.string.image_failed, 0)
                        return@launch
                    }
                    imageBytes = result.bytes
                    imageMime = result.mimeType
                    preview.setImageBitmap(bitmap)
                    preview.visibility = View.VISIBLE
                    save.visibility = View.VISIBLE
                    status.text = getString(R.string.image_ready)
                }
                is PollinationsImageApi.GenerateResult.Failed -> {
                    status.text = if (result.reason == "free_limit") getString(R.string.image_free_limit)
                        else getString(R.string.image_failed, result.status)
                }
            }
        }
    }

    private fun saveImage() {
        val bytes = imageBytes ?: return
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, R.string.image_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val name = "Nova_$stamp." + when (imageMime) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    "image/svg+xml" -> "svg"
                    else -> "jpg"
                }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, imageMime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nova")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
                try {
                    contentResolver.openOutputStream(target)?.use { it.write(bytes) } ?: throw java.io.IOException("open")
                    val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    contentResolver.update(target, ready, null, null)
                    target
                } catch (_: Exception) {
                    contentResolver.delete(target, null, null)
                    null
                }
            }
            Toast.makeText(this@ImageStudioActivity, if (uri != null) R.string.image_saved else R.string.image_save_failed, Toast.LENGTH_LONG).show()
        }
    }
}
