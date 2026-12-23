package com.leyu.melora.playback

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ParametricEqResponseTest {
    @Test
    fun previewMatchesTheAudioEngineForCascadedFiltersAndPreamp() {
        val equalizer = ParametricEq(true, -4f, listOf(
            ParametricEq.Band(ParametricEq.Type.LowShelf, 320f, -5.5f, 0.7f),
            ParametricEq.Band(ParametricEq.Type.Peak, 997f, 11f, 2.2f),
            ParametricEq.Band(ParametricEq.Type.HighShelf, 3900f, 3f, 0.71f),
            ParametricEq.Band(ParametricEq.Type.Peak, 997f, 10f, 50f, enabled = false),
        ))
        val frequencies = doubleArrayOf(80.0, 997.0, 8_000.0)
        val preset = AudioEffects.preset(AudioEffects.OFF).copy(equalizer = equalizer)
        for (sampleRate in listOf(44_100, 48_000, 96_000)) {
            val expected = PcmEffectsEngine.equalizerResponseDb(equalizer, sampleRate, frequencies)
            frequencies.forEachIndexed { index, frequency ->
                val engine = PcmEffectsEngine(sampleRate, 1, preset)
                val input = FloatArray(1)
                val output = FloatArray(1)
                var inputPower = 0.0
                var outputPower = 0.0
                repeat(sampleRate * 2) { frame ->
                    input[0] = (0.02 * sin(2 * PI * frequency * frame / sampleRate)).toFloat()
                    engine.processFrame(input, output)
                    if (frame >= sampleRate) {
                        inputPower += input[0].toDouble() * input[0]
                        outputPower += output[0].toDouble() * output[0]
                    }
                }
                assertEquals("$sampleRate Hz, $frequency Hz tone", expected[index],
                    10 * log10(outputPower / inputPower), 0.001)
            }
        }
    }

    @Test
    fun previewBypassesDisabledProfilesAndSkipsBandsAtOrAboveNyquist() {
        val band = ParametricEq.Band(ParametricEq.Type.Peak, 22_050f, 16f, 4f)
        val equalizer = ParametricEq(true, -6f, listOf(band))
        val frequencies = doubleArrayOf(10.0, 12_000.0, 22_050.0)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0),
            PcmEffectsEngine.equalizerResponseDb(equalizer.copy(enabled = false), 44_100, frequencies), 0.0)
        assertArrayEquals(doubleArrayOf(-6.0, -6.0, -6.0),
            PcmEffectsEngine.equalizerResponseDb(equalizer, 44_100, frequencies), 0.0)
        val active = PcmEffectsEngine.equalizerResponseDb(equalizer, 96_000, frequencies)
        assertEquals(10.0, active.last(), 0.001)
    }
}
