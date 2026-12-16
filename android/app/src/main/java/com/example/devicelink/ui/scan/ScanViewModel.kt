package com.example.devicelink.ui.scan

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.devicelink.ble.BleScanner

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    private val scanner = BleScanner(application)

    val devices = scanner.devices
    val isScanning = scanner.isScanning
    val errorMessage = scanner.errorMessage
    val bluetoothEnabled = scanner.bluetoothEnabled

    fun startScan(): String? = scanner.startScan()

    fun stopScan() = scanner.stopScan()

    fun clearError() = scanner.clearError()

    override fun onCleared() {
        scanner.close()
    }
}
