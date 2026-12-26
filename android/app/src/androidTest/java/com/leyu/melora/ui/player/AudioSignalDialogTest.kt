package com.leyu.melora.ui.player

import android.bluetooth.BluetoothCodecConfig
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import androidx.test.filters.SdkSuppress
import com.leyu.melora.playback.BluetoothPlaybackCodecs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PlaybackSignalKey
import com.leyu.melora.playback.PlaybackSlotKey
import com.leyu.melora.playback.formatAndroidEndpointDetail
import com.leyu.melora.playback.formatUsbExclusiveEndpointDetail
import com.leyu.melora.playback.UsbDirectOutput
import com.leyu.melora.playback.UsbPcmMixer
import com.leyu.melora.playback.usb.DsdOutputMode
import com.leyu.melora.playback.usb.UsbAppliedVolume
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.leyu.melora.playback.usb.UsbHardwareVolume
import com.leyu.melora.playback.usb.UsbSyncType
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioSignalDialogTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val current = PlaybackSignalKey(PlaybackSlotKey("signal-fixture", "window"), "new-file")
    private val source = AudioSpecification("audio/flac", 96_000, 1_056_000, bitDepth = 24)
    private val output = OutputSignal(
        decoded = "24 bit · 96 kHz · Stereo",
        processing = "DSP bypass fixture",
        output = "32 bit · 96 kHz · Stereo",
        device = "USB DAC · Desktop Audio Interface With Extended Device Name",
        status = "USB fallback fixture",
        key = current,
        notice = "Fallback to system output fixture",
    )

    @Test
    fun ignoresAPreviousTrackAndUpdatesWithCurrentOutput() {
        val signals = MutableStateFlow<OutputSignal?>(output.copy(key = current.copy(resource = "previous-file")))
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                AudioSignalDialog(current, source, onDismiss = {}, signals = signals, sourceName = "Local file")
            }
        }
        val pending = context.getString(R.string.audio_signal_pending)
        val status = compose.onNodeWithText(pending)
        compose.awaitStable(status)
        status.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("FLAC · 24 bit · 96 kHz").assertIsDisplayed()
        compose.onNodeWithText("Local file · 1,056 kbps").assertIsDisplayed()
        compose.onNodeWithText(output.status).assertDoesNotExist()
        compose.onNodeWithText(output.decoded).assertDoesNotExist()

        compose.runOnIdle { signals.value = output }
        compose.awaitStable(compose.onNodeWithText(output.status))
        compose.onNodeWithText(output.output).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(output.decoded).assertDoesNotExist()
        compose.awaitStable(compose.onNodeWithText(output.notice).performScrollTo())
        compose.onNodeWithText(pending).assertDoesNotExist()
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun reportsKnownAndVendorCodecsWithoutGuessing() {
        // Android 回报的旧版 A2DP 编码编号。
        val labels = mapOf(0 to "SBC", LEGACY_AAC to "AAC", 2 to "aptX", 3 to "aptX HD", LEGACY_LDAC to "LDAC", 5 to "LC3")
        for ((id, name) in labels) assertTrue(BluetoothPlaybackCodecs.label(id, null) == name)
        assertTrue(BluetoothPlaybackCodecs.label(999, " LHDC ") == "LHDC")
        assertTrue(BluetoothPlaybackCodecs.label(999, "UNKNOWN") == null)
        assertTrue(BluetoothPlaybackCodecs.label(999, null) == null)
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun formatsBluetoothCodecConfigWithRealRateBitsAndChannels() {
        val stereo = context.getString(R.string.audio_pcm_stereo)
        val full = BluetoothPlaybackCodecs.formatConfig(
            context = context,
            codecType = LEGACY_LDAC,
            vendorName = null,
            bitsPerSample = BluetoothCodecConfig.BITS_PER_SAMPLE_24,
            sampleRate = BluetoothCodecConfig.SAMPLE_RATE_96000,
            channelMode = BluetoothCodecConfig.CHANNEL_MODE_STEREO,
        )
        assertTrue("unexpected=$full", full == "LDAC · 24 bit · 96 kHz · $stereo")
        val minimal = BluetoothPlaybackCodecs.formatConfig(
            context = context,
            codecType = LEGACY_AAC,
            vendorName = null,
            bitsPerSample = BluetoothCodecConfig.BITS_PER_SAMPLE_NONE,
            sampleRate = BluetoothCodecConfig.SAMPLE_RATE_NONE,
            channelMode = BluetoothCodecConfig.CHANNEL_MODE_NONE,
        )
        assertTrue("unexpected=$minimal", minimal == "AAC")
    }

    @Test
    fun displaysEndpointDeviceDetailAcrossSpeakerUsbAndBluetoothInShortWindow() {
        val stereo = context.getString(R.string.audio_pcm_stereo)
        val supportedLabel = context.getString(R.string.audio_device_supported)
        val systemDefaultLabel = context.getString(R.string.audio_device_system_default)
        val negotiatedLabel = context.getString(R.string.audio_device_negotiated)
        val bitPerfectLabel = context.getString(R.string.audio_device_mixer_bit_perfect)
        val asyncLabel = context.getString(R.string.audio_usb_sync_async)

        val speakerDetail = formatAndroidEndpointDetail(
            context = context,
            bitDepths = intArrayOf(16),
            hasFloat = false,
            sampleRates = intArrayOf(48_000),
            channelCounts = intArrayOf(2),
            systemDefaultRate = 48_000,
        )
        assertTrue("speaker=$speakerDetail", speakerDetail == "$supportedLabel · 16 bit · 48 kHz · $stereo")
        assertFalse(speakerDetail.contains(systemDefaultLabel))

        val wiredDetail = formatAndroidEndpointDetail(
            context = context,
            bitDepths = intArrayOf(16, 24),
            hasFloat = false,
            sampleRates = intArrayOf(44_100, 48_000, 96_000, 192_000),
            channelCounts = intArrayOf(2),
            systemDefaultRate = 48_000,
        )
        assertTrue("wired=$wiredDetail", wiredDetail.contains("$systemDefaultLabel · 48 kHz"))
        assertTrue("wired=$wiredDetail", wiredDetail.contains("$supportedLabel · 16/24 bit · 44.1–192 kHz · $stereo"))

        val usbFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(96_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val mixerLabel = context.getString(R.string.audio_device_mixer_system)
        val usbAndroidCapabilities = "$supportedLabel · 16/24/32 bit · 44.1–192 kHz · $stereo"
        val usbModes = listOf(
            null to usbAndroidCapabilities,
            UsbPcmMixer.Selection(25, usbFormat, bitPerfect = true) to
                "$negotiatedLabel · 16 bit · 96 kHz · $stereo · $bitPerfectLabel\n$usbAndroidCapabilities",
            UsbPcmMixer.Selection(25, usbFormat, bitPerfect = false) to
                "$negotiatedLabel · 16 bit · 96 kHz · $stereo · $mixerLabel\n$usbAndroidCapabilities",
        )
        for ((activeUsb, expected) in usbModes) {
            val usbAndroidDetail = formatAndroidEndpointDetail(
                context = context,
                bitDepths = intArrayOf(16, 24, 32),
                hasFloat = false,
                sampleRates = intArrayOf(44_100, 48_000, 96_000, 192_000),
                channelCounts = intArrayOf(2),
                activeUsb = activeUsb,
            )
            assertTrue("usb=$usbAndroidDetail", usbAndroidDetail == expected)
        }

        val bluetoothDetail = formatAndroidEndpointDetail(
            context = context,
            bitDepths = intArrayOf(16),
            hasFloat = false,
            sampleRates = intArrayOf(44_100),
            channelCounts = intArrayOf(2),
        )
        assertTrue("bluetooth=$bluetoothDetail", bluetoothDetail == "$supportedLabel · 16 bit · 44.1 kHz · $stereo")

        fun detail(readback: Int) = formatUsbExclusiveEndpointDetail(
            context = context,
            uacVersion = 2,
            requestedRate = 192_000,
            readbackRate = readback,
            syncType = UsbSyncType.ASYNC,
            supportedBitDepths = intArrayOf(16, 24, 32),
            supportedRates = intArrayOf(16_000, 44_100, 48_000, 96_000, 192_000, 384_000),
        )
        val usbExclusivePcm = detail(192_000)
        val readback = context.getString(R.string.audio_usb_clock_readback, "192")
        val requested = context.getString(R.string.audio_usb_clock_requested, "192")
        val pcmCaps = context.getString(R.string.audio_usb_pcm_capabilities, "16/24/32 bit · 16–384 kHz")
        assertTrue(usbExclusivePcm == "UAC2 · $asyncLabel · $readback\n$pcmCaps")
        assertTrue(detail(0) == "UAC2 · $asyncLabel · $requested\n$pcmCaps")
        assertFalse(usbExclusivePcm.contains("DSD"))

        val signals = MutableStateFlow<OutputSignal?>(output.copy(deviceDetail = usbExclusivePcm))
        val shown = mutableStateOf(true)
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                        PlayerAppearanceProvider(dark = true) {
                            if (shown.value) {
                                AudioSignalDialog(current, source, onDismiss = { shown.value = false }, signals = signals)
                            }
                        }
                    }
                }
            }
            val title = compose.onNodeWithText(context.getString(R.string.audio_signal_title))
            compose.awaitStable(title)
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                val node = compose.onNodeWithText(usbExclusivePcm)
                val layouts = mutableListOf<TextLayoutResult>()
                node.performScrollTo()
                    .assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                assertFalse(layouts.single().hasVisualOverflow)
            }
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                val node = compose.onNodeWithText(usbExclusivePcm)
                val layouts = mutableListOf<TextLayoutResult>()
                node.performScrollTo()
                    .assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                assertFalse(layouts.single().hasVisualOverflow)
            }
        } finally {
            compose.runOnIdle {
                shown.value = false
                MeloraSettings.eInkMode.value = originalInk
                MeloraAppearance.mode = originalAppearance
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun displaysTheReportedCodecForTheCurrentBluetoothDevice() {
        val signals = MutableStateFlow<OutputSignal?>(output.copy(
            device = "Bluetooth headset fixture",
            routeType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            bluetoothDeviceKey = "first-headset",
        ))
        val codecs = MutableStateFlow(mapOf("first-headset" to "LDAC"))
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                AudioSignalDialog(current, source, onDismiss = {}, signals = signals, codecs = codecs)
            }
        }
        val first = compose.onNodeWithText("LDAC")
        compose.awaitStable(first)
        first.performScrollTo().assertIsDisplayed()

        compose.runOnIdle { signals.value = signals.value?.copy(bluetoothDeviceKey = "second-headset") }
        first.assertDoesNotExist()
        compose.runOnIdle { codecs.value = codecs.value + ("second-headset" to "AAC") }
        val second = compose.onNodeWithText("AAC")
        second.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { signals.value = signals.value?.copy(routeType = AudioDeviceInfo.TYPE_BLE_HEADSET) }
        second.assertDoesNotExist()
        val unknown = compose.onNodeWithText(context.getString(R.string.audio_signal_codec_pending))
        unknown.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("LC3").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.audio_signal_codec_access)).assertDoesNotExist()
        compose.runOnIdle { signals.value = output }
        unknown.assertDoesNotExist()
    }

    @Test
    fun shortWindowKeepsLongRouteAndHandleDismissalReachableWithLargeText() {
        val shown = mutableStateOf(true)
        val signals = MutableStateFlow<OutputSignal?>(output)
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                        PlayerAppearanceProvider(dark = false) {
                            if (shown.value) AudioSignalDialog(
                                current, source, onDismiss = { shown.value = false }, signals = signals,
                            )
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            val title = compose.onNodeWithText(context.getString(R.string.audio_signal_title))
            compose.awaitStable(title)
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                title.performScrollTo().assertIsDisplayed()
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                val handle = compose.onNodeWithContentDescription(context.getString(R.string.bottom_sheet_drag_handle))
                handle.assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                compose.onNodeWithText(output.processing).performScrollTo().assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(output.device).performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                assertTrue(layouts.single().lineCount > 1)
                assertFalse(layouts.single().hasVisualOverflow)
                compose.onNodeWithText(output.notice).performScrollTo().assertIsDisplayed()
                handle.assertIsDisplayed().performSemanticsAction(SemanticsActions.Dismiss)
                compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
        } finally {
            compose.runOnIdle {
                shown.value = false
                MeloraSettings.eInkMode.value = originalInk
                MeloraAppearance.mode = originalAppearance
            }
        }
    }

    @Test
    fun keepsUsbVolumeAccessibleAndInSyncInShortWindow() {
        val signals = MutableStateFlow<OutputSignal?>(
            output.copy(
                output = "24 bit · 96 kHz · Stereo",
                status = context.getString(R.string.audio_pcm_usb_exclusive, 2),
                notice = "",
                routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
                usbExclusive = true,
            ),
        )
        val usbState = MutableStateFlow(
            UsbExclusiveAudio.Snapshot(
                phase = UsbExclusiveAudio.Phase.EXCLUSIVE,
                volume = UsbAppliedVolume(gainQ15 = 4096),
                userVolumeFraction = 0.5f,
                userMuted = false,
            ),
        )
        val shown = mutableStateOf(true)
        try {
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                        PlayerAppearanceProvider(dark = true) {
                            if (shown.value) {
                                AudioSignalDialog(
                                    current,
                                    source,
                                    onDismiss = { shown.value = false },
                                    signals = signals,
                                    usbExclusive = usbState,
                                )
                            }
                        }
                    }
                }
            }
            val title = compose.onNodeWithText(context.getString(R.string.audio_signal_title))
            compose.awaitStable(title)
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                compose.onNodeWithText(context.getString(R.string.audio_signal_output_usb))
                    .performScrollTo()
                    .assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.audio_pcm_usb_exclusive, 2))
                    .performScrollTo()
                    .assertIsDisplayed()
                val volumeLabel = context.getString(R.string.usb_exclusive_software_volume)
                val mutedText = context.getString(R.string.usb_exclusive_volume_muted)
                compose.onNodeWithText(volumeLabel).performScrollTo().assertIsDisplayed()
                val slider = compose.onNodeWithContentDescription(volumeLabel)
                slider.performScrollTo()
                    .assertIsDisplayed()
                    .assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus))
                val bounds = slider.getUnclippedBoundsInRoot()
                assertTrue("触控区 $bounds", bounds.bottom - bounds.top >= 47.5.dp && bounds.right - bounds.left > 230.dp)
                compose.runOnIdle { usbState.value = usbState.value.copy(userMuted = true) }
                slider.assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, mutedText))
                compose.runOnIdle { usbState.value = usbState.value.copy(userMuted = false, userVolumeFraction = 0.75f) }
                slider.assertRangeInfoEquals(ProgressBarRangeInfo(0.75f, 0f..1f))
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "75%"))
                assertTrue(bounds == slider.getUnclippedBoundsInRoot())
                val hw = UsbHardwareVolume.UNSUPPORTED.copy(supported = true, currentDbQ8 = -30 * 256)
                val applied = UsbAppliedVolume(hw, UsbAppliedVolume.UNITY_GAIN_Q15)
                compose.runOnIdle { usbState.value = usbState.value.copy(volume = applied) }
                val hardware = compose.onNodeWithContentDescription(context.getString(R.string.usb_exclusive_hardware_volume))
                slider.assertDoesNotExist()
                hardware.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "-30.0 dB"))
                compose.onNodeWithText("-30.0 dB", substring = true).performScrollTo().assertIsDisplayed()
                compose.runOnIdle { usbState.value = usbState.value.copy(volume = applied.copy(hardware = hw.copy(mutedChannels = 1))) }
                hardware.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, mutedText))
                compose.onNodeWithText("-30.0 dB", substring = true).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.usb_exclusive_mixer_bypassed)).performScrollTo().assertIsDisplayed()
                val toggle = compose.onNodeWithText(context.getString(R.string.usb_exclusive_disable))
                val layouts = mutableListOf<TextLayoutResult>()
                toggle.performScrollTo()
                    .assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                val layout = layouts.single()
                assertFalse(
                    "overflow w=${layout.didOverflowWidth} h=${layout.didOverflowHeight} lines=${layout.lineCount} " +
                        "size=${layout.size} lineR=${layout.getLineRight(0)} maxL=${layout.layoutInput.maxLines} soft=${layout.layoutInput.softWrap}",
                    layout.hasVisualOverflow,
                )
                compose.runOnIdle { usbState.value = usbState.value.copy(generation = 2) }
                hardware.assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.audio_signal_pending)).performScrollTo().assertIsDisplayed()
                compose.runOnIdle { signals.value = signals.value?.copy(usbGeneration = 2) }
                hardware.performScrollTo().assertIsDisplayed()
                val transitions = mapOf(
                    UsbExclusiveAudio.Phase.RELEASING to R.string.usb_exclusive_releasing,
                    UsbExclusiveAudio.Phase.PERMISSION to R.string.usb_exclusive_permission,
                    UsbExclusiveAudio.Phase.CLAIMING to R.string.usb_exclusive_claiming,
                )
                for ((phase, label) in transitions) {
                    compose.runOnIdle { usbState.value = UsbExclusiveAudio.Snapshot(phase = phase, generation = 3) }
                    compose.onNodeWithText(context.getString(label)).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                    hardware.assertDoesNotExist()
                }
                compose.runOnIdle { usbState.value = UsbExclusiveAudio.Snapshot(generation = 3) }
                compose.onNodeWithText(context.getString(R.string.usb_exclusive_claiming)).assertDoesNotExist()
                hardware.assertDoesNotExist()
                toggle.assertDoesNotExist()
            }
        } finally {
            compose.runOnIdle { shown.value = false }
        }
    }

    @Test
    fun usbDirectSheetAnswersOnlyTheVisibleConnection() {
        val previous = AudioOutputSignal.state.value
        val device = UsbDirectOutput.Endpoint(46_001, AudioDeviceInfo.TYPE_USB_DEVICE, "usb-sheet")
        fun connect() {
            UsbDirectOutput.added(device)
            assertFalse(UsbDirectOutput.allowed(device))
        }
        val title = context.getString(R.string.usb_direct_title)
        val allow = compose.onNodeWithText(context.getString(R.string.usb_direct_allow))
        try {
            AudioOutputSignal.publish(output)
            connect()
            compose.setContent {
                MeloraTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                        UsbDirectOutputSheet()
                    }
                }
            }
            allow.assertDoesNotExist()
            compose.runOnIdle { AudioOutputSignal.publish(output.copy(usbDeviceId = device.id)) }
            compose.awaitStable(compose.onNodeWithText(title))
            compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)).assertExists()
            compose.withDialogViewport(300, 220) {
                compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.usb_direct_warning)).performScrollTo().assertIsDisplayed()
                allow.performScrollTo().assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                compose.onNodeWithText(context.getString(R.string.usb_direct_skip)).performScrollTo().performClick()
            }
            compose.waitUntil(5_000) { UsbDirectOutput.request.value?.granted == false }
            allow.assertDoesNotExist()
            compose.runOnIdle {
                UsbDirectOutput.removed(device.id)
                connect()
            }
            compose.awaitStable(compose.onNodeWithText(title))
            compose.onNodeWithContentDescription(context.getString(R.string.bottom_sheet_drag_handle))
                .performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitUntil(5_000) { UsbDirectOutput.request.value?.granted == false }
            compose.runOnIdle {
                UsbDirectOutput.removed(device.id)
                connect()
            }
            compose.awaitStable(compose.onNodeWithText(title))
            allow.performScrollTo().performClick()
            compose.waitUntil(5_000) { UsbDirectOutput.granted(device) }
            allow.assertDoesNotExist()
        } finally {
            UsbDirectOutput.removed(device.id)
            AudioOutputSignal.publish(previous)
        }
    }

    @Test
    fun dsdOutputRequiresConfirmationInAShortLargeFontSheet() {
        val modes = listOf(DsdOutputMode.DOP_S24_3LE, DsdOutputMode.NATIVE_U32_BE, DsdOutputMode.NATIVE_U32_LE)
        val shown = mutableStateOf(true)
        val dark = mutableStateOf(false)
        var confirmed: DsdOutputMode? = null
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            compose.setContent {
                MeloraTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                        PlayerAppearanceProvider(dark = dark.value) {
                            WithMeloraSheetTheme(darkTheme = dark.value) {
                                if (shown.value) DsdOutputSheet("DSD128", modes, DsdOutputMode.PCM_FALLBACK,
                                    onDismiss = { shown.value = false }) { confirmed = it; shown.value = false }
                            }
                        }
                    }
                }
            }
            fun reveal(text: String) = compose.onNodeWithText(text).performScrollTo().also { compose.awaitStable(it) }

            for (appearance in 0..2) {
                compose.runOnIdle {
                    dark.value = appearance == 1
                    MeloraSettings.eInkMode.value = appearance == 2
                    shown.value = true
                }
                compose.waitUntil(5_000) { MeloraAppearance.isEInk == (appearance == 2) }
                compose.awaitStable(compose.onNodeWithText(context.getString(R.string.audio_dsd_output_title, "DSD128")))
                compose.withDialogViewport(300, 220) {
                    reveal(context.getString(R.string.audio_dsd_output_warning))
                    reveal("PCM").assertIsSelected()
                    val confirm = reveal(context.getString(android.R.string.ok)).assertIsNotEnabled()
                    confirm.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                    val before = confirm.getUnclippedBoundsInRoot()
                    for (mode in modes) {
                        reveal(mode.layout).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                            .performClick().assertIsSelected()
                    }
                    assertTrue(confirmed == null)
                    reveal(context.getString(android.R.string.ok))
                    assertTrue(before == confirm.getUnclippedBoundsInRoot())
                    val action = if (appearance < 2) android.R.string.cancel else android.R.string.ok
                    reveal(context.getString(action)).performClick()
                }
                compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                assertTrue(confirmed == if (appearance < 2) null else modes.last())
            }
        } finally {
            compose.runOnIdle {
                shown.value = false
                MeloraSettings.eInkMode.value = originalInk
                MeloraAppearance.mode = originalAppearance
            }
        }
    }

    @Test
    fun displaysDsdDirectAndFallbackSignalsInShortWindow() {
        val nativeStatus = context.getString(R.string.audio_dsd_usb_native, "DSD128", 2)
        val dopStatus = context.getString(R.string.audio_dsd_usb_dop, "DSD64", 2)
        val fallbackNotice = context.getString(R.string.audio_dsd_unconfirmed)
        val signals = MutableStateFlow<OutputSignal?>(
            OutputSignal(
                decoded = "DSD128 · 1 bit · 5.6448 MHz · Stereo",
                processing = context.getString(R.string.audio_dsd_bypass),
                output = context.getString(R.string.audio_dsd_output_native, "DSD128", "5.6448", "U32 BE", "Stereo"),
                device = "USB · XMOS DAC",
                status = nativeStatus,
                key = current,
                routed = true,
                routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
                usbExclusive = true,
            ),
        )
        val usbState = MutableStateFlow(UsbExclusiveAudio.Snapshot(phase = UsbExclusiveAudio.Phase.EXCLUSIVE))
        val shown = mutableStateOf(true)
        try {
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                        PlayerAppearanceProvider(dark = true) {
                            if (shown.value) {
                                AudioSignalDialog(
                                    current,
                                    AudioSpecification("audio/dsf", 5_644_800, 11_289_600, bitDepth = 1, channelCount = 2),
                                    onDismiss = { shown.value = false },
                                    signals = signals,
                                    usbExclusive = usbState,
                                )
                            }
                        }
                    }
                }
            }
            compose.awaitStable(compose.onNodeWithText(nativeStatus))
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                compose.onNodeWithText(nativeStatus).performScrollTo().assertIsDisplayed()
                compose.runOnIdle {
                    signals.value = signals.value?.copy(
                        status = dopStatus,
                        processing = context.getString(R.string.audio_dsd_dop_pack),
                        output = context.getString(R.string.audio_dsd_output_dop, 24, "176.4", "DSD64", "Stereo"),
                    )
                }
                compose.onNodeWithText(dopStatus).performScrollTo().assertIsDisplayed()
                compose.runOnIdle {
                    signals.value = signals.value?.copy(
                        status = context.getString(R.string.audio_pcm_usb_exclusive, 2),
                        processing = context.getString(R.string.audio_dsd_to_pcm, "DSD64"),
                        notice = fallbackNotice,
                    )
                }
                val noticeNode = compose.onNodeWithText(fallbackNotice)
                val layouts = mutableListOf<TextLayoutResult>()
                noticeNode.performScrollTo()
                    .assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                assertFalse(layouts.single().hasVisualOverflow)
            }
        } finally {
            compose.runOnIdle { shown.value = false }
        }
    }

    private companion object {
        const val LEGACY_AAC = 1
        const val LEGACY_LDAC = 4
    }
}
