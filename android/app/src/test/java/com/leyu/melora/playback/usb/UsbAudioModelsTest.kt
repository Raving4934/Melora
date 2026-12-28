package com.leyu.melora.playback.usb

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.lang.reflect.Proxy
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
        featureId = 2,
        alts = listOf(
            UsbAudioAltSetting(1, 1, 2, UsbFormatFlags.PCM, 2, 2, 16, 0x01, UsbSyncType.SYNC, 192, 1, clockId = 9),
            UsbAudioAltSetting(1, 2, 2, UsbFormatFlags.PCM, 2, 3, 24, 0x01, UsbSyncType.SYNC, 288, 1, clockId = 9),
            UsbAudioAltSetting(1, 3, 2, UsbFormatFlags.PCM, 2, 4, 32, 0x01, UsbSyncType.SYNC, 384, 1, clockId = 9),
        ),
    )

    @Test fun onlyClaimAndReleaseBlockRenderingAndPermissionDoesNotAllowAnotherRequest() {
        val states = UsbExclusiveAudio.Phase.entries.map { UsbExclusiveAudio.Snapshot(phase = it) }
        assertEquals(listOf("CLAIMING", "RELEASING"), states.filter { it.switching }.map { it.phase.name })
        assertEquals(listOf("SYSTEM", "EXCLUSIVE"), states.filter { it.canChange }.map { it.phase.name })
        assertEquals(UsbExclusiveAudio.Phase.EXCLUSIVE, states.single { it.enabled }.phase)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun exclusiveClaimResumesOnlyItsSelectedSlotWhenPlaybackIsRequested() {
        val first = MediaItem.Builder().setMediaId("first").build()
        val second = MediaItem.Builder().setMediaId("second").build()
        var item = first
        var index = 2
        var state = Player.STATE_IDLE
        var requested = true
        var prepares = 0
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPlayWhenReady" -> requested
                "getPlayerError" -> null
                "getCurrentMediaItemIndex" -> index
                "getCurrentMediaItem" -> item
                "prepare" -> { prepares++; null }
                else -> error(method.name)
            }
        } as Player
        val claim = UsbClaimPlayback(player)
        index = 1
        claim.resume()
        index = 2
        item = second
        claim.resume()
        assertEquals(0, prepares)

        claim.select(player)
        state = Player.STATE_BUFFERING
        claim.resume()
        state = Player.STATE_IDLE
        requested = false
        claim.resume()
        assertEquals(0, prepares)

        requested = true
        claim.resume()
        assertEquals(1, prepares)
    }

    @Test fun routeRebaseDoesNotRaiseUsbVolumeOrSwallowMute() {
        val speaker = SystemVolume(14, 0, 16, muted = false)
        assertNull(speaker.usbFraction(0.25f, 4, rebase = true))
        assertEquals(0.25f, speaker.usbFraction(0.25f, 14, rebase = false))
        assertEquals(0.25f, speaker.copy(muted = true).usbFraction(0.25f, 4, rebase = true))
        assertEquals(0.25f, SystemVolume(0, 0, 16, true).usbFraction(0.25f, 14, rebase = false))
    }

    @Test fun systemButtonsKeepDirectionWhenUsbAndSpeakerLevelsDiffer() {
        val current = SystemVolume(9, 1, 17, muted = false)
        assertEquals(0.5f, current.usbFraction(0.4f, 8, rebase = false))
        assertEquals(0.1875f, current.usbFraction(0.25f, 10, rebase = false))
        assertEquals(0.8125f, current.usbFraction(0.75f, 8, rebase = false))
        assertEquals(0f, current.usbFraction(0.01f, 10, rebase = false))
    }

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
        val device = nicehck.resolveClocks({ error("fixed clock") }) { rates }
        assertEquals(1, device.selectBestPcmAlt(44_100, 16, 2, true)?.altSetting)
        assertEquals(2, device.selectBestPcmAlt(96_000, 24, 2, true)?.altSetting)
        assertEquals(3, device.selectBestPcmAlt(384_000, 32, 2, true)?.altSetting)
        assertNull(device.selectBestPcmAlt(176_400, 24, 2, true))

        val only24And32 = device.copy(alts = device.alts.drop(1))
        // 16-bit prefers minimal lossless widening -> 24-bit
        assertEquals(2, only24And32.selectBestPcmAlt(48_000, 16, 2, true)?.altSetting)
        // Only 16-bit -> falls back to highest <= preferred
        val only16 = device.copy(alts = listOf(device.alts[0]))
        assertEquals(1, only16.selectBestPcmAlt(48_000, 24, 2, true)?.altSetting)
    }

    @Test fun hardwareVolumeMapsAndQuantizesDb() {
        val vol = UsbHardwareVolume(
            supported = true,
            channel = 0,
            currentDbQ8 = 0,
            minDbQ8 = -74 * 256,
            maxDbQ8 = 0,
            stepDbQ8 = 128, // 0.50 dB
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

    @Test fun pendingControlCannotStartAtFullVolumeOrOverrideMute() {
        val duck = UsbVolumeRequest(1f, false, 0.2f)
        val loud = duck.copy(playerGain = 1f)
        val hardware = UsbHardwareVolume(true, 0, 0, -74 * 256, 0, 128)
        val software = UsbAppliedVolume(gainQ15 = 32768)
        val confirmed = UsbAppliedVolume(hardware, 32768)
        for (volume in listOf(software, confirmed)) {
            assertEquals(6554, volume.pendingGain(duck))
            assertEquals(0, volume.pendingGain(loud.copy(muted = true)))
        }
        assertEquals(0, confirmed.copy(gainQ15 = 0).pendingGain(loud))
        assertEquals(6554, confirmed.copy(gainQ15 = 6554).pendingGain(loud))
        assertEquals(32768, software.copy(gainQ15 = 0).pendingGain(loud))
    }

    @Test fun multipleTerminalsKeepSeparateRatesAndReadTheActiveSelectorPinOnce() {
        val selector = UsbClockSelector(50, listOf(40, 42))
        val pcm = nicehck.alts[1].copy(clockId = 41)
        val raw = nicehck.alts[2].copy(
            ifaceNum = 2, formatFlags = UsbFormatFlags.RAW_DATA, clockId = -1, selector = selector,
        )
        val device = nicehck.copy(alts = listOf(pcm, raw, raw.copy(altSetting = 4)))
        val pins = mutableListOf<Int>()
        val clocks = mutableListOf<Int>()
        val resolved = device.resolveClocks({ pins.add(it); 2 }) {
            clocks.add(it)
            if (it == 42) intArrayOf(176_400) else intArrayOf(48_000)
        }
        assertEquals(listOf(50), pins)
        assertEquals(listOf(41, 42), clocks)
        assertEquals(listOf(48_000), resolved.supportedPcmRates(true).toList())
        val carrier = resolved.dsdCandidates(5_644_800, true).first()
        assertEquals(2, carrier.alt.ifaceNum)
        assertEquals(42, carrier.alt.clockId)
        assertTrue(resolved.dsdCandidates(2_822_400, true).isEmpty())
        for (pin in listOf(0, 3)) {
            val missing = device.resolveClocks({ pin }) { intArrayOf(176_400) }
            assertTrue(missing.dsdCandidates(5_644_800, true).isEmpty())
        }
    }

    @Test fun pcmClocksAndRawFlagsAloneNeverEnableDsd() {
        val rates = intArrayOf(44_100, 48_000, 96_000, 192_000, 384_000)
        for (rate in listOf(2_822_400, 3_072_000, 5_644_800, 6_144_000, 11_289_600)) {
            val candidates = nicehck.resolveClocks({ 0 }) { rates }.dsdCandidates(rate, true)
            assertEquals(rate / 16 in rates, candidates.isNotEmpty())
            assertEquals(DsdBlockReason.UNCONFIRMED, selectDsdOutputMode(rate, 2, true, false, true, true, null))
        }
        val raw = nicehck.alts.last().copy(formatFlags = UsbFormatFlags.RAW_DATA)
        val clocks = intArrayOf(88_200, 176_400, 352_800)
        val xmos = nicehck.copy(alts = nicehck.alts + raw).resolveClocks({ 0 }) { clocks }
        val modes = xmos.dsdCandidates(5_644_800, true)
        assertEquals(listOf(DsdOutputMode.DOP_S24_3LE, DsdOutputMode.NATIVE_U32_BE, DsdOutputMode.NATIVE_U32_LE),
            modes.map { it.mode })
        assertEquals(listOf(352_800, 176_400, 176_400), modes.map { it.usbSampleRate })
        for (mode in modes) {
            assertEquals(5_644_800, mode.bitRate)
            assertTrue(mode.alt === if (mode.mode.isNative) xmos.alts.last() else xmos.alts[1])
            assertEquals(mode, selectDsdOutputMode(mode.bitRate, 2, true, false, true, true, mode))
            assertEquals(DsdBlockReason.UNCONFIRMED, selectDsdOutputMode(6_144_000, 2, true, false, true, true, mode))
        }
    }

    @Test fun dsdCandidatesUseOnlyUnambiguousStereoLayoutsAndRealAltRates() {
        val pcm = nicehck.alts.last().copy(sampleRates = listOf(88_200, 176_400))
        val raw = pcm.copy(formatFlags = UsbFormatFlags.RAW_DATA)
        val continuous = pcm.copy(uacVersion = 1, sampleRates = listOf(176_400))
        fun choices(alt: UsbAudioAltSetting, highSpeed: Boolean = true) = nicehck.copy(alts = listOf(alt))
            .dsdCandidates(2_822_400, highSpeed)
        assertEquals(DsdOutputMode.DOP_S32_LE, choices(continuous).single().mode)
        assertTrue(choices(continuous.copy(sampleRates = listOf(48_000))).isEmpty())
        assertTrue(choices(pcm, highSpeed = false).isEmpty())
        for (alt in listOf(pcm.copy(channels = 1), pcm.copy(bitResolution = 20),
            pcm.copy(subslotSize = 3), raw.copy(bitResolution = 24), raw.copy(channels = 6),
            raw.copy(formatFlags = UsbFormatFlags.PCM or UsbFormatFlags.RAW_DATA))) {
            assertTrue(choices(alt).isEmpty())
        }
        assertTrue(nicehck.resolveClocks({ 0 }) { intArrayOf(176_400) }.dsdCandidates(2_822_401, true).isEmpty())
    }

    @Test fun confirmedDsdStillRequiresTheEntireProcessingPathToBeCompatible() {
        val mode = nicehck.resolveClocks({ 0 }) { intArrayOf(176_400) }.dsdCandidates(2_822_400, true).single()
        assertEquals(DsdBlockReason.NOT_EXCLUSIVE_USB, selectDsdOutputMode(mode.bitRate, 2, false, false, true, true, mode))
        assertEquals(DsdBlockReason.DSP_ACTIVE, selectDsdOutputMode(mode.bitRate, 2, true, true, true, true, mode))
        assertEquals(DsdBlockReason.SPEED_NOT_UNITY, selectDsdOutputMode(mode.bitRate, 2, true, false, false, true, mode))
        assertEquals(DsdBlockReason.SW_VOLUME, selectDsdOutputMode(mode.bitRate, 2, true, false, true, false, mode))
        assertEquals(DsdBlockReason.UNSUPPORTED_CHANNELS, selectDsdOutputMode(mode.bitRate, 1, true, false, true, true, mode))
        assertEquals(DsdBlockReason.INVALID_RATE, selectDsdOutputMode(44_100, 2, true, false, true, true, mode))

        // DSD rate labels
        assertEquals("DSD64", dsdRateLabel(2_822_400))
        assertEquals("DSD128", dsdRateLabel(5_644_800))
        assertEquals("DSD256", dsdRateLabel(11_289_600))
        assertEquals("DSD512", dsdRateLabel(22_579_200))
        assertEquals("DSD64 (48k)", dsdRateLabel(3_072_000))
    }

    @Test fun pcmCandidatesPreferTheSourceFamilyAndStayWithinProcessingLimits() {
        fun first(rate: Int, clocks: IntArray) =
            nicehck.resolveClocks({ 0 }) { clocks }.pcmCandidates(true, rate, 24, 2).firstOrNull()?.second ?: 0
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
        val options = wide.resolveClocks({ 0 }) { clocks }.pcmCandidates(true, 256_000, 32, 1).toList()
        assertEquals(listOf(384_000, 192_000), options.map { it.second })
        assertTrue(options.all { it.first.channels == 2 })
        assertTrue(wide.resolveClocks({ 0 }) { clocks }.pcmCandidates(true, 48_000, 24, 4).none())
        assertTrue(wide.resolveClocks({ 0 }) { intArrayOf(768_000) }.pcmCandidates(true, 256_000, 24, 2).none())
    }
}
