package com.example.devicelink.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelUuid
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

class BleScanner(context: Context) {

    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private val _devices = MutableStateFlow<List<BleDeviceInfo>>(emptyList())
    val devices: StateFlow<List<BleDeviceInfo>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _bluetoothEnabled = MutableStateFlow(isBluetoothEnabledNow())
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val foundDevices = ConcurrentHashMap<String, BleDeviceInfo>()
    private var lastPublishAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scanRetryCount = 0
    private var retryRunnable: Runnable? = null

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    _bluetoothEnabled.value = true
                    _errorMessage.value = null
                    // 清理蓝牙重启前可能残留的扫描状态。
                    stopScan()
                }

                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> {
                    _bluetoothEnabled.value = false
                    stopScan()
                    clearDevices()
                    _errorMessage.value = null
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            appContext,
            bluetoothStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val scanResult = result ?: return
            val device = scanResult.device
            val name = try {
                device.name
            } catch (_: SecurityException) {
                null
            } ?: scanResult.scanRecord?.deviceName ?: "未知设备"

            foundDevices[device.address] = BleDeviceInfo(
                name = name,
                address = device.address,
                rssi = scanResult.rssi,
            )

            val now = SystemClock.elapsedRealtime()
            if (now - lastPublishAt >= PUBLISH_INTERVAL_MS) {
                lastPublishAt = now
                publish()
            }
        }

        override fun onScanFailed(errorCode: Int) {
            if (!_isScanning.value) {
                Log.w(TAG, "Scan failed after scan stopped: $errorCode")
                return
            }
            _isScanning.value = false
            Log.e(TAG, "Scan failed: $errorCode")

            val retryable =
                errorCode == ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES ||
                    errorCode == ScanCallback.SCAN_FAILED_INTERNAL_ERROR
            if (retryable && scanRetryCount < MAX_SCAN_RETRIES && isBluetoothEnabledNow()) {
                scanRetryCount++
                _errorMessage.value = "扫描启动失败，正在重试…"
                val retry = Runnable {
                    retryRunnable = null
                    if (isBluetoothEnabledNow() && !_isScanning.value) {
                        val error = startScanInternal()
                        if (error != null) {
                            _errorMessage.value = error
                        }
                    }
                }
                retryRunnable = retry
                mainHandler.postDelayed(retry, SCAN_RETRY_DELAY_MS)
                return
            }
            _errorMessage.value = "扫描失败（$errorCode）"
        }
    }

    fun startScan(): String? {
        scanRetryCount = 0
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
        return startScanInternal()
    }

    private fun startScanInternal(): String? {
        val adapter = manager.adapter ?: return "此设备不支持 BLE"
        if (!adapter.isEnabled) return "请先开启蓝牙"
        if (_isScanning.value) return null

        val scanner = adapter.bluetoothLeScanner ?: return "无法获取 BLE 扫描器"
        foundDevices.clear()
        _devices.value = emptyList()
        _errorMessage.value = null
        lastPublishAt = 0L

        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
                .build(),
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            scanner.startScan(filters, settings, scanCallback)
            _isScanning.value = true
            null
        } catch (_: SecurityException) {
            "缺少蓝牙扫描权限"
        }
    }

    fun stopScan() {
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
        try {
            manager.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
            Log.w(TAG, "missing Bluetooth scan permission while stopping")
        } catch (e: Exception) {
            Log.w(TAG, "stopScan failed", e)
        } finally {
            _isScanning.value = false
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun close() {
        stopScan()
        runCatching { appContext.unregisterReceiver(bluetoothStateReceiver) }
    }

    private fun clearDevices() {
        foundDevices.clear()
        lastPublishAt = 0L
        _devices.value = emptyList()
    }

    private fun isBluetoothEnabledNow(): Boolean {
        return try {
            manager.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun publish() {
        _devices.value = foundDevices.values.sortedWith(
            compareByDescending<BleDeviceInfo> { it.rssi }.thenBy { it.address },
        )
    }

    private companion object {
        const val TAG = "BleScanner"
        const val PUBLISH_INTERVAL_MS = 250L
        const val MAX_SCAN_RETRIES = 1
        const val SCAN_RETRY_DELAY_MS = 700L
    }
}
