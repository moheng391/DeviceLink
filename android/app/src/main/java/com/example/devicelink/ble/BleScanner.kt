package com.example.devicelink.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

class BleScanner(context: Context) {

    private val manager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private val _devices = MutableStateFlow<List<BleDeviceInfo>>(emptyList())
    val devices: StateFlow<List<BleDeviceInfo>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val foundDevices = ConcurrentHashMap<String, BleDeviceInfo>()
    private var lastPublishAt = 0L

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
            _isScanning.value = false
            _errorMessage.value = "扫描失败（$errorCode）"
            Log.e(TAG, "Scan failed: $errorCode")
        }
    }

    fun startScan(): String? {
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
        if (!_isScanning.value) return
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

    private fun publish() {
        _devices.value = foundDevices.values.sortedWith(
            compareByDescending<BleDeviceInfo> { it.rssi }.thenBy { it.address },
        )
    }

    private companion object {
        const val TAG = "BleScanner"
        const val PUBLISH_INTERVAL_MS = 250L
    }
}
