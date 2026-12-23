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
        val profiles = old.bind(dac, true).duplicate("Desk", dac).edit("Desk", ParametricEq())
            .bind(wired, true).choose("Desk", wired).rename("Desk", "Headphones")
        assertEquals(adjusted, profiles.forDevice(null))
        assertEquals(ParametricEq(), profiles.forDevice(dac))
        assertEquals("Headphones", profiles.nameFor(wired))
        assertEquals(profiles, EqProfiles.decode(JSONObject(profiles.encode().toString())))
        assertEquals(adjusted, profiles.bind(dac, false).forDevice(dac))
        assertEquals(old, profiles.choose("Headphones", null).remove("Headphones"))
    }

    @Test fun acceptsOnlyUniqueNamesAndExistingTargets() {
        val profiles = EqProfiles().duplicate("Jazz", null)
        for (name in listOf("", " Jazz", "jazz", "Default", "默认", "A\nB", "x".repeat(41))) {
            assertThrows(IllegalArgumentException::class.java) { profiles.duplicate(name, null) }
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
