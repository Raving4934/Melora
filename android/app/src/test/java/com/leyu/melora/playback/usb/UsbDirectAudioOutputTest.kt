package com.leyu.melora.playback.usb

import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        var canStart = true
        var paused = false
        var flushed = false
        var closed = false
        var closedFlag = false
        var nullStats = false
        var eosSignaled = false
        var maxAcceptBytes = 12
        var returnDisconnect = false
        var playedFrames = 0L
        var lastErrno = 0
        var lastVolume = -1f

        override val isClosed: Boolean get() = closedFlag

        override fun signalEndOfStream() {
            eosSignaled = true
        }

        override fun start(): Boolean {
            started = canStart
            paused = false
            return started
        }

        override fun pause() {
            paused = true
        }

        override fun write(buffer: ByteBuffer): Int {
            if (returnDisconnect) {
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
            bufferCapacityFrames = 16_384,
            bufferedFrames = 0,
        )

        override fun setPlayerGain(gain: Float) {
            lastVolume = gain
        }

        override fun close() {
            closed = true
        }
    }

    @Test fun shortWriteReturnsFalseAndStopPreservesDrainUntilDisconnect() {
        val bridge = FakeBridge()
        var failureCalls = 0
        var advancingTs = -1L
        var released = false
        val out = UsbDirectAudioOutput(
            bridge = bridge,
            sessionId = 7,
            onFailure = { failureCalls++ },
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

        bridge.returnDisconnect = true
        val unwritten = ByteBuffer.allocate(12)
        assertFalse(out.write(unwritten, 1, 0L))
        assertEquals(0, unwritten.position())
        assertTrue(out.failed)
        assertTrue(out.isStalled)
        assertEquals(1_000_000L, out.positionUs)
        out.flush()
        out.play()
        assertFalse(bridge.flushed)
        assertEquals(1, failureCalls)
        out.release()
        assertTrue(bridge.closed && released)
    }

    @Test fun reportsFatalErrorsExactlyOnceEvenAfterTheLastWrite() {
        for (phase in listOf("start", "pause", "flush", "eos", "missing")) {
            val bridge = FakeBridge()
            var failures = 0
            val out = UsbDirectAudioOutput(bridge, 7, { failures++ }, nowMs = { 42L })
            bridge.canStart = phase != "start"
            out.play()
            if (phase != "start") {
                assertTrue(out.isPlaying)
                assertTrue(out.write(ByteBuffer.allocate(12), 1, 0L))
                if (phase == "eos") out.stop()
                if (phase == "missing") bridge.nullStats = true else bridge.lastErrno = 5
                when (phase) {
                    "pause" -> out.pause()
                    "flush" -> out.flush()
                    else -> assertEquals(0L, out.positionUs)
                }
            }
            assertTrue(phase, out.failed)
            assertFalse(phase, out.isPlaying)
            assertTrue(phase, out.isStalled)
            assertFalse(phase, out.write(ByteBuffer.allocate(12), 1, 0L))
            out.release()
            out.release()
            assertEquals(phase, 1, failures)
        }
    }

    @Test fun openedAltDeterminesContainerSizeEvenWhenValidBitsDiffer() {
        val packed = FakeBridge().alt.copy(bitResolution = 20)
        val padded = packed.copy(altSetting = 3, subslotSize = 4, bitResolution = 24)
        val desc = UsbAudioDescriptor(2, 0, 0, 0, 1, 9, 2, 1, 2, listOf(packed, padded))
        for ((bits, encoding) in listOf(
            16 to C.ENCODING_PCM_24BIT, 24 to C.ENCODING_PCM_32BIT, 32 to C.ENCODING_PCM_32BIT,
        )) {
            val (alt, rate) = desc.pcmCandidates(intArrayOf(48_000), true, 48_000, bits, 2).first()
            val bridge = FakeBridge(sampleRate = rate, alt = alt)
            val out = UsbDirectAudioOutput(bridge, 42, {})
            val config = out.outputConfig(AudioAttributes.DEFAULT)
            assertEquals(encoding, config.encoding)
            assertEquals(alt.subslotSize * 2, Util.getPcmFrameSize(config.encoding, 2))
            assertEquals(48_000, config.sampleRate)
            assertEquals(42, config.audioSessionId)
            out.release()
        }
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

    @Test fun intentionalCloseLeavesUnacceptedBytesAndDoesNotSignalFailure() {
        val bridge = FakeBridge()
        var failureCalls = 0
        val out = UsbDirectAudioOutput(
            bridge = bridge,
            sessionId = 11,
            onFailure = { failureCalls++ },
            nowMs = { 1234L },
        )
        out.play()
        bridge.closedFlag = true
        bridge.nullStats = true

        assertTrue(out.isStalled)
        out.stop()
        assertEquals(0L, out.positionUs)

        val buf = ByteBuffer.allocate(24)
        assertFalse(out.write(buf, 1, 0L))
        assertEquals(24, buf.remaining())
        assertEquals(0, failureCalls)
        out.release()
    }

    @Test fun dsdDirectOutputSignalsEosAndReportsNativeMode() {
        val bridge = FakeBridge(
            sampleRate = 176_400,
            alt = UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.RAW_DATA, 2, 4, 32, 0x01, UsbSyncType.ASYNC, 384, 1),
            dsdMode = DsdOutputMode.NATIVE_U32_BE,
        )
        val out = UsbDirectAudioOutput(bridge, sessionId = 9, onFailure = {}, nowMs = { 1234L })
        assertTrue(out.bridge.dsdMode.isNative)
        out.play()
        out.stop()
        assertTrue(bridge.eosSignaled)
        assertFalse(bridge.paused)
        out.release()
        assertTrue(bridge.closed)
    }
}
