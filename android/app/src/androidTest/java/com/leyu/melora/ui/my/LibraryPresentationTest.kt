package com.leyu.melora.ui.my

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import com.leyu.melora.R
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.Id3Writer
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.MusicTaste
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bindLocalMediaIndex
import com.leyu.melora.playback.readLibraryFixture
import com.leyu.melora.playback.toJson
import com.leyu.melora.playback.withLibraryDatabase
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.CoverImageCacheInstrumentedTest.ImageServer
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class LibraryPresentationTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = object : MotionDurationScale {
        override val scaleFactor = 1f
    }))
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "library-cards-${System.nanoTime()}"
    private val prefs = context.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
    private val originalEnabled = MeloraSettings.rememberProgress.value
    private val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-song")
        .put("name", "测试歌曲").put("singer", "测试歌手"))
    private val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-chapter")
        .put("albumId", id).put("albumName", "测试有声专辑").put("name", "第26集")
        .put("singer", "作者甲 / 主播乙").put("isBookChapter", true).put("bookOrdinal", 26).put("bookTotal", 100))
    private val playlist = UserLibrary.RecentContainer("playlist", "$id-list", "测试歌单", null, "kw", "$id-list", 1L)
    // 旧记录没有artist，需从已保存断点的章节元数据恢复作者。
    private val book = UserLibrary.RecentContainer("book", "book_album_$id", "测试有声专辑", null, "kw", id, 2L)

    @After fun cleanup() {
        MeloraSettings.rememberProgress.value = originalEnabled
        prefs.edit().apply { prefs.all.keys.filter { it.contains(id) }.forEach(::remove) }.commit()
    }

    private fun showRecents(programs: List<OnlineSong> = emptyList()) {
        compose.setContent {
            MeloraTheme { SongListStateProvider {
                RecentsPage(listOf(song) + programs, listOf(playlist, book), {}, {}, {}, {})
            } }
        }
        compose.awaitStable("recent-tab-list")
    }

    @Test fun homeSeparatesBookFavoritesAndShowsPlayActionsOnlyForRecentMusic() {
        val previousRecents = UserLibrary.recents.value
        val previousContainers = UserLibrary.recentContainers.value
        val previousCollections = UserLibrary.favoritePlaylists.value
        val visible = androidx.compose.runtime.mutableStateOf(true)
        try {
            UserLibrary.recents.value = listOf(chapter)
            UserLibrary.recentContainers.value = emptyList()
            UserLibrary.favoritePlaylists.value = listOf(playlistFromContainer(playlist), playlistFromContainer(book))
            compose.setContent {
                if (visible.value) MeloraTheme { SongListStateProvider { MyLibraryScreen() } }
            }
            compose.awaitStable("library-shortcuts")
            compose.onNodeWithTag("library-recent-songs").assertDoesNotExist()
            compose.onNodeWithContentDescription("随机播放最近单曲").assertDoesNotExist()
            compose.runOnIdle { UserLibrary.recents.value = listOf(chapter, song) }
            compose.awaitStable("library-recent-songs")
            compose.onNodeWithContentDescription("随机播放最近单曲").assertIsDisplayed()
            val recentCard = hasTestTag("library-recent-songs")
            compose.onNode(hasText("1 首") and recentCard).assertIsDisplayed()
            compose.onNode(hasContentDescription("播放全部") and hasAnyAncestor(recentCard)).assertHasClickAction()
            val recentShortcut = compose.onNode(hasText("最近") and hasAnyAncestor(hasTestTag("library-shortcuts")))
            val stateDescription = recentShortcut.assertHasClickAction().fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            assertTrue(stateDescription.contains("2"))
            compose.onNodeWithText("全部 2").performClick()
            val recentTab = compose.onNode(hasText("全部 2") and hasAnyAncestor(hasTestTag("recent-tabs")))
            compose.awaitStable(recentTab)
            recentTab.assertIsSelected()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.awaitStable(compose.onNodeWithText("我的列表"))
            for ((tag, expectedTab) in listOf("library-playlists" to "歌单 1", "library-books" to "听书 1")) {
                val section = hasAnyAncestor(hasTestTag(tag))
                val header = compose.onNode(hasText("收藏" + expectedTab.substringBefore(" ")) and section)
                compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .performScrollToNode(hasTestTag(tag))
                compose.awaitStable(header)
                compose.onNode(hasText("更多") and section).assertDoesNotExist()
                if (tag == "library-books") {
                    compose.onNode(hasContentDescription("播放") and section).assertHasClickAction()
                }
                header.assertHasClickAction().performClick()
                compose.awaitStable(compose.onNodeWithText(expectedTab))
                compose.onNodeWithText(expectedTab).assertIsSelected()
                compose.onNodeWithContentDescription("返回").performClick()
                compose.awaitStable(compose.onNodeWithText("我的列表"))
            }
            compose.runOnIdle {
                UserLibrary.favoritePlaylists.value = (1..4).map {
                    playlistFromContainer(playlist.copy(id = "$id-$it", name = "列表$it"))
                }
            }
            val section = hasAnyAncestor(hasTestTag("library-playlists"))
            val more = compose.onNode(hasText("更多") and section)
            compose.awaitStable(more)
            compose.onNode(hasText("列表3") and section).assertExists()
            compose.onNode(hasText("列表4") and section).assertDoesNotExist()
            more.performScrollTo().performClick()
            compose.awaitStable(compose.onNodeWithText("歌单 4"))
            compose.onNodeWithText("歌单 4").assertIsSelected()
        } finally {
            compose.runOnIdle {
                visible.value = false
                UserLibrary.recents.value = previousRecents
                UserLibrary.recentContainers.value = previousContainers
                UserLibrary.favoritePlaylists.value = previousCollections
            }
        }
    }

    @Test fun homeAdaptsCollectionColumnsToPaneWidthAndRedistributesAfterRemoval() {
        val previousRecents = UserLibrary.recents.value
        val previousContainers = UserLibrary.recentContainers.value
        val previousFavorites = UserLibrary.favoritePlaylists.value
        val visible = mutableStateOf(true)
        val paneWidth = mutableIntStateOf(360)
        val savedBook = playlistFromContainer(book)
        try {
            UserLibrary.recents.value = emptyList()
            UserLibrary.recentContainers.value = emptyList()
            UserLibrary.favoritePlaylists.value = listOf(playlistFromContainer(playlist), savedBook)
            compose.setContent {
                if (visible.value) BoxWithConstraints(Modifier.fillMaxSize()) {
                    val width = paneWidth.intValue
                    val density = minOf(constraints.maxWidth / width.toFloat(), constraints.maxHeight / 920f)
                    CompositionLocalProvider(LocalDensity provides Density(density)) {
                        MeloraTheme { SongListStateProvider {
                            Box(Modifier.size(width.dp, 920.dp)) { MyLibraryScreen() }
                        } }
                    }
                }
            }
            val created = compose.onNodeWithTag("library-created")
            val saved = compose.onNodeWithTag("library-playlists")
            val books = compose.onNodeWithTag("library-books")
            compose.awaitStable(books)
            val (phoneCreated, phoneSaved, phoneBooks) = compose.boundsInSameFrame(created, saved, books)
            assertEquals(phoneCreated.left, phoneSaved.left, 1f)
            assertEquals(phoneCreated.left, phoneBooks.left, 1f)
            assertTrue(phoneCreated.bottom <= phoneSaved.top && phoneSaved.bottom <= phoneBooks.top)

            compose.runOnIdle { paneWidth.intValue = 752 }
            compose.awaitStable(books)
            val (portraitCreated, portraitSaved, portraitBooks) = compose.boundsInSameFrame(created, saved, books)
            assertEquals(portraitCreated.top, portraitSaved.top, 1f)
            assertTrue(portraitCreated.right < portraitSaved.left)
            assertEquals(portraitCreated.left, portraitBooks.left, 1f)
            assertEquals(portraitSaved.right, portraitBooks.right, 1f)
            assertTrue(maxOf(portraitCreated.bottom, portraitSaved.bottom) <= portraitBooks.top)

            compose.runOnIdle { paneWidth.intValue = 1032 }
            compose.awaitStable(books)
            val (wideCreated, wideSaved, wideBooks) = compose.boundsInSameFrame(created, saved, books)
            assertEquals(wideCreated.top, wideSaved.top, 1f)
            assertEquals(wideCreated.top, wideBooks.top, 1f)
            assertTrue(wideCreated.right < wideSaved.left && wideSaved.right < wideBooks.left)

            compose.runOnIdle { UserLibrary.favoritePlaylists.value = listOf(savedBook) }
            compose.awaitStable(books)
            saved.assertDoesNotExist()
            val (redistributedCreated, redistributedBooks) = compose.boundsInSameFrame(created, books)
            assertEquals(redistributedCreated.top, redistributedBooks.top, 1f)
            assertEquals(wideBooks.right, redistributedBooks.right, 1f)
            assertTrue(redistributedCreated.width > wideCreated.width && redistributedBooks.width > wideBooks.width)
        } finally {
            compose.runOnIdle {
                visible.value = false
                UserLibrary.recents.value = previousRecents
                UserLibrary.recentContainers.value = previousContainers
                UserLibrary.favoritePlaylists.value = previousFavorites
            }
        }
    }

    @Test fun recentSongsCardAndAdjacentCardKeepTheirBoundsWhenCoversChange() {
        val previousRecents = UserLibrary.recents.value
        val previousContainers = UserLibrary.recentContainers.value
        val visible = mutableStateOf(true)
        val tracks = List(3) { index ->
            OnlineSong(JSONObject().put("source", "fixture").put("songmid", "$id-cover-$index")
                .put("name", "封面测试歌曲$index"))
        }
        val coverResources = listOf(R.drawable.ic_melora_logo, R.drawable.ic_melora_wave, R.drawable.ic_launcher_background)
        val tracksWithCovers = tracks.zip(coverResources).map { (track, cover) ->
            OnlineSong(JSONObject(track.raw.toString()).put("img", "android.resource://${context.packageName}/$cover"))
        }
        try {
            UserLibrary.recents.value = tracks
            UserLibrary.recentContainers.value = listOf(playlist)
            compose.setContent {
                if (visible.value) MeloraTheme { SongListStateProvider { MyLibraryScreen() } }
            }
            val card = compose.onNodeWithTag("library-recent-songs")
            val adjacentCard = compose.onNodeWithText(playlist.name)
            compose.awaitStable(adjacentCard)
            val before = compose.boundsInSameFrame(card, adjacentCard)
            assertEquals(0, recentSongCovers(tracks).size)
            assertEquals(3, recentSongCovers(tracksWithCovers).size)

            compose.runOnIdle { UserLibrary.recents.value = tracksWithCovers }
            compose.awaitStable(adjacentCard)
            assertEquals(before, compose.boundsInSameFrame(card, adjacentCard))
        } finally {
            compose.runOnIdle {
                visible.value = false
                UserLibrary.recents.value = previousRecents
                UserLibrary.recentContainers.value = previousContainers
            }
        }
    }

    @Test fun recentStackReturnsInPlaceAndStillMovesWhenHistoryReorders() {
        val previousRecents = UserLibrary.recents.value
        val previousContainers = UserLibrary.recentContainers.value
        val previousFavorites = UserLibrary.favoritePlaylists.value
        val previousPlaylists = UserLibrary.playlists.value
        val previousInk = MeloraSettings.eInkMode.value
        val previousClock = compose.mainClock.autoAdvance
        val visible = mutableStateOf(true)
        val files = recentCoverColors.indices.map { File(context.cacheDir, "$id-offline-$it.png") }
        try {
            val tracks = files.zip(recentCoverColors).map { (file, color) -> recentCoverTrack(file, color) }
            MeloraSettings.eInkMode.value = false
            UserLibrary.recents.value = tracks
            UserLibrary.recentContainers.value = emptyList()
            UserLibrary.favoritePlaylists.value = emptyList()
            UserLibrary.playlists.value = emptyList()
            compose.setContent { RecentCoverTestHome(visible) }
            val card = compose.onNodeWithTag("library-recent-songs")
            compose.awaitStable(card)
            compose.waitUntil(5_000) { card.recentCoverSpans().all { it != null } }
            compose.mainClock.advanceTimeBy(500)
            val initial = card.recentCoverSpans().map { checkNotNull(it) }
            val cardBounds = compose.boundsInSameFrame(card).single()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { visible.value = false }
            compose.mainClock.advanceTimeByFrame()
            card.assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            repeat(9) {
                compose.mainClock.advanceTimeByFrame()
                assertEquals("切回后的第 ${it + 1} 帧应直接显示完整叠图", initial, card.recentCoverSpans())
            }
            assertEquals(cardBounds, compose.boundsInSameFrame(card).single())

            // 让原来最靠右的黄色封面移至最前，检查中间帧仍有可见的位移。
            compose.runOnIdle { UserLibrary.recents.value = tracks.reversed() }
            val yellowPositions = List(12) {
                compose.mainClock.advanceTimeByFrame()
                card.recentCoverSpans().last()?.last
            }
            compose.mainClock.advanceTimeBy(500)
            val from = initial.last().last
            val to = checkNotNull(card.recentCoverSpans().last()).last
            assertTrue("调序应把黄色封面前移，from=$from to=$to", from - to > 4)
            assertTrue("调序应保留中间位置，from=$from frames=$yellowPositions to=$to",
                yellowPositions.any { it != null && it in (to + 2)..(from - 2) })
            assertEquals(cardBounds, compose.boundsInSameFrame(card).single())

            // 同曲修正封面地址。用本地回环阻住新图，确认原来的三张图在等待期间都不换位。
            val reordered = card.recentCoverSpans()
            ImageServer().use { server ->
                val release = CountDownLatch(1)
                try {
                    server.response = ImageServer.Response(server.renderPng(android.graphics.Color.CYAN)) {
                        release.await(5, TimeUnit.SECONDS)
                    }
                    val corrected = OnlineSong(JSONObject(tracks.last().raw.toString()).put("img", server.url(1)))
                    compose.runOnIdle { UserLibrary.recents.value = listOf(corrected) + tracks.reversed().drop(1) }
                    compose.waitUntil(5_000) {
                        compose.mainClock.advanceTimeByFrame()
                        server.requests.get() > 0
                    }
                    assertEquals(reordered, card.recentCoverSpans())
                    release.countDown()
                    compose.waitUntil(5_000) {
                        compose.mainClock.advanceTimeByFrame()
                        val pixels = card.captureToImage().toPixelMap()
                        val color = pixels[pixels.width / 3, pixels.height * 3 / 10]
                        color.green > 0.9f && color.blue > 0.9f && color.red < 0.1f
                    }
                    assertEquals(reordered.take(2), card.recentCoverSpans().take(2))
                } finally {
                    release.countDown()
                }
            }
            // 清掉一张已播图的缓存并替换本地文件。切回时不能显示旧内容或只显示剩余两张。
            compose.runOnIdle { visible.value = false }
            compose.mainClock.advanceTimeByFrame()
            card.assertDoesNotExist()
            val cache = checkNotNull(SingletonImageLoader.get(context).memoryCache)
            val evicted = cache.keys.filter { it.key == tracks.first().img }
            assertTrue(evicted.isNotEmpty())
            evicted.forEach(cache::remove)
            recentCoverTrack(files.first(), Color.Red)
            compose.runOnIdle { visible.value = true }
            val palette = recentCoverColors + listOf(Color.Cyan, Color.Red)
            val expected = listOf(Color.Cyan, Color.Green, Color.Red)
            compose.waitUntil(5_000) {
                compose.mainClock.advanceTimeByFrame()
                val order = coverOrder(card.recentCoverSpans(palette), palette)
                assertTrue("缓存淘汰后不应出现旧图或残图 $order", order.isEmpty() || order == expected)
                order == expected
            }
        } finally {
            compose.mainClock.autoAdvance = previousClock
            compose.runOnIdle {
                visible.value = false
                UserLibrary.recents.value = previousRecents
                UserLibrary.recentContainers.value = previousContainers
                UserLibrary.favoritePlaylists.value = previousFavorites
                UserLibrary.playlists.value = previousPlaylists
                MeloraSettings.eInkMode.value = previousInk
            }
            files.forEach { it.delete() }
        }
    }

    @Test fun returningRecentStackKeepsAllThreeCoversUntilBothUpdatedImagesAreReady() {
        val previousRecents = UserLibrary.recents.value
        val previousContainers = UserLibrary.recentContainers.value
        val previousInk = MeloraSettings.eInkMode.value
        val previousClock = compose.mainClock.autoAdvance
        val visible = mutableStateOf(true)
        val files = recentCoverColors.indices.map { File(context.cacheDir, "$id-return-$it.png") }
        val newFrontColor = Color.Cyan
        val newMiddleColor = Color.Red
        val palette = recentCoverColors + listOf(newFrontColor, newMiddleColor)
        val updatedColors = listOf(newFrontColor, newMiddleColor, Color.Green)
        ImageServer().use { frontServer ->
            ImageServer().use { middleServer ->
                val releaseFront = CountDownLatch(1)
                val releaseMiddle = CountDownLatch(1)
                try {
                    val (front, third, fourth) = files.zip(recentCoverColors)
                        .map { (file, color) -> recentCoverTrack(file, color) }
                    // 非空但未解析的图片地址不触发网络补图，旧叠图先使用第 4 首。
                    val second = OnlineSong(JSONObject().put("source", "fixture").put("songmid", "$id-pending")
                        .put("img", "pending"))
                    val songs = listOf(front, second, third, fourth)
                    fun withCover(song: OnlineSong, url: String) =
                        OnlineSong(JSONObject(song.raw.toString()).put("img", url))

                    frontServer.response = ImageServer.Response(frontServer.renderPng(newFrontColor.toArgb())) {
                        releaseFront.await()
                    }
                    middleServer.response = ImageServer.Response(middleServer.renderPng(newMiddleColor.toArgb())) {
                        releaseMiddle.await()
                    }
                    MeloraSettings.eInkMode.value = false
                    UserLibrary.recents.value = songs
                    UserLibrary.recentContainers.value = emptyList()
                    compose.setContent { RecentCoverTestHome(visible) }
                    val card = compose.onNodeWithTag("library-recent-songs")
                    compose.awaitStable(card)
                    compose.waitUntil(5_000) { card.recentCoverSpans().all { it != null } }
                    compose.mainClock.advanceTimeBy(500)
                    val previousSpans = card.recentCoverSpans(palette)
                    assertEquals(recentCoverColors, coverOrder(previousSpans, palette))
                    val bounds = compose.boundsInSameFrame(card).single()

                    compose.mainClock.autoAdvance = false
                    compose.runOnIdle { visible.value = false }
                    compose.mainClock.advanceTimeByFrame()
                    card.assertDoesNotExist()
                    compose.runOnIdle {
                        UserLibrary.recents.value = listOf(
                            withCover(front, frontServer.url(1)), withCover(second, middleServer.url(1)), third, fourth,
                        )
                        visible.value = true
                    }
                    compose.mainClock.advanceTimeByFrame()
                    assertEquals("首帧应重用旧叠图", previousSpans, card.recentCoverSpans(palette))
                    compose.waitUntil(5_000) {
                        compose.mainClock.advanceTimeByFrame()
                        assertEquals(previousSpans, card.recentCoverSpans(palette))
                        frontServer.requests.get() > 0 || middleServer.requests.get() > 0
                    }

                    val frontStarted = frontServer.requests.get() > 0
                    val (first, last) = if (frontStarted) frontServer to middleServer else middleServer to frontServer
                    if (frontStarted) releaseFront.countDown() else releaseMiddle.countDown()
                    compose.waitUntil(5_000) {
                        compose.mainClock.advanceTimeByFrame()
                        assertEquals("仅一张新图到达时应保留旧叠图", previousSpans, card.recentCoverSpans(palette))
                        first.bytes.get() > 0 && last.requests.get() > 0
                    }
                    if (frontStarted) releaseMiddle.countDown() else releaseFront.countDown()

                    compose.waitUntil(5_000) {
                        compose.mainClock.advanceTimeByFrame()
                        val spans = card.recentCoverSpans(palette)
                        val order = coverOrder(spans, palette)
                        assertTrue("换图中间帧缺图或错位：$order，像素范围 $spans",
                            spans == previousSpans || order == updatedColors)
                        order == updatedColors
                    }
                    repeat(8) {
                        compose.mainClock.advanceTimeByFrame()
                        assertEquals(updatedColors, coverOrder(card.recentCoverSpans(palette), palette))
                    }
                    assertEquals(bounds, compose.boundsInSameFrame(card).single())
                    card.assert(hasText("4 首"))
                } finally {
                    releaseFront.countDown()
                    releaseMiddle.countDown()
                    compose.mainClock.autoAdvance = previousClock
                    compose.runOnIdle {
                        visible.value = false
                        UserLibrary.recents.value = previousRecents
                        UserLibrary.recentContainers.value = previousContainers
                        MeloraSettings.eInkMode.value = previousInk
                    }
                    files.forEach { it.delete() }
                }
            }
        }
    }

    private val recentCoverColors = listOf(Color.Magenta, Color.Green, Color.Yellow)

    @Composable
    private fun RecentCoverTestHome(visible: State<Boolean>) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = Density(minOf(constraints.maxWidth / 390f, constraints.maxHeight / 800f))
            CompositionLocalProvider(LocalDensity provides density) {
                MeloraTheme { SongListStateProvider {
                    if (visible.value) Box(Modifier.size(390.dp, 800.dp)) { MyLibraryScreen() }
                } }
            }
        }
    }

    private fun recentCoverTrack(file: File, color: Color): OnlineSong {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color.toArgb())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        return OnlineSong(JSONObject().put("source", "fixture").put("songmid", file.name)
            .put("name", file.name).put("img", android.net.Uri.fromFile(file).toString()))
    }

    private fun coverOrder(spans: List<IntRange?>, palette: List<Color>): List<Color> =
        spans.indices.filter { spans[it] != null }
            .sortedBy { spans[it]?.first }.map { palette[it] }

    private fun SemanticsNodeInteraction.recentCoverSpans(palette: List<Color> = recentCoverColors): List<IntRange?> {
        val pixels = captureToImage().toPixelMap()
        val row = pixels.height * 3 / 10
        val spans = MutableList<IntRange?>(palette.size) { null }
        for (x in 0 until pixels.width) {
            val color = pixels[x, row]
            val index = palette.indexOfFirst {
                abs(color.red - it.red) + abs(color.green - it.green) + abs(color.blue - it.blue) < 0.08f
            }
            if (index < 0) continue
            spans[index] = (spans[index]?.first ?: x)..x
        }
        return spans
    }

    @Test fun recentStackSkipsBrokenImagesAndShowsLateAndEmbeddedCovers(): Unit = runBlocking {
        val previous = UserLibrary.recents.value
        val previousClock = compose.mainClock.autoAdvance
        val theme = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        val visible = mutableStateOf(true)
        val delayed = OnlineSong(JSONObject().put("source", "fixture").put("songmid", id))
        val release = CompletableDeferred<Unit>()
        ImageServer().use { server ->
            val directory = Files.createTempDirectory(context.cacheDir.toPath(), "recent-covers-").toFile()
            val indexContext = object : ContextWrapper(context) {
                override fun getApplicationContext() = this
                override fun getFilesDir() = directory
            }
            val audio = File(directory, "$id.mp3")
            val green = File(directory, "$id.png")
            var localMediaBinding: AutoCloseable? = null
            try {
                localMediaBinding = bindLocalMediaIndex(indexContext)
                InstrumentationRegistry.getInstrumentation().context.assets.open("audio/fixture-128.mp3").use { input ->
                    audio.outputStream().use(input::copyTo)
                }
                Id3Writer.write(audio, null, null, null, server.replacementPng, null)
                val local = LocalSong(id, android.net.Uri.fromFile(audio).toString(), "内嵌封面", "", "",
                    1000, audio.length(), "audio/mpeg", 44100, 128000, 1, 1, folder = directory.path)
                LocalMediaStore.replaceAll(listOf(local))
                green.writeBytes(server.renderPng(0xff00ff00.toInt()))
                server.response = ImageServer.Response(server.renderPng(0xffff00ff.toInt()))
                fun fileSong(file: File) = OnlineSong(JSONObject().put("source", "fixture")
                    .put("songmid", file.name).put("img", android.net.Uri.fromFile(file).toString()))
                val started = CompletableDeferred<Unit>()
                val lookup = async {
                    CoverLoader.resolveAddress(delayed.audioUid, false) {
                        started.complete(Unit)
                        release.await()
                        server.url(1)
                    }
                }
                withTimeout(5_000) { started.await() }
                UserLibrary.recents.value = listOf(fileSong(File(directory, "$id-missing")), delayed,
                    local.toOnlineSong(), fileSong(green))
                compose.setContent { RecentCoverTestHome(visible) }
                val card = compose.onNodeWithTag("library-recent-songs")
                compose.awaitStable(card)
                // 坏图不能遮住橙色内嵌图。洋红色回填后，绿色尾图仍需可见。
                fun checkStack(filled: Boolean) = compose.waitUntil(5_000) {
                    val pixels = card.captureToImage().toPixelMap()
                    val row = (0 until pixels.width).map { pixels[it, pixels.height * 3 / 10] }
                    val orange = row.indexOfFirst { it.red > 0.75f && it.green < 0.6f && it.blue < 0.25f }
                    val last = row.indexOfFirst { it.green > 0.9f && it.red < 0.1f }
                    val first = row.indexOfFirst { it.red > 0.9f && it.blue > 0.9f && it.green < 0.1f }
                    orange >= 0 && last > orange && (if (filled) first in 0 until orange else first == -1)
                }
                checkStack(false)
                release.complete(Unit)
                assertEquals(server.url(1), lookup.await())
                checkStack(true)
                val palette = listOf(Color.Magenta, Color(0xffdc721a), Color.Green)
                val spans = card.recentCoverSpans(palette)
                assertEquals(palette, coverOrder(spans, palette))
                compose.mainClock.autoAdvance = false
                compose.runOnIdle { visible.value = false }
                compose.mainClock.advanceTimeByFrame()
                card.assertDoesNotExist()
                compose.runOnIdle { visible.value = true }
                repeat(9) {
                    compose.mainClock.advanceTimeByFrame()
                    assertEquals("复查本地内嵌图和坏图时保持原位", spans, card.recentCoverSpans(palette))
                }
                compose.mainClock.autoAdvance = previousClock
                for ((mode, paper) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                    MeloraSettings.themeMode.value = mode
                    MeloraSettings.eInkMode.value = paper
                    compose.waitUntil(5_000) { MeloraAppearance.isEInk == paper && MeloraAppearance.isDark == (mode == ThemeMode.Dark) }
                    checkStack(true)
                    val (start, end) = when {
                        paper -> MeloraAppearance.card to MeloraAppearance.card
                        mode == ThemeMode.Dark -> Color(0xFF435B78) to Color(0xFF202F43)
                        else -> Color(0xFF829FC3) to Color(0xFF354F70)
                    }
                    val pixels = card.captureToImage().toPixelMap()
                    val width = pixels.width.toFloat()
                    val height = pixels.height.toFloat()
                    // 两处都取卡片留白，避开封面、文字、播放按钮和圆角。
                    for ((horizontal, vertical) in listOf(0.18f to 0.04f, 0.97f to 0.82f)) {
                        val x = (width * horizontal).toInt()
                        val y = (height * vertical).toInt()
                        val fraction = ((x + 0.5f) * width + (y + 0.5f) * height) / (width * width + height * height)
                        val pixel = pixels[x, y]
                        val error = maxOf(
                            abs(pixel.red - (start.red + fraction * (end.red - start.red))),
                            abs(pixel.green - (start.green + fraction * (end.green - start.green))),
                            abs(pixel.blue - (start.blue + fraction * (end.blue - start.blue))),
                        )
                        assertTrue("mode=$mode paper=$paper pixel=($x,$y) color=$pixel error=$error", error < 0.035f)
                    }
                }
            } finally {
                release.complete(Unit)
                compose.mainClock.autoAdvance = previousClock
                try {
                    compose.runOnIdle { visible.value = false }
                } finally {
                    MeloraSettings.themeMode.value = theme
                    MeloraSettings.eInkMode.value = ink
                    UserLibrary.recents.value = previous
                    localMediaBinding?.close()
                    directory.deleteRecursively()
                }
            }
        }
    }

    @Test fun downloadSwipeKeepsRowsStillAndExposesNoDeleteAction() {
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previous = records.value
        val visible = androidx.compose.runtime.mutableStateOf(true)
        try {
            records.value = List(18) {
                DownloadCenter.Record("$id-$it", "下载曲目$it", null, DownloadCenter.Status.Done, 100, "已完成", null, 0L)
            }
            compose.setContent {
                if (visible.value) MeloraTheme { SongListStateProvider { MyLibraryScreen() } }
            }
            compose.awaitStable("library-shortcuts")
            compose.onNodeWithText("下载").performClick()
            val first = compose.onNodeWithText("下载曲目0", useUnmergedTree = true)
            val second = compose.onNodeWithText("下载曲目1", useUnmergedTree = true)
            compose.awaitStable(first)
            val before = compose.boundsInSameFrame(first, second)
            val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            val y = before.first().center.y - list.fetchSemanticsNode().boundsInRoot.top
            list.performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * .8f, y), androidx.compose.ui.geometry.Offset(width * .3f, y), 300)
            }
            val after = compose.boundsInSameFrame(first, second)
            assertEquals(before, after)
            compose.onAllNodesWithContentDescription("删除本地文件或下载任务").assertCountEquals(0)
            compose.onNodeWithText("删除").assertDoesNotExist()
            compose.onAllNodesWithContentDescription("更多操作").onFirst().performClick()
            compose.awaitStable(compose.onNodeWithText("仅移除下载记录"))
            compose.onNodeWithText("仅移除下载记录").assertHasClickAction()
        } finally {
            compose.runOnIdle {
                visible.value = false
                records.value = previous
            }
        }
    }

    @Test fun recentAllMixesContentByDateAndKeepsCategoryRowAlignment() {
        val startOfToday = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val todaySong = OnlineSong(JSONObject(song.raw.toString()).put("playedAt", startOfToday + 120_000L))
        val todayBook = book.copy(updatedAt = startOfToday + 60_000L)
        val yesterdayPlaylist = playlist.copy(updatedAt = startOfToday - 60_000L)
        compose.setContent {
            MeloraTheme { SongListStateProvider {
                RecentsPage(
                    listOf(todaySong), listOf(yesterdayPlaylist, todayBook),
                    {}, {}, {}, {},
                )
            } }
        }
        val title = compose.onNodeWithText("测试歌单", useUnmergedTree = true)
        compose.awaitStable(title)
        val (today, songRow, bookRow, yesterday, playlistRow) = compose.boundsInSameFrame(
            compose.onNodeWithText("今天"),
            compose.onNodeWithText("测试歌曲"),
            compose.onNodeWithText("测试有声专辑"),
            compose.onNodeWithText("昨天"),
            title,
        )
        assertTrue(today.top < songRow.top && songRow.top < bookRow.top)
        assertTrue(bookRow.top < yesterday.top && yesterday.top < playlistRow.top)

        compose.onNodeWithText("单曲 1").performClick()
        compose.awaitStable(compose.onNodeWithText("播放全部"))
        compose.onNodeWithText("歌单专辑 1").performClick()
        compose.awaitStable(title)
        assertEquals("分类不能额外缩进", playlistRow.left, title.fetchSemanticsNode().boundsInRoot.left, 1f)
        compose.onNodeWithText("播放全部").assertDoesNotExist()
    }

    @Test fun recentCategoryClearRequiresConfirmationAndRestoresItsScope() = withLibraryDatabase { file ->
        seedRecentHistory()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { StoredRecents() }
        compose.awaitStable("recent-tab-list")
        val clear = compose.onNodeWithText("清空")
        val title = inDialog("清空「单曲」播放记录？")

        compose.onNodeWithText("单曲 1").performClick()
        clear.assertIsEnabled().performClick()
        compose.awaitStable(title)
        title.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        inDialog("取消").assertHasClickAction().performClick()
        waitForHistoryDialogToClose()
        assertEquals(2, readLibraryFixture(file).getJSONArray("recents").length())

        clear.performClick()
        compose.awaitStable(title)
        Espresso.pressBack()
        waitForHistoryDialogToClose()
        assertEquals(2, readLibraryFixture(file).getJSONArray("recents").length())

        clear.performClick()
        compose.awaitStable(title)
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(title)
        inDialog("确认清空").assertHasClickAction().performClick()
        waitForHistoryDialogToClose()
        compose.waitUntil(5_000) { UserLibrary.recents.value.size == 1 }
        compose.onNodeWithText("单曲").assertIsSelected()
        clear.assertIsNotEnabled()
        compose.onNodeWithText("全部 3").assertExists()
        val stored = readLibraryFixture(file)
        assertEquals(chapter.songmid, stored.getJSONArray("recents").getJSONObject(0).getString("songmid"))
        assertEquals(2, stored.getJSONArray("recentContainers").length())
    }

    @Test fun recentClearAllIsReachableInShortInkWindowWithLargeText() = withLibraryDatabase { file ->
        seedRecentHistory()
        val originalEInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.setContent { StoredRecents(fontScale = 2f) }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.awaitStable("recent-tab-list")
            compose.onNodeWithText("清空").assertIsEnabled().performClick()
            val title = inDialog("清空全部播放记录？")
            compose.awaitStable(title)

            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                title.performScrollTo().assertIsDisplayed()
                inDialog("将移除单曲、歌单专辑、听书和节目的播放记录。").performScrollTo().assertIsDisplayed()
                inDialog("取消").performScrollTo().assertIsDisplayed().assertIsEnabled()
                inDialog("确认清空").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                waitForHistoryDialogToClose()
            }
            compose.waitUntil(5_000) { UserLibrary.recents.value.isEmpty() && UserLibrary.recentContainers.value.isEmpty() }
            compose.onNodeWithText("清空").assertIsNotEnabled()
            val stored = readLibraryFixture(file)
            assertEquals(0, stored.optJSONArray("recents")?.length() ?: 0)
            assertEquals(0, stored.optJSONArray("recentContainers")?.length() ?: 0)
            assertTrue(stored.optLong("historyClearedAt") > 0)
        } finally {
            compose.runOnIdle {
                MeloraSettings.eInkMode.value = originalEInk
                MeloraAppearance.mode = originalAppearance
            }
        }
    }

    @Test fun listenersCanClearPreferencesWithNoVisiblePlaybackHistory() = withLibraryDatabase { file ->
        compose.setContent { StoredRecents() }
        compose.awaitStable(compose.onNodeWithText("暂无播放记录"))
        val clear = compose.onNodeWithText("清空").assertIsNotEnabled()
        val snapshot = UserLibrary.exportSnapshot()
        val syncVersion = UserLibrary.syncChanges.value

        MusicTaste.shown(listOf(song))
        compose.waitUntil(5_000) { !clear.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        clear.assertIsEnabled().performClick()
        compose.awaitStable(inDialog("清空全部播放记录？"))
        inDialog(context.getString(R.string.recent_clear_music_preferences)).assertIsDisplayed()
        inDialog("确认清空").assertIsEnabled().performClick()
        waitForHistoryDialogToClose()
        compose.waitUntil(5_000) { UserLibrary.musicSignals.isEmpty() }
        clear.assertIsNotEnabled()

        MusicTaste.record(song, 4_000, 60_000, skipped = true, startedAt = System.currentTimeMillis() + 1)
        compose.waitUntil(5_000) { UserLibrary.musicSignals.singleOrNull()?.shortTerm == -4.0 }
        compose.onNodeWithText("歌单专辑").performClick()
        clear.assertIsNotEnabled()
        compose.onNodeWithText("单曲").performClick()
        clear.assertIsEnabled().performClick()
        compose.awaitStable(inDialog("清空「单曲」播放记录？"))
        inDialog("确认清空").assertIsEnabled().performClick()
        waitForHistoryDialogToClose()
        compose.waitUntil(5_000) { UserLibrary.musicSignals.isEmpty() }
        clear.assertIsNotEnabled()
        assertEquals(0, readLibraryFixture(file).optJSONArray("musicSignals")?.length() ?: 0)
        assertEquals(snapshot, UserLibrary.exportSnapshot())
        assertEquals(syncVersion, UserLibrary.syncChanges.value)
    }

    private fun seedRecentHistory() {
        UserLibrary.replaceFromBackup(
            JSONObject()
                .put("recents", JSONArray(listOf(song.raw, chapter.raw)))
                .put("recentContainers", JSONArray(listOf(playlist.toJson(), book.toJson())))
                .toString(),
        )
    }

    @Composable private fun StoredRecents(fontScale: Float = 1f) {
        val songs = UserLibrary.recents.collectAsState().value
        val containers = UserLibrary.recentContainers.collectAsState().value
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MeloraTheme { SongListStateProvider { RecentsPage(songs, containers, {}, {}, {}, {}) } }
        }
    }

    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun waitForHistoryDialogToClose() {
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun recentBookShowsSavedCreatorAndAlbumProgressInAllAndBookTabs() {
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, chapter, 1L, 60_000L, completed = false)
        showRecents()
        val progressRow = compose.onNode(hasText("作者甲 / 主播乙", substring = true) and hasText("进度 25%", substring = true))
        compose.awaitStable(progressRow)
        compose.onNodeWithText("听书 1").performClick()
        compose.awaitStable(progressRow)
        saveScreenshot("recent-book-cards.png")
    }

    @Test fun programsAndBookCardsShareTheirRowSizeAndTypographyWithoutCountHeaders() {
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, chapter, 0L, 60_000L, completed = true)
        val standaloneChapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-standalone")
            .put("name", "旧记录第5集").put("isBookChapter", true).put("img", "file:///standalone-chapter.jpg"))
        showRecents(listOf(chapter, standaloneChapter))
        compose.onNodeWithText("听书 1").performClick()
        compose.awaitStable(compose.onNodeWithText("测试有声专辑"))
        compose.onNodeWithText("1 本听书").assertDoesNotExist()
        val bookRow = compose.onNodeWithText("测试有声专辑").fetchSemanticsNode().boundsInRoot
        val bookTitle = compose.onNodeWithText("测试有声专辑", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("节目 2").performClick()
        val program = compose.onNodeWithText("第26集")
        compose.awaitStable(program)
        compose.onNodeWithText("2 个节目").assertDoesNotExist()
        val programRow = program.fetchSemanticsNode().boundsInRoot
        val programTitle = compose.onNodeWithText("第26集", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(bookRow.top, programRow.top, 1f)
        assertEquals(bookRow.height, programRow.height, 1f)
        assertEquals(bookTitle.left, programTitle.left, 1f)
        assertEquals(bookTitle.top, programTitle.top, 1f)
        assertEquals(bookTitle.height, programTitle.height, 1f)
        compose.onNode(hasText("第26集") and hasText("已听完本集", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("旧记录第5集") and hasText("继续收听")).assertIsDisplayed()
        compose.onAllNodesWithContentDescription("更多").assertCountEquals(2)
        saveScreenshot("recent-program-cards.png")
    }

    @Test fun switchingFromSongsOrAllHasNoHeaderOrTargetRowJumpAcrossFrames() {
        showRecents(listOf(chapter))
        val tabs = compose.onNodeWithTag("recent-tabs")
        val tabsBefore = compose.awaitStable(tabs)
        compose.mainClock.autoAdvance = false
        try {
            for (origin in listOf("单曲 1", "全部 4")) {
                for ((destination, title) in listOf("歌单专辑 1" to "测试歌单", "听书 1" to "测试有声专辑", "节目 1" to "第26集")) {
                    compose.onNodeWithText(origin).performClick()
                    compose.mainClock.advanceTimeBy(300)
                    compose.onNodeWithText(destination).performClick()
                    val target = compose.onNodeWithText(title, useUnmergedTree = true)
                    val positions = List(8) {
                        compose.mainClock.advanceTimeByFrame()
                        val (currentTarget, currentTabs) = compose.boundsInSameFrame(target, tabs)
                        assertEquals("分类栏不能跟着正文抖动", tabsBefore.top, currentTabs.top, 1f)
                        assertEquals(tabsBefore.bottom, currentTabs.bottom, 1f)
                        currentTarget.top
                    }
                    compose.mainClock.advanceTimeBy(300)
                    val settled = compose.boundsInSameFrame(target).single().top
                    positions.forEachIndexed { frame, top ->
                        assertEquals("$origin → $destination 第 ${frame + 1} 帧行位置应稳定", settled, top, 1f)
                    }
                }
            }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun switchingTabsKeepsEachCategoryScrollPosition() {
        val songs = (1..40).map { index -> OnlineSong(JSONObject().put("source", "kw")
            .put("songmid", "$id-scroll-$index").put("name", "滚动歌曲$index")) }
        compose.setContent {
            MeloraTheme { SongListStateProvider { RecentsPage(songs, listOf(book), {}, {}, {}, {}) } }
        }
        compose.onNodeWithText("单曲 40").performClick()
        val list = compose.onNodeWithTag("recent-tab-list")
        list.performScrollToIndex(20)
        compose.awaitStable(compose.onNodeWithText("滚动歌曲20"))
        val offset = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        compose.onNodeWithText("听书 1").performClick()
        compose.awaitStable(compose.onNodeWithText("测试有声专辑"))
        compose.onNodeWithText("单曲 40").performClick()
        compose.awaitStable(compose.onNodeWithText("滚动歌曲20"))
        assertEquals(offset, list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
    }

    @Test fun favoriteBookUsesCreatorAndProgressInsteadOfPlaylistLabel() {
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, chapter, 1L, 60_000L, completed = false)
        val favorite = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "book_album_$id")
            .put("name", "测试有声专辑").put("total", 100).put("author", ""))
        compose.setContent {
            MeloraTheme { SongListStateProvider {
                FavoritesPage(emptyList(), emptyList(), emptyList(), emptyList(), listOf(favorite), emptyList(),
                    {}, {}, {}, {}, {}, 3, {})
            } }
        }
        compose.awaitStable(compose.onNodeWithText("作者甲 / 主播乙 · 进度 25%"))
        compose.onAllNodesWithText("歌单").assertCountEquals(1) // 仅保留正常歌单Tab
        saveScreenshot("favorite-book-cards.png")
    }

    @Test fun favoriteBooksKeepProgressAndSeparatePlaybackFromOpeningAcrossWidths() {
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, chapter, 1L, 60_000L, completed = false)
        val books = List(5) { index ->
            OnlinePlaylist(JSONObject().put("source", "kw").put("total", 100)
                .put("id", "book_album_" + if (index == 0) id else "$id-$index")
                .put("name", "收藏有声书$index"))
        }
        val width = mutableIntStateOf(390)
        var opened: OnlinePlaylist? = null
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = Density(minOf(constraints.maxWidth / width.intValue.toFloat(), constraints.maxHeight / 800f))
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.size(width.intValue.dp, 800.dp)) {
                        MeloraTheme { SongListStateProvider {
                            FavoritesPage(emptyList(), emptyList(), emptyList(), emptyList(), books, emptyList(),
                                {}, { opened = it }, {}, {}, {}, 3, {})
                        } }
                    }
                }
            }
        }
        val caption = compose.onNodeWithText("作者甲 / 主播乙 · 进度 25%", useUnmergedTree = true)
        val first = compose.onNodeWithText("收藏有声书0", useUnmergedTree = true)
        val play = compose.onNode(hasContentDescription("播放") and hasAnyAncestor(hasText("收藏有声书0")))
        for ((size, columns) in listOf(390 to 1, 800 to 3, 1050 to 5)) {
            compose.runOnIdle { width.intValue = size }
            compose.awaitStable(caption)
            play.assertHasClickAction()
            val (title, meta, button) = compose.boundsInSameFrame(first, caption, play)
            assertTrue(meta.top >= title.bottom)
            if (columns == 1) assertTrue(button.left >= meta.right)
            else assertTrue(button.bottom <= title.top)
            val titles = (0..minOf(columns, 4)).map {
                compose.onNodeWithText("收藏有声书$it", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            }
            titles.take(columns).forEach { assertEquals(title.top, it.top, 1f) }
            if (columns < books.size) assertTrue(titles.last().top > title.bottom)
        }
        compose.onNodeWithText("收藏有声书0").performClick()
        compose.runOnIdle { assertSame(books.first(), opened) }
    }

    private fun saveScreenshot(name: String) {
        if (Build.VERSION.SDK_INT >= 28) {
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(context.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
