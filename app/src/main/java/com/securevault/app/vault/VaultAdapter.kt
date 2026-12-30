package com.securevault.app.vault

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.securevault.app.R
import com.securevault.app.databinding.ItemVaultFileBinding
import com.securevault.app.util.Formats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VaultAdapter(
    private val onOpen: (VaultItem) -> Unit,
    private val onExport: (VaultItem) -> Unit,
    private val onDelete: (VaultItem) -> Unit,
    private val onSend: (VaultItem) -> Unit
) : ListAdapter<VaultItem, VaultAdapter.Holder>(Diff) {

    object Diff : DiffUtil.ItemCallback<VaultItem>() {
        override fun areItemsTheSame(oldItem: VaultItem, newItem: VaultItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: VaultItem, newItem: VaultItem) = oldItem == newItem
    }

    class Holder(val binding: ItemVaultFileBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemVaultFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val context = holder.binding.root.context
        val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(item.addedAt))

        holder.binding.nameView.text = item.displayName
        holder.binding.metaView.text = context.getString(
            R.string.vault_meta,
            Formats.size(item.sizeBytes),
            date
        )
        holder.binding.openButton.setOnClickListener { onOpen(item) }
        holder.binding.exportButton.setOnClickListener { onExport(item) }
        holder.binding.deleteButton.setOnClickListener { onDelete(item) }
        holder.binding.sendButton.setOnClickListener { onSend(item) }
        holder.binding.root.setOnClickListener { onOpen(item) }
    }
}
