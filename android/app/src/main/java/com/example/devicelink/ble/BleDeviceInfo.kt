package com.example.devicelink.ble

data class BleDeviceInfo(
    val name: String,
    val address: String,
    val rssi: Int,
)
