package com.leyu.melora.playback

import com.leyu.melora.ui.settings.graphicEqGainAt
import com.leyu.melora.ui.settings.graphicEqTrackFraction
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphicEqTest {
    @Test
    fun railGivesFineAdjustmentMostOfItsTravelAndPreservesEveryDbStep() {
        assertEquals(0f, graphicEqTrackFraction(-30f), 0.0001f)
        assertEquals(0.2f, graphicEqTrackFraction(-6f), 0.0001f)
        assertEquals(0.5f, graphicEqTrackFraction(0f), 0.0001f)
        assertEquals(0.8f, graphicEqTrackFraction(6f), 0.0001f)
        assertEquals(1f, graphicEqTrackFraction(30f), 0.0001f)
        for (step in -300..300) {
            val gain = step / 10f
            assertEquals(gain, graphicEqGainAt(graphicEqTrackFraction(gain)), 0.0001f)
        }
    }

    @Test
    fun eachFrequencyHasExactlyOneGainAndFlatBypasses() {
        assertEquals(listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16_000), GraphicEq.frequencies)
        val flat = GraphicEq()
        assertEquals(List(10) { 0f }, flat.gains)
        assertFalse(flat.active)
        assertTrue(GraphicEq(List(10) { if (it == 0) -30f else 0f }).active)
        assertTrue(GraphicEq(List(10) { if (it == 9) 30f else 0f }).active)
    }

    @Test
    fun switchingToPresetOrOffKeepsOnlyTheLastManualCurve() {
        val curve = GraphicEq(List(10) { it / 10f })
        val manual = SoundTuning(SoundTuning.MANUAL, curve, concert = true)
        for (tone in AudioEffects.tones + AudioEffects.preset(AudioEffects.OFF)) {
            val selected = manual.copy(tone = tone.id, concert = false)
            val restored = SoundTuning.decode(JSONObject(selected.encode().toString()))
            assertEquals(selected, restored)
            assertEquals(tone.equalizer, restored.curve)
            assertEquals(curve, restored.copy(tone = SoundTuning.MANUAL).curve)
        }
    }

    @Test
    fun rejectsUnknownToneAndMalformedSettings() {
        fun settings() = SoundTuning().encode()
        assertThrows(IllegalArgumentException::class.java) { SoundTuning.decode(settings().put("tone", "missing")) }
        assertThrows(IllegalArgumentException::class.java) { SoundTuning.decode(settings().put("manual", org.json.JSONArray())) }
        val invalid = settings()
        invalid.getJSONArray("manual").put(3, 35)
        assertThrows(IllegalArgumentException::class.java) { SoundTuning.decode(invalid) }
    }

    @Test
    fun malformedCurvesAreRejected() {
        for (size in listOf(0, 9, 11)) {
            assertThrows(IllegalArgumentException::class.java) { GraphicEq(List(size) { 0f }) }
        }
        for (invalid in listOf(-30.1f, 30.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { GraphicEq(List(10) { invalid }) }
        }
    }
}
