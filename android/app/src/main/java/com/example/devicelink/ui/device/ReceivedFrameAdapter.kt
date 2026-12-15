package com.example.devicelink.ui.device

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.devicelink.R
import com.example.devicelink.databinding.ItemFrameBinding

class ReceivedFrameAdapter :
    ListAdapter<ReceivedFrame, ReceivedFrameAdapter.FrameViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameViewHolder {
        val binding = ItemFrameBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return FrameViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FrameViewHolder, position: Int) {
        holder.bind(currentList[position])
    }

    inner class FrameViewHolder(
        private val binding: ItemFrameBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ReceivedFrame) {
            val context = binding.root.context
            binding.tvFrameTime.text = item.time
            binding.tvFrameSequence.text =
                context.getString(R.string.frame_sequence, item.sequence)
            binding.tvFrameValue.text =
                context.getString(R.string.frame_value, item.value)
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<ReceivedFrame>() {
            override fun areItemsTheSame(
                oldItem: ReceivedFrame,
                newItem: ReceivedFrame,
            ): Boolean = oldItem.id == newItem.id

            override fun areContentsTheSame(
                oldItem: ReceivedFrame,
                newItem: ReceivedFrame,
            ): Boolean = oldItem == newItem
        }
    }
}
