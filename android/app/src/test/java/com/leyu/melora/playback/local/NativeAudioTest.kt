package com.leyu.melora.playback.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeAudioTest {
    @Test fun pcmHeaderDescribesStereoFramesAndLargeFilesWithoutTruncation() {
        val ordinary = ByteBuffer.wrap(pcmHeader(48000, 2, 2, 48000)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, ordinary.capacity())
        assertEquals(192000 + 36, ordinary.getInt(4))
        assertEquals(192000, ordinary.getInt(28))
        assertEquals(16, ordinary.getShort(34).toInt())
        assertEquals(192000, ordinary.getInt(40))
        val frames = 88200L * 7200
        val large = ByteBuffer.wrap(pcmHeader(88200, 2, 4, frames)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RF64", String(large.array(), 0, 4, Charsets.US_ASCII))
        assertEquals(-1, large.getInt(4))
        assertEquals(frames * 8 + 72, large.getLong(20))
        assertEquals(frames * 8, large.getLong(28))
        assertEquals(frames, large.getLong(36))
        assertEquals(-1, large.getInt(76))
    }
}
