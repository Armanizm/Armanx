package {{PACKAGE}}

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** صفحهٔ اصلی: خوشامد با نام و اندازهٔ متنی که در تنظیمات انتخاب شده. */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))
        findViewById<Button>(R.id.open_settings).setOnClickListener { openSettings() }
    }

    override fun onResume() {
        super.onResume()
        // پس از برگشت از تنظیمات، مقدارهای تازه را نشان بده
        val name = Prefs.name(this)
        val size = Prefs.textSize(this)
        findViewById<TextView>(R.id.hello).apply {
            text = if (name.isEmpty()) getString(R.string.hello_anon) else getString(R.string.hello_name, name)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size + 6)
        }
        findViewById<TextView>(R.id.body).setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_settings) { openSettings(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))
}
