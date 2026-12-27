package com.leyu.melora.ui.player

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.ui.awaitStable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import kotlin.math.abs
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.theme.MeloraAppearance
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerLyricsPagingTest {
    @get:Rule val compose = createComposeRule()
    private val originalMiniLyrics = MeloraSettings.miniLyricsEnabled.value
    private val originalLyricsConfig = MeloraSettings.playerLyrics.value

    @After fun restoreSettings() {
        MeloraSettings.miniLyricsEnabled.value = originalMiniLyrics
        MeloraSettings.playerLyrics.value = originalLyricsConfig
    }

    private lateinit var lastVisual: PlayerPageVisual
    private val currentTrack = mutableStateOf(UiTrack("paging-test", "测试歌曲", "测试歌手", "测试专辑"))
    private val currentLines = mutableStateOf<List<LyricLine>>(emptyList())
    private val immersiveState = mutableStateOf(false)
    private val coverStyleState = mutableStateOf(PlayerCoverStyle.Default)
    private val resizedViewport = mutableStateOf<DpSize?>(null)
    private val testDensity = mutableStateOf<Density?>(null)

    private fun showPlayer(
        immersive: Boolean = false,
        wide: Boolean = false,
        tall: Boolean = false,
        miniLyrics: Boolean = true,
        coverStyle: PlayerCoverStyle = PlayerCoverStyle.Default,
        motionEnabled: Boolean = true,
        lines: List<LyricLine> = listOf(
            LyricLine(0, "点击迷你歌词翻页", words = listOf(LyricWord("点击迷你歌词翻页", 0L, 3_000L))),
            LyricLine(5_000, "下一句歌词"),
        ),
    ) {
        currentLines.value = lines
        coverStyleState.value = coverStyle
        immersiveState.value = immersive
        MeloraSettings.miniLyricsEnabled.value = miniLyrics
        val position = mutableLongStateOf(2_000)
        compose.setContent {
            // 在竖屏测试设备内承载720dp宽视口，不让requiredSize溢出物理屏幕影响手势坐标。
            val host = LocalDensity.current
            val density = testDensity.value ?: if (wide || tall) Density(1f) else host
            // requiredSize 模拟分屏时系统栏仍以宿主像素传入，补偿密度差，保证它只占真实的 dp 高度。
            val insetAdjustment = testDensity.value?.let { simulated ->
                val bars = WindowInsets.safeDrawing
                val pixels = bars.getTop(host) + bars.getBottom(host)
                with(simulated) { pixels.toDp() } - with(host) { pixels.toDp() }
            } ?: 0.dp
            CompositionLocalProvider(LocalDensity provides density) {
            PlayerAppearanceProvider(dark = !MeloraAppearance.isEInk) {
                FullPlayerPageContent(
                    miniLyricsEnabled = MeloraSettings.miniLyricsEnabled.collectAsStateWithLifecycle().value,
                    state = PlayerUiState(current = currentTrack.value, durationMs = 180_000),
                    sampledPosition = position,
                    immersive = immersiveState.value, onImmersiveChange = { immersiveState.value = it },
                    lyricPosition = position, motionEnabled = motionEnabled,
                    lyricFrame = rememberLyricFrame(currentLines.value, position), lyricLines = currentLines.value,
                    onOpenQueue = {}, onCloseQueue = {}, queuePagerState = rememberPagerState { 2 },
                    onArtworkPositioned = {}, artworkAlpha = { 1f },
                    playerArtwork = testPlayerArtwork(),
                    coverStyle = coverStyleState.value, artworkRotation = { 0f },
                    detailTarget = null, onDetailChange = {},
                    onPageVisualChanged = { lastVisual = it },
                    modifier = (resizedViewport.value?.let { Modifier.requiredSize(it.width, it.height + insetAdjustment) } ?: when {
                        wide -> Modifier.requiredSize(720.dp, 360.dp)
                        tall -> Modifier.requiredSize(400.dp, 900.dp)
                        // 本组默认验证手机的封面page1→歌词page2；不能随平板宿主变成双栏两页。
                        else -> Modifier.requiredSize(360.dp, 640.dp)
                    }).background(Color.Black),
                )
            }
            }
        }
        compose.waitForIdle()
        compose.awaitStable("player-artwork")
        if (immersive) {
            compose.onNodeWithTag("player-heading").assertDoesNotExist()
            compose.onNodeWithTag("player-transport").assertDoesNotExist()
        }
    }

    @Test fun switchingScriptsKeepsPosterAndCoverStill() {
        showPlayer(tall = true, miniLyrics = false)
        assertStableTrackChange("player-poster-heading")
    }

    @Test fun miniLyricsSkipTransientFallbackAndKeepCircleStill() {
        showPlayer(tall = true, coverStyle = PlayerCoverStyle.Circle)
        assertStableTrackChange("player-mini-lyrics")
    }

    private fun titleNode(title: String, tag: String) = compose.onNode(
        hasText(title) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true,
    )

    @Test fun posterKeepsBothLinesAtFractionalDensities() = checkHeadingLines(poster = true)

    @Test fun topHeadingKeepsBothLinesAtFractionalDensities() = checkHeadingLines(poster = false)

    private fun checkHeadingLines(poster: Boolean) {
        val tag = if (poster) "player-poster-heading" else "player-heading"
        resizedViewport.value = DpSize(320.dp, 568.dp)
        currentTrack.value = UiTrack("tea", "茶馆", "义掌柜&一棵小葱", "茶馆")
        testDensity.value = Density(1.375f)
        showPlayer(miniLyrics = !poster, motionEnabled = false)
        for (density in listOf(Density(1.375f), Density(1.5f, 1.3f), Density(2.125f, 1.6f))) {
            compose.runOnIdle { testDensity.value = density }
            compose.awaitStable(tag)
            fun boundsOf(text: String): Rect {
                val node = titleNode(text, tag).assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                val layout = layouts.single()
                assertTrue("$tag $text $density 字形超出行高 ${layout.size} / ${layout.getLineBottom(0)}",
                    !layout.didOverflowHeight && layout.getLineBottom(0) <= layout.size.height)
                return node.fetchSemanticsNode().boundsInRoot
            }
            val title = boundsOf("茶馆")
            val subtitle = boundsOf("义掌柜&一棵小葱 · 茶馆")
            val heading = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue(title.top >= heading.top && title.bottom <= subtitle.top && subtitle.bottom <= heading.bottom)
        }
    }

    @Test fun disabledMotionReplacesTitleInPlace() = assertInstantTitleChange(eInk = false)

    @Test fun inkModeReplacesTitleInPlace() = assertInstantTitleChange(eInk = true)

    private fun assertInstantTitleChange(eInk: Boolean) {
        val original = MeloraAppearance.mode
        try {
            MeloraAppearance.isEInk = eInk
            showPlayer(tall = true, motionEnabled = eInk)
            val old = titleNode(currentTrack.value.title, "player-heading")
            val start = old.fetchSemanticsNode().positionInRoot.x
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { currentTrack.value = UiTrack("next", "下一首歌", "歌手", "专辑") }
            compose.mainClock.advanceTimeBy(64)
            old.assertDoesNotExist()
            val next = titleNode("下一首歌", "player-heading").assertIsDisplayed()
            assertEquals(start, next.fetchSemanticsNode().positionInRoot.x, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraAppearance.mode = original
        }
    }

    private fun assertStableTrackChange(caption: String) {
        val tags = listOf("player-heading", "player-artwork", caption, "player-transport")
        val titleTag = if (caption == "player-poster-heading") caption else "player-heading"
        fun geometry() = tags.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        fun preview(text: String) = compose.onNode(
            hasText(text) and hasAnyAncestor(hasTestTag("player-mini-lyrics")), useUnmergedTree = true,
        )
        val original = geometry()
        compose.mainClock.autoAdvance = false
        try {
            for (track in listOf(
                UiTrack("air", "Suite No. 3 in D, BWV 1068:2. Air", "Johann Sebastian Bach", "Air"),
                UiTrack("song", "ヤキモチ", "高橋優", "今、そこにある明滅と群生"),
            )) {
                val old = titleNode(currentTrack.value.title, titleTag)
                val start = old.fetchSemanticsNode().positionInRoot.x
                val next = titleNode(track.title, titleTag)
                compose.runOnIdle {
                    currentTrack.value = track
                    currentLines.value = emptyList()
                }
                compose.mainClock.advanceTimeBy(64)
                assertEquals(original, geometry())
                assertTrue("旧歌名应从左侧退出", old.fetchSemanticsNode().positionInRoot.x < start)
                val entering = next.fetchSemanticsNode().positionInRoot.x
                preview("暂无歌词").assertDoesNotExist()
                preview("点击迷你歌词翻页").assertDoesNotExist()
                val credit = "作曲: ${track.artist}"
                compose.runOnIdle { currentLines.value = listOf(LyricLine(0, credit)) }
                compose.mainClock.advanceTimeBy(80)
                assertEquals(original, geometry())
                val middle = next.fetchSemanticsNode().positionInRoot.x
                compose.mainClock.advanceTimeBy(480)
                assertEquals(original, geometry())
                val settled = next.fetchSemanticsNode().positionInRoot.x
                assertTrue("新歌名应从右侧滑入并停稳", entering > middle && middle > settled)
                old.assertDoesNotExist()
                if (caption == "player-mini-lyrics") preview(credit).assertIsDisplayed()
            }
            if (caption == "player-mini-lyrics") {
                compose.runOnIdle {
                    currentTrack.value = UiTrack("missing", "纯音乐", "歌手", "")
                    currentLines.value = emptyList()
                }
                compose.mainClock.advanceTimeBy(650)
                preview("暂无歌词").assertIsDisplayed()
                assertEquals(original, geometry())
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun squareCoverWithoutMiniLyricsSharesVerticalFreeSpace() {
        showPlayer(tall = true, miniLyrics = false)
        compose.onNodeWithTag("player-mini-lyrics").assertDoesNotExist()
        assertCoverCenteredWithoutLyrics()
    }

    @Test fun posterSharesOneColumnAcrossSplitSizesAndTrackChanges() {
        resizedViewport.value = DpSize(835.dp, 800.dp)
        testDensity.value = Density(1f)
        showPlayer(miniLyrics = false, motionEnabled = false)
        fun bounds(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        // Slider 的语义范围两侧各扩展 10dp，比较实际承载轨道的内容列。
        fun checkColumn() {
            compose.awaitStable("player-transport-content")
            val cover = bounds("player-artwork")
            val title = bounds("player-poster-heading")
            val seek = bounds("player-transport-content")
            for (rect in listOf(title, seek)) {
                assertEquals("左边缘 ${resizedViewport.value}", cover.left, rect.left, 1f)
                assertEquals("右边缘 ${resizedViewport.value}", cover.right, rect.right, 1f)
            }
            assertTrue("封面和标题之间留白 ${title.top - cover.bottom}", title.top - cover.bottom in 19f..25f)
            assertTrue(title.bottom <= seek.top)
        }
        checkColumn()
        val original = bounds("player-transport-content")
        compose.runOnIdle {
            currentTrack.value = UiTrack("poster-long", "凌晨四点的海岸线 · 钢琴与弦乐特别版（现场录音）", "纸飞机乐队", "日落收藏家")
        }
        checkColumn()
        assertEquals(original, bounds("player-transport-content"))
        val square = bounds("player-artwork")
        val title = bounds("player-poster-heading")
        for (style in PlayerCoverStyle.entries - PlayerCoverStyle.Default) {
            compose.runOnIdle { coverStyleState.value = style }
            val artwork = compose.awaitStable("player-artwork")
            assertEquals("$style 海报圆心 X", square.center.x, artwork.center.x, 1f)
            assertEquals("$style 海报圆心 Y", square.center.y, artwork.center.y, 1f)
            assertEquals("$style 海报封面直径", square.width * 0.96f, artwork.width, 1f)
            assertEquals(title, bounds("player-poster-heading"))
            assertEquals(original, bounds("player-transport-content"))
        }
        compose.runOnIdle { coverStyleState.value = PlayerCoverStyle.Default }
        for (size in listOf(DpSize(600.dp, 800.dp), DpSize(780.dp, 1000.dp), DpSize(390.dp, 840.dp))) {
            compose.runOnIdle { resizedViewport.value = size }
            checkColumn()
        }
        // 固定封面区可用高度，复现大安全区下封面刚好小于 320dp 的情形。
        val pane = compose.awaitStable("player-page-1")
        compose.runOnIdle {
            resizedViewport.value = DpSize(600.dp, 840.dp + (380f - pane.height).dp)
        }
        checkColumn()
        assertTrue(bounds("player-artwork").width in 272f..319f)
        compose.runOnIdle {
            resizedViewport.value = DpSize(720.dp, 560.dp)
            testDensity.value = Density(1f, 1.5f)
        }
        compose.awaitStable("player-transport-content")
        val shortSeek = bounds("player-transport-content")
        val shortTitle = bounds("player-poster-heading")
        assertTrue(shortSeek.width >= 320f && shortSeek.width > bounds("player-artwork").width)
        assertEquals(shortSeek.left, shortTitle.left, 1f)
        assertTrue(shortTitle.bottom <= shortSeek.top)
    }

    @Test fun coverStylesKeepMiniLyricsAndArtworkCenteredAcrossWindowSizes() {
        val sizes = listOf(DpSize(390.dp, 868.dp), DpSize(320.dp, 568.dp), DpSize(640.dp, 900.dp))
        resizedViewport.value = sizes.first()
        testDensity.value = Density(1f)
        showPlayer(motionEnabled = false)
        fun bounds(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (size in sizes) {
            compose.runOnIdle {
                resizedViewport.value = size
                testDensity.value = if (size.width == 320.dp) Density(1.375f, 1.3f) else Density(1f)
                coverStyleState.value = PlayerCoverStyle.Default
            }
            val square = compose.awaitStable("player-artwork")
            val lyrics = bounds("player-mini-lyrics")
            val controls = bounds("player-transport")
            assertTrue("$size 歌词不能盖住封面或控制区", lyrics.top >= square.bottom && lyrics.bottom <= controls.top)
            for (style in PlayerCoverStyle.entries - PlayerCoverStyle.Default) {
                compose.runOnIdle { coverStyleState.value = style }
                val artwork = compose.awaitStable("player-artwork")
                assertEquals("$size $style 圆心 X", square.center.x, artwork.center.x, 1f)
                assertEquals("$size $style 圆心 Y", square.center.y, artwork.center.y, 1f)
                assertEquals("$size $style 封面直径", square.width * 0.92f, artwork.width, 1f)
                assertEquals("$size $style 歌词视口", lyrics, bounds("player-mini-lyrics"))
                assertEquals("$size $style 操作栏", controls, bounds("player-transport"))
            }
        }
    }

    @Test fun togglingMiniLyricsRestoresTheCoverLayoutWithoutMovingTransport() {
        showPlayer(tall = true)
        val original = compose.onNodeWithTag("player-artwork").getUnclippedBoundsInRoot()
        val transport = compose.onNodeWithTag("player-transport").getUnclippedBoundsInRoot()
        repeat(2) {
            compose.runOnIdle { MeloraSettings.miniLyricsEnabled.value = false }
            compose.waitForIdle()
            assertCoverCenteredWithoutLyrics()
            assertEquals(transport, compose.onNodeWithTag("player-transport").getUnclippedBoundsInRoot())
            compose.runOnIdle { MeloraSettings.miniLyricsEnabled.value = true }
            compose.waitForIdle()
            compose.onNodeWithTag("player-mini-lyrics").assertIsDisplayed()
            compose.onNodeWithTag("player-poster-heading").assertDoesNotExist()
            assertEquals(original, compose.onNodeWithTag("player-artwork").getUnclippedBoundsInRoot())
            assertEquals(transport, compose.onNodeWithTag("player-transport").getUnclippedBoundsInRoot())
        }
    }

    private fun assertCoverCenteredWithoutLyrics() {
        val page = compose.onNodeWithTag("player-page-1").getUnclippedBoundsInRoot()
        val cover = compose.onNodeWithTag("player-artwork").getUnclippedBoundsInRoot()
        val posterHeading = compose.onNodeWithTag("player-poster-heading").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("关闭迷你歌词后标题应位于封面下方", posterHeading.top >= cover.bottom)
        assertTrue("海报标题应保留在封面页内", posterHeading.bottom <= page.bottom)
        assertTrue("海报封面顶部应留有合理呼吸空白", cover.top >= page.top)
        assertEquals("封面应水平居中", (page.left.value + page.right.value) / 2f,
            (cover.left.value + cover.right.value) / 2f, 1f)
    }

    @Test fun sideBySideLyricsClearTheCoverThroughoutImmersion() {
        resizedViewport.value = DpSize(258.dp, 330.dp)
        testDensity.value = Density(2f, 1.8f)
        val line = "分屏长句测试文字需要超过封面旁边的可用宽度"
        showPlayer(lines = listOf(LyricLine(0, line)))
        compose.onNode(hasText(line) and hasAnyAncestor(hasTestTag("player-mini-lyrics")), useUnmergedTree = true).assertIsDisplayed()
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val initial = bounds("player-artwork")
        assertTrue(initial.right <= bounds("player-mini-lyrics").left)
        compose.mainClock.autoAdvance = false
        try {
            for (entering in listOf(true, false)) {
                compose.runOnIdle { immersiveState.value = entering }
                repeat(18) { frame ->
                    compose.mainClock.advanceTimeBy(32)
                    val cover = bounds("player-artwork")
                    val lyrics = bounds("player-mini-lyrics")
                    assertTrue("进入=$entering 帧=$frame 封面=$cover 歌词=$lyrics",
                        !cover.overlaps(lyrics) && lyrics.height > 0f)
                }
                compose.mainClock.advanceTimeBy(900)
                if (entering) assertTrue(bounds("player-artwork").bottom <= bounds("player-mini-lyrics").top)
            }
            assertEquals(initial, bounds("player-artwork"))
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun coverStyleChangesAnimateArtworkGeometryAndRetargetWithoutMovingChrome() {
        showPlayer()
        compose.mainClock.autoAdvance = false
        try {
            fun bounds(tag: String): Rect {
                val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
                return compose.runOnUiThread { node.boundsInRoot }
            }
            fun artworkBounds() = bounds("player-artwork")
            fun assertBoundsNear(expected: Rect, actual: Rect, message: String) {
                assertEquals("$message (left)", expected.left, actual.left, 1f)
                assertEquals("$message (top)", expected.top, actual.top, 1f)
                assertEquals("$message (right)", expected.right, actual.right, 1f)
                assertEquals("$message (bottom)", expected.bottom, actual.bottom, 1f)
            }
            fun maxEdgeMovement(from: Rect, to: Rect) = maxOf(
                abs(to.left - from.left), abs(to.right - from.right),
                abs(to.top - from.top), abs(to.bottom - from.bottom),
            )
            val preview = bounds("player-mini-lyrics")
            fun assertIntermediate(actual: Rect, square: Rect, circle: Rect, label: String) {
                assertTrue("$label 封面边长应处于动画中间帧: $square → $actual → $circle",
                    square.width - actual.width > 1f && actual.width - circle.width > 1f)
                assertEquals("$label 封面应保持正方形边界", actual.width, actual.height, 1f)
                assertEquals("$label 封面水平中心不能跳动", square.center.x, actual.center.x, 1f)
                assertEquals("$label 封面垂直中心不能跳动", square.center.y, actual.center.y, 1f)
            }
            fun assertChromeUnchanged(heading: Rect, transport: Rect, label: String) {
                assertBoundsNear(heading, bounds("player-heading"), "$label 标题区域不应移动")
                assertBoundsNear(preview, bounds("player-mini-lyrics"), "$label 歌词视口不应移动")
                assertBoundsNear(transport, bounds("player-transport"), "$label transport区域不应移动")
            }

            val defaultArtwork = artworkBounds()
            val heading = bounds("player-heading")
            val transport = bounds("player-transport")

            compose.runOnIdle { coverStyleState.value = PlayerCoverStyle.Circle }
            // MainTestClock先重组、下一帧才给动画t=0；从实际起点取64/128ms，
            // 否则首个“64ms”只有32ms，在低密度设备上可能只缩小1px。
            repeat(2) { compose.mainClock.advanceTimeByFrame() }
            compose.mainClock.advanceTimeBy(64)
            val circleAt64ms = artworkBounds()
            assertChromeUnchanged(heading, transport, "Default→Circle @64ms")
            // 再加64ms得到动画开始后128ms的中间帧。
            compose.mainClock.advanceTimeBy(64)
            val circleAt128ms = artworkBounds()
            assertChromeUnchanged(heading, transport, "Default→Circle @128ms")
            compose.mainClock.advanceTimeBy(600)
            val circleArtwork = artworkBounds()

            assertIntermediate(circleAt64ms, defaultArtwork, circleArtwork, "Default→Circle @64ms")
            assertIntermediate(circleAt128ms, defaultArtwork, circleArtwork, "Default→Circle @128ms")
            assertTrue("两个采样帧之间封面应继续收缩", circleAt64ms.width > circleAt128ms.width)
            assertChromeUnchanged(heading, transport, "切换至Circle后")

            // Circle→Default进行中再次反向，目标更新应从当前几何连续接管，而非跳回旧端点。
            compose.runOnIdle { coverStyleState.value = PlayerCoverStyle.Default }
            repeat(2) { compose.mainClock.advanceTimeByFrame() }
            compose.mainClock.advanceTimeBy(80)
            val frameBeforeRetarget = artworkBounds()
            compose.mainClock.advanceTimeByFrame()
            val returningToDefault = artworkBounds()
            assertIntermediate(returningToDefault, defaultArtwork, circleArtwork, "Circle→Default @96ms")
            assertChromeUnchanged(heading, transport, "Circle→Default中途")

            compose.runOnIdle { coverStyleState.value = PlayerCoverStyle.Circle }
            // 新目标要等重组和动画首帧，原动效仍可能推进一帧。用实测帧速度加像素取整余量判断边界。
            val maxRetargetStep = maxEdgeMovement(frameBeforeRetarget, returningToDefault) * 1.5f + 2f
            var previousFrame = returningToDefault
            repeat(2) {
                compose.mainClock.advanceTimeByFrame()
                val frame = artworkBounds()
                assertTrue("新目标的首帧应连续：$previousFrame → $frame",
                    maxEdgeMovement(previousFrame, frame) <= maxRetargetStep)
                assertIntermediate(frame, defaultArtwork, circleArtwork, "反向首帧")
                previousFrame = frame
            }
            compose.mainClock.advanceTimeBy(600)
            assertBoundsNear(circleArtwork, artworkBounds(), "反向动画应完成在Circle端点")
            assertChromeUnchanged(heading, transport, "反向动画完成后")
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun compactReadingFallbackPreservesPortraitCoverUntilTheUserSelectsLyrics() {
        showPlayer(tall = true)
        val cover = compose.onNodeWithTag("player-page-1")
        fun resize(size: DpSize) = compose.runOnIdle { resizedViewport.value = size }
        val landscape = DpSize(720.dp, 360.dp)
        val portrait = DpSize(400.dp, 900.dp)
        val lyricsTab = compose.onNodeWithTag("player-compact-tab-2")
        repeat(2) { pass ->
            cover.assertIsDisplayed()
            resize(landscape)
            compose.awaitStable(lyricsTab)
            lyricsTab.assertIsSelected()
            if (pass == 1) lyricsTab.performClick()
            resize(portrait)
            compose.awaitStable(if (pass == 0) "player-page-1" else "player-full-lyrics")
        }
    }

    @Test fun immersiveCoverLyricsRespectTheSavedWordLiftSetting() {
        MeloraSettings.playerLyrics.value = originalLyricsConfig.copy(isWordLiftEnabled = true)
        showPlayer(immersive = true)
        val lyric = compose.onNode(
            hasText("点击迷你歌词翻页") and hasAnyAncestor(hasTestTag("player-mini-lyrics")),
            useUnmergedTree = true,
        )
        fun inkTop(): Int {
            compose.awaitStable(lyric)
            val pixels = lyric.captureToImage().toPixelMap()
            return (0 until pixels.height).first { y ->
                (0 until pixels.width).any { x -> pixels[x, y].luminance() > 0.65f }
            }
        }
        val liftedTop = inkTop()
        compose.runOnIdle { MeloraSettings.playerLyrics.value = originalLyricsConfig.copy(isWordLiftEnabled = false) }
        val flatTop = inkTop()
        assertTrue("关闭逐字微浮起后，高亮文字应回到基线：$liftedTop → $flatTop", flatTop > liftedTop)
    }

    @Test fun inkModeOpensLyricsWithoutSliding() {
        val original = MeloraAppearance.mode
        try {
            MeloraAppearance.isEInk = true
            showPlayer()
            compose.mainClock.autoAdvance = false
            val viewport = compose.onNodeWithTag("player-pages").getUnclippedBoundsInRoot()
            compose.onNode(hasText("点击迷你歌词翻页") and hasAnyAncestor(hasTestTag("player-page-1"))).performClick()
            compose.mainClock.advanceTimeBy(64)
            assertEquals(viewport.left, compose.onNodeWithTag("player-page-2").getUnclippedBoundsInRoot().left)
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraAppearance.mode = original
        }
    }

    @Test fun tapMovesBothPagesContinuouslyAndSettlesOnLyrics() {
        showPlayer()
        assertContinuousTapAndReturn()
    }

    @Test fun immersiveCoverLyricsCanBrowseAndPlayInPlace() =
        assertImmersiveCoverBrowse(wide = false)

    @Test fun compactLandscapeCoverLyricsCanBrowseAndPlayInPlace() =
        assertImmersiveCoverBrowse(wide = true)

    @Test fun immersiveCoverLyricsCanBrowseWithNormalMiniLyricsDisabled() =
        assertImmersiveCoverBrowse(wide = false, miniLyrics = false)

    private fun browseCoverLyrics(firstLine: String) {
        val preview = compose.onNodeWithTag("player-mini-lyrics", useUnmergedTree = true)
        compose.awaitStable(preview)
        compose.onNode(
            hasText(firstLine) and hasAnyAncestor(hasTestTag("player-mini-lyrics")),
            useUnmergedTree = true,
        ).performTouchInput { click(center) }
        compose.mainClock.advanceTimeBy(1_500)
        assertCoverPageSettled()
        preview.performTouchInput {
            swipe(Offset(center.x, height * 0.8f), Offset(center.x, height * 0.2f), durationMillis = 600)
        }
        compose.mainClock.advanceTimeBy(600)
    }

    private fun assertImmersiveCoverBrowse(wide: Boolean, miniLyrics: Boolean = true) {
        val lines = List(20) { LyricLine(it * 5_000L, "测试歌词 ${it + 1}") }
        showPlayer(immersive = true, wide = wide, miniLyrics = miniLyrics, lines = lines)
        val guide = compose.onNodeWithTag("lyric-browse-play", useUnmergedTree = true)
        val time = compose.onNodeWithTag("lyric-browse-time", useUnmergedTree = true)
        val list = compose.onNode(
            hasScrollAction() and hasAnyAncestor(hasTestTag("player-mini-lyrics")),
            useUnmergedTree = true,
        )
        fun scrollPosition() =
            list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

        val before = scrollPosition()
        compose.mainClock.autoAdvance = false
        try {
            browseCoverLyrics(lines.first().text)
            assertTrue("垂直拖动应滚动封面页的沉浸歌词", scrollPosition() > before)
            compose.awaitStable(guide)
            time.assertIsDisplayed().performTouchInput { click(center) }
            compose.mainClock.advanceTimeBy(1_500)
            guide.assertDoesNotExist()
            assertCoverPageSettled()

            compose.onNodeWithTag("player-pages").performTouchInput {
                swipe(Offset(width * 0.8f, center.y), Offset(width * 0.2f, center.y), durationMillis = 320)
            }
            compose.mainClock.advanceTimeBy(1_500)
            val pages = compose.onNodeWithTag("player-pages").getUnclippedBoundsInRoot()
            val lyrics = compose.onNodeWithTag("player-page-2").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals("向左横滑仍应进入下一页", pages.left.value, lyrics.left.value, 1f)
            assertImmersivePreserved()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun immersiveCoverWithoutLyricsStaysOnTheCover() {
        showPlayer(immersive = true, lines = emptyList())
        compose.mainClock.autoAdvance = false
        try {
            browseCoverLyrics("暂无歌词")
            compose.onNodeWithTag("lyric-browse-play", useUnmergedTree = true).assertDoesNotExist()
            assertCoverPageSettled()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun assertCoverPageSettled() {
        val pages = compose.onNodeWithTag("player-pages").getUnclippedBoundsInRoot()
        val cover = compose.onNodeWithTag("player-page-1").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals("点击沉浸歌词后应停留在封面页", pages.left.value, cover.left.value, 1f)
        assertImmersivePreserved()
    }

    private fun assertImmersivePreserved() {
        compose.runOnIdle { assertTrue(immersiveState.value) }
        compose.onNodeWithTag("player-heading").assertDoesNotExist()
        compose.onNodeWithTag("player-transport").assertDoesNotExist()
    }

    private fun assertContinuousTapAndReturn() {
        val viewport = compose.onNodeWithTag("player-pages").getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText("点击迷你歌词翻页") and hasAnyAncestor(hasTestTag("player-page-1"))).performClick()
        compose.mainClock.advanceTimeBy(96)
        val cover = compose.onNodeWithTag("player-page-1").getUnclippedBoundsInRoot()
        val lyrics = compose.onNodeWithTag("player-page-2").getUnclippedBoundsInRoot()
        assertTrue("翻页中封面仍在显示，换碟必须连续", lastVisual.artworkVisible)
        assertTrue("翻页中的封面不能参与收起转场", !lastVisual.canShareArtwork)
        assertTrue("封面页应正在向左滑出", cover.left < viewport.left)
        assertTrue("歌词页应从右侧滑入而非直接跳转", lyrics.left > viewport.left && lyrics.left < viewport.right)
        assertEquals("两页应保持连续，无空隙或重叠", cover.right.value, lyrics.left.value, 1f)
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(viewport.left.value, compose.onNodeWithTag("player-page-2").getUnclippedBoundsInRoot().left.value, 1f)
        // 在手指仍按住的明确中间位置验连续性；高速整屏swipe可能在96ms前已结束回弹。
        compose.onNodeWithTag("player-pages").performTouchInput {
            down(Offset(width * .1f, center.y))
            moveTo(Offset(width * .4f, center.y), delayMillis = 150)
        }
        compose.mainClock.advanceTimeByFrame()
        try {
            val returningCover = compose.onNodeWithTag("player-page-1").getUnclippedBoundsInRoot()
            val returningLyrics = compose.onNodeWithTag("player-page-2").getUnclippedBoundsInRoot()
            assertTrue("歌词页应向右滑出", returningLyrics.left > viewport.left)
            assertTrue("封面页应从左侧连续滑入", returningCover.left > viewport.left - (viewport.right - viewport.left) && returningCover.left < viewport.left)
            assertEquals("返回时两页应保持连续", returningCover.right.value, returningLyrics.left.value, 1f)
        } finally {
            compose.onNodeWithTag("player-pages").performTouchInput {
                moveTo(Offset(width * .85f, center.y), delayMillis = 150)
                up()
            }
        }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(viewport.left.value, compose.onNodeWithTag("player-page-1").getUnclippedBoundsInRoot().left.value, 1f)
        compose.mainClock.autoAdvance = true
    }

    @Test fun fingerCanReverseClickAnimationBeforeItFinishes() {
        showPlayer()
        assertGestureTakesOver()
    }

    private fun assertGestureTakesOver() {
        val left = compose.onNodeWithTag("player-pages").getUnclippedBoundsInRoot().left.value
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText("点击迷你歌词翻页") and hasAnyAncestor(hasTestTag("player-page-1"))).performClick()
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithTag("player-pages").performTouchInput {
            // 中途只有部分页宽需要退回，整屏右滑会越过page1继续翻到page0。
            swipe(
                start = Offset(width * 0.25f, height * 0.5f),
                end = Offset(width * 0.55f, height * 0.5f),
                durationMillis = 250,
            )
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.mainClock.autoAdvance = true
        assertEquals("反向手势应接管并回到封面页", left, compose.onNodeWithTag("player-page-1").getUnclippedBoundsInRoot().left.value, 1f)
    }
}
