package com.nulldnx.pdf

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.pdf.databinding.ItemRecentDocBinding

class RecentDocsAdapter(
    private var items: List<RecentDoc>,
    private val onDocClick: (RecentDoc) -> Unit,
    private val onRemoveClick: (RecentDoc) -> Unit
) : RecyclerView.Adapter<RecentDocsAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemRecentDocBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecentDocBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val binding = holder.binding

        binding.tvDocTitle.text = item.fileName
        val progressText = if (item.totalPages > 0) {
            "Pág. ${item.lastPageRead} de ${item.totalPages} (${item.progressPercent}%)"
        } else {
            "Pág. ${item.lastPageRead}"
        }
        val sizeText = if (item.formattedSize.isNotEmpty()) " · ${item.formattedSize}" else ""
        binding.tvDocProgress.text = "$progressText$sizeText"

        val timeSpan = DateUtils.getRelativeTimeSpanString(
            item.lastOpenedTimestamp,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        )
        binding.tvDocTimestamp.text = "Leído $timeSpan"

        binding.root.setOnClickListener { onDocClick(item) }
        binding.btnRemoveRecent.setOnClickListener { onRemoveClick(item) }
    }

    override fun getItemCount(): Int = items.size

    fun updateData(newItems: List<RecentDoc>) {
        items = newItems
        notifyDataSetChanged()
    }
}
