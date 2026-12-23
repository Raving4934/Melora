package com.leyu.melora.playback

import com.leyu.melora.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class AudioEffectsSupportTest {
    @Test
    fun presetCurvesDescribeToneRatherThanHiddenGlobalAttenuation() {
        AudioEffects.tones.filterNot { it == AudioEffects.flat }.forEach { preset ->
            val curve = preset.equalizer.bands.map { it.frequencyHz to it.gainDb }
            assertNotNull("${preset.id} 应有曲线", curve.takeIf { it.isNotEmpty() })
            assertTrue(curve.zipWithNext().all { (a, b) -> a.first < b.first })
            assertTrue(curve.all { it.second.isFinite() && it.second in -12f..6f })
            assertTrue("${preset.id} 应保留可感知的相对音色", curve.maxOf { it.second } > curve.minOf { it.second })
        }
    }

    @Test
    fun offHasNoFiltersOrRoomAndPresetsAreNotDuplicateCurves() {
        assertTrue(AudioEffects.preset("off").equalizer.bands.isEmpty())
        assertFalse(AudioEffects.preset("off").concert)
        assertEquals(AudioEffects.tones.size, AudioEffects.tones.map { it.equalizer.bands }.toSet().size)
    }
    @Test
    fun speechHasOneCatalogEntryAndReducesBassWithoutReverb() {
        assertEquals(AudioEffects.presets.size, AudioEffects.presets.map { it.id }.toSet().size)
        val speech = AudioEffects.preset("speech")
        val curve = speech.equalizer.bands.associate { it.frequencyHz to it.gainDb }
        assertFalse(speech.concert)
        assertTrue(curve.getValue(62f) < curve.getValue(2000f))
        assertTrue(curve.getValue(8000f) < curve.getValue(2000f))
    }

    @Test
    fun oldPresetIdsArePreservedAndUnknownSettingsHaveADefinedFallback() {
        for (id in listOf("off", "pop", "vocal", "rock", "concert", "bass", "speech")) {
            assertEquals(id, AudioEffects.preset(id).id)
        }
        assertEquals("off", AudioEffects.preset("broken").id)
    }

    @Test
    fun selectedPresetIsNotPresentedAsActiveUntilApplicationSucceeds() {
        for (phase in listOf(AudioEffects.Phase.Idle, AudioEffects.Phase.Applying, AudioEffects.Phase.Failed)) {
            assertFalse(AudioEffects.State("speech", phase).active)
        }
        assertTrue(AudioEffects.State("speech", AudioEffects.Phase.Applied).active)
        assertFalse(AudioEffects.State("off", AudioEffects.Phase.Applied).active)
        val applied = AudioEffects.State("speech", AudioEffects.Phase.Applied)
        assertEquals(R.string.dsp_ready, AudioEffects.statusLabel("speech", applied, playing = false))
        assertEquals(R.string.dsp_selected, AudioEffects.statusLabel("speech", applied, playing = true))
        assertEquals(R.string.dsp_waiting, AudioEffects.statusLabel("speech", applied.copy(presetId = "pop"), playing = false))
        assertEquals(R.string.dsp_failed, AudioEffects.statusLabel("speech", applied.copy(phase = AudioEffects.Phase.Failed), playing = true))
    }

    @Test
    fun allEightTonesAreAvailableWithoutAddingReverb() {
        assertEquals(listOf("flat", "pop", "vocal", "bass", "rock", "soft", "warm", "speech"), AudioEffects.tones.map { it.id })
        assertFalse(AudioEffects.tones.any { it.concert })
    }

    @Test fun quickTonesTemporarilyReplaceCalibrationAndKeepRoomIndependent() {
        val custom = ParametricEq(true, -4f)
        val start = EqProfiles(concert = true).edit("", custom)
        for (tone in AudioEffects.tones) {
            val selected = start.toggle("pop", null).let { if (tone.id == "pop") it else it.toggle(tone.id, null) }
            assertEquals(tone.equalizer, selected.forDevice(null))
            assertTrue(selected.output(null).concert)
            assertEquals(start, selected.toggle(tone.id, null))
            assertEquals(selected, EqProfiles.decode(selected.encode()))
        }
    }

    @Test fun oldBackupCollapsesIntoOneEditableChainExactlyOnce() {
        val old = JSONObject().put("audioEffectPreset", "concert")
            .put("parametricEq", ParametricEq(true, -3f, List(20) { ParametricEq.Band(gainDb = 1f) }).encodeSettings())
        val normalized = BackupSettings.normalize(old)
        assertFalse(normalized.has("audioEffectPreset"))
        val profiles = EqProfiles.decode(normalized.getJSONObject("parametricEq"))
        assertTrue(profiles.concert)
        assertEquals(30, profiles.forDevice(null).bands.size)
        assertEquals(profiles, EqProfiles.decode(BackupSettings.normalize(normalized).getJSONObject("parametricEq")))
        assertTrue(old.has("audioEffectPreset"))
    }

    @Test fun disablingAnImportedHallToneNeverReplacesDormantCalibration() {
        val original = ParametricEq(false, -5f, listOf(ParametricEq.Band(gainDb = 3f)))
        val migrated = EqProfiles.migrate(EqProfiles().edit("", original), "concert")
        val disabled = migrated.applyQuick(migrated.forDevice(null).copy(enabled = false), null)
        assertFalse(disabled.forDevice(null).active)
        assertEquals(original, disabled.profiles.getValue(""))
        assertEquals(original, migrated.restoreFor(null).forDevice(null))
        assertTrue(migrated.restoreFor(null).concert)
    }

    @Test fun partialLegacyRestoreIsIdempotentAndDoesNotAppendFiltersToModernProfiles() {
        val original = MeloraSettings.eqProfiles.value
        val device = "e".repeat(32)
        val full = ParametricEq(true, -3f, List(30) { ParametricEq.Band(gainDb = 1f) })
        val start = EqProfiles().bind(device, true).create("DAC", full).choose("DAC", device)
        try {
            MeloraSettings.updateEqProfiles(start)
            repeat(2) {
                BackupSettings.apply(BackupSettings.normalize(JSONObject().put("audioEffectPreset", "concert")))
                val now = MeloraSettings.eqProfiles.value
                assertTrue(now.concert)
                assertEquals(start.profiles, now.profiles)
                assertEquals(AudioEffects.stageTone.equalizer, now.forDevice(device))
                assertEquals(full, now.restoreFor(device).forDevice(device))
            }
            BackupSettings.apply(BackupSettings.normalize(JSONObject().put("audioEffectPreset", "off")))
            assertEquals(start, MeloraSettings.eqProfiles.value)
            assertEquals(start, EqProfiles.decode(start.encode(), "vocal"))
        } finally { MeloraSettings.updateEqProfiles(original) }
    }

    @Test fun togglesAndBackupRespectStoredDeviceBindingsAndUnknownIds() {
        val original = MeloraSettings.eqProfiles.value
        val device = "a".repeat(32)
        try {
            val start = EqProfiles().bind(device, true).create("DAC", ParametricEq()).choose("DAC", device)
            MeloraSettings.updateEqProfiles(start)
            repeat(3) {
                MeloraSettings.toggleTone("speech", device)
                assertEquals("speech", MeloraSettings.eqProfiles.value.output(device).id)
                assertEquals("off", MeloraSettings.eqProfiles.value.output(null).id)
                MeloraSettings.toggleTone("speech", device)
                assertEquals(start, MeloraSettings.eqProfiles.value)
            }
            MeloraSettings.toggleTone("speech", device)
            val backup = BackupSettings.collect()
            MeloraSettings.toggleTone("pop", device)
            BackupSettings.apply(BackupSettings.normalize(backup))
            for (id in listOf("invalid", 17)) {
                BackupSettings.apply(BackupSettings.normalize(JSONObject().put("audioEffectPreset", id)))
                assertEquals("speech", MeloraSettings.eqProfiles.value.output(device).id)
            }
        } finally { MeloraSettings.updateEqProfiles(original) }
    }

    @Test
    fun processorReportsAreTheOnlySourceOfAppliedStateAndResetClearsThem() {
        AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applied))
        assertTrue(AudioEffects.state.value.active)
        AudioEffects.resetState()
        assertFalse(AudioEffects.state.value.active)
        assertEquals(AudioEffects.Phase.Idle, AudioEffects.state.value.phase)
    }
}
