package com.example.devicelink.ui.scan

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.devicelink.ble.BleDeviceInfo
import com.example.devicelink.databinding.ItemDeviceBinding

class DeviceListAdapter(
    private val onClick: (BleDeviceInfo) -> Unit,
) : ListAdapter<BleDeviceInfo, DeviceListAdapter.DeviceViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceViewHolder {
        val binding = ItemDeviceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return DeviceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int) {
        holder.bind(currentList[position])
    }

    inner class DeviceViewHolder(
        private val binding: ItemDeviceBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: BleDeviceInfo) {
            binding.tvName.text = item.name
            binding.tvAddress.text = item.address
            binding.tvRssi.text = "RSSI ${item.rssi} dBm"
            binding.root.setOnClickListener { onClick(item) }
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<BleDeviceInfo>() {
            override fun areItemsTheSame(
                oldItem: BleDeviceInfo,
                newItem: BleDeviceInfo,
            ): Boolean = oldItem.address == newItem.address

            override fun areContentsTheSame(
                oldItem: BleDeviceInfo,
                newItem: BleDeviceInfo,
            ): Boolean = oldItem == newItem
        }
    }
}
