package com.example.devicelink.protocol

object Protocol {
    const val SET_INTERVAL = 0x01
    const val REQUEST_ONCE = 0x02
    const val GET_INTERVAL = 0x03
    const val DATA = 0x10
    const val ACK = 0x81
    const val NACK = 0x82

    const val NACK_UNKNOWN_CMD = 0x01
    const val NACK_INVALID_FRAME = 0x02
    const val NACK_OUT_OF_RANGE = 0x03

    const val MIN_INTERVAL_MS = 100
    const val MAX_INTERVAL_MS = 5000
    const val DEFAULT_INTERVAL_MS = 200
}

data class Frame(
    val cmd: Int,
    val payload: ByteArray,
)

data class DataPayload(
    val sequence: Int,
    val value: Int,
)

data class AckPayload(
    val intervalMs: Int,
)

object FrameCodec {

    private const val HEADER_0: Byte = 0xAA.toByte()
    private const val HEADER_1: Byte = 0x55.toByte()
    private const val MAX_PAYLOAD_SIZE = 251

    fun encode(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD_SIZE) { "payload too long" }
        val length = 1 + payload.size
        val frame = ByteArray(4 + length)
        frame[0] = HEADER_0
        frame[1] = HEADER_1
        frame[2] = length.toByte()
        frame[3] = cmd.toByte()
        payload.copyInto(frame, destinationOffset = 4)
        frame[4 + payload.size] = checksum(frame, 2, length + 1)
        return frame
    }

    fun encodeSetInterval(intervalMs: Int): ByteArray {
        require(intervalMs in Protocol.MIN_INTERVAL_MS..Protocol.MAX_INTERVAL_MS) {
            "interval out of range"
        }
        val payload = byteArrayOf(
            ((intervalMs ushr 8) and 0xFF).toByte(),
            (intervalMs and 0xFF).toByte(),
        )
        return encode(Protocol.SET_INTERVAL, payload)
    }

    fun encodeRequestOnce(): ByteArray = encode(Protocol.REQUEST_ONCE)

    fun encodeGetInterval(): ByteArray = encode(Protocol.GET_INTERVAL)

    fun decodeData(frame: Frame): DataPayload? {
        if (frame.cmd != Protocol.DATA || frame.payload.size < 4) return null
        return DataPayload(
            sequence = readU16(frame.payload, 0),
            value = readU16(frame.payload, 2),
        )
    }

    fun decodeAck(frame: Frame): AckPayload? {
        if (frame.cmd != Protocol.ACK || frame.payload.size < 2) return null
        return AckPayload(intervalMs = readU16(frame.payload, 0))
    }

    fun decodeNack(frame: Frame): Int? {
        if (frame.cmd != Protocol.NACK || frame.payload.isEmpty()) return null
        return frame.payload[0].toInt() and 0xFF
    }

    internal fun checksum(data: ByteArray, offset: Int, length: Int): Byte {
        var result = 0
        for (index in offset until (offset + length)) {
            result = result xor (data[index].toInt() and 0xFF)
        }
        return result.toByte()
    }

    private fun readU16(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or
            (data[offset + 1].toInt() and 0xFF)
    }
}

class FrameAssembler {
    private var buffer = ByteArray(0)

    fun reset() {
        buffer = ByteArray(0)
    }

    fun feed(chunk: ByteArray): List<Frame> {
        if (chunk.isEmpty()) return emptyList()
        buffer += chunk
        val frames = mutableListOf<Frame>()

        while (true) {
            var headerIndex = 0
            while (headerIndex + 1 < buffer.size &&
                !(buffer[headerIndex] == HEADER_0 && buffer[headerIndex + 1] == HEADER_1)
            ) {
                headerIndex++
            }
            if (headerIndex > 0) {
                buffer = buffer.copyOfRange(headerIndex, buffer.size)
            }
            if (buffer.size < 3) break

            val length = buffer[2].toInt() and 0xFF
            if (length < 1 || length > MAX_FRAME_LENGTH) {
                buffer = buffer.copyOfRange(2, buffer.size)
                continue
            }

            val total = 4 + length
            if (buffer.size < total) break

            val expected = FrameCodec.checksum(buffer, 2, length + 1)
            if (expected != buffer[total - 1]) {
                buffer = buffer.copyOfRange(1, buffer.size)
                continue
            }

            val cmd = buffer[3].toInt() and 0xFF
            val payload = buffer.copyOfRange(4, total - 1)
            frames += Frame(cmd, payload)
            buffer = buffer.copyOfRange(total, buffer.size)
        }
        return frames
    }

    private companion object {
        const val HEADER_0: Byte = 0xAA.toByte()
        const val HEADER_1: Byte = 0x55.toByte()
        const val MAX_FRAME_LENGTH = 64
    }
}
