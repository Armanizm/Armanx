package {{PACKAGE}}

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.text.NumberFormat
import java.util.Locale

/** فهرست یادداشت‌ها/کارها. همه‌چیز در NotesDb ذخیره می‌شود و با بستن و باز کردن اپ می‌ماند. */
class MainActivity : AppCompatActivity() {
    private lateinit var db: NotesDb
    private lateinit var adapter: NotesAdapter
    private lateinit var empty: TextView
    private val digits = NumberFormat.getInstance(Locale("fa"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))
        db = NotesDb(this)
        empty = findViewById(R.id.empty)

        adapter = NotesAdapter(
            onClick = { edit(it) },
            onLongClick = { confirmDelete(it) },
            onDone = { n, done -> db.setDone(n.id, done); reload() },
        )
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        // کشیدن ردیف به کنار = حذف (با تأیید؛ با «انصراف» ردیف برمی‌گردد)
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START or ItemTouchHelper.END) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                confirmDelete(adapter.currentList[pos]) { adapter.notifyItemChanged(pos) }
            }
        }).attachToRecyclerView(list)

        findViewById<FloatingActionButton>(R.id.add).setOnClickListener { edit(null) }
        reload()
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun reload() {
        val notes = db.all()
        adapter.submitList(notes)
        empty.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
        supportActionBar?.subtitle = if (notes.isEmpty()) null
        else getString(R.string.count, digits.format(notes.size), digits.format(notes.count { it.done }))
    }

    /** note == null: یادداشت تازه. */
    private fun edit(note: Note?) {
        val view = layoutInflater.inflate(R.layout.dialog_note, null)
        val input = view.findViewById<EditText>(R.id.input)
        input.setText(note?.text.orEmpty())
        input.setSelection(input.text.length)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (note == null) R.string.new_note else R.string.edit_note)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    if (note == null) db.add(text) else db.setText(note.id, text)
                    reload()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    private fun confirmDelete(note: Note, onCancel: () -> Unit = {}) {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.delete_q)
            .setPositiveButton(R.string.delete) { _, _ -> db.delete(note.id); reload() }
            .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }
}
