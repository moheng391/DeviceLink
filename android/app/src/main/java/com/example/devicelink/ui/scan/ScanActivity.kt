package com.example.devicelink.ui.scan

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.devicelink.R
import com.example.devicelink.databinding.ActivityScanBinding
import com.example.devicelink.ui.applySystemBarInsets
import com.example.devicelink.ui.device.DeviceActivity
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class ScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityScanBinding
    private val viewModel: ScanViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.isNotEmpty() && result.values.all { it }) {
            startScanFlow()
        } else {
            Toast.makeText(this, R.string.permission_required, Toast.LENGTH_SHORT).show()
        }
    }

    private val bluetoothEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            startScanNow()
        } else {
            Toast.makeText(this, R.string.bluetooth_off, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()

        val adapter = DeviceListAdapter { device ->
            viewModel.stopScan()
            startActivity(
                Intent(this, DeviceActivity::class.java)
                    .putExtra(DeviceActivity.EXTRA_ADDRESS, device.address)
                    .putExtra(DeviceActivity.EXTRA_NAME, device.name),
            )
        }
        binding.recyclerView.adapter = adapter
        binding.btnScan.setOnClickListener {
            if (viewModel.isScanning.value) {
                viewModel.stopScan()
            } else {
                startScanFlow()
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.devices,
                        viewModel.bluetoothEnabled,
                    ) { devices, enabled -> devices to enabled }.collect { (devices, enabled) ->
                        adapter.submitList(devices)
                        binding.tvEmpty.isVisible = devices.isEmpty()
                        binding.tvEmpty.text = getString(
                            if (enabled) {
                                R.string.scan_empty
                            } else {
                                R.string.scan_empty_bluetooth_off
                            },
                        )
                    }
                }
                launch {
                    combine(
                        viewModel.isScanning,
                        viewModel.bluetoothEnabled,
                    ) { scanning, enabled -> scanning to enabled }
                        .collect { (scanning, enabled) ->
                        binding.btnScan.text = getString(
                            if (scanning) R.string.scan_stop else R.string.scan_start,
                        )
                        binding.tvScanState.text = getString(
                            when {
                                scanning -> R.string.scan_scanning
                                !enabled -> R.string.scan_bluetooth_off
                                else -> R.string.scan_idle
                            },
                        )
                    }
                }
                launch {
                    viewModel.errorMessage.collect { message ->
                        if (message != null) {
                            Toast.makeText(this@ScanActivity, message, Toast.LENGTH_SHORT).show()
                            viewModel.clearError()
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.stopScan()
    }

    private fun startScanFlow() {
        if (!hasRequiredPermissions()) {
            permissionLauncher.launch(requiredPermissions())
            return
        }

        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null) {
            Toast.makeText(this, R.string.bluetooth_unsupported, Toast.LENGTH_SHORT).show()
            return
        }

        if (!adapter.isEnabled) {
            try {
                bluetoothEnableLauncher.launch(
                    Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                )
            } catch (_: SecurityException) {
                Toast.makeText(this, R.string.permission_required, Toast.LENGTH_SHORT).show()
            }
            return
        }

        startScanNow()
    }

    private fun startScanNow() {
        val error = viewModel.startScan()
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun hasRequiredPermissions(): Boolean {
        return requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(this, permission) ==
                PackageManager.PERMISSION_GRANTED
        }
    }
}
