package com.leyu.melora.playback.usb

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsbAudioDriverInstrumentedTest {
    @Test fun parsesNicehckDescriptorViaNativeJni() {
        val raw = decodeHex(NICEHCK_HEX)
        assertEquals(440, raw.size)
        val desc = NativeUsbAudio.parseDescriptor(raw)
        assertNotNull(desc)
        desc!!
        assertEquals(2, desc.uacVersion)
        assertEquals(0x06cb, desc.vendorId)
        assertEquals(0x1595, desc.productId)
        assertEquals(0, desc.acIface)
        assertEquals(1, desc.asOutIface)
        assertEquals(9, desc.clockId)
        assertEquals(2, desc.featureId)
        assertEquals(3, desc.alts.size)

        val rates = intArrayOf(8_000, 16_000, 32_000, 44_100, 48_000, 96_000, 192_000, 384_000)
        val alt384 = desc.selectBestPcmAlt(rates, 384_000, 32, 2, isHighSpeed = true)
        assertNotNull(alt384)
        assertEquals(3, alt384!!.altSetting)
        assertEquals(384, alt384.maxPacketSize)
    }

    @Test fun streamsAllRatesAndRebindsWhenUsbAuthorized() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val device = UsbAudioDeviceManager.findAudioDevices(context).firstOrNull()
        assumeTrue("No USB Audio DAC connected", device != null)
        assumeTrue("USB Audio permission not granted", UsbAudioDeviceManager.hasPermission(context, device!!))

        val session = UsbAudioDeviceManager.openSession(context, device)
        assertNotNull("openSession failed", session)
        session!!.use { s ->
            val targets = listOf(44_100 to 16, 48_000 to 24, 96_000 to 24, 192_000 to 32, 384_000 to 32)
            for ((rate, bits) in targets) {
                if (s.descriptor.uacVersion == 2 && rate !in s.clockRates) continue
                val stream = s.openPcmStream(rate, bits, 2)
                assertNotNull("openStream failed for $rate/$bits", stream)
                stream!!.use { st ->
                    assertEquals(rate, st.sampleRate)
                    val silence = ByteBuffer.allocateDirect(st.frameBytes * 4096)
                    val expected = st.write(silence) / st.frameBytes
                    assertTrue(expected > 0)
                    st.signalEndOfStream()
                    assertTrue(st.start())
                    st.pause()
                    assertTrue(st.start())
                    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                    while (st.stats()!!.framesPlayed < expected && System.nanoTime() < until) Thread.sleep(5)
                    assertEquals(expected.toLong(), st.stats()!!.framesPlayed)
                    assertEquals(0L, st.stats()!!.bufferedFrames)
                    st.pause()
                    st.flush()
                    assertEquals(0L, st.stats()!!.framesWritten)
                    silence.clear()
                    assertTrue(st.write(silence) > 0)
                    assertTrue(st.start())
                    Thread.sleep(150L)
                    val stats = st.stats()
                    assertNotNull(stats)
                    assertEquals("urbErrors at $rate/$bits", 0L, stats!!.urbErrors)
                    assertEquals("pktErrors at $rate/$bits", 0L, stats.pktErrors)
                    assertTrue("no frames played at $rate/$bits", stats.framesPlayed > 0L)
                }
            }
        }
    }

    @Test fun closingDuringAccessRejectsFurtherWritesAndReleasesOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val device = UsbAudioDeviceManager.findAudioDevices(context).firstOrNull()
        assumeTrue("No authorized USB DAC", device != null && UsbAudioDeviceManager.hasPermission(context, device))
        checkNotNull(UsbAudioDeviceManager.openSession(context, device!!)).use { session ->
            val stream = checkNotNull(session.openPcmStream(48_000, 16, 2))
            val silence = ByteBuffer.allocateDirect(stream.frameBytes * 64)
            val writer = Executors.newSingleThreadExecutor()
            val writing = CountDownLatch(1)
            try {
                val task = writer.submit {
                    while (!stream.isClosed) {
                        silence.clear()
                        stream.write(silence)
                        stream.stats()
                        stream.setSoftwareGainQ15(0)
                        writing.countDown()
                    }
                    stream.close()
                }
                assertTrue(writing.await(3, TimeUnit.SECONDS))
                session.beginClose()
                session.close()
                task.get(3, TimeUnit.SECONDS)
                stream.close()
                assertEquals(null, stream.stats())
                assertEquals(-1, stream.write(silence))
                assertTrue(!stream.start())
            } finally {
                session.beginClose()
                writer.shutdownNow()
            }
        }
    }

    @Test fun pcm24BitFullRingSaturationNeverMisalignsOrStalls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val device = UsbAudioDeviceManager.findAudioDevices(context).firstOrNull()
        assumeTrue("No USB Audio DAC connected", device != null)
        assumeTrue("USB Audio permission not granted", UsbAudioDeviceManager.hasPermission(context, device!!))

        val session = UsbAudioDeviceManager.openSession(context, device)
        assertNotNull("openSession failed", session)
        session!!.use { s ->
            val stream = s.openPcmStream(96_000, 24, 2)
            assertNotNull("openStream 96k/24bit failed", stream)
            stream!!.use { st ->
                assertEquals("expected 24-bit stereo frame size", 6, st.frameBytes)
                // Write chunks larger than a power-of-2 ring without starting IO to saturate ring completely.
                val chunk = ByteBuffer.allocateDirect(6 * 4096)
                var totalWrote = 0
                var guard = 0
                while (guard++ < 64) {
                    chunk.clear()
                    val w = st.write(chunk)
                    assertTrue("negative write=$w", w >= 0)
                    assertEquals("partial 24-bit stereo frame written: $w", 0, w % 6)
                    totalWrote += w
                    if (w == 0) break
                }
                assertTrue("expected saturated ring bytes > 0", totalWrote > 0)
                val statsBefore = st.stats()!!
                assertEquals("framesPlayed must stay 0 before IO starts", 0L, statsBefore.framesPlayed)
                assertEquals("framesWritten must match exact full frames", (totalWrote / 6).toLong(), statsBefore.framesWritten)
                assertTrue(st.start())
                Thread.sleep(200L)
                val statsAfter = st.stats()!!
                assertTrue("expected framesPlayed > 0", statsAfter.framesPlayed > 0L)
                assertTrue(
                    "framesPlayed (${statsAfter.framesPlayed}) exceeded framesWritten (${statsAfter.framesWritten})",
                    statsAfter.framesPlayed <= statsAfter.framesWritten,
                )
                assertEquals(0L, statsAfter.urbErrors)
                assertEquals(0L, statsAfter.pktErrors)
            }
        }
    }

    @Test fun nativeDsdModeSelectionMatchesSafetyGate() {
        val nicehckRaw = decodeHex(NICEHCK_HEX)
        val nicehckRates = intArrayOf(8_000, 16_000, 32_000, 44_100, 48_000, 96_000, 192_000, 384_000)
        val nicehckRes = NativeUsbAudio.nativeSelectDsdMode(
            rawDesc = nicehckRaw,
            clockRates = nicehckRates,
            isHighSpeed = true,
            dsdBitRate = 2_822_400,
            channels = 2,
            exclusiveUsbActive = true,
            dspActive = false,
            speedIsUnity = true,
            swVolumeIsUnity = true,
            allowNativeDsd = true,
            preferU32Le = false,
        )
        assertNotNull(nicehckRes)
        assertEquals(DsdOutputMode.PCM_FALLBACK.code, nicehckRes!![0])
        assertEquals(DsdBlockReason.NO_DAC_SUPPORT.code, nicehckRes[1])

        // Synthetic XMOS-like UAC2 descriptor: alt1 PCM 24-bit (mps 288), alt2 RAW_DATA 32-bit (mps 384).
        val xmosRaw = buildSyntheticXmosDescriptor()
        val xmosRates = intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)
        val xmosDesc = NativeUsbAudio.parseDescriptor(xmosRaw)
        assertNotNull(xmosDesc)

        // Native DSD128 -> matches Kotlin selectDsdOutputMode 1:1.
        val nativeRes = NativeUsbAudio.nativeSelectDsdMode(
            xmosRaw, xmosRates, true, 5_644_800, 2,
            exclusiveUsbActive = true, dspActive = false, speedIsUnity = true,
            swVolumeIsUnity = true, allowNativeDsd = true, preferU32Le = false,
        )!!
        val nativeKt = selectDsdOutputMode(
            5_644_800, 2, true, false, true, true, xmosDesc, xmosRates, true,
            allowNativeDsd = true, preferU32Le = false,
        )
        assertEquals(nativeKt.mode.code, nativeRes[0])
        assertEquals(DsdOutputMode.NATIVE_U32_BE.code, nativeRes[0])
        assertEquals(nativeKt.usbSampleRate, nativeRes[3])

        // DoP DSD64 when Native disabled.
        val dopRes = NativeUsbAudio.nativeSelectDsdMode(
            xmosRaw, xmosRates, true, 2_822_400, 2,
            exclusiveUsbActive = true, dspActive = false, speedIsUnity = true,
            swVolumeIsUnity = true, allowNativeDsd = false, preferU32Le = false,
        )!!
        assertEquals(DsdOutputMode.DOP_S24_3LE.code, dopRes[0])
        assertEquals(176_400, dopRes[3])

        // Safety gate blocks DSP active.
        val dspBlocked = NativeUsbAudio.nativeSelectDsdMode(
            xmosRaw, xmosRates, true, 2_822_400, 2,
            exclusiveUsbActive = true, dspActive = true, speedIsUnity = true,
            swVolumeIsUnity = true, allowNativeDsd = true, preferU32Le = false,
        )!!
        assertEquals(DsdOutputMode.PCM_FALLBACK.code, dspBlocked[0])
        assertEquals(DsdBlockReason.DSP_ACTIVE.code, dspBlocked[1])
    }

    @Test fun parsesOnlyFirstConfigAndPrefersWritableClockInSelector() {
        val raw = buildMultiConfigSelectorDescriptor()
        val desc = NativeUsbAudio.parseDescriptor(raw)
        assertNotNull(desc)
        desc!!
        assertEquals(2, desc.uacVersion)
        // Must pick writable clock 41 (0x29), NOT fixed clock 40 (0x28)
        assertEquals(41, desc.clockId)
        // Must NOT include Config 2's UAC1 alt setting
        assertEquals(1, desc.alts.size)
        assertEquals(2, desc.alts[0].uacVersion)
        assertEquals(24, desc.alts[0].bitResolution)
    }

    private fun buildMultiConfigSelectorDescriptor(): ByteArray {
        val config1 = listOf(
            // Config 1 header (total length patched below)
            "09020000020100c032",
            // AC interface 0 alt 0 (header 9 + cs40 8 + cs41 8 + sel50 8 + IT 17 + OT 12 = 62 = 0x3e)
            "090400000001012000",
            "0924010002083e0000",
            // Clock source 40 (0x28), bmControls=0x01 (read-only)
            "08240a2803010000",
            // Clock source 41 (0x29), bmControls=0x03 (read+write)
            "08240a2903030000",
            // Clock selector 50 (0x32), 2 inputs: [40, 41]
            "08240b3202282900",
            // Input terminal id=1 linked to selector 50 (0x32) -> Output terminal id=3
            "1124020101010032020300000000000000",
            "0c2403030103000132000000",
            // AS interface 1 alt 0
            "090401000001022000",
            // AS interface 1 alt 1: UAC2 PCM 24-bit subslot 3, ep 0x01 async mps=288
            "090401010101022000",
            "10240101000101000000020300000000",
            "062402010318",
            "07050105200101",
            "0825010000000000",
        )
        val config2 = listOf(
            // Config 2 header (UAC1 legacy mode, must be ignored)
            "09020000020200c032",
            "090400000001010000",
            "090401010101020000",
            "07240101010100",
            "0b2402010202100180bb00",
            "07050105c00001",
        )
        val dev = decodeHex("12010002ef020140b1200800000101020002")
        val c1 = decodeHex(config1.joinToString(""))
        c1[2] = (c1.size and 0xFF).toByte()
        c1[3] = ((c1.size ushr 8) and 0xFF).toByte()
        val c2 = decodeHex(config2.joinToString(""))
        c2[2] = (c2.size and 0xFF).toByte()
        c2[3] = ((c2.size ushr 8) and 0xFF).toByte()
        return dev + c1 + c2
    }

    private fun buildSyntheticXmosDescriptor(): ByteArray {
        val parts = listOf(
            // Device descriptor (18 bytes)
            "12010002ef020140b1200800000101020001",
            // Config descriptor (placeholder total length patched below)
            "09020000020100c032",
            // AC interface 0 alt 0 (header 9 + clock 8 + IT 17 + OT 12 = 46 = 0x2e)
            "090400000001012000",
            "0924010002082e0000",
            // Clock source id=41 (0x29), internal programmable, r/w freq
            "08240a2903070000",
            // Input terminal id=1 -> Output terminal id=3
            "1124020101010029020300000000000000",
            "0c2403030103000129000000",
            // AS interface 1 alt 0 (zero bandwidth)
            "090401000001022000",
            // AS interface 1 alt 1: PCM 24-bit subslot 3, ep 0x01 async mps=288
            "090401010101022000",
            "10240101000101000000020300000000",
            "062402010318",
            "07050105200101",
            "0825010000000000",
            // AS interface 1 alt 2: RAW_DATA (0x80000000 LE) subslot 4, ep 0x01 async mps=384
            "090401020101022000",
            "10240101000100000080020300000000",
            "062402010420",
            "07050105800101",
            "0825010000000000",
        )
        val raw = decodeHex(parts.joinToString(""))
        val totalLen = raw.size - 18
        raw[20] = (totalLen and 0xFF).toByte()
        raw[21] = ((totalLen ushr 8) and 0xFF).toByte()
        return raw
    }

    private fun decodeHex(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    private companion object {
        const val NICEHCK_HEX =
            "12010102ef020140cb0695150100010200010902a601040104a032080b000301002000090400000001012000" +
                "09240100020473000008240a090307000011240201010100090203000000000000001224060201030000000c00" +
                "00000c000000040c240303010304020900000008240a0a030700000c240306010100050a0000000e2406050403" +
                "0000000c00000006112402040102030a0101000000000000000904010000010220000904010101010220001024" +
                "01010001010000000203000000000624020102100705010dc00001082501000002020009040102010102200010" +
                "2401010001010000000203000000000624020103180705010d2001010825010000020200090401030101022000" +
                "102401010001010000000203000000000624020104200705010d80010108250100000202000904020000010220" +
                "00090402010101022000102401060001010000000101000000000624020102100705810d180001082501000002" +
                "0200090402020101022000102401060501010000000101000000000624020103180705810d2400010825010000" +
                "020200080b030103000000090403000103000000092111010001223f0007058303400007"
    }
}
