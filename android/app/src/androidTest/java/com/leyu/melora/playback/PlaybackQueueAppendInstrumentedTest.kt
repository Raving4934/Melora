package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 实际Media3队列与保存窗口；只使用隔离包缓存静音文件，不解析在线音源。 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackQueueAppendInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testContext = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            baseContext.getSharedPreferences("queue-fixture.$name", mode)
    }
    private val prefs get() = testContext.getSharedPreferences("melora-queue", 0)
    private val checkpointPrefs get() = testContext.getSharedPreferences(PlaybackController.PREFS_QUEUE_POSITION, 0)
    private fun readSavedPosition() = savedQueuePosition(prefs.all, checkpointPrefs.all) ?: -1L
    private fun track(id: String) = UiTrack(id, "同名歌曲", "测试歌手", "测试专辑")

    @Test fun librarySongTapsKeepManualOrderAndUseTheSelectedSourceIndex() =
        withCollectionPlayback { player, controller, fileTrack ->
            val audio = fileTrack("library").uid
            val queueId = "user_playlist.test"
            val songs = List(3) { index ->
                OnlineSong(JSONObject().put("source", "local").put("songmid", "library-$index")
                    .put("name", "测试曲目").put("localUri", audio))
            }
            val source = LibraryPlaybackSource(songs)
            val ids = songs.map(OnlineSong::audioUid)
            val reordered = listOf(ids[2], ids[0], ids[1])
            try {
                main {
                    TrackRegistry.registerAll(songs.map(UiTrack::fromOnline))
                    controller.setMediaItems(reordered.map { MediaItem.Builder().setMediaId(it).setUri(audio).build() })
                    controller.prepare()
                    field("currentQueueId").set(PlaybackController, queueId)
                    field("collectionSource").set(PlaybackController, CollectionQueueSource(ids))
                }
                await { player.playbackState == Player.STATE_READY && uids(player) == reordered }
                main {
                    assertTrue(PlaybackController.isCurrentCollection(queueId, songs))
                    assertFalse(PlaybackController.isCurrentCollection("another", songs))
                    assertFalse(PlaybackController.isCurrentCollection(queueId, songs.reversed()))
                    assertFalse(PlaybackController.isCurrentCollection(queueId, songs.dropLast(1)))
                }
                for (index in listOf(1, 0)) {
                    main { PlaybackController.playLibrarySong(testContext, source, index, queueId) }
                    await { player.currentMediaItem?.mediaId == ids[index] && uids(player) == reordered }
                }
            } finally {
                main { TrackRegistry.forget(ids) }
            }
        }

    @Test fun newerPlaybackAndClearCancelInFlightLibraryOrder() =
        withCollectionPlayback { player, _, fileTrack ->
            val replacement = fileTrack("newer")
            for (clear in listOf(false, true)) {
                val entered = CountDownLatch(1)
                val resume = CountDownLatch(1)
                val source = LibraryPlaybackSource(object : AbstractList<OnlineSong>() {
                    override val size = 2
                    override fun get(index: Int): OnlineSong {
                        if (index == 0) {
                            entered.countDown()
                            resume.await(5, TimeUnit.SECONDS)
                        }
                        return OnlineSong(JSONObject().put("source", "local").put("songmid", "old-$index"))
                    }
                })
                val job = main {
                    PlaybackController.playLibrarySong(testContext, source, 1, "library.favorites")
                    field("playbackPreflight").get(PlaybackController) as Job
                }
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    main {
                        if (clear) PlaybackController.clearQueue()
                        else PlaybackController.playQueue(testContext, listOf(replacement))
                    }
                    assertTrue(job.isCancelled)
                } finally {
                    resume.countDown()
                }
                val expected = if (clear) emptyList() else listOf(replacement.uid)
                await { job.isCompleted && uids(player) == expected }
            }
        }

    @Test fun localLibraryTapReplacesFilteredAndSelectedQueues() =
        withCollectionPlayback { player, _, fileTrack ->
            val tracks = listOf("a", "b", "c").map(fileTrack)
            val selected = tracks[1]
            val sourceUids = tracks.map(UiTrack::uid)
            val subqueues = mapOf(
                "local.search" to listOf(selected),
                "local.selection" to listOf(selected),
                "local.songs.shuffle" to tracks.asReversed(),
            )
            for ((subqueueId, subqueue) in subqueues) {
                main { PlaybackController.playQueue(testContext, subqueue, queueId = subqueueId) }
                await { uids(player) == subqueue.map(UiTrack::uid) }
                main {
                    PlaybackController.playFromCollection(
                        testContext, selected, 1, LocalSongsContent().queueId, sourceUids = sourceUids, trackAt = tracks::get,
                    )
                }
                await { uids(player) == sourceUids && player.currentMediaItemIndex == 1 }
            }
        }

    @Test fun switchingLocalSortUsesThatOrderWithoutClearingTheQueueFirst() =
        withCollectionPlayback { player, _, fileTrack ->
            val ascending = listOf("a", "b", "c").map(fileTrack)
            val descending = ascending.asReversed()
            val selected = ascending[1]
            val next = fileTrack("manual-next")
            val ascendingQueueId = LocalSongsContent().queueId
            val descendingQueueId = LocalSongsContent(ascending = false).queueId

            fun select(tracks: List<UiTrack>, queueId: String, index: Int = 1) = main {
                PlaybackController.playFromCollection(
                    testContext, tracks[index], index, queueId,
                    sourceUids = tracks.map(UiTrack::uid), trackAt = tracks::get,
                )
            }

            select(ascending, ascendingQueueId)
            await { uids(player) == ascending.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
            main { PlaybackController.removeFromQueue(0) }
            await { uids(player) == ascending.drop(1).map(UiTrack::uid) }
            main { PlaybackController.addToQueueNext(testContext, next) }
            val edited = listOf(selected.uid, next.uid, ascending.last().uid)
            await { uids(player) == edited }
            select(ascending, ascendingQueueId, index = 2)
            await { uids(player) == edited && player.currentMediaItemIndex == 2 }

            val expected = descending.map(UiTrack::uid)
            select(descending, descendingQueueId)
            await {
                uids(player) == expected && player.currentMediaItemIndex == 1 &&
                    player.nextMediaItemIndex == 2
            }
            main { PlaybackController.clearQueue() }
            await { player.mediaItemCount == 0 }
            select(descending, descendingQueueId)
            await { uids(player) == expected && player.currentMediaItemIndex == 1 && player.nextMediaItemIndex == 2 }
        }

    @Test fun selectingTheEndOfFirstPagePlaysIntoTheLoadedSecondPage() =
        withCollectionPlayback { player, _, fileTrack ->
            val tracks = listOf("a", "b", "c", "d").map(fileTrack)
            val firstPage = tracks.take(2)
            val selected = firstPage.last()
            val queueId = "board.wy.fixture"
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = firstPage.map(UiTrack::uid), trackAt = firstPage::get,
                )
            }
            await { uids(player) == firstPage.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
            val sourceUids = tracks.map(UiTrack::uid)
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = sourceUids, trackAt = tracks::get,
                )
            }
            await {
                uids(player) == sourceUids && player.currentMediaItemIndex == 1 && player.nextMediaItemIndex == 2
            }
        }

    @Test fun extendingACollectionKeepsQueueEditsAndOnlyMaterializesNewSongs() =
        withCollectionPlayback { player, _, fileTrack ->
            val tracks = listOf("a", "b", "c", "d", "e").map(fileTrack)
            val firstPage = tracks.take(3)
            val selected = firstPage[1]
            val next = fileTrack("manual-next")
            val queueId = "user_playlist.fixture"
            main { PlaybackController.playQueue(testContext, firstPage, 1, queueId) }
            await { uids(player) == firstPage.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
            main { PlaybackController.removeFromQueue(0) }
            await { uids(player) == firstPage.drop(1).map(UiTrack::uid) }
            main { PlaybackController.addToQueueNext(testContext, next) }
            val edited = listOf(selected, next, firstPage.last()).map(UiTrack::uid)
            await { uids(player) == edited }

            val created = mutableListOf<Int>()
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = tracks.map(UiTrack::uid),
                ) { index ->
                    created += index
                    tracks[index]
                }
            }
            val appended = edited + tracks.drop(firstPage.size).map(UiTrack::uid)
            await { uids(player) == appended && player.currentMediaItem?.mediaId == selected.uid }
            main { assertEquals(listOf(3, 4), created) }
        }

    @Test fun selectingFromANewRecommendationBatchReplacesTheOldQueue() =
        withCollectionPlayback { player, _, fileTrack ->
            val newBatch = listOf("a", "b", "c", "d").map(fileTrack)
            val oldBatch = newBatch.take(3)
            val selected = oldBatch[1]
            val next = fileTrack("manual-next")
            val queueId = "discover.guess"
            main { PlaybackController.playQueue(testContext, oldBatch, 1, queueId) }
            await { uids(player) == oldBatch.map(UiTrack::uid) }
            main { PlaybackController.addToQueueNext(testContext, next) }
            val edited = listOf(oldBatch.first(), selected, next, oldBatch.last()).map(UiTrack::uid)
            await { uids(player) == edited }

            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = oldBatch.map(UiTrack::uid),
                    sourceMayGrow = false, trackAt = oldBatch::get,
                )
            }
            await { uids(player) == edited && player.currentMediaItem?.mediaId == selected.uid }

            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = newBatch.map(UiTrack::uid),
                    sourceMayGrow = false, trackAt = newBatch::get,
                )
            }
            await { uids(player) == newBatch.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
        }

    @Test fun restoredRecommendationBatchKeepsAddedAndRemovedSongsWhenSelectingAgain() =
        withCollectionPlayback { player, controller, fileTrack ->
            val batch = listOf("a", "b", "c").map(fileTrack)
            val selected = batch[1]
            val next = fileTrack("manual-next")
            val queueId = "discover.daily"
            val sourceUids = batch.map(UiTrack::uid)
            main { PlaybackController.playQueue(testContext, batch, 1, queueId) }
            await { uids(player) == sourceUids && player.currentMediaItem?.mediaId == selected.uid }
            main { PlaybackController.removeFromQueue(0) }
            await { uids(player) == sourceUids.drop(1) }
            main { PlaybackController.addToQueueNext(testContext, next) }
            val edited = listOf(selected, next, batch.last()).map(UiTrack::uid)
            await { uids(player) == edited }

            main {
                controller.clearMediaItems()
                field("currentQueueId").set(PlaybackController, null)
                field("collectionSource").set(PlaybackController, null)
                field("lastSavedQueue").set(PlaybackController, null)
            }
            await { player.mediaItemCount == 0 }
            restoreQueue(controller, autoPlay = false)
            await { uids(player) == edited && player.currentMediaItem?.mediaId == selected.uid }
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = sourceUids,
                    sourceMayGrow = false, trackAt = batch::get,
                )
            }
            await { uids(player) == edited && player.currentMediaItem?.mediaId == selected.uid }

            val completeBatch = batch + listOf("d", "e").map(fileTrack)
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = completeBatch.map(UiTrack::uid),
                    sourceMayGrow = false, trackAt = completeBatch::get,
                )
            }
            val completedQueue = edited + completeBatch.drop(batch.size).map(UiTrack::uid)
            await { uids(player) == completedQueue && player.currentMediaItem?.mediaId == selected.uid }

            val replacedBatch = listOf(completeBatch.last(), selected, batch.first())
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = replacedBatch.map(UiTrack::uid),
                    sourceMayGrow = false, trackAt = replacedBatch::get,
                )
            }
            await { uids(player) == replacedBatch.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
        }

    @Test fun shufflePageExtensionPreservesTheManualNextSuccessor() =
        withCollectionPlayback { player, controller, fileTrack ->
            val firstPage = listOf("a", "b", "c").map(fileTrack)
            val tracks = firstPage + List(24) { index -> fileTrack("page-two-$index") }
            val selected = firstPage[1]
            val next = fileTrack("manual-next")
            val queueId = "board.wy.shuffle-fixture"
            main { PlaybackController.playQueue(testContext, firstPage, 1, queueId) }
            await { uids(player) == firstPage.map(UiTrack::uid) && player.currentMediaItemIndex == 1 }
            main {
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(1, 2, 0), 7L))
                controller.shuffleModeEnabled = true
            }
            await { player.shuffleModeEnabled && controller.shuffleModeEnabled }
            main { PlaybackController.addToQueueNext(testContext, next) }
            await {
                player.mediaItemCount == 4 && player.hasNextMediaItem() &&
                    player.getMediaItemAt(player.nextMediaItemIndex).mediaId == next.uid
            }

            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = tracks.map(UiTrack::uid), trackAt = tracks::get,
                )
            }
            await(onTimeout = { "Player ${describePlayback(player)}. Controller ${describePlayback(controller)}" }) {
                player.mediaItemCount == tracks.size + 1 && controller.mediaItemCount == tracks.size + 1 &&
                    player.isPlaying && controller.isPlaying
            }
            main {
                assertTrue(player.shuffleModeEnabled)
                assertEquals(selected.uid, player.currentMediaItem?.mediaId)
                assertEquals(next.uid, player.getMediaItemAt(player.nextMediaItemIndex).mediaId)
                PlaybackController.seekTo(59_500L)
            }
            await(onTimeout = { "Expected ${next.uid} after ${selected.uid}. ${describePlayback(player)}" }) {
                player.currentMediaItem?.mediaId == next.uid && player.isPlaying
            }
        }

    @Test fun restoredCollectionAddsNewPageWithoutResurrectingRemovedSong() =
        withCollectionPlayback { player, controller, fileTrack ->
            val tracks = listOf("a", "b", "c", "d").map(fileTrack)
            val firstPage = tracks.take(3)
            val selected = firstPage[1]
            val queueId = "user_playlist.fixture"
            main { PlaybackController.playQueue(testContext, firstPage, 1, queueId) }
            await { uids(player) == firstPage.map(UiTrack::uid) }
            main { PlaybackController.removeFromQueue(0) }
            val edited = firstPage.drop(1).map(UiTrack::uid)
            await { uids(player) == edited }
            main {
                // 模拟进程停止，只保留实际播放控制器写入的本地快照。
                controller.clearMediaItems()
                field("currentQueueId").set(PlaybackController, null)
                field("collectionSource").set(PlaybackController, null)
                field("lastSavedQueue").set(PlaybackController, null)
            }
            await { player.mediaItemCount == 0 }
            restoreQueue(controller, autoPlay = false)
            await { uids(player) == edited && player.currentMediaItem?.mediaId == selected.uid }

            val sourceUids = tracks.map(UiTrack::uid)
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 1, queueId, sourceUids = sourceUids, trackAt = tracks::get,
                )
            }
            await { uids(player) == edited + tracks.last().uid && player.currentMediaItem?.mediaId == selected.uid }
        }

    @Test fun repeatLocalTapInLargeQueuePreservesNextAndSkipsTrackConversion() =
        withCollectionPlayback { player, _, fileTrack ->
            val tracks = listOf(fileTrack("b")) + List(9_999) { index -> fileTrack("local-$index") }
            val selected = tracks.first()
            val sourceUids = tracks.map(UiTrack::uid)
            val queueId = LocalSongsContent().queueId
            main {
                PlaybackController.playFromCollection(
                    testContext, selected, 0, queueId, sourceUids = sourceUids, trackAt = tracks::get,
                )
            }
            await { player.mediaItemCount == 10_000 && player.currentMediaItem?.mediaId == selected.uid }
            val next = fileTrack("manual-next")
            main { PlaybackController.addToQueueNext(testContext, next) }
            await { player.mediaItemCount == 10_001 && player.getMediaItemAt(1).mediaId == next.uid }

            main {
                PlaybackController.playFromCollection(testContext, selected, 0, queueId, sourceUids = sourceUids) {
                    error("重复点播不应转换列表曲目")
                }
            }
            await { player.currentMediaItem?.mediaId == selected.uid && player.getMediaItemAt(1).mediaId == next.uid }
            main { assertEquals(10_001, player.mediaItemCount) }
        }

    @Test fun emptyControllerTimelinePublishesAnEmptyQueueOrder() = withPlayer(empty = true, listen = true) { _, controller ->
        main {
            assertEquals(0, controller.currentTimeline.windowCount)
            assertTrue(controller.playbackQueueOrder().isEmpty())
            PlaybackController.publish()
            assertTrue(PlaybackController.state.value.queue.isEmpty())
            assertTrue(PlaybackController.state.value.queueOrder.isEmpty())
        }
    }

    @Test fun presentationRefreshReusesQueueProjectionWithoutHidingARealMove() = withPlayer(empty = true, listen = true) { player, controller ->
        val ids = listOf("repeat", "b", "repeat", "d") + (4 until 256).map { "presentation-$it" }
        val movedIds = ids.toMutableList().apply { add(3, removeAt(2)) }
        val observer = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                PlaybackController.onPlaybackTimelineChanged(player, timeline)
            }
        }
        fun replaceTitle(title: String) {
            val currentIndex = player.currentMediaItemIndex
            val items = (currentIndex..currentIndex + 1).map { index ->
                val item = player.getMediaItemAt(index)
                val displayTitle = if (index == currentIndex) title else "相邻：$title"
                val metadata = item.mediaMetadata.buildUpon().setTitle(displayTitle).build()
                item.buildUpon().setMediaMetadata(metadata).build()
            }
            PlaybackController.replacePresentationMetadata(player, currentIndex, items)
        }
        fun refresh(title: String) {
            val previousSample = PlaybackController.state.value.positionSampleRealtimeMs
            await { SystemClock.elapsedRealtime() > previousSample }
            main { replaceTitle(title) }
            await {
                controller.currentMediaItem?.mediaMetadata?.title == title &&
                    controller.getMediaItemAt(controller.currentMediaItemIndex + 1).mediaMetadata.title == "相邻：$title" &&
                    PlaybackController.state.value.positionSampleRealtimeMs > previousSample
            }
        }

        main {
            player.addListener(observer)
            TrackRegistry.registerAll(ids.distinct().map(::track))
            // 时间线通过真实会话传输。保持空闲以避免准备音源时的独立时间线更新。
            val items = ids.map { id ->
                MediaItem.Builder().setMediaId(id).setUri("https://example.test/presentation.wav").build()
            }
            player.setMediaItems(items, /* startIndex= */ 1, /* startPositionMs= */ 12_000L)
        }
        try {
            await {
                controller.playbackState == Player.STATE_IDLE && controller.currentMediaItemIndex == 1 &&
                    PlaybackController.state.value.queue.map { it.uid } == ids
            }
            refresh("初始展示")
            val previous = PlaybackController.state.value
            val generation = main { PlaybackController.recoveryGeneration }
            repeat(3) { index ->
                refresh("歌词行 ${index + 1}")
                main {
                    val projected = PlaybackController.state.value
                    assertSame(previous.queue, projected.queue)
                    assertSame(previous.queueOrder, projected.queueOrder)
                    assertEquals(previous.current, projected.current)
                    assertEquals(generation, PlaybackController.recoveryGeneration)
                    assertEquals(12_000L, controller.currentPosition)
                }
            }
            main {
                player.moveMediaItem(2, 3)
                replaceTitle("移动同时更新展示")
            }
            await {
                controller.currentMediaItem?.mediaMetadata?.title == "移动同时更新展示" &&
                    PlaybackController.state.value.queue.map { it.uid } == movedIds
            }
            main {
                val projected = PlaybackController.state.value
                assertEquals(1, projected.currentIndex)
                assertEquals(projected.queue.indices.toList(), projected.queueOrder)
            }
            val afterMove = PlaybackController.state.value
            refresh("移动后的歌词")
            assertSame(afterMove.queueOrder, PlaybackController.state.value.queueOrder)
        } finally {
            main {
                player.removeListener(observer)
                PlaybackController.clearPresentationMetadata(player)
            }
        }
    }

    @Test fun queueOrderProjectsTheControllerTimelineAcrossPlayModesWithoutMovingPlayback() =
        withPlayer(listen = true) { player, controller ->
            val previousMode = main { MeloraSettings.musicPlayMode.value }
            try {
                installProjectionQueue(player, controller)
                main {
                    MeloraSettings.updateMusicPlayMode(PlayMode.List)
                    PlaybackController.applyMusicPlayMode()
                }
                await {
                    PlaybackController.state.value.mode == PlayMode.List &&
                        PlaybackController.state.value.queueOrder == listOf(0, 1, 2, 3)
                }
                main {
                    assertEquals(listOf("repeat", "b", "repeat", "d"), PlaybackController.state.value.queue.map { it.uid })
                    assertEquals(1, PlaybackController.state.value.currentIndex)
                }

                val expectedModes = listOf(
                    PlayMode.Single to listOf(0, 1, 2, 3),
                    PlayMode.Shuffle to listOf(2, 0, 3, 1),
                    PlayMode.List to listOf(0, 1, 2, 3),
                )
                expectedModes.forEach { (mode, order) ->
                    val before = main {
                        Triple(controller.currentMediaItem?.mediaId, controller.currentMediaItemIndex, controller.currentPosition)
                    }
                    main { PlaybackController.cycleMode() }
                    await {
                        PlaybackController.state.value.mode == mode && PlaybackController.state.value.queueOrder == order
                    }
                    main {
                        assertEquals(before.first, controller.currentMediaItem?.mediaId)
                        assertEquals(before.second, controller.currentMediaItemIndex)
                        assertTrue(
                            "切换到$mode 不应重置播放位置：${before.third} -> ${controller.currentPosition}",
                            kotlin.math.abs(before.third - controller.currentPosition) <= 250L,
                        )
                    }
                }
            } finally {
                main { MeloraSettings.updateMusicPlayMode(previousMode) }
            }
        }

    @Test fun lyricPrefetchFollowsNaturalSuccessorAcrossModesAndDuplicateOccurrences() =
        withPlayer(listen = true) { player, controller ->
            val prefetchedUid = field("lyricPrefetchUid")
            fun awaitTarget(index: Int, uid: String?) = await {
                controller.currentMediaItemIndex == index && prefetchedUid.get(PlaybackController) == uid
            }
            installProjectionQueue(player, controller)
            main { controller.seekToDefaultPosition(0) }
            awaitTarget(0, "b")
            main { controller.shuffleModeEnabled = true }
            awaitTarget(0, "d")
            main { controller.seekToDefaultPosition(2) }
            awaitTarget(2, null) // 随机后继是另一份同 UID 的当前曲，复用正在加载的歌词。
            main { controller.shuffleModeEnabled = false }
            awaitTarget(2, "d")
            main { controller.repeatMode = Player.REPEAT_MODE_ONE }
            awaitTarget(2, null)
            main {
                controller.seekToDefaultPosition(3)
                controller.repeatMode = Player.REPEAT_MODE_ALL
            }
            awaitTarget(3, "repeat")
        }

    @Test fun nextFollowsTheDisplayedRepeatedTracksShuffleSuccessorByRawIndex() =
        withPlayer(listen = true) { player, controller ->
            val previousMode = main { MeloraSettings.musicPlayMode.value }
            try {
                installProjectionQueue(player, controller)
                main {
                    MeloraSettings.updateMusicPlayMode(PlayMode.Shuffle)
                    PlaybackController.applyMusicPlayMode()
                }
                await { PlaybackController.state.value.queueOrder == listOf(2, 0, 3, 1) }

                val (rawIndex, expectedNextRawIndex) = main {
                    val order = PlaybackController.state.value.queueOrder
                    val displayIndex = 0
                    val selectedRawIndex = order[displayIndex]
                    val nextRawIndex = order[displayIndex + 1]
                    assertEquals(2, selectedRawIndex)
                    assertEquals(0, nextRawIndex)
                    assertEquals(
                        PlaybackController.state.value.queue[selectedRawIndex].uid,
                        PlaybackController.state.value.queue[nextRawIndex].uid,
                    )
                    selectedRawIndex to nextRawIndex
                }

                main { PlaybackController.jumpTo(rawIndex) }
                await {
                    player.currentMediaItemIndex == rawIndex &&
                        PlaybackController.state.value.currentIndex == rawIndex
                }
                main { PlaybackController.next() }
                await {
                    player.currentMediaItemIndex == expectedNextRawIndex &&
                        PlaybackController.state.value.currentIndex == expectedNextRawIndex
                }
                main {
                    assertEquals("repeat", controller.currentMediaItem?.mediaId)
                    assertEquals(0, controller.currentMediaItemIndex)
                    controller.pause()
                }
            } finally {
                main { MeloraSettings.updateMusicPlayMode(previousMode) }
            }
        }

    @Test fun largeShuffledControllerTimelinesProjectEveryIndexOnceUnderRepeatOne() {
        val audio = silentWav()
        val audioUri = Uri.fromFile(audio)
        try {
            withPlayer(empty = true, listen = true) { player, controller ->
                for (itemCount in listOf(589, 2_000)) {
                    val items = (0 until itemCount).map { index ->
                        MediaItem.Builder()
                            .setMediaId("large-projection-$itemCount-$index")
                            .setUri(audioUri)
                            .build()
                    }
                    main {
                        controller.repeatMode = Player.REPEAT_MODE_ONE
                        controller.shuffleModeEnabled = true
                        controller.setMediaItems(items)
                    }
                    await {
                        player.mediaItemCount == itemCount &&
                            controller.currentTimeline.windowCount == itemCount
                    }
                    main {
                        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(itemCount, 7L))
                    }
                    await {
                        player.mediaItemCount == itemCount &&
                            controller.currentTimeline.windowCount == itemCount &&
                            controller.repeatMode == Player.REPEAT_MODE_ONE &&
                            controller.shuffleModeEnabled &&
                            PlaybackController.state.value.queueOrder.size == itemCount &&
                            PlaybackController.state.value.queueOrder.firstOrNull() ==
                            controller.currentTimeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true)
                    }

                    val order = main { PlaybackController.state.value.queueOrder }
                    assertEquals("$itemCount 个时间线窗口应完整投影", (0 until itemCount).toList(), order.sorted())
                    main { assertEquals(Player.STATE_IDLE, player.playbackState) }
                }
            }
        } finally {
            audio.delete()
        }
    }

    @Test fun removingTheDisplayedShuffledDuplicateUsesItsOriginalMediaItemIndex() =
        withPlayer(listen = true) { player, controller ->
            val previousMode = main { MeloraSettings.musicPlayMode.value }
            try {
                installProjectionQueue(player, controller)
                main {
                    MeloraSettings.updateMusicPlayMode(PlayMode.Shuffle)
                    PlaybackController.applyMusicPlayMode()
                }
                await { PlaybackController.state.value.queueOrder == listOf(2, 0, 3, 1) }

                // 展示列表第一项是原始索引 2；它与原始索引 0 是同一曲目，必须只删除索引 2。
                val originalMediaItemIndex = main { PlaybackController.state.value.queueOrder.first() }
                main { PlaybackController.removeFromQueue(originalMediaItemIndex) }
                await { uids(player) == listOf("repeat", "b", "d") }
                await {
                    PlaybackController.state.value.queue.map { it.uid } == listOf("repeat", "b", "d") &&
                        PlaybackController.state.value.currentIndex == 1
                }
                main {
                    assertEquals("b", controller.currentMediaItem?.mediaId)
                    assertEquals(1, controller.currentMediaItemIndex)
                    assertEquals(listOf("repeat", "b", "d"), uids(player))
                }
            } finally {
                main { MeloraSettings.updateMusicPlayMode(previousMode) }
            }
        }

    @Test fun batchAppendPreservesPausedPositionAndDeduplicatesInPlaylistOrder() = withPlayer { player, _ ->
        main { PlaybackController.addToQueue(testContext, listOf(track("b"), track("c"), track("c"), track("d"))) }
        await { player.mediaItemCount == 4 }
        main {
            assertEquals(listOf("a", "b", "c", "d"), uids(player))
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue("追加后位置=${player.currentPosition}", player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
            assertEquals("已加入播放队列 2 首", PlaybackController.state.value.message)
            PlaybackController.addToQueue(testContext, listOf(track("b"), track("c")))
            assertEquals("歌曲已在播放队列中", PlaybackController.state.value.message)
        }
        val saved = JSONArray(prefs.getString("queue", "[]"))
        assertEquals(listOf("a", "b", "c", "d"), (0 until saved.length()).map { saved.getJSONObject(it).getString("uid") })
    }

    @Test fun appendDoesNotPauseOrSeekPlayingTrack() = withPlayer { player, controller ->
        main { controller.play() }
        await { player.isPlaying }
        val before = main { player.currentPosition }
        main { PlaybackController.addToQueue(testContext, listOf(track("c"), track("d"))) }
        await { player.mediaItemCount == 4 }
        main {
            assertTrue(player.isPlaying)
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in before..(before + 3_000))
        }
    }

    @Test fun nextRequestInsertsOnlyOnceAndKeepsPlayingPosition() = withPlayer { player, controller ->
        main { controller.play() }
        await { player.isPlaying }
        val before = main { player.currentPosition }
        main { repeat(3) { PlaybackController.addToQueueNext(testContext, track("c")) } }
        await { uids(player) == listOf("a", "c", "b") }
        main {
            assertTrue(player.isPlaying)
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in before..(before + 3_000))
            PlaybackController.addToQueueNext(testContext, track("a"))
        }
        await { PlaybackController.state.value.message == "歌曲已在当前播放位置" }
        main { assertEquals(listOf("a", "c", "b"), uids(controller)) }
        val saved = JSONArray(prefs.getString("queue", "[]"))
        assertEquals(listOf("a", "c", "b"), (0 until saved.length()).map { saved.getJSONObject(it).getString("uid") })
    }

    @Test fun nextRequestMovesEarlierAndLaterTracksWithoutSeekingOrDuplicating() = withPlayer { player, controller ->
        val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
        main {
            TrackRegistry.register(track("c"))
            controller.addMediaItem(MediaItem.Builder().setMediaId("c").setUri(audioUri).build())
            controller.seekTo(1, 12_000L)
        }
        await { player.currentMediaItem?.mediaId == "b" && player.playbackState == Player.STATE_READY }
        main { PlaybackController.addToQueueNext(testContext, track("a")) }
        await { uids(player) == listOf("b", "a", "c") }
        main {
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertEquals(0, player.currentMediaItemIndex)
            assertTrue(player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
            PlaybackController.addToQueueNext(testContext, track("c"))
            PlaybackController.addToQueueNext(testContext, track("c"))
        }
        await { uids(player) == listOf("b", "c", "a") }
        main {
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
        }
        assertEquals(0, prefs.getInt("index", -1))
    }

    @Test fun nextRequestRestoresSavedQueueBeforeMovingWithoutAutoplay() = withPlayer(empty = true, listen = true) { player, _ ->
        writeQueueSnapshot(listOf(track("saved-a"), track("saved-b")), index = 1, positionMs = 12_000L)
        main { PlaybackController.addToQueueNext(testContext, track("saved-a")) }
        await { uids(player) == listOf("saved-b", "saved-a") }
        main {
            assertEquals("saved-b", player.currentMediaItem?.mediaId)
            assertEquals(0, player.currentMediaItemIndex)
            assertFalse(player.playWhenReady)
            assertEquals(Player.STATE_IDLE, player.playbackState)
        }
    }

    @Test fun nextRequestFollowsColdRestoreAndAppendInOneMainThreadTurn() = withPlayer(empty = true, listen = true) { player, controller ->
        writeQueueSnapshot(listOf(track("a"), track("b")), index = 0, positionMs = 12_000L)
        main {
            PlaybackController.addToQueue(testContext, listOf(track("c")))
            PlaybackController.addToQueueNext(testContext, track("c"))
        }
        val expected = listOf("a", "c", "b")
        await { uids(player) == expected && uids(controller) == expected && PlaybackController.state.value.message == "已设为下一首播放" }
        main {
            assertFalse(player.playWhenReady)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            PlaybackController.addToQueueNext(testContext, track("d"))
            PlaybackController.clearQueue()
        }
        await { player.mediaItemCount == 0 && controller.mediaItemCount == 0 }
        instrumentation.waitForIdleSync()
        main {
            assertEquals(0, player.mediaItemCount)
            assertFalse(prefs.contains("queue"))
        }
    }

    @Test fun nextRequestInEmptyQueueDoesNotAutoplayOrReportSuccessWhenDisconnected() = withPlayer(empty = true) { player, _ ->
        main {
            repeat(2) { PlaybackController.addToQueueNext(testContext, track("new")) }
        }
        await { player.mediaItemCount == 1 }
        main {
            assertEquals(listOf("new"), uids(player))
            assertFalse(player.playWhenReady)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            field("controller").set(PlaybackController, null)
            PlaybackController.addToQueueNext(testContext, track("not-added"))
            assertEquals("播放服务尚未就绪，请稍后重试", PlaybackController.state.value.message)
        }
    }

    @Test fun nextRequestUnderShuffleChangesTheActualSuccessorNotOnlyTheRawList() = withPlayer(listen = true) { player, controller ->
        val previousMode = main { MeloraSettings.musicPlayMode.value }
        try {
            val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
            main {
                val ids = listOf("a", "b", "c", "d")
                TrackRegistry.registerAll(ids.map(::track))
                controller.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).setUri(audioUri).build() }, 0, 12_000L)
                MeloraSettings.updateMusicPlayMode(PlayMode.Shuffle)
                PlaybackController.applyMusicPlayMode()
            }
            await { player.mediaItemCount == 4 && controller.mediaItemCount == 4 && controller.shuffleModeEnabled }
            main { player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(0, 2, 1, 3), 7L)) }
            await { controller.mediaItemCount == 4 && controller.shuffleModeEnabled && controller.nextMediaItemIndex == 2 }
            main {
                PlaybackController.consumeMessage()
                PlaybackController.addToQueueNext(testContext, track("b"))
            }
            await { PlaybackController.state.value.message == "已设为下一首播放" && controller.nextMediaItemIndex == 1 }
            main {
                assertEquals(1, prefs.getInt(PlaybackController.KEY_QUEUE_NEXT, -1))
                assertTrue("不能靠关闭随机模式绕过下一首语义", controller.shuffleModeEnabled)
                assertEquals("a", controller.currentMediaItem?.mediaId)
                assertTrue(controller.currentPosition in 11_800L..12_200L)
                assertFalse(controller.playWhenReady)
                PlaybackController.next()
            }
            await { player.currentMediaItem?.mediaId != "a" && player.isPlaying }
            main { assertEquals("指定B后，真实下一次播放应为B", "b", player.currentMediaItem?.mediaId) }
        } finally { main { MeloraSettings.updateMusicPlayMode(previousMode) } }
    }

    @Test fun roamingAppendPlacesNewItemsAtTheRealShuffleTailAndKeepsPinnedNext() = withPlayer { player, controller ->
        val uri = main { player.currentMediaItem!!.localConfiguration!!.uri }
        val ids = List(84) { "roam-shuffle-$it" }
        val items = ids.map { MediaItem.Builder().setMediaId(it).setUri(uri).build() }
        fun order(target: Player) = target.playbackQueueOrder().map { target.getMediaItemAt(it).mediaId }

        fun appendAndCheck(from: Int, until: Int, pinned: String?) {
            val before = main { order(player) }
            var firstPublished: List<String>? = null
            val observer = object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (timeline.windowCount == until && firstPublished == null) firstPublished = order(player)
                }
            }
            main {
                player.addListener(observer)
                PlaybackController.appendRoamingMediaItems(controller, items.subList(from, until))
            }
            try {
                await { player.mediaItemCount == until && controller.mediaItemCount == until && order(controller) == order(player) }
                main {
                    val applied = order(player)
                    assertEquals(applied, firstPublished)
                    assertEquals(before, applied.take(from))
                    assertEquals(ids.subList(from, until).toSet(), applied.drop(from).toSet())
                    assertEquals(ids[56], player.currentMediaItem?.mediaId)
                    assertTrue(player.currentPosition in 11_800L..12_200L)
                    assertFalse(player.playWhenReady)
                    assertTrue(player.shuffleModeEnabled)
                    if (pinned != null) assertEquals(pinned, player.getMediaItemAt(player.nextMediaItemIndex).mediaId)
                }
            } finally {
                main { player.removeListener(observer) }
            }
        }

        try {
            main {
                TrackRegistry.registerAll(ids.map(::track))
                field("currentQueueId").set(PlaybackController, Recommender.ROAM_QUEUE_ID)
                controller.setMediaItems(items.take(60), 56, 12_000L)
                controller.shuffleModeEnabled = true
            }
            await { player.mediaItemCount == 60 && controller.shuffleModeEnabled }
            main { player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(IntArray(60) { it }, 0L)) }
            await { order(controller) == ids.take(60) }

            appendAndCheck(from = 60, until = 72, pinned = null)
            main { PlaybackController.addToQueueNext(testContext, track(ids[59])) }
            await { controller.getMediaItemAt(controller.nextMediaItemIndex).mediaId == ids[59] }
            appendAndCheck(from = 72, until = 84, pinned = ids[59])
        } finally {
            main { TrackRegistry.forget(ids) }
        }
    }

    @Test fun removedManualRoamingTracksStayExcludedAfterColdRestore() = withPlayer(empty = true) { player, controller ->
        val base = listOf(track("roam-a"), track("roam-b"))
        val baseUids = base.map(UiTrack::audioUid)
        val candidates = listOf("manual-tail", "manual-next", "fresh", "after-restore").map { id ->
            OnlineSong(JSONObject().put("source", "kw").put("songmid", "queue-fixture-$id").put("name", id))
        }
        val (tail, next, fresh, afterRestore) = candidates
        val applyBatch = PlaybackController.javaClass.getDeclaredMethod(
            "appendRoamingSongs", Player::class.java, List::class.java,
        ).apply { isAccessible = true }
        fun awaitQueue(expected: List<String>) {
            await { uids(player) == expected && uids(controller) == expected }
        }
        fun appendBatch(candidate: OnlineSong) {
            main { applyBatch.invoke(PlaybackController, controller, listOf(tail, next, candidate)) }
        }

        try {
            writeQueueSnapshot(base, index = 0, positionMs = null)
            prefs.edit().putString("queueId", Recommender.ROAM_QUEUE_ID).commit()
            assertEquals(QueueRestoreResult.Restored, restoreQueue(controller, autoPlay = false))
            awaitQueue(baseUids)
            main { PlaybackController.addToQueue(testContext, listOf(UiTrack.fromOnline(tail))) }
            awaitQueue(baseUids + tail.audioUid)
            main { PlaybackController.addToQueueNext(testContext, UiTrack.fromOnline(next)) }
            awaitQueue(listOf(baseUids[0], next.audioUid, baseUids[1], tail.audioUid))

            main { PlaybackController.removeFromQueue(3) }
            awaitQueue(listOf(baseUids[0], next.audioUid, baseUids[1]))
            main { PlaybackController.removeFromQueue(1) }
            awaitQueue(baseUids)
            val removed = JSONArray(prefs.getString("removedSourceUids", "[]"))
            assertEquals(listOf(tail.audioUid, next.audioUid), List(removed.length()) { removed.getString(it) })

            appendBatch(fresh)
            val extended = baseUids + fresh.audioUid
            awaitQueue(extended)
            main {
                PlaybackController.saveQueue(force = true)
                controller.clearMediaItems()
                field("currentQueueId").set(PlaybackController, null)
                field("collectionSource").set(PlaybackController, null)
                field("lastSavedQueue").set(PlaybackController, null)
            }
            awaitQueue(emptyList())
            assertEquals(QueueRestoreResult.Restored, restoreQueue(controller, autoPlay = false))
            awaitQueue(extended)
            appendBatch(afterRestore)
            val restored = extended + afterRestore.audioUid
            awaitQueue(restored)

            main { PlaybackController.addToQueue(testContext, listOf(UiTrack.fromOnline(tail))) }
            awaitQueue(restored + tail.audioUid)
            main {
                assertFalse(player.playWhenReady)
                PlaybackController.clearQueue()
                assertNull(field("collectionSource").get(PlaybackController))
            }
            awaitQueue(emptyList())
            assertFalse(prefs.contains("removedSourceUids"))
        } finally {
            main { TrackRegistry.forget(baseUids + candidates.map(OnlineSong::audioUid)) }
        }
    }

    @Test fun removingAManualTrackDoesNotChangeTheOrdinaryCollectionSource() = withPlayer(empty = true) { player, controller ->
        val base = listOf(track("ordinary-a"), track("ordinary-b"))
        val baseUids = base.map(UiTrack::audioUid)
        val manual = track("ordinary-manual")
        try {
            writeQueueSnapshot(base, index = 0, positionMs = null)
            prefs.edit().putString("queueId", "user_playlist.ordinary").commit()
            assertEquals(QueueRestoreResult.Restored, restoreQueue(controller, autoPlay = false))
            await { uids(player) == baseUids && uids(controller) == baseUids }
            main { PlaybackController.addToQueue(testContext, listOf(manual)) }
            val added = baseUids + manual.audioUid
            await { uids(player) == added && uids(controller) == added }
            main { PlaybackController.removeFromQueue(base.size) }
            await { uids(player) == baseUids && uids(controller) == baseUids }
            assertFalse(prefs.contains("removedSourceUids"))
        } finally {
            main { TrackRegistry.forget(baseUids + manual.audioUid) }
        }
    }

    @Test fun coldShuffleRestoresOnlyTheRequestedNextSlotAndConsumesItOnce() = withPlayer(empty = true, listen = true) { player, controller ->
        val file = silentWav()
        val tracks = listOf("a", "d", "b", "c").map { track(Uri.fromFile(file).buildUpon().fragment(it).build().toString()) }
        writeQueueSnapshot(tracks, index = 0, positionMs = 12_000L)
        prefs.edit().putInt(PlaybackController.KEY_QUEUE_NEXT, 1).commit()
        val observer = object : Player.Listener {
            var seeded = false
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!seeded && timeline.windowCount == tracks.size) {
                    seeded = true
                    // 固定一个不命中目标的初始顺序，避免随机碰巧选中指定后继。
                    player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(0, 2, 1, 3), 7L))
                    assertEquals(2, player.currentTimeline.getNextWindowIndex(0, Player.REPEAT_MODE_OFF, true))
                }
                PlaybackController.onPlaybackTimelineChanged(player, timeline)
            }
        }
        try {
            main { player.addListener(observer) }
            assertEquals(QueueRestoreResult.Restored, restoreQueue(controller, autoPlay = false))
            await { observer.seeded && player.mediaItemCount == 4 }
            main {
                assertFalse(player.playWhenReady)
                controller.shuffleModeEnabled = true
                controller.prepare()
            }
            await { controller.playbackState == Player.STATE_READY && player.shuffleModeEnabled }
            main {
                assertEquals(tracks[0].uid, player.currentMediaItem?.mediaId)
                assertEquals(1, player.nextMediaItemIndex)
                assertEquals(1, prefs.getInt(PlaybackController.KEY_QUEUE_NEXT, -1))
                PlaybackController.seekTo(59_600L, play = true)
            }
            await { player.currentMediaItemIndex != 0 && player.isPlaying && !prefs.contains(PlaybackController.KEY_QUEUE_NEXT) }
            main { assertEquals(tracks[1].uid, player.currentMediaItem?.mediaId) }
        } finally {
            main {
                player.removeListener(observer)
                PlaybackController.clearPresentationMetadata(player)
                PlaybackController.clearQueue()
                TrackRegistry.forget(tracks.map(UiTrack::audioUid))
            }
            file.delete()
        }
    }

    @Test fun shuffleNextMovesEarlierTrackAndPreservesOthersThroughAutomaticTransition() = withPlayer { player, controller ->
        setShuffleFixture(player, controller, current = 2, order = intArrayOf(0, 3, 1, 2))
        main { repeat(3) { PlaybackController.addToQueueNext(testContext, track("a")) } }
        await { uids(player) == listOf("b", "c", "a", "d") && controller.nextMediaItemIndex == 2 }
        main {
            assertEquals("c", player.currentMediaItem?.mediaId)
            assertEquals(listOf("d", "b", "c", "a"), player.playbackQueueOrder().map { player.getMediaItemAt(it).mediaId })
            assertTrue(player.shuffleModeEnabled)
            assertTrue(player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
            // 不是只验证列表/手动跳转：接近静音文件末尾，让真实引擎自然播完。
            PlaybackController.seekTo(59_600L, play = true)
        }
        await { player.currentMediaItem?.mediaId != "c" && player.isPlaying }
        main { assertEquals("a", player.currentMediaItem?.mediaId) }
    }

    @Test fun shuffleNextInsertsOnceAndSerialRequestsKeepTheLastChoiceNext() = withPlayer { player, controller ->
        setShuffleFixture(player, controller, current = 0, order = intArrayOf(2, 0, 3, 1))
        main { repeat(3) { PlaybackController.addToQueueNext(testContext, track("new-shuffle")) } }
        await { player.mediaItemCount == 5 && controller.nextMediaItemIndex == 1 }
        main {
            assertEquals(listOf("c", "a", "new-shuffle", "d", "b"), player.playbackQueueOrder().map { player.getMediaItemAt(it).mediaId })
            PlaybackController.addToQueueNext(testContext, track("d"))
            PlaybackController.addToQueueNext(testContext, track("b"))
        }
        await { uids(player) == listOf("a", "b", "d", "new-shuffle", "c") && controller.nextMediaItemIndex == 1 }
        main {
            assertEquals(listOf("c", "a", "b", "d", "new-shuffle"), player.playbackQueueOrder().map { player.getMediaItemAt(it).mediaId })
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
            assertTrue(player.shuffleModeEnabled)
        }
    }

    @Test fun leavingBookQueueAppliesSavedShuffleBeforeChoosingNext() = withPlayer(listen = true) { player, controller ->
        setShuffleFixture(player, controller, current = 0, order = intArrayOf(0, 2, 1, 3))
        val book = main { field("bookQueue").get(PlaybackController) as BookPlaybackQueue }
        main { book.start(BookAlbumRef("kw", "queue-next-fixture")) }
        await { !player.shuffleModeEnabled && !controller.shuffleModeEnabled }
        // d不在原始下一首位置，退出听书后必须按恢复的音乐随机模式设置真正后继。
        main { PlaybackController.addToQueueNext(testContext, track("d")) }
        await { player.shuffleModeEnabled && controller.shuffleModeEnabled && controller.nextMediaItemIndex == 1 }
        main {
            assertNull(book.album)
            assertEquals("d", player.getMediaItemAt(player.nextMediaItemIndex).mediaId)
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in 11_800L..12_200L)
            assertFalse(player.playWhenReady)
        }
    }

    @Test fun nextCommandRejectsUnknownTrackWithoutEditingQueue() = withPlayer { player, controller ->
        val future = main {
            controller.sendCustomCommand(PlaybackSessionCallback.QueueNext, Bundle().apply {
                putString(PlaybackSessionCallback.TRACK_UID, "unknown-${System.nanoTime()}")
            })
        }
        assertEquals(SessionError.ERROR_BAD_VALUE, future.get(5, TimeUnit.SECONDS).resultCode)
        main {
            assertEquals(listOf("a", "b"), uids(player))
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertTrue(player.currentPosition in 11_800L..12_200L)
        }
    }

    private fun setShuffleFixture(player: ExoPlayer, controller: MediaController, current: Int, order: IntArray) {
        val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
        main {
            val ids = listOf("a", "b", "c", "d")
            TrackRegistry.registerAll(ids.map(::track))
            controller.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).setUri(audioUri).build() }, current, 12_000L)
            controller.shuffleModeEnabled = true
            controller.repeatMode = Player.REPEAT_MODE_ALL
        }
        await { player.mediaItemCount == 4 && player.currentMediaItemIndex == current && player.shuffleModeEnabled }
        main { player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 7L)) }
        await { controller.playbackQueueOrder() == order.toList() && controller.currentMediaItemIndex == current }
    }

    @Test fun emptyQueueAppendNeverStartsPlaybackAndKeepsDifferentIdentities() = withPlayer(empty = true) { player, _ ->
        main { PlaybackController.addToQueue(testContext, listOf(track("quality128"), track("qualityHR"), track("quality128"))) }
        await { player.mediaItemCount == 2 }
        main {
            assertEquals(listOf("quality128", "qualityHR"), uids(player))
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertFalse(player.playWhenReady)
        }
    }

    @Test fun appendRestoresSavedQueueBeforeAddingWithoutAutoplay() = withPlayer(empty = true, listen = true) { player, _ ->
        val saved = JSONArray().put(JSONObject().put("uid", "saved-a")).put(JSONObject().put("uid", "saved-b"))
        prefs.edit().putString("queue", saved.toString()).putInt("index", 1).commit()
        main { PlaybackController.addToQueue(testContext, listOf(track("c"))) }
        await { player.mediaItemCount == 3 }
        main {
            assertEquals(listOf("saved-a", "saved-b", "c"), uids(player))
            assertEquals(1, player.currentMediaItemIndex)
            assertFalse(player.playWhenReady)
        }
    }

    @Test fun emptyInputAndDisconnectedServiceDoNotReportSuccess() = withPlayer { player, _ ->
        main {
            PlaybackController.addToQueue(testContext, emptyList())
            assertEquals("没有可加入的歌曲", PlaybackController.state.value.message)
            field("controller").set(PlaybackController, null)
            PlaybackController.addToQueue(testContext, listOf(track("c")))
            assertEquals("播放服务尚未就绪，请稍后重试", PlaybackController.state.value.message)
            assertEquals(listOf("a", "b"), uids(player))
        }
    }

    @Test fun clearQueueRemovesSavedQueueAndCannotRestoreItBeforeNextAppend() = withPlayer(listen = true) { player, controller ->
        main {
            PlaybackController.addToQueue(testContext, listOf(track("c")))
            assertTrue(prefs.contains("queue"))
            PlaybackController.clearQueue()
            assertNull(PlaybackController.state.value.current)
            assertTrue(PlaybackController.state.value.queue.isEmpty())
            assertFalse(prefs.contains("queue"))
        }
        await { player.mediaItemCount == 0 && controller.mediaItemCount == 0 }
        restoreQueue(controller, autoPlay = false)
        await { controller.mediaItemCount == 0 }
        assertFalse("显式清空后，冷恢复不得复活旧队列", prefs.contains("queue"))
        main { PlaybackController.addToQueue(testContext, listOf(track("new"))) }
        await { player.mediaItemCount == 1 }
        main { assertEquals(listOf("new"), uids(player)) }
    }

    @Test fun guardedClearUsesQueueRevisionAndIgnoresPlaybackPosition() =
        withPlayer(listen = true) { player, controller ->
            val previousRevision = main {
                field("currentQueueId").set(PlaybackController, "user_playlist.A")
                PlaybackController.publish()
                PlaybackController.state.value.queueRevision
            }
            main {
                // 模拟同一歌单在确认抽屉退场期间重新装入。
                val currentQueue = (0 until controller.mediaItemCount).map(controller::getMediaItemAt)
                controller.setMediaItems(currentQueue, 1, 3000L)
            }
            await { player.currentMediaItemIndex == 1 && PlaybackController.state.value.queueRevision != previousRevision }
            main {
                PlaybackController.clearQueueIfCurrent("user_playlist.A", previousRevision)
                assertEquals(listOf("a", "b"), uids(player))
                val activeRevision = PlaybackController.state.value.queueRevision
                controller.seekTo(4100L)
                PlaybackController.publish()
                assertEquals(activeRevision, PlaybackController.state.value.queueRevision)
                PlaybackController.clearQueueIfCurrent("user_playlist.A", activeRevision)
                assertTrue(PlaybackController.state.value.queue.isEmpty())
            }
            await { player.mediaItemCount == 0 }
        }

    @Test fun removingEveryPlaylistItemThenAppendingDoesNotReusePlaylistIdentity() =
        withPlayer(listen = true) { player, controller ->
            main {
                field("currentQueueId").set(PlaybackController, "user_playlist.A")
                PlaybackController.addToQueue(testContext, listOf(track("c")))
                assertEquals("user_playlist.A", PlaybackController.state.value.queueId)
                assertEquals("user_playlist.A", prefs.getString("queueId", null))
            }
            await { player.mediaItemCount == 3 && controller.mediaItemCount == 3 }

            for (remaining in 2 downTo 0) {
                main { PlaybackController.removeFromQueue(remaining) }
                await {
                    player.mediaItemCount == remaining && controller.mediaItemCount == remaining &&
                        PlaybackController.state.value.queue.size == remaining
                }
            }
            main {
                assertNull(PlaybackController.state.value.queueId)
                assertFalse(prefs.contains("queue"))
                assertFalse(prefs.contains("queueId"))
                PlaybackController.addToQueue(testContext, listOf(track("B")))
            }
            await {
                uids(player) == listOf("B") && uids(controller) == listOf("B") &&
                    PlaybackController.state.value.queue.map { it.uid } == listOf("B")
            }
            main {
                assertNull("逐首移空后追加B不能恢复歌单A的内存身份", PlaybackController.state.value.queueId)
                assertNull("新队列的持久化身份不能仍为歌单A", prefs.getString("queueId", null))
                val saved = JSONArray(prefs.getString("queue", "[]"))
                assertEquals(1, saved.length())
                assertEquals("B", saved.getJSONObject(0).getString("uid"))
            }
        }

    @Test fun externalPlaylistTimelineClearThenAppendingDoesNotReusePlaylistIdentity() =
        withPlayer(listen = true) { player, controller ->
            main {
                field("currentQueueId").set(PlaybackController, "user_playlist.A")
                PlaybackController.addToQueue(testContext, listOf(track("c")))
                assertEquals("user_playlist.A", PlaybackController.state.value.queueId)
                assertEquals("user_playlist.A", prefs.getString("queueId", null))
            }
            await { player.mediaItemCount == 3 && controller.mediaItemCount == 3 }

            main { player.clearMediaItems() }
            await {
                player.mediaItemCount == 0 && controller.mediaItemCount == 0 &&
                    PlaybackController.state.value.queue.isEmpty() && !prefs.contains("queue")
            }
            main {
                assertNull(PlaybackController.state.value.queueId)
                assertFalse(prefs.contains("queueId"))
                PlaybackController.addToQueue(testContext, listOf(track("B")))
            }
            await {
                uids(player) == listOf("B") && uids(controller) == listOf("B") &&
                    PlaybackController.state.value.queue.map { it.uid } == listOf("B")
            }
            main {
                assertNull("外部清空后追加B不能恢复歌单A的内存身份", PlaybackController.state.value.queueId)
                assertNull("新队列的持久化身份不能仍为歌单A", prefs.getString("queueId", null))
                val saved = JSONArray(prefs.getString("queue", "[]"))
                assertEquals(1, saved.length())
                assertEquals("B", saved.getJSONObject(0).getString("uid"))
            }
        }

    @Test fun endedBookToggleContinuesListeningInsteadOfPausingTheFinishedChapter() = withPlayer { player, controller ->
        val albumId = "toggle-ended-${System.nanoTime()}"
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "b")
            .put("name", "末章").put("albumId", albumId).put("isBookChapter", true)
            .put("bookPage", 1).put("bookPageEnd", false).put("bookHasMore", false))
        val previousTrack = TrackRegistry.get("b")
        @Suppress("UNCHECKED_CAST")
        val state = field("_state").get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val requests = AtomicInteger()
        val response = JSONObject().put("code", 200).put("data", JSONObject()
            .put("albumid", albumId).put("album", "测试书").put("total", 1)
            .put("musicList", JSONArray().put(JSONObject().put("rid", "b").put("name", "末章").put("duration", 60))))
        // 续听会重新校验目录；在HTTP传输处提供受控响应，仍走真正的API解析，绝不访问外网。
        val clientField = KwBookApi.javaClass.getDeclaredField("client\$delegate").apply { isAccessible = true }
        val clientDelegate = clientField.get(KwBookApi) as Lazy<*>
        val previousClient = clientDelegate.value
        val clientValue = clientDelegate.javaClass.getDeclaredField("_value").apply { isAccessible = true }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("wapi.kuwo.cn", chain.request().url.host)
            assertEquals(albumId, chain.request().url.queryParameter("albumId"))
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        clientValue.set(clientDelegate, client)
        try {
            main {
                TrackRegistry.register(track("b").copy(raw = song.raw))
                field("bookQueue").set(PlaybackController, null)
                field("currentQueueId").set(PlaybackController, BookAlbumRef("kw", albumId).queueId)
                state.value = state.value.copy(notice = null, pendingQueueId = null)
                controller.repeatMode = Player.REPEAT_MODE_OFF
                controller.seekTo(1, 59_900L)
                controller.play()
            }
            await { player.playbackState == Player.STATE_ENDED && controller.playbackState == Player.STATE_ENDED }
            main {
                assertTrue("自然结束仍保留播放意图，不能据此执行pause", controller.playWhenReady)
                PlaybackController.toggle()
                assertTrue("继续收听不能变成暂停", controller.playWhenReady)
            }
            await { state.value.message == "这本书已听完" && state.value.pendingQueueId == null }
            main {
                assertEquals("结束提示不应重播末章", Player.STATE_ENDED, player.playbackState)
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals("必须实际进入续听目录校验", 1, requests.get())
                assertNull(field("queueLoadJob").get(PlaybackController))
            }
        } finally {
            main { previousTrack?.let(TrackRegistry::register) }
            clientValue.set(clientDelegate, previousClient)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    @Test fun sliderAndLyricSeeksTargetTheSelectedDuplicateBeforePreparationCompletes() =
        withPlayer { player, controller ->
            val item = main { player.getMediaItemAt(0).also { controller.clearMediaItems() } }
            await { player.mediaItemCount == 0 && controller.mediaItemCount == 0 }
            main {
                controller.setMediaItems(listOf(item, item), 1, 12_000L)
                controller.prepare()
                assertFalse(controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                PlaybackController.seekTo(21_000L)
                assertEquals(21_000L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
                PlaybackController.seekTo(34_000L, play = true)
            }
            await(onTimeout = { describePlayback(player) }) {
                player.currentMediaItemIndex == 1 && player.isPlaying && player.currentPosition in 34_000L..36_000L
            }
        }

    @Test fun seekAndPlayPreparesAnIdleItemWithPlayIntent() = withPlayer { player, controller ->
        main { controller.play() }
        await { player.isPlaying && controller.playWhenReady }
        main { player.stop() }
        await { player.playbackState == Player.STATE_IDLE && controller.playbackState == Player.STATE_IDLE }
        main {
            assertTrue("停止准备后仍保留播放意图", player.playWhenReady && controller.playWhenReady)
            PlaybackController.seekTo(21_000L)
        }
        await { player.currentPosition == 21_000L && controller.currentPosition == 21_000L }
        main {
            assertEquals("普通定位仍留在 IDLE", Player.STATE_IDLE, player.playbackState)
            PlaybackController.seekTo(34_000L, play = true)
        }
        await(onTimeout = { "跳播没有重新准备并播放：${describePlayback(player)}" }) {
            player.isPlaying && controller.isPlaying && player.currentPosition in 34_000L..36_000L
        }
    }

    @Test fun serviceExitPersistsQueueIndexAndPositionWithoutUiControllerAndIsIdempotent() =
        withPlayer(listen = true) { player, controller ->
            main { PlaybackController.addToQueue(testContext, listOf(track("c"))) }
            await { player.mediaItemCount == 3 }
            main { PlaybackController.jumpTo(1) }
            await { player.currentMediaItemIndex == 1 && player.playbackState == Player.STATE_READY }
            main {
                controller.pause()
                controller.seekTo(23_000L)
            }
            await { !player.playWhenReady && player.currentPosition in 22_800L..23_200L }
            val beforeExitPosition = main { player.currentPosition }

            main {
                // 通知退出必须以服务端 Player 为来源；模拟 UI controller 已先断开的竞态。
                field("controller").set(PlaybackController, null)
                field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                PlaybackController.exitPlayback(player)
                assertNull(field("controller").get(PlaybackController))
                assertNull(field("controllerFuture").get(PlaybackController))
                assertNull(PlaybackController.state.value.current)
                assertFalse(PlaybackController.state.value.playing)
            }
            await { !controller.isConnected }
            val saved = JSONArray(prefs.getString("queue", "[]"))
            assertEquals(listOf("a", "b", "c"), (0 until saved.length()).map { saved.getJSONObject(it).getString("uid") })
            assertEquals(1, prefs.getInt("index", -1))
            assertTrue("退出前=$beforeExitPosition，持久化=${readSavedPosition()}",
                kotlin.math.abs(readSavedPosition() - beforeExitPosition) <= 1_000L)
            main {
                assertEquals(3, player.mediaItemCount)
                assertFalse(player.playWhenReady)
            }

            // 已解绑后的重复退出无 Player，必须幂等且不能把已保存断点覆盖为 0。
            val savedPosition = readSavedPosition()
            main { PlaybackController.exitPlayback() }
            assertEquals(saved.toString(), JSONArray(prefs.getString("queue", "[]")).toString())
            assertEquals(1, prefs.getInt("index", -1))
            assertEquals(savedPosition, readSavedPosition())
        }

    @Test fun serviceExitSnapshotRestoresForNextControllerConnection() =
        withPlayer(listen = true) { player, controller ->
            main { PlaybackController.addToQueue(testContext, listOf(track("c"))) }
            await { player.mediaItemCount == 3 }
            main { PlaybackController.jumpTo(1) }
            await { player.currentMediaItemIndex == 1 && player.playbackState == Player.STATE_READY }
            main {
                controller.pause()
                controller.seekTo(31_000L)
            }
            await { !player.playWhenReady && player.currentPosition in 30_800L..31_200L }
            val beforeExitPosition = main { player.currentPosition }
            main {
                field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                PlaybackController.exitPlayback(player)
            }
            await { !controller.isConnected }
            assertTrue(kotlin.math.abs(readSavedPosition() - beforeExitPosition) <= 1_000L)

            // 冷重建一个新的本地 MediaSession/Controller；只恢复队列快照，不触发网络解析。
            withFreshController { _, restored ->
                restoreQueue(restored, autoPlay = false)
                await { restored.mediaItemCount == 3 && restored.currentMediaItemIndex == 1 }
                main {
                    assertEquals(listOf("a", "b", "c"), uids(restored))
                    assertEquals("b", restored.currentMediaItem?.mediaId)
                    assertTrue(kotlin.math.abs(restored.currentPosition - beforeExitPosition) <= 1_000L)
                    assertFalse(restored.playWhenReady)
                    assertEquals(Player.STATE_IDLE, restored.playbackState)
                }
            }
        }

    @Test fun periodicQueueCheckpointSurvivesColdRestoreWithoutExitSaving() = withPlayer { player, _ ->
        val rememberProgress = main {
            MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true }
        }
        try {
            main { PlaybackController.saveQueue(force = true, player = player) }
            val originalSnapshot = prefs.all
            main { player.seekTo(37_000) }
            await { player.currentPosition == 37_000L }
            main { PlaybackController.checkpointQueuePosition(player) }
            assertEquals("不能重写整份队列", originalSnapshot, prefs.all)
            assertEquals(37_000L, readSavedPosition())
            // 不执行exitPlayback/saveQueue；仅从已落盘快照新建会话，模拟异常终止后的冷恢复。
            withFreshController { _, restored ->
                restoreQueue(restored, autoPlay = false)
                await { restored.mediaItemCount == 2 }
                main {
                    assertEquals("a", restored.currentMediaItem?.mediaId)
                    assertEquals(37_000L, restored.currentPosition)
                    assertFalse(restored.playWhenReady)
                }
            }
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun periodicPositionCannotBeWrittenIntoAnotherSongsSnapshot() = withPlayer { player, _ ->
        main { PlaybackController.saveQueue(force = true, player = player) }
        val before = readSavedPosition()
        main { player.seekTo(1, 37_000) }
        await { player.currentMediaItemIndex == 1 && player.currentPosition == 37_000L }
        main { PlaybackController.checkpointQueuePosition(player) }
        assertEquals(0, prefs.getInt("index", -1))
        assertEquals("结构快照还是A，不能写入B的37秒", before, readSavedPosition())
        main {
            PlaybackController.saveQueue(player = player)
            player.seekTo(41_000)
        }
        await { player.currentPosition == 41_000L }
        main { PlaybackController.checkpointQueuePosition(player) }
        assertEquals(1, prefs.getInt("index", -1))
        assertEquals(41_000L, readSavedPosition())
    }

    @Test fun periodicPositionRequiresTheSamePlaybackSlotEvenAtTheSameIndex() = withPlayer { player, _ ->
        main {
            PlaybackController.saveQueue(force = true, player = player)
            val before = readSavedPosition()
            val previous = checkNotNull(player.currentMediaItem)
            val replacement = previous.buildUpon().setUri(checkNotNull(previous.localConfiguration).uri
                .buildUpon().appendQueryParameter("play", "second").build()).build()
            player.stop()
            player.replaceMediaItem(0, replacement)
            player.seekTo(0, 37_000L)
            assertEquals(previous.mediaId, player.currentMediaItem?.mediaId)
            assertEquals(37_000L, player.currentPosition)
            PlaybackController.checkpointQueuePosition(player)
            assertEquals("同曲替换后不能写入旧快照", before, readSavedPosition())
            PlaybackController.saveQueue(player = player)
            player.seekTo(41_000L)
            PlaybackController.checkpointQueuePosition(player)
            assertEquals(41_000L, readSavedPosition())
        }
    }

    @Test fun periodicCheckpointDoesNotEnumerateQueueAndDoesNotRewriteUnchangedPosition() = withPlayer { player, _ ->
        main { PlaybackController.saveQueue(force = true, player = player); player.seekTo(37_000) }
        await { player.currentPosition == 37_000L }
        val changedKeys = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changedKeys += key }
        main {
            val bounded = object : ForwardingPlayer(player) {
                override fun getMediaItemCount(): Int = error("定时位置保存不能读取或遍历全队列")
                override fun getMediaItemAt(index: Int): MediaItem = error("定时位置保存不能读取或遍历全队列")
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            checkpointPrefs.registerOnSharedPreferenceChangeListener(listener)
            try {
                PlaybackController.checkpointQueuePosition(bounded)
                PlaybackController.checkpointQueuePosition(bounded)
                assertEquals(setOf("positionMs", "checkpointId"), changedKeys.toSet())
                assertEquals(2, changedKeys.size)
            } finally {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
                checkpointPrefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
    }

    @Test fun restoreQueueDistinguishesEmptyStorageFromAnUnreadableSnapshot() = withPlayer(empty = true) { _, controller ->
        assertEquals(QueueRestoreResult.Empty, restoreQueue(controller, autoPlay = false))
        prefs.edit().putString("queue", "[]").commit()
        assertEquals(QueueRestoreResult.Empty, restoreQueue(controller, autoPlay = false))
        for (unreadable in listOf("not-json", "[null]", "[{}]")) {
            prefs.edit().putString("queue", unreadable).putInt("index", 3).putLong("positionMs", 17_000).commit()
            val before = prefs.all
            assertEquals(QueueRestoreResult.Unavailable, restoreQueue(controller, autoPlay = true))
            assertEquals("恢复失败必须保留原快照供重试", before, prefs.all)
            main { assertEquals(0, controller.mediaItemCount); assertFalse(controller.playWhenReady) }
        }
        prefs.edit().putInt("queue", 7).commit()
        assertEquals(QueueRestoreResult.Unavailable, restoreQueue(controller, autoPlay = true))
        assertEquals(7, prefs.getInt("queue", -1))
    }

    @Test fun restoreQueueRestoresPausedShortMusicSnapshotAtNonFirstIndex() = withPlayer(empty = true) { _, controller ->
        val audio = silentWav()
        val previousRememberProgress = main {
            MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true }
        }
        try {
            // 60秒本地静音音频低于逐曲长音乐阈值；此处只验证队列快照当前位置。
            val tracks = listOf(track("short-first"), fileTrack(audio, "short-selected"))
            writeQueueSnapshot(tracks, index = 1, positionMs = 17_000L)
            assertEquals(QueueRestoreResult.Restored, restoreQueue(controller, autoPlay = false))
            await { controller.mediaItemCount == 2 && controller.currentMediaItemIndex == 1 }
            main {
                assertEquals("短歌队列快照", tracks[1].uid, controller.currentMediaItem?.mediaId)
                assertTrue("应恢复队列当前位置=${controller.currentPosition}",
                    kotlin.math.abs(controller.currentPosition - 17_000L) <= 1_000L)
                assertFalse(controller.playWhenReady)
                assertEquals(Player.STATE_IDLE, controller.playbackState)
            }
        } finally {
            main { MeloraSettings.rememberProgress.value = previousRememberProgress }
            audio.delete()
        }
    }

    @Test fun restoreQueueRecoversAndNormalizesAnIntegerPosition() = withPlayer(empty = true) { _, controller ->
        val rememberProgress = main { MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true } }
        try {
            writeQueueSnapshot(listOf(track("first"), track("selected")), 1, 9_000L)
            prefs.edit().putInt("positionMs", 9_000).apply()
            assertEquals(9_000, prefs.all["positionMs"])

            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 2 }
            main {
                assertEquals("selected", controller.currentMediaItem?.mediaId)
                assertEquals(9_000L, controller.currentPosition)
            }
            assertEquals(9_000L, prefs.getLong("positionMs", -1L))
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun restoreQueueKeepsTheSelectedTrackWhenThePositionCannotBeRead() = withPlayer(empty = true) { _, controller ->
        val rememberProgress = main { MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true } }
        try {
            writeQueueSnapshot(listOf(track("first"), track("selected")), 1, 9_000L)
            prefs.edit().putString("positionMs", "bad").apply()
            assertEquals("bad", prefs.all["positionMs"])

            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 2 }
            main {
                assertEquals("selected", controller.currentMediaItem?.mediaId)
                assertEquals(0L, controller.currentPosition)
            }
            assertFalse(prefs.contains("positionMs"))
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun restoreQueueKeepsTheSelectedOccurrenceAfterDroppingInvalidEntries() = withPlayer(empty = true) { _, controller ->
        val rememberProgress = main { MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true } }
        try {
            // 同UID出现两次，必须按原始下标恢复，不能在过滤后再按UID选第一项。
            writeQueueSnapshot(listOf(track("repeat"), track(""), track("middle"), track("repeat")), 3, 17_000L)
            val original = JSONArray(prefs.getString("queue", "[]"))
            original.getJSONObject(2).put("addedByHand", true)
            prefs.edit().putString("queue", original.toString()).putString("queueId", "collection")
                .putInt(PlaybackController.KEY_QUEUE_NEXT, 2).apply()
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 3 }
            main {
                assertEquals(2, controller.currentMediaItemIndex)
                assertEquals("repeat", controller.currentMediaItem?.mediaId)
                assertEquals(17_000L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
            }
            assertEquals("有效快照须重新落盘，后续检查点不能再指向旧下标", 2, prefs.getInt("index", -1))
            val repaired = JSONArray(prefs.getString("queue", "[]"))
            assertEquals(1, prefs.getInt(PlaybackController.KEY_QUEUE_NEXT, -1))
            assertEquals(listOf(false, true, false), (0 until repaired.length()).map {
                repaired.getJSONObject(it).optBoolean("addedByHand")
            })
            main { controller.clearMediaItems() }
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 3 }
            main {
                assertEquals("修复后的快照再次恢复仍选中同一重复项", 2, controller.currentMediaItemIndex)
                assertEquals(17_000L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
            }
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun restoreQueueDoesNotGiveAMissingTracksPositionToItsSuccessor() = withPlayer(empty = true) { _, controller ->
        val rememberProgress = main { MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true } }
        try {
            writeQueueSnapshot(listOf(track("first"), track(""), track("next")), 1, 24_000L)
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 2 }
            main {
                assertEquals("next", controller.currentMediaItem?.mediaId)
                assertEquals("原当前项已失效，不能把它的进度套到下一首", 0L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
            }
            assertEquals(0L, prefs.getLong("positionMs", -1L))
            assertEquals(2, JSONArray(prefs.getString("queue", "[]")).length())
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun restoreQueueRemapsAnIndexAcrossANonObjectSlotWithoutLosingPosition() = withPlayer(empty = true) { _, controller ->
        val rememberProgress = main { MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true } }
        try {
            writeQueueSnapshot(listOf(track("bad"), track("first"), track("selected"), track("last")), 2, 9_000L)
            val stored = JSONArray(prefs.getString("queue", "[]")).put(0, JSONObject.NULL)
            prefs.edit().putString("queue", stored.toString()).commit()
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 3 }
            main {
                assertEquals("selected", controller.currentMediaItem?.mediaId)
                assertEquals(1, controller.currentMediaItemIndex)
                assertEquals(9_000L, controller.currentPosition)
            }
            assertEquals(1, prefs.getInt("index", -1))
        } finally { main { MeloraSettings.rememberProgress.value = rememberProgress } }
    }

    @Test fun pausedRestoreDefersOnlyNextLyricsUntilPlaybackStarts() = withPlayer(empty = true, listen = true) { player, controller ->
        val audio = silentWav()
        val selected = fileTrack(audio, "selected")
        val next = track("next")
        val prefetch = field("lyricPrefetchUid")
        try {
            writeQueueSnapshot(listOf(selected, next), index = 0, positionMs = 0L)
            restoreQueue(controller, autoPlay = false)
            await { PlaybackController.state.value.current?.uid == selected.uid }
            main {
                assertEquals(Player.STATE_IDLE, controller.playbackState)
                assertEquals(selected.uid, field("detailUid").get(PlaybackController))
                assertNull(prefetch.get(PlaybackController))
                PlaybackController.toggle()
            }
            await { player.isPlaying && prefetch.get(PlaybackController) == next.uid }
            main { PlaybackController.toggle() }
            await { !player.playWhenReady && !controller.playWhenReady }
            main {
                assertEquals("普通暂停应保留已发出的预取", next.uid, prefetch.get(PlaybackController))
                controller.clearMediaItems()
            }
            await { PlaybackController.state.value.current == null && prefetch.get(PlaybackController) == null }
        } finally {
            main { player.pause() }
            audio.delete()
        }
    }

    @Test fun restoreQueueAutoPlayTruePreparesSavedLocalTrack() = withPlayer(empty = true) { player, controller ->
        val audio = silentWav()
        val previousRememberProgress = main {
            MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true }
        }
        try {
            val selected = fileTrack(audio, "autoplay-selected")
            writeQueueSnapshot(listOf(track("autoplay-first"), selected), index = 1, positionMs = 4_000L)
            restoreQueue(controller, autoPlay = true)
            await { player.currentMediaItem?.mediaId == selected.uid && player.playbackState == Player.STATE_READY && player.isPlaying }
            main {
                assertEquals(1, player.currentMediaItemIndex)
                assertTrue(player.playWhenReady)
                assertTrue("autoPlay=true must prepare the saved position", player.currentPosition >= 3_500L)
            }
        } finally {
            main {
                player.pause()
                MeloraSettings.rememberProgress.value = previousRememberProgress
            }
            audio.delete()
        }
    }

    @Test fun restoreQueueLegacySnapshotWithoutPositionUsesDefaultStart() = withPlayer(empty = true) { _, controller ->
        val previousRememberProgress = main {
            MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true }
        }
        try {
            writeQueueSnapshot(listOf(track("legacy-first"), track("legacy-selected")), index = 1, positionMs = null)
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 2 && controller.currentMediaItemIndex == 1 }
            main {
                assertEquals("legacy-selected", controller.currentMediaItem?.mediaId)
                assertEquals(0L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
                assertEquals(Player.STATE_IDLE, controller.playbackState)
            }
        } finally {
            main { MeloraSettings.rememberProgress.value = previousRememberProgress }
        }
    }

    @Test fun coldBookQueueResumesSyncedChapterWithoutOverwritingItWhilePaused() =
        restoreSyncedChapter(2, 35_000L)

    @Test fun coldBookQueueResumesSyncedChapterBeyondTheSavedWindow() =
        restoreSyncedChapter(251, 42_000L, source = "tx")

    @Test fun coldBookQueueHonorsSyncedRewindToZero() =
        restoreSyncedChapter(1, 0L)

    @Test fun coldBookQueueKeepsCheckpointWhenLegacyPointerHasNoPosition() =
        restoreSyncedChapter(1, null)

    private fun restoreSyncedChapter(number: Int, position: Long?, source: String = "kw") = withPlayer(empty = true) { player, controller ->
        val album = BookAlbumRef(source, "queue-sync")
        val chapters = (1..8).map { bookChapter(album.id, it, source) }
        val target = bookChapter(album.id, number, source)
        val expected = position ?: 17_000L
        val store = testContext.getSharedPreferences(BookListeningProgress.PREFS, 0)
        val previous = store.all
        val remember = MeloraSettings.rememberProgress.value
        var progress: PlaybackProgress? = null
        try {
            MeloraSettings.rememberProgress.value = true
            store.edit().clear().commit()
            writeQueueSnapshot(chapters, 0, 17_000L)
            prefs.edit().putString("bookId", album.id).putString("queueId", album.queueId).commit()
            if (position == null) {
                BookListeningProgress.select(store, OnlineSong.from(target.raw)!!)
            } else {
                val remote = JSONArray().put(JSONObject().put("song", target.raw).put("positionMs", position)
                    .put("durationMs", 90_000L).put("completed", false).put("updatedAt", 10_000L))
                BookListeningProgress.applySync(testContext, JSONArray(), remote)
            }
            progress = main { PlaybackProgress(player, store, isEnabled = { true }) }
            restoreQueue(controller, autoPlay = false)
            await { player.mediaItemCount > 0 }
            instrumentation.waitForIdleSync()
            val point = BookListeningProgress.read(testContext, OnlineSong.from(chapters.first().raw)!!)
            assertEquals(target.uid, point.song.uid)
            if (position != null) assertEquals(position, point.positionMs)
            main {
                assertFalse(player.playWhenReady)
                assertEquals(target.audioUid, player.currentMediaItem?.mediaId)
                assertEquals(expected, player.currentPosition)
                if (number <= chapters.size) assertEquals(chapters.map(UiTrack::audioUid), uids(player))
            }
            assertEquals(expected, readSavedPosition())
            val saved = JSONArray(prefs.getString("queue", null)!!)
            assertEquals(target.uid, saved.getJSONObject(prefs.getInt("index", -1)).getString("uid"))
            assertEquals(album.queueId, prefs.getString("queueId", null))
        } finally {
            main { progress?.close() }
            store.replaceValues(previous, clear = true)
            MeloraSettings.rememberProgress.value = remember
        }
    }

    @Test fun restoreLegacyBookSnapshotPersistsSourceAndContinuesAfterReconnect() =
        restoreBookSnapshotAndReconnect("kw", savedQueueId = false)

    @Test fun restoresQqBookQueueAndContinuesFromTheSameProviderAfterReconnect() =
        restoreBookSnapshotAndReconnect("tx", savedQueueId = true)

    private fun restoreBookSnapshotAndReconnect(source: String, savedQueueId: Boolean) =
        withPlayer(empty = true) { player, controller ->
            val albumId = "legacy-book-reconnect"
            val album = BookAlbumRef(source, albumId)
            val chapters = (95..100).map { bookChapter(albumId, it, source) }
            val following = (101..105).map { bookChapter(albumId, it, source) }
            val requests = AtomicInteger()
            val scope = CoroutineScope(Dispatchers.Main.immediate)
            val rememberProgress = main {
                MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = true }
            }
            try {
                writeQueueSnapshot(chapters, index = 1, positionMs = 17_000L)
                prefs.edit().putString("bookId", albumId).apply {
                    if (savedQueueId) putString("queueId", album.queueId)
                }.commit()
                val oldSnapshot = prefs.all
                val coldBook = main {
                    field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                    installBookQueue(controller, scope)
                }
                restoreQueue(controller, autoPlay = false)
                await { player.mediaItemCount == chapters.size && player.currentMediaItemIndex == 1 }
                assertEquals(oldSnapshot + ("queueId" to album.queueId), prefs.all - "checkpointId")
                assertNotNull(prefs.getString("checkpointId", null))
                val token = main {
                    assertEquals(album, coldBook.album)
                    assertEquals(17_000L, player.currentPosition)
                    assertFalse(player.playWhenReady)
                    requireNotNull(controller.connectedToken).also { controller.release() }
                }
                await { field("controller").get(PlaybackController) == null }

                val reconnected = main {
                    MediaController.Builder(context, token)
                        .setListener(field("controllerListener").get(PlaybackController) as MediaController.Listener)
                        .buildAsync()
                }.get(5, TimeUnit.SECONDS)
                try {
                    val book = main {
                        assertEquals(chapters.map(UiTrack::audioUid), uids(reconnected))
                        field("controller").set(PlaybackController, reconnected)
                        installBookQueue(reconnected, scope) { requestedAlbum, page ->
                            assertEquals(album, requestedAlbum)
                            assertEquals(2, page)
                            requests.incrementAndGet()
                            KwBookApi.BookChapters(following.map { OnlineSong.from(it.raw)!! }, hasMore = false, page = page)
                        }
                    }
                    restoreQueue(reconnected, autoPlay = false)
                    main {
                        assertEquals(album, book.album)
                        assertEquals(17_000L, reconnected.currentPosition)
                        assertEquals(Player.REPEAT_MODE_OFF, reconnected.repeatMode)
                        reconnected.seekTo(chapters.lastIndex, 0L)
                    }
                    await { reconnected.currentMediaItem?.mediaId == chapters.last().audioUid }
                    main { book.check() }
                    await { player.mediaItemCount == chapters.size + following.size }
                    main { assertEquals(following.first().audioUid, player.getMediaItemAt(player.nextMediaItemIndex).mediaId) }
                    assertEquals(1, requests.get())
                } finally {
                    main { reconnected.release() }
                }
            } finally {
                main {
                    scope.cancel()
                    MeloraSettings.rememberProgress.value = rememberProgress
                }
            }
        }

    @Test fun restoreMixedQueueKeepsSongAndChapterWithSameCatalogId() =
        withPlayer(empty = true) { player, controller ->
            val chapter = bookChapter("mixed", 42)
            val music = UiTrack.fromOnline(OnlineSong(JSONObject(chapter.raw.toString())
                .put("isBookChapter", false).put("name", "同号歌曲")))
            val tracks = listOf(music, chapter)
            assertEquals(music.uid, chapter.uid)
            writeQueueSnapshot(tracks, index = 1, positionMs = null)
            restoreQueue(controller, autoPlay = false)
            await { uids(player) == tracks.map(UiTrack::audioUid) && player.currentMediaItemIndex == 1 }
            main {
                tracks.forEachIndexed { index, track ->
                    val item = player.getMediaItemAt(index)
                    assertEquals(track.title, TrackRegistry.get(item)?.title)
                    assertEquals(track.audioUid, item.localConfiguration?.uri?.lastPathSegment)
                }
            }
        }

    @Test fun restoreBookHintPreservesExplicitPlaylistAndDoesNotTurnMixedQueuesIntoBooks() {
        val albumId = "legacy-non-book-queue"
        val first = bookChapter(albumId, 1)
        val cases = listOf(
            listOf(first, bookChapter(albumId, 2)) to "user_playlist.book-chapters",
            listOf(first, track("legacy-mixed-music")) to null,
            listOf(first, bookChapter("different-book", 2)) to null,
            listOf(first, bookChapter(albumId, 2, "tx")) to null,
        )
        for ((tracks, source) in cases) {
            withPlayer(empty = true) { player, controller ->
                val scope = CoroutineScope(Dispatchers.Main.immediate)
                try {
                    writeQueueSnapshot(tracks, index = 0, positionMs = null)
                    prefs.edit().putString("bookId", albumId).putString("queueId", source).commit()
                    val book = main { installBookQueue(controller, scope) }
                    restoreQueue(controller, autoPlay = false)
                    await { uids(player) == tracks.map(UiTrack::audioUid) }
                    main {
                        assertNull(book.album)
                        assertEquals(source, field("currentQueueId").get(PlaybackController))
                    }
                    assertEquals(source, prefs.getString("queueId", null))
                } finally {
                    main { scope.cancel() }
                }
            }
        }
    }

    @Test fun restoreQueueIgnoresSavedPositionWhenRememberProgressIsDisabled() = withPlayer(empty = true) { _, controller ->
        val previousRememberProgress = main {
            MeloraSettings.rememberProgress.value.also { MeloraSettings.rememberProgress.value = false }
        }
        try {
            writeQueueSnapshot(listOf(track("disabled-first"), track("disabled-selected")), index = 1, positionMs = 26_000L)
            restoreQueue(controller, autoPlay = false)
            await { controller.mediaItemCount == 2 && controller.currentMediaItemIndex == 1 }
            main {
                assertEquals("disabled-selected", controller.currentMediaItem?.mediaId)
                assertEquals("记忆关闭时队列索引仍恢复", 1, controller.currentMediaItemIndex)
                assertEquals("记忆关闭时不能恢复保存的位置", 0L, controller.currentPosition)
                assertFalse(controller.playWhenReady)
                assertEquals(Player.STATE_IDLE, controller.playbackState)
            }
        } finally {
            main { MeloraSettings.rememberProgress.value = previousRememberProgress }
        }
    }

    @Test fun externalTimelineClearIsPersistedAfterCallbacksSettle() = withPlayer(listen = true) { player, controller ->
        main { PlaybackController.addToQueue(testContext, listOf(track("c"))) }
        await { player.mediaItemCount == 3 }
        val lyricJob = Job()
        val lyricState = mutableLyricState()
        main {
            field("lyricJob").set(PlaybackController, lyricJob)
            lyricState.value = PlayerLyric("a", "a", "artist", listOf(LyricLine(0, "old")), "test")
            player.clearMediaItems()
        }
        await { controller.mediaItemCount == 0 && PlaybackController.state.value.current == null }
        instrumentation.waitForIdleSync()
        main {
            assertTrue(lyricJob.isCancelled)
            assertNull(field("lyricJob").get(PlaybackController))
            assertNull(field("detailUid").get(PlaybackController))
            assertNull(lyricState.value)
        }
        assertFalse("外部清空不能留下待恢复的旧队列", prefs.contains("queue"))
    }

    @Test fun removingLastQueueItemCancelsCurrentLyricLoadThroughPublish() = withPlayer(listen = true) { _, _ ->
        val lyricJob = Job()
        val lyricState = mutableLyricState()
        main {
            field("lyricJob").set(PlaybackController, lyricJob)
            lyricState.value = PlayerLyric("a", "a", "artist", listOf(LyricLine(0, "old")), "test")
            PlaybackController.removeFromQueue(1)
            PlaybackController.removeFromQueue(0)
        }
        await {
            PlaybackController.state.value.current == null &&
                lyricJob.isCancelled && field("lyricJob").get(PlaybackController) == null &&
                field("detailUid").get(PlaybackController) == null && lyricState.value == null
        }
        main {
            // 空队列重复发布/清理应幂等，不得重新挂起旧身份。
            PlaybackController.publish()
            PlaybackController.clearQueue()
            assertTrue(lyricJob.isCancelled)
            assertNull(field("lyricJob").get(PlaybackController))
            assertNull(field("detailUid").get(PlaybackController))
            assertNull(lyricState.value)
        }
    }

    @Test fun disconnectInvalidatesControllerButKeepsSavedQueueForRecovery() = withPlayer(listen = true) { _, controller ->
        main { PlaybackController.addToQueue(testContext, listOf(track("c"))) }
        val saved = prefs.getString("queue", null)
        val positionJob = main {
            assertFalse("fixture stays paused", controller.isPlaying)
            (field("positionJob").get(PlaybackController) as? Job)
                ?: error("connected controller should own a position sampler")
        }
        assertTrue("sampling remains active while paused", positionJob.isActive)
        main { controller.release() }
        await {
            field("controller").get(PlaybackController) == null &&
                field("positionJob").get(PlaybackController) == null && positionJob.isCancelled
        }
        main {
            assertNull(field("controllerFuture").get(PlaybackController))
            assertFalse(PlaybackController.state.value.ready)
            assertNull(PlaybackController.state.value.current)
            assertEquals(saved, prefs.getString("queue", null))
        }
    }

    @Test fun autoClearRemovesPreviousTrackByIdentityAfterRemovingEarlierQueueItem() =
        withPlayer(listen = true) { player, controller ->
            val previousAutoClear = main {
                MeloraSettings.autoClearPlayed.value.also { MeloraSettings.autoClearPlayed.value = true }
            }
            try {
                val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
                main {
                    TrackRegistry.register(track("c"))
                    controller.addMediaItem(
                        MediaItem.Builder().setMediaId("c").setUri(audioUri).build(),
                    )
                }
                await { uids(player) == listOf("a", "b", "c") }

                // 先手动切到 B，保留前置 A；随后删除 A，使 B 的下标从 1 变为 0。
                main { PlaybackController.jumpTo(1) }
                await { player.currentMediaItem?.mediaId == "b" && player.playbackState == Player.STATE_READY }
                main { controller.pause() }
                await { !player.playWhenReady }
                main { PlaybackController.removeFromQueue(0) }
                await { uids(player) == listOf("b", "c") && player.currentMediaItem?.mediaId == "b" }

                // 静音 WAV 为 60 秒，跳到尾部触发真实 AUTO 切歌；B 必须按 UID 被移除。
                main { PlaybackController.seekTo(59_000L, play = true) }
                await { player.currentMediaItem?.mediaId == "c" && uids(player) == listOf("c") }
            } finally {
                main { MeloraSettings.autoClearPlayed.value = previousAutoClear }
            }
        }

    @Test fun autoClearDoesNotRemoveSameTrackOnRepeatOne() =
        withPlayer(listen = true) { player, controller ->
            val previousAutoClear = main {
                MeloraSettings.autoClearPlayed.value.also { MeloraSettings.autoClearPlayed.value = true }
            }
            try {
                main {
                    controller.repeatMode = Player.REPEAT_MODE_ONE
                    PlaybackController.seekTo(59_000L, play = true)
                }
                await {
                    player.currentMediaItem?.mediaId == "a" &&
                        player.currentPosition < 2_000L &&
                        player.playbackState == Player.STATE_READY
                }
                main {
                    assertEquals(listOf("a", "b"), uids(player))
                    assertEquals("a", controller.currentMediaItem?.mediaId)
                }
            } finally {
                main { MeloraSettings.autoClearPlayed.value = previousAutoClear }
            }
        }

    @Test fun autoClearRemovesOnlyTheFinishedOccurrenceOfADuplicateTrack() =
        assertPlaybackAutoClear(listOf("a", "b", "a", "c"), startIndex = 2, remaining = listOf("a", "b", "c"), nextIndex = 2)

    @Test fun autoClearRemovesFinishedTrackWhenNextTrackHasTheSameMediaId() =
        assertPlaybackAutoClear(listOf("a", "a", "b"), startIndex = 0, remaining = listOf("a", "b"), nextIndex = 0)

    private fun assertPlaybackAutoClear(
        queued: List<String>,
        startIndex: Int,
        remaining: List<String>,
        nextIndex: Int,
    ) =
        withPlayer(listen = true) { player, controller ->
            val previousAutoClear = main { MeloraSettings.autoClearPlayed.value }
            try {
                main {
                    MeloraSettings.autoClearPlayed.value = true
                    val uri = player.getMediaItemAt(0).localConfiguration!!.uri
                    TrackRegistry.registerAll(queued.distinct().map(::track))
                    controller.repeatMode = Player.REPEAT_MODE_OFF
                    controller.setMediaItems(queued.map { MediaItem.Builder().setMediaId(it).setUri(uri).build() })
                    controller.seekTo(startIndex, 59_000L)
                }
                await {
                    player.playbackState == Player.STATE_READY &&
                        player.currentMediaItemIndex == startIndex && player.currentPosition >= 59_000L
                }
                val successor = main {
                    assertEquals(queued, uids(player))
                    val window = player.currentTimeline.getWindow(startIndex + 1, Timeline.Window()).uid
                    controller.play()
                    window
                }
                await {
                    uids(player) == remaining && player.currentMediaItemIndex == nextIndex &&
                        player.currentTimeline.getWindow(nextIndex, Timeline.Window()).uid == successor
                }
            } finally {
                main { MeloraSettings.autoClearPlayed.value = previousAutoClear }
            }
        }

    @Test fun autoClearRemovesLastTrackWhenRepeatAllWrapsToFirst() =
        withPlayer(listen = true) { player, controller ->
            val previousAutoClear = main {
                MeloraSettings.autoClearPlayed.value.also { MeloraSettings.autoClearPlayed.value = true }
            }
            try {
                // 手动切到末项 B，避免前置 A 的清理逻辑参与本场景。
                main { PlaybackController.jumpTo(1) }
                await { player.currentMediaItem?.mediaId == "b" && player.playbackState == Player.STATE_READY }
                main { controller.pause() }
                await { !player.playWhenReady }

                main {
                    controller.repeatMode = Player.REPEAT_MODE_ALL
                    PlaybackController.seekTo(59_000L, play = true)
                }
                await {
                    player.currentMediaItem?.mediaId == "a" &&
                        player.currentPosition < 2_000L &&
                        uids(player) == listOf("a")
                }
                main {
                    assertEquals(listOf("a"), uids(player))
                    assertEquals("a", controller.currentMediaItem?.mediaId)
                }
            } finally {
                main { MeloraSettings.autoClearPlayed.value = previousAutoClear }
            }
        }

    @Test fun coldAndCachedCardsWithoutSourcesBothKeepExistingPlayback() = withPlayer { player, controller ->
        val noSources = withoutSources()
        main { field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller)) }
        for (cached in listOf(false, true)) {
            val key = "queue-test.source-check.$cached"
            val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "queue-test-${System.nanoTime()}"))
            OnlineCache.clear(key)
            if (cached) OnlineCache.put(key, listOf(song))
            try {
                main {
                    PlaybackController.consumeMessage()
                    PlaybackController.requestQueue(noSources, key, key, { it: List<OnlineSong> -> it }) { listOf(song) }
                }
                await { PlaybackController.state.value.message == SourceResolver.NO_SOURCE_MESSAGE }
                main {
                    assertEquals(listOf("a", "b"), uids(player))
                    assertEquals("a", player.currentMediaItem?.mediaId)
                    assertFalse(player.playWhenReady)
                    assertTrue(player.currentPosition in 11_800L..12_200L)
                    assertNull(PlaybackController.state.value.pendingQueueId)
                }
            } finally {
                OnlineCache.clear(key)
            }
        }
    }

    @Test fun newerSelectionCancelsWaitingDirectoryBeforeOfflinePreflight() = withPlayer { player, controller ->
        val noSources = withoutSources()
        val key = "queue-test.pending-directory"
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<List<OnlineSong>>()
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "new-selection-${System.nanoTime()}"))
        try {
            main {
                field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                PlaybackController.requestQueue(noSources, key, key, { it: List<OnlineSong> -> it }) {
                    started.complete(Unit)
                    response.await()
                }
            }
            await { started.isCompleted }
            main {
                val oldJob = field("queueLoadJob").get(PlaybackController) as Job
                PlaybackController.playTrack(noSources, UiTrack.fromOnline(song))
                assertTrue("选择新曲目时立即取消旧目录等待", oldJob.isCancelled)
                assertNull(PlaybackController.state.value.pendingQueueId)
            }
            response.complete(listOf(song))
            await { PlaybackController.state.value.message == SourceResolver.NO_SOURCE_MESSAGE }
            main {
                assertEquals(listOf("a", "b"), uids(player))
                assertEquals("a", player.currentMediaItem?.mediaId)
                assertFalse(player.playWhenReady)
            }
        } finally {
            response.cancel()
            OnlineCache.clear(key)
        }
    }

    private enum class ManualControl { Pause, Resume, Next, Previous, QueueRow, Lyrics, SleepTimer }

    @Test fun manualPlaybackControlsCancelWaitingPlaybackAndKeepTheDirectoryCache() =
        withPlayer { player, controller ->
            val noSources = withoutSources()
            val audio = main { requireNotNull(player.currentMediaItem?.localConfiguration?.uri) }
            val songs = List(2) { index ->
                OnlineSong(JSONObject().put("source", "kw").put("songmid", "manual-queue-$index"))
            }
            val original = songs.map(OnlineSong::uid)
            val items = original.map { MediaItem.Builder().setMediaId(it).setUri(audio).build() }
            TrackRegistry.registerAll(original.map(::track))
            try {
                main { field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller)) }
                for (action in ManualControl.entries) {
                    val key = "queue-test.waiting-for-manual-action.$action"
                    val started = CompletableDeferred<Unit>()
                    val response = CompletableDeferred<List<OnlineSong>>()
                    val initialIndex = if (action == ManualControl.Previous) 1 else 0
                    val initiallyPlaying = action !in setOf(ManualControl.Resume, ManualControl.Previous, ManualControl.Lyrics)
                    val selected = when (action) {
                        ManualControl.Next, ManualControl.QueueRow -> songs.last()
                        else -> songs.first()
                    }
                    OnlineCache.clear(key)
                    try {
                        main {
                            controller.setMediaItems(items, initialIndex, 0L)
                            controller.prepare()
                            controller.playWhenReady = initiallyPlaying
                        }
                        await {
                            player.currentMediaItem?.mediaId == original[initialIndex] &&
                                player.playbackState == Player.STATE_READY && player.playWhenReady == initiallyPlaying
                        }
                        main {
                            PlaybackController.requestQueue(noSources, key, key, { it: List<OnlineSong> -> it }) {
                                started.complete(Unit)
                                response.await()
                            }
                        }
                        await { started.isCompleted }
                        main {
                            val pending = field("queueLoadJob").get(PlaybackController) as Job
                            when (action) {
                                ManualControl.Pause, ManualControl.Resume -> PlaybackController.toggle()
                                ManualControl.Next -> PlaybackController.next()
                                ManualControl.Previous -> PlaybackController.previous()
                                ManualControl.QueueRow -> PlaybackController.jumpTo(1)
                                ManualControl.Lyrics -> PlaybackController.seekTo(3_000, play = true)
                                ManualControl.SleepTimer -> {
                                    PlaybackController.sleepTimer.attach(player)
                                    PlaybackController.sleepTimer.start(0, extendToFinishTrack = false)
                                }
                            }
                            assertTrue("$action 应撤销未完成的目录点播", pending.isCancelled)
                            assertNull("$action 应清除等待状态", PlaybackController.state.value.pendingQueueId)
                        }
                        response.complete(listOf(selected))
                        await {
                            OnlineCache.peek<List<OnlineSong>>(key)?.singleOrNull()?.uid == selected.uid &&
                                player.currentMediaItem?.mediaId == selected.uid &&
                                player.playWhenReady == (action != ManualControl.Pause && action != ManualControl.SleepTimer)
                        }
                        main {
                            assertEquals(original, uids(player))
                            assertNull(PlaybackController.state.value.message)
                        }
                    } finally {
                        if (action == ManualControl.SleepTimer) main { PlaybackController.sleepTimer.attach(null) }
                        response.cancel()
                        OnlineCache.clear(key)
                    }
                }
            } finally {
                TrackRegistry.forget(original)
            }
        }

    @Test fun coldDirectoryDoesNotStartServiceAndClearCancelsWaiting() = withPlayer(empty = true) { _, _ ->
        val key = "queue-test.cold-start"
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<List<OnlineSong>>()
        val noServiceContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = error("目录未返回，不应启动播放服务")
        }
        try {
            main {
                field("controllerFuture").set(PlaybackController, null)
                field("controller").set(PlaybackController, null)
                PlaybackController.requestQueue(noServiceContext, key, key, { it: List<OnlineSong> -> it }) {
                    started.complete(Unit)
                    response.await()
                }
            }
            await { started.isCompleted }
            main {
                assertNull(field("controllerFuture").get(PlaybackController))
                assertNull(field("controller").get(PlaybackController))
                assertEquals(key, PlaybackController.state.value.pendingQueueId)
                val job = field("queueLoadJob").get(PlaybackController) as Job
                PlaybackController.clearQueue()
                assertTrue(job.isCancelled)
            }
            response.complete(emptyList())
            instrumentation.waitForIdleSync()
            main {
                assertNull(PlaybackController.state.value.pendingQueueId)
                assertNull(PlaybackController.state.value.message)
                assertTrue(PlaybackController.state.value.queue.isEmpty())
            }
        } finally {
            response.cancel()
            OnlineCache.clear(key)
        }
    }

    private fun installProjectionQueue(player: ExoPlayer, controller: MediaController) {
        val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
        val ids = listOf("repeat", "b", "repeat", "d")
        main {
            TrackRegistry.registerAll(ids.distinct().map(::track))
            controller.repeatMode = Player.REPEAT_MODE_OFF
            controller.shuffleModeEnabled = false
            controller.setMediaItems(
                ids.map { MediaItem.Builder().setMediaId(it).setUri(audioUri).build() },
                /* startIndex= */ 1,
                /* startPositionMs= */ 12_000L,
            )
            controller.prepare()
        }
        await {
            player.playbackState == Player.STATE_READY &&
                controller.playbackState == Player.STATE_READY &&
                player.currentMediaItemIndex == 1 && player.currentPosition in 11_800L..12_200L
        }
        main { player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(2, 0, 3, 1), 7L)) }
        await {
            controller.currentTimeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true) == 2 &&
                PlaybackController.state.value.queueOrder == listOf(0, 1, 2, 3)
        }
    }

    private fun restoreQueue(controller: MediaController, autoPlay: Boolean): QueueRestoreResult =
        main {
            PlaybackController.javaClass
                .getDeclaredMethod("restoreQueue", Player::class.java, Boolean::class.javaPrimitiveType!!)
                .apply { isAccessible = true }
                .invoke(PlaybackController, controller, autoPlay) as QueueRestoreResult
        }

    private fun bookChapter(albumId: String, number: Int, source: String = "kw"): UiTrack = UiTrack.fromOnline(OnlineSong(JSONObject()
        .put("source", source).put("songmid", "$albumId-$number").put("name", "测试章节 $number")
        .put("albumId", albumId).put("isBookChapter", true)
        .put("bookPage", (number - 1) / 100 + 1).put("bookPageEnd", number % 100 == 0).put("bookHasMore", true)))

    private fun installBookQueue(
        controller: MediaController,
        scope: CoroutineScope,
        load: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters = { _, _ -> error("本场景无需载入后续目录") },
    ): BookPlaybackQueue = BookPlaybackQueue(
        controller, scope, TrackRegistry::get,
        { MediaItem.Builder().setMediaId(it.audioUid).setUri(TrackRegistry.songUri(it.audioUid)).build() },
        { album, page, _, _ -> load(album, page) }, {}, { error(it) },
    ).also { field("bookQueue").set(PlaybackController, it) }

    private fun writeQueueSnapshot(tracks: List<UiTrack>, index: Int, positionMs: Long?) {
        val queue = JSONArray().apply {
            tracks.forEach { track ->
                put(JSONObject()
                    .put("uid", track.uid)
                    .put("title", track.title)
                    .put("artist", track.artist)
                    .put("album", track.album)
                    .put("source", track.source)
                    .apply {
                        track.artwork?.let { put("artwork", it) }
                        track.raw?.let { put("raw", it) }
                    })
            }
        }
        prefs.edit()
            .putString("queue", queue.toString())
            .putInt("index", index)
            .remove("checkpointId")
            .apply {
                if (positionMs == null) remove("positionMs") else putLong("positionMs", positionMs)
            }
            .commit()
    }

    private fun fileTrack(file: File, title: String): UiTrack = UiTrack(
        uid = Uri.fromFile(file).toString(),
        title = title,
        artist = "测试歌手",
        album = "测试专辑",
    )

    private fun withFreshController(test: (ExoPlayer, MediaController) -> Unit) {
        val player = main { ExoPlayer.Builder(context).build().apply { volume = 0f } }
        val session = main { MediaSession.Builder(context, player).setId("queue-restore-${System.nanoTime()}").build() }
        val controller = main {
            MediaController.Builder(context, session.token).buildAsync()
        }.get(5, TimeUnit.SECONDS)
        try {
            test(player, controller)
        } finally {
            main {
                controller.release()
                session.release()
                player.release()
            }
        }
    }

    private fun withoutSources(): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences(if (name == "lx-sources") "queue-test-empty-sources" else name, mode)
    }.also { it.getSharedPreferences("lx-sources", 0).edit().clear().commit() }

    private fun withCollectionPlayback(
        test: (ExoPlayer, MediaController, (String) -> UiTrack) -> Unit,
    ) = withPlayer { player, controller ->
        val audioUri = main { player.getMediaItemAt(0).localConfiguration!!.uri }
        val touched = mutableSetOf<String>()
        fun fixtureTrack(name: String): UiTrack =
            track(audioUri.buildUpon().fragment(name).build().toString()).also { touched += it.uid }

        val selected = fixtureTrack("b")
        try {
            main {
                field("controllerFuture").set(PlaybackController, Futures.immediateFuture(controller))
                TrackRegistry.register(selected)
                controller.setMediaItem(MediaItem.Builder().setMediaId(selected.uid).setUri(selected.uid).build())
                controller.prepare()
            }
            await { player.playbackState == Player.STATE_READY && player.currentMediaItem?.mediaId == selected.uid }
            test(player, controller, ::fixtureTrack)
        } finally {
            main {
                PlaybackController.clearQueue()
                TrackRegistry.forget(touched)
            }
        }
    }

    private fun withPlayer(empty: Boolean = false, listen: Boolean = false, test: (ExoPlayer, MediaController) -> Unit) {
        val audio = silentWav()
        val player = main { ExoPlayer.Builder(context).build().apply { volume = 0f } }
        val progress = main {
            // 与服务一样在实际播放器接收切换事件。队列夹具不读写历史断点。
            PlaybackProgress(player, testContext.getSharedPreferences("melora-progress", 0), isEnabled = { false })
        }
        val session = main {
            MediaSession.Builder(context, player).setId("append-${System.nanoTime()}")
                .setCallback(PlaybackSessionCallback(onFavorite = { error("unexpected favorite command") }, onExit = {})).build()
        }
        val controller = main {
            MediaController.Builder(context, session.token)
                .setConnectionHints(PlaybackSessionCallback.appControllerHints())
                .setListener(field("controllerListener").get(PlaybackController) as MediaController.Listener)
                .buildAsync()
        }.get(5, TimeUnit.SECONDS)
        val fields = listOf(
            "controller", "controllerFuture", "bookQueue", "appContext", "lastSavedQueue", "pinnedNext", "detailUid",
            "currentQueueId", "collectionSource", "playbackPreflight", "queueLoadJob", "pendingPlayback", "lyricJob", "positionJob",
            "lyricPrefetchUid", "lyricPrefetchJob",
        ).associateWith(::field)
        val previous = main { fields.mapValues { it.value.get(PlaybackController) } }
        @Suppress("UNCHECKED_CAST")
        val state = field("_state").get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val previousState = state.value
        val lyricState = mutableLyricState()
        val previousLyric = lyricState.value
        val previousController = previous["controller"] as? MediaController
        val savedPreferences = prefs.all
        val savedCheckpoint = checkpointPrefs.all
        prefs.edit().clear().commit()
        checkpointPrefs.edit().clear().commit()
        try {
            main {
                (fields.getValue("positionJob").get(PlaybackController) as? Job)?.cancel()
                fields.getValue("positionJob").set(PlaybackController, null)
                fields.getValue("controller").set(PlaybackController, controller)
                fields.getValue("lastSavedQueue").set(PlaybackController, null)
                fields.getValue("pinnedNext").set(PlaybackController, null)
                fields.getValue("appContext").set(PlaybackController, testContext.applicationContext)
                fields.getValue("detailUid").set(PlaybackController, if (empty) "quality128" else "a")
                fields.getValue("lyricPrefetchUid").set(PlaybackController, null)
                fields.getValue("lyricPrefetchJob").set(PlaybackController, null)
                if (!empty) {
                    val ids = listOf("a", "b")
                    TrackRegistry.registerAll(ids.map(::track))
                    controller.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).setUri(Uri.fromFile(audio)).build() }, 0, 12_000L)
                    controller.prepare()
                }
            }
            if (!empty) await {
                player.playbackState == Player.STATE_READY && controller.playbackState == Player.STATE_READY &&
                    player.currentPosition in 11_800L..12_200L && controller.currentPosition in 11_800L..12_200L
            }
            if (listen) main {
                PlaybackController.javaClass.getDeclaredMethod("attach", MediaController::class.java)
                    .apply { isAccessible = true }.invoke(PlaybackController, controller)
            }
            test(player, controller)
        } finally {
            main {
                (field("playbackPreflight").get(PlaybackController) as? Job)?.cancel()
                (field("queueLoadJob").get(PlaybackController) as? Job)?.cancel()
                (fields.getValue("lyricJob").get(PlaybackController) as? Job)
                    ?.takeIf { it !== previous["lyricJob"] }?.cancel()
                (fields.getValue("lyricPrefetchJob").get(PlaybackController) as? Job)?.cancel()
                (fields.getValue("positionJob").get(PlaybackController) as? Job)?.cancel()
                fields.forEach { (name, field) ->
                    if (name != "positionJob") field.set(PlaybackController, previous[name])
                }
                fields.getValue("positionJob").set(PlaybackController, null)
                state.value = previousState
                lyricState.value = previousLyric
                if (previousController?.isConnected == true) {
                    PlaybackController.javaClass.getDeclaredMethod("attach", MediaController::class.java)
                        .apply { isAccessible = true }.invoke(PlaybackController, previousController)
                }
                controller.release(); session.release(); progress.close(); player.release()
            }
            prefs.replaceValues(savedPreferences, clear = true)
            checkpointPrefs.replaceValues(savedCheckpoint, clear = true)
            audio.delete()
        }
    }

    private fun field(name: String) = PlaybackController.javaClass.getDeclaredField(name).apply { isAccessible = true }

    // 队列测试需写入私有歌词状态，泛型参数由 PlaybackController._lyric 的声明保证。
    @Suppress("UNCHECKED_CAST")
    private fun mutableLyricState(): MutableStateFlow<PlayerLyric?> =
        field("_lyric").get(PlaybackController) as MutableStateFlow<PlayerLyric?>

    private fun uids(player: Player) = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    private fun describePlayback(player: Player): String =
        "count=${player.mediaItemCount}, index=${player.currentMediaItemIndex}, uid=${player.currentMediaItem?.mediaId}, " +
            "position=${player.currentPosition}/${player.duration}, state=${player.playbackState}, " +
            "playing=${player.isPlaying}, playWhenReady=${player.playWhenReady}, suppression=${player.playbackSuppressionReason}, " +
            "seekable=${player.isCurrentMediaItemSeekable}, seekCommand=${player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)}, " +
            "next=${player.nextMediaItemIndex}, speed=${player.playbackParameters.speed}, shuffle=${player.shuffleModeEnabled}, " +
            "repeat=${player.repeatMode}, error=${player.playerError?.errorCodeName}/${player.playerError?.cause}"

    private fun await(onTimeout: () -> String = { "Media3 append timed out" }, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (!main(predicate)) {
            if (SystemClock.elapsedRealtime() >= deadline) fail(main(onTimeout))
            Thread.sleep(10)
        }
    }
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }
    private fun silentWav(): File {
        val bytes = 8_000 * 2 * 60
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
        }.array()
        return File(context.cacheDir, "append-${System.nanoTime()}.wav").also {
            RandomAccessFile(it, "rw").use { out -> out.setLength(44L + bytes); out.write(header) }
        }
    }
}
