package com.example.devicelink.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCodecTest {

    @Test
    fun encodeSetInterval_matchesReadmeExample() {
        assertArrayEquals(
            byteArrayOf(
                0xAA.toByte(),
                0x55,
                0x03,
                0x01,
                0x00,
                0xC8.toByte(),
                0xCA.toByte(),
            ),
            FrameCodec.encodeSetInterval(200),
        )
    }

    @Test
    fun encodeRequestOnce_hasExpectedBytes() {
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x02, 0x03),
            FrameCodec.encodeRequestOnce(),
        )
    }

    @Test
    fun encodeGetInterval_hasExpectedBytes() {
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x03, 0x02),
            FrameCodec.encodeGetInterval(),
        )
    }

    @Test
    fun decodeData_readsSequenceAndValue() {
        val frames = FrameAssembler().feed(
            byteArrayOf(
                0xAA.toByte(), 0x55, 0x05, 0x10, 0x00, 0x01, 0x00, 0x3C, 0x28,
            ),
        )
        assertEquals(1, frames.size)
        assertEquals(Protocol.DATA, frames.first().cmd)

        val data = FrameCodec.decodeData(frames.first())
        assertNotNull(data)
        assertEquals(1, data!!.sequence)
        assertEquals(60, data.value)
    }

    @Test
    fun assembler_handlesSplitFrames() {
        val assembler = FrameAssembler()
        val encoded = FrameCodec.encodeSetInterval(200)
        assertTrue(assembler.feed(encoded.copyOfRange(0, 3)).isEmpty())
        val frames = assembler.feed(encoded.copyOfRange(3, encoded.size))
        assertEquals(1, frames.size)
        assertEquals(Protocol.SET_INTERVAL, frames.first().cmd)
        assertArrayEquals(byteArrayOf(0x00, 0xC8.toByte()), frames.first().payload)
    }

    @Test
    fun assembler_handlesConcatenatedFrames() {
        val assembler = FrameAssembler()
        val first = FrameCodec.encodeSetInterval(100)
        val second = FrameCodec.encodeRequestOnce()
        val frames = assembler.feed(first + second)
        assertEquals(2, frames.size)
        assertEquals(Protocol.SET_INTERVAL, frames[0].cmd)
        assertEquals(Protocol.REQUEST_ONCE, frames[1].cmd)
    }

    @Test
    fun assembler_dropsBadChecksumAndResynchronizes() {
        val assembler = FrameAssembler()
        val bad = byteArrayOf(
            0xAA.toByte(), 0x55, 0x01, 0x02, 0x00,
        )
        val good = FrameCodec.encodeRequestOnce()
        val frames = assembler.feed(bad + good)
        assertEquals(1, frames.size)
        assertEquals(Protocol.REQUEST_ONCE, frames.first().cmd)
    }

    @Test
    fun decodeAckAndNack() {
        val ackFrames = FrameAssembler().feed(
            byteArrayOf(
                0xAA.toByte(), 0x55, 0x03, 0x81.toByte(), 0x00, 0xC8.toByte(), 0x4A,
            ),
        )
        assertEquals(1, ackFrames.size)
        assertEquals(200, FrameCodec.decodeAck(ackFrames.first())?.intervalMs)

        val nackFrames = FrameAssembler().feed(
            FrameCodec.encode(Protocol.NACK, byteArrayOf(Protocol.NACK_OUT_OF_RANGE.toByte())),
        )
        assertEquals(1, nackFrames.size)
        assertEquals(Protocol.NACK_OUT_OF_RANGE, FrameCodec.decodeNack(nackFrames.first()))
    }

    @Test
    fun decodeUnknownFrameReturnsNull() {
        assertNull(FrameCodec.decodeData(Frame(Protocol.ACK, ByteArray(0))))
    }
}
