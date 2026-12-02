package com.smartiptv.multiplayer.ui.common

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.health.HealthStatus

/** Row data shown by [RowAdapter] (channels, stations, episodes, favourites, programmes...). */
data class Row(
    val key: String,
    val title: String,
    val subtitle: String = "",
    val image: String = "",
    val number: String = "",
    val badge: String = "",
    val payload: Any? = null,
    /** Last known stream health; null = not checked (no dot). */
    val health: HealthStatus? = null,
)

class RowAdapter(
    private val onClick: (Row) -> Unit,
    private val onFocus: ((Row) -> Unit)? = null,
    private val onLongClick: ((Row) -> Unit)? = null,
    private val layout: Int = R.layout.item_row,
) : ListAdapter<Row, RowAdapter.VH>(DIFF) {
    var selectedKey: String? = null
        set(v) { val old = field; field = v; currentList.forEachIndexed { i, r -> if (r.key == old || r.key == v) notifyItemChanged(i) } }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.title)
        val subtitle: TextView? = v.findViewById(R.id.subtitle)
        val number: TextView? = v.findViewById(R.id.number)
        val badge: TextView? = v.findViewById(R.id.badge)
        val health: TextView? = v.findViewById(R.id.health)
        val image: ImageView? = v.findViewById(R.id.logo) ?: v.findViewById(R.id.poster)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = getItem(position)
        h.title.text = r.title
        h.subtitle?.apply { text = r.subtitle; visibility = if (r.subtitle.isEmpty()) View.GONE else View.VISIBLE }
        h.number?.apply { text = r.number; visibility = if (r.number.isEmpty()) View.GONE else View.VISIBLE }
        h.badge?.apply { text = r.badge; visibility = if (r.badge.isEmpty()) View.GONE else View.VISIBLE }
        h.image?.let { Images.load(it, r.image, r.title) }
        h.health?.apply {
            val st = r.health
            visibility = if (st == null) View.GONE else View.VISIBLE
            if (st != null) { setTextColor(HealthUi.color(context, st)); contentDescription = HealthUi.label(context, st) }
        }
        h.itemView.isSelected = r.key == selectedKey
        h.itemView.setOnClickListener { onClick(r) }
        h.itemView.setOnLongClickListener { onLongClick?.invoke(r); onLongClick != null }
        h.itemView.setOnFocusChangeListener { _, f -> if (f) onFocus?.invoke(r) }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}

/** Horizontal/vertical chips (categories, seasons, days). */
class ChipAdapter(private val onPick: (Int, String) -> Unit) : RecyclerView.Adapter<ChipAdapter.VH>() {
    var items: List<String> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }
    var selected = 0
        set(v) { val o = field; field = v; notifyItemChanged(o); notifyItemChanged(v) }

    class VH(val t: TextView) : RecyclerView.ViewHolder(t)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_chip, parent, false) as TextView)

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        h.t.text = items[position]
        h.t.isSelected = position == selected
        h.t.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) { selected = p; onPick(p, items[p]) }
        }
    }
}
