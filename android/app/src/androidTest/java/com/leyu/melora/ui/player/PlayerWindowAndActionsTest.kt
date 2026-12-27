package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 仅在隔离包运行。替换 Compose 播放快照，不启动音频输出，不访问线上封面。 */
@RunWith(AndroidJUnit4::class)
class PlayerWindowAndActionsTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(
        effectContext = object : MotionDurationScale { override val scaleFactor = 0f },
    ))

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tracks = listOf("A", "B").map { suffix ->
        val song = OnlineSong(JSONObject()
            .put("source", "local")
            .put("songmid", "ui-probe-$suffix")
            .put("name", "测试曲目 $suffix")
            .put("singer", "测试作者")
            .put("img", "android.resource://${context.packageName}/${R.drawable.ic_melora_logo}"))
        UiTrack.fromOnline(song).copy(artwork = null)
    }
    private val playing = mutableStateOf(PlayerUiState(
        current = tracks.first(), currentIndex = 0, queue = tracks, ready = true, durationMs = 120_000L,
    ))
    private val oldProtection = MeloraSettings.screenProtection.value
    private val oldAwake = MeloraSettings.keepScreenAwake.value
    private val oldCover = MeloraSettings.playerCoverStyle.value
    private val oldLyrics = MeloraSettings.miniLyricsEnabled.value
    private val oldStatus = MeloraSettings.hideStatusBar.value
    private lateinit var back: PlayerSheetBackState

    @After fun restore() {
        MeloraSettings.screenProtection.value = oldProtection
        MeloraSettings.keepScreenAwake.value = oldAwake
        MeloraSettings.miniLyricsEnabled.value = oldLyrics
        MeloraSettings.playerCoverStyle.value = oldCover
        MeloraSettings.hideStatusBar.value = oldStatus
    }

    private fun show(size: DpSize, scale: Float, miniLyrics: Boolean) {
        MeloraSettings.miniLyricsEnabled.value = miniLyrics
        MeloraSettings.playerCoverStyle.value = PlayerCoverStyle.Default
        MeloraSettings.hideStatusBar.value = false
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, scale),
                    LocalSongListState provides shared,
                ) {
                    MeloraTheme {
                        back = rememberPlayerSheetBackState()
                        ContinuousPlayerSheet(playback = playing, modifier = Modifier.fillMaxSize(), backState = back)
                    }
                }
            }
        }
        compose.awaitStable("player-mini-track")
        compose.onNodeWithTag("player-mini-track").performClick()
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
        }
        compose.awaitStable(if (size.width > size.height) "player-compact-shared-transport" else "player-heading")
    }

    @Test fun protectedInformationPageCollapsesOnFirstFastSwipeWithoutAnimations() {
        MeloraSettings.keepScreenAwake.value = true
        MeloraSettings.screenProtection.value = true
        show(DpSize(360.dp, 680.dp), 1f, true)
        compose.onNodeWithTag("player-pages").performTouchInput { swipeRight() }
        compose.awaitStable("player-page-0")
        compose.onNodeWithTag("player-pages").performTouchInput {
            swipe(Offset(width * .22f, height * .2f), Offset(width * .22f, height * .94f), 220)
        }
        compose.onNodeWithTag("player-pages").assertIsNotDisplayed()
        compose.runOnIdle {
            assertEquals(PlayerSheetAnchor.Collapsed, back.sheet.settledValue)
            assertTrue(!back.ownsBack)
        }
    }

    @Test fun addToPlaylistStaysBoundToTheSongThatOpenedTheSheet() {
        val file = UserLibrary::class.java.getDeclaredField("file").apply { isAccessible = true }
        val readable = UserLibrary::class.java.getDeclaredField("hasReadablePrimary").apply { isAccessible = true }
        val originalFile = file.get(UserLibrary)
        val originalReadable = readable.getBoolean(UserLibrary)
        val originalPlaylists = UserLibrary.playlists.value
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "player-library-").toFile()
        try {
            file.set(UserLibrary, File(root, "user-library.json"))
            readable.setBoolean(UserLibrary, false)
            UserLibrary.playlists.value = emptyList()
            val playlist = UserLibrary.createPlaylist("操作目标")
            show(DpSize(360.dp, 680.dp), 1f, true)
            val more = compose.onNodeWithContentDescription("更多操作")
            compose.awaitStable(more)
            more.performClick()
            val add = compose.onNodeWithText("添加到歌单")
            compose.awaitStable(add)
            add.performClick()
            val row = compose.onNodeWithText(playlist.name)
            compose.awaitStable(row)
            compose.runOnIdle {
                playing.value = playing.value.copy(current = tracks[1], currentIndex = 1)
            }
            compose.waitForIdle()
            compose.awaitStable(row)
            row.performClick()
            compose.waitUntil(5_000) {
                UserLibrary.playlists.value.any { it.id == playlist.id && it.songs.isNotEmpty() }
            }
            val saved = UserLibrary.playlists.value.single { it.id == playlist.id }.songs.map { it.audioUid }
            assertEquals("选择目标歌单时换歌不能替换待加入歌曲", listOf(tracks.first().audioUid), saved)
        } finally {
            UserLibrary.playlists.value = originalPlaylists
            readable.setBoolean(UserLibrary, originalReadable)
            file.set(UserLibrary, originalFile)
            root.deleteRecursively()
        }
    }

    private fun awaitQueue() {
        try {
            compose.awaitStable("playback-queue-list")
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("队列未进入可见区域，转场=${back.transition}\n${compose.onRoot().printToString()}", timeout)
        }
    }

    @Test fun narrowSplitKeepsAllSecondaryActionsOnOneLine() {
        show(DpSize(258.dp, 510.dp), 1f, false)
        compose.onNodeWithTag("player-artwork").assertWidthIsAtLeast(120.dp)
        val buttons = listOf(
            hasContentDescription("循环模式"), hasContentDescription("定时与播放设置"),
            hasContentDescription("音效设置") or hasContentDescription("音效已开启"),
            hasContentDescription("播放队列"), hasContentDescription("更多操作"),
        ).map { compose.onNode(it).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot }
        assertTrue("窄窗按钮需要同排且互不覆盖 $buttons", buttons.zipWithNext().all { (a, b) ->
            kotlin.math.abs(a.center.y - b.center.y) <= 1f && a.right <= b.left
        })
    }

    @Test fun shortPortraitReservesSpaceForArtworkAndWholeMiniLines() {
        show(DpSize(390.dp, 425.dp), 1f, true)
        compose.onNodeWithTag("player-artwork").assertWidthIsAtLeast(94.dp)
        val preview = compose.onNodeWithTag("player-mini-lyrics").assertIsDisplayed().getUnclippedBoundsInRoot()
        val height = preview.bottom - preview.top
        assertTrue("迷你歌词按整行收起 $preview", height in 77.dp..79.dp || height in 131.dp..133.dp)
    }

    @Test fun largeFontSquarePlayerKeepsCurrentLineReadable() {
        show(DpSize(300.dp, 300.dp), 1.8f, true)
        val cover = compose.onNodeWithTag("player-artwork").assertWidthIsAtLeast(40.dp).fetchSemanticsNode().boundsInRoot
        // Android 14 及以上按实际字号非线性缩放。
        val line = with(Density(1f, 1.8f)) { 24.sp.toDp() }
        val lyrics = compose.onNodeWithTag("player-mini-lyrics").assertHeightIsAtLeast(line).fetchSemanticsNode().boundsInRoot
        assertTrue("封面与当前句不能重叠 $cover $lyrics", !cover.overlaps(lyrics))
    }

    @Test fun squarePlayerKeepsCoverAndReadingPagesReachable() {
        show(DpSize(300.dp, 300.dp), 1.8f, false)
        val heading = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot
        val transport = compose.onNodeWithTag("player-transport").fetchSemanticsNode().boundsInRoot
        fun height(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.height } ?: 0f
        val pages = height("player-pages")
        val cover = height("player-artwork")
        assertTrue("300×300 @1.8 标题=$heading 控制栏=$transport 分页高度=$pages 封面高度=$cover",
            pages > 0f && cover > 0f)
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.awaitStable("player-full-lyrics")
        compose.onNodeWithContentDescription("展开歌词设置").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("播放队列").performClick()
        awaitQueue()
        compose.onNodeWithTag("queue-track-0").assertIsDisplayed()
    }

    @Test fun shortSharedTransportLeavesQueueActionsAndLastTrackReachable() {
        show(DpSize(300.dp, 220.dp), 1.8f, true)
        compose.awaitStable("player-full-lyrics")
        val seek = compose.onNodeWithTag("player-seek-slider")
        if (!seek.isDisplayed()) seek.performScrollTo()
        seek.assertIsDisplayed()
        compose.onNodeWithContentDescription("播放队列").performClick()
        awaitQueue()
        val list = compose.onNodeWithTag("playback-queue-list")
        list.performScrollToNode(hasTestTag("queue-track-1"))
        compose.onNodeWithTag("queue-track-1").assertIsDisplayed()
        compose.onNodeWithTag("queue-remove-1").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("清除").assertIsDisplayed().assertHasClickAction()
        compose.onNode(hasContentDescription("收起播放队列") and
            hasAnyAncestor(hasTestTag("player-compact-shared-transport"))).assertIsDisplayed().performClick()
        compose.awaitStable("player-full-lyrics")
    }
}
