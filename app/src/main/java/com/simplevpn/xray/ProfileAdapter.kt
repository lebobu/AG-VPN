package com.simplevpn.xray

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.simplevpn.xray.databinding.ItemProfileBinding

class ProfileAdapter(
    private val onSelect: (VlessProfile) -> Unit,
    private val onPing: (VlessProfile) -> Unit,
    private val onDelete: (VlessProfile) -> Unit
) : ListAdapter<VlessProfile, ProfileAdapter.ProfileViewHolder>(DiffCallback) {

    private var selectedId: String? = null
    private var activeConnectedId: String? = null
    private var pingingIds: Set<String> = emptySet()

    fun updateMeta(selectedId: String?, activeConnectedId: String?, pingingIds: Set<String>) {
        this.selectedId = selectedId
        this.activeConnectedId = activeConnectedId
        this.pingingIds = pingingIds
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProfileViewHolder {
        val binding = ItemProfileBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ProfileViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ProfileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ProfileViewHolder(
        private val binding: ItemProfileBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(profile: VlessProfile) {
            val ctx = binding.root.context
            val isSelected = profile.id == selectedId
            val isConnected = profile.id == activeConnectedId
            val isPinging = profile.id in pingingIds

            binding.tvName.text = profile.displayName
            binding.tvHost.text = "${profile.address}:${profile.port}"
            binding.tvBadge.text = profile.protocolBadge

            val strokeColor = when {
                isConnected -> ContextCompat.getColor(ctx, R.color.state_connected)
                isSelected -> ContextCompat.getColor(ctx, R.color.accent_blue)
                else -> ContextCompat.getColor(ctx, R.color.stroke_subtle)
            }
            binding.cardProfile.strokeColor = strokeColor
            binding.cardProfile.strokeWidth = if (isSelected || isConnected) 3 else 2

            binding.selectionIndicator.visibility = if (isSelected || isConnected) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
            binding.selectionIndicator.setBackgroundColor(strokeColor)

            val latency = profile.latencyMs
            if (latency != null) {
                binding.tvLatency.visibility = View.VISIBLE
                if (latency >= 0) {
                    binding.tvLatency.text = "$latency мс"
                    val colorRes = when {
                        latency < 200 -> R.color.state_connected
                        latency < 500 -> R.color.state_connecting
                        else -> R.color.state_error
                    }
                    binding.tvLatency.setTextColor(ContextCompat.getColor(ctx, colorRes))
                } else {
                    binding.tvLatency.text = "Таймаут"
                    binding.tvLatency.setTextColor(ContextCompat.getColor(ctx, R.color.state_error))
                }
            } else {
                binding.tvLatency.visibility = View.GONE
            }

            binding.btnPing.visibility = if (isPinging) View.INVISIBLE else View.VISIBLE
            binding.progressPing.visibility = if (isPinging) View.VISIBLE else View.GONE

            binding.cardProfile.setOnClickListener { onSelect(profile) }
            binding.btnPing.setOnClickListener { onPing(profile) }
            binding.btnDelete.setOnClickListener { onDelete(profile) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VlessProfile>() {
        override fun areItemsTheSame(oldItem: VlessProfile, newItem: VlessProfile): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: VlessProfile, newItem: VlessProfile): Boolean {
            return oldItem == newItem
        }
    }
}
