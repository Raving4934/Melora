package com.leyu.melora.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOutput
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class UsbDirectAudioOutputTest {
    private class FakeBridge(
        override val sampleRate: Int = 96_000,
        override val alt: UsbAudioAltSetting = UsbAudioAltSetting(
            1, 2, 2, UsbFormatFlags.PCM, 2, 3, 24, 0x01, UsbSyncType.SYNC, 288, 1,
        ),
        override val deviceName: String = "Fake DAC",
        override val uacVersion: Int = 2,
        override val readbackRate: Int = 96_000,
        override val hardwareVolume: UsbHardwareVolume = UsbHardwareVolume(
            supported = true, channel = 0, currentDbQ8 = 0, minDbQ8 = -74 * 256, maxDbQ8 = 0, stepDbQ8 = 128, muted = false,
        ),
        override val dsdMode: DsdOutputMode = DsdOutputMode.PCM_FALLBACK,
    ) : UsbStreamBridge {
        var started = false
        var paused = false
        var flushed = false
        var closed = false
        var closedFlag = false
        var nullStats = false
        var eosSignaled = false
        var maxAcceptBytes = 12
        var returnDisconnect = false
        var playedFrames = 0L
        var disconnected = false
        var lastErrno = 0
        var lastVolume = -1f

        override val isClosed: Boolean get() = closedFlag

        override fun signalEndOfStream() {
            eosSignaled = true
        }

        override fun start(): Boolean {
            started = true
            paused = false
            return true
        }

        override fun pause() {
            paused = true
        }

        override fun write(buffer: ByteBuffer): Int {
            if (returnDisconnect) {
                disconnected = true
                lastErrno = 19 // ENODEV
                return -1
            }
            val n = minOf(buffer.remaining(), maxAcceptBytes)
            buffer.position(buffer.position() + n)
            return n
        }

        override fun flush() {
            flushed = true
            playedFrames = 0L
        }

        override fun stats(): UsbStreamStats? = if (nullStats) null else UsbStreamStats(
            framesWritten = 100,
            framesPlayed = playedFrames,
            urbCompleted = 10,
            urbErrors = 0,
            pktErrors = 0,
            underruns = 0,
            readbackRate = readbackRate,
            lastErrno = lastErrno,
            disconnected = disconnected,
            bufferCapacityFrames = 16_384,
            bufferedFrames = 0,
        )

        override fun positionUs(): Long = playedFrames * 1_000_000L / sampleRate

        override fun setPlayerGain(gain: Float) {
            lastVolume = gain
        }

        override fun close() {
            closed = true
        }
    }

    @Test fun shortWriteReturnsFalseAndStopPreservesDrainUntilDisconnect() {
        val bridge = FakeBridge()
        var disconnectCalls = 0
        var advancingTs = -1L
        var released = false
        val out = UsbDirectAudioOutput(
            bridge = bridge,
            sessionId = 7,
            onDisconnected = { disconnectCalls++ },
            nowMs = { 1234L },
        )
        out.addListener(object : AudioOutput.Listener {
            override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) { advancingTs = playoutStartSystemTimeMs }
            override fun onUnderrun() = Unit
            override fun onReleased() { released = true }
            override fun onOffloadDataRequest() = Unit
            override fun onOffloadPresentationEnded() = Unit
        })

        out.play()
        assertTrue(bridge.started)
        assertEquals(1234L, advancingTs)

        val buf = ByteBuffer.allocate(24)
        assertFalse(out.write(buf, 1, 0L))
        assertEquals(12, buf.remaining())
        assertTrue(out.write(buf, 1, 0L))
        assertEquals(0, buf.remaining())

        // stop() keeps ring draining instead of pausing immediately, and signals EOS.
        out.stop()
        assertFalse(bridge.paused)
        assertTrue(bridge.eosSignaled)
        bridge.playedFrames = 96_000L
        assertEquals(1_000_000L, out.positionUs)
        assertEquals(96_000, out.headPositionFrames)

        // Player gain forwards cleanly (does not slam hardware volume to max).
        out.setVolume(0.5f)
        assertEquals(0.5f, bridge.lastVolume, 1e-4f)

        // Disconnection throws recoverable WriteException and lets drain exit.
        bridge.returnDisconnect = true
        val thrown = try {
            out.write(ByteBuffer.allocate(12), 1, 0L)
            null
        } catch (e: AudioOutput.WriteException) {
            e
        }
        assertTrue(thrown != null && thrown.isRecoverable && thrown.errorCode == 19)
        assertEquals(1, disconnectCalls)
        assertTrue(out.isStalled)
        assertEquals(Long.MAX_VALUE, out.positionUs)

        out.flush()
        assertTrue(bridge.flushed)
        out.release()
        assertTrue(bridge.closed && released)
    }

    @Test fun selectUsbAltForFormatMapsDepthsAndRejectsUnsupportedRates() {
        val desc = UsbAudioDescriptor(
            uacVersion = 2,
            vendorId = 0x06cb,
            productId = 0x1595,
            acIface = 0,
            asOutIface = 1,
            clockId = 9,
            featureId = 2,
            masterFeatureFlags = 1,
            ch1FeatureFlags = 2,
            alts = listOf(
                UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.PCM, 2, 2, 16, 0x01, UsbSyncType.SYNC, 192, 1),
                UsbAudioAltSetting(1, 2, 2, UsbFormatFlags.PCM, 2, 3, 24, 0x01, UsbSyncType.SYNC, 288, 1),
                UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.PCM, 2, 4, 32, 0x01, UsbSyncType.SYNC, 384, 1),
            ),
        )
        val rates = intArrayOf(44_100, 48_000, 96_000, 192_000, 384_000)
        fun pcmFormat(encoding: Int, rate: Int, ch: Int = 2) = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(encoding)
            .setSampleRate(rate)
            .setChannelCount(ch)
            .build()

        assertEquals(1, selectUsbAltForFormat(desc, rates, true, pcmFormat(C.ENCODING_PCM_16BIT, 44_100))?.altSetting)
        assertEquals(2, selectUsbAltForFormat(desc, rates, true, pcmFormat(C.ENCODING_PCM_24BIT, 96_000))?.altSetting)
        assertEquals(3, selectUsbAltForFormat(desc, rates, true, pcmFormat(C.ENCODING_PCM_FLOAT, 384_000))?.altSetting)
        assertNull(selectUsbAltForFormat(desc, rates, true, pcmFormat(C.ENCODING_PCM_24BIT, 176_400)))
        assertNull(selectUsbAltForFormat(desc, rates, true, Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setSampleRate(48_000).setChannelCount(2).build()))
    }

    @Test fun descriptorReportsSupportedRatesBitDepthsAndDsdCapability() {
        val pcmOnly16 = UsbAudioDescriptor(
            uacVersion = 2,
            vendorId = 1,
            productId = 2,
            acIface = 0,
            asOutIface = 1,
            clockId = 9,
            featureId = 2,
            masterFeatureFlags = 1,
            ch1FeatureFlags = 2,
            alts = listOf(
                UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.PCM, 2, 2, 16, 0x01, UsbSyncType.SYNC, 192, 1),
            ),
        )
        val rates = intArrayOf(44_100, 48_000, 96_000, 176_400, 192_000, 384_000)
        assertTrue(pcmOnly16.supportedPcmRates(rates, true).contentEquals(intArrayOf(44_100, 48_000, 96_000, 176_400, 192_000, 384_000)))
        assertTrue(pcmOnly16.supportedPcmBitDepths().contentEquals(intArrayOf(16)))
        assertFalse(pcmOnly16.supportsDirectDsd(rates, true))

        val dopCapable = pcmOnly16.copy(
            alts = listOf(
                UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.PCM, 2, 2, 16, 0x01, UsbSyncType.SYNC, 192, 1),
                UsbAudioAltSetting(1, 2, 2, UsbFormatFlags.PCM, 2, 3, 24, 0x01, UsbSyncType.SYNC, 288, 1),
                UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.PCM, 2, 4, 32, 0x01, UsbSyncType.SYNC, 384, 1),
            ),
        )
        assertTrue(dopCapable.supportedPcmBitDepths().contentEquals(intArrayOf(16, 24, 32)))
        assertTrue(dopCapable.supportsDirectDsd(rates, true))

        val nativeOnly = pcmOnly16.copy(
            alts = listOf(
                UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.RAW_DATA, 2, 4, 32, 0x01, UsbSyncType.ASYNC, 384, 1),
            ),
        )
        assertTrue(nativeOnly.supportedPcmRates(rates, true).isEmpty())
        assertTrue(nativeOnly.supportsDirectDsd(intArrayOf(88_200, 176_400), true))
        assertFalse(nativeOnly.supportsDirectDsd(intArrayOf(44_100, 48_000), true))
    }

    @Test fun intentionalCloseUnblocksStopDrainAndMarksStalledWithoutWriteException() {
        val bridge = FakeBridge()
        var disconnectCalls = 0
        val out = UsbDirectAudioOutput(
            bridge = bridge,
            sessionId = 11,
            onDisconnected = { disconnectCalls++ },
            nowMs = { 1234L },
        )
        out.play()
        bridge.closedFlag = true
        bridge.nullStats = true

        assertTrue(out.isStalled)
        out.stop()
        assertEquals(Long.MAX_VALUE, out.positionUs)

        val buf = ByteBuffer.allocate(24)
        assertTrue(out.write(buf, 1, 0L))
        assertEquals(0, buf.remaining())
        assertEquals(0, disconnectCalls)
        out.release()
    }

    @Test fun dsdDirectOutputSignalsEosAndReportsNativeMode() {
        val bridge = FakeBridge(
            sampleRate = 176_400,
            alt = UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.RAW_DATA, 2, 4, 32, 0x01, UsbSyncType.ASYNC, 384, 1),
            dsdMode = DsdOutputMode.NATIVE_U32_BE,
        )
        val out = UsbDirectAudioOutput(bridge, sessionId = 9, onDisconnected = {}, nowMs = { 1234L })
        assertTrue(out.bridge.dsdMode.isNative)
        out.play()
        out.stop()
        assertTrue(bridge.eosSignaled)
        assertFalse(bridge.paused)
        out.release()
        assertTrue(bridge.closed)
    }
}
