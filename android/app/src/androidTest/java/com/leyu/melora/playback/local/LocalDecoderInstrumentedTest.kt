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
import com.leyu.melora.playback.MeloraDataSourceFactory
import com.leyu.melora.playback.PcmEffectsAudioProcessor
import com.leyu.melora.playback.PlaybackRenderersFactory
import com.leyu.melora.playback.TrackRegistry
import com.leyu.melora.playback.UiTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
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

    internal fun play(files: List<File>, codecs: List<String?>) {
        val items = files.map { file ->
            val uid = "local_" + root.name + file.name
            val raw = JSONObject().put("localUri", Uri.fromFile(file).toString())
            TrackRegistry.register(UiTrack(uid, file.name, "", "", LocalSong.SOURCE, raw = raw))
            MediaItem.Builder().setMediaId(uid).setUri(TrackRegistry.songUri(uid)).build()
        }
        val done = CountDownLatch(1)
        var failure: PlaybackException? = null
        lateinit var player: ExoPlayer
        try {
            instrumentation.runOnMainSync {
                player = ExoPlayer.Builder(context, PlaybackRenderersFactory(context, PcmEffectsAudioProcessor()))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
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
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            TrackRegistry.forget(items.map { it.mediaId })
        }
    }
}
