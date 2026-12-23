package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class PcmSampleRateProcessorTest {
    private fun resample(rate: Int, target: Int, hz: Int, frames: Int, block: Int): FloatArray {
        val processor = PcmSampleRateProcessor(target)
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(block * 8).order(ByteOrder.nativeOrder())
        val result = FloatArray(((frames.toLong() * target + rate / 2) / rate).toInt())
        var n = 0
        fun drain() {
            val output = processor.output
            while (output.hasRemaining()) {
                val left = output.float
                assertEquals(-left, output.float, 0f)
                result[n++] = left
            }
        }
        for (i in 0 until frames step block) {
            input.clear()
            for (t in i until minOf(i + block, frames)) {
                val x = (0.75 * sin(2 * PI * hz * t / rate)).toFloat()
                input.putFloat(x).putFloat(-x)
            }
            processor.queueInput(input.apply { flip() })
            drain()
        }
        processor.queueEndOfStream()
        drain()
        assertEquals(result.size, n)
        assertTrue(processor.isEnded)
        return result
    }

    @Test fun exactFrameCountsNoSeamOrChannelLeakage() {
        for ((rate, target) in listOf(44100 to 96000, 48000 to 44100, 384000 to 48000, 8000 to 44100)) {
            for (frames in listOf(1, 23, 4099)) {
                val expected = resample(rate, target, 997, frames, frames)
                assertArrayEquals(expected, resample(rate, target, 997, frames, 37), 0f)
            }
        }
    }

    @Test fun preservesPassbandAndRejectsAliasing() {
        val tone = resample(96000, 48000, 19000, 9600, 339)
        val stop = resample(96000, 48000, 30000, 9600, 339)
        for (i in 100 until tone.size - 100) {
            assertEquals(0.75 * sin(2 * PI * 19000 * i / 48000), tone[i].toDouble(), 0.0002)
            assertTrue(abs(stop[i]) < 0.00005f)
        }
    }
}
