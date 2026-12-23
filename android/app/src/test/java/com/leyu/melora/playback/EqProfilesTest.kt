package com.leyu.melora.playback

import android.media.AudioDeviceInfo.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EqProfilesTest {
    private val dac = checkNotNull(eqDeviceKey(TYPE_USB_DEVICE, "DAC", "card=2"))
    private val wired = checkNotNull(eqDeviceKey(TYPE_WIRED_HEADPHONES, "Jack", ""))
    private val adjusted = ParametricEq(enabled = true, preampDb = -3f)

    @Test fun migratedProfilesRetainIndependentBindingsAcrossRestoreAndDeletion() {
        val old = EqProfiles.decode(adjusted.encodeSettings())
        assertEquals(adjusted, old.forDevice(null))
        val profiles = old.bind(dac, true).create("Desk", ParametricEq()).choose("Desk", dac)
            .bind(wired, true).choose("Desk", wired).rename("Desk", "Headphones")
        assertEquals(adjusted, profiles.forDevice(null))
        assertEquals(ParametricEq(), profiles.forDevice(dac))
        assertEquals("Headphones", profiles.nameFor(wired))
        assertEquals(profiles, EqProfiles.decode(JSONObject(profiles.encode().toString())))
        assertEquals(adjusted, profiles.bind(dac, false).forDevice(dac))
        assertEquals(old, profiles.choose("Headphones", null).remove("Headphones"))
    }

    @Test fun choosingSavedProfileClearsOverrideOnlyForItsOwnDevice() {
        val start = EqProfiles().create("Headphones", adjusted).choose("Headphones", null)
            .bind(dac, true).bind(wired, true)
        val tones = start.toggle("pop", dac).toggle("speech", wired)
        assertTrue(tones.isProfileActive("Headphones", null))
        assertFalse(tones.isProfileActive("Headphones", dac))
        assertEquals("pop", tones.activeTone(dac))
        assertEquals("speech", tones.activeTone(wired))
        val restored = tones.choose("Headphones", dac)
        assertEquals(adjusted, restored.forDevice(dac))
        assertTrue(restored.isProfileActive("Headphones", dac))
        assertNull(restored.activeTone(dac))
        assertEquals("speech", restored.activeTone(wired))
        assertEquals(start.profiles, restored.profiles)
    }

    @Test fun quickAdjustmentAndPresetSelectionNeverChangeSavedProfiles() {
        val start = EqProfiles().create("Headphones", adjusted).choose("Headphones", null).bind(dac, true)
        val pop = AudioEffects.preset("pop")
        val applied = start.applyQuick(pop.equalizer, dac)
        assertTrue(applied.hasQuickAdjustment(dac))
        assertFalse(applied.isProfileActive("Headphones", dac))
        assertNull(applied.activeTone(dac))
        assertEquals(adjusted, applied.forDevice(null))
        assertEquals(pop.equalizer, applied.forDevice(dac))
        assertEquals(applied, EqProfiles.decode(JSONObject(applied.encode().toString())))
        val named = applied.create("Party", applied.forDevice(dac)).choose("Party", dac)
        assertTrue(named.isProfileActive("Party", dac))
        assertNull(named.activeTone(dac))
        assertEquals(adjusted, named.profiles.getValue("Headphones"))
        assertEquals(pop.equalizer, named.forDevice(dac))
        assertEquals(named, named.toggle("pop", dac).restoreFor(dac))
    }

    @Test fun bindingCopiesCurrentSoundAndUnbindingFollowsGlobalSelection() {
        val start = EqProfiles().edit("", adjusted).toggle("pop", null)
        val bound = start.bind(dac, true)
        assertEquals("pop", bound.activeTone(dac))
        val independentlyAdjusted = bound.applyQuick(ParametricEq(), dac)
        assertEquals("pop", independentlyAdjusted.activeTone(null))
        assertEquals(adjusted, independentlyAdjusted.restoreFor(dac).forDevice(dac))
        assertEquals(start, independentlyAdjusted.bind(dac, false))
    }

    @Test fun oldQuickBackupRetainsActiveSoundAndSavedDefaultParameters() {
        val saved = EqProfiles().edit("", adjusted).create("Studio", ParametricEq(true, -2f))
            .choose("Studio", null).bind(dac, true).choose("", dac)
        val legacy = saved.encode().apply {
            remove("overrides")
            put("quick", JSONObject(mapOf("" to "pop", "Studio" to "speech")))
        }
        val restored = EqProfiles.decode(legacy, "vocal")
        assertEquals(listOf("", "Studio"), restored.savedNames)
        assertEquals("pop", restored.activeTone(dac))
        assertEquals("speech", restored.activeTone(null))
        assertEquals(saved, restored.choose("", dac).choose("Studio", null))
        assertEquals(restored, EqProfiles.decode(JSONObject(restored.encode().toString()), "vocal"))
    }

    @Test fun acceptsOnlyUniqueNamesAndExistingTargets() {
        val profiles = EqProfiles().create("Jazz", adjusted)
        for (name in listOf("", " Jazz", "jazz", "Default", "默认", "A\nB", "x".repeat(41))) {
            assertThrows(IllegalArgumentException::class.java) { profiles.create(name, adjusted) }
        }
        assertThrows(IllegalArgumentException::class.java) { profiles.remove("") }
        assertThrows(IllegalArgumentException::class.java) { profiles.copy(bindings = mapOf(dac to "Missing")) }
        val invalid = profiles.encode()
        val entries = invalid.getJSONArray("profiles")
        entries.put(entries.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { EqProfiles.decode(invalid) }
    }

    @Test fun devicesSurviveRenumberingAndPersistNoRawBluetoothAddress() {
        assertEquals(dac, eqDeviceKey(TYPE_USB_HEADSET, "DAC", "card=9"))
        assertNotEquals(dac, eqDeviceKey(TYPE_USB_DEVICE, "Other", "card=2"))
        assertEquals(wired, eqDeviceKey(TYPE_WIRED_HEADSET, "Jack", ""))
        assertNull(eqDeviceKey(TYPE_HDMI, "Monitor", ""))
        val mac = "A1:23:45:67:89:AB"
        val key = checkNotNull(eqDeviceKey(TYPE_BLUETOOTH_A2DP, "BT", mac))
        assertEquals(key, eqDeviceKey(TYPE_BLE_HEADSET, "Renamed", mac.lowercase()))
        assertNotEquals(key, eqDeviceKey(TYPE_BLUETOOTH_A2DP, "BT", ""))
        assertEquals(eqDeviceKey(TYPE_BLUETOOTH_A2DP, "BT", ""),
            eqDeviceKey(TYPE_BLUETOOTH_A2DP, "BT", "02:00:00:00:00:00"))
        assertFalse(EqProfiles().bind(key, true).encode().toString().contains(mac))
    }

    @Test fun reopeningTrackDoesNotSwitchBackToDefaultBeforeRouteIsKnown() {
        val device = EqDevice(dac, "USB")
        val signal = OutputSignal(AudioOutputMode.Auto, "", "", "", "", "", "", eqDevice = device, routed = true)
        try {
            AudioOutputSignal.publish(signal)
            AudioOutputSignal.publish(null)
            AudioOutputSignal.publish(signal.copy(eqDevice = null, routed = false))
            assertEquals(device, AudioOutputSignal.eqDevice.value)
            AudioOutputSignal.publish(signal.copy(eqDevice = null))
            assertNull(AudioOutputSignal.eqDevice.value)
        } finally {
            AudioOutputSignal.reset()
        }
    }
}
