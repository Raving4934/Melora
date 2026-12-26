package com.leyu.melora.playback

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@androidx.annotation.OptIn(UnstableApi::class)
class UsbPcmMixerInstrumentedTest {
    @Test
    fun exactFormatAndBehaviorMustBothMatch() {
        val source = Profiles.format()
        val normal = Profiles.mixer(source)
        val direct = Profiles.mixer(source, direct = true)
        val differentFormats = listOf(
            Profiles.format(rate = 48_000),
            Profiles.format(encoding = AudioFormat.ENCODING_PCM_32BIT),
            Profiles.format(channels = AudioFormat.CHANNEL_OUT_MONO),
            AudioFormat.Builder().setSampleRate(96_000).setEncoding(AudioFormat.ENCODING_PCM_24BIT_PACKED)
                .setChannelIndexMask(0b11).build(),
        )
        val supported = differentFormats.map { Profiles.mixer(it, direct = true) } + listOf(normal, direct)

        assertSame(normal, matchingUsbMixer(supported, source, bitPerfect = false))
        assertSame(direct, matchingUsbMixer(supported, source, bitPerfect = true))
        assertNull(matchingUsbMixer(supported - direct, source, bitPerfect = true))
        assertNull(matchingUsbMixer(supported - normal, source, bitPerfect = false))
    }

    @Test
    fun encodedOutputsDoNotRequestUsbPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.MODIFY_AUDIO_SETTINGS))
        val usb = UsbPcmMixer(context)
        val output = AudioOutputProvider.OutputConfig.Builder()
            .setSampleRate(96_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(C.ENCODING_PCM_24BIT)
            .build()
        val ordinaryOutput = Any()
        val opened = usb.open(output.buildUpon().setEncoding(C.ENCODING_AC3).build(), exact = true, clean = true) {
            ordinaryOutput
        }
        assertSame(ordinaryOutput, opened)
        assertNull(usb.selection)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private object Profiles {
        fun format(
            rate: Int = 96_000,
            encoding: Int = AudioFormat.ENCODING_PCM_24BIT_PACKED,
            channels: Int = AudioFormat.CHANNEL_OUT_STEREO,
        ): AudioFormat = AudioFormat.Builder().setSampleRate(rate).setEncoding(encoding).setChannelMask(channels).build()

        fun mixer(format: AudioFormat, direct: Boolean = false): AudioMixerAttributes =
            AudioMixerAttributes.Builder(format).setMixerBehavior(
                if (direct) AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                else AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT,
            ).build()
    }
}
