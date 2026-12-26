package com.leyu.melora.playback.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioModelsTest {
    private val nicehck = UsbAudioDescriptor(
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

    @Test fun supportsPacketRateUsesExactCeiling() {
        val alt32 = nicehck.alts[2]
        // 384000 / 8000 = 48 exact -> 48 * 2 * 4 = 384 <= 384
        assertTrue(alt32.supportsPacketRate(384_000, isHighSpeed = true))
        // 352800 / 8000 = 44.1 -> peak 45 * 2 * 4 = 360 <= 384
        assertTrue(alt32.supportsPacketRate(352_800, isHighSpeed = true))
        // 768000 / 8000 = 96 -> 96 * 8 = 768 > 384
        assertFalse(alt32.supportsPacketRate(768_000, isHighSpeed = true))
        // Full-speed 48000 / 1000 = 48 -> 48 * 4 = 192 <= 192
        assertTrue(nicehck.alts[0].supportsPacketRate(48_000, isHighSpeed = false))
        assertFalse(nicehck.alts[0].supportsPacketRate(96_000, isHighSpeed = false))
    }

    @Test fun selectBestPcmAltPrefersExactThenWideningThenFallback() {
        val rates = intArrayOf(44_100, 48_000, 96_000, 192_000, 384_000)
        assertEquals(1, nicehck.selectBestPcmAlt(rates, 44_100, 16, 2, true)?.altSetting)
        assertEquals(2, nicehck.selectBestPcmAlt(rates, 96_000, 24, 2, true)?.altSetting)
        assertEquals(3, nicehck.selectBestPcmAlt(rates, 384_000, 32, 2, true)?.altSetting)
        assertNull(nicehck.selectBestPcmAlt(rates, 176_400, 24, 2, true))

        val only24And32 = nicehck.copy(alts = nicehck.alts.drop(1))
        // 16-bit prefers minimal lossless widening -> 24-bit
        assertEquals(2, only24And32.selectBestPcmAlt(rates, 48_000, 16, 2, true)?.altSetting)
        // Only 16-bit -> falls back to highest <= preferred
        val only16 = nicehck.copy(alts = listOf(nicehck.alts[0]))
        assertEquals(1, only16.selectBestPcmAlt(rates, 48_000, 24, 2, true)?.altSetting)
    }

    @Test fun hardwareVolumeMapsAndQuantizesDb() {
        val vol = UsbHardwareVolume(
            supported = true,
            channel = 0,
            currentDbQ8 = 0,
            minDbQ8 = -74 * 256,
            maxDbQ8 = 0,
            stepDbQ8 = 128, // 0.50 dB
            muted = false,
        )
        assertEquals(0, vol.fractionToDbQ8(1f))
        assertEquals(-74 * 256, vol.fractionToDbQ8(0f))
        // Perceptual 64 dB curve: 0.5 -> -32.0 dB = -8192
        assertEquals(-32 * 256, vol.fractionToDbQ8(0.5f))
        // Ducking playerGain=0.5 subtracts ~6.02 dB -> -38.0 dB
        assertEquals(-38 * 256, vol.fractionToDbQ8(0.5f, playerGain = 0.5f))
        assertEquals(-74 * 256, vol.fractionToDbQ8(0.5f, playerGain = 0f))
        // Every quantized value lands on step boundary
        val q = vol.fractionToDbQ8(0.37f)
        assertEquals(0, (q - vol.minDbQ8) % vol.stepDbQ8)
        // Software gain fallback curve
        assertEquals(0, perceptualVolumeToGainQ15(0f, muted = false))
        assertEquals(0, perceptualVolumeToGainQ15(0.8f, muted = true))
        assertEquals(32_768, perceptualVolumeToGainQ15(1f, muted = false, playerGain = 1f))
        val half = perceptualVolumeToGainQ15(0.5f, muted = false, playerGain = 1f)
        assertTrue("expected ~-30dB (~1036), got $half", half in 900..1200)
    }

    @Test fun softwareMuteAndDuckingKeepDirectDsdOffUntilUnityIsRestored() {
        for (request in listOf(
            UsbVolumeRequest(1f, true, 1f), UsbVolumeRequest(0f, false, 1f), UsbVolumeRequest(1f, false, 0f),
        )) {
            assertTrue(request.silent)
            assertEquals(0, request.gainQ15)
            assertFalse(UsbAppliedVolume(gainQ15 = request.gainQ15).allowsDirectDsd)
        }
        val duck = UsbVolumeRequest(1f, false, 0.5f)
        assertEquals(16_384, duck.gainQ15)
        assertEquals(-6.0206, UsbAppliedVolume(gainQ15 = duck.gainQ15).softwareDb!!, 0.0001)
        assertNull(UsbAppliedVolume(gainQ15 = 0).softwareDb)
        assertFalse(UsbAppliedVolume(gainQ15 = duck.gainQ15).allowsDirectDsd)
        assertTrue(UsbAppliedVolume(gainQ15 = duck.copy(playerGain = 1f).gainQ15).allowsDirectDsd)
    }

    @Test fun selectDsdOutputModeEnforcesSafetyGateAndHardwareCaps() {
        val nicehckRates = intArrayOf(8_000, 16_000, 32_000, 44_100, 48_000, 96_000, 192_000, 384_000)
        // NICEHCK lacks RAW_DATA and 176.4/352.8 kHz clocks -> always PCM_FALLBACK.
        for (rate in intArrayOf(2_822_400, 5_644_800, 11_289_600)) {
            val d = selectDsdOutputMode(rate, 2, true, false, true, true, nicehck, nicehckRates, true)
            assertEquals(DsdOutputMode.PCM_FALLBACK, d.mode)
            assertEquals(DsdBlockReason.NO_DAC_SUPPORT, d.reason)
        }

        val xmos = nicehck.copy(
            alts = listOf(
                UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.PCM, 2, 3, 24, 0x01, UsbSyncType.ASYNC, 288, 1),
                UsbAudioAltSetting(1, 2, 2, UsbFormatFlags.PCM, 2, 4, 32, 0x01, UsbSyncType.ASYNC, 384, 1),
                UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.RAW_DATA, 2, 4, 32, 0x01, UsbSyncType.ASYNC, 384, 1),
            ),
        )
        val xmosRates = intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)

        // Prefers Native DSD (RAW_DATA) at dsd_rate / 32.
        val native = selectDsdOutputMode(5_644_800, 2, true, false, true, true, xmos, xmosRates, true)
        assertEquals(DsdOutputMode.NATIVE_U32_BE, native.mode)
        assertEquals(DsdBlockReason.OK, native.reason)
        assertEquals(2, native.altIndex)
        assertEquals(176_400, native.usbSampleRate)

        // Falls back to DoP S24_3LE at dsd_rate / 16 when Native DSD disabled.
        val dop = selectDsdOutputMode(2_822_400, 2, true, false, true, true, xmos, xmosRates, true, allowNativeDsd = false)
        assertEquals(DsdOutputMode.DOP_S24_3LE, dop.mode)
        assertEquals(DsdBlockReason.OK, dop.reason)
        assertEquals(0, dop.altIndex)
        assertEquals(176_400, dop.usbSampleRate)

        // All 5 hard safety gates block individually.
        assertEquals(DsdBlockReason.NOT_EXCLUSIVE_USB,
            selectDsdOutputMode(2_822_400, 2, false, false, true, true, xmos, xmosRates, true).reason)
        assertEquals(DsdBlockReason.DSP_ACTIVE,
            selectDsdOutputMode(2_822_400, 2, true, true, true, true, xmos, xmosRates, true).reason)
        assertEquals(DsdBlockReason.SPEED_NOT_UNITY,
            selectDsdOutputMode(2_822_400, 2, true, false, false, true, xmos, xmosRates, true).reason)
        assertEquals(DsdBlockReason.SW_VOLUME,
            selectDsdOutputMode(2_822_400, 2, true, false, true, false, xmos, xmosRates, true).reason)
        assertEquals(DsdBlockReason.UNSUPPORTED_CHANNELS,
            selectDsdOutputMode(2_822_400, 1, true, false, true, true, xmos, xmosRates, true).reason)
        assertEquals(DsdBlockReason.INVALID_RATE,
            selectDsdOutputMode(44_100, 2, true, false, true, true, xmos, xmosRates, true).reason)

        // DSD rate labels
        assertEquals("DSD64", dsdRateLabel(2_822_400))
        assertEquals("DSD128", dsdRateLabel(5_644_800))
        assertEquals("DSD256", dsdRateLabel(11_289_600))
        assertEquals("DSD512", dsdRateLabel(22_579_200))
        assertEquals("DSD64 (48k)", dsdRateLabel(3_072_000))
    }

    @Test fun pcmCandidatesPreferTheSourceFamilyAndStayWithinProcessingLimits() {
        fun first(rate: Int, clocks: IntArray) =
            nicehck.pcmCandidates(clocks, true, rate, 24, 2).firstOrNull()?.second ?: 0
        val rates = intArrayOf(44_100, 48_000, 96_000, 192_000)
        assertEquals(0, first(48_000, intArrayOf()))
        assertEquals(48_000, first(48_000, rates))
        // Same-family integer upsampling
        assertEquals(44_100, first(22_050, rates))
        assertEquals(48_000, first(24_000, rates))
        // Same-family integer downsampling
        assertEquals(192_000, first(384_000, rates))
        assertEquals(96_000, first(192_000, intArrayOf(44_100, 48_000, 96_000)))
        assertEquals(48_000, first(192_000, intArrayOf(44_100, 48_000)))
        // Cross-family upsampling before downsampling (smallest supported > source)
        assertEquals(48_000, first(44_100, intArrayOf(48_000, 96_000)))
        assertEquals(44_100, first(32_000, intArrayOf(44_100, 48_000)))
        // Same-family integer upsampling (96k = 3 * 32k) before cross-family
        assertEquals(96_000, first(32_000, intArrayOf(48_000, 96_000)))
        // Fallback to highest supported when all supported are lower and non-divisor
        assertEquals(48_000, first(88_200, intArrayOf(32_000, 48_000)))

        val wide = nicehck.copy(alts = listOf(
            nicehck.alts.last().copy(maxPacketSize = 1024),
            nicehck.alts.first().copy(channels = 6, maxPacketSize = 1024),
        ))
        val clocks = intArrayOf(384_000, 192_000, 768_000, 384_000)
        val options = wide.pcmCandidates(clocks, true, 256_000, 32, 1).toList()
        assertEquals(listOf(384_000, 192_000), options.map { it.second })
        assertTrue(options.all { it.first.channels == 2 })
        assertTrue(wide.pcmCandidates(clocks, true, 48_000, 24, 4).none())
        assertTrue(wide.pcmCandidates(intArrayOf(768_000), true, 256_000, 24, 2).none())
    }
}
