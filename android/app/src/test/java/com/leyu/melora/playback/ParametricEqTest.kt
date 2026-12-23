package com.leyu.melora.playback

import com.leyu.melora.playback.ParametricEq.Band
import com.leyu.melora.playback.ParametricEq.Type
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ParametricEqTest {
    @Test
    fun autoEqRetainsPreampAllFilterParametersAndDisabledBands() {
        val eq = ParametricEq.parseAutoEq(
            "\uFEFF# Test profile\r\nPreamp: -7.3 dB\r\n" +
                "Filter 1: ON LSC Fc 105 Hz Gain 6.5 dB Q 0.70\r\n" +
                "Filter 2: OFF PK Fc 1e3 Hz Gain -2.7 dB Q 1.14\r\n" +
                "Filter 3: on HSC Fc 10000 Hz Gain +3.1 dB Q .7 # treble shelf",
        )
        assertEquals(
            ParametricEq(true, -7.3f, listOf(
                Band(Type.LowShelf, 105f, 6.5f, 0.7f),
                Band(Type.Peak, 1000f, -2.7f, 1.14f, enabled = false),
                Band(Type.HighShelf, 10000f, 3.1f, 0.7f),
            )),
            eq,
        )
        assertTrue(eq.active)
        assertFalse(eq.copy(enabled = false).active)
        assertFalse(ParametricEq(enabled = true, bands = listOf(Band())).active)
    }

    @Test
    fun malformedOrOversizedProfilesCannotPartiallyApply() {
        val row = "Filter 1: ON PK Fc 105 Hz Gain 5 dB Q 0.7"
        for (text in listOf(
            "",
            "# Empty profile",
            "$row\n$row",
            "$row\nInclude: other.txt",
            "$row\nPreamp: -5 dB\nPreamp: -3 dB",
            "$row\nPreamp: 1e50 dB",
            row.replace("105", "0"),
            row.replace("Gain 5", "Gain 31"),
            row.replace("Q 0.7", "Q -1"),
            row.replace("PK", "AP"),
            (1..ParametricEq.MAX_AUTO_EQ_BANDS + 1).joinToString("\n") { row.replace("Filter 1", "Filter $it") },
            "#".repeat(ParametricEq.MAX_AUTO_EQ_TEXT + 1) + "\n$row",
        )) {
            assertThrows(IllegalArgumentException::class.java) { ParametricEq.parseAutoEq(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { Band(gainDb = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { Band(q = Float.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { ParametricEq(preampDb = Float.NEGATIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { ParametricEq(bands = List(ParametricEq.MAX_BANDS + 1) { Band() }) }
    }

    @Test
    fun peakingCenterShelfEndpointsAndPreampHaveExpectedResponse() {
        assertEquals(3.0, response(Band(gainDb = 9f), 1000.0, preamp = -6f), 0.005)
        assertEquals(-6.0, response(Band(gainDb = -6f), 1000.0), 0.005)
        for ((type, passband, boostedBand) in listOf(
            Triple(Type.LowShelf, 12_000.0, 50.0),
            Triple(Type.HighShelf, 50.0, 12_000.0),
        )) {
            val band = Band(type, 1000f, 6f)
            assertEquals(0.0, response(band, passband), 0.03)
            assertEquals(3.0, response(band, 1000.0), 0.005)
            assertEquals(6.0, response(band, boostedBand), 0.03)
        }
        val wide = response(Band(gainDb = 6f, q = 0.5f), 1400.0)
        val narrow = response(Band(gainDb = 6f, q = 4f), 1400.0)
        assertTrue(wide > narrow + 3.0)
    }

    @Test
    fun selectedPresetAndEqualizerShareTheSameSignalWithoutExtraVoicing() {
        val voice = AudioEffects.preset("vocal")
        val eq = ParametricEq(true, -4f, listOf(Band(gainDb = 6f, q = 2f)))
        val stacked = levelDb(EqProfiles.migrate(EqProfiles().edit("", eq), "vocal").output(null), 1000.0)
        assertEquals(levelDb(voice, 1000.0) + 2.0, stacked, 0.006)
        val disabled = EqProfiles.migrate(EqProfiles().edit("", eq.copy(enabled = false)), "vocal").output(null)
        assertEquals(levelDb(voice, 1000.0), levelDb(disabled, 1000.0), 0.0)
    }

    @Test
    fun unsupportedFrequenciesAreSkippedUntilTheNextFormat() {
        val eq = ParametricEq(true, bands = listOf(Band(frequencyHz = 16_000f, gainDb = 12f)))
        val preset = off.copy(equalizer = eq)
        val belowNyquist = PcmEffectsEngine(32_000, 1, preset)
        val output = FloatArray(1)
        belowNyquist.processFrame(floatArrayOf(1f), output)
        assertEquals(1f, output.single(), 0f)
        assertTrue(belowNyquist.isBypassed)
        assertEquals(12.0, levelDb(preset, 16_000.0, rate = 96_000), 0.005)
        assertEquals(0.0, response(eq.bands.single().copy(enabled = false), 16_000.0, rate = 96_000), 0.0)
    }

    @Test
    fun editingTheSamePresetFadesToTheNewLevelAndThenBackToBypass() {
        val engine = PcmEffectsEngine(48_000, 1, off)
        val input = floatArrayOf(0.25f)
        val output = FloatArray(1)
        val edited = off.copy(equalizer = ParametricEq(true, -6.0206f))
        engine.request(edited)
        assertNull(engine.settledPresetId)
        var previous = input[0]
        repeat(2400) {
            engine.processFrame(input, output)
            assertTrue(output[0] <= previous + 0.000001f)
            assertTrue(abs(output[0] - previous) < 0.0001f)
            previous = output[0]
        }
        assertEquals(0.125f, output[0], 0.000001f)
        assertEquals(AudioEffects.OFF, engine.settledPresetId)
        assertFalse(engine.isBypassed)
        engine.request(off)
        repeat(2400) { engine.processFrame(input, output) }
        assertEquals(input[0], output[0], 0f)
        assertTrue(engine.isBypassed)
    }

    @Test
    fun normalizationAlonePreservesSpectrumAndLimitsBothChannelsTogether() {
        val boosted = off.copy(replayGain = 2f)
        assertEquals(6.0206, levelDb(boosted, 997.0), 0.00001)
        assertEquals(6.0206, levelDb(boosted, 5000.0), 0.00001)
        assertEquals(-6.0206, levelDb(off.copy(replayGain = 0.5f), 997.0), 0.00001)
        val engine = PcmEffectsEngine(48_000, 2, boosted)
        val output = FloatArray(2)
        engine.processFrame(floatArrayOf(0.9f, -0.45f), output)
        assertArrayEquals(floatArrayOf(0.98f, -0.49f), output, 0.000001f)
        engine.processFrame(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY), output)
        assertArrayEquals(floatArrayOf(0f, 0f), output, 0f)
        engine.processFrame(floatArrayOf(Float.MAX_VALUE, -1f), output)
        assertTrue(output.all { it.isFinite() && abs(it) <= 0.98f })
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f)) {
            val invalidPreset = off.copy(replayGain = invalid)
            assertTrue(PcmEffectsEngine(48_000, 1, invalidPreset).isBypassed)
        }
    }

    private val off = AudioEffects.preset(AudioEffects.OFF)

    private fun response(band: Band, signalHz: Double, preamp: Float = 0f, rate: Int = 48_000) =
        levelDb(off.copy(equalizer = ParametricEq(true, preamp, listOf(band))), signalHz, rate)

    private fun levelDb(preset: AudioEffects.Preset, signalHz: Double, rate: Int = 48_000): Double {
        val engine = PcmEffectsEngine(rate, 1, preset)
        val input = FloatArray(1)
        val output = FloatArray(1)
        var inputEnergy = 0.0
        var outputEnergy = 0.0
        repeat(rate) { frame ->
            input[0] = (0.01 * sin(2 * PI * signalHz * frame / rate)).toFloat()
            engine.processFrame(input, output)
            if (frame >= rate / 2) {
                inputEnergy += input[0].toDouble() * input[0]
                outputEnergy += output[0].toDouble() * output[0]
            }
        }
        return 10 * log10(outputEnergy / inputEnergy)
    }
}
