package {{PACKAGE}}

import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.fragment.app.Fragment

/** صفحهٔ «خانه». */
class HomeFragment : Fragment(R.layout.fragment_home) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<Button>(R.id.go_list).setOnClickListener {
            (activity as? MainActivity)?.open(R.id.nav_list)
        }
    }
}
