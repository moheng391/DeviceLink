package com.example.devicelink.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.devicelink.protocol.FrameAssembler
import com.example.devicelink.protocol.FrameCodec
import com.example.devicelink.protocol.Protocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class BleClient(context: Context) {

    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _firmwareVersion = MutableStateFlow<String?>(null)
    val firmwareVersion: StateFlow<String?> = _firmwareVersion.asStateFlow()

    private val _events = MutableSharedFlow<BleEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<BleEvent> = _events.asSharedFlow()

    private val _bluetoothEnabled = MutableStateFlow(isBluetoothEnabledNow())
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    _bluetoothEnabled.value = true
                }

                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> {
                    _bluetoothEnabled.value = false
                    handleBluetoothUnavailable()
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

    private var gatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var infoCharacteristic: BluetoothGattCharacteristic? = null
    private var assembler = FrameAssembler()
    private val opMutex = Mutex()

    private var connectionJob: Job? = null
    private var userDisconnect = false
    private var lastAddress: String? = null

    private var connectedDeferred: CompletableDeferred<Boolean>? = null
    private var discoveryDeferred: CompletableDeferred<Boolean>? = null
    private var sessionEnded: CompletableDeferred<Unit>? = null
    private var readDeferred: CompletableDeferred<ByteArray?>? = null
    private var writeDeferred: CompletableDeferred<Int>? = null
    private var descriptorDeferred: CompletableDeferred<Int>? = null

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDeferred?.complete(true)
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.i(TAG, "Disconnected: status=$status")
                    connectedDeferred?.complete(false)
                    discoveryDeferred?.complete(false)
                    readDeferred?.complete(null)
                    readDeferred = null
                    writeDeferred?.complete(BluetoothGatt.GATT_FAILURE)
                    writeDeferred = null
                    descriptorDeferred?.complete(BluetoothGatt.GATT_FAILURE)
                    descriptorDeferred = null
                    sessionEnded?.complete(Unit)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            discoveryDeferred?.complete(
                status == BluetoothGatt.GATT_SUCCESS && g.services.isNotEmpty(),
            )
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            handleCharacteristicRead(g, status, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            handleCharacteristicRead(g, status, characteristic.value)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (g !== gatt) return
            val deferred = writeDeferred ?: return
            if (deferred.isActive) deferred.complete(status)
            writeDeferred = null
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (g !== gatt) return
            val deferred = descriptorDeferred ?: return
            if (deferred.isActive) deferred.complete(status)
            descriptorDeferred = null
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotification(g, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            handleNotification(g, characteristic.value)
        }
    }

    fun connect(address: String) {
        if (!isBluetoothEnabledNow()) {
            _bluetoothEnabled.value = false
            _connectionState.value = ConnectionState.DISCONNECTED
            _events.tryEmit(BleEvent.Error("手机蓝牙未开启，请先打开蓝牙"))
            return
        }
        userDisconnect = false
        lastAddress = address
        connectionJob?.cancel()
        closeGatt()
        _firmwareVersion.value = null
        _connectionState.value = ConnectionState.CONNECTING
        connectionJob = scope.launch { connectionLoop(address) }
    }

    fun disconnect() {
        userDisconnect = true
        connectionJob?.cancel()
        connectionJob = null
        closeGatt()
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    fun close() {
        disconnect()
        scope.cancel()
        runCatching { appContext.unregisterReceiver(bluetoothStateReceiver) }
    }

    suspend fun setInterval(intervalMs: Int): Result<Unit> {
        if (intervalMs !in Protocol.MIN_INTERVAL_MS..Protocol.MAX_INTERVAL_MS) {
            return Result.failure(
                IllegalArgumentException("间隔需在 100–5000 ms 之间"),
            )
        }
        if (_connectionState.value != ConnectionState.READY) {
            return Result.failure(IllegalStateException("设备尚未就绪"))
        }
        return writeCommand(FrameCodec.encodeSetInterval(intervalMs))
    }

    suspend fun requestOnce(): Result<Unit> {
        if (_connectionState.value != ConnectionState.READY) {
            return Result.failure(IllegalStateException("设备尚未就绪"))
        }
        return writeCommand(FrameCodec.encodeRequestOnce())
    }

    suspend fun queryInterval(): Result<Unit> {
        if (_connectionState.value != ConnectionState.READY) {
            return Result.failure(IllegalStateException("设备尚未就绪"))
        }
        return writeCommand(FrameCodec.encodeGetInterval())
    }

    private suspend fun connectionLoop(address: String) {
        var attempt = 0
        while (currentCoroutineContext().isActive && !userDisconnect) {
            if (!isBluetoothEnabledNow()) {
                _connectionState.value = ConnectionState.DISCONNECTED
                _events.tryEmit(BleEvent.Error("手机蓝牙未开启，请先打开蓝牙"))
                closeGatt()
                break
            }
            _connectionState.value =
                if (attempt == 0) ConnectionState.CONNECTING else ConnectionState.RECONNECTING

            val ready = try {
                connectOnce(address)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "connectOnce failed", e)
                _events.tryEmit(BleEvent.Error("连接失败：${e.message ?: e.javaClass.simpleName}"))
                false
            }

            if (!ready) {
                if (userDisconnect) break
                if (!isBluetoothEnabledNow()) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _events.tryEmit(BleEvent.Error("手机蓝牙未开启，请先打开蓝牙"))
                    closeGatt()
                    break
                }
                attempt++
                if (attempt > MAX_RECONNECT_ATTEMPTS) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _events.tryEmit(BleEvent.Error("重连失败，已停止重试"))
                    closeGatt()
                    break
                }
                _connectionState.value = ConnectionState.RECONNECTING
                closeGatt()
                delay(backoffMs(attempt))
                continue
            }

            attempt = 0
            _connectionState.value = ConnectionState.READY
            sessionEnded?.await()
            if (userDisconnect) break

            attempt = 1
            _connectionState.value = ConnectionState.RECONNECTING
            closeGatt()
            delay(backoffMs(attempt))
        }

        if (currentCoroutineContext().isActive && userDisconnect) {
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    private suspend fun connectOnce(address: String): Boolean {
        val adapter = manager.adapter
        if (adapter == null) {
            _events.tryEmit(BleEvent.Error("此设备不支持蓝牙"))
            return false
        }
        if (!adapter.isEnabled) {
            _events.tryEmit(BleEvent.Error("蓝牙未开启"))
            return false
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            _events.tryEmit(BleEvent.Error("设备地址无效"))
            return false
        }

        val connected = CompletableDeferred<Boolean>()
        val discovered = CompletableDeferred<Boolean>()
        connectedDeferred = connected
        discoveryDeferred = discovered
        sessionEnded = CompletableDeferred()

        val newGatt = try {
            device.connectGatt(
                appContext,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
            )
        } catch (e: SecurityException) {
            _events.tryEmit(BleEvent.Error("缺少蓝牙连接权限"))
            return false
        } catch (e: Exception) {
            Log.e(TAG, "connectGatt failed", e)
            _events.tryEmit(BleEvent.Error("连接失败：${e.message ?: "未知错误"}"))
            return false
        }

        if (newGatt == null) {
            _events.tryEmit(BleEvent.Error("connectGatt 返回空"))
            return false
        }
        gatt = newGatt

        val connectedOk = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } == true
        if (!connectedOk) {
            _events.tryEmit(BleEvent.Error("连接超时"))
            closeGatt()
            return false
        }

        _connectionState.value = ConnectionState.DISCOVERING
        val discoverStarted = try {
            newGatt.discoverServices()
        } catch (_: SecurityException) {
            _events.tryEmit(BleEvent.Error("缺少蓝牙连接权限"))
            closeGatt()
            return false
        }
        if (!discoverStarted) {
            _events.tryEmit(BleEvent.Error("discoverServices 启动失败"))
            closeGatt()
            return false
        }

        val discoveredOk =
            withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) { discovered.await() } == true
        if (!discoveredOk) {
            _events.tryEmit(BleEvent.Error("服务发现失败"))
            closeGatt()
            return false
        }

        val service = newGatt.getService(BleConstants.SERVICE_UUID)
        if (service == null) {
            _events.tryEmit(BleEvent.Error("未找到 DeviceLink 服务"))
            closeGatt()
            return false
        }

        val rx = service.getCharacteristic(BleConstants.RX_UUID)
        val tx = service.getCharacteristic(BleConstants.TX_UUID)
        val info = service.getCharacteristic(BleConstants.INFO_UUID)
        if (rx == null || tx == null || info == null) {
            _events.tryEmit(BleEvent.Error("缺少 RX / TX / INFO 特征"))
            closeGatt()
            return false
        }
        rxCharacteristic = rx
        txCharacteristic = tx
        infoCharacteristic = info
        assembler = FrameAssembler()

        val infoValue = readInfo(newGatt, info)
        if (infoValue != null) {
            _firmwareVersion.value = formatFirmwareVersion(infoValue)
        } else {
            Log.w(TAG, "INFO characteristic read failed")
        }

        val notifyOk = enableNotifications(newGatt, tx)
        if (!notifyOk) {
            _events.tryEmit(BleEvent.Error("开启 Notify 失败"))
            closeGatt()
            return false
        }

        val name = try {
            device.name
        } catch (_: SecurityException) {
            null
        } ?: address
        _events.tryEmit(BleEvent.Info("已连接：$name"))
        return true
    }

    private suspend fun readInfo(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): ByteArray? = opMutex.withLock {
        val deferred = CompletableDeferred<ByteArray?>()
        readDeferred = deferred
        val started = try {
            g.readCharacteristic(characteristic)
        } catch (_: SecurityException) {
            false
        }
        if (!started) {
            readDeferred = null
            return@withLock null
        }
        val value = withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() }
        readDeferred = null
        value
    }

    @Suppress("DEPRECATION")
    private suspend fun enableNotifications(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): Boolean = opMutex.withLock {
        val enabled = try {
            g.setCharacteristicNotification(characteristic, true)
        } catch (_: SecurityException) {
            false
        }
        if (!enabled) return@withLock false

        val descriptor = characteristic.getDescriptor(BleConstants.CCCD_UUID)
            ?: return@withLock false
        val deferred = CompletableDeferred<Int>()
        descriptorDeferred = deferred

        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(
                    descriptor,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(descriptor)
            }
        } catch (_: SecurityException) {
            false
        }

        if (!started) {
            descriptorDeferred = null
            return@withLock false
        }
        val status = withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() }
        descriptorDeferred = null
        status == BluetoothGatt.GATT_SUCCESS
    }

    @Suppress("DEPRECATION")
    private suspend fun writeCommand(command: ByteArray): Result<Unit> = opMutex.withLock {
        val currentGatt = gatt
            ?: return@withLock Result.failure(IllegalStateException("未连接"))
        val characteristic = rxCharacteristic
            ?: return@withLock Result.failure(IllegalStateException("未找到 RX 特征"))

        val deferred = CompletableDeferred<Int>()
        writeDeferred = deferred

        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                currentGatt.writeCharacteristic(
                    characteristic,
                    command,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                characteristic.value = command
                currentGatt.writeCharacteristic(characteristic)
            }
        } catch (_: SecurityException) {
            false
        }

        if (!started) {
            writeDeferred = null
            return@withLock Result.failure(IllegalStateException("写入命令启动失败"))
        }

        val status = withTimeoutOrNull(OP_TIMEOUT_MS) { deferred.await() }
        writeDeferred = null
        if (status == BluetoothGatt.GATT_SUCCESS) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException("GATT 写入失败：${status ?: "超时"}"),
            )
        }
    }

    private fun handleCharacteristicRead(
        g: BluetoothGatt,
        status: Int,
        value: ByteArray?,
    ) {
        if (g !== gatt) return
        val deferred = readDeferred ?: return
        if (deferred.isActive) {
            deferred.complete(
                if (status == BluetoothGatt.GATT_SUCCESS) value else null,
            )
        }
        readDeferred = null
    }

    private fun handleNotification(g: BluetoothGatt, value: ByteArray?) {
        if (g !== gatt || value == null) return
        for (frame in assembler.feed(value)) {
            _events.tryEmit(BleEvent.FrameReceived(frame))
        }
    }

    private fun closeGatt() {
        val old = gatt
        gatt = null
        rxCharacteristic = null
        txCharacteristic = null
        infoCharacteristic = null

        connectedDeferred?.complete(false)
        connectedDeferred = null
        discoveryDeferred?.complete(false)
        discoveryDeferred = null
        readDeferred?.complete(null)
        readDeferred = null
        writeDeferred?.complete(BluetoothGatt.GATT_FAILURE)
        writeDeferred = null
        descriptorDeferred?.complete(BluetoothGatt.GATT_FAILURE)
        descriptorDeferred = null
        sessionEnded?.complete(Unit)
        sessionEnded = null

        try {
            old?.disconnect()
        } catch (_: SecurityException) {
            Log.w(TAG, "no permission to disconnect old gatt")
        } catch (_: Exception) {
        }
        try {
            old?.close()
        } catch (_: SecurityException) {
            Log.w(TAG, "no permission to close old gatt")
        } catch (_: Exception) {
        }
    }

    private fun handleBluetoothUnavailable() {
        userDisconnect = true
        connectionJob?.cancel()
        connectionJob = null
        closeGatt()
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    private fun isBluetoothEnabledNow(): Boolean {
        return try {
            manager.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun formatFirmwareVersion(value: ByteArray): String? {
        if (value.size < 3) return null
        return "${value[0].toInt() and 0xFF}.${value[1].toInt() and 0xFF}." +
            "${value[2].toInt() and 0xFF}"
    }

    private fun backoffMs(attempt: Int): Long {
        return (1000L shl (attempt - 1).coerceAtMost(3)).coerceAtMost(8000L)
    }

    private companion object {
        const val TAG = "BleClient"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val DISCOVERY_TIMEOUT_MS = 8_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val MAX_RECONNECT_ATTEMPTS = 5
    }
}
