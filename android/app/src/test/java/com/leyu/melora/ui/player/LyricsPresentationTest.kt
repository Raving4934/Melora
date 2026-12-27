package com.leyu.melora.ui.player

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.LyricFrame
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricTimeline
import com.leyu.melora.playback.nextLeadStart
import com.leyu.melora.playback.readingEndMs
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.PlayerUiState
import org.junit.Assert.*
import org.junit.Test

class LyricsPresentationTest {
    private val lines = (0..6).map { LyricLine(it * 1000L, "歌词$it") }

    @Test
    fun singleLineScrollUsesTheNextLeadAndStopsBeforeTheLineChanges() {
        val line = LyricLine(1_000, "这是一句普通歌词")
        val lyrics = listOf(line, line.copy(text = "同一时刻"), LyricLine(1_500, "和声", isBackground = true),
            LyricLine(5_000, "下一句"))
        val next = nextLeadStart(lyrics, 0)
        assertEquals(5_000L, next)
        assertEquals(5_000L, line.readingEndMs(next))
        assertEquals(5_000L, line.copy(endMs = 7_000).readingEndMs(next))
        assertEquals(3_000L, line.copy(endMs = 3_000).readingEndMs(next))
        assertEquals(6_000L, line.readingEndMs(null))
        assertEquals(6_000L, line.readingEndMs(30_000))
        assertEquals(2_500L, line.readingEndMs(null, durationMs = 2_500))
        val scroll = LyricScroll(line, line.readingEndMs(next), emptyList())
        fun at(ms: Long) = scroll.offset(ms, viewport = 160f, distance = 120f)
        assertEquals(0f, at(1_300), 0f)
        assertEquals(120f, at(4_700), 0f)
        assertEquals(at(4_700), at(9_000), 0f)
        assertTrue(at(1_340) - at(1_320) < at(3_020) - at(3_000))
        assertTrue(at(4_600) - at(4_580) < at(3_020) - at(3_000))
        assertEquals(0f, scroll.offset(3_000, 160f, 0f), 0f)
    }

    @Test
    fun timedScrollFollowsMeasuredAdvancesAndIsIndependentOfPreviousFrames() {
        val words = listOf(LyricWord("A", 0, 500), LyricWord("B", 500, 3_000), LyricWord("C", 3_500, 4_000))
        val line = LyricLine(0, "ABC", words = words)
        val runs = words.zip(listOf(120f, 60f, 120f)) { word, width ->
            word to listOf(GlyphRun(Rect(0f, 0f, width, 20f), false))
        }
        val scroll = LyricScroll(line, line.readingEndMs(null), runs)
        fun at(ms: Long) = scroll.offset(ms, 100f, 200f)
        val middle = at(1_750)
        assertEquals(94f, middle, 0.01f) // 120 + 60 / 2 - 56
        assertEquals(at(3_160), at(3_330), 0.01f)
        var last = 0f
        for (ms in 0L..4_000L step 8) {
            val x = at(ms)
            assertTrue("移动方向或速度异常 $ms: $last → $x", x in last..minOf(200f, last + 2f))
            last = x
        }
        assertEquals(200f, last, 0f)
        assertEquals(middle, at(1_750), 0f)
        assertEquals(0f, at(0), 0f)
        // 提前切句时，逐词时间超过了实际显示窗口，仍应能读到句尾。
        assertEquals(200f, LyricScroll(line, 2_000, runs).offset(1_900, 100f, 200f), 0f)

        // 极短首尾词不能把句外时间算入平滑窗口。
        val quick = listOf(words.first().copy(endMs = 40), words[1], words.last().copy(startMs = 3_960))
        val fast = LyricScroll(line.copy(words = quick), 4_000, quick.zip(runs.map { it.second }))
        assertEquals(0f, fast.offset(1, 60f, 240f), 0f)
        assertEquals(240f, fast.offset(3_999, 60f, 240f), 0f)
    }

    @Test
    fun delayedLyricsFromPreviousTrackNeverEnterTheCurrentPages() {
        val previous = PlayerLyric("previous", "old", "artist", lines, "source")
        assertTrue(currentPlayerLyric("current", previous) == null)
        assertTrue(currentPlayerLyric(null, previous) == null)
        assertTrue(currentPlayerLyric("current", null) == null)
        assertEquals(previous, currentPlayerLyric("previous", previous))
        assertTrue(currentPlayerLyric("previous", previous.copy(lines = emptyList())) == null)
    }

    @Test
    fun immersiveDepthKeepsItsOwnBlurRadii() {
        assertEquals(listOf(0f, 1.3f, 3.25f), (0..2).map { lyricsBlurRadiusDp(it, immersive = false) })
        assertEquals(listOf(0f, 1.4f, 5f), (0..2).map { lyricsBlurRadiusDp(it, immersive = true) })
    }

    @Test
    fun ordinaryDepthHierarchyAlwaysDimsInactiveRowsBelowUnsungActiveText() {
        assertEquals(1f, ordinaryLyricsAlpha(distance = 0, past = false), 0.001f)
        assertEquals(1f, ordinaryLyricsAlpha(distance = 0, past = true), 0.001f)
        for (distance in 1..4) {
            val upcoming = ordinaryLyricsAlpha(distance, past = false)
            val past = ordinaryLyricsAlpha(distance, past = true)
            assertTrue("distance=$distance upcoming should stay dimmer than 0.42f unsung words", upcoming < 0.42f)
            assertTrue("distance=$distance upcoming should stay slightly clearer than past", upcoming > past)
            if (distance > 1) {
                assertTrue(upcoming <= ordinaryLyricsAlpha(distance - 1, past = false))
                assertTrue(past <= ordinaryLyricsAlpha(distance - 1, past = true))
            }
        }
    }

    @Test
    fun coverSlotRespectsBothWidthAndSpaceReservedForLyrics() {
        for ((width, height, lyricsHeight) in listOf(
            Triple(360f, 620f, 148f), Triple(440f, 280f, 44f), Triple(300f, 340f, 208f),
        )) {
            val slot = playerCoverSlot(width.dp, height.dp, lyricsHeight.dp)
            assertEquals(minOf(width, height - lyricsHeight).dp, slot)
        }
    }

    @Test
    fun tabletCoverHasAReadingFriendlyCapWithoutChangingPhoneSizing() {
        assertEquals(480.dp, playerCoverSlot(800.dp, 1000.dp, 148.dp))
        assertEquals(540.dp, playerCoverSlot(540.dp, 900.dp, 148.dp))
        assertEquals(0.dp, playerCoverSlot(800.dp, 100.dp, 150.dp))
    }

    @Test
    fun hidingPreviewReleasesItsSpaceWithoutExceedingTheViewport() {
        assertEquals(300.dp, playerCoverSlot(440.dp, 300.dp, 0.dp))
        assertEquals(0.dp, playerCoverSlot(440.dp, 100.dp, 150.dp))
    }

    @Test
    fun lyricWordLiftRisesQuicklyHoldsSustainAndSettlesSmoothly() {
        val word = LyricWord("风", startMs = 1_000L, endMs = 1_600L)
        assertEquals(0f, lyricWordLift(word, 900L), 0.001f)
        assertEquals(0f, lyricWordLift(word, 1_000L), 0.001f)
        val midRise = lyricWordLift(word, 1_120L)
        assertTrue("mid-rise should be strictly between 0 and 1", midRise in 0.1f..0.99f)
        assertEquals(1f, lyricWordLift(word, 1_240L), 0.001f)
        assertEquals(1f, lyricWordLift(word, 1_500L), 0.001f)
        val settling = lyricWordLift(word, 1_810L)
        assertEquals(0.5f, settling, 0.01f)
        assertEquals(0f, lyricWordLift(word, 2_020L), 0.001f)
        assertEquals(0f, lyricWordLift(LyricWord("零", 500L, 500L), 550L), 0.001f)
    }

    @Test
    fun shortLyricWordSettlesFromItsActualPeak() {
        val word = LyricWord("短", 1_000L, 1_020L)
        val beforeEnd = lyricWordLift(word, 1_019L)
        val atEnd = lyricWordLift(word, 1_020L)
        assertTrue(atEnd > beforeEnd)
        assertTrue(atEnd - beforeEnd < 0.03f)
        assertTrue(atEnd < 0.5f)
        assertTrue(lyricWordLift(word, 1_100L) in 0f..<atEnd)
        assertEquals(0f, lyricWordLift(word, 1_440L), 0.001f)
    }

    @Test
    fun lyricInterludeDetectsIntroTimedGapAndPlainLrcGapWithoutTouchingOutro() {
        val linesWithIntroAndGap = listOf(
            LyricLine(startMs = 6_000L, text = "第一句", endMs = 8_000L),
            LyricLine(startMs = 14_000L, text = "第二句", endMs = 17_000L),
            LyricLine(startMs = 17_500L, text = "第三句", endMs = 20_000L),
        )
        val intro = lyricInterludeForFrame(linesWithIntroAndGap, LyricFrame(focusIndex = -1, activeIndices = emptySet()))
        assertEquals(LyricInterlude(anchorIndex = 0, beforeFirst = true, startMs = 0L, endMs = 6_000L), intro)

        val midGap = lyricInterludeForFrame(linesWithIntroAndGap, LyricFrame(focusIndex = 0, activeIndices = emptySet()))
        assertEquals(LyricInterlude(anchorIndex = 0, beforeFirst = false, startMs = 8_000L, endMs = 14_000L), midGap)

        // 短于 4s 的间隔和尾奏不触发三点呼吸
        assertNull(lyricInterludeForFrame(linesWithIntroAndGap, LyricFrame(focusIndex = 1, activeIndices = emptySet())))
        assertNull(lyricInterludeForFrame(linesWithIntroAndGap, LyricFrame(focusIndex = 2, activeIndices = emptySet())))

        // 普通 LRC 无 endMs 且整句跨度 >= 10s，在唱完 5s 后进入呼吸提示
        val plainLines = listOf(LyricLine(startMs = 0L, text = "长间奏前"), LyricLine(startMs = 12_000L, text = "间奏后"))
        assertEquals(
            LyricInterlude(anchorIndex = 0, beforeFirst = false, startMs = 5_000L, endMs = 12_000L),
            lyricInterludeForFrame(plainLines, LyricFrame(focusIndex = 0, activeIndices = setOf(0))),
        )
    }

    @Test
    fun interludeDotVisualsProgressAcrossThreeDotsAndRespectBounds() {
        val interlude = LyricInterlude(anchorIndex = 0, beforeFirst = false, startMs = 2_000L, endMs = 8_000L)
        assertNull(interludeDotVisuals(interlude, 1_999L, motionEnabled = true))
        assertNull(interludeDotVisuals(interlude, 8_000L, motionEnabled = true))

        val midDots = requireNotNull(interludeDotVisuals(interlude, 5_000L, motionEnabled = false))
        assertEquals(3, midDots.size)
        assertTrue("first dot should be lit before third dot", midDots[0].alpha > midDots[2].alpha)

        val nearStart = requireNotNull(interludeDotVisuals(interlude, 2_050L, motionEnabled = true))
        val steady = requireNotNull(interludeDotVisuals(interlude, 5_000L, motionEnabled = true))
        val nearEnd = requireNotNull(interludeDotVisuals(interlude, 7_950L, motionEnabled = true))
        assertTrue(nearStart[0].alpha < steady[0].alpha)
        assertTrue(nearEnd[2].scale < steady[2].scale)
    }

    @Test
    fun eInkClockWaitsForTheNextLineGapOrWholeSecondAtPlaybackSpeed() {
        val timeline = LyricTimeline(listOf(
            LyricLine(startMs = 1_375L, text = "第一句", endMs = 1_810L),
            LyricLine(startMs = 2_980L, text = "长间奏前"),
            LyricLine(startMs = 16_000L, text = "长间奏后"),
        ))
        val state = PlayerUiState(
            positionMs = 1_000L, positionSampleRealtimeMs = 5_000L, positionAdvancing = true,
            durationMs = 25_000L, speed = 2f, positionSampleSpeed = 1.25f,
        )
        assertEquals(300L, eInkLyricRefreshDelay(timeline, state, nowMs = 5_000L))
        assertEquals(348L, eInkLyricRefreshDelay(timeline, state, nowMs = 5_300L))
        assertEquals(648L, eInkLyricRefreshDelay(timeline, state.copy(lyricPositionFloorMs = 1_460L), nowMs = 5_000L))
        assertEquals(56L, eInkLyricRefreshDelay(timeline, state.copy(positionMs = 7_910L), nowMs = 5_000L))
        assertEquals(799L, eInkLyricRefreshDelay(timeline, state.copy(positionMs = 10_002L), nowMs = 5_000L))
        assertEquals(8L, eInkLyricRefreshDelay(timeline, state.copy(positionMs = 15_950L, durationMs = 15_960L), nowMs = 5_000L))
        assertNull(eInkLyricRefreshDelay(timeline, state.copy(positionMs = 25_000L), nowMs = 5_000L))
        assertNull(eInkLyricRefreshDelay(timeline, state.copy(buffering = true), nowMs = 5_000L))
    }

    @Test
    fun eInkInterludeDotsStayStaticUntilTheNextLyric() {
        val interlude = LyricInterlude(anchorIndex = 0, beforeFirst = false, startMs = 2_000L, endMs = 8_000L)
        val start = interludeDotVisuals(interlude, 2_000L, motionEnabled = false, eInk = true)
        assertEquals(3, start?.size)
        assertEquals(start, interludeDotVisuals(interlude, 7_999L, motionEnabled = false, eInk = true))
        assertNull(interludeDotVisuals(interlude, 1_999L, motionEnabled = false, eInk = true))
        assertNull(interludeDotVisuals(interlude, 8_000L, motionEnabled = false, eInk = true))
    }

    @Test
    fun landscapeImmersivePlacesCoverOnTheLeftAndFullHeightLyricsOnTheRight() {
        for ((width, height) in listOf(818f to 390f, 688f to 360f)) {
            val layout = landscapeImmersiveLayout(width, height)
            assertTrue("cover must stay on the left of lyrics", layout.coverXDp + layout.coverSideDp < layout.lyricsXDp)
            assertTrue("cover should keep generous size in landscape", layout.coverSideDp >= 220f)
            assertTrue("cover and time must fit vertically", layout.coverYDp + layout.coverSideDp + 26f <= height)
            assertTrue("lyrics must use full right column height", layout.lyricsHeightDp >= height - 24f)
            assertTrue("lyrics column must remain wide enough", layout.lyricsWidthDp >= width * 0.50f)
        }
    }

    @Test
    fun stageHeroFontSizeScalesCleanlyAcrossLineLengths() {
        assertEquals(44f, stageHeroFontSizeSp(textLength = 8, widthDp = 820f), 0f)
        assertEquals(38f, stageHeroFontSizeSp(textLength = 16, widthDp = 820f), 0f)
        assertEquals(32f, stageHeroFontSizeSp(textLength = 28, widthDp = 820f), 0f)
        assertEquals(54f, stageHeroFontSizeSp(textLength = 8, widthDp = 1080f), 0f)
        assertEquals(46f, stageHeroFontSizeSp(textLength = 16, widthDp = 1080f), 0f)
        assertEquals(38f, stageHeroFontSizeSp(textLength = 28, widthDp = 1080f), 0f)

        val lines = listOf(
            LyricLine(startMs = 1_000L, text = "一", endMs = 3_000L),
            LyricLine(startMs = 4_000L, text = "二"),
            LyricLine(startMs = 9_000L, text = "三"),
        )
        assertEquals(0f, stageLineProgress(lines, 0, positionMs = 500L, durationMs = 20_000L), 0.001f)
        assertEquals(0.5f, stageLineProgress(lines, 0, positionMs = 2_000L, durationMs = 20_000L), 0.001f)
        assertEquals(1f, stageLineProgress(lines, 0, positionMs = 3_500L, durationMs = 20_000L), 0.001f)
        assertEquals(0.6f, stageLineProgress(lines, 1, positionMs = 7_000L, durationMs = 20_000L), 0.001f)
    }

}
