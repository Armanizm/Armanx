package {{PACKAGE}}

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment

/** صفحهٔ «فهرست»: یک فهرست ساده با جستجو. داده‌ها از strings.xml (sample_items) می‌آیند. */
class ListFragment : Fragment(R.layout.fragment_list) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val all = resources.getStringArray(R.array.sample_items).toList()
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1, ArrayList(all))
        val list = view.findViewById<ListView>(R.id.list)
        val empty = view.findViewById<TextView>(R.id.empty)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            Toast.makeText(requireContext(), adapter.getItem(pos), Toast.LENGTH_SHORT).show()
        }
        view.findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                adapter.clear()
                adapter.addAll(all.filter { it.contains(q, ignoreCase = true) })
                empty.visibility = if (adapter.isEmpty) View.VISIBLE else View.GONE
            }
        })
    }
}
