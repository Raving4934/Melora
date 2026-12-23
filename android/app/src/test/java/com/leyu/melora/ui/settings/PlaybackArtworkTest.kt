package com.leyu.melora.ui.settings

import android.media.AudioDeviceInfo
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackArtworkTest {
    private val playing = PlayerUiState(
        current = UiTrack("track", "Title", "Artist", "Album"),
        positionAdvancing = true,
    )
    private val signal = OutputSignal(
        mode = AudioOutputMode.Auto, decoded = "", processing = "", output = "",
        device = "Speaker", status = "", detail = "", trackUid = "track", routed = true,
        routeType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    )

    @Test fun usesReportedTypeWithoutGuessingFromProductName() {
        val devices = mapOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET to PlaybackArtwork.BluetoothHeadset,
            AudioDeviceInfo.TYPE_BLE_SPEAKER to PlaybackArtwork.BluetoothSpeaker,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to PlaybackArtwork.Bluetooth,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO to PlaybackArtwork.Bluetooth,
            AudioDeviceInfo.TYPE_WIRED_HEADSET to PlaybackArtwork.WiredHeadphones,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to PlaybackArtwork.WiredHeadphones,
            AudioDeviceInfo.TYPE_USB_HEADSET to PlaybackArtwork.WiredHeadphones,
            AudioDeviceInfo.TYPE_USB_DEVICE to PlaybackArtwork.UsbAudio,
            AudioDeviceInfo.TYPE_USB_ACCESSORY to PlaybackArtwork.UsbAudio,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to PlaybackArtwork.Wave,
            AudioDeviceInfo.TYPE_UNKNOWN to PlaybackArtwork.Wave,
        )
        devices.forEach { (type, expected) ->
            assertEquals("route $type", expected, playbackArtwork(playing, signal.copy(routeType = type)))
        }
    }

    @Test fun ignoresMissingAmbiguousAndStaleRoutes() {
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing, null))
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing, signal.copy(routeType = null)))
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing, signal.copy(routed = false)))
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing, signal.copy(trackUid = "previous")))
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing.copy(current = null), signal))
        assertEquals(PlaybackArtwork.Wave, playbackArtwork(playing.copy(positionAdvancing = false), signal))
    }
}
