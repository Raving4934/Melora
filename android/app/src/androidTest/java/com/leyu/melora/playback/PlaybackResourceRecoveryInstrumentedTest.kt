package com.leyu.melora.playback

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.NetworkState.PlaybackLink
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.local.LOCAL_AUDIO_UNAVAILABLE_MESSAGE
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.usb.UsbClaimPlayback
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.google.common.util.concurrent.Futures
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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

    @Test fun noticesExpireWithoutUiAndAnOlderDismissCannotClearRepeatedText() {
        val text = "后台操作失败"
        main {
            PlaybackController.postMessage(context, text)
            val first = requireNotNull(PlaybackController.state.value.notice)
            PlaybackController.postMessage(context, text)
            val second = PlaybackController.state.value.notice
            assertNotSame(first, second)
            PlaybackController.consumeMessage(first)
            assertEquals(text, PlaybackController.state.value.message)
            assertSame(second, PlaybackController.state.value.notice)
        }
        // 不创建 Activity，不订阅播放状态，旧实现会一直保留到下次打开界面。
        await { PlaybackController.state.value.notice == null }
    }

    @Test fun twoBadResourcesCanReachThirdWithoutSkippingOrLosingProgress() = withPlayer(2) { player, controller, source, uid ->
        main { controller.seekTo(0, 7_500); controller.prepare(); controller.play() }
        await { controller.isPlaying }
        main {
            publishWithoutCatalog()
            assertNull("自动换源完成后不应补弹", PlaybackController.state.value.notice)
            assertNull(PlaybackController.state.value.playbackFailure)
            PlaybackController.postMessage(context, "下载失败")
            publishWithoutCatalog()
            assertEquals("下载失败", PlaybackController.state.value.message)
            assertNull(PlaybackController.state.value.playbackFailure)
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

    @Test fun unvalidatedNetworkReachesBackupWithoutLosingPosition() {
        val primary = "lx:fixture:primary"
        val backup = "lx:fixture:backup"
        val requests = CopyOnWriteArrayList<String>()
        withPlayer(failures = 0, playbackLink = { PlaybackLink.Unvalidated }, openResource = { slot, period ->
            val retry = slot.beginPeriod(period) as? TrackRegistry.NextSource.Retry
            val resource = if (primary in retry?.resources.orEmpty()) backup else primary
            requests += resource
            slot.publish(period, TrackRegistry.Resolution("320k", resource))
            if (resource == primary) throw DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }) { player, controller, _, uid ->
            main { controller.seekTo(0, 7500); controller.prepare(); controller.play() }
            await { player.isPlaying }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertTrue(player.currentPosition >= 7400)
            }
            assertEquals(listOf(primary, backup), requests.take(2))
        }
    }

    @Test fun unvalidatedNetworkExhaustsTheSameRetryBudgetAndKeepsCurrentItem() {
        withPlayer(failures = 10, playbackLink = { PlaybackLink.Unvalidated }) { player, controller, source, uid ->
            main { controller.seekTo(0, 7500); controller.prepare(); controller.play() }
            await { controller.playerError != null && !controller.playWhenReady }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertEquals(7500L, player.currentPosition)
                assertEquals(2, player.mediaItemCount)
                assertEquals("当前网络无法连接音源，点击播放重试", PlaybackController.state.value.playbackFailure)
            }
            assertEquals(3, source.failedOpens.get())
        }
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

    @Test fun reconnectKeepsTheSamePlayableItemAndProgress() {
        val link = AtomicReference(PlaybackLink.Offline)
        withPlayer(failures = 0, playbackLink = link::get) { player, controller, source, uid ->
            main { controller.seekTo(0, 7500); controller.prepare(); controller.play() }
            await { controller.playerError != null || controller.currentMediaItemIndex > 0 }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertEquals(1, source.failedOpens.get())
                link.set(PlaybackLink.Unvalidated)
            }
            await { player.isPlaying }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertTrue(player.currentPosition >= 7400)
                assertEquals(1, source.failedOpens.get())
            }
        }
    }

    @Test fun reconnectDuringBackupResolutionKeepsTheFailedResourceExcluded() {
        val link = AtomicReference(PlaybackLink.Validated)
        val firstBackupOpen = AtomicBoolean(true)
        val primary = "lx:fixture:primary"
        val backup = "lx:fixture:backup"
        val requests = CopyOnWriteArrayList<String>()
        withPlayer(failures = 0, playbackLink = link::get, openResource = { slot, period ->
            val retry = slot.beginPeriod(period) as? TrackRegistry.NextSource.Retry
            val resource = if (primary in retry?.resources.orEmpty()) backup else primary
            requests += resource
            if (resource == backup && firstBackupOpen.getAndSet(false)) {
                link.set(PlaybackLink.Offline)
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            }
            slot.publish(period, TrackRegistry.Resolution("320k", resource))
            if (resource == primary) throw IOException("原资源持续读取失败")
        }) { player, controller, _, uid ->
            main { controller.seekTo(0, 7500); controller.prepare(); controller.play() }
            await { link.get() == PlaybackLink.Offline &&
                controller.playerError?.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED }
            main {
                publishWithoutCatalog()
                assertTrue(PlaybackController.state.value.buffering)
                link.set(PlaybackLink.Validated)
            }
            await { player.isPlaying }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertTrue(player.currentPosition >= 7400)
            }
            assertEquals(listOf(primary, backup, backup), requests.take(3))
            assertEquals(1, requests.count { it == primary })
        }
    }

    @Test fun switchingItemsWhileOfflineRetiresThePendingRecovery() {
        val link = AtomicReference(PlaybackLink.Offline)
        withPlayer(failures = 0, playbackLink = link::get) { player, controller, source, _ ->
            main { controller.prepare(); controller.play() }
            await { controller.playerError != null || controller.currentMediaItemIndex > 0 }
            main {
                assertEquals(0, controller.currentMediaItemIndex)
                PlaybackController.next()
            }
            await { player.isPlaying && player.currentMediaItemIndex == 1 }
            link.set(PlaybackLink.Validated)
            Thread.sleep(1200)
            main {
                assertEquals("next", player.currentMediaItem?.mediaId)
                assertTrue(player.isPlaying)
                assertEquals(1, source.failedOpens.get())
            }
        }
    }

    @Test fun seekingWhileOfflineUsesOnlyTheLastPositionAfterReconnect() {
        val link = AtomicReference(PlaybackLink.Offline)
        withPlayer(failures = 0, playbackLink = link::get) { player, controller, source, uid ->
            main { controller.prepare(); controller.play() }
            await { controller.playerError != null || controller.currentMediaItemIndex > 0 }
            main {
                publishWithoutCatalog()
                assertTrue(PlaybackController.state.value.buffering)
                PlaybackController.seekTo(2500)
                PlaybackController.seekTo(11_000, play = true)
            }
            await { player.currentPosition == 11_000L }
            link.set(PlaybackLink.Validated)
            await { player.isPlaying }
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertTrue(player.currentPosition in 10_900..11_999)
                assertEquals(1, source.failedOpens.get())
            }
        }
    }

    @Test fun pauseWhileOfflinePreventsLateReconnectFromResuming() {
        val link = AtomicReference(PlaybackLink.Offline)
        withPlayer(failures = 0, playbackLink = link::get) { player, controller, source, uid ->
            main { controller.prepare(); controller.play() }
            await { controller.playerError != null || controller.currentMediaItemIndex > 0 }
            main { PlaybackController.toggle() }
            await { !player.playWhenReady }
            link.set(PlaybackLink.Validated)
            Thread.sleep(1200)
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertFalse(player.playWhenReady)
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertEquals(1, source.failedOpens.get())
            }
        }
    }

    @Test fun sessionStopWhileOfflinePreventsLateReconnectFromResuming() {
        val link = AtomicReference(PlaybackLink.Offline)
        withPlayer(failures = 0, playbackLink = link::get, externalCommands = true) { player, controller, source, uid ->
            main { controller.prepare(); controller.play() }
            await { controller.playerError != null }
            main {
                publishWithoutCatalog()
                assertTrue(PlaybackController.state.value.buffering)
                controller.stop()
            }
            await { !player.playWhenReady }
            link.set(PlaybackLink.Validated)
            Thread.sleep(1200)
            main {
                assertEquals(uid, player.currentMediaItem?.mediaId)
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertFalse(player.isPlaying)
                assertEquals(1, source.failedOpens.get())
            }
        }
    }

    @Test fun sessionNextDuringUsbClaimResumesTheSelectedSlot() =
        withPlayer(failures = 0, externalCommands = true) { player, controller, _, _ ->
            withStoppedUsbClaim(player, controller) { claim ->
                @Suppress("UNCHECKED_CAST")
                val state = field("_state").get(PlaybackController) as MutableStateFlow<PlayerUiState>
                main {
                    state.value = state.value.copy(pendingQueueId = "usb-claim-fixture")
                    controller.seekToNextMediaItem()
                }
                await { player.currentMediaItemIndex == 1 && state.value.pendingQueueId == null }
                main { claim.resume() }
                await { player.currentMediaItem?.mediaId == "next" && player.isPlaying }
            }
        }

    @Test fun sessionStopDuringUsbClaimKeepsTheStoppedSlotIdle() =
        withPlayer(failures = 0, externalCommands = true) { player, controller, _, uid ->
            withStoppedUsbClaim(player, controller) { claim ->
                main { controller.stop() }
                await { !player.playWhenReady }
                main {
                    claim.resume()
                    assertEquals(uid, player.currentMediaItem?.mediaId)
                    assertEquals(Player.STATE_IDLE, player.playbackState)
                }
            }
        }

    private fun withStoppedUsbClaim(player: ExoPlayer, controller: MediaController, test: (UsbClaimPlayback) -> Unit) {
        main { controller.prepare(); controller.play() }
        await { player.isPlaying }
        val field = UsbExclusiveAudio.javaClass.getDeclaredField("claimPlayback").apply { isAccessible = true }
        val claim = main {
            check(field.get(UsbExclusiveAudio) == null)
            UsbClaimPlayback(player).also { field.set(UsbExclusiveAudio, it); player.stop() }
        }
        try {
            await { controller.playbackState == Player.STATE_IDLE }
            test(claim)
        } finally {
            main { field.set(UsbExclusiveAudio, null) }
        }
    }

    @Test fun rangeReopenReadsTheSameFileUntilAnotherMediaPeriodIsCreated() {
        val title = "Range Fixture"
        val artist = "Fixture Artist"
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "range-reopen")
            .put("name", title).put("singer", artist).put("interval", "00:20"))
        val directory = File(context.cacheDir, "range-reopen-${System.nanoTime()}").apply { mkdirs() }
        fun file(id: String, marker: Byte): LocalSong {
            val file = File(directory, "$id.wav").apply { writeBytes(ByteArray(256) { marker }) }
            return LocalSong(id, Uri.fromFile(file).toString(), title, artist, "Fixture", 20_000, file.length(),
                "audio/raw", 44_100, 128_000, 1, 1, folder = directory.path)
        }
        fun read(source: DataSource, request: DataSpec): Byte {
            try {
                source.open(request)
                val buffer = ByteArray(1)
                assertEquals(1, source.read(buffer, 0, 1))
                return buffer.single()
            } finally { source.close() }
        }

        val first = file("range-first", 1)
        val next = file("range-next", 2)
        val previous = LocalMediaStore.songs.value
        val indexContext = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = indexContext.get(LocalMediaStore)
        val uri = TrackRegistry.songUri(song.audioUid)
        val factory = MeloraDataSourceFactory(context,
            DataSource.Factory { androidx.media3.datasource.ByteArrayDataSource(byteArrayOf(0)) })
        try {
            indexContext.set(LocalMediaStore, null)
            TrackRegistry.register(UiTrack.fromOnline(song))
            LocalMediaStore.replaceAll(listOf(first))
            val source = factory.createDataSource()
            val start = DataSpec(uri)
            assertEquals(1.toByte(), read(source, start))

            LocalMediaStore.replaceAll(listOf(next))
            val seek = start.buildUpon().setPosition(128).build()
            assertEquals(1.toByte(), read(source, seek))
            assertEquals(first.uri, TrackRegistry.resolved(song.audioUid, uri)?.localUri)
            assertEquals(2.toByte(), read(factory.createDataSource(), start))
            assertEquals(next.uri, TrackRegistry.resolved(song.audioUid, uri)?.localUri)
        } finally {
            TrackRegistry.forget(listOf(song.audioUid))
            LocalMediaStore.replaceAll(previous)
            indexContext.set(LocalMediaStore, previousContext)
            directory.deleteRecursively()
        }
    }

    @Test fun corruptHigherQualityLocalFileFallsBackToTheExistingDownloadWithoutRewritingTheIndex() =
        withPlayer(0, includeSuccessor = false, resolveLocalFiles = true) { player, controller, source, uid ->
            val directory = File(context.cacheDir, "local-recovery-${System.nanoTime()}").apply { mkdirs() }
            val audio = File(directory, "fixture.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val downloaded = File(directory, "download.wav").apply { writeBytes(source.fullWav) }
            val downloadedUri = Uri.fromFile(downloaded).toString()
            val local = LocalSong("local-recovery", Uri.fromFile(audio).toString(), "Fixture", "Fixture Artist", "Fixture",
                20_000L, audio.length(), "audio/flac", 96_000, 700_000, 1L, 1L, folder = directory.path, bitDepth = 24)
            val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
            val previousContext = contextField.get(LocalMediaStore)
            val previousSongs = LocalMediaStore.songs.value
            val song = requireNotNull(OnlineSong.from(TrackRegistry.get(uid)?.raw))
            try {
                contextField.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(listOf(local))
                val target = File(directory, "local_media.json").apply { writeText("original-index") }
                File(directory, "local_media.json.tmp").mkdir()
                contextField.set(LocalMediaStore, object : ContextWrapper(context) {
                    override fun getFilesDir(): File = directory
                    override fun getApplicationContext(): Context = this
                })
                DownloadCenter.init(context.filesDir)
                DownloadCenter.start(song, "fixture")
                DownloadCenter.done(uid, "fixture", downloaded.name, downloadedUri,
                    AudioSpecification("audio/raw", 8_000, 128_000, 16))
                val saved = requireNotNull(DownloadCenter.saved(uid))
                main {
                    MeloraSettings.autoSwitchSource.value = false
                    controller.seekTo(0, 7_500)
                    controller.prepare()
                    controller.play()
                }
                await { player.playbackState == Player.STATE_READY }
                main {
                    val itemUri = requireNotNull(player.currentMediaItem?.localConfiguration?.uri)
                    assertEquals(uid, player.currentMediaItem?.mediaId)
                    assertEquals(1, player.mediaItemCount)
                    assertTrue(player.currentPosition >= 7_000)
                    assertEquals(downloadedUri, TrackRegistry.resolved(uid, itemUri)?.localUri)
                    assertEquals(setOf(local.uri), TrackRegistry.slot(uid, itemUri)?.excludedLocalUris)
                }
                assertEquals(saved, DownloadCenter.saved(uid))
                assertEquals(local, LocalMediaStore.find(local.id))
                assertEquals("original-index", target.readText())
                assertArrayEquals(byteArrayOf(1, 2, 3), audio.readBytes())
            } finally {
                DownloadCenter.remove(uid)
                contextField.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(previousSongs)
                contextField.set(LocalMediaStore, previousContext)
                directory.deleteRecursively()
            }
        }

    @Test fun missingLegacyDownloadFallsBackToMatchingLocalFile() =
        withPlayer(0, includeSuccessor = false, resolveLocalFiles = true) { player, controller, source, uid ->
            val audio = File(context.cacheDir, "legacy-fallback-${System.nanoTime()}.wav").apply {
                writeBytes(source.fullWav)
            }
            val local = LocalSong("legacy-fallback", Uri.fromFile(audio).toString(), "Fixture", "Fixture Artist", "Fixture",
                20_000L, audio.length(), "audio/raw", 8_000, 128_000, 1L, 1L, folder = audio.parent.orEmpty(), bitDepth = 16)
            val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
            val previousContext = contextField.get(LocalMediaStore)
            val previousSongs = LocalMediaStore.songs.value
            val song = requireNotNull(OnlineSong.from(TrackRegistry.get(uid)?.raw))
            try {
                contextField.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(listOf(local))
                DownloadCenter.init(context.filesDir)
                // 旧版下载只记文件名。按正常任务流程建立成品，回滚接口不能创建已删除的记录。
                assertTrue(DownloadCenter.start(song, "下载", id = uid))
                assertTrue(DownloadCenter.done(uid, "已下载", fileName = "missing-$uid.wav"))
                val legacy = requireNotNull(DownloadCenter.saved(uid))
                assertEquals(DownloadCenter.Status.Done, legacy.status)
                assertNull(legacy.savedUri)
                main {
                    MeloraSettings.autoSwitchSource.value = false
                    controller.prepare()
                    controller.play()
                }
                await { player.isPlaying }
                main {
                    val itemUri = requireNotNull(player.currentMediaItem?.localConfiguration?.uri)
                    assertEquals(local.uri, TrackRegistry.resolved(uid, itemUri)?.localUri)
                    assertNull(player.playerError)
                }
                assertEquals(DownloadCenter.Status.Failed, DownloadCenter.saved(uid)?.status)
                assertEquals("missing-$uid.wav", DownloadCenter.saved(uid)?.fileName)
            } finally {
                DownloadCenter.remove(uid)
                LocalMediaStore.replaceAll(previousSongs)
                contextField.set(LocalMediaStore, previousContext)
                audio.delete()
            }
        }

    @Test fun savedLocalSongUsesItsFileRegardlessOfEnabledSources() =
        withPlayer(0, includeSuccessor = false, resolveLocalFiles = true) { player, controller, source, _ ->
            val directory = File(context.cacheDir, "saved-local-${System.nanoTime()}").apply { mkdirs() }
            val app = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = directory
                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences("${directory.name}-$name", mode)
            }
            val audio = File(directory, "saved.wav").apply { writeBytes(source.fullWav) }
            val invalid = File(directory, "different-file.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val local = LocalSong(directory.name, Uri.fromFile(audio).toString(), "Fixture", "Fixture Artist", "Fixture",
                20_000L, audio.length(), "audio/raw", 8_000, 128_000, 1L, 1L, folder = directory.path, bitDepth = 16)
            val saved = UiTrack.fromOnline(local.toOnlineSong())
            val missing = UiTrack.fromOnline(local.copy(id = "${local.id}-missing",
                uri = Uri.fromFile(File(directory, "missing.wav")).toString()).toOnlineSong())
            val indexContext = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
            val previousContext = indexContext.get(LocalMediaStore)
            val previousSongs = LocalMediaStore.songs.value
            val controllerFuture = field("controllerFuture")
            val previousControllerFuture = controllerFuture.get(PlaybackController)
            try {
                indexContext.set(LocalMediaStore, null)
                LocalMediaStore.replaceAll(listOf(local.copy(id = "${local.id}-different", uri = Uri.fromFile(invalid).toString())))
                assertNull(LocalMediaStore.matchTrack(saved))
                assertFalse(LxScriptPool.hasEnabledScripts(app))
                main {
                    controllerFuture.set(PlaybackController, Futures.immediateFuture(controller))
                    PlaybackController.playTrack(app, saved)
                }
                await { player.currentMediaItem?.mediaId == saved.uid && player.isPlaying }
                assertEquals("localmedia", main { TrackRegistry.resolved(saved.uid, player.currentMediaItem?.localConfiguration?.uri)?.resourceId })
                val scriptDir = File(directory, LxScriptStore.DIRECTORY)
                for (enabled in listOf(false, true)) {
                    if (enabled) {
                        check(scriptDir.isDirectory || scriptDir.mkdirs())
                        File(scriptDir, "unrelated-source.js").writeText("// 本地文件校验不运行此脚本")
                        app.getSharedPreferences(LxScriptStore.PREFS, Context.MODE_PRIVATE)
                            .edit().putBoolean("unrelated-source.js", true).apply()
                        LxScriptStore.invalidateDirectoryRevisions(scriptDir)
                    }
                    assertEquals(enabled, LxScriptPool.hasEnabledScripts(app))
                    main {
                        PlaybackController.consumeMessage()
                        PlaybackController.playTrack(app, missing)
                    }
                    await { PlaybackController.state.value.message == LOCAL_AUDIO_UNAVAILABLE_MESSAGE }
                    main {
                        assertEquals(saved.uid, player.currentMediaItem?.mediaId)
                        assertTrue(player.isPlaying)
                    }
                }
            } finally {
                main {
                    PlaybackController.clearQueue()
                    controllerFuture.set(PlaybackController, previousControllerFuture)
                    TrackRegistry.forget(setOf(saved.uid))
                }
                LocalMediaStore.replaceAll(previousSongs)
                indexContext.set(LocalMediaStore, previousContext)
                LxScriptStore.invalidateDirectoryRevisions(File(directory, LxScriptStore.DIRECTORY))
                directory.deleteRecursively()
            }
        }

    @Test fun downloadPlaybackUsesTheSelectedFileEvenWithDifferentTaskAndSongIds() =
        withPlayer(0, includeSuccessor = false, resolveLocalFiles = true) { player, controller, source, uid ->
            val directory = File(context.cacheDir, "saved-download-${System.nanoTime()}").apply { mkdirs() }
            val app = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = directory
                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences("${directory.name}-$name", mode)
            }
            val song = requireNotNull(OnlineSong.from(TrackRegistry.get(uid)?.raw))
            val taskIds = listOf("local-${song.songmid}-a", "local-${song.songmid}-b")
            val files = taskIds.map { File(directory, "$it.wav").apply { writeBytes(source.fullWav) } }
            val controllerFuture = field("controllerFuture")
            val previousControllerFuture = controllerFuture.get(PlaybackController)
            try {
                DownloadCenter.init(context.filesDir)
                val downloaded = taskIds.zip(files).map { (id, file) ->
                    check(DownloadCenter.start(song, "下载", id = id))
                    check(DownloadCenter.done(id, "已下载", file.name, Uri.fromFile(file).toString()))
                    checkNotNull(DownloadCenter.saved(id))
                }
                assertNull(DownloadCenter.saved(uid))
                assertFalse(LxScriptPool.hasEnabledScripts(app))
                for (record in downloaded) {
                    main {
                        controllerFuture.set(PlaybackController, Futures.immediateFuture(controller))
                        PlaybackController.playDownloaded(app, record)
                    }
                    await {
                        val item = player.currentMediaItem ?: return@await false
                        player.isPlaying && TrackRegistry.resolved(uid, item.localConfiguration?.uri)?.downloadUri == record.savedUri
                    }
                    main {
                        assertEquals(uid, player.currentMediaItem?.mediaId)
                        assertEquals(1, player.mediaItemCount)
                        assertEquals(record.savedUri, player.currentMediaItem?.downloadedAudioUri())
                        assertTrue(PlaybackController.state.value.isCurrentDownload(record))
                    }
                }
                val savedQueue = app.getSharedPreferences("melora-queue", Context.MODE_PRIVATE).getString("queue", null)
                assertEquals(downloaded.last().savedUri,
                    org.json.JSONArray(checkNotNull(savedQueue)).getJSONObject(0).getString("downloadUri"))
                main { PlaybackController.playTrack(app, UiTrack.fromOnline(song)) }
                main {
                    assertTrue(player.isPlaying)
                    assertEquals(downloaded.last().savedUri, player.currentMediaItem?.downloadedAudioUri())
                }
                check(files.first().delete())
                main { PlaybackController.playDownloaded(app, downloaded.first()) }
                await { PlaybackController.state.value.message == LOCAL_AUDIO_UNAVAILABLE_MESSAGE }
                main {
                    assertTrue(player.isPlaying)
                    assertEquals(downloaded.last().savedUri, player.currentMediaItem?.downloadedAudioUri())
                }
            } finally {
                main {
                    PlaybackController.clearQueue()
                    controllerFuture.set(PlaybackController, previousControllerFuture)
                }
                taskIds.forEach { val _ = DownloadCenter.remove(it) }
                directory.deleteRecursively()
            }
        }

    @Test fun downloadedSongRecoversMovedFileOnlyAfterConfirmingItsIdentity() =
        withPlayer(0, includeSuccessor = false, resolveLocalFiles = true) { player, controller, source, uid ->
            val directory = File(context.cacheDir, "moved-download-${System.nanoTime()}").apply { mkdirs() }
            val app = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = directory
                override fun getSharedPreferences(name: String, mode: Int) =
                    super.getSharedPreferences("${directory.name}-$name", mode)
            }
            val raw = checkNotNull(TrackRegistry.get(uid)?.raw)
            val song = OnlineSong(JSONObject(raw.toString()).put("singer", "Test Artist")
                .put("albumName", "Fixture Album").put("interval", "00:01"))
            val tree = DocumentsContract.buildTreeDocumentUri("${instrumentation.context.packageName}.download-fixture", "root")
            val previousDownloadPath = MeloraSettings.downloadPath.value
            val controllerFuture = field("controllerFuture")
            val previousControllerFuture = controllerFuture.get(PlaybackController)
            val taskId = "local-${song.songmid}"
            try {
                DownloadFixtureProvider.grantTree(instrumentation, false)
                val folder = checkNotNull(DocumentFile.fromTreeUri(app, tree))
                val fileName = "${directory.name}.mp3"
                val file = checkNotNull(folder.createFile("audio/mpeg", fileName))
                val missing = Uri.fromFile(File(directory, fileName)).toString()
                MeloraSettings.downloadPath.value = tree.toString()
                DownloadCenter.init(context.filesDir)
                check(DownloadCenter.start(song, "下载", id = taskId))
                check(DownloadCenter.done(taskId, "已下载", fileName, missing))
                val record = checkNotNull(DownloadCenter.saved(taskId))
                var defaultFile: Uri? = null
                try {
                    checkNotNull(app.contentResolver.openOutputStream(file.uri, "wt")).use { it.write(source.fullWav) }
                    assertFalse(checkNotNull(inspectDownloadAudio(app, file.uri)).matches(song, trustedIdentity = false))
                    main {
                        controllerFuture.set(PlaybackController, Futures.immediateFuture(controller))
                        PlaybackController.playDownloaded(app, record)
                    }
                    await { PlaybackController.state.value.message == LOCAL_AUDIO_UNAVAILABLE_MESSAGE }
                    assertEquals(missing, DownloadCenter.saved(taskId)?.savedUri)
                    main { assertNull(player.currentMediaItem?.downloadedAudioUri()) }

                    // Android 10+ 保留自定义目录的错误同名文件，只在默认下载目录放入真文件。
                    val matchingUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Melora/")
                        }
                        checkNotNull(app.contentResolver.insert(
                            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values,
                        )).also { defaultFile = it }
                    } else file.uri
                    instrumentation.context.assets.open("audio/fixture-128.mp3").use { input ->
                        checkNotNull(app.contentResolver.openOutputStream(matchingUri, "wt")).use { output -> input.copyTo(output) }
                    }
                    assertTrue(checkNotNull(inspectDownloadAudio(app, matchingUri)).matches(song, trustedIdentity = false))
                    main { PlaybackController.playDownloaded(app, record) }
                    await { player.isPlaying && player.currentMediaItem?.downloadedAudioUri() == matchingUri.toString() }
                    assertEquals(matchingUri.toString(), DownloadCenter.saved(taskId)?.savedUri)
                    assertNull(DownloadCenter.saved(uid))
                } finally {
                    main { PlaybackController.clearQueue() }
                    defaultFile?.let { app.contentResolver.delete(it, null, null) }
                    val _ = file.delete()
                }
            } finally {
                MeloraSettings.downloadPath.value = previousDownloadPath
                main { controllerFuture.set(PlaybackController, previousControllerFuture) }
                val _ = DownloadCenter.remove(taskId)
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
                assertEquals("初次加载及两个不同资源的重试", 3, source.failedOpens.get())
                val reason = "播放失败（音源无法访问），点击播放重试"
                assertEquals(reason, PlaybackController.state.value.message)
                PlaybackController.consumeMessage()
                publishWithoutCatalog()
                assertNull(PlaybackController.state.value.notice)
                assertEquals("关闭提示后仍需解释停播原因", reason, PlaybackController.state.value.playbackFailure)
                controller.prepare()
                publishWithoutCatalog()
                assertNull("重新准备后清除停播原因", PlaybackController.state.value.playbackFailure)
            }
        }

    // 夹具只转发错误事件；在检查点手动发布真实控制器状态，隔离封面和歌词的联网预取。
    private fun publishWithoutCatalog() {
        val app = field("appContext")
        val previous = app.get(PlaybackController)
        app.set(PlaybackController, null)
        try {
            PlaybackController.publish()
        } finally {
            app.set(PlaybackController, previous)
        }
    }

    private fun withPlayer(
        failures: Int,
        repeatResource: Boolean = false,
        holdFailure: Boolean = false,
        includeSuccessor: Boolean = true,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        preview: Boolean = false,
        catalogInterval: String = "00:00",
        resolveLocalFiles: Boolean = false,
        playbackLink: () -> PlaybackLink = { PlaybackLink.Validated },
        externalCommands: Boolean = false,
        openResource: ((TrackRegistry.Slot, Long) -> Unit)? = null,
        test: (ExoPlayer, MediaController, Resources, String) -> Unit,
    ) {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "recovery-${System.nanoTime()}")
            .put("name", "Fixture").put("singer", "Fixture Artist").put("interval", catalogInterval))
        val track = UiTrack.fromOnline(song)
        val resources = Resources(track.uid, failures, repeatResource, holdFailure, preview, playbackLink, openResource)
        val fixtureSource = DataSource.Factory { resources.newSource() }
        val source = if (resolveLocalFiles) MeloraDataSourceFactory(context, fixtureSource) else fixtureSource
        val factory = ProgressiveMediaSource.Factory(source)
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getMinimumLoadableRetryCount(dataType: Int): Int = 0
                override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    androidx.media3.common.C.TIME_UNSET
            })
        val player = main { ExoPlayer.Builder(context).setMediaSourceFactory(factory).build().apply { volume = 0f } }
        val monitor = main { AudioOutputMonitor(player, AudioOutputProbe()) }
        val session = main {
            MediaSession.Builder(context, player).setId("recovery-${System.nanoTime()}")
                .setCallback(PlaybackSessionCallback(onFavorite = { error("unexpected favorite command") }, onExit = {}))
                .build()
        }
        val controller = main {
            val builder = MediaController.Builder(context, session.token)
            if (!externalCommands) builder.setConnectionHints(PlaybackSessionCallback.appControllerHints())
            builder.buildAsync()
        }.get(5, TimeUnit.SECONDS)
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
                        PlaybackController.handlePlayerError(error) { playbackLink() }
                    }
                })
                player.repeatMode = repeatMode
                val queue = if (includeSuccessor) listOf(track.uid, "next") else listOf(track.uid)
                player.setMediaSources(queue.map { id ->
                    val uri = TrackRegistry.songUri(id)
                    factory.createMediaSource(MediaItem.Builder().setMediaId(id).setUri(uri).build())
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
                TrackRegistry.forget(listOf(track.uid, "next"))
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
        val preview: Boolean, val playbackLink: () -> PlaybackLink, val openResource: ((TrackRegistry.Slot, Long) -> Unit)?,
    ) {
        val failedOpens = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(if (holdFailure) 1 else 0)
        val previewId = "lx:fixture:$uid:preview"
        val fullWav = wav(20)
        private val previewWav = wav(2)
        private fun wav(seconds: Int) = ByteBuffer.allocate(44 + 16_000 * seconds).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(capacity() - 44)
        }.array()
        fun newSource() = object : DataSource {
            private val period = TrackRegistry.createPeriodId()
            private var position = 0
            private var uri: Uri? = null
            private var wav = fullWav
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun getUri(): Uri? = uri
            override fun open(dataSpec: DataSpec): Long {
                uri = dataSpec.uri
                if (uri?.lastPathSegment == uid) {
                    val slot = TrackRegistry.slot(uid, dataSpec.uri)
                    if (openResource != null) {
                        openResource.invoke(checkNotNull(slot), period)
                    } else {
                        val attempt = failedOpens.get()
                        val resource = if (repeatResource) "same" else attempt.toString()
                        val cachedClip = preview && !SourceResolver.isRejected(previewId)
                        wav = if (cachedClip) previewWav else fullWav
                        val resourceId = if (cachedClip) previewId else "lx:fixture:$resource"
                        slot?.let {
                            it.beginPeriod(period)
                            it.publish(period, TrackRegistry.Resolution("320k", resourceId, fromCompleteCache = cachedClip))
                        }
                        if (playbackLink() == PlaybackLink.Offline || attempt < failures) {
                            entered.countDown()
                            check(release.await(5, TimeUnit.SECONDS)) { "fixture wait expired" }
                            failedOpens.incrementAndGet()
                            throw IOException("fixture resource failed")
                        }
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
