package com.leyu.melora.playback

import android.net.Uri
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.test.filters.SdkSuppress
import org.junit.Assume.assumeTrue
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.local.pcmHeader
import java.io.ByteArrayOutputStream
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
    private val effects = PcmEffectsAudioProcessor()
    private val tracks = AtomicInteger()
    private val advancingAt = AtomicLong()
    private val underruns = AtomicInteger()
    private val trackCounter = object : AnalyticsListener {
        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            advancingAt.compareAndSet(0L, SystemClock.elapsedRealtime())
        }

        override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int,
            bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            underruns.incrementAndGet()
        }

        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            tracks.incrementAndGet()
        }
    }
    private fun <T> main(block: () -> T) = runBlocking(Dispatchers.Main) { block() }

    private fun File.writeSilence(rate: Int, width: Int, seconds: Int = 6) = outputStream().use { out ->
        out.write(pcmHeader(rate, 2, width, rate.toLong() * seconds))
        val second = ByteArray(rate * 2 * width)
        repeat(seconds) { out.write(second) }
    }

    @Test
    fun coverPulseFollowsTheRealPlaybackHeadAndStopsWithThePlayer() {
        val rate = 48_000
        val file = File.createTempFile("cover-pulse-", ".wav", context.cacheDir)
        val player = main {
            ExoPlayer.Builder(context, PlaybackRenderersFactory(context, effects)).build().apply { volume = 0f }
        }
        val levels = FloatArray(4)
        val unsubscribe = CoverPulse.subscribe()
        try {
            // 两秒测试信号后接两秒静音，播放器自身静音，不依赖外部媒体。
            val buffer = ByteBuffer.allocate(rate * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(rate) { frame ->
                val value = (8000 * kotlin.math.sin(2 * Math.PI * 70 * frame / rate)).toInt().toShort()
                buffer.putShort(value).putShort(value)
            }
            file.outputStream().use { output ->
                output.write(pcmHeader(rate, 2, 2, rate.toLong() * 4))
                repeat(2) { output.write(buffer.array()) }
                output.write(ByteArray(rate * 8))
            }
            main {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                player.prepare()
                player.play()
            }
            var bass = 0f
            var quiet = false
            val deadline = SystemClock.elapsedRealtime() + 12_000
            while (!quiet && SystemClock.elapsedRealtime() < deadline) {
                val position = main {
                    player.playerError?.let { throw it }
                    player.currentPosition
                }
                CoverPulse.sample(levels)
                if (position in 150..1900) bass = maxOf(bass, levels[0])
                if (position in 2900..3999 && levels.all { it < 0.02f }) quiet = true
                SystemClock.sleep(20)
            }
            assertTrue("低频信号没有到达封面，最大值 $bass", bass > 0.4f)
            assertTrue("静音时封面仍在收到前段信号", quiet)
        } finally {
            unsubscribe()
            main { player.release() }
            file.delete()
        }
        CoverPulse.sample(levels)
        assertTrue(levels.all { it == 0f })
    }

    @Test
    fun inputSignalFollowsTheFileAndOccurrenceAcrossReopens() {
        val uid = "tx_signal_" + System.nanoTime()
        fun item() = MediaItem.Builder().setMediaId(uid).setUri(TrackRegistry.songUri(uid)).build()
        fun open(item: MediaItem, resource: AudioCacheResource, rate: Int): PlaybackInput {
            val period = TrackRegistry.createPeriodId()
            val slot = requireNotNull(TrackRegistry.slot(item.playbackSlotKey()))
            slot.beginPeriod(period)
            slot.publish(period, TrackRegistry.Resolution("flac", "lx:test", cacheResource = resource))
            val timeline = SinglePeriodTimeline(1_000_000L, true, false, false, null, item)
            val format = Format.Builder().setSampleRate(rate).setChannelCount(2).build()
            return PlaybackInput(AudioSink.AudioSinkConfig.Builder(format).setTimeline(timeline)
                .setMediaPeriodId(MediaPeriodId(timeline.getUidOfPeriod(0), period)).build())
        }
        try {
            val current = item()
            val file = AudioCacheResource("first", "https://example.invalid/1", "test", "flac")
            assertNull(current.signalKey())
            val original = open(current, file, 96_000)
            assertNotNull(original.key)
            assertNotEquals(original.key, open(item(), file, 96_000).key)
            assertEquals(original.key, open(current, file.copy(sourceUrl = "https://example.invalid/2"), 96_000).key)
            val changed = open(current, file.copy(key = "second"), 44_100)
            assertEquals(current.signalKey(), changed.key)
            assertNotEquals(original.key, changed.key)
        } finally {
            TrackRegistry.forget(setOf(uid))
        }
    }

    @Test
    fun everySigned24BitValueSurvivesFloatTransport() {
        val processor = FloatToIntegerPcmProcessor(C.ENCODING_PCM_24BIT)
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

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun androidPcm24FallsBackToFloatThen16BitOnlyOnRejection() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT).setSampleRate(48_000).setChannelCount(2).build()
        // 左右样本的最低位均非零，Float32 必须保留该位。
        val pcm24 = byteArrayOf(1, 0, 0x40, -1, -1, -0x41)
        val expected = listOf(
            C.ENCODING_PCM_24BIT to pcm24,
            C.ENCODING_PCM_FLOAT to ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(0x400001 / 8_388_608f).putFloat(-0x400001 / 8_388_608f).array(),
            // 仅在回退到 PCM16 时按最近整数舍入，两个样本分别为 +16384、-16384。
            C.ENCODING_PCM_16BIT to byteArrayOf(0, 0x40, 0, -0x40),
        )
        for ((index, result) in expected.withIndex()) {
            val (encoding, samples) = result
            val outputs = RecordingOutputs(encoding)
            val sink = PcmOutputSink(outputs, effects, AudioOutputProbe(), PcmOutputRoute(context, effects) { }, { null })
            try {
                sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                val buffer = ByteBuffer.allocateDirect(pcm24.size).order(ByteOrder.LITTLE_ENDIAN)
                buffer.put(pcm24).flip()
                assertTrue(sink.handleBuffer(buffer, 0, 1))
                sink.playToEndOfStream()
                assertEquals(expected.take(index + 1).map { it.first }, outputs.requestedEncodings)
                assertArrayEquals("PCM encoding $encoding", samples, outputs.written.toByteArray())
            } finally {
                sink.release()
            }
        }
    }

    private class RecordingOutputs(private val acceptedEncoding: Int) : AudioOutputProvider {
        val requestedEncodings = mutableListOf<Int>()
        val written = ByteArrayOutputStream()

        override fun getFormatSupport(config: AudioOutputProvider.FormatConfig) =
            AudioOutputProvider.FormatSupport.Builder()
                .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()

        override fun getOutputConfig(spec: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
            val encoding = spec.format.pcmEncoding
            requestedEncodings += encoding
            if (encoding == C.ENCODING_PCM_FLOAT && acceptedEncoding == C.ENCODING_PCM_16BIT) {
                throw AudioOutputProvider.ConfigurationException("Float32 unavailable")
            }
            return AudioOutputProvider.OutputConfig.Builder().setEncoding(encoding)
                .setSampleRate(spec.format.sampleRate)
                .setChannelMask(Util.getAudioTrackChannelConfig(spec.format.channelCount))
                .setBufferSize(8_192).setAudioSessionId(spec.audioSessionId)
                .setAudioAttributes(spec.audioAttributes).build()
        }

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
            if (config.encoding != acceptedEncoding) throw AudioOutputProvider.InitializationException()
            return object : AudioOutput {
                override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    written.write(bytes)
                    return true
                }

                override fun getAudioSessionId() = config.audioSessionId
                override fun getSampleRate() = config.sampleRate
                override fun getPositionUs() = Long.MAX_VALUE
                override fun getBufferSizeInFrames() = 1_024L
                override fun getPlaybackParameters() = PlaybackParameters.DEFAULT
                override fun isOffloadedPlayback() = false
                override fun isStalled() = false
                override fun play() = Unit
                override fun pause() = Unit
                override fun stop() = Unit
                override fun flush() = Unit
                override fun release() = Unit
                override fun setVolume(volume: Float) = Unit
                override fun addListener(listener: AudioOutput.Listener) = Unit
                override fun removeListener(listener: AudioOutput.Listener) = Unit
                override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
                override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
                override fun setOffloadEndOfStream() = Unit
                override fun attachAuxEffect(effectId: Int) = Unit
                override fun setAuxEffectSendLevel(level: Float) = Unit
                override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
            }
        }

        override fun addListener(listener: AudioOutputProvider.Listener) = Unit
        override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
        override fun release() = Unit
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
        Log.i("MeloraPcmTest", "USB ${dac.productName}: $supported")
        val before = manager.getPreferredMixerAttributes(attributes, dac)
        assumeTrue(before == null)
        val file = File.createTempFile("usb-silence-", ".wav", context.cacheDir)
        val player = main {
            ExoPlayer.Builder(context, PlaybackRenderersFactory(context, effects, signal::set)).build().apply {
                addAnalyticsListener(trackCounter)
            }
        }
        try {
            for (rate in listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) for (bytes in 2..4) {
                file.writeSilence(rate, bytes)
                main {
                    player.setMediaItem(MediaItem.Builder().setMediaId("dac-$rate-$bytes").setUri(Uri.fromFile(file)).build())
                    player.prepare()
                    player.play()
                }
                for (tuned in listOf(false, true)) {
                    effects.select(AudioEffects.preset(if (tuned) "vocal" else AudioEffects.OFF))
                    val until = SystemClock.elapsedRealtime() + 4_000
                    while (SystemClock.elapsedRealtime() < until) {
                        val state = signal.get()
                        main { player.playerError?.let { throw it } }
                        if (state?.key?.slot?.uid == "dac-$rate-$bytes" && state.device.startsWith("USB") &&
                            (if (tuned) context.getString(R.string.dsp_equalizer) in state.processing
                            else state.processing == context.getString(R.string.audio_pcm_bypass))) break
                        SystemClock.sleep(25)
                    }
                    val state = checkNotNull(signal.get())
                    val applied = manager.getPreferredMixerAttributes(attributes, dac)
                    Log.i("MeloraPcmTest", "dac=$rate/${bytes * 8} tuned=$tuned output=${state.output} " +
                        "status=${state.status} preferred=${applied?.mixerBehavior}")
                    assertTrue(state.decoded, state.decoded.startsWith("${bytes * 8} bit"))
                    assertEquals("dac-$rate-$bytes", state.key?.slot?.uid)
                    assertTrue(state.device, state.device.startsWith("USB"))
                    assertTrue(state.output, state.output.contains(" · ${(rate / 1000f).toString().removeSuffix(".0")} kHz · "))
                    if (state.status == context.getString(R.string.audio_pcm_strict)) {
                        assertFalse(tuned)
                        assertEquals(AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT, applied?.mixerBehavior)
                        assertEquals(state.decoded, state.output)
                    }
                    if (applied != null) {
                        assertTrue(supported.contains(applied))
                        assertEquals(rate, applied.format.sampleRate)
                        // 先快进，再开启音效回拖，跳转后仍须保留同一条 USB 音轨。
                        val opened = tracks.get()
                        val seekMs = if (!tuned) 2_000L else 500L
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
    fun compatibleTracksReuseOneOutputDuringSourceRateEqAndSpeedPlayback() = playQueue(44_100, 2)

    @Test(timeout = 30_000)
    fun highRateQueueKeepsNegotiatedOutputThroughEqAndSpeed() = playQueue(384_000, 3)

    private fun playQueue(rate: Int, width: Int) {
        val file = File.createTempFile("queue-", ".wav", context.cacheDir)
        val seen = CopyOnWriteArrayList<OutputSignal>()
        effects.select(AudioEffects.preset("vocal"))
        val player = main {
            val factory = PlaybackRenderersFactory(context, effects, publish = { value -> value?.let { seen.add(it) } })
            ExoPlayer.Builder(context, factory).build().apply {
                addAnalyticsListener(trackCounter)
            }
        }
        try {
            file.writeSilence(rate, width, seconds = 1)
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
            val applied = seen.filter { it.processing.contains("1.25×") &&
                it.processing.contains(context.getString(R.string.dsp_equalizer)) }
            val output = applied.map { it.output }.distinct().single()
            if (rate == 44_100) {
                assertTrue(output, output.startsWith("16 bit · 44.1 kHz"))
            } else {
                val khz = output.substringAfter(" · ").substringBefore(" kHz")
                assertTrue(output, khz in listOf("384", "192", "96", "48"))
                for (state in applied) {
                    assertTrue(state.decoded, state.decoded.contains("384 kHz"))
                    assertEquals(khz != "384", state.processing.contains("384 → $khz kHz"))
                }
            }
            assertEquals(seen.toString(), listOf("part-0", "part-1", "part-2"), applied.map { it.key?.slot?.uid }.distinct())
            Log.i("MeloraPcmTest", "queue=3 tracks=${tracks.get()} underruns=${underruns.get()} ${applied.last()}")
        } finally {
            main { player.release() }
            file.delete()
        }
    }

    @Test(timeout = 45_000)
    fun silentSpeedChangesAndSeeksKeepOneTrackAndAdvanceAfterEveryFlush() {
        val file = File.createTempFile("silent-speed-", ".wav", context.cacheDir)
        val player = main {
            ExoPlayer.Builder(context, PlaybackRenderersFactory(context, effects, signal::set))
                .experimentalSetDynamicSchedulingEnabled(true).build().apply {
                    volume = 0f
                    addAnalyticsListener(trackCounter)
                }
        }
        fun await(label: String, condition: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 5_000
            while (SystemClock.elapsedRealtime() < until) {
                if (main {
                    player.playerError?.let { throw it }
                    player.isPlaying && condition()
                }) return
                SystemClock.sleep(8)
            }
            fail("$label position=${main { player.currentPosition }} signal=${signal.get()}")
        }
        try {
            file.writeSilence(96_000, 3, seconds = 12)
            main {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                player.prepare()
                player.play()
            }
            await("start") { player.currentPosition >= 150 && signal.get() != null }
            val output = checkNotNull(signal.get()).output
            for ((speed, target) in listOf(1.5f to 5800L, 0.75f to 500L, 1.25f to 7200L, 1f to 1000L)) {
                val from = main {
                    player.setPlaybackSpeed(speed)
                    player.currentPosition
                }
                await("speed $speed") {
                    val processing = signal.get()?.processing.orEmpty()
                    val applied = if (speed == 1f) "×" !in processing else "$speed×" in processing
                    applied && player.currentPosition > from + 100
                }
                val start = main {
                    advancingAt.set(0L)
                    SystemClock.elapsedRealtime().also { player.seekTo(target) }
                }
                // 过滤 seekTo 立即回报的目标位置，确认新段确实继续走时。
                await("seek $target") { player.currentPosition in (target + 75)..(target + 2000) }
                val confirmed = SystemClock.elapsedRealtime() - start
                // 播放头回调可能晚于进度更新，单独等待首个回调，超时仍保留缺测。
                while (advancingAt.get() == 0L && SystemClock.elapsedRealtime() - start < 1000L) {
                    SystemClock.sleep(10)
                }
                val callback = advancingAt.get().takeIf { it >= start }?.minus(start)
                assertEquals(output, signal.get()?.output)
                assertEquals(1, tracks.get())
                Log.i("MeloraPcmTest", "silent speed=$speed target=$target advancingMs=$callback " +
                    "confirmed75Ms=$confirmed tracks=${tracks.get()} underruns=${underruns.get()} output=$output")
            }
        } finally {
            main { player.release() }
            file.delete()
        }
    }

    @Test(timeout = 60_000)
    fun widePcmSeekDspAndQueueUseActualTrackFormats() {
        val files = listOf(3, 4, 2).map { bytes ->
            File.createTempFile("pcm-$bytes-", ".wav", context.cacheDir).apply { writeSilence(96_000, bytes) }
        }
        val flac = File.createTempFile("pcm-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("audio/scheduling-12s-24.flac").use { flac.writeBytes(it.readBytes()) }
        val player = main {
            val factory = PlaybackRenderersFactory(context, effects, signal::set)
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
                if (playing && state?.key?.slot?.uid == "pcm-$id" && predicate(state)) {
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
            val first = await(0) { it.output.isNotEmpty() }
            assertWideTrackFormat(first, 24)
            assertTrue(first.output.contains(" · 96 kHz · "))
            val opened = tracks.get()
            main { player.pause(); player.seekTo(1300); player.play() }
            await(0) { main { player.currentPosition >= 1450 } }
            main { player.seekTo(300) }
            await(0) { main { player.currentPosition in 450L..1250L } }
            assertEquals("同曲快进和回拖不应重建音轨", opened, tracks.get())
            val hall = context.getString(R.string.dsp_hall)
            val eq = context.getString(R.string.dsp_equalizer)
            val pending = context.getString(R.string.audio_pcm_effects_pending)
            val vocal = AudioEffects.preset("vocal")
            val manual = SoundTuning(SoundTuning.MANUAL, vocal.equalizer, concert = true)
            fun select(preset: AudioEffects.Preset) {
                effects.select(preset)
                await(0) {
                    it.output == first.output && pending !in it.processing &&
                        (hall in it.processing) == preset.concert && it.processing.contains(eq, ignoreCase = true) == preset.equalizer.active
                }
            }
            select(vocal)
            select(AudioEffects.preset(AudioEffects.OFF))
            select(AudioEffects.hall)
            select(manual.preset)
            select(AudioEffects.preset(AudioEffects.OFF))
            assertEquals("切换音效不应重建音轨", opened, tracks.get())
            main { player.setPlaybackSpeed(1.5f) }
            await(0) { it.output == first.output && it.processing.contains("1.5") }
            main { player.setPlaybackSpeed(1f) }
            await(0) { it.output == first.output && !it.processing.contains("1.5") }
            assertEquals("切速不应重建音轨", opened, tracks.get())
            main { player.seekTo(1, 5000) }
            assertWideTrackFormat(await(1) { it.output.isNotEmpty() }, 32)
            await(2) { it.output.startsWith("16 bit") }
            effects.select(manual.preset)
            await(2) { it.output.startsWith("16 bit") && hall in it.processing && it.processing.contains(eq, ignoreCase = true) }
            effects.select(AudioEffects.preset(AudioEffects.OFF))
            main { player.seekTo(3, 0) }
            assertWideTrackFormat(await(3) { it.output.isNotEmpty() }, 24)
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

    private fun assertWideTrackFormat(state: OutputSignal, sourceBits: Int) {
        val decoded = "$sourceBits bit"
        val actual = state.output.substringBefore(" · ")
        assertEquals(decoded, state.decoded.substringBefore(" · "))
        assertEquals(state.decoded.substringAfter(" · "), state.output.substringAfter(" · "))
        val native = Build.VERSION.SDK_INT >= 31 && actual == decoded
        assertTrue("${state.decoded} -> ${state.output}", native || actual == "Float32" || actual == "16 bit")
    }
}
