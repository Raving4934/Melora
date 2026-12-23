package com.leyu.melora.playback

import android.net.Uri
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import androidx.test.filters.SdkSuppress
import org.junit.Assume.assumeTrue
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.local.pcmHeader
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PcmOutputInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val signal = AtomicReference<OutputSignal?>()
    private val mode = AtomicReference(AudioOutputMode.Auto)
    private val effects = PcmEffectsAudioProcessor()
    private val tracks = AtomicInteger()
    private val trackCounter = object : AnalyticsListener {
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            tracks.incrementAndGet()
        }
    }
    private fun <T> main(block: () -> T) = runBlocking(Dispatchers.Main) { block() }

    @Test
    fun everySigned24BitValueSurvivesFloatTransport() {
        val processor = FloatToWidePcmProcessor(C.ENCODING_PCM_24BIT)
        processor.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (start in -8_388_608 until 8_388_608 step 4096) {
            input.clear()
            repeat(4096) { input.putFloat((start + it) / 8_388_608f) }
            input.flip()
            processor.queueInput(input)
            val bytes = processor.output
            repeat(4096) {
                val value = (bytes.short.toInt() and 65535) or (bytes.get().toInt() shl 16)
                if (value != start + it) fail("PCM24: ${start + it} -> $value")
            }
            assertFalse(bytes.hasRemaining())
        }
        processor.reset()
    }

    /** 全零样本。仅连接 USB DAC 时核对系统的真实支持列表，不能用音量衰减模拟原始输出。 */
    @Test(timeout = 150_000)
    @SdkSuppress(minSdkVersion = 34)
    fun usbSilentPcmNegotiatesAndReleases() {
        val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
        val attributes = androidx.media3.common.AudioAttributes.DEFAULT.platformAudioAttributes
        val device = manager.getAudioDevicesForAttributes(attributes).singleOrNull()
        assumeTrue(device?.type == AudioDeviceInfo.TYPE_USB_HEADSET || device?.type == AudioDeviceInfo.TYPE_USB_DEVICE)
        val dac = checkNotNull(device)
        val supported = manager.getSupportedMixerAttributes(dac)
        Log.i("MeloraPcmTest", "USB ${dac.productName}: " + supported.joinToString {
            "${it.format.sampleRate}/${it.format.encoding}/${it.format.channelMask}/${it.mixerBehavior}"
        })
        val before = manager.getPreferredMixerAttributes(attributes, dac)
        assumeTrue(before == null)
        val file = File.createTempFile("usb-silence-", ".wav", context.cacheDir)
        val player = main {
            ExoPlayer.Builder(context, PlaybackRenderersFactory(context, effects, mode::get, signal::set)).build().apply {
                addAnalyticsListener(trackCounter)
            }
        }
        try {
            for (rate in listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) for (bytes in 2..4) {
                file.outputStream().use {
                    it.write(pcmHeader(rate, 2, bytes, rate * 6L))
                    val second = ByteArray(rate * 2 * bytes)
                    repeat(6) { _ -> it.write(second) }
                }
                mode.set(AudioOutputMode.HiRes)
                main {
                    player.setMediaItem(MediaItem.Builder().setMediaId("dac-$rate-$bytes").setUri(Uri.fromFile(file)).build())
                    player.prepare()
                    player.play()
                }
                for (target in listOf(AudioOutputMode.HiRes, AudioOutputMode.BitPerfect, AudioOutputMode.Auto)) {
                    mode.set(target)
                    val until = SystemClock.elapsedRealtime() + 4_000
                    while (SystemClock.elapsedRealtime() < until) {
                        val state = signal.get()
                        main { player.playerError?.let { throw it } }
                        if (state?.trackUid == "dac-$rate-$bytes" && state.mode == target && state.device.startsWith("USB")) break
                        SystemClock.sleep(25)
                    }
                    val state = checkNotNull(signal.get())
                    val applied = manager.getPreferredMixerAttributes(attributes, dac)
                    Log.i("MeloraPcmTest", "dac=$rate/${bytes * 8} mode=$target output=${state.output} " +
                        "status=${state.status} preferred=${applied?.mixerBehavior}")
                    assertTrue(state.decoded, state.decoded.startsWith("${bytes * 8} bit"))
                    assertEquals(target, state.mode)
                    assertEquals("dac-$rate-$bytes", state.trackUid)
                    assertTrue(state.device, state.device.startsWith("USB"))
                    assertTrue(state.output, state.output.contains(" · ${(rate / 1000f).toString().removeSuffix(".0")} kHz · "))
                    if (target == AudioOutputMode.Auto) assertNull(applied)
                    if (state.status == context.getString(R.string.audio_pcm_strict)) {
                        assertEquals(AudioOutputMode.BitPerfect, target)
                        assertEquals(AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT, applied?.mixerBehavior)
                        assertEquals(state.decoded, state.output)
                    }
                    if (applied != null) {
                        assertTrue(supported.contains(applied))
                        assertEquals(rate, applied.format.sampleRate)
                        // 先快进，再在原始输出下回拖，跳转后仍须保留同一条 USB 音轨。
                        val opened = tracks.get()
                        val seekMs = if (target == AudioOutputMode.HiRes) 2_000L else 500L
                        main { player.seekTo(seekMs) }
                        val deadline = SystemClock.elapsedRealtime() + 4_000
                        while (SystemClock.elapsedRealtime() < deadline && main {
                                player.playerError?.let { throw it }
                                !player.isPlaying || player.currentPosition <= seekMs
                            }) SystemClock.sleep(20)
                        assertTrue(main { player.isPlaying && player.currentPosition > seekMs })
                        assertEquals("USB 跳转意外重建音轨", opened, tracks.get())
                        assertEquals(applied, manager.getPreferredMixerAttributes(attributes, dac))
                    }
                    val pos = main { player.currentPosition }
                    SystemClock.sleep(240)
                    assertTrue("播放头未前进 $state", main { player.currentPosition > pos })
                }
                main { player.stop() }
            }
        } finally {
            main { player.release() }
            file.delete()
        }
        assertNull(manager.getPreferredMixerAttributes(attributes, dac))
    }

    @Test(timeout = 30_000)
    fun compatibleTracksReuseOneOutputDuringFixedRateEqAndSpeedPlayback() {
        val file = File.createTempFile("queue-", ".wav", context.cacheDir)
        val seen = CopyOnWriteArrayList<OutputSignal>()
        val eq = ParametricEq.parseAutoEq("Preamp: -4 dB\nFilter 1: ON PK Fc 800 Hz Gain 2 dB Q 1")
        effects.select(AudioEffects.preset(AudioEffects.OFF).copy(equalizer = eq))
        val player = main {
            val factory = PlaybackRenderersFactory(context, effects, mode::get,
                { value -> value?.let { seen.add(it) } }, { 48_000 }, { ReplayGainMode.Track })
            ExoPlayer.Builder(context, factory).build().apply {
                addAnalyticsListener(trackCounter)
            }
        }
        try {
            file.outputStream().use {
                it.write(pcmHeader(44100, 2, 2, 44100L))
                it.write(ByteArray(44100 * 4))
            }
            main {
                player.volume = 0f
                player.setPlaybackSpeed(1.25f)
                player.setMediaItems(List(3) { MediaItem.Builder().setMediaId("part-$it").setUri(Uri.fromFile(file)).build() })
                player.prepare()
                player.play()
            }
            val until = SystemClock.elapsedRealtime() + 12_000
            while (SystemClock.elapsedRealtime() < until && main {
                    player.playerError?.let { throw it }
                    player.playbackState != Player.STATE_ENDED
                }) SystemClock.sleep(30)
            assertEquals(Player.STATE_ENDED, main { player.playbackState })
            assertEquals(1, tracks.get())
            val applied = seen.filter { it.output.startsWith("Float32 · 48 kHz") && it.processing.contains("1.25×") &&
                it.processing.contains(context.getString(R.string.audio_pcm_eq)) &&
                it.processing.contains(context.getString(R.string.audio_pcm_resampled, 48_000)) &&
                !it.processing.contains("ReplayGain") }
            assertEquals(seen.toString(), listOf("part-0", "part-1", "part-2"), applied.map { it.trackUid }.distinct())
            Log.i("MeloraPcmTest", "queue=3 tracks=${tracks.get()} ${applied.last()}")
        } finally {
            main { player.release() }
            file.delete()
        }
    }

    @Test(timeout = 60_000)
    fun widePcmSeekDspAndQueueUseActualTrackFormats() {
        val files = listOf(3, 4, 2).map { bytes ->
            File.createTempFile("pcm-$bytes-", ".wav", context.cacheDir).apply {
                outputStream().use {
                    it.write(pcmHeader(96_000, 2, bytes, 96_000 * 6L))
                    val samples = ByteArray(96_000 * 2 * bytes)
                    repeat(6) { _ -> it.write(samples) }
                }
            }
        }
        val flac = File.createTempFile("pcm-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("audio/scheduling-12s-24.flac").use { flac.writeBytes(it.readBytes()) }
        val player = main {
            val factory = PlaybackRenderersFactory(context, effects, mode::get, signal::set)
            ExoPlayer.Builder(context, factory).experimentalSetDynamicSchedulingEnabled(true).build().apply {
                addAnalyticsListener(trackCounter)
            }
        }
        fun await(id: Int, predicate: (OutputSignal) -> Boolean): OutputSignal {
            val deadline = SystemClock.elapsedRealtime() + 7_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val state = signal.get()
                val playing = main {
                    player.playerError?.let { throw it }
                    player.isPlaying && player.currentMediaItemIndex == id && player.currentPosition > 100
                }
                if (playing && state?.trackUid == "pcm-$id" && predicate(state)) {
                    Log.i("MeloraPcmTest", state.toString())
                    return state
                }
                SystemClock.sleep(30)
            }
            error("index=$id signal=${signal.get()} state=" + main {
                "${player.playbackState}/${player.currentMediaItemIndex}/${player.currentPosition}"
            })
        }
        try {
            main {
                player.volume = 0f
                player.setMediaItems((files + flac).mapIndexed { index, file ->
                    MediaItem.Builder().setMediaId("pcm-$index").setUri(Uri.fromFile(file)).build()
                })
                player.prepare()
                player.play()
            }
            val first = await(0) { it.decoded.startsWith("24 bit") }
            assertTrue(first.output, first.output.startsWith("24 bit") || first.output.startsWith("Float32"))
            assertTrue(first.output.contains(" · 96 kHz · "))
            main { player.pause(); player.seekTo(1300); player.play() }
            await(0) { main { player.currentPosition >= 1450 } }
            val opened = tracks.get()
            val hall = context.getString(R.string.dsp_hall)
            val eq = context.getString(R.string.audio_pcm_eq)
            val pending = context.getString(R.string.audio_pcm_effects_pending)
            val vocal = AudioEffects.preset("vocal")
            val profiles = EqProfiles(concert = true)
            val preview = AudioEffects.Preview(profiles, null, vocal.equalizer, original = false)
            fun select(preset: AudioEffects.Preset) {
                effects.select(preset)
                await(0) {
                    it.output == first.output && pending !in it.processing &&
                        (hall in it.processing) == preset.concert && (eq in it.processing) == preset.equalizer.active
                }
            }
            select(vocal)
            select(AudioEffects.flat)
            select(AudioEffects.hall)
            select(profiles.output(null, preview))
            select(profiles.output(null, preview.copy(original = true)))
            select(profiles.output(null, preview))
            select(AudioEffects.preset(AudioEffects.OFF))
            assertEquals("切换音效不应重建音轨", opened, tracks.get())
            main { player.setPlaybackSpeed(1.5f) }
            await(0) { it.output == first.output && it.processing.contains("1.5") }
            main { player.setPlaybackSpeed(1f) }
            await(0) { it.output == first.output && !it.processing.contains("1.5") }
            assertEquals("切速不应重建音轨", opened, tracks.get())
            mode.set(AudioOutputMode.HiRes)
            main { player.seekTo(1, 5000) }
            val second = await(1) { it.mode == AudioOutputMode.HiRes && it.decoded.startsWith("32 bit") }
            assertFalse(second.output, second.output.startsWith("16 bit"))
            await(2) { it.output.startsWith("16 bit") }
            mode.set(AudioOutputMode.BitPerfect)
            effects.select(AudioEffects.hall.copy(equalizer = ParametricEq(true, -6f)))
            val strict = await(2) { it.mode == AudioOutputMode.BitPerfect && it.status == context.getString(R.string.audio_pcm_fallback) }
            assertEquals(strict.decoded, strict.output)
            assertFalse(strict.processing.contains(context.getString(R.string.audio_pcm_eq)))
            assertFalse(strict.processing.contains(context.getString(R.string.dsp_hall)))
            effects.select(AudioEffects.preset(AudioEffects.OFF))
            mode.set(AudioOutputMode.Auto)
            main { player.seekTo(3, 0) }
            val last = await(3) { it.mode == AudioOutputMode.Auto }
            assertEquals(last.decoded, last.output)
            if (android.os.Build.VERSION.SDK_INT >= 31 && last.decoded.startsWith("Float32")) {
                mode.set(AudioOutputMode.HiRes)
                await(3) { it.mode == AudioOutputMode.HiRes && it.output.startsWith("24 bit") }
                mode.set(AudioOutputMode.Auto)
                await(3) { it.mode == AudioOutputMode.Auto && it.output == last.output }
            }
            main { player.seekTo(player.duration - 400) }
            val until = SystemClock.elapsedRealtime() + 4000
            while (main { player.playbackState != Player.STATE_ENDED } && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(30)
            }
            assertEquals(Player.STATE_ENDED, main { player.playbackState })
        } finally {
            main { player.release() }
            (files + flac).forEach { it.delete() }
        }
        assertNull(signal.get())
    }
}
