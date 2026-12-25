package {{PACKAGE}}

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment

/** صفحهٔ «درباره». */
class AboutFragment : Fragment(R.layout.fragment_about) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        view.findViewById<TextView>(R.id.version).text = getString(R.string.about_version, version)
    }
}
