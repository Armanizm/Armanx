package {{PACKAGE}}

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/** ردیف‌های فهرست: تیک «انجام شد»، متن (خط‌خورده اگر انجام شده)، لمس = ویرایش، لمس طولانی = حذف. */
class NotesAdapter(
    private val onClick: (Note) -> Unit,
    private val onLongClick: (Note) -> Unit,
    private val onDone: (Note, Boolean) -> Unit,
) : ListAdapter<Note, NotesAdapter.Holder>(DIFF) {

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val done: CheckBox = v.findViewById(R.id.done)
        val text: TextView = v.findViewById(R.id.text)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_note, parent, false))

    override fun onBindViewHolder(h: Holder, position: Int) {
        val n = getItem(position)
        h.text.text = n.text
        h.text.paintFlags = if (n.done) h.text.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else h.text.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        h.text.alpha = if (n.done) 0.55f else 1f
        h.done.setOnCheckedChangeListener(null)
        h.done.isChecked = n.done
        h.done.setOnCheckedChangeListener { _, checked -> onDone(n, checked) }
        h.itemView.setOnClickListener { onClick(n) }
        h.itemView.setOnLongClickListener { onLongClick(n); true }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Note>() {
            override fun areItemsTheSame(a: Note, b: Note) = a.id == b.id
            override fun areContentsTheSame(a: Note, b: Note) = a == b
        }
    }
}
