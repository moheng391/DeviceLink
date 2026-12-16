package com.example.devicelink.ui.device

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.devicelink.R
import com.example.devicelink.ble.ConnectionState
import com.example.devicelink.databinding.ActivityDeviceBinding
import com.example.devicelink.protocol.Protocol
import com.example.devicelink.ui.applySystemBarInsets
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class DeviceActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceBinding
    private val viewModel: DeviceViewModel by viewModels()
    private val frameAdapter = ReceivedFrameAdapter()
    private var lastTopRecordId: Long? = null
    private val bluetoothEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            viewModel.connect()
        } else {
            Toast.makeText(this, R.string.bluetooth_off, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityDeviceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()

        val address = intent.getStringExtra(EXTRA_ADDRESS)
        val name = intent.getStringExtra(EXTRA_NAME) ?: address
        if (address.isNullOrBlank()) {
            finish()
            return
        }

        binding.toolbar.title = name
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvFrames.layoutManager = LinearLayoutManager(this)
        binding.rvFrames.adapter = frameAdapter

        binding.btnSetInterval.setOnClickListener {
            val interval = binding.etInterval.text?.toString()?.toIntOrNull()
            if (interval == null ||
                interval !in Protocol.MIN_INTERVAL_MS..Protocol.MAX_INTERVAL_MS
            ) {
                Toast.makeText(this, R.string.interval_invalid, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            viewModel.setInterval(interval)
        }
        binding.btnRequestOnce.setOnClickListener { viewModel.requestOnce() }
        binding.btnConnection.setOnClickListener {
            if (viewModel.uiState.value.connectionState == ConnectionState.DISCONNECTED) {
                val adapter =
                    (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                if (adapter == null) {
                    Toast.makeText(this, R.string.bluetooth_unsupported, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!adapter.isEnabled) {
                    try {
                        bluetoothEnableLauncher.launch(
                            Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                        )
                    } catch (_: SecurityException) {
                        Toast.makeText(
                            this,
                            R.string.permission_required,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    return@setOnClickListener
                }
                viewModel.connect()
            } else {
                viewModel.disconnect()
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state -> render(state) }
            }
        }
        viewModel.setAddress(address)
    }

    private fun render(state: DeviceUiState) {
        val ready = state.connectionState == ConnectionState.READY
        binding.tvState.text = getString(
            R.string.device_state_prefix,
            connectionStateLabel(state.connectionState),
        )
        binding.tvFirmware.text = getString(
            R.string.device_firmware,
            state.firmwareVersion ?: "-",
        )
        binding.tvCurrentInterval.text = getString(
            R.string.device_current_interval,
            state.currentIntervalMs?.toString() ?: "--",
        )
        binding.tvValue.text = state.currentValue?.toString()
            ?: getString(R.string.device_value_placeholder)
        binding.tvSequence.text = getString(
            R.string.device_sequence,
            state.lastSequence?.toString() ?: "--",
        )
        binding.waveform.setSamples(state.samples)
        frameAdapter.submitList(state.records)
        val newestId = state.records.firstOrNull()?.id
        if (newestId != null && newestId != lastTopRecordId) {
            lastTopRecordId = newestId
            // 新数据是插到列表头部；如果不回到顶部，RecyclerView 会维持旧滚动锚点，
            // 用户看到的仍然是很早的几帧，而不是最新数据。
            binding.rvFrames.scrollToPosition(0)
        }
        binding.tvMessage.text = state.message
        binding.btnSetInterval.isEnabled = ready
        binding.btnRequestOnce.isEnabled = ready
        binding.btnConnection.text = getString(
            when (state.connectionState) {
                ConnectionState.DISCONNECTED -> R.string.device_connect
                ConnectionState.CONNECTING,
                ConnectionState.DISCOVERING -> R.string.device_cancel_connect
                ConnectionState.READY -> R.string.device_disconnect
                ConnectionState.RECONNECTING -> R.string.device_stop_reconnect
            },
        )
    }

    private fun connectionStateLabel(state: ConnectionState): String {
        return getString(
            when (state) {
                ConnectionState.DISCONNECTED -> R.string.state_disconnected
                ConnectionState.CONNECTING -> R.string.state_connecting
                ConnectionState.DISCOVERING -> R.string.state_discovering
                ConnectionState.READY -> R.string.state_ready
                ConnectionState.RECONNECTING -> R.string.state_reconnecting
            },
        )
    }

    companion object {
        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_NAME = "extra_name"
    }
}
