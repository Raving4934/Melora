package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.OnlineCache
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@androidx.annotation.OptIn(UnstableApi::class)
class BookPlaybackQueueTest {
    private val fixture = BookAlbumRef("kw", "fixture")

    @get:Rule val tempCacheDir = TemporaryFolder()
    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = tempCacheDir.root
    }

    private suspend fun following(
        tail: OnlineSong, fetch: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters,
    ): List<OnlineSong> = followingBookChapters(tail) { album, page, force, validate ->
        BookChapterCache.load(context, album, page, force = force, validate = validate) { fetch(album, page) }
    }

    @After fun clearBookCache() { OnlineCache.clear("playlistDetail.book.") }

    @Test fun onlyBookChaptersWithAlbumIdentityUseBookQueue() {
        assertNull(chapter(1).let { OnlineSong(JSONObject(it.raw.toString()).put("isBookChapter", false)) }.bookAlbumRef())
        assertNull(OnlineSong(JSONObject(chapter(1).raw.toString()).put("albumId", "")).bookAlbumRef())
        assertEquals(fixture, chapter(1).bookAlbumRef())
        assertEquals(fixture, OnlineSong(JSONObject(chapter(1).raw.toString()).put("albumId", "kw:book_album_fixture")).bookAlbumRef())
    }

    @Test fun chapter100Loads101WithoutFetchingPreviousPages() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = following(chapter(100)) { id, page ->
            assertEquals(fixture, id)
            calls += page
            page(page)
        }
        assertEquals(listOf(2), calls)
        assertEquals("kw_chapter_101", result.first().uid)
        assertEquals("kw_chapter_200", result.last().uid)
    }

    @Test fun qqChapterContinuesInQqAndRejectsMatchingAlbumIdFromKuwo(): Unit = runBlocking {
        fun qq(song: OnlineSong) = OnlineSong(JSONObject(song.raw.toString()).put("source", "tx"))
        val tail = qq(chapter(100))
        val album = BookAlbumRef("tx", "fixture")
        val next = following(tail) { requestedAlbum, page ->
            assertEquals(album, requestedAlbum)
            assertEquals(2, page)
            val result = page(page)
            result.copy(items = result.items.map(::qq))
        }
        assertEquals("tx_chapter_101", next.first().uid)
        assertEquals("tx_chapter_200", next.last().uid)
        assertNull(Queue(tail, chapter(1)).player.bookAlbumRef(album.queueId, TrackRegistry::get))
        assertEquals(album, Queue(tail, next.first()).player.bookAlbumRef(album.queueId, TrackRegistry::get))
        OnlineCache.clearDisk(context)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { following(tail) { _, page -> page(page) } }
        }
    }

    @Test fun middleOfPageStartsWithFollowingChapter() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = following(chapter(155)) { _, p -> calls += p; page(p) }
        assertEquals(listOf(2), calls)
        assertEquals((156..200).map { "kw_chapter_$it" }, result.map { it.uid })
    }

    @Test fun trimmedPersistedWindowDoesNotSkipUnsavedRemainderOfPage() = runBlocking {
        // 原队列有1000章，只保存第501..700章或第556..755章，恢复以实际保存的尾章为准。
        for (tail in listOf(700, 755)) {
            val result = following(chapter(tail)) { _, p -> page(p) }
            assertEquals("kw_chapter_${tail + 1}", result.first().uid)
        }
    }

    @Test fun finalChapterRevalidatesItsPageAndDoesNotWrapToBeginning() = runBlocking {
        val final = chapter(237, end = true, more = false)
        val calls = mutableListOf<Int>()
        assertTrue(following(final) { _, requested ->
            calls += requested
            terminalPage(requested, 237)
        }.isEmpty())
        assertEquals(listOf(3), calls)
    }

    @Test fun stalePartialTailFindsNewChaptersOnTheSamePageAndUpdatesItsCache() = runBlocking {
        val key = "playlistDetail.book.book_album_fixture.window.3"
        OnlineCache.put(key, terminalPage(3, 237))
        val calls = mutableListOf<Int>()
        val result = following(chapter(237, end = true, more = false)) { _, requested ->
            calls += requested
            terminalPage(requested, 240)
        }
        assertEquals(listOf(3), calls)
        assertEquals((238..240).map { "kw_chapter_$it" }, result.map { it.uid })
        assertEquals("kw_chapter_240", OnlineCache.peek<KwBookApi.BookChapters>(key)?.items?.last()?.uid)
    }

    @Test fun staleExactBoundaryRefreshesOldPageBeforeRequestingNextPage() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = following(chapter(300, end = true, more = false)) { _, requested ->
            calls += requested
            if (requested == 3) terminalPage(3, 300).copy(hasMore = true)
            else terminalPage(4, 301)
        }
        assertEquals(listOf(3, 4), calls)
        assertEquals(listOf("kw_chapter_301"), result.map { it.uid })
    }

    @Test fun staleFirstPageUsesOneCacheKeyAndOneNetworkRequest() = runBlocking {
        val key = BookChapterCache.key(fixture, 1)
        val old = terminalPage(1, 37)
        OnlineCache.put(key, old)
        var calls = 0
        val result = following(chapter(37, end = true, more = false)) { _, requested ->
            calls++
            terminalPage(requested, 40)
        }
        assertEquals(1, calls)
        assertEquals((38..40).map { "kw_chapter_$it" }, result.map { it.uid })
        assertEquals("kw_chapter_40", OnlineCache.peek<KwBookApi.BookChapters>(key)?.items?.last()?.uid)
        assertNull(OnlineCache.peek<KwBookApi.BookChapters>(fixture.detailCacheKey))
    }

    @Test fun failedTailRefreshDoesNotOverwriteTheCachedFirstPage() = runBlocking {
        val key = BookChapterCache.key(fixture, 1)
        val old = terminalPage(1, 37)
        OnlineCache.put(key, old)
        val failure = runCatching {
            following(chapter(37, end = true, more = false)) { _, _ ->
                KwBookApi.BookChapters(emptyList(), false)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertSame(old, OnlineCache.peek<KwBookApi.BookChapters>(key))
    }

    @Test fun confirmedEndDoesNotPollButExplicitNextCanDiscoverNewChapters() = runBlocking {
        var calls = 0
        val queue = Queue(chapter(237, end = true, more = false))
        val manager = manager(queue, this) { _, requested ->
            calls++
            terminalPage(requested, if (calls == 1) 237 else 240)
        }
        manager.start(fixture)
        coroutineContext[Job]!!.children.toList().forEach { it.join() }
        repeat(100) { manager.check() }
        assertEquals(1, calls)
        assertFalse(manager.requestContinuation { error("已确认末集，不能再次发起自动续播") })
        assertEquals(1, calls)
        assertTrue(manager.requestContinuation())
        await { queue.index == 1 }
        assertEquals(chapter(238).audioUid, queue.items[queue.index].mediaId)
        manager.stop()
    }

    @Test fun lateOldTailFlightCannotOverwriteTheFreshTailCache() = runBlocking {
        val key = "playlistDetail.book.book_album_fixture.window.3"
        val started = CompletableDeferred<Unit>()
        val oldResponse = CompletableDeferred<KwBookApi.BookChapters>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            OnlineCache.refresh(key, -1L) { started.complete(Unit); oldResponse.await() }
        }
        started.await()
        following(chapter(237, end = true, more = false)) { _, requested ->
            terminalPage(requested, 240)
        }
        oldResponse.complete(terminalPage(3, 237))
        old.await()
        assertEquals("kw_chapter_240", OnlineCache.peek<KwBookApi.BookChapters>(key)?.items?.last()?.uid)
    }

    @Test fun missingTailUidCannotPolluteTheFreshPageCache() = runBlocking {
        val key = "playlistDetail.book.book_album_fixture.window.3"
        val old = terminalPage(3, 237)
        OnlineCache.put(key, old)
        val failure = runCatching {
            following(chapter(237, end = true, more = false)) { _, _ -> terminalPage(1, 100) }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertSame(old, OnlineCache.peek<KwBookApi.BookChapters>(key))
    }

    @Test fun lastPagePartialRemainderStopsAtRealEnd() = runBlocking {
        val result = following(chapter(230, more = false)) { _, p ->
            assertEquals(3, p)
            KwBookApi.BookChapters((201..237).map { chapter(it, end = it == 237, more = false) }, false, page = p)
        }
        assertEquals(7, result.size)
        assertEquals("kw_chapter_237", result.last().uid)
    }

    @Test fun legacyRecentChapterIsLocatedByUidNotTitleNumber() = runBlocking {
        val legacy = OnlineSong(JSONObject(chapter(155).raw.toString()).apply {
            remove("bookPage"); remove("bookPageEnd"); remove("bookHasMore")
            put("name", "序章 / 无数字的章节名")
        })
        val calls = mutableListOf<Int>()
        val result = following(legacy) { _, p -> calls += p; page(p) }
        assertEquals(listOf(1, 2), calls)
        assertEquals("kw_chapter_156", result.first().uid)
    }

    @Test fun legacyPageTailContinuesOnNextPage() = runBlocking {
        val legacy = OnlineSong(JSONObject(chapter(100).raw.toString()).apply { remove("bookPage") })
        val calls = mutableListOf<Int>()
        val result = following(legacy) { _, p -> calls += p; page(p) }
        assertEquals(listOf(1, 2), calls)
        assertEquals("kw_chapter_101", result.first().uid)
    }

    @Test fun emptyResponseIsRetryableNotMistakenForBookFinished() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { following(chapter(100)) { _, _ -> KwBookApi.BookChapters(emptyList(), false) } }
        }
    }

    @Test fun wrongAlbumCannotPolluteQueue() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { following(chapter(100)) { _, _ ->
                KwBookApi.BookChapters(listOf(OnlineSong(JSONObject(chapter(101).raw.toString()).put("albumId", "other"))), true)
            } }
        }
    }

    @Test fun movedChapterIsNotSilentlySkipped() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { following(chapter(155)) { _, _ -> page(3) } }
        }
    }

    @Test fun repeatedLegacyPageFailsRatherThanLoopingForever() {
        var calls = 0
        val legacy = OnlineSong(JSONObject(chapter(355).raw.toString()).apply { remove("bookPage") })
        assertThrows(IllegalStateException::class.java) {
            runBlocking { following(legacy) { _, _ -> calls++; page(1) } }
        }
        assertEquals(2, calls)
    }

    @Test fun cancelledLegacyLookupStopsBeforeNextRequest() {
        var calls = 0
        val legacy = OnlineSong(JSONObject(chapter(355).raw.toString()).apply { remove("bookPage") })
        assertThrows(CancellationException::class.java) {
            runBlocking { following(legacy) { _, _ ->
                calls++
                currentCoroutineContext().cancel()
                page(1)
            } }
        }
        assertEquals(1, calls)
    }

    @Test fun paginationDoesNotDelaySelectionOrFetchWholeBook() = runBlocking {
        val loaded = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> loaded.complete(Unit); response.await() }
        manager.start(fixture)
        loaded.await()
        assertEquals(chapter(100).audioUid, queue.items[queue.index].mediaId)
        assertEquals(1, queue.items.size)
        response.complete(page(2))
        await { queue.items.size == 101 }
        assertEquals(0, queue.index)
        assertEquals(chapter(101).audioUid, queue.items[1].mediaId)
        manager.stop()
    }

    @Test fun pauseWhileFetchingNeverResumesOrSeeks() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100)).apply { state = Player.STATE_ENDED }
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()
        queue.playWhenReady = false
        response.complete(page(2))
        await { queue.items.size == 101 }
        assertFalse(queue.playWhenReady)
        assertEquals(0, queue.index)
        // 用户恢复播放后，才进入已补好的下一章。
        queue.playWhenReady = true
        manager.check()
        assertEquals(1, queue.index)
        manager.stop()
    }

    @Test fun endedChapterAdvancesWhenNextPageArrives() = runBlocking {
        val queue = Queue(chapter(100)).apply { state = Player.STATE_ENDED }
        val manager = manager(queue, this) { _, p -> page(p) }
        manager.start(fixture)
        await { queue.index == 1 }
        assertEquals(chapter(101).audioUid, queue.items[queue.index].mediaId)
        assertTrue(queue.playWhenReady)
        manager.stop()
    }

    @Test fun manualNextAtPageBoundaryWaitsForNextChapterInsteadOfRestartingCurrent() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()
        assertTrue(manager.requestContinuation())
        assertEquals(0, queue.index)
        response.complete(page(2))
        await { queue.index == 1 }
        assertEquals(chapter(101).audioUid, queue.items[1].mediaId)
        manager.stop()
    }

    @Test fun cancellingAdvanceKeepsThePendingPageAndStillAllowsANewManualNext() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()
        assertTrue(manager.requestContinuation())
        manager.cancelAdvance()

        response.complete(page(2))
        await { queue.items.size == 101 }
        assertEquals(0, queue.index)
        assertTrue(manager.requestContinuation())
        assertEquals(chapter(101).audioUid, queue.items[queue.index].mediaId)
        manager.stop()
    }

    @Test fun automaticAdvanceUsesThePendingPageWhenItContainsASuccessor() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()

        assertTrue(manager.requestContinuation { error("目录有下一章，应继续播放") })
        assertEquals(0, queue.index)
        response.complete(page(2))
        await { queue.index == 1 }
        assertEquals(chapter(101).audioUid, queue.items[queue.index].mediaId)
        manager.stop()
    }

    @Test fun automaticAdvanceStopsOnceOnRealEndOrCatalogFailure() = runBlocking {
        for (failed in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val response = CompletableDeferred<KwBookApi.BookChapters>()
            val queue = Queue(chapter(237, end = true, more = false))
            var unavailable = 0
            var calls = 0
            val manager = manager(queue, this) { _, _ -> calls++; started.complete(Unit); response.await() }
            manager.start(fixture)
            started.await()
            assertTrue(manager.requestContinuation { unavailable++ })
            val result = if (failed) KwBookApi.BookChapters(emptyList(), false) else terminalPage(3, 237)
            response.complete(result)
            await { unavailable == 1 }
            repeat(3) { manager.check() }
            assertFalse(manager.requestContinuation { unavailable++ })
            assertEquals(1, unavailable)
            assertEquals(1, calls)
            assertEquals(0, queue.index)
            manager.stop()
        }
    }

    @Test fun pausingCancelsAutomaticAdvanceWithoutDiscardingLoadedChapters() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()
        assertTrue(manager.requestContinuation { error("暂停后不应继续处理旧错误") })
        queue.playWhenReady = false
        manager.check()

        response.complete(page(2))
        await { queue.items.size == 101 }
        queue.playWhenReady = true
        manager.check()
        assertEquals(0, queue.index)
        manager.stop()
    }

    @Test fun reconnectOnlyRecognizesCompleteSingleAlbumBookQueues() {
        val queueId = fixture.queueId
        assertNull(Queue().player.bookAlbumRef(queueId, TrackRegistry::get))
        val chapters = Queue(chapter(1), chapter(2))
        assertEquals(fixture, chapters.player.bookAlbumRef(queueId, TrackRegistry::get))
        assertNull(chapters.player.bookAlbumRef(queueId) { null })
        assertNull(chapters.player.bookAlbumRef("user_playlist.fixture", TrackRegistry::get))
        assertNull(chapters.player.bookAlbumRef(null, TrackRegistry::get))
        val otherAlbum = Queue(chapter(1), otherBook(chapter(2)))
        assertNull(otherAlbum.player.bookAlbumRef(queueId, TrackRegistry::get))
        val music = OnlineSong(JSONObject(chapter(2).raw.toString()).put("isBookChapter", false))
        assertNull(Queue(chapter(1), music).player.bookAlbumRef(queueId, TrackRegistry::get))
    }

    @Test fun persistedMusicModesNeverMakeBookChaptersRepeatOrShuffle() = runBlocking {
        for (mode in PlayMode.entries) {
            val queue = Queue(chapter(1))
            queue.player.applyPlayMode(mode)
            val manager = manager(queue, this) { _, _ -> error("尾章未到，不应加载") }
            manager.start(fixture)
            assertEquals(Player.REPEAT_MODE_OFF, queue.repeat)
            assertFalse(queue.shuffle)
            manager.stop()
            assertEquals(mode.repeat, queue.repeat)
            assertEquals(mode.shuffled, queue.shuffle)
            manager.stop()
            assertEquals(mode.repeat, queue.repeat)
        }
    }

    @Test fun restoringMusicPreferenceDuringBookOnlyChangesTheModeUsedAfterLeavingIt() = runBlocking {
        val queue = Queue(chapter(1))
        val manager = manager(queue, this) { _, _ -> error("尾章未到，不应加载") }
        manager.applyMusicMode(PlayMode.Single)
        assertEquals(Player.REPEAT_MODE_ONE, queue.repeat)
        manager.start(fixture)
        manager.applyMusicMode(PlayMode.Shuffle)
        assertEquals(Player.REPEAT_MODE_OFF, queue.repeat)
        assertFalse(queue.shuffle)
        manager.stop()
        assertEquals(Player.REPEAT_MODE_ALL, queue.repeat)
        assertTrue(queue.shuffle)
    }

    @Test fun switchingBooksDiscardsPreviousRequestAndRestoresMusicMode() = runBlocking {
        val oldStarted = CompletableDeferred<Unit>()
        val oldResponse = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100)).apply { repeat = Player.REPEAT_MODE_ONE; shuffle = true }
        val manager = manager(queue, this) { id, p ->
            if (id == fixture) { oldStarted.complete(Unit); oldResponse.await() }
            else KwBookApi.BookChapters(page(p).items.map { otherBook(it) }, true, page = p)
        }
        manager.start(fixture)
        oldStarted.await()
        assertEquals(Player.REPEAT_MODE_OFF, queue.repeat)
        assertFalse(queue.shuffle)
        queue.replace(otherBook(chapter(100)))
        manager.start(BookAlbumRef("kw", "other"))
        oldResponse.complete(page(2))
        await { queue.items.size == 101 }
        assertEquals((100..200).map { otherBook(chapter(it)).audioUid }, queue.items.map { it.mediaId })
        manager.stop()
        assertEquals(Player.REPEAT_MODE_ONE, queue.repeat)
        assertTrue(queue.shuffle)
    }

    @Test fun failureKeepsBookAndRetriesOnlyWhenRequested() = runBlocking {
        var calls = 0
        val errors = mutableListOf<String>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this, errors) { _, p ->
            calls++
            if (calls == 1) error("暂时离线")
            page(p)
        }
        manager.start(fixture)
        await { errors.size == 1 }
        repeat(100) { manager.check() }
        assertEquals(1, calls)
        assertEquals(fixture, manager.album)
        assertEquals(1, queue.items.size)
        manager.retry()
        await { queue.items.size == 101 }
        assertEquals(2, calls)
        manager.stop()
    }

    @Test fun clearQueueCancelsInFlightPages() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<KwBookApi.BookChapters>()
        val queue = Queue(chapter(100))
        val manager = manager(queue, this) { _, _ -> started.complete(Unit); response.await() }
        manager.start(fixture)
        started.await()
        queue.items.clear()
        manager.check()
        response.complete(page(2))
        delay(30)
        assertNull(manager.album)
        assertTrue(queue.items.isEmpty())
    }

    private fun manager(
        queue: Queue,
        scope: CoroutineScope,
        errors: MutableList<String> = mutableListOf(),
        load: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters,
    ) = BookPlaybackQueue(
        queue.player, scope, TrackRegistry::get, { MediaItem.Builder().setMediaId(it.audioUid).build() },
        { album, page, _, _ -> load(album, page) }, {}, { errors += it },
    )

    private suspend fun await(condition: () -> Boolean) = withTimeout(3_000) {
        while (!condition()) delay(5)
    }

    private fun otherBook(song: OnlineSong) = OnlineSong(JSONObject(song.raw.toString())
        .put("albumId", "other").put("songmid", "other_${song.songmid}"))

    private class Queue(vararg songs: OnlineSong) {
        val items = mutableListOf<MediaItem>()
        var index = 0
        var state = Player.STATE_READY
        var playWhenReady = true
        var repeat = Player.REPEAT_MODE_ALL
        var shuffle = false
        init { replace(*songs) }
        fun replace(vararg songs: OnlineSong) {
            items.clear()
            songs.forEach {
                TrackRegistry.register(UiTrack.fromOnline(it))
                items += MediaItem.Builder().setMediaId(it.audioUid).build()
            }
            index = 0
        }
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> items.size
                "getCurrentMediaItemIndex" -> index
                "getCurrentMediaItem" -> items.getOrNull(index)
                "getMediaItemAt" -> items[args!![0] as Int]
                "getPlaybackState" -> state
                "getPlayWhenReady" -> playWhenReady
                "getRepeatMode" -> repeat
                "setRepeatMode" -> { repeat = args!![0] as Int; null }
                "getShuffleModeEnabled" -> shuffle
                "setShuffleModeEnabled" -> { shuffle = args!![0] as Boolean; null }
                "hasNextMediaItem" -> index < items.lastIndex
                "seekToDefaultPosition" -> { index = args!![0] as Int; state = Player.STATE_READY; null }
                "addMediaItems" -> { @Suppress("UNCHECKED_CAST") items.addAll(args!![0] as List<MediaItem>); null }
                else -> error("Unexpected playback command ${method.name}")
            }
        } as Player
    }

    private fun page(number: Int) = KwBookApi.BookChapters(
        ((number - 1) * 100 + 1..number * 100).map { chapter(it) }, true, page = number,
    )

    private fun terminalPage(number: Int, last: Int) = KwBookApi.BookChapters(
        ((number - 1) * 100 + 1..last).map { chapter(it, end = it == last, more = false) },
        false, metadata = KwBookApi.BookMetadata(total = last), page = number,
    )

    private fun chapter(number: Int, end: Boolean = number % 100 == 0, more: Boolean = true) = OnlineSong(
        JSONObject().put("source", "kw").put("songmid", "chapter_$number").put("name", "章节 $number")
            .put("albumId", "fixture").put("isBookChapter", true)
            .put("bookPage", (number - 1) / 100 + 1).put("bookPageEnd", end).put("bookHasMore", more),
    )
}
