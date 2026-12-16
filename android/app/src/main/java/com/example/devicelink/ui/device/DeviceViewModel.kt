package com.example.devicelink.ui.device

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.devicelink.ble.BleClient
import com.example.devicelink.ble.BleEvent
import com.example.devicelink.ble.ConnectionState
import com.example.devicelink.protocol.Frame
import com.example.devicelink.protocol.FrameCodec
import com.example.devicelink.protocol.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ReceivedFrame(
    val id: Long,
    val time: String,
    val sequence: Int,
    val value: Int,
)

data class DeviceUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val firmwareVersion: String? = null,
    val currentIntervalMs: Int? = null,
    val currentValue: Int? = null,
    val lastSequence: Int? = null,
    val samples: List<Int> = emptyList(),
    val records: List<ReceivedFrame> = emptyList(),
    val message: String = "",
)

class DeviceViewModel(application: Application) : AndroidViewModel(application) {

    private val client = BleClient(application)
    private var currentAddress: String? = null
    private var nextRecordId = 0L
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _uiState = MutableStateFlow(DeviceUiState())
    val uiState: StateFlow<DeviceUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            var previousState = ConnectionState.DISCONNECTED
            client.connectionState.collect { state ->
                val stateMessage = when (state) {
                    ConnectionState.CONNECTING -> "正在连接…"
                    ConnectionState.DISCOVERING -> "正在发现服务…"
                    ConnectionState.RECONNECTING -> "连接已断开，正在重连…"
                    ConnectionState.DISCONNECTED -> if (client.bluetoothEnabled.value) {
                        "未连接，点击“连接”"
                    } else {
                        "手机蓝牙已关闭，请先打开蓝牙"
                    }
                    ConnectionState.READY -> _uiState.value.message
                }
                _uiState.value = _uiState.value.copy(
                    connectionState = state,
                    currentIntervalMs = if (state == ConnectionState.READY) {
                        _uiState.value.currentIntervalMs
                    } else {
                        null
                    },
                    message = stateMessage,
                )
                if (state == ConnectionState.READY && previousState != ConnectionState.READY) {
                    viewModelScope.launch {
                        client.queryInterval().onFailure { error ->
                            if (_uiState.value.connectionState == ConnectionState.READY) {
                                _uiState.value = _uiState.value.copy(
                                    message = "读取设备间隔失败：${error.message ?: "未知错误"}",
                                )
                            }
                        }
                    }
                }
                previousState = state
            }
        }
        viewModelScope.launch {
            client.firmwareVersion.collect { version ->
                _uiState.value = _uiState.value.copy(firmwareVersion = version)
            }
        }
        viewModelScope.launch {
            client.events.collect { event -> handleEvent(event) }
        }
        viewModelScope.launch {
            var previousEnabled = client.bluetoothEnabled.value
            client.bluetoothEnabled.collect { enabled ->
                when {
                    !enabled -> {
                        _uiState.value = _uiState.value.copy(
                            message = "手机蓝牙已关闭，请先打开蓝牙",
                        )
                    }

                    !previousEnabled &&
                        _uiState.value.connectionState == ConnectionState.DISCONNECTED -> {
                        _uiState.value = _uiState.value.copy(
                            message = "手机蓝牙已打开，点击“连接”",
                        )
                    }
                }
                previousEnabled = enabled
            }
        }
    }

    fun setAddress(address: String) {
        if (currentAddress == address) return
        if (_uiState.value.connectionState != ConnectionState.DISCONNECTED) {
            client.disconnect()
        }
        currentAddress = address
    }

    fun connect() {
        val address = currentAddress ?: return
        if (client.connectionState.value != ConnectionState.DISCONNECTED) return
        client.connect(address)
    }

    fun setInterval(intervalMs: Int) {
        if (intervalMs !in Protocol.MIN_INTERVAL_MS..Protocol.MAX_INTERVAL_MS) {
            _uiState.value = _uiState.value.copy(
                message = "间隔需在 100–5000 ms 之间",
            )
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(message = "正在发送间隔命令…")
            val result = client.setInterval(intervalMs)
            if (result.isSuccess) {
                // ACK 可能在写回调返回前就到达；只有提示还停留在“正在发送”时才更新，
                // 避免把已经到达的 ACK 提示覆盖掉。
                if (_uiState.value.message == "正在发送间隔命令…") {
                    _uiState.value = _uiState.value.copy(message = "间隔命令已发送，等待设备确认…")
                }
            } else {
                _uiState.value = _uiState.value.copy(
                    message = "发送失败：${result.exceptionOrNull()?.message ?: "未知错误"}",
                )
            }
        }
    }

    fun requestOnce() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(message = "正在请求一帧数据…")
            val result = client.requestOnce()
            if (result.isSuccess) {
                // DATA 帧也可能先于写回调到达；不要覆盖“已收到一帧数据”。
                if (_uiState.value.message == "正在请求一帧数据…") {
                    _uiState.value = _uiState.value.copy(message = "读取请求已发送，等待设备返回数据…")
                }
            } else {
                _uiState.value = _uiState.value.copy(
                    message = "请求失败：${result.exceptionOrNull()?.message ?: "未知错误"}",
                )
            }
        }
    }

    fun disconnect() {
        client.disconnect()
    }

    private fun handleEvent(event: BleEvent) {
        when (event) {
            is BleEvent.FrameReceived -> handleFrame(event.frame)
            is BleEvent.Info -> {
                _uiState.value = _uiState.value.copy(message = event.message)
            }

            is BleEvent.Error -> {
                _uiState.value = _uiState.value.copy(message = event.message)
            }
        }
    }

    private fun handleFrame(frame: Frame) {
        FrameCodec.decodeData(frame)?.let { data ->
            val state = _uiState.value
            val waitingForRequestedFrame =
                state.message == "正在请求一帧数据…" ||
                    state.message == "读取请求已发送，等待设备返回数据…"
            val record = ReceivedFrame(
                id = ++nextRecordId,
                time = timeFormat.format(Date()),
                sequence = data.sequence,
                value = data.value,
            )
            _uiState.value = state.copy(
                currentValue = data.value,
                lastSequence = data.sequence,
                samples = (state.samples + data.value).takeLast(MAX_SAMPLES),
                records = (listOf(record) + state.records).take(MAX_RECORDS),
                message = if (waitingForRequestedFrame) {
                    "读取结果：序号 ${data.sequence}，数值 ${data.value}"
                } else {
                    state.message
                },
            )
            return
        }
        FrameCodec.decodeAck(frame)?.let { ack ->
            _uiState.value = _uiState.value.copy(
                currentIntervalMs = ack.intervalMs,
                message = "设备已确认间隔：${ack.intervalMs} ms",
            )
            return
        }
        FrameCodec.decodeNack(frame)?.let { errorCode ->
            _uiState.value = _uiState.value.copy(
                message = "设备拒绝了命令（错误码 $errorCode）",
            )
        }
    }

    override fun onCleared() {
        client.close()
    }

    private companion object {
        const val MAX_SAMPLES = 120
        const val MAX_RECORDS = 50
    }
}
