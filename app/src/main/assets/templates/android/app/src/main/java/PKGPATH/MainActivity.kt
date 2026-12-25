package {{PACKAGE}}

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.NumberFormat
import java.util.Locale

/** صفحهٔ اصلی: یک شمارنده‌ی ساده تا ببینید اپ کار می‌کند. */
class MainActivity : AppCompatActivity() {
    private var count = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        count = savedInstanceState?.getInt(KEY_COUNT) ?: 0

        val counter = findViewById<TextView>(R.id.counter)
        val digits = NumberFormat.getInstance(Locale("fa"))
        fun show() { counter.text = getString(R.string.counter, digits.format(count)) }
        show()

        findViewById<Button>(R.id.tap).setOnClickListener { count++; show() }
        findViewById<Button>(R.id.reset).setOnClickListener { count = 0; show() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_COUNT, count)
    }

    private companion object {
        const val KEY_COUNT = "count"
    }
}
