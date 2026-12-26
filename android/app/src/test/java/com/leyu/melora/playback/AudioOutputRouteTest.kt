package com.leyu.melora.playback

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputRouteTest {
    private class Output(var types: List<Int>)

    @Test
    fun bluetoothOutputDeviceClassificationMatchesMediaDevicesOnly() {
        assertTrue(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertTrue(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BLE_SPEAKER))
        assertTrue(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BLE_BROADCAST))
        assertTrue(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_HEARING_AID))
        assertFalse(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertFalse(isBluetoothAudioOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
    }

    @Test fun actualRouteDeterminesBluetoothEvenWithSeveralOutputs() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val output = Output(listOf(speaker))
        val route = AudioOutputRoute(Output::types)

        route.attach(output)
        route.refresh(output)
        assertFalse(route.bluetoothOutput.value)

        output.types = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        route.refresh(output)
        assertTrue(route.bluetoothOutput.value)

        output.types = listOf(speaker, AudioDeviceInfo.TYPE_BLE_HEARING_AID)
        route.refresh(output)
        assertTrue(route.bluetoothOutput.value)

        output.types = listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        route.refresh(output)
        assertFalse(route.bluetoothOutput.value)
    }

    @Test fun inactiveRouteClearsBluetoothAndResumeReadsItAgain() {
        val bluetooth = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)
        val output = Output(bluetooth)
        val route = AudioOutputRoute(Output::types)
        route.attach(output)
        route.refresh(output)
        assertTrue(route.bluetoothOutput.value)

        output.types = emptyList()
        route.refresh(output)
        assertFalse(route.bluetoothOutput.value)
        route.refresh(output)
        assertFalse(route.bluetoothOutput.value)

        output.types = bluetooth
        route.refresh(output)
        assertTrue(route.bluetoothOutput.value)
    }

    @Test fun onlyChangedActualUsbRouteRequiresAnotherConfiguration() {
        val route = AndroidTrackRoute()
        route.configure()
        route.observe(null, wired = false)
        assertFalse(route.changed)

        route.observe(7, wired = false)
        assertTrue(route.changed)
        route.configure()
        route.observe(7, wired = false)
        assertFalse(route.changed)

        route.observe(null, wired = false)
        assertTrue(route.changed)
        route.observe(7, wired = false)
        assertFalse(route.changed)

        route.observe(null, wired = true)
        assertTrue(route.wired == true)
        route.reset()
        assertNull(route.wired)
        route.observe(8, wired = false)
        assertFalse(route.changed)
    }

    @Test fun sameUsbIdAfterReconnectRequiresOneNewConfiguration() {
        val device = UsbDirectOutput.Endpoint(7001, AudioDeviceInfo.TYPE_USB_DEVICE, "fixture")
        val route = AndroidTrackRoute()
        UsbDirectOutput.added(device)
        try {
            val first = checkNotNull(UsbDirectOutput.connection(device))
            route.observe(device.id, wired = false, connection = first)
            route.configure()
            route.observe(device.id, wired = false, connection = first)
            assertFalse(route.changed)

            UsbDirectOutput.removed(device.id)
            route.observe(device.id, wired = false)
            assertFalse(route.changed)
            UsbDirectOutput.added(device.copy())
            val reconnected = checkNotNull(UsbDirectOutput.connection(device))
            route.observe(device.id, wired = false, connection = reconnected)
            assertTrue(route.changed)

            route.configure()
            UsbDirectOutput.added(device.copy())
            route.observe(device.id, wired = false, connection = UsbDirectOutput.connection(device))
            assertFalse(route.changed)
        } finally {
            UsbDirectOutput.removed(device.id)
        }
    }

    @Test fun callbacksFromReleasedAndReplacedTracksCannotChangeTheCurrentRoute() {
        val bluetooth = listOf(AudioDeviceInfo.TYPE_HEARING_AID)
        val first = Output(bluetooth)
        val second = Output(bluetooth)
        val route = AudioOutputRoute(Output::types)
        route.attach(first)
        route.refresh(first)
        assertTrue(route.bluetoothOutput.value)

        route.attach(second)
        assertFalse(route.bluetoothOutput.value)
        route.refresh(first)
        assertFalse(route.bluetoothOutput.value)
        route.refresh(second)
        route.detach(first)
        assertSame(second, route.track)
        assertTrue(route.bluetoothOutput.value)

        route.detach(second)
        route.refresh(second)
        assertNull(route.track)
        assertFalse(route.bluetoothOutput.value)
    }
}
