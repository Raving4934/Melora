package com.leyu.melora.ui.leaderboard

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 直接验证实际页面和排行榜骨架；榜单与预览全部命中缓存，不触发在线或播放请求。 */
@RunWith(AndroidJUnit4::class)
class LeaderboardResponsiveLayoutInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val paneWidth = mutableStateOf(392.dp)
    private val sidebarWidth = mutableStateOf(0.dp)
    private val fontScale = mutableStateOf(1f)
    private val skeleton = mutableStateOf(false)
    private val visible = mutableStateOf(true)
    private val fixturePrefix = "test-leaderboard-${System.nanoTime()}"
    private val previousPlatform = MeloraSettings.leaderboardPlatform.value
    private val previousBoards = OnlineCache.peek<List<BoardItem>>("boards.kw")
    private val boards = (0..10).map(::board)
    private fun board(index: Int) =
        BoardItem(
            id = "$fixturePrefix-$index",
            name = "垂类榜单$index" + "很长的榜单标题".repeat(8),
            bangid = "$fixturePrefix-$index",
        )
    @After fun cleanup() {
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        OnlineCache.clear("boardSongsPage.kw.$fixturePrefix")
        if (previousBoards == null) OnlineCache.clear("boards.kw")
        else OnlineCache.put("boards.kw", previousBoards)
        MeloraSettings.leaderboardPlatform.value = previousPlatform
    }

    @Test fun featuredRowsFollowTheirContentPaneAcrossResize() {
        show()
        assertFeaturedColumns(1)
        compose.runOnIdle {
            paneWidth.value = 800.dp
            sidebarWidth.value = 208.dp
        }
        assertFeaturedColumns(3)
        compose.runOnIdle { paneWidth.value = 1280.dp }
        assertFeaturedColumns(3)

        val genres = (3..10).map { index ->
            genreCard(index).layoutBoundsInRootPx()
        }
        genres.take(7).forEach { assertEquals(genres.first().top, it.top, 1f) }
        assertTrue("第八张垂类卡应换行，前七张不能受旧六列上限影响", genres[7].top >= genres.first().bottom)

        compose.runOnIdle {
            paneWidth.value = 392.dp
            sidebarWidth.value = 0.dp
        }
        assertFeaturedColumns(1)
        compose.onNodeWithTag("leaderboard-official-header").assertIsDisplayed()
    }

    @Test fun wideFeaturedBoardsShareAPanelAndKeepSeparateOpenAndPlayTargets() {
        paneWidth.value = 1280.dp
        sidebarWidth.value = 208.dp
        show()
        val panelTag = "leaderboard-featured-panel"
        val panel = compose.onNodeWithTag(panelTag, useUnmergedTree = true).layoutBoundsInRootPx()
        for (board in boards.take(3)) {
            val cardTag = "leaderboard-featured-" + board.bangid
            val card = compose.onNode(
                hasTestTag(cardTag) and hasAnyAncestor(hasTestTag(panelTag)), useUnmergedTree = true,
            ).layoutBoundsInRootPx()
            val withinCard = hasAnyAncestor(hasTestTag(cardTag))
            val open = compose.awaitStable(compose.onNode(withinCard and hasText(board.name) and hasClickAction()))
            val play = compose.awaitStable(compose.onNode(withinCard and hasContentDescription("播放") and hasClickAction()))
            assertEquals(panel.top, card.top, 0.5f)
            assertEquals(panel.bottom, card.bottom, 0.5f)
            assertTrue("长标题和播放按钮都必须留在各自分栏内", open.left >= card.left && play.right <= card.right)
            assertTrue("查看榜单的区域不能盖住播放按钮", open.right <= play.left)
            assertEquals(48 * TEST_DENSITY, play.width, 0.5f)
            assertEquals(48 * TEST_DENSITY, play.height, 0.5f)
        }
    }

    @Test fun scrolledFeaturedGridStaysAnchoredAsItsCardsExpand() {
        paneWidth.value = 800.dp
        sidebarWidth.value = 208.dp
        // 缩短视口并增加垂类榜单，保证变列前后都能滚动，避免列表过短自动回顶掩盖问题。
        show(paneHeight = 1200.dp, boardItems = (0..59).map(::board))
        assertThirdFeaturedBoardStaysAnchored(itemIndex = 0) { paneWidth.value = 1280.dp }
    }

    @Test fun scrolledThirdFeaturedBoardStaysAnchoredBetweenPhoneAndTablet() {
        show(paneHeight = 1200.dp, boardItems = (0..59).map(::board))
        assertThirdFeaturedBoardStaysAnchored(itemIndex = 2) { paneWidth.value = 592.dp }
        assertThirdFeaturedBoardStaysAnchored { paneWidth.value = 392.dp }
    }

    @Test fun skeletonAndLoadedCardsHaveTheSameGeometryWithSystemFontScaling() {
        show()
        for (scale in listOf(1f, 1.6f)) {
            for ((width, sidebar) in listOf(392 to 0, 800 to 208, 1280 to 208)) {
                compose.runOnIdle {
                    paneWidth.value = width.dp
                    sidebarWidth.value = sidebar.dp
                    fontScale.value = scale
                    skeleton.value = false
                }
                compose.waitForIdle()
                val header = compose.onNodeWithTag("leaderboard-featured-${boards.first().bangid}", useUnmergedTree = true)
                    .layoutBoundsInRootPx()
                val firstGenre = genreCard(3).layoutBoundsInRootPx()
                assertEquals("测量对象必须是完整方卡，不能是标题或被视口裁切后的可见区域",
                    firstGenre.width, firstGenre.height, 1f)
                compose.runOnIdle { skeleton.value = true }
                compose.waitForIdle()
                val skeletonBounds = compose.onNodeWithTag("leaderboard-skeleton", useUnmergedTree = true)
                    .layoutBoundsInRootPx()
                val skeletonCard = compose.onNodeWithTag("leaderboard-genre-skeleton-0", useUnmergedTree = true)
                    .layoutBoundsInRootPx()
                assertEquals("${width}dp / fontScale=$scale 的首张垂类卡顶部应保持一致",
                    firstGenre.top - header.top, skeletonCard.top - skeletonBounds.top, 1.5f)
                assertEquals(firstGenre.width, skeletonCard.width, 1f)
                assertEquals(firstGenre.height, skeletonCard.height, 1f)
            }
        }
    }

    @Test fun compactCoverKeepsASeparatePlayTargetInsideEachCard() {
        paneWidth.value = 320.dp
        show(paneHeight = 760.dp, density = 1f)
        for (board in boards.take(3)) {
            val tag = "leaderboard-featured-" + board.bangid
            val card = compose.onNodeWithTag(tag, useUnmergedTree = true).layoutBoundsInRootPx()
            val play = compose.awaitStable(compose.onNode(
                hasAnyAncestor(hasTestTag(tag)) and hasContentDescription("播放") and hasClickAction(),
            ))
            assertEquals(48f, play.width, 0.5f)
            assertEquals(play.width, play.height, 0.5f)
            assertTrue(play.left > card.left && play.right < card.center.x)
            assertTrue(play.top > card.top && play.bottom <= card.bottom)
        }
    }

    @Test fun genrePostersAndFailedCoversKeepTheSameBottomTitle() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val poster = File.createTempFile("genre-art", ".png", cache)
        try {
            val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            image.eraseColor(android.graphics.Color.RED)
            poster.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
            val items = boards.toMutableList()
            items[3] = items[3].copy(img = Uri.fromFile(poster).toString())
            items[4] = items[4].copy(img = Uri.fromFile(File(cache, "$fixturePrefix-missing.png")).toString())
            paneWidth.value = 392.dp
            show(paneHeight = 800.dp, boardItems = items, density = 1f)
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
            val card = genreCard(3)
            compose.awaitStable(card)
            compose.waitUntil(5_000) {
                val pixels = card.captureToImage().toPixelMap()
                val middle = pixels[pixels.width / 2, pixels.height / 3]
                middle.red > 0.9f && middle.green < 0.1f
            }
            val title = compose.onNodeWithText(items[3].name, useUnmergedTree = true).layoutBoundsInRootPx()
            val bounds = card.layoutBoundsInRootPx()
            assertTrue("榜名应在海报下方", title.center.y > bounds.center.y && title.bottom <= bounds.bottom)
            val missing = compose.awaitStable(genreCard(4))
            assertEquals(card.layoutBoundsInRootPx().height, missing.height, 1f)
            assertEquals(missing.height, genreCard(5).layoutBoundsInRootPx().height, 1f)
        } finally {
            poster.delete()
        }
    }

    @Test fun genreCardKeepsItsTitleAndSeparatePlayActionAtLargeFontScale() {
        paneWidth.value = 320.dp
        fontScale.value = 1.6f
        show(paneHeight = 760.dp, density = 1f)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        val card = genreCard(3).assertIsDisplayed().layoutBoundsInRootPx()
        val play = compose.awaitStable(compose.onNode(
            hasAnyAncestor(hasText(boards[3].name)) and hasContentDescription("播放") and hasClickAction(),
        ))
        assertEquals(48f, play.width, 0.5f)
        assertEquals(play.width, play.height, 0.5f)
        assertTrue(play.left >= card.left && play.right <= card.right)
        assertTrue(play.top >= card.top && play.bottom <= card.bottom)
    }

    @Test fun phoneArtistsFollowTheTitleWithoutOverlappingLongNames() {
        show()
        for (width in listOf(392, 320)) {
            compose.runOnIdle {
                paneWidth.value = width.dp
                fontScale.value = if (width == 320) 1.6f else 1f
            }
            compose.waitForIdle()
            val card = compose.onNodeWithTag("leaderboard-featured-${boards.first().bangid}", useUnmergedTree = true)
                .layoutBoundsInRootPx()
            val heading = compose.onNodeWithTag("leaderboard-official-header").layoutBoundsInRootPx()
            assertTrue("标题和首张榜单不能重叠", heading.bottom <= card.top)
            val rows = (0..2).map { index ->
                val title = compose.onNodeWithText(songTitle(0, index), useUnmergedTree = true).layoutBoundsInRootPx()
                val artist = compose.onNodeWithText(artistName(0, index), useUnmergedTree = true).layoutBoundsInRootPx()
                assertTrue("歌名与歌手不能重叠或越过卡片边界", title.right < artist.left && artist.right < card.right)
                assertTrue("歌手需要可见空间", artist.width > 0)
                if (index == 2) assertTrue("短歌手名不能挤占长歌名空间", artist.right >= card.right - 14 * TEST_DENSITY)
                if (index > 0) assertTrue("长歌名应优先获得空间", title.width > artist.width)
                assertTrue("歌手紧跟歌名", artist.left - title.right <= 14 * TEST_DENSITY + 1f)
                artist
            }
            rows.zipWithNext().forEach { (a, b) ->
                assertTrue("大字号时相邻行不能重叠", a.bottom <= b.top)
            }
        }
    }

    @Test fun emptyPreviewsAndLongTitlesKeepTheSameCardHeight() {
        show()
        compose.waitForIdle()
        val populated = genreCard(3).layoutBoundsInRootPx()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        cachePreviews(empty = true)
        compose.runOnIdle { visible.value = true }
        compose.waitForIdle()
        assertEquals(populated, genreCard(3).layoutBoundsInRootPx())
    }

    private fun show(paneHeight: Dp? = null, boardItems: List<BoardItem> = boards, density: Float = TEST_DENSITY) {
        OnlineCache.put("boards.kw", boardItems)
        cachePreviews(empty = false)
        MeloraSettings.leaderboardPlatform.value = "kw"
        compose.setContent {
            // 用较低测试密度让 1280dp 内容可在普通测试设备上完整测量；列数只依赖容器 dp。
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale.value)) {
                MeloraTheme {
                    Box(Modifier.requiredWidth(paneWidth.value)
                        .then(if (paneHeight == null) Modifier.fillMaxHeight() else Modifier.requiredHeight(paneHeight))
                        .padding(start = sidebarWidth.value)) {
                        if (visible.value) {
                            // 骨架只叠层测量，循环切换时保留真实页面及已加载的数据。
                            SongListStateProvider { LeaderboardScreen() }
                            if (skeleton.value) {
                                BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                    SkeletonLeaderboard(
                                        featuredLayout = leaderboardFeaturedLayout(maxWidth.value, LocalDensity.current.fontScale),
                                        genreColumns = leaderboardGenreColumnCount(maxWidth.value),
                                        modifier = Modifier.fillMaxSize().testTag("leaderboard-skeleton"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun cachePreviews(empty: Boolean) {
        boards.take(3).forEachIndexed { boardIndex, board ->
            val songs = if (empty) emptyList() else (0..2).map { songIndex ->
                OnlineSong(JSONObject().put("source", "kw").put("songmid", "${board.bangid}-$songIndex")
                    .put("img", "file:///fixture-$songIndex.jpg").put("name", songTitle(boardIndex, songIndex)).put("singer", artistName(boardIndex, songIndex)))
            }
            val page = SongPage(songs, total = songs.size, page = 1, allPage = 1)
            OnlineCache.put("boardSongsPage.kw.${board.bangid}", page)
        }
    }

    private fun assertThirdFeaturedBoardStaysAnchored(itemIndex: Int? = null, resize: () -> Unit) {
        val list = compose.onNode(hasScrollToIndexAction())
        val preview = compose.onNodeWithTag("leaderboard-featured-${boards[2].bangid}", useUnmergedTree = true)
        if (itemIndex != null) list.performScrollToIndex(itemIndex)
        compose.awaitStable(preview)
        val before = preview.layoutBoundsInRootPx()
        val listWidth = list.layoutBoundsInRootPx().width
        compose.runOnIdle(resize)
        compose.waitUntil(5_000) { list.layoutBoundsInRootPx().width != listWidth }
        compose.awaitStable(preview)
        val after = preview.layoutBoundsInRootPx()
        assertEquals("变列后第三张主榜仍应停留在相同视口位置，不能跳到垂类榜单", before.top, after.top, 1f)
    }

    private fun assertFeaturedColumns(columns: Int) {
        compose.waitForIdle()
        val previews = (0..2).map { index ->
            compose.onNodeWithText(songTitle(index, 0), useUnmergedTree = true)
                .layoutBoundsInRootPx()
        }
        previews.forEachIndexed { index, bounds ->
            if (index < columns) {
                assertEquals("同一排的预览应对齐", previews.first().top, bounds.top, 1f)
                if (index > 0) assertTrue(bounds.left > previews[index - 1].left)
            } else {
                assertTrue("下一排主榜应位于第一排下方", bounds.top > previews.first().bottom)
            }
        }
    }

    private fun genreCard(index: Int) =
        compose.onNode(hasClickAction() and hasText(boards[index].name))

    /** 滚动视口和系统区会裁切 boundsInRoot；几何对比必须使用完整布局边界，单位仍为 px。 */
    private fun SemanticsNodeInteraction.layoutBoundsInRootPx(): Rect {
        val node = fetchSemanticsNode()
        return compose.runOnIdle { Rect(node.positionInRoot, node.size.toSize()) }
    }

    private fun artistName(board: Int, song: Int) = if (song == 2) "人$board" else "艺人$board-$song" + "很长的歌手名".repeat(10)

    private fun songTitle(board: Int, song: Int) = if (song == 0) "曲$board" else "预览$board-$song" + "很长的歌曲名称".repeat(10)

    private companion object {
        const val TEST_DENSITY = 0.25f
    }
}
