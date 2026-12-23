package com.leyu.melora.playback.local

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.MeloraDataSourceFactory
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.PcmEffectsAudioProcessor
import com.leyu.melora.playback.PlaybackRenderersFactory
import com.leyu.melora.playback.ReplayGainMode
import com.leyu.melora.playback.TrackRegistry
import com.leyu.melora.playback.UiTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class LocalDecoderInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = Files.createTempDirectory(context.cacheDir.toPath(), "local-decode").toFile()
    private val factory = MeloraDataSourceFactory(context, DefaultDataSource.Factory(context))

    @After fun cleanup() { root.deleteRecursively() }

    private fun fixture(asset: String) = File(root, asset.substringAfterLast('/')).also { file ->
        instrumentation.context.assets.open(asset).use { input -> file.outputStream().use(input::copyTo) }
    }

    @Test fun commonFilesKeepTheirOriginalBytes() {
        for (name in listOf("fixture-128.mp3", "fixture-16.flac", "fixture-lyrics.m4a", "fixture-lyrics.opus",
            "scheduling-short-blocks.ogg")) {
            val file = fixture("audio/$name")
            assertArrayEquals(name, file.readBytes(), read(DataSpec(Uri.fromFile(file))))
        }
    }

    @Test fun alacRangeIsSampleAccurateIncludingUnalignedOffsetsAndEndOfInput() {
        val uri = Uri.fromFile(fixture("audio/fixture-alac.m4a"))
        val spec = DataSpec(uri)
        val all = read(spec)
        assertEquals("RIFF", String(all, 0, 4, Charsets.US_ASCII))
        assertEquals(44 + 44100 * 4, all.size)
        for (position in listOf(0, 21, 44, 45, 12345, 80008, all.size - 1, all.size)) {
            assertArrayEquals("offset=$position", all.copyOfRange(position, minOf(all.size, position + 511)),
                read(spec.subrange(position.toLong(), 511)))
        }
        assertThrows(androidx.media3.datasource.DataSourceException::class.java) {
            read(spec.subrange(all.size.toLong() + 1))
        }
    }

    @Test fun wmaLengthMatchesDecodedFramesAndLastSampleIsSeekable() {
        val spec = DataSpec(Uri.fromFile(fixture("audio/fixture-v2.wma")))
        val all = read(spec)
        // ASF 标称 1 秒，实际为 21 个 2048 采样的单声道块。
        assertEquals(44 + 21 * 2048 * 2, all.size)
        assertEquals(all.size - 44, java.nio.ByteBuffer.wrap(all).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(40))
        assertArrayEquals(all.takeLast(17).toByteArray(), read(spec.subrange(all.size - 17L)))
    }

    @Test fun cueRescanUpdatesExistingClipsAndLyricsWithoutReplacingOtherItems() {
        val file = fixture("audio/fixture-alac.m4a")
        val song = LocalSong(root.name, Uri.fromFile(file).toString(), "专辑", "", "", 1000L,
            file.length(), "audio/alac", 44100, 0, 1, 1, folder = root.name)
        fun split(frame: Int) = requireNotNull(parseCueSheet(
            "FILE \"fixture-alac.m4a\" WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:00:$frame",
            mapOf(file.name to song),
        )).values.single()
        val original = LocalMediaStore.snapshot()
        val old = split(30)
        val tracks = old.map { UiTrack.fromOnline(it.toOnlineSong()) }
        try {
            LocalMediaStore.replaceAll(original + old)
            TrackRegistry.registerAll(tracks)
            val items = tracks.map(PlaybackController::buildItem)
            val other = MediaItem.fromUri(Uri.fromFile(file))
            LocalMediaStore.replaceAll(original + split(45))
            instrumentation.runOnMainSync {
                val player = ExoPlayer.Builder(context).build()
                try {
                    player.setMediaItems(items + other + items.last(), 1, 180L)
                    assertTrue(PlaybackController.refreshCueClips(player))
                    assertEquals(600L, player.getMediaItemAt(0).clippingConfiguration.endPositionMs)
                    for (i in listOf(1, 3)) {
                        val item = player.getMediaItemAt(i)
                        assertEquals(600L, item.clippingConfiguration.startPositionMs)
                        val cue = requireNotNull(CueTrack.fromJson(TrackRegistry.get(item)?.raw))
                        assertEquals(50L, cue.relativeLyrics(listOf(LyricLine(650L, "词"))).single().startMs)
                    }
                    assertEquals(other, player.getMediaItemAt(2))
                    assertEquals(1, player.currentMediaItemIndex)
                    assertEquals(180L, player.currentPosition)
                    assertFalse(player.playWhenReady)
                    assertFalse(PlaybackController.refreshCueClips(player))
                } finally { player.release() }
            }
        } finally {
            TrackRegistry.forget(tracks.map(UiTrack::audioUid))
            LocalMediaStore.replaceAll(original)
        }
    }

    @Test fun cueQueueSeeksInsideEachClipAndStopsAtItsBoundary() {
        val file = fixture("audio/fixture-alac.m4a")
        val song = LocalSong(root.name, Uri.fromFile(file).toString(), "专辑", "", "", 1000L,
            file.length(), "audio/alac", 44100, 0, 1, 1, folder = root.name)
        val sheet = "FILE \"fixture-alac.m4a\" WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n" +
            "TRACK 02 AUDIO\nINDEX 01 00:00:30"
        val songs = requireNotNull(parseCueSheet(sheet, mapOf(file.name to song))).values.single()
        val items = songs.map { local ->
            val track = UiTrack.fromOnline(local.toOnlineSong())
            TrackRegistry.register(track)
            PlaybackController.buildItem(track)
        }
        val done = CountDownLatch(1)
        val durations = linkedMapOf<Int, Long>()
        val order = mutableListOf<Int>()
        var seekAt = -1L
        var failure: PlaybackException? = null
        lateinit var player: ExoPlayer
        try {
            instrumentation.runOnMainSync {
                player = ExoPlayer.Builder(context, PlaybackRenderersFactory(context, PcmEffectsAudioProcessor()))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
                player.volume = 0f
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (mediaItem != null) order += player.currentMediaItemIndex
                    }
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (player.playbackState == Player.STATE_READY) {
                            val index = player.currentMediaItemIndex
                            durations[index] = player.duration
                            if (index == 1 && seekAt < 0) {
                                player.seekTo(180)
                                seekAt = player.currentPosition
                            }
                        }
                        if (player.playbackState == Player.STATE_ENDED) done.countDown()
                    }
                })
                player.setMediaItems(items)
                player.prepare()
                player.play()
            }
            assertTrue(done.await(15, TimeUnit.SECONDS))
            failure?.let { throw it }
            assertEquals(listOf(0, 1), order)
            assertEquals(mapOf(0 to 400L, 1 to 600L), durations)
            assertTrue("seek=$seekAt", seekAt in 180..200)
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(items.map { it.mediaId })
        }
    }

    @Test fun dsfTagSizeDoesNotChangePcmDurationOrSamples() {
        val file = File(root, "block.dsf")
        val size = 92 + 8192
        file.writeBytes(java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray()).putLong(28).putLong(size.toLong()).putLong(0)
            put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(2)
            putInt(2822400).putInt(1).putLong(32768).putInt(4096).putInt(0)
            put("data".toByteArray()).putLong(8204).put(ByteArray(8192) { 0x55 })
        }.array())
        val spec = DataSpec(Uri.fromFile(file))
        val before = read(spec)
        assertEquals(44 + 1024 * 8, before.size)
        val lyric = EmbeddedLyrics("[00:00.00]" + "测试".repeat(1500))
        DownloadMetadataWriter.write(file, ".dsf", "", "", "", null, lyric)
        assertEquals(lyric, LocalTagReader.embeddedLyrics(context, spec.uri.toString()))
        assertArrayEquals(before, read(spec))
    }

    @Test fun rewrittenWmaKeepsPcmAndSeekRanges() {
        val file = fixture("audio/fixture-v2.wma")
        val spec = DataSpec(Uri.fromFile(file))
        val before = read(spec)
        val lyric = EmbeddedLyrics("[00:00.00]原文", "<tt><body><p begin=\"0s\" end=\"1s\">原文</p></body></tt>")
        DownloadMetadataWriter.write(file, ".wma", "", "", "", null, lyric)
        assertEquals(lyric, LocalTagReader.embeddedLyrics(context, spec.uri.toString()))
        assertArrayEquals(before, read(spec))
        assertArrayEquals(before.copyOfRange(54321, 54832), read(spec.subrange(54321, 511)))
    }

    private fun read(spec: DataSpec): ByteArray {
        val source = factory.createDataSource()
        val result = ByteArrayOutputStream()
        try {
            source.open(spec)
            val buffer = ByteArray(1031)
            while (true) {
                val count = source.read(buffer, 2, 1029)
                if (count == -1) break
                assertTrue(count > 0)
                result.write(buffer, 2, count)
            }
        } finally {
            source.close()
            source.close()
        }
        return result.toByteArray()
    }

    @Test fun playsThroughAppQueueAndSwitchesBetweenNativeAndPlatformDecoders() {
        val files = listOf("fixture-alac.m4a", "fixture-128.mp3", "fixture-v2.wma", "fixture-lyrics.m4a")
        play(files.map { fixture("audio/$it") }, listOf("ALAC", null, "WMA", null))
    }

    @Test fun nativeReplayGainMatchesEachPlayingItemAndClearsWhenTagsAreMissing() {
        val files = listOf(
            fixture("audio/replay-gain/gain-alac.m4a"),
            fixture("audio/fixture-alac.m4a"),
            fixture("audio/replay-gain/gain.wma"),
            fixture("audio/replay-gain/gain.ape"),
            fixture("audio/fixture-128.mp3"),
        )
        val codecs = listOf("ALAC", "ALAC", "WMA", "APE", null)
        play(files, codecs, ReplayGainMode.Track, listOf(1.25f, 1f, 0.5011872f, 0.3548134f, 1f))
        play(files, codecs, ReplayGainMode.Album, listOf(0.7079458f, 1f, 0.7943282f, 0.3548134f, 1f))
    }

    private fun play(
        files: List<File>,
        codecs: List<String?>,
        gainMode: ReplayGainMode = ReplayGainMode.Off,
        gains: List<Float> = List(files.size) { 1f },
    ) {
        val items = files.map { file ->
            val uid = "local_" + root.name + file.name
            val raw = JSONObject().put("localUri", Uri.fromFile(file).toString())
            TrackRegistry.register(UiTrack(uid, file.name, "", "", LocalSong.SOURCE, raw = raw))
            MediaItem.Builder().setMediaId(uid).setUri(TrackRegistry.songUri(uid)).build()
        }
        val done = CountDownLatch(1)
        val actualGains = ConcurrentHashMap<String, Float>()
        var failure: PlaybackException? = null
        lateinit var player: ExoPlayer
        try {
            instrumentation.runOnMainSync {
                val effects = PcmEffectsAudioProcessor()
                val renderers = PlaybackRenderersFactory(context, effects, gainMode = { gainMode }, publish = { signal ->
                    signal?.let { actualGains[it.trackUid] = effects.preset.normalizationGain }
                })
                player = ExoPlayer.Builder(context, renderers)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(factory, LocalPlaybackExtractors())).build()
                player.volume = 0f
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) done.countDown()
                    }
                })
                player.setMediaItems(items)
                player.prepare()
                player.play()
            }
            assertTrue("播放未结束", done.await(25, TimeUnit.SECONDS))
            failure?.let { throw it }
            items.forEachIndexed { index, item ->
                val result = requireNotNull(TrackRegistry.resolved(item.mediaId))
                assertEquals(files[index].name, codecs[index], result.decodedSource?.codecLabel)
                assertEquals(
                    "$gainMode ${files[index].name}", gains[index],
                    requireNotNull(actualGains[item.mediaId]) { "没有采集到 ${item.mediaId} 的增益" }, 1e-6f,
                )
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(items.map { it.mediaId })
        }
    }
}
