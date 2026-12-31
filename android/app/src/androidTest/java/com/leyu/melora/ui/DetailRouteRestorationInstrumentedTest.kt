package com.leyu.melora.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.CachedPlaylistPage
import com.leyu.melora.playback.sdk.FeaturedPlaylistsSnapshot
import com.leyu.melora.playback.sdk.FeaturedQuery
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.dailyRecommendationCacheKey
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.common.findPlaylistDetail
import com.leyu.melora.ui.common.playlistDetailSaver
import com.leyu.melora.ui.discover.DiscoverScreen
import com.leyu.melora.ui.discover.MILLION_PLAYLISTS_CACHE_KEY
import com.leyu.melora.ui.discover.MillionPlaylistsSnapshot
import com.leyu.melora.ui.leaderboard.LeaderboardScreen
import com.leyu.melora.ui.my.MyLibraryScreen
import com.leyu.melora.ui.playlist.PlaylistsScreen
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import com.leyu.melora.ui.search.searchHotPlaylistKey
import com.leyu.melora.ui.search.searchIntentKey
import com.leyu.melora.ui.search.searchRecommendationKey
import com.leyu.melora.ui.theme.MeloraTheme
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailRouteRestorationInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val restoration = StateRestorationTester(compose)
    private val mounted = mutableStateOf(false)
    private val previousCache = linkedMapOf<String, Any?>()
    private val previousSearchPlatform = MeloraSettings.searchPlatform.value
    private val previousBoardPlatform = MeloraSettings.leaderboardPlatform.value
    private val previousPlaylistPlatform = MeloraSettings.playlistPlatform.value
    private val previousPlaylistTag = MeloraSettings.playlistTagId.value
    private val previousPlaylists = UserLibrary.playlists.value
    private val previousFavorites = UserLibrary.favoritePlaylists.value
    private val id = "route-${System.nanoTime()}"
    private val song = OnlineSong(JSONObject()
        .put("source", "kw").put("songmid", id).put("name", "详情示例单曲").put("singer", "测试歌手"))
    private val songPage = SongPage(listOf(song), total = 1, page = 1, allPage = 1)
    private val playlist = OnlinePlaylist(JSONObject()
        .put("source", "kw").put("id", id).put("name", "详情示例歌单").put("total", 1)
        .put("play_num", 1_500_000L))
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val verticalList get() = compose.onNode(
        hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
    )

    @After fun cleanup() {
        if (mounted.value) {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
        }
        for ((key, value) in previousCache) {
            if (value == null) OnlineCache.clear(key) else OnlineCache.put(key, value)
        }
        MeloraSettings.searchPlatform.value = previousSearchPlatform
        MeloraSettings.leaderboardPlatform.value = previousBoardPlatform
        MeloraSettings.playlistPlatform.value = previousPlaylistPlatform
        MeloraSettings.playlistTagId.value = previousPlaylistTag
        UserLibrary.playlists.value = previousPlaylists
        UserLibrary.favoritePlaylists.value = previousFavorites
    }

    @Test fun savedPlaylistDetailsContainIdentityAndNoArtworkOrEntries() {
        val book = OnlinePlaylist(JSONObject()
            .put("source", "tx").put("id", "$id-audio-album").put("kind", "book").put("name", "听书样本")
            .put("img", "content://cover/hidden").put("description", "后续页简介").put("list", listOf("不保存这一行")))
        val sameIdMusic = OnlinePlaylist(JSONObject()
            .put("source", book.source).put("id", book.id).put("name", "同 ID 音乐歌单"))
        val sameIdOtherPlatform = OnlinePlaylist(JSONObject(book.raw.toString()).put("source", "kw"))
        val saver = playlistDetailSaver { target -> listOf(sameIdMusic, sameIdOtherPlatform, book).findPlaylistDetail(target) }
        val payload = savePlaylistDetail(book, saver)
        assertFalse(payload.contains("content://"))
        assertFalse(payload.contains("后续页简介"))
        assertFalse(payload.contains("不保存这一行"))
        assertSame(book, saver.restore(payload))
        val paginated = playlistDetailSaver { null }.restore(payload)
        assertEquals(book.img, paginated?.img)
        assertEquals(book.description, paginated?.description)
        assertFalse(checkNotNull(paginated).raw.has("list"))
        OnlineCache.clear("playlistHeader.tx.true.${book.id}")
        val uncached = playlistDetailSaver { null }.restore(payload)
        assertEquals("tx", uncached?.source)
        assertEquals(book.id, uncached?.id)
        assertTrue(uncached?.isBookAlbum == true)
        assertNull(uncached?.img)
        assertNull(saver.restore("""{"kind":"playlist","id":"$id","name":"缺少平台"}"""))
    }

    @Test fun paginatedSearchDetailFillsMissingArtworkAndDescriptionFromTheSelectedPlaylist() {
        val selectedOnSecondPage = OnlinePlaylist(JSONObject(playlist.raw.toString())
            .put("img", "content://cover/page-two")
            .put("description", "第二页完整简介"))
        val recommendation = OnlinePlaylist(JSONObject(playlist.raw.toString())
            .put("name", "同一歌单的推荐名称")
            .put("description", JSONObject.NULL))
        val selectedJson = selectedOnSecondPage.raw.toString()
        val recommendationJson = recommendation.raw.toString()
        val saver = playlistDetailSaver { target -> listOf(recommendation).findPlaylistDetail(target) }

        val saved = savePlaylistDetail(selectedOnSecondPage, saver)
        val restored = checkNotNull(saver.restore(saved))

        assertEquals(recommendation.name, restored.name)
        assertEquals(selectedOnSecondPage.img, restored.img)
        // 搜索重新返回稀疏的同一条记录时，不能再丢掉刚恢复的详情头部。
        val refreshed = checkNotNull(listOf(recommendation).findPlaylistDetail(restored))
        assertEquals(selectedOnSecondPage.img, refreshed.img)
        assertEquals(selectedOnSecondPage.description, refreshed.description)
        assertEquals(selectedOnSecondPage.description, restored.description)
        assertEquals(selectedJson, selectedOnSecondPage.raw.toString())
        assertEquals(recommendationJson, recommendation.raw.toString())
    }

    @Test fun restoredHeaderKeepsCurrentNonEmptyFieldsAndOnlyFillsTheMissingOne() {
        val previouslySelected = OnlinePlaylist(JSONObject(playlist.raw.toString())
            .put("img", "content://cover/old")
            .put("description", "旧简介"))
        val saved = savePlaylistDetail(previouslySelected)
        val updatedArtwork = OnlinePlaylist(JSONObject(playlist.raw.toString()).put("img", "content://cover/new"))
        val updatedDescription = OnlinePlaylist(JSONObject(playlist.raw.toString()).put("description", "新的简介"))

        val restoredArtwork = checkNotNull(playlistDetailSaver { updatedArtwork }.restore(saved))
        val restoredDescription = checkNotNull(playlistDetailSaver { updatedDescription }.restore(saved))

        assertEquals(updatedArtwork.img, restoredArtwork.img)
        assertEquals(previouslySelected.description, restoredArtwork.description)
        assertEquals(previouslySelected.img, restoredDescription.img)
        assertEquals(updatedDescription.description, restoredDescription.description)
    }

    @Test fun restoredHeaderRejectsTheSameIdFromAnotherPlatformOrType() {
        val selected = OnlinePlaylist(JSONObject(playlist.raw.toString())
            .put("img", "content://cover/selected")
            .put("description", "原始歌单"))
        val otherSource = OnlinePlaylist(JSONObject(selected.raw.toString())
            .put("source", "tx").put("description", "另一平台介绍"))
        val otherKind = OnlinePlaylist(JSONObject(selected.raw.toString())
            .put("kind", "book").put("description", "有声书介绍"))
        val saved = savePlaylistDetail(selected)
        savePlaylistDetail(otherSource)
        savePlaylistDetail(otherKind)

        for (different in listOf(otherSource, otherKind)) {
            val restored = checkNotNull(playlistDetailSaver { different }.restore(saved))
            assertEquals(selected.source, restored.source)
            assertEquals(selected.isBookAlbum, restored.isBookAlbum)
            assertEquals(selected.img, restored.img)
            assertEquals(selected.description, restored.description)
        }
    }

    @Test fun discoverNewSongsRestoresRecommendationAndReturnsToDiscover() {
        seedDiscover()
        show { DiscoverScreen() }
        openText("新歌推荐")
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNodeWithText("新歌推荐"))
    }

    @Test fun discoverRoamOpensItsListAndReturnsToTheSameShortcut() {
        seedDiscover()
        put("discover.home.guess", List(Recommender.ROAM_BATCH) { i ->
            OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-$i")
                .put("name", "漫游歌曲 $i").put("singer", "歌手 $i"))
        })
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val summary = compose.onNodeWithText(context.getString(R.string.recommendation_roam_summary))
        val start = compose.onNodeWithText(context.getString(R.string.recommendation_roam_start))
        show { DiscoverScreen() }
        val entry = compose.onNodeWithTag("discover-private-mix")
        val initial = compose.awaitStable(entry)
        summary.assertDoesNotExist()
        entry.performClick()
        compose.awaitStable(summary)
        start.assertIsEnabled()
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(summary)
        start.assertIsEnabled()
        goBack()
        assertEquals(initial, compose.awaitStable(entry))
        summary.assertDoesNotExist()
    }

    @Test fun discoverFeaturedPlaylistRestoresItsDetail() {
        seedDiscover()
        seedPlaylist()
        show { DiscoverScreen() }
        revealDiscoverContent(hasTestTag("discover-playlists"))
        openText(playlist.name)
        restoreAndAssertSong()
    }

    @Test fun discoverMoreSharesFeaturedPlaylistsAndRestoresBothLevels() {
        val items = featuredPlaylists()
        val tabs = mutableListOf<Int>()
        val title = context.getString(R.string.featured_playlists_title)
        val more = context.getString(R.string.featured_playlists_more)
        val shuffle = context.getString(R.string.featured_playlists_shuffle)
        seedDiscover()
        put(Recommender.DISCOVER_PLAYLISTS_KEY, FeaturedPlaylistsSnapshot(items, page = 1, hasMore = false))
        seedPlaylist()
        show { DiscoverScreen(onNavigateToTab = { tabs += it }) }

        val shelf = compose.onNodeWithTag("discover-playlists")
        val moreAction = hasText(more) and hasClickAction()
        revealDiscoverContent(moreAction)
        val moreButton = compose.onNode(moreAction)
        val homePosition = compose.awaitStable(moreButton)
        for (item in items.take(6)) {
            val card = compose.onNode(hasText(item.name) and hasAnyAncestor(hasTestTag("discover-playlists")))
            if (!card.isDisplayed()) shelf.performScrollToNode(hasText(item.name))
            card.assertIsDisplayed()
        }
        compose.onNodeWithText(playlist.name).assertDoesNotExist()
        moreButton.performClick()

        val shuffleButton = compose.onNodeWithText(shuffle)
        compose.awaitStable(shuffleButton)
        compose.onNodeWithText(title).assertIsDisplayed()
        shelf.assertDoesNotExist()
        compose.runOnIdle { assertTrue(tabs.isEmpty()) }
        for (item in items.take(7)) {
            val card = compose.onNode(hasText(item.name) and hasClickAction())
            if (!card.isDisplayed()) verticalList.performScrollToNode(hasText(item.name))
            card.assertIsDisplayed()
        }
        val nextCard = compose.onNode(hasText(playlist.name) and hasClickAction())
        val morePosition = compose.awaitStable(nextCard)
        nextCard.performClick()
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(shuffleButton)
        assertEquals(morePosition.top, compose.awaitStable(nextCard).top, 1f)
        goBack()
        assertEquals(homePosition.top, compose.awaitStable(moreButton).top, 1f)
        compose.onNodeWithText(shuffle).assertDoesNotExist()
        revealDiscoverContent(hasText("歌单广场"))
        openText("歌单广场")
        compose.runOnIdle { assertEquals(listOf(3), tabs) }
    }

    @Test fun discoverShuffleSharesTheNewHomeShelfInEInkMode() {
        val ink = MeloraSettings.eInkMode.value
        val items = featuredPlaylists()
        try {
            MeloraSettings.eInkMode.value = true
            seedDiscover()
            val snapshot = FeaturedPlaylistsSnapshot(items.take(6), 1, true, items.drop(6))
            put(Recommender.DISCOVER_PLAYLISTS_KEY, snapshot)
            val loaded = runBlocking { Recommender.moreDiscoverPlaylists(context, snapshot) }
            assertEquals(items, loaded.items)
            assertFalse(loaded.hasMore)
            show { DiscoverScreen() }
            val more = context.getString(R.string.featured_playlists_more)
            revealDiscoverContent(hasText(more) and hasClickAction())
            openText(more)
            openText(context.getString(R.string.featured_playlists_shuffle))
            compose.waitUntil(5_000) { Recommender.peekDiscoverPlaylists()?.items?.firstOrNull() == playlist }
            goBack()
            compose.awaitStable(compose.onNodeWithText(more))
            compose.onNode(hasText(playlist.name) and hasAnyAncestor(hasTestTag("discover-playlists"))).assertIsDisplayed()
            compose.onNodeWithText(items.first().name).assertDoesNotExist()
        } finally {
            MeloraSettings.eInkMode.value = ink
        }
    }

    @Test fun discoverMoreResumesAfterTwoFilteredPagesAndStopsAtTheLastOne() {
        seedDiscover()
        val query = FeaturedQuery("kw", keyword = id, page = 2, total = 4)
        put(Recommender.DISCOVER_PLAYLISTS_KEY, FeaturedPlaylistsSnapshot(
            listOf(playlist), page = 1, hasMore = true, queries = listOf(query),
        ))
        val last = "末页新歌单"
        for (page in 2..4) {
            val name = if (page == 4) last else "${playlist.name}第${page}期"
            val row = OnlinePlaylist(JSONObject(playlist.raw.toString()).put("id", "$id-$page").put("name", name))
            put("recommend.base.featured.kw\u001f$id\u001f$page", PlaylistPage(listOf(row), 4, page, pageSize = 1))
        }
        show { DiscoverScreen() }
        val more = context.getString(R.string.featured_playlists_more)
        val footer = context.getString(R.string.catalog_load_more)
        val retry = context.getString(R.string.catalog_retry)
        revealDiscoverContent(hasText(more) and hasClickAction())
        openText(more)
        openText(footer)
        compose.awaitStable(compose.onNodeWithText(retry))
        assertEquals(4, Recommender.peekDiscoverPlaylists()?.queries?.single()?.page)
        verticalList.performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText(last))
        compose.onNodeWithText(footer).assertDoesNotExist()
        compose.onNodeWithText(retry).assertDoesNotExist()
        assertFalse(requireNotNull(Recommender.peekDiscoverPlaylists()).hasMore)
    }

    @Test fun discoverMoreCanHideWhileRefreshingAndRefillsTheHomeShelf() {
        val items = featuredPlaylists()
        val first = items.first()
        val prefs = context.getSharedPreferences("discover_playlists", Context.MODE_PRIVATE)
        val previousHidden = prefs.getStringSet("hidden", null)?.toSet()
        val key = Recommender.DISCOVER_PLAYLISTS_KEY
        val refreshed = FeaturedPlaylistsSnapshot(items, page = 1, hasMore = false)
        val release = CompletableDeferred<Unit>()
        seedDiscover()
        put(key, refreshed.copy(day = refreshed.day - 1))
        val refresh = CoroutineScope(Dispatchers.Default).async {
            OnlineCache.refresh(key, -1L) {
                release.await()
                refreshed
            }
        }
        try {
            compose.waitUntil(5_000) { OnlineCache.pendingRefresh<FeaturedPlaylistsSnapshot>(key) != null }
            show { DiscoverScreen() }
            val more = context.getString(R.string.featured_playlists_more)
            revealDiscoverContent(hasText(more) and hasClickAction())
            openText(more)
            val card = compose.onNode(hasText(first.name) and hasClickAction())
            compose.awaitStable(card)
            val shuffle = compose.onNodeWithText(context.getString(R.string.featured_playlists_shuffle))
            shuffle.assertIsNotEnabled()
            card.performSemanticsAction(SemanticsActions.OnLongClick)
            val hide = context.getString(R.string.featured_playlist_hide)
            openText(hide)
            assertFalse(refresh.isCompleted)
            release.complete(Unit)
            compose.waitUntil(5_000) {
                Recommender.peekDiscoverPlaylists()?.items?.none { it.id == first.id && it.source == first.source } == true
            }
            compose.awaitStable(shuffle)
            shuffle.assertIsEnabled()
            compose.onNodeWithText(hide).assertDoesNotExist()
            card.assertDoesNotExist()
            assertTrue("${first.source}:${first.id}" in prefs.getStringSet("hidden", emptySet()).orEmpty())

            goBack()
            compose.awaitStable(compose.onNodeWithText(more))
            val shelf = compose.onNodeWithTag("discover-playlists")
            val replacement = compose.onNode(hasText(playlist.name) and hasAnyAncestor(hasTestTag("discover-playlists")))
            if (!replacement.isDisplayed()) shelf.performScrollToNode(hasText(playlist.name))
            replacement.assertIsDisplayed()
            compose.onNodeWithText(first.name).assertDoesNotExist()
        } finally {
            try {
                // 先卸载页面，避免断言失败时排队的隐藏操作在恢复偏好后执行。
                if (mounted.value) compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            } finally {
                release.complete(Unit)
                try {
                    runBlocking { withTimeout(5_000) { refresh.join() } }
                } finally {
                    val edit = prefs.edit()
                    if (previousHidden == null) edit.remove("hidden") else edit.putStringSet("hidden", previousHidden)
                    assertTrue(edit.commit())
                }
            }
        }
    }

    @Test fun discoverAudiobooksRefillSixSlotsAfterFilteringAnUnavailableBook() {
        val books = List(8) { index ->
            OnlinePlaylist(JSONObject().put("id", "book_album_$id-$index")
                .put("kind", "book").put("source", "kw").put("name", "听书候选 ${index + 1}"))
        }
        seedDiscover()
        put("discover.home.books", books)
        try {
            runBlocking {
                val failure = runCatching {
                    KwBookAvailability.load("$id-0") { throw KwBookUnavailableException(restricted = false) }
                }.exceptionOrNull()
                assertTrue(failure is KwBookUnavailableException)
            }
            show { DiscoverScreen() }
            revealDiscoverContent(hasText("精选听书专区"))
            compose.awaitStable(compose.onNodeWithText("精选听书专区"))
            for (book in books.drop(1).take(6)) compose.onNodeWithText(book.name).assertExists()
            compose.onNodeWithText(books.first().name).assertDoesNotExist()
            compose.onNodeWithText(books.last().name).assertDoesNotExist()
        } finally {
            KwBookAvailability.clear()
        }
    }

    @Test fun discoverMillionPlaylistRestoresBothLevelsInOrder() {
        seedDiscover()
        seedPlaylist()
        put(MILLION_PLAYLISTS_CACHE_KEY, MillionPlaylistsSnapshot(listOf(playlist), page = 1, hasMore = false))
        show { DiscoverScreen() }
        openText("百万热播")
        openText(playlist.name)
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNodeWithText("真实播放量 ≥ 100 万的平台歌单"))
        goBack()
        compose.awaitStable(compose.onNodeWithText("新歌推荐"))
    }

    @Test fun playlistCatalogRestoresTheSelectedPlaylist() {
        seedPlaylist()
        MeloraSettings.playlistPlatform.value = "kw"
        MeloraSettings.playlistTagId.value = id
        // 独立筛选键，避免向正常歌单分类写入测试目录。
        put("playlists.kw.hot.$id", CachedPlaylistPage(listOf(playlist), page = 1, hasMore = false, total = 1))
        show { PlaylistsScreen(loadPage = { _, _, _, _, _ -> error("应从测试缓存打开歌单列表") }) }
        openText(playlist.name)
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNode(hasText(playlist.name) and hasClickAction()))
    }

    @Test fun playlistSearchRestoresItsDetailAndReturnsToPlaylistCategory() {
        seedPlaylist()
        MeloraSettings.searchPlatform.value = "kw"
        put(searchHotPlaylistKey("kw"), listOf(playlist))
        put(
            searchRecommendationKey(SearchCategory.Playlist, "kw", searchIntentKey(UserLibrary.searchHistory.value)),
            listOf(OnlinePlaylist(JSONObject(playlist.raw.toString()).put("id", "$id-other").put("name", "不同推荐歌单"))),
        )
        show { SearchScreen(SearchCategory.Playlist, onCategoryChange = {}, navigationIcon = {}) }
        openText(playlist.name)
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNode(hasText(playlist.name) and hasClickAction()))
    }

    @Test fun boardDetailRestoresSourceAndBoardIdentity() {
        val board = BoardItem(id = id, bangid = id, name = "详情示例榜单")
        MeloraSettings.leaderboardPlatform.value = "tx"
        put("boards.tx", listOf(board))
        put("boardSongsPage.tx.$id", songPage)
        show { LeaderboardScreen() }
        openText(board.name)
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNode(hasText(board.name) and hasClickAction()))
    }

    @Test fun ownedPlaylistRestoresCurrentSongsAndReturnsToOwnedPlaylists() {
        val owned = UserLibrary.UserPlaylist(id, "自建样本歌单", listOf(song))
        UserLibrary.playlists.value = listOf(owned)
        show { MyLibraryScreen() }
        openOwnedPlaylists()
        openText(owned.name)
        awaitSong()
        val edited = OnlineSong(JSONObject(song.raw.toString()).put("name", "修改后的单曲"))
        compose.runOnIdle { UserLibrary.playlists.value = listOf(owned.copy(songs = listOf(edited))) }
        restoration.emulateSavedInstanceStateRestore()
        awaitSong(edited.name)
        goBack()
        compose.awaitStable(compose.onNode(hasText(owned.name) and hasClickAction()))
        compose.onNodeWithTag("library-shortcuts").assertDoesNotExist()
    }

    @Test fun favoritePlaylistDetailRestoresAndReturnsToTheFavoritePlaylistTab() {
        seedPlaylist()
        UserLibrary.favoritePlaylists.value = listOf(playlist)
        show { MyLibraryScreen() }
        val shortcut = compose.onNode(hasText("收藏") and hasAnyAncestor(hasTestTag("library-shortcuts")))
        compose.awaitStable(shortcut)
        shortcut.performClick()
        val tab = compose.onNode(hasText("歌单 1") and hasAnyAncestor(hasTestTag("favorite-tabs")))
        compose.awaitStable(tab)
        tab.performClick().assertIsSelected()
        openText(playlist.name)
        restoreAndAssertSong()
        goBack()
        compose.awaitStable(compose.onNode(hasText(playlist.name) and hasClickAction()))
        tab.assertIsDisplayed().assertIsSelected()
    }

    @Test fun ownedPlaylistMissingDuringRestoreReturnsToItsParent() {
        val owned = UserLibrary.UserPlaylist(id, "被移除的自建歌单", listOf(song))
        UserLibrary.playlists.value = listOf(owned)
        show { MyLibraryScreen() }
        openOwnedPlaylists()
        openText(owned.name)
        awaitSong()
        compose.runOnIdle { UserLibrary.playlists.value = emptyList() }
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(compose.onNodeWithText("自建歌单"))
        compose.onNodeWithText(song.name).assertDoesNotExist()
        compose.onNodeWithTag("library-shortcuts").assertDoesNotExist()
    }

    private fun show(content: @Composable () -> Unit) {
        mounted.value = true
        restoration.setContent {
            MeloraTheme {
                SongListStateProvider { if (mounted.value) content() }
            }
        }
    }

    private fun seedDiscover() {
        put(dailyRecommendationCacheKey(LocalDate.now().toEpochDay()), listOf(song))
        put("discover.home.guess", listOf(song))
        put(Recommender.DISCOVER_NEW_SONGS_KEY, listOf(song))
        put(Recommender.DISCOVER_PLAYLISTS_KEY, FeaturedPlaylistsSnapshot(listOf(playlist), page = 1, hasMore = false))
        put("discover.home.books", listOf(OnlinePlaylist(JSONObject()
            .put("source", "kw").put("id", "book_album_881").put("name", "示例小说").put("kind", "book"))))
    }

    private fun featuredPlaylists(): List<OnlinePlaylist> = List(12) { index ->
        if (index == 6) playlist else OnlinePlaylist(JSONObject(playlist.raw.toString())
            .put("id", "$id-$index").put("name", "精选歌单样本 ${index + 1}"))
    }

    private fun seedPlaylist() {
        put(OnlineRepository.playlistEntryPageKey(playlist), songPage)
        put("playlistDetail.${playlist.source}.${playlist.id}", songPage)
    }

    private fun savePlaylistDetail(
        playlist: OnlinePlaylist,
        saver: Saver<OnlinePlaylist?, String> = playlistDetailSaver { null },
    ): String {
        val cacheKey = "playlistHeader.${playlist.source}.${playlist.isBookAlbum}.${playlist.id}"
        if (cacheKey !in previousCache) previousCache[cacheKey] = OnlineCache.peek<Any>(cacheKey)
        return checkNotNull(with(saver) { SaverScope { it is String }.save(playlist) })
    }

    private fun put(key: String, value: Any) {
        if (key !in previousCache) previousCache[key] = OnlineCache.peek<Any>(key)
        OnlineCache.put(key, value)
    }

    private fun openText(label: String) {
        val node = compose.onNode(hasText(label) and hasClickAction())
        compose.awaitStable(node)
        node.performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun revealDiscoverContent(matcher: SemanticsMatcher) {
        if (!compose.onNode(matcher).isDisplayed()) verticalList.performScrollToNode(matcher)
    }

    private fun goBack() {
        val back = compose.onNodeWithContentDescription("返回")
        compose.awaitStable(back)
        back.performClick()
    }

    private fun awaitSong(title: String = song.name) {
        val node = compose.onNodeWithText(title)
        compose.awaitStable(node)
        node.assertIsDisplayed()
    }

    private fun restoreAndAssertSong() {
        awaitSong()
        restoration.emulateSavedInstanceStateRestore()
        awaitSong()
    }

    private fun openOwnedPlaylists() {
        val node = compose.onNode(hasText("自建歌单") and hasAnyAncestor(hasTestTag("library-shortcuts")))
        compose.awaitStable(node)
        node.performClick()
    }
}
