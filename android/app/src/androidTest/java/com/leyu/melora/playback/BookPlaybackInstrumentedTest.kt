package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.leyu.melora.playback.local.LOCAL_AUDIO_UNAVAILABLE_MESSAGE
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.bookCatalogPageCacheKey
import com.leyu.melora.ui.leaderboard.playBoard
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 本地静音音频 + 真实ExoPlayer/MediaSession；不用在线解析器，也不改用户的歌曲和断点。 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class BookPlaybackInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixture = BookAlbumRef("kw", "fixture")

    @Test fun mixedPlaylistChapterTapOpensBookAndPlayAllKeepsMusic() {
        val bookId = "mixed-queue-${System.nanoTime()}"
        val chapters = (1..2).map { number ->
            OnlineSong(JSONObject(track(number).raw.toString())
                .put("songmid", "$bookId-$number")
                .put("albumId", bookId)
                .put("singer", "夹具主播")
                .put("bookHasMore", false)
                .put("bookPageEnd", number == 2))
        }
        val page = KwBookApi.BookChapters(chapters, hasMore = false)
        val cacheKey = bookCatalogPageCacheKey("playlistDetail.book.book_album_$bookId", 1)
        OnlineCache.put(cacheKey, page)
        try {
            withBook(load = { _, _ -> page }, resolveQueueItems = true) { player, controller, queue, item ->
                val testContext = isolatedContext()
                val initial = UiTrack.fromOnline(chapters.first())
                val initialItem = item(initial)
                val uri = initialItem.localConfiguration!!.uri
                val music = UiTrack(uri.buildUpon().fragment("music").build().toString(), "歌曲 A", "测试歌手", "测试专辑")
                val mixed = listOf(initial, music)
                val playlistId = "user_playlist.mixed-fixture"
                try {
                    withLibraryDatabase {
                        withSavedChapter(chapters.first(), uri) {
                            withInjectedPlaybackController(testContext, controller, queue, detailUid = initial.audioUid) {
                                main {
                                    PlaybackController.playFromCollection(
                                        testContext, initial, 0, playlistId, sourceUids = mixed.map(UiTrack::audioUid),
                                    ) { error("点播章节应由书本目录提供曲目") }
                                }
                                await {
                                    queue.album == BookAlbumRef("kw", bookId) && player.currentMediaItem?.mediaId == initial.audioUid &&
                                        player.mediaItemCount == 2 && player.getMediaItemAt(1).mediaId == chapters[1].audioUid &&
                                        player.isPlaying
                                }
                                main { PlaybackController.playQueue(testContext, mixed, 0, playlistId) }
                                await {
                                    queue.album == null && player.currentMediaItem?.mediaId == initial.audioUid &&
                                        player.mediaItemCount == 2 && player.getMediaItemAt(1).mediaId == music.audioUid &&
                                        player.playbackState == Player.STATE_READY
                                }
                                main { controller.seekTo(59_500L) }
                                await { player.currentMediaItem?.mediaId == music.audioUid && player.isPlaying }
                            }
                        }
                    }
                } finally {
                    testContext.getSharedPreferences("melora-queue", Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
        } finally {
            OnlineCache.clear(cacheKey)
        }
    }

    @Test fun chapter100AutomaticallyContinues101WithoutOldMusicQueue() = withBook { player, controller, queue, item ->
        main {
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.shuffleModeEnabled = true
            controller.setMediaItem(item(track(100)))
            queue.start(fixture)
            controller.prepare()
        }
        await { controller.playbackState == Player.STATE_READY && controller.mediaItemCount == 101 }
        main {
            assertEquals(Player.REPEAT_MODE_OFF, controller.repeatMode)
            assertFalse(controller.shuffleModeEnabled)
            controller.seekTo(59_500)
            controller.play()
        }
        await { player.currentMediaItem?.mediaId == track(101).audioUid && player.isPlaying }
    }

    @Test fun pausedEndedChapterDoesNotRestartWhenDirectoryArrives() {
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        withBook(load = { _, _ -> response.await() }) { player, controller, queue, item ->
            main {
                controller.setMediaItem(item(track(100)))
                queue.start(fixture)
                controller.prepare()
            }
            await { controller.playbackState == Player.STATE_READY }
            main { controller.seekTo(59_900); controller.play() }
            await { player.playbackState == Player.STATE_ENDED }
            main { controller.pause() }
            response.complete(page(2))
            await { controller.mediaItemCount == 101 }
            main {
                assertFalse(player.playWhenReady)
                assertEquals(track(100).audioUid, player.currentMediaItem?.mediaId)
            }
            val resumeContext = isolatedContext()
            try {
                withLibraryDatabase {
                    withInjectedPlaybackController(resumeContext, controller, queue) {
                        main { PlaybackController.resumeBook(resumeContext, OnlineSong.from(track(100).raw)!!) }
                        await { player.currentMediaItem?.mediaId == track(101).audioUid && player.isPlaying }
                    }
                }
            } finally {
                resumeContext.getSharedPreferences("melora-queue", Context.MODE_PRIVATE).edit().clear().commit()
                resumeContext.getSharedPreferences("melora-progress", Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    @Test fun nextWhileIdlePreparesNewChapterAfterDirectoryArrives() {
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        withBook(load = { _, _ -> response.await() }) { player, controller, queue, item ->
            main {
                controller.setMediaItem(item(track(100)))
                queue.start(fixture)
                assertTrue(queue.requestContinuation())
                controller.play()
            }
            response.complete(page(2))
            try {
                await { player.currentMediaItem?.mediaId == track(101).audioUid && player.isPlaying }
            } catch (failure: AssertionError) {
                throw AssertionError(main {
                    "engine=${player.currentMediaItem?.mediaId}/${player.playbackState}/${player.playWhenReady}, " +
                        "controller=${controller.currentMediaItem?.mediaId}/${controller.playbackState}/${controller.playWhenReady}, " +
                        "count=${controller.mediaItemCount}, book=${queue.album}"
                }, failure)
            }
        }
    }

    @Test fun rewindSupersedesPendingNextWithoutDiscardingTheDirectoryPage() {
        val requested = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val testContext = isolatedContext()
        withBook(load = { _, _ -> requested.complete(Unit); response.await() }) { player, controller, queue, item ->
            withInjectedPlaybackController(testContext, controller, queue) {
                main {
                    controller.setMediaItem(item(track(100)), 8_000L)
                    controller.prepare()
                    controller.play()
                    queue.start(fixture)
                }
                await { requested.isCompleted && player.isPlaying && controller.currentPosition >= 8_000L }
                main {
                    PlaybackController.next()
                    PlaybackController.previous()
                }
                await { player.isPlaying && player.currentPosition < 3_000L }
                response.complete(page(2))
                await { controller.mediaItemCount == 101 }
                main {
                    assertEquals(track(100).audioUid, player.currentMediaItem?.mediaId)
                    assertEquals(track(100).audioUid, controller.currentMediaItem?.mediaId)
                    assertEquals(track(101).audioUid, controller.getMediaItemAt(1).mediaId)
                }
            }
        }
    }

    @Test fun resumeSelectedChapterRestoresTimeAndKeepsFollowingChapters() = withBook { player, controller, queue, item ->
        val prefs = context.getSharedPreferences("book-continuation-test", Context.MODE_PRIVATE)
        prefs.edit().clear().putLong(track(100).uid, 32_000L).commit()
        val progress = main { PlaybackProgress(player, prefs, isEnabled = { true }) }
        try {
            main {
                controller.setMediaItems(listOf(item(track(100))), 0, C.TIME_UNSET)
                queue.start(fixture)
                controller.prepare()
            }
            await { player.playbackState == Player.STATE_READY && player.currentPosition in 31_500L..32_500L }
            await { controller.mediaItemCount == 101 }
            main {
                assertEquals(track(100).audioUid, player.currentMediaItem?.mediaId)
                assertEquals(track(101).audioUid, controller.getMediaItemAt(1).mediaId)
            }
        } finally {
            main { progress.close() }
            prefs.edit().clear().commit()
        }
    }

    @Test fun playingEarlierChapterRestoresItsPositionAndKeepsBookContinuation() = withBook(
        load = { _, _ -> error("队列已包含后续章节，不需要加载目录") },
    ) { player, controller, queue, item ->
        val testContext = isolatedContext()
        val progressPrefs = testContext.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
        val queuePrefs = testContext.getSharedPreferences("melora-queue", Context.MODE_PRIVATE)
        val previousRememberProgress = MeloraSettings.rememberProgress.value
        val chapters = (41..46).map(::track)
        val earlier = requireNotNull(OnlineSong.from(chapters[0].raw))
        val later = requireNotNull(OnlineSong.from(chapters[1].raw))
        try {
            MeloraSettings.rememberProgress.value = true
            val items = chapters.map(item)
            withLibraryDatabase {
                withSavedChapter(earlier, items.first().localConfiguration!!.uri) {
                    withInjectedPlaybackController(testContext, controller, queue, detailUid = earlier.audioUid) {
                        BookListeningProgress.persist(progressPrefs, earlier, 32_000L, 60_000L, completed = false)
                        BookListeningProgress.persist(progressPrefs, later, 17_000L, 60_000L, completed = false)
                        val progress = main { PlaybackProgress(player, progressPrefs) }
                        try {
                            main {
                                controller.setMediaItems(items, 1, C.TIME_UNSET)
                                queue.start(fixture)
                                controller.prepare()
                            }
                            await {
                                player.currentMediaItem?.mediaId == later.audioUid &&
                                    player.playbackState == Player.STATE_READY && player.currentPosition in 16_500L..17_500L
                            }
                            assertEquals(later.uid, BookListeningProgress.read(testContext, earlier).song.uid)

                            main { PlaybackController.playTrack(testContext, UiTrack.fromOnline(earlier)) }
                            await {
                                player.currentMediaItem?.mediaId == earlier.audioUid &&
                                    player.isPlaying && player.currentPosition in 31_500L..33_500L
                            }
                            main {
                                assertEquals(fixture, queue.album)
                                assertEquals(chapters.map { it.audioUid },
                                    (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId })
                                controller.seekTo(59_500L)
                            }
                            await { player.currentMediaItem?.mediaId == later.audioUid && player.isPlaying }
                        } finally {
                            main { progress.close() }
                        }
                    }
                }
            }
        } finally {
            MeloraSettings.rememberProgress.value = previousRememberProgress
            progressPrefs.edit().clear().commit()
            queuePrefs.edit().clear().commit()
        }
    }

    @Test fun restoredQueueWindowContinuesAfter755NotAfterLastOriginallyLoadedPage() = withBook { _, controller, queue, item ->
        main {
            controller.setMediaItems((556..755).map { item(track(it)) }, 199, C.TIME_UNSET)
            queue.start(fixture)
        }
        await { controller.mediaItemCount == 245 }
        main {
            assertEquals(track(755).audioUid, controller.currentMediaItem?.mediaId)
            assertEquals(track(756).audioUid, controller.getMediaItemAt(200).mediaId)
        }
    }

    @Test fun controllerResumeKeepsActiveChapterAndRestartSeeksThatChapterToZero() = withBook { player, controller, queue, item ->
        val previousRememberProgress = MeloraSettings.rememberProgress.value
        val testContext = isolatedContext()
        val progressPrefs = testContext.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
        val queuePrefs = testContext.getSharedPreferences("melora-queue", Context.MODE_PRIVATE)
        progressPrefs.edit().clear().commit()
        queuePrefs.edit().clear().commit()
        MeloraSettings.rememberProgress.value = true

        try {
            withLibraryDatabase {
                withInjectedPlaybackController(testContext, controller, queue) {
                    val chapters = (100..104).map(::track)
                    val currentSong = requireNotNull(OnlineSong.from(chapters.first().raw))
                    val staleBookSong = requireNotNull(OnlineSong.from(chapters[1].raw))
                    val progress = main {
                        PlaybackProgress(player, progressPrefs, TrackRegistry::get, isEnabled = { true })
                    }
                    try {
                        main {
                            controller.setMediaItems(chapters.map(item), 0, C.TIME_UNSET)
                            queue.start(fixture)
                            controller.prepare()
                        }
                        await {
                            player.playbackState == Player.STATE_READY &&
                                player.currentMediaItem?.mediaId == currentSong.audioUid
                        }
                        assertEquals("整书队列应复用本地测试队列而不请求目录", fixture, queue.album)
                        main {
                            controller.pause()
                            controller.seekTo(24_000L)
                        }
                        await { player.currentPosition in 23_500L..24_500L }

                        // 另一章持有更旧的每书指针；活动队列当前章必须优先于它。
                        BookListeningProgress.persist(progressPrefs, staleBookSong, 54_000L, 60_000L, completed = false)
                        main {
                            PlaybackController.resumeBook(testContext, currentSong)
                            controller.pause()
                        }
                        assertEquals(currentSong.audioUid, main { player.currentMediaItem?.mediaId })
                        assertTrue("续听当前章不得归零或套用另一章断点", main { player.currentPosition in 22_500L..26_000L })
                        assertEquals(54_000L, progressPrefs.getLong(staleBookSong.uid, 0L))

                        // 即使当前 UID 有旧断点，显式重听也必须先清断点再 seekTo(0)。
                        BookListeningProgress.persist(progressPrefs, currentSong, 45_000L, 60_000L, completed = false)
                        main {
                            PlaybackController.restartBookChapter(testContext, currentSong)
                            controller.pause()
                        }
                        await { player.currentMediaItem?.mediaId == currentSong.audioUid && player.currentPosition == 0L }
                        assertFalse(progressPrefs.contains(currentSong.uid))
                        assertFalse(progressPrefs.getBoolean("completed:${currentSong.uid}", false))
                        assertEquals(54_000L, progressPrefs.getLong(staleBookSong.uid, 0L))
                    } finally {
                        main { progress.close() }
                    }
                }
            }
        } finally {
            MeloraSettings.rememberProgress.value = previousRememberProgress
            progressPrefs.edit().clear().commit()
            queuePrefs.edit().clear().commit()
        }
    }

    @Test fun resumeAfterColdRestoreSkipsCompletedChapter() = coldCompletedChapter { context, song ->
        PlaybackController.resumeBook(context, song)
    }

    @Test fun toggleAfterColdRestoreSkipsCompletedChapter() = coldCompletedChapter { _, _ ->
        PlaybackController.toggle()
    }

    @Test fun startupAutoPlaySkipsCompletedChapter() = coldCompletedChapter()

    private fun coldCompletedChapter(resume: ((Context, OnlineSong) -> Unit)? = null) =
        withBook(resolveQueueItems = true) { player, controller, queue, item ->
            val testContext = isolatedContext()
            val chapters = (1..8).map(::track)
            val first = OnlineSong(chapters.first().raw!!)
            val progress = testContext.getSharedPreferences(BookListeningProgress.PREFS, 0)
            val prefs = testContext.getSharedPreferences("melora-queue", 0)
            val remember = MeloraSettings.rememberProgress.value
            try {
                MeloraSettings.rememberProgress.value = true
                val entries = JSONArray()
                chapters.forEach {
                    val _ = item(it) // 由 withBook 在退出时恢复原注册项。
                    entries.put(JSONObject().put("uid", it.uid).put("title", it.title)
                        .put("source", it.source).put("raw", it.raw))
                }
                prefs.edit().putString("queue", entries.toString()).putInt("index", 0)
                    .putString("bookId", fixture.id).putString("queueId", fixture.queueId).commit()
                BookListeningProgress.persist(progress, first, 60_000L, 60_000L, completed = true)
                withInjectedPlaybackController(testContext, controller, queue, detailUid = chapters[1].audioUid) {
                    main {
                        val restored = PlaybackController.javaClass.getDeclaredMethod("restoreQueue", Player::class.java,
                            Boolean::class.javaPrimitiveType!!).apply { isAccessible = true }
                            .invoke(PlaybackController, controller, resume == null)
                        assertEquals(QueueRestoreResult.Restored, restored)
                    }
                    if (resume != null) {
                        await { player.currentMediaItem?.mediaId == first.audioUid }
                        assertFalse(main { controller.playWhenReady })
                        main { resume(testContext, first) }
                    }
                    await { player.isPlaying }
                    assertEquals(chapters[1].audioUid, main { player.currentMediaItem?.mediaId })
                    assertTrue(BookListeningProgress.readChapter(testContext, first).completed)
                }
            } finally {
                MeloraSettings.rememberProgress.value = remember
                prefs.edit().clear().commit()
                progress.edit().clear().commit()
            }
        }

    @Test fun legacyChapterWithoutSupportedAlbumKeepsResumeAndColdRestartIntents() = withBook(
        load = { _, _ -> error("缺失或不支持的专辑身份不能请求酷我目录") },
    ) { _, controller, queue, item ->
        val testContext = isolatedContext()
        val progressPrefs = testContext.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
        val controllerField = PlaybackController.javaClass.getDeclaredField("controller").apply { isAccessible = true }
        val pendingField = PlaybackController.javaClass.getDeclaredField("pendingPlayback").apply { isAccessible = true }
        try {
            withLibraryDatabase {
                withInjectedPlaybackController(testContext, controller, queue) {
                    main { controllerField.set(PlaybackController, null) }
                    for (source in listOf("kw", "wy")) {
                        val song = OnlineSong(JSONObject().put("source", source).put("songmid", "legacy-$source")
                            .put("name", "旧章节-$source").put("singer", "测试主播").put("isBookChapter", true)
                            .put("albumId", if (source == "kw") "" else "other-platform-book"))
                        val track = UiTrack.fromOnline(song)
                        withSavedChapter(song, item(track).localConfiguration!!.uri) {
                            progressPrefs.edit().putLong(song.uid, 23_000L).commit()
                            main { PlaybackController.resumeBook(testContext, song) }
                            val resume = main { pendingField.get(PlaybackController) as? PendingPlaybackSelection }
                            assertEquals(song.uid, resume?.tracks?.single()?.uid)
                            assertTrue("无目录章节也必须建立续听意图", resume?.insertSingle == true)
                            assertEquals(23_000L, progressPrefs.getLong(song.uid, 0L))
                            main { PlaybackController.restartBookChapter(testContext, song) }
                            val restart = main { pendingField.get(PlaybackController) as? PendingPlaybackSelection }
                            assertEquals(song.uid, restart?.tracks?.single()?.uid)
                            assertEquals(0L, restart?.startPositionMs)
                            assertNull(restart?.queueId)
                            assertTrue("不可凭空创建专辑容器", UserLibrary.recentContainers.value.isEmpty())
                        }
                    }
                }
            }
        } finally {
            progressPrefs.edit().clear().commit()
        }
    }

    @Test fun boardSkipsFilteredPagesAndRecordsOnlyAudioThatStarts() = withBook(resolveQueueItems = true) { player, controller, queue, item ->
        val testContext = isolatedContext()
        val id = "board-history-${System.nanoTime()}"
        val board = BoardItem(id, "离线榜单", id)
        val cancelled = BoardItem("$id-cancelled", "取消的榜单", "$id-cancelled")
        val failed = BoardItem("$id-empty", "空榜单", "$id-empty")
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", "测试可播放曲目"))
        val playable = UiTrack.fromOnline(song)
        val audio = item(playable).localConfiguration!!.uri
        val invalidFile = File.createTempFile("invalid-container-", ".wav", testContext.cacheDir).apply { writeText("invalid wave") }
        val invalid = UiTrack(Uri.fromFile(invalidFile).toString(), "无法解码的文件", "", "")
        val invalidContainer = UserLibrary.PlayContainer("playlist", "$id-invalid", "不可播放的歌单", null, "kw", "$id-invalid")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pages = CopyOnWriteArrayList<Int>()
        try {
            withLibraryDatabase { libraryFile ->
                withSavedChapter(song, audio) {
                    withInjectedPlaybackController(testContext, controller, queue, listen = true) {
                        main {
                            PlaybackController.playQueue(testContext, listOf(invalid), container = invalidContainer)
                        }
                        await {
                            player.currentMediaItem?.mediaId == invalid.audioUid &&
                                (player.playerError != null || PlaybackController.state.value.playbackFailure != null)
                        }
                        runBlocking { UserLibrary.enqueueWrite {}.await() }
                        assertTrue("实际音频解码失败不记为播放", UserLibrary.recentContainers.value.isEmpty())

                        main {
                            playBoard(testContext, "kw", failed) {
                                check(it == 1)
                                SongPage(emptyList(), total = 0, page = 1, allPage = 1)
                            }
                        }
                        await { PlaybackController.state.value.message == "暂无可播放内容" }
                        runBlocking { UserLibrary.enqueueWrite {}.await() }
                        assertEquals(invalid.audioUid, main { player.currentMediaItem?.mediaId })
                        assertTrue(UserLibrary.recentContainers.value.isEmpty())

                        main {
                            playBoard(testContext, "kw", cancelled) {
                                started.complete(Unit)
                                release.await()
                                SongPage(listOf(song), total = 1, page = 1, allPage = 1)
                            }
                        }
                        await { started.isCompleted }
                        val oldRequest = main {
                            PlaybackController::class.java.getDeclaredField("queueLoadJob")
                                .apply { isAccessible = true }.get(PlaybackController) as Job
                        }
                        main {
                            playBoard(testContext, "kw", board) { page ->
                                pages += page
                                when (page) {
                                    1 -> SongPage(emptyList(), total = 11, page = 1, allPage = 2, pageSize = 10, rawCount = 10)
                                    2 -> SongPage(listOf(song), total = 11, page = 1, allPage = 2, pageSize = 10)
                                    else -> error("访问了榜单末页之外的页码")
                                }
                            }
                            assertTrue(oldRequest.isCancelled)
                        }
                        release.complete(Unit)
                        await { player.currentMediaItem?.mediaId == playable.audioUid && player.isPlaying }
                        await { UserLibrary.recentContainers.value.map { it.id } == listOf(id) }
                        runBlocking { UserLibrary.enqueueWrite {}.await() }
                        assertEquals(listOf(1, 2), pages.toList())
                        assertEquals(1, main { player.mediaItemCount })
                        val persisted = readLibraryFixture(libraryFile).getJSONArray("recentContainers")
                        assertEquals(1, persisted.length())
                        assertEquals(id, persisted.getJSONObject(0).getString("id"))
                        main { controller.pause() }
                    }
                }
            }
        } finally {
            release.complete(Unit)
            for (item in listOf(board, cancelled, failed)) OnlineCache.clear("boardSongsPage.kw.${item.bangid}")
            invalidFile.delete()
        }
    }

    @Test fun bufferedContainerRecordsAfterNextOrQueueJump() {
        val advance = listOf<() -> Unit>(PlaybackController::next, { PlaybackController.jumpTo(1) })
        for (skip in advance) {
            withBufferingContainer { _, player, _, next, container, release ->
                main { skip() }
                await { player.currentMediaItem?.mediaId == next.audioUid }
                release()
                await { player.isPlaying && UserLibrary.recentContainers.value.singleOrNull()?.id == container.id }
            }
        }
    }

    @Test fun failedSelectionAndPausePreserveAcceptedContainerUntilPlaybackStarts() {
        withBufferingContainer { testContext, player, _, _, container, release ->
            val missing = File(testContext.cacheDir, "${container.id}-missing.wav")
            val track = UiTrack(Uri.fromFile(missing).toString(), "缺失的本地歌曲", "", "")
            main { PlaybackController.playTrack(testContext, track) }
            await { PlaybackController.state.value.message == LOCAL_AUDIO_UNAVAILABLE_MESSAGE }
            main { PlaybackController.toggle() }
            await { !player.playWhenReady }
            release()
            await { player.playbackState == Player.STATE_READY }
            assertTrue(UserLibrary.recentContainers.value.isEmpty())
            main { PlaybackController.toggle() }
            await { player.isPlaying && UserLibrary.recentContainers.value.singleOrNull()?.id == container.id }
        }
    }

    @Test fun autoAdvanceToManualNextTrackDoesNotRecordUnplayedContainer() {
        withBufferingContainer(corruptFirst = true) { _, player, controller, next, _, release ->
            main { assertNotNull(PlaybackController.applyQueueNext(player, next.audioUid)) }
            await { controller.mediaItemCount == 2 && controller.getMediaItemAt(1).mediaId == next.audioUid }
            release()
            await { player.currentMediaItem?.mediaId == next.audioUid && player.isPlaying && controller.isPlaying }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertTrue(UserLibrary.recentContainers.value.isEmpty())
        }
    }

    @Test fun removedTrackReaddedByHandDoesNotInheritContainer() {
        for (insertNext in listOf(false, true)) {
            readdedTrackRecordsOnlyAfterExplicitSelection(insertNext, restore = false)
        }
    }

    @Test fun restoredQueueRetainsManualEntryProvenance() {
        readdedTrackRecordsOnlyAfterExplicitSelection(insertNext = false, restore = true)
    }

    private fun readdedTrackRecordsOnlyAfterExplicitSelection(insertNext: Boolean, restore: Boolean) {
        withBufferingContainer { testContext, player, controller, next, container, release ->
            val first = main {
                val selected = checkNotNull(controller.currentMediaItem?.let(TrackRegistry::get))
                PlaybackController.removeFromQueue(1)
                selected
            }
            val original = listOf(first, next)
            fun select(index: Int) {
                PlaybackController.playFromCollection(
                    testContext, original[index], index, container.queueId, container,
                    original.map(UiTrack::audioUid), trackAt = original::get,
                )
            }
            await { player.mediaItemCount == 1 && controller.mediaItemCount == 1 }
            main {
                if (insertNext) assertNotNull(PlaybackController.applyQueueNext(player, next.audioUid))
                else PlaybackController.addToQueue(testContext, listOf(next))
            }
            await { controller.mediaItemCount == 2 && controller.getMediaItemAt(1).mediaId == next.audioUid }
            if (restore) {
                val prefs = testContext.getSharedPreferences("melora-queue", 0)
                val savedQueue = checkNotNull(prefs.getString("queue", null))
                main {
                    controller.pause()
                    controller.clearMediaItems()
                }
                await { player.mediaItemCount == 0 && controller.mediaItemCount == 0 && !prefs.contains("queue") }
                main {
                    assertTrue(prefs.edit().putString("queue", savedQueue).putString("queueId", container.queueId)
                        .putInt("index", 0).commit())
                    val restored = PlaybackController.javaClass.getDeclaredMethod("restoreQueue", Player::class.java,
                        Boolean::class.javaPrimitiveType!!).apply { isAccessible = true }
                        .invoke(PlaybackController, controller, false)
                    assertEquals(QueueRestoreResult.Restored, restored)
                    select(0)
                }
                await {
                    controller.currentMediaItem?.mediaId == first.audioUid && controller.playWhenReady &&
                        controller.playbackState == Player.STATE_BUFFERING
                }
            }
            main { PlaybackController.jumpTo(1) }
            await { player.currentMediaItem?.mediaId == next.audioUid }
            release()
            await { player.isPlaying && controller.isPlaying }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertTrue(UserLibrary.recentContainers.value.isEmpty())

            main { select(1) }
            await { UserLibrary.recentContainers.value.singleOrNull()?.id == container.id }
        }
    }

    @Test fun autoAdvanceToCatalogContinuationRecordsBook() {
        verifyCatalogContinuation(reselect = false)
    }

    @Test fun alreadyAppendedChaptersStillBelongToBookWhenSelectionIsConfirmed() {
        verifyCatalogContinuation(reselect = true)
    }

    private fun verifyCatalogContinuation(reselect: Boolean) {
        withBufferingContainer(corruptFirst = true, audiobook = true) { context, player, controller, next, container, release ->
            await { controller.mediaItemCount > 1 && controller.getMediaItemAt(1).mediaId == next.audioUid }
            if (reselect) main {
                // 让目录追加确定先于本次点播来源确认，不靠调度速度碰运气。
                val first = checkNotNull(controller.currentMediaItem?.let(TrackRegistry::get))
                PlaybackController.playTrack(context, first, container)
                assertEquals(next.audioUid, controller.getMediaItemAt(1).mediaId)
                assertTrue(UserLibrary.recentContainers.value.isEmpty())
            }
            release()
            await {
                player.currentMediaItem?.mediaId == next.audioUid && player.isPlaying && controller.isPlaying
            }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertEquals(
                "续集实际起播后应记录且只记录这本书", listOf(container.id),
                UserLibrary.recentContainers.value.map { it.id },
            )
        }
    }

    @Test fun manuallyReaddedChapterDoesNotInheritBookHistory() {
        withBufferingContainer(corruptFirst = true, audiobook = true) { _, player, controller, next, _, release ->
            await { controller.mediaItemCount > 1 && controller.getMediaItemAt(1).mediaId == next.audioUid }
            main { PlaybackController.removeFromQueue(1) }
            await {
                player.mediaItemCount > 1 && controller.mediaItemCount == player.mediaItemCount &&
                    player.getMediaItemAt(1).mediaId != next.audioUid && controller.getMediaItemAt(1).mediaId != next.audioUid
            }
            main { assertNotNull(PlaybackController.applyQueueNext(player, next.audioUid)) }
            await { controller.getMediaItemAt(1).mediaId == next.audioUid }
            release()
            await { player.currentMediaItem?.mediaId == next.audioUid && player.isPlaying && controller.isPlaying }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertTrue(UserLibrary.recentContainers.value.isEmpty())
        }
    }

    @Test fun independentSelectionOfQueuedTrackSupersedesAcceptedContainer() {
        withBufferingContainer { testContext, player, controller, next, _, release ->
            main { PlaybackController.playTrack(testContext, next) }
            await { player.currentMediaItem?.mediaId == next.audioUid }
            release()
            await { player.isPlaying && controller.isPlaying }
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            assertTrue(UserLibrary.recentContainers.value.isEmpty())
        }
    }

    @Test fun replacingAcceptedContainerRecordsOnlyTheNewSelection() {
        withBufferingContainer { testContext, player, _, next, container, release ->
            val replacement = container.copy(id = "${container.id}-other", queueId = "${container.queueId}-other")
            main { PlaybackController.playQueue(testContext, listOf(next), container = replacement) }
            await { player.currentMediaItem?.mediaId == next.audioUid }
            release()
            await { player.isPlaying && UserLibrary.recentContainers.value.singleOrNull()?.id == replacement.id }
        }
    }

    @Test fun clearingQueueRetiresAcceptedContainerEvenIfSameTrackIsReadded() {
        val clear = listOf<(MediaController) -> Unit>({ PlaybackController.clearQueue() }, MediaController::clearMediaItems)
        for (clearQueue in clear) {
            withBufferingContainer { _, player, controller, _, _, release ->
                val item = main {
                    val selected = checkNotNull(controller.currentMediaItem)
                    clearQueue(controller)
                    selected
                }
                await { controller.mediaItemCount == 0 && player.mediaItemCount == 0 }
                release()
                main {
                    controller.addMediaItem(item)
                    controller.prepare()
                    controller.play()
                }
                await { player.currentMediaItem?.mediaId == item.mediaId && player.isPlaying && controller.isPlaying }
                runBlocking { UserLibrary.enqueueWrite {}.await() }
                assertTrue(UserLibrary.recentContainers.value.isEmpty())
            }
        }
    }

    private fun withBufferingContainer(
        corruptFirst: Boolean = false,
        audiobook: Boolean = false,
        test: (Context, ExoPlayer, MediaController, UiTrack, UserLibrary.PlayContainer, () -> Unit) -> Unit,
    ) {
        val testContext = isolatedContext()
        val id = "buffering-container-${System.nanoTime()}"
        val book = BookAlbumRef("kw", id).takeIf { audiobook }
        val songs = if (book != null) (100..105).map { number ->
            OnlineSong(JSONObject(track(number).raw.toString()).put("songmid", "$id-$number").put("albumId", id))
        } else listOf("首曲", "次曲").mapIndexed { index, name ->
            OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-$index").put("name", name))
        }
        val tracks = songs.map(UiTrack::fromOnline)
        val invalid = if (corruptFirst) File(testContext.cacheDir, "$id.wav").apply { writeText("invalid wave") }
            else null
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val container = if (book != null) {
            UserLibrary.PlayContainer("book", book.playlistId, "缓冲测试专辑", null, book.source, book.queueId)
        } else UserLibrary.PlayContainer("playlist", id, "缓冲测试歌单", null, "kw", "playlist.kw.$id")
        val continuationKey = book?.let { BookChapterCache.key(it, 2) }
        if (continuationKey != null) {
            OnlineCache.put(continuationKey, KwBookApi.BookChapters(songs.drop(1), hasMore = false, page = 2))
        }
        try {
            withBook(
                resolveQueueItems = true,
                resolveQueueItem = { requested, audio ->
                    if (requested.lastPathSegment == tracks.first().audioUid) {
                        entered.countDown()
                        check(released.await(15, TimeUnit.SECONDS)) { "等待释放首曲缓冲超时" }
                        invalid?.let(Uri::fromFile) ?: audio
                    } else audio
                },
            ) { player, controller, queue, item ->
                val audio = tracks.map(item).first().localConfiguration!!.uri
                try {
                    withLibraryDatabase {
                        withSavedChapter(songs.first(), audio) {
                            withSavedChapter(songs[1], audio) {
                                withInjectedPlaybackController(testContext, controller, queue, listen = true) {
                                    main {
                                        val initial = if (corruptFirst || audiobook) tracks.take(1) else tracks
                                        PlaybackController.playQueue(testContext, initial, container = container)
                                    }
                                    await {
                                        entered.count == 0L && controller.currentMediaItem?.mediaId == tracks.first().audioUid &&
                                            controller.playWhenReady && controller.playbackState == Player.STATE_BUFFERING
                                    }
                                    assertTrue(UserLibrary.recentContainers.value.isEmpty())
                                    test(testContext, player, controller, tracks[1], container, released::countDown)
                                    main { controller.pause() }
                                    runBlocking { UserLibrary.enqueueWrite {}.await() }
                                }
                            }
                        }
                    }
                } finally {
                    released.countDown()
                }
            }
        } finally {
            invalid?.delete()
            continuationKey?.let(OnlineCache::clear)
        }
    }

    private fun withBook(
        load: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters = { _, p -> page(p) },
        resolveQueueItems: Boolean = false,
        resolveQueueItem: (requested: Uri, audio: Uri) -> Uri = { _, audio -> audio },
        test: (ExoPlayer, MediaController, BookPlaybackQueue, (UiTrack) -> MediaItem) -> Unit,
    ) {
        val file = silentWav()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val player = main {
            val builder = ExoPlayer.Builder(context)
            if (resolveQueueItems) {
                val source = ResolvingDataSource.Factory(DefaultDataSource.Factory(context)) { spec ->
                    if (spec.uri.scheme == "melora") spec.withUri(resolveQueueItem(spec.uri, Uri.fromFile(file))) else spec
                }
                builder.setMediaSourceFactory(DefaultMediaSourceFactory(source))
            }
            builder.build().apply { volume = 0f }
        }
        val session = main { MediaSession.Builder(context, player).setId("book-test-${System.nanoTime()}").build() }
        var controller: MediaController? = null
        var queue: BookPlaybackQueue? = null
        val previousTracks = linkedMapOf<String, UiTrack?>()
        try {
            val remote = main { MediaController.Builder(context, session.token).buildAsync() }.get(5, TimeUnit.SECONDS)
            controller = remote
            val item: (UiTrack) -> MediaItem = {
                if (!previousTracks.containsKey(it.audioUid)) previousTracks[it.audioUid] = TrackRegistry.get(it.audioUid)
                TrackRegistry.register(it)
                MediaItem.Builder().setMediaId(it.audioUid).setUri(Uri.fromFile(file)).build()
            }
            val active = main {
                BookPlaybackQueue(remote, scope, TrackRegistry::get, item, { album, page, _, _ -> load(album, page) }, {}, { error(it) }).also { book ->
                    remote.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) { book.check() }
                    })
                }
            }
            queue = active
            test(player, remote, active, item)
        } finally {
            main {
                queue?.stop()
                scope.cancel()
                controller?.release()
                session.release()
                player.release()
                previousTracks.forEach { (uid, previous) ->
                    if (previous == null) TrackRegistry.forget(listOf(uid)) else TrackRegistry.register(previous)
                }
            }
            file.delete()
        }
    }

    private fun track(number: Int): UiTrack = UiTrack.fromOnline(OnlineSong(JSONObject()
        .put("source", "kw").put("songmid", "book_test_$number").put("name", "测试章节 $number")
        .put("albumId", "fixture").put("isBookChapter", true).put("interval", "01:00")
        .put("bookPage", (number - 1) / 100 + 1).put("bookPageEnd", number % 100 == 0).put("bookHasMore", true)))

    private fun page(number: Int) = KwBookApi.BookChapters(
        ((number - 1) * 100 + 1..number * 100).map { OnlineSong(track(it).raw!!) }, true, page = number,
    )

    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!main(predicate)) {
            assertTrue("等待真实播放器状态超时", SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(15)
        }
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun isolatedContext(): Context {
        val namespace = "book-controller-test-${System.nanoTime()}"
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                baseContext.getSharedPreferences("$namespace.$name", mode)
        }
    }

    private fun withSavedChapter(song: OnlineSong, uri: Uri, block: () -> Unit) {
        try {
            check(DownloadCenter.start(song, "已下载章节夹具"))
            check(DownloadCenter.done(song.audioUid, "已下载章节夹具", savedUri = uri.toString()))
            block()
        } finally {
            check(DownloadCenter.remove(song.audioUid))
        }
    }

    private fun withInjectedPlaybackController(
        testContext: Context,
        controller: MediaController,
        queue: BookPlaybackQueue,
        detailUid: String? = null,
        listen: Boolean = false,
        block: () -> Unit,
    ) {
        val names = listOf(
            "controller", "controllerFuture", "bookQueue", "appContext", "currentQueueId", "collectionSource",
            "lastSavedQueue", "playbackPreflight", "queueLoadJob", "urlPrefetchJob",
            "urlPrefetchUid", "pendingPlayback", "detailUid", "localQueueCheck", "lyricPrefetchUid", "lyricPrefetchJob",
            "pendingContainerHistory", "positionJob", "lyricJob", "artworkJob", "artworkSource",
        )
        val fields = names.associateWith { name ->
            PlaybackController.javaClass.getDeclaredField(name).apply { isAccessible = true }
        }
        val previous = main { fields.mapValues { (_, field) -> field.get(PlaybackController) } }
        assertTrue(
            "注入前不应有尚未完成的全局 MediaController 连接",
            (previous["controllerFuture"] as? java.util.concurrent.Future<*>)?.isDone != false,
        )
        listOf("playbackPreflight", "queueLoadJob", "urlPrefetchJob", "pendingPlayback").forEach { name ->
            assertNull("注入前不应有全局待处理工作：$name", previous[name])
        }
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val previousState = state.value
        try {
            main {
                fields.getValue("controller").set(PlaybackController, controller)
                fields.getValue("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                fields.getValue("bookQueue").set(PlaybackController, queue)
                fields.getValue("appContext").set(PlaybackController, testContext.applicationContext)
                fields.getValue("currentQueueId").set(PlaybackController, fixture.queueId)
                fields.getValue("lastSavedQueue").set(PlaybackController, null)
                // 只验证播放与断点时，跳过无关的网络封面和歌词刷新。
                if (detailUid != null) fields.getValue("detailUid").set(PlaybackController, detailUid)
                if (listen) {
                    assertNull("测试需要空闲的播放控制器", previous["positionJob"])
                    PlaybackController::class.java.getDeclaredMethod("attach", MediaController::class.java)
                        .apply { isAccessible = true }.invoke(PlaybackController, controller)
                }
            }
            block()
            main {
                listOf("playbackPreflight", "queueLoadJob", "urlPrefetchJob").forEach { name ->
                    assertNull("整合用例不得遗留 Controller 请求任务：$name", fields.getValue(name).get(PlaybackController))
                }
            }
        } finally {
            main {
                listOf("playbackPreflight", "queueLoadJob", "urlPrefetchJob", "localQueueCheck", "lyricPrefetchJob",
                    "positionJob", "lyricJob", "artworkJob").forEach { name ->
                    (fields.getValue(name).get(PlaybackController) as? Job)
                        ?.takeIf { it !== previous[name] }?.cancel()
                }
                fields.forEach { (name, field) -> field.set(PlaybackController, previous[name]) }
                state.value = previousState
            }
        }
    }

    private fun silentWav(): File {
        val bytes = 8_000 * 2 * 60
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
        }.array()
        return File(context.cacheDir, "book-test-${System.nanoTime()}.wav").also { file ->
            RandomAccessFile(file, "rw").use { it.setLength(44L + bytes); it.seek(0); it.write(header) }
        }
    }
}
