package {{PACKAGE}}

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * صفحهٔ اصلی: نوار بالا + نوار پایین. هر دکمهٔ نوار پایین یک Fragment را نشان می‌دهد (بدون کتابخانهٔ Navigation؛
 * فقط FragmentManager). Fragmentها با برچسب نگه داشته می‌شوند تا با چرخش صفحه از نو ساخته نشوند.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var nav: BottomNavigationView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))

        nav = findViewById(R.id.bottom_nav)
        nav.setOnItemSelectedListener { item -> show(item.itemId); true }
        nav.setOnItemReselectedListener { } // همان صفحه: کاری نکن
        if (savedInstanceState == null) nav.selectedItemId = R.id.nav_home
    }

    /** از صفحه‌های دیگر هم صدا زده می‌شود (مثلاً دکمهٔ «برو به فهرست»). */
    fun open(itemId: Int) { nav.selectedItemId = itemId }

    private fun show(itemId: Int) {
        val tag = when (itemId) {
            R.id.nav_list -> "list"
            R.id.nav_about -> "about"
            else -> "home"
        }
        val fm = supportFragmentManager
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        for (f in fm.fragments) if (f.tag != tag) tx.hide(f)
        val existing = fm.findFragmentByTag(tag)
        if (existing != null) tx.show(existing) else tx.add(R.id.content, create(tag), tag)
        tx.commit()
        supportActionBar?.title = nav.menu.findItem(itemId).title
    }

    private fun create(tag: String): Fragment = when (tag) {
        "list" -> ListFragment()
        "about" -> AboutFragment()
        else -> HomeFragment()
    }
}
