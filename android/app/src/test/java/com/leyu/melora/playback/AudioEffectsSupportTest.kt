package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class AudioEffectsSupportTest {
    @Test
    fun presetCurvesDescribeToneRatherThanHiddenGlobalAttenuation() {
        AudioEffects.tones.forEach { preset ->
            val gains = preset.equalizer.gains
            assertEquals(GraphicEq.frequencies.size, gains.size)
            assertTrue(gains.all { it in -12f..6f })
            assertTrue("${preset.id} 应保留可感知的相对音色", gains.max() > gains.min())
        }
    }

    @Test
    fun offHasNoFiltersOrRoomAndPresetsAreNotDuplicateCurves() {
        assertFalse(AudioEffects.preset(AudioEffects.OFF).enabled)
        assertEquals(AudioEffects.tones.size, AudioEffects.tones.map { it.equalizer.gains }.toSet().size)
    }

    @Test
    fun speechHasOneCatalogEntryAndReducesBassWithoutReverb() {
        assertEquals(AudioEffects.presets.size, AudioEffects.presets.map { it.id }.toSet().size)
        val speech = AudioEffects.preset("speech")
        val curve = GraphicEq.frequencies.zip(speech.equalizer.gains).toMap()
        assertFalse(speech.concert)
        assertTrue(curve.getValue(62) < curve.getValue(2000))
        assertTrue(curve.getValue(8000) < curve.getValue(2000))
    }

    @Test
    fun oldPresetIdsArePreservedAndUnknownSettingsHaveADefinedFallback() {
        for (id in listOf("off", "pop", "vocal", "rock", "concert", "bass", "speech")) {
            assertEquals(id, AudioEffects.preset(id).id)
        }
        assertEquals(AudioEffects.OFF, AudioEffects.preset("broken").id)
        assertEquals(AudioEffects.OFF, AudioEffects.preset("flat").id)
    }

    @Test
    fun selectedPresetIsNotPresentedAsActiveUntilApplicationSucceeds() {
        for (phase in listOf(AudioEffects.Phase.Idle, AudioEffects.Phase.Applying, AudioEffects.Phase.Failed)) {
            assertFalse(AudioEffects.State(AudioEffects.preset("speech"), phase).active)
        }
        assertTrue(AudioEffects.State(AudioEffects.preset("speech"), AudioEffects.Phase.Applied).active)
        assertFalse(AudioEffects.State(AudioEffects.preset("off"), AudioEffects.Phase.Applied).active)
        val flat = SoundTuning(tone = SoundTuning.MANUAL)
        assertFalse(AudioEffects.State(flat.preset, AudioEffects.Phase.Applied).active)
        assertTrue(AudioEffects.State(flat.copy(concert = true).preset, AudioEffects.Phase.Applied).active)
    }

    @Test
    fun allSevenTonesAreAvailableWithoutAddingReverb() {
        assertEquals(listOf("pop", "vocal", "bass", "rock", "soft", "warm", "speech"), AudioEffects.tones.map { it.id })
        assertFalse(AudioEffects.tones.any { it.concert })
    }

    @Test
    fun processorReportsAreTheOnlySourceOfAppliedStateAndResetClearsThem() {
        AudioEffects.report(AudioEffects.State(AudioEffects.preset("speech"), AudioEffects.Phase.Applied))
        assertTrue(AudioEffects.state.value.active)
        AudioEffects.resetState()
        assertFalse(AudioEffects.state.value.active)
        assertEquals(AudioEffects.Phase.Idle, AudioEffects.state.value.phase)
    }
}
