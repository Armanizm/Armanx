package {{PACKAGE}}

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager

/** کلیدهای res/xml/preferences.xml و خواندن مقدارها. */
object Prefs {
    const val THEME = "theme"
    const val NAME = "name"
    const val TEXT_SIZE = "text_size"

    private fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    fun theme(c: Context): String = sp(c).getString(THEME, "system") ?: "system"
    fun name(c: Context): String = sp(c).getString(NAME, "")?.trim().orEmpty()
    fun textSize(c: Context): Float = sp(c).getString(TEXT_SIZE, "18")?.toFloatOrNull() ?: 18f

    /** light / dark / system → AppCompatDelegate. صفحه‌های باز خودشان دوباره ساخته می‌شوند. */
    fun applyTheme(value: String) {
        AppCompatDelegate.setDefaultNightMode(
            when (value) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
