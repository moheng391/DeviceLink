package com.example.devicelink.ble

import com.example.devicelink.protocol.Frame

sealed interface BleEvent {
    data class FrameReceived(val frame: Frame) : BleEvent
    data class Info(val message: String) : BleEvent
    data class Error(val message: String) : BleEvent
}
