package com.leyu.melora.ui.player

import android.animation.ValueAnimator
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberUpdatedState
import com.leyu.melora.ui.awaitStable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.ui.boundsInSameFrame
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.BookCatalogSnapshot
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.bookCatalogPageCacheKey
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 验证真正的播放器父手势，而非单独渲染详情；缓存章节/作品夹具，不请求网络。 */
@RunWith(AndroidJUnit4::class)
class PlayerCollectionGestureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val restoration = StateRestorationTester(compose)
    private val viewport = mutableStateOf<DpSize?>(null)
    private val originalKeepAwake = MeloraSettings.keepScreenAwake.value
    private val originalHideStatusBar = MeloraSettings.hideStatusBar.value
    private val artist = "手势测试作者"
    private val album = "手势测试专辑"
    private val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))

    @After fun cleanup() {
        MeloraSettings.keepScreenAwake.value = originalKeepAwake
        MeloraSettings.hideStatusBar.value = originalHideStatusBar
        OnlineCache.clear("book.author.$artist")
        OnlineCache.clear("catalog.artist.$artist")
        OnlineCache.clear("catalog.album.$album|$artist")
        OnlineCache.clear("playlistDetail.book.book_album_gesture-fixture")
        OnlineCache.clear("playlistDetail.book.book_album_gesture-fixture.window.1")
        OnlineCache.clear("playlistDetail.book.book_album_gesture-1")
        OnlineCache.clear("playlistDetail.book.book_album_gesture-1.window.1")
    }

    @Test fun albumScrollCannotCollapsePlayerAndToolbarBackStillWorks() {
        show()
        compose.onNodeWithContentDescription("查看专辑歌曲").performClick()
        // 听书专辑必须复用共享详情：缓存章节与选集工具栏都由公共目录页提供。
        compose.awaitStable(compose.onNodeWithTag("book-chapter-toolbar"))
        compose.onNodeWithTag("book-chapter-toolbar").assertIsDisplayed()
        compose.awaitStable(compose.onNodeWithText("测试章节2"))
        assertDetailKeepsItsPositionDuringScroll()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.awaitStable(compose.onNodeWithText("收录专辑"))
        compose.onNodeWithText("收录专辑").assertIsDisplayed()
        assertNormalPlayerCanStillCollapse()
    }

    @Test fun artistScrollCannotCollapsePlayerAndSystemBackStillWorks() {
        show()
        openArtist()
        assertDetailKeepsItsPositionDuringScroll()
        Espresso.pressBack()
        compose.awaitStable(compose.onNodeWithText("主创艺术家"))
        compose.onNodeWithText("主创艺术家").assertIsDisplayed()
        assertNormalPlayerCanStillCollapse()
    }

    private fun showArtistSearch(fetch: (Int) -> SongPage) {
        cacheArtist()
        val collection = artistCollection(null, artist)
        compose.setContent {
            CompositionLocalProvider(LocalSongListState provides shared) {
                MeloraTheme {
                    SongsCollectionPage(collection, onBack = {}, loadPage = { _, _, _, page -> fetch(page) })
                }
            }
        }
    }

    @Test fun emptyArtistWithStaleTotalHasNoPagination() {
        val requested = mutableListOf<Int>()
        showArtistSearch { page ->
            requested += page
            SongPage(emptyList(), page = page, total = 120, allPage = 4)
        }
        compose.awaitStable(compose.onNodeWithText("没有找到相关歌曲"))
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
        compose.onNodeWithText("继续查找", substring = true).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(1), requested) }
    }

    @Test fun filteredArtistHasOnlySearchContinuationUntilAMatchAppears() {
        val requested = mutableListOf<Int>()
        fun song(singer: String) = OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "fixture-artist").put("name", "匹配作品")
            .put("singer", singer).put("img", "file:///android_asset/gesture-fixture.png"))
        showArtistSearch { page ->
            requested += page
            val rows = when (page) {
                1, 3 -> listOf(song("其他歌手"))
                2 -> emptyList() // 原始页全部被屏蔽。
                4 -> if (requested.size == 4) throw IOException("查找超时") else listOf(song(artist))
                else -> error("未知页码 $page")
            }
            SongPage(rows, page = page, total = 0, allPage = 4, rawCount = 1)
        }
        compose.awaitStable(compose.onNodeWithText("找到相关歌曲", substring = true))
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(1, 2, 3), requested) }
        val more = compose.onNode(hasText("继续查找", substring = true) and hasClickAction())
        more.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        val retry = compose.onNodeWithText("查找失败，点击重试")
        compose.awaitStable(retry)
        retry.performClick()
        compose.awaitStable(compose.onNodeWithText("匹配作品"))
        more.assertDoesNotExist()
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(1, 2, 3, 4, 4), requested) }
    }

    @Test fun filteredArtistCanSwipeToAnEmptyEndAcrossAppearances() {
        val requested = mutableListOf<Int>()
        val previousTheme = MeloraSettings.themeMode.value
        val previousInk = MeloraSettings.eInkMode.value
        try {
            showArtistSearch { page ->
                requested += page
                SongPage(emptyList(), page = page, total = 0, allPage = 4, rawCount = 1)
            }
            val more = compose.onNode(hasText("继续查找", substring = true) and hasClickAction())
            for ((theme, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = theme
                    MeloraSettings.eInkMode.value = ink
                }
                compose.waitUntil(3_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                }
                compose.awaitStable(more)
                compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
            }
            compose.runOnIdle { assertEquals(listOf(1, 2, 3), requested) }
            compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
            compose.awaitStable(compose.onNodeWithText("没有找到相关歌曲"))
            more.assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf(1, 2, 3, 4), requested) }
        } finally {
            MeloraSettings.themeMode.value = previousTheme
            MeloraSettings.eInkMode.value = previousInk
        }
    }

    @Test fun albumNextPageCanRetryByTapOrSwipeAndPassAFilteredPage() {
        cacheCatalogProfile("catalog.album.$album|$artist")
        val collection = SongsCollection(
            album, "", album, "kw", albumName = album, artistName = artist, albumId = "406",
            artwork = "file:///android_asset/gesture-fixture.png",
        )
        val requested = mutableListOf<Int>()
        fun page(ids: IntRange, number: Int) = SongPage(
            ids.map { id -> OnlineSong(JSONObject()
                .put("source", "kw").put("songmid", "fixture-$id").put("name", "分页测试曲目 $id")
                .put("singer", artist).put("album", album).put("img", collection.artwork)) },
            page = number, total = 0, allPage = 3, rawCount = ids.count().coerceAtLeast(1),
        )
        compose.setContent {
            CompositionLocalProvider(LocalSongListState provides shared) {
                MeloraTheme {
                    Box(Modifier.size(350.dp, 440.dp)) {
                        SongsCollectionPage(collection, onBack = {}, loadPage = { _, _, id, number ->
                            assertEquals("406", id)
                            requested += number
                            when (number) {
                                1 -> page(1..15, number)
                                2 -> if (requested.size < 4) throw IOException("分页测试超时")
                                    else page(IntRange.EMPTY, number)
                                3 -> page(15..16, number)
                                else -> error("未知页码 $number")
                            }
                        })
                    }
                }
            }
        }

        val list = compose.onNode(hasScrollToIndexAction())
        val retry = compose.onNode(hasText("加载更多失败，点击重试") and hasClickAction())
        compose.awaitStable(compose.onNodeWithText("分页测试曲目 1"))
        repeat(14) {
            if (!retry.isDisplayed()) list.performTouchInput { swipeUp(durationMillis = 220) }
        }
        compose.awaitStable(retry)
        retry.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.runOnIdle { assertEquals(listOf(1, 2), requested) }
        compose.onNodeWithText("分页测试曲目 15").assertIsDisplayed()
        retry.performClick()
        compose.awaitStable(retry)
        compose.runOnIdle { assertEquals(listOf(1, 2, 2), requested) }

        list.performTouchInput { swipeUp(durationMillis = 220) }
        val last = compose.onNodeWithText("分页测试曲目 16")
        compose.waitUntil(5_000) { compose.runOnUiThread { requested.size == 5 } }
        list.performTouchInput { swipeUp(durationMillis = 220) }
        compose.awaitStable(last)
        compose.onAllNodesWithText("分页测试曲目 15").assertCountEquals(1)
        list.performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(listOf(1, 2, 2, 2, 3), requested) }
        retry.assertDoesNotExist()
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
    }

    @Test fun immersiveAlbumReturnsToTheSameNotesPageWithSystemBarsRestored() {
        MeloraSettings.hideStatusBar.value = false
        show(immersive = true)
        awaitSystemBars(visible = false)
        val albumEntry = compose.onNodeWithTag("immersive-album").performScrollTo()
        val initialAlbumBounds = compose.awaitStable(albumEntry)
        val notes = compose.onNodeWithTag("immersive-track-notes", useUnmergedTree = true)
        compose.mainClock.autoAdvance = false
        try {
            albumEntry.performClick()
            compose.mainClock.advanceTimeBy(48)
            notes.assertExists()
            compose.mainClock.advanceTimeBy(500)
            notes.assertExists().assertIsNotDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.awaitStable("book-chapter-toolbar")
        awaitSystemBars(visible = true)
        assertKeepAwake(false)

        compose.onNodeWithContentDescription("返回").performClick()
        awaitSystemBars(visible = false)
        assertEquals(initialAlbumBounds, compose.awaitStable(albumEntry))
        notes.assertIsDisplayed()
        compose.onNodeWithTag("book-chapter-toolbar").assertDoesNotExist()
        assertKeepAwake(true)
    }

    @Test fun immersiveAlbumSurvivesRecreationInLandscapeAndReturnsToNotes() {
        MeloraSettings.hideStatusBar.value = false
        viewport.value = DpSize(390.dp, 800.dp)
        show(immersive = true)
        compose.onNodeWithTag("immersive-album").performScrollTo().performClick()
        val toolbar = compose.onNodeWithTag("book-chapter-toolbar")
        compose.awaitStable(toolbar)
        compose.awaitStable(compose.onNodeWithText("测试章节2"))
        awaitSystemBars(visible = true)
        assertKeepAwake(false)

        compose.runOnIdle { viewport.value = DpSize(900.dp, 600.dp) }
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(toolbar)
        compose.awaitStable(compose.onNodeWithText("测试章节2"))
        awaitSystemBars(visible = true)
        assertKeepAwake(false)

        Espresso.pressBack()
        val notes = compose.onNodeWithTag("immersive-track-notes", useUnmergedTree = true)
        compose.awaitStable(notes)
        notes.assertIsDisplayed()
        awaitSystemBars(visible = false)
        assertKeepAwake(true)
        toolbar.assertDoesNotExist()

        Espresso.pressBack()
        compose.awaitStable("player-expanded-layout")
        Espresso.pressBack()
        compose.awaitStable("player-mini-track")
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable("player-mini-track")
        toolbar.assertDoesNotExist()
        awaitSystemBars(visible = true)
        assertKeepAwake(false)
    }

    @Test fun normalArtistDetailSurvivesBackgroundAndStateRestoration() {
        show()
        openArtist()
        val works = compose.onNodeWithText("听书作品")
        compose.awaitStable(works)
        assertKeepAwake(false)

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(5_000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(works)
        works.assertIsDisplayed()
        assertKeepAwake(false)

        Espresso.pressBack()
        compose.awaitStable(compose.onNodeWithText("主创艺术家"))
        works.assertDoesNotExist()
        assertKeepAwake(true)
    }

    @Test fun immersiveArtistAndAlbumRestoreAndReturnOneLevelAtATime() {
        OnlineCache.put(bookCatalogPageCacheKey("playlistDetail.book.book_album_gesture-1", 1), KwBookApi.BookChapters(
            listOf(OnlineSong(JSONObject().put("source", "kw").put("songmid", "author-first-chapter")
                .put("name", "测试作品首集").put("singer", artist).put("albumId", "gesture-1")
                .put("albumName", "测试作品1").put("isBookChapter", true))),
            false,
        ))
        show(immersive = true)
        val notes = compose.onNodeWithTag("immersive-track-notes", useUnmergedTree = true)
        compose.onNodeWithTag("immersive-artist").performScrollTo().performClick()
        val works = compose.onNodeWithText("听书作品")
        compose.awaitStable(works)
        notes.assertExists().assertIsNotDisplayed()
        assertKeepAwake(false)

        compose.onNodeWithText("测试作品1").performClick()
        val chapter = compose.onNodeWithText("测试作品首集")
        compose.awaitStable(chapter)
        assertKeepAwake(false)
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(chapter)
        chapter.assertIsDisplayed()
        assertKeepAwake(false)
        Espresso.pressBack()
        compose.awaitStable(works)
        notes.assertIsNotDisplayed()
        assertKeepAwake(false)

        Espresso.pressBack()
        compose.awaitStable(notes)
        notes.assertIsDisplayed()
        works.assertDoesNotExist()
        assertKeepAwake(true)
    }

    @Test fun cancelingImmersiveArtistPushRestoresTheNotesPage() {
        assumeTrue(ValueAnimator.areAnimatorsEnabled() && !MeloraSettings.eInkMode.value)
        show(immersive = true)
        val artistEntry = compose.onNodeWithTag("immersive-artist").performScrollTo()
        val notes = compose.onNodeWithTag("immersive-track-notes", useUnmergedTree = true)
        val back = compose.onNodeWithContentDescription("返回")
        compose.mainClock.autoAdvance = false
        try {
            artistEntry.performClick()
            compose.mainClock.advanceTimeBy(48)
            notes.assertExists()
            back.assertExists()
            Espresso.pressBack()
            compose.mainClock.advanceTimeBy(500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        notes.assertIsDisplayed()
        back.assertDoesNotExist()
        assertKeepAwake(true)
    }

    @Test fun audioQualityOpensSignalChainAndBackReturnsToTheInformationPage() {
        show()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val action = compose.onNode(hasText("播放音质") and hasClickAction())
        action.performScrollTo().assertIsDisplayed().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            context.getString(R.string.audio_signal_open),
            action.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        action.performTouchInput { click() }
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.audio_signal_title)).assertIsDisplayed()
        Espresso.pressBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        action.assertIsDisplayed()
    }

    @Test fun audioQualityPressMatchesCreditRowsAcrossAppearances() {
        cacheArtist()
        val previousTheme = MeloraSettings.themeMode.value
        val previousInk = MeloraSettings.eInkMode.value
        var opened = 0
        try {
            compose.setContent {
                MeloraTheme {
                    PlayerAppearanceProvider(dark = MeloraAppearance.isDark) {
                        Box(Modifier.fillMaxSize().background(LocalPlayerColors.current.background)) {
                            AudioInfoPage(
                                artwork = testPlayerArtwork(), immersive = false,
                                track = UiTrack("press-fixture", "测试曲目", artist, album, source = "kw"),
                                audioSpec = null, source = PlaybackSourceInfo("本地媒体"), lyricSource = null,
                                onOpenAudioSignal = { opened++ }, onOpenAlbum = { opened++ },
                                onOpenArtist = { opened++ }, compact = false, twoPanes = false,
                            )
                        }
                    }
                }
            }
            for ((theme, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = theme
                    MeloraSettings.eInkMode.value = ink
                }
                compose.waitUntil(3_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                }
                for (label in listOf("收录专辑", "主创艺术家", "播放音质")) {
                    val row = compose.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed()
                    val bounds = compose.awaitStable(row)
                    val idle = row.captureToImage().toPixelMap()
                    val y = idle.height / 2
                    val x = (idle.width / 2 until idle.width).first { idle[it, y] == idle[1, 1] }
                    row.performTouchInput { down(center) }
                    try {
                        compose.mainClock.advanceTimeBy(640)
                        val held = row.captureToImage().toPixelMap()
                        assertEquals(bounds, compose.boundsInSameFrame(row).single())
                        assertEquals("按压不覆盖圆角外的背景，$label", idle[1, 1], held[1, 1])
                        assertEquals("只有墨水屏会填充留白区域，$label", ink, idle[x, y] != held[x, y])
                        assertTrue("按住时有可见反馈，$label", (0 until idle.height).any { line ->
                            (0 until idle.width / 2).any { column -> idle[column, line] != held[column, line] }
                        })
                    } finally {
                        row.performTouchInput { cancel() }
                    }
                    val released = row.captureToImage().toPixelMap()
                    assertEquals(idle[x, y], released[x, y])
                }
                compose.runOnIdle { assertEquals(0, opened) }
            }
        } finally {
            MeloraSettings.themeMode.value = previousTheme
            MeloraSettings.eInkMode.value = previousInk
        }
    }

    @Test fun creditsPrecedeMetadataAndSourceFollowsTheReadingPane() {
        cacheArtist()
        val sample = mutableStateOf(0)
        val wide = mutableStateOf(false)
        val largeText = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, if (largeText.value) 1.6f else 1f)) {
                PlayerAppearanceProvider(dark = wide.value, eInk = largeText.value) {
                    Box(Modifier.size(if (largeText.value) 300.dp else 360.dp, if (largeText.value) 220.dp else 480.dp)) {
                        val resolving = sample.value == 1
                        val title = if (sample.value == 0) album else "电视剧《难哄》影视原声带·只喜欢你 Love Moments"
                        AudioInfoPage(
                            artwork = testPlayerArtwork(), immersive = false,
                            track = UiTrack("info-${sample.value}", "测试曲目", artist, title, source = "kw"),
                            audioSpec = when (sample.value) {
                                0 -> AudioSpecification("audio/flac", 48_000, -1, bitDepth = 16)
                                1 -> null
                                else -> AudioSpecification("audio/flac", 192_000, 4_812_000, bitDepth = 24)
                            },
                            source = if (resolving) PlaybackSourceInfo("正在解析…") else PlaybackSourceInfo("乐清风", "已启用自动换源"),
                            lyricSource = if (resolving) null else "本地文件",
                            onOpenAudioSignal = {}, onOpenAlbum = {}, onOpenArtist = null,
                            compact = false, twoPanes = wide.value,
                        )
                    }
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("乐清风\n已启用自动换源"))
        val (record, singer, audio) = compose.boundsInSameFrame(
            compose.onNodeWithText("收录专辑"), compose.onNodeWithText("主创艺术家"), compose.onNodeWithText("音频信息"),
        )
        assertEquals(record.left, singer.left, 1f)
        assertTrue(record.bottom < singer.top && singer.bottom < audio.top)
        compose.onNodeWithContentDescription("查看歌手歌曲").assertDoesNotExist()
        compose.onNodeWithText("FLAC · 16 bit · 48 kHz").assertIsDisplayed()
        fun anchors() = compose.boundsInSameFrame(
            compose.onNodeWithContentDescription("查看专辑歌曲"),
            compose.onNodeWithText("主创艺术家"), compose.onNodeWithText("音频信息"),
            compose.onNodeWithText("歌曲来源"), compose.onNodeWithText("播放音质"),
            compose.onNodeWithText("播放源"), compose.onNodeWithText("歌词来源"),
        )
        val initial = anchors()
        compose.runOnIdle { sample.value = 1 }
        compose.onNodeWithText("正在解析…").assertIsDisplayed()
        assertEquals(initial, anchors())
        compose.runOnIdle { sample.value = 2 }
        compose.onNodeWithText("FLAC · 24 bit · 192 kHz").assertIsDisplayed()
        assertEquals(initial, anchors())
        compose.runOnIdle { wide.value = true }
        compose.awaitStable(compose.onNodeWithText("乐清风 · 已启用自动换源"))
        val inline = anchors()
        compose.runOnIdle { sample.value = 1 }
        assertEquals(inline, anchors())
        compose.runOnIdle {
            sample.value = 2
            largeText.value = true
        }
        compose.onNodeWithText("本地文件").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("歌词来源").assertIsDisplayed()
        compose.onNodeWithText("乐清风\n已启用自动换源").assertIsDisplayed()
        fun bottomRows() = compose.boundsInSameFrame(compose.onNodeWithText("歌词来源"), compose.onNodeWithText("播放源"))
        val scrolled = bottomRows()
        compose.runOnIdle { sample.value = 1 }
        assertEquals(scrolled, bottomRows())
        compose.runOnIdle { sample.value = 2 }
        assertEquals(scrolled, bottomRows())
    }

    private fun cacheArtist() = cacheCatalogProfile("catalog.artist.$artist")

    private fun cacheCatalogProfile(key: String) {
        // 元数据走本地夹具，确保 UI 回归可以离线运行。
        val cached = Class.forName("com.leyu.melora.playback.sdk.CatalogMetadata\$Cached")
            .declaredConstructors.single().apply { isAccessible = true }.newInstance(null)
        OnlineCache.put(key, cached)
    }

    private fun awaitSystemBars(visible: Boolean) {
        compose.waitUntil("状态栏和导航栏可见性应为 $visible", 5_000) {
            compose.runOnUiThread {
                val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                insets != null && insets.isVisible(WindowInsetsCompat.Type.statusBars()) == visible &&
                    insets.isVisible(WindowInsetsCompat.Type.navigationBars()) == visible
            }
        }
    }

    private fun assertKeepAwake(expected: Boolean) {
        compose.runOnUiThread {
            assertEquals(expected, compose.activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
        }
    }

    private fun show(immersive: Boolean = false) {
        MeloraSettings.keepScreenAwake.value = true
        cacheArtist()
        val chapters = (1..40).map { index -> OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "gesture-$index").put("name", "测试章节$index")
            .put("singer", artist).put("albumName", album).put("albumId", "gesture-fixture")
            .put("img", "file:///android_asset/gesture-fixture.png").put("isBookChapter", true)) }
        OnlineCache.put(bookCatalogPageCacheKey("playlistDetail.book.book_album_gesture-fixture", 1), KwBookApi.BookChapters(chapters, false))
        OnlineCache.put("book.author.$artist", BookCatalogSnapshot((1..20).map { index ->
            OnlinePlaylist(JSONObject().put("id", "book_album_gesture-$index").put("name", "测试作品$index")
                .put("kind", "book").put("source", "kw").put("author", artist))
        }, page = 1, hasMore = false))
        val state = PlayerUiState(current = UiTrack.fromOnline(chapters.first()))
        restoration.setContent {
            CompositionLocalProvider(LocalSongListState provides shared) {
                MeloraTheme {
                    val player: @Composable () -> Unit = {
                        ContinuousPlayerSheet(rememberUpdatedState(state), Modifier.fillMaxSize())
                    }
                    val size = viewport.value
                    if (size == null) player()
                    else BoxWithConstraints(Modifier.fillMaxSize()) {
                        val portrait = size.width < size.height
                        val density = if (portrait) LocalDensity.current else Density(
                            minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value),
                        )
                        val width = if (portrait) minOf(size.width, maxHeight * 0.65f) else size.width
                        CompositionLocalProvider(LocalDensity provides density) {
                            Box(Modifier.size(width, size.height)) { player() }
                        }
                    }
                }
            }
        }
        val miniTitle = compose.onAllNodesWithText("测试章节1", substring = true).onLast()
        compose.awaitStable(miniTitle)
        miniTitle.performClick()
        compose.awaitStable("player-heading")
        compose.awaitStable("player-pages")
        assertKeepAwake(true)
        if (immersive) {
            val artwork = compose.onNodeWithTag("player-artwork")
            compose.awaitStable(artwork)
            artwork.performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            val immersion = compose.onNodeWithTag("player-cover-immersive").performScrollTo()
            compose.awaitStable(immersion)
            immersion.performSemanticsAction(SemanticsActions.OnClick)
            // 封面选择器是独立窗口，等它完全退出并归还焦点，才能检查宿主的常亮标记。
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("player-cover-picker").fetchSemanticsNodes().isEmpty() &&
                    compose.runOnUiThread { compose.activity.hasWindowFocus() }
            }
            val pages = compose.onNodeWithTag("player-pages")
            compose.awaitStable("player-page-1")
            assertKeepAwake(true)
            pages.performTouchInput { swipeLeft() }
            compose.awaitStable("player-page-2")
            assertKeepAwake(true)
            pages.performTouchInput { swipeRight() }
            compose.awaitStable("player-page-1")
        }
        // 宽屏初始是歌词页，信息在右侧；不能套用手机从封面向右划的页序。
        val infoTab = listOf("player-compact-tab-0", "player-page-tab-0").firstOrNull {
            compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty()
        }
        if (infoTab != null) {
            compose.onNodeWithTag(infoTab).performClick()
        } else {
            compose.onNodeWithTag("player-pages").performTouchInput { swipeRight() }
        }
        compose.awaitStable(compose.onNodeWithText("收录专辑"))
        compose.onNodeWithText("收录专辑").assertIsDisplayed()
        assertKeepAwake(true)
    }

    private fun openArtist() {
        val artistAction = compose.onNodeWithContentDescription("查看歌手歌曲")
        compose.awaitStable(artistAction)
        artistAction.performClick()
    }

    private fun assertDetailKeepsItsPositionDuringScroll() {
        // DetailPageHost 入场完成后再检查工具栏，避免采样进场动画的中间态。
        compose.awaitStable(compose.onNodeWithContentDescription("返回"))
        assertKeepAwake(false)
        val back = compose.onNodeWithContentDescription("返回").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { swipeUp() }
        repeat(4) {
            compose.onRoot().performTouchInput {
                swipe(Offset(center.x, height * .3f), Offset(center.x, height * .85f), 180)
            }
            val after = compose.onNodeWithContentDescription("返回").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals("滚动不能把整张播放器往下拖", back.top, after.top, 1f)
        }
    }

    private fun assertNormalPlayerCanStillCollapse() {
        assertKeepAwake(true)
        compose.onRoot().performTouchInput {
            // 宽屏阅读区禁止下拉收起，真实收起手势应从左侧封面区开始。
            swipe(Offset(width * .22f, height * .25f), Offset(width * .22f, height * .9f), 220)
        }
        compose.onNodeWithTag("player-pages").assertIsNotDisplayed()
        assertKeepAwake(false)
    }
}
