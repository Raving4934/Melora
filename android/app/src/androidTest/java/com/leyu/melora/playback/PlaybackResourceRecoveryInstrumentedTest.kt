package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 真实Media3错误回调、不同资源和静音WAV；不联网、不加载用户脚本/服务。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackResourceRecoveryInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun twoBadResourcesCanReachThirdWithoutSkippingOrLosingProgress() = withPlayer(2) { player, controller, source, uid ->
        main { controller.seekTo(0, 7_500); controller.prepare(); controller.play() }
        await { player.playbackState == Player.STATE_READY }
        main {
            assertEquals("不能把第二个坏链接当作整首歌不可用", uid, player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition >= 7_000)
            assertTrue(player.playWhenReady)
            assertEquals(2, player.mediaItemCount)
        }
        assertEquals(2, source.failedOpens.get())
    }

    @Test fun repeatedFailedResourceDoesNotLoopOrConsumeTheRestOfTheQueue() = withPlayer(10, repeatResource = true) { player, controller, source, _ ->
        main { controller.prepare(); controller.play() }
        await { player.playbackState == Player.STATE_READY }
        main {
            assertEquals("next", player.currentMediaItem?.mediaId)
            assertTrue(player.playWhenReady)
            assertEquals(2, player.mediaItemCount)
        }
        assertEquals(2, source.failedOpens.get())
    }

    @Test fun pauseBeforeLateFailurePreventsRetryAndSkip() = withPlayer(2, holdFailure = true) { player, controller, source, uid ->
        main { controller.prepare(); controller.play() }
        assertTrue(source.entered.await(3, TimeUnit.SECONDS))
        main { PlaybackController.toggle() }
        await { !player.playWhenReady }
        source.release.countDown()
        await { player.playerError != null && PlaybackController.state.value.message != null }
        main {
            assertEquals(uid, player.currentMediaItem?.mediaId)
            assertFalse(player.playWhenReady)
        }
        assertEquals(1, source.failedOpens.get())
    }

    @Test fun localIndexWriteFailureStopsTheRealErrorRecoveryWithoutPreparingAgain() =
        withPlayer(1, localFailure = true) { player, controller, source, uid ->
            val directory = File(context.cacheDir, "local-recovery-${System.nanoTime()}").apply { mkdirs() }
            val audio = File(directory, "fixture.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val local = LocalSong("local-recovery", Uri.fromFile(audio).toString(), "Fixture", "Fixture Artist", "Fixture",
                20_000L, audio.length(), "audio/wav", 8_000, 128_000, 1L, 1L, folder = directory.path)
            val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
            val previousContext = contextField.get(LocalMediaStore)
            val previousSongs = LocalMediaStore.songs.value
            try {
                contextField.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(listOf(local))
                val target = File(directory, "local_media.json").apply { writeText("original-index") }
                File(directory, "local_media.json.tmp").mkdir()
                contextField.set(LocalMediaStore, object : ContextWrapper(context) {
                    override fun getFilesDir(): File = directory
                    override fun getApplicationContext(): Context = this
                })
                main { controller.seekTo(0, 7_500); controller.prepare(); controller.play() }
                await {
                    !player.playWhenReady && PlaybackController.state.value.message ==
                        "本地索引更新失败，已停止播放，请检查存储空间后重试"
                }
                main {
                    assertEquals(uid, player.currentMediaItem?.mediaId)
                    assertEquals(2, player.mediaItemCount)
                    assertNotNull(player.playerError)
                    assertEquals("写失败不能重新打开仍匹配的坏本地资源", 1, source.failedOpens.get())
                }
                assertEquals(local, LocalMediaStore.find(local.id))
                assertEquals("original-index", target.readText())
                assertTrue(audio.exists())
            } finally {
                contextField.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(previousSongs)
                contextField.set(LocalMediaStore, previousContext)
                directory.deleteRecursively()
            }
        }

    @Test fun exhaustedLastTrackStopsWithoutRestartingTheFailedItem() =
        assertRecoveryStopsWithoutSuccessor(Player.REPEAT_MODE_OFF)

    @Test fun exhaustedSingleItemLoopDoesNotTreatItselfAsASuccessor() =
        assertRecoveryStopsWithoutSuccessor(Player.REPEAT_MODE_ALL)

    @Test fun shortCachedAudioCanRecoverWhenTheUserStartsPlayback() =
        withPlayer(failures = 0, preview = true, catalogInterval = "00:20") { player, controller, source, uid ->
            main { controller.seekTo(0, 500L); controller.prepare() }
            await { player.playbackState == Player.STATE_READY && player.duration == 2_000L }
            assertFalse(SourceResolver.isRejected(source.previewId))

            main { controller.play() }
            await { player.isPlaying && player.duration == 20_000L }
            assertTrue(SourceResolver.isRejected(source.previewId))
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertTrue(player.currentPosition >= 500L)
                assertEquals(2, player.mediaItemCount)
                assertNull(player.playerError)
            }
        }

    @Test fun shortAudioWithUnknownCatalogDurationCanPlay() = withPlayer(failures = 0, preview = true) { player, controller, source, uid ->
        main { controller.prepare(); controller.play() }
        await { player.isPlaying && player.currentPosition >= 200L }
        assertFalse(SourceResolver.isRejected(source.previewId))
        main {
            assertEquals(uid, player.currentMediaItem?.mediaId)
            assertEquals(2_000L, player.duration)
            assertNull(player.playerError)
        }
    }

    private fun assertRecoveryStopsWithoutSuccessor(repeatMode: Int) =
        withPlayer(failures = 10, includeSuccessor = false, repeatMode = repeatMode) { player, controller, source, uid ->
            main { controller.prepare(); controller.play() }
            await { !player.playWhenReady && player.playerError != null }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertEquals(1, player.mediaItemCount)
                assertEquals("播放失败（音源无法访问），点击播放重试", PlaybackController.state.value.message)
            }
            assertEquals("初次加载及两个不同资源的重试", 3, source.failedOpens.get())
        }

    private fun withPlayer(
        failures: Int,
        repeatResource: Boolean = false,
        holdFailure: Boolean = false,
        includeSuccessor: Boolean = true,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        preview: Boolean = false,
        catalogInterval: String = "00:00",
        localFailure: Boolean = false,
        test: (ExoPlayer, MediaController, Resources, String) -> Unit,
    ) {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "recovery-${System.nanoTime()}")
            .put("name", "Fixture").put("singer", "Fixture Artist").put("interval", catalogInterval))
        val track = UiTrack.fromOnline(song)
        val resources = Resources(track.uid, failures, repeatResource, holdFailure, preview, localFailure)
        val factory = ProgressiveMediaSource.Factory(DataSource.Factory { resources.newSource() })
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getMinimumLoadableRetryCount(dataType: Int): Int = 0
                override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    androidx.media3.common.C.TIME_UNSET
            })
        val player = main { ExoPlayer.Builder(context).build().apply { volume = 0f } }
        val monitor = main { AudioOutputMonitor(player, AudioOutputProbe()) }
        val session = main { MediaSession.Builder(context, player).setId("recovery-${System.nanoTime()}").build() }
        val controller = main { MediaController.Builder(context, session.token).buildAsync() }.get(5, TimeUnit.SECONDS)
        val fields = listOf("controller", "appContext", "consecutiveErrors").associateWith(::field)
        val originals = fields.mapValues { it.value.get(PlaybackController) }
        @Suppress("UNCHECKED_CAST") val state = field("_state").get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val originalState = state.value
        val originalSwitch = MeloraSettings.autoSwitchSource.value
        try {
            main {
                PlaybackController.clearQueue()
                SourceResolver.clearCache()
                fields.getValue("controller").set(PlaybackController, controller)
                fields.getValue("appContext").set(PlaybackController, context)
                fields.getValue("consecutiveErrors").set(PlaybackController, 0)
                MeloraSettings.autoSwitchSource.value = true
                TrackRegistry.register(track)
                state.value = PlayerUiState(current = track, queue = listOf(track))
                controller.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        PlaybackController.javaClass.getDeclaredMethod("handlePlayerError", PlaybackException::class.java)
                            .apply { isAccessible = true }.invoke(PlaybackController, error)
                    }
                })
                player.repeatMode = repeatMode
                val queue = if (includeSuccessor) listOf(track.uid, "next") else listOf(track.uid)
                player.setMediaSources(queue.map { id ->
                    factory.createMediaSource(MediaItem.Builder().setMediaId(id).setUri("fixture://audio/$id").build())
                })
            }
            await { controller.mediaItemCount == player.mediaItemCount && controller.repeatMode == repeatMode }
            test(player, controller, resources, track.uid)
        } finally {
            resources.release.countDown()
            main {
                PlaybackController.clearQueue()
                fields.forEach { (name, field) -> field.set(PlaybackController, originals[name]) }
                state.value = originalState
                MeloraSettings.autoSwitchSource.value = originalSwitch
                monitor.close()
                controller.release(); session.release(); player.release()
                TrackRegistry.clearResolved(track.uid)
                SourceResolver.clearCache()
            }
        }
    }

    private fun field(name: String) = PlaybackController.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (!main(predicate)) { assertTrue("Media3恢复超时", SystemClock.elapsedRealtime() < deadline); Thread.sleep(10) }
    }
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private class Resources(
        val uid: String, val failures: Int, val repeatResource: Boolean, val holdFailure: Boolean,
        val preview: Boolean, val localFailure: Boolean,
    ) {
        val failedOpens = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(if (holdFailure) 1 else 0)
        val previewId = "lx:fixture:$uid:preview"
        private val fullWav = wav(20)
        private val previewWav = wav(2)
        private fun wav(seconds: Int) = ByteBuffer.allocate(44 + 16_000 * seconds).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(capacity() - 44)
        }.array()
        fun newSource() = object : DataSource {
            private var position = 0
            private var uri: Uri? = null
            private var wav = fullWav
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun getUri(): Uri? = uri
            override fun open(dataSpec: DataSpec): Long {
                uri = dataSpec.uri
                if (uri?.lastPathSegment == uid) {
                    val attempt = failedOpens.get()
                    val resource = if (repeatResource) "same" else attempt.toString()
                    val cachedClip = preview && !SourceResolver.isRejected(previewId)
                    val local = if (localFailure && attempt < failures) TrackRegistry.get(uid)?.let(LocalMediaStore::matchTrack) else null
                    wav = if (cachedClip) previewWav else fullWav
                    TrackRegistry.notifyResolved(uid, "320k", when {
                        local != null -> "localmedia"
                        cachedClip -> previewId
                        else -> "lx:fixture:$resource"
                    }, fromCompleteCache = cachedClip, localFile = local)
                    if (attempt < failures) {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS)) { "fixture wait expired" }
                        failedOpens.incrementAndGet()
                        throw IOException("fixture resource failed")
                    }
                }
                position = dataSpec.position.toInt()
                return (wav.size - position).toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (position >= wav.size) return -1
                val count = minOf(length, wav.size - position)
                wav.copyInto(buffer, offset, position, position + count); position += count
                return count
            }
            override fun close() = Unit
        }
    }
}
