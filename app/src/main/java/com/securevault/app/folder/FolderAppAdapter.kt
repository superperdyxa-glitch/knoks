package com.securevault.app.folder

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.securevault.app.databinding.ItemFolderAppBinding

class FolderAppAdapter(
    private val onClick: (FolderApp) -> Unit,
    private val onLongClick: (FolderApp) -> Unit
) : ListAdapter<FolderApp, FolderAppAdapter.Holder>(Diff) {

    object Diff : DiffUtil.ItemCallback<FolderApp>() {
        override fun areItemsTheSame(oldItem: FolderApp, newItem: FolderApp) =
            oldItem.packageName == newItem.packageName

        override fun areContentsTheSame(oldItem: FolderApp, newItem: FolderApp) =
            oldItem.packageName == newItem.packageName && oldItem.label == newItem.label
    }

    class Holder(val binding: ItemFolderAppBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemFolderAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = getItem(position)
        holder.binding.iconView.setImageDrawable(app.icon)
        holder.binding.labelView.text = app.label
        holder.binding.root.setOnClickListener { onClick(app) }
        holder.binding.root.setOnLongClickListener {
            onLongClick(app)
            true
        }
    }
}
