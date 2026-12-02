package com.leyu.melora.ui.player

import android.graphics.Bitmap
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage

import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.theme.MeloraAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@Composable
internal fun testPlayerArtwork(url: String? = null): PlayerArtwork {
    val tint = LocalPlayerColors.current.textPrimary.copy(alpha = 0.38f)
    return rememberPlayerArtwork(
        url, uid = "test-artwork", sizePx = 512, retryOnError = false, motionEnabled = false,
        placeholderTint = { tint },
    )
}

@RunWith(AndroidJUnit4::class)
class PlayerCoverPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun missingArtworkKeepsSquareAndCirclePreviewsDistinctInBothThemes() {
        val dark = mutableStateOf(false)
        compose.setContent {
            PlayerAppearanceProvider(dark = dark.value, eInk = false) {
                PlayerCoverPicker(
                    selected = PlayerCoverStyle.Default,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = if (dark.value) ThemeMode.Dark else ThemeMode.Light,
                    onThemeModeChange = {},
                    onSelect = {},
                    onToggleImmersive = {},
                    onDismiss = {},
                )
            }
        }

        val square = compose.onNodeWithTag("player-cover-preview-default", useUnmergedTree = true)
        val circle = compose.onNodeWithTag("player-cover-preview-circle", useUnmergedTree = true)
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark.value = isDark }
            compose.awaitStable(square)
            compose.awaitStable(circle)

            fun outlineContrast(preview: PixelMap, xFraction: Float): Float {
                val x = (preview.width * xFraction).toInt()
                val background = preview[x, preview.height / 4].luminance()
                val edgeHeight = with(compose.density) { 2.dp.roundToPx() }.coerceAtLeast(1)
                return (0 until edgeHeight).maxOf { y ->
                    val pixel = preview[x, y].luminance()
                    if (isDark) pixel - background else background - pixel
                }
            }

            val squarePixels = square.captureToImage().toPixelMap()
            val circlePixels = circle.captureToImage().toPixelMap()
            assertTrue("方形预览应有平直上边，dark=$isDark", outlineContrast(squarePixels, 0.27f) > 0.08f)
            assertTrue("圆形预览在上边中央显示圆弧，dark=$isDark", outlineContrast(circlePixels, 0.50f) > 0.08f)
            assertTrue("圆形预览的圆弧应避开角落，dark=$isDark", outlineContrast(circlePixels, 0.27f) < 0.03f)
        }
    }

    @Test
    fun lighterPlayerPickerHasOnlyItsScrimInBothAppThemes() {
        val originalDark = MeloraAppearance.isDark
        try {
            compose.setContent {
                PlayerAppearanceProvider(dark = false) {
                    PlayerCoverPicker(
                        selected = PlayerCoverStyle.Default,
                        artwork = testPlayerArtwork(),
                        immersive = false,
                        motionEnabled = false,
                        themeMode = ThemeMode.Light,
                        onThemeModeChange = {},
                        onSelect = {},
                        onToggleImmersive = {},
                        onDismiss = {},
                    )
                }
            }
            val picker = compose.onNodeWithTag("player-cover-picker")
            for (appDark in listOf(false, true)) {
                compose.runOnIdle { MeloraAppearance.isDark = appDark }
                compose.awaitStable(picker)
                // 在居中的标题旁取样，此处只有窗口遮罩透出。
                val pixel = picker.captureToImage().toPixelMap()[2, 2]
                assertEquals("Picker background alpha when appDark=$appDark", 0.82f, pixel.alpha, 0.02f)
            }
        } finally {
            compose.runOnIdle { MeloraAppearance.isDark = originalDark }
        }
    }

    @Test
    fun optionsExposeSelectionAndKeepCallbacksIndependent() {
        val selected = mutableStateOf(PlayerCoverStyle.Circle)
        val visible = mutableStateOf(true)
        val selections = mutableStateListOf<PlayerCoverStyle>()
        val dismissCount = mutableIntStateOf(0)
        val immersiveCount = mutableIntStateOf(0)
        compose.setContent {
            if (visible.value) PlayerAppearanceProvider(dark = true) {
                PlayerCoverPicker(
                    selected = selected.value,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = ThemeMode.Auto,
                    onThemeModeChange = {},
                    onSelect = { selections.add(it); selected.value = it; visible.value = false },
                    onToggleImmersive = { immersiveCount.intValue++; visible.value = false },
                    onDismiss = { dismissCount.intValue++; visible.value = false },
                )
            }
        }

        val options = listOf(
            PlayerCoverStyle.Default to "player-cover-default",
            PlayerCoverStyle.Circle to "player-cover-circle",
            PlayerCoverStyle.Vinyl to "player-cover-vinyl",
        )
        fun awaitPickerClosed() = compose.waitUntil("等待抽屉收起后的回调", timeoutMillis = 5_000) {
            !visible.value
        }
        compose.onNodeWithTag("player-cover-default").assertIsNotSelected()
        compose.onNodeWithTag("player-cover-circle").assertIsSelected()
        compose.onNodeWithTag("player-cover-vinyl").assertIsNotSelected()
        options.forEach { (style, tag) ->
            compose.awaitStable(tag)
            compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
            awaitPickerClosed()
            compose.runOnIdle {
                assertEquals(style, selected.value)
                assertEquals(style, selections.last())
                assertEquals(0, dismissCount.intValue)
                assertEquals(0, immersiveCount.intValue)
            }
            // 与实际播放页宿主一致：选择后卸载，下次打开保留选中样式。
            compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            compose.awaitStable(tag)
            compose.onNodeWithTag(tag).assertIsSelected()
            compose.onNodeWithTag("player-cover-picker").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(options.map { it.first }, selections.toList()) }
        compose.onNodeWithTag("player-cover-immersive").performScrollTo().also { compose.awaitStable(it) }.performClick()
        awaitPickerClosed()
        compose.runOnIdle {
            assertEquals(3, selections.size)
            assertEquals(1, immersiveCount.intValue)
            assertEquals(0, dismissCount.intValue)
        }
        compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        compose.awaitStable("player-cover-picker")
        compose.onNodeWithTag("player-cover-cancel").performScrollTo().also { compose.awaitStable(it) }.performClick()
        awaitPickerClosed()
        compose.runOnIdle {
            assertEquals(3, selections.size)
            assertEquals(1, immersiveCount.intValue)
            assertEquals(1, dismissCount.intValue)
        }
        compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
    }

    @Test
    fun themeOptionsUpdateSelectionWithoutChangingCoverImmersiveOrDismissal() {
        val selected = mutableStateOf(PlayerCoverStyle.Circle)
        val selections = mutableStateListOf<PlayerCoverStyle>()
        val themeMode = mutableStateOf(ThemeMode.Auto)
        val themeChanges = mutableStateListOf<ThemeMode>()
        val immersive = mutableStateOf(true)
        val immersiveToggleCount = mutableIntStateOf(0)
        val dismissCount = mutableIntStateOf(0)
        val pickerVisible = mutableStateOf(true)
        compose.setContent {
            if (pickerVisible.value) PlayerAppearanceProvider(dark = true) {
                PlayerCoverPicker(
                    selected = selected.value,
                    artwork = testPlayerArtwork(),
                    immersive = immersive.value,
                    motionEnabled = false,
                    themeMode = themeMode.value,
                    onThemeModeChange = {
                        themeChanges.add(it)
                        themeMode.value = it
                    },
                    onSelect = { selections.add(it); selected.value = it },
                    onToggleImmersive = {
                        immersiveToggleCount.intValue++
                        immersive.value = !immersive.value
                    },
                    onDismiss = { dismissCount.intValue++; pickerVisible.value = false },
                )
            }
        }

        val options = listOf(
            ThemeMode.Auto to "player-cover-theme-auto",
            ThemeMode.Light to "player-cover-theme-light",
            ThemeMode.Dark to "player-cover-theme-dark",
        )
        compose.awaitStable("player-cover-theme-auto")
        options.forEach { (_, tag) -> compose.onNodeWithTag(tag).assertIsDisplayed() }
        compose.onNodeWithTag("player-cover-theme-auto").assertIsSelected()
        compose.onNodeWithTag("player-cover-theme-light").assertIsNotSelected()
        compose.onNodeWithTag("player-cover-theme-dark").assertIsNotSelected()

        // Exercise a real transition to each mode, including returning to the initial Auto mode.
        listOf(ThemeMode.Light, ThemeMode.Dark, ThemeMode.Auto).forEach { mode ->
            val tag = "player-cover-theme-${mode.storageValue}"
            compose.onNodeWithTag(tag).performClick()
            compose.runOnIdle {
                assertEquals(mode, themeMode.value)
                assertEquals(mode, themeChanges.last())
                assertEquals(PlayerCoverStyle.Circle, selected.value)
                assertTrue(selections.isEmpty())
                assertTrue(immersive.value)
                assertEquals(0, immersiveToggleCount.intValue)
                assertEquals(0, dismissCount.intValue)
                assertTrue(pickerVisible.value)
            }
            options.forEach { (option, optionTag) ->
                val node = compose.onNodeWithTag(optionTag)
                if (option == mode) node.assertIsSelected() else node.assertIsNotSelected()
            }
            compose.onNodeWithTag("player-cover-picker").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(listOf(ThemeMode.Light, ThemeMode.Dark, ThemeMode.Auto), themeChanges.toList()) }

        // A fast upward fling must not dismiss the sheet or dispatch unrelated picker callbacks.
        compose.onNodeWithTag("player-cover-picker").performTouchInput { swipeUp(durationMillis = 100) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(PlayerCoverStyle.Circle, selected.value)
            assertTrue(selections.isEmpty())
            assertEquals(ThemeMode.Auto, themeMode.value)
            assertEquals(listOf(ThemeMode.Light, ThemeMode.Dark, ThemeMode.Auto), themeChanges.toList())
            assertTrue(immersive.value)
            assertEquals(0, immersiveToggleCount.intValue)
            assertEquals(0, dismissCount.intValue)
            assertTrue(pickerVisible.value)
        }
        compose.onNodeWithTag("player-cover-picker").assertIsDisplayed()
    }

    @Test
    fun textColorsFollowPlayerTokensAcrossLightDarkAndArtworkToneChanges() {
        val dark = mutableStateOf(false)
        val artworkTone = mutableStateOf(Color(0xFF3679D2))
        val themeMode = mutableStateOf(ThemeMode.Auto)
        var currentColors: PlayerColors? = null

        compose.setContent {
            PlayerAppearanceProvider(dark = dark.value, artworkColor = artworkTone.value) {
                val colors = LocalPlayerColors.current
                SideEffect { currentColors = colors }
                PlayerCoverPicker(
                    selected = PlayerCoverStyle.Circle,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = themeMode.value,
                    onThemeModeChange = { themeMode.value = it },
                    onSelect = {},
                    onToggleImmersive = {},
                    onDismiss = {},
                )
            }
        }

        compose.awaitStable("player-cover-cards")
        val tokenCases = listOf(
            false to Color(0xFF3679D2),
            true to Color(0xFF3679D2),
            true to Color(0xFFD45A31),
            false to Color(0xFFD45A31),
        )
        var previousColors: PlayerColors? = null
        tokenCases.forEach { (isDark, tone) ->
            compose.runOnIdle {
                dark.value = isDark
                artworkTone.value = tone
            }
            compose.waitForIdle()

            lateinit var renderedColors: PlayerColors
            compose.runOnIdle { renderedColors = checkNotNull(currentColors) }
            assertEquals(isDark, renderedColors.isDark)
            if (previousColors != null) {
                assertTrue(previousColors.textPrimary != renderedColors.textPrimary)
            }
            assertPickerTextColors(renderedColors.textPrimary, renderedColors.textSecondary, ThemeMode.Auto)
            assertPickerCardsDisplayed()
            previousColors = renderedColors
        }

        compose.onNodeWithTag("player-cover-theme-light").performClick()
        compose.runOnIdle { assertEquals(ThemeMode.Light, themeMode.value) }
        lateinit var renderedColors: PlayerColors
        compose.runOnIdle { renderedColors = checkNotNull(currentColors) }
        assertPickerTextColors(renderedColors.textPrimary, renderedColors.textSecondary, ThemeMode.Light)
        assertPickerCardsDisplayed()
    }

    private fun assertPickerTextColors(primary: Color, secondary: Color, selectedMode: ThemeMode) {
        assertTextColor("封面类型", primary)
        assertTextColor("进入沉浸模式", primary)
        assertTextColor("滑动聚焦 · 点击应用", secondary)
        assertTextColor("主题模式", secondary)
        assertTextColor("取消", secondary)

        val modeLabels = listOf(
            ThemeMode.Auto to "跟随系统",
            ThemeMode.Light to "浅色",
            ThemeMode.Dark to "深色",
        )
        modeLabels.forEach { (mode, label) ->
            assertTextColor(label, if (mode == selectedMode) primary else secondary)
        }
    }

    private fun assertTextColor(text: String, expected: Color) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        assertEquals("Expected one text layout for '$text'", 1, layouts.size)
        assertEquals("Unexpected text color for '$text'", expected, layouts.single().layoutInput.style.color)
    }

    private fun assertPickerCardsDisplayed() {
        compose.onNodeWithTag("player-cover-picker").assertIsDisplayed()
        compose.onNodeWithTag("player-cover-cards").assertIsDisplayed()
        listOf("player-cover-default", "player-cover-circle", "player-cover-vinyl")
            .forEach { compose.onNodeWithTag(it).assertIsDisplayed() }
    }

    @Test
    fun coverCardsStayInOneRowAndSwipeDoesNotApplySelection() {
        val initial = PlayerCoverStyle.Default
        val selected = mutableStateOf(initial)
        val selections = mutableStateListOf<PlayerCoverStyle>()
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                PlayerCoverPicker(
                    selected = selected.value,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = ThemeMode.Auto,
                    onThemeModeChange = {},
                    onSelect = { selections.add(it); selected.value = it },
                    onToggleImmersive = {},
                    onDismiss = {},
                )
            }
        }

        val tags = listOf("player-cover-default", "player-cover-circle", "player-cover-vinyl")
        // motionEnabled 只控制卡片自身动效，原生抽屉仍会入场；等可见稳定后同帧比较。
        compose.awaitStable("player-cover-cards")
        val bounds = compose.boundsInSameFrame(*tags.map { compose.onNodeWithTag(it) }.toTypedArray())
        assertEquals(3, bounds.size)
        assertTrue("卡片应从左至右排列: $bounds", bounds.zipWithNext().all { (left, right) -> right.center.x > left.center.x })
        assertTrue((bounds.maxOf { it.center.y } - bounds.minOf { it.center.y }) < with(compose.density) { 48.dp.toPx() })
        val deck = compose.onNodeWithTag("player-cover-cards").fetchSemanticsNode().boundsInRoot
        if (deck.width <= with(compose.density) { 400.dp.toPx() }) {
            assertTrue(bounds.all { it.height >= it.width * 1.2f })
        }

        compose.onNodeWithTag("player-cover-cards").performTouchInput {
            swipeLeft()
            swipeRight()
        }
        compose.runOnIdle {
            assertEquals(initial, selected.value)
            assertEquals(0, selections.size)
        }
        compose.onNodeWithTag("player-cover-default").assertIsSelected()

        compose.awaitStable("player-cover-vinyl")
        compose.onNodeWithTag("player-cover-vinyl").performClick()
        compose.runOnIdle {
            assertEquals(PlayerCoverStyle.Vinyl, selected.value)
            assertEquals(listOf(PlayerCoverStyle.Vinyl), selections.toList())
        }
    }
    @Test fun sameArtworkMorphsContinuouslyIntoVinylAndCanReverse() {
        verifyArtworkMorph(motionEnabled = true)
    }

    @Test fun disabledMotionAppliesTheCoverStyleWithoutIntermediateFrames() {
        verifyArtworkMorph(motionEnabled = false)
    }

    @Test fun smallVinylTonearmStaysInsideTheCoverAtBothAnglesAndWhileFading() {
        val visible = mutableStateOf(false)
        val playing = mutableStateOf(false)
        val alpha = mutableFloatStateOf(1f)
        val density = Density(2f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                val angle = rememberVinylTonearmAngle(playing.value, motionEnabled = false)
                Box(
                    Modifier.size(56.dp).background(Color(0xFF8A7972)).testTag("small-vinyl"),
                    contentAlignment = Alignment.Center,
                ) {
                    NowPlayingArtwork(testPlayerArtwork(), PlayerCoverStyle.Vinyl, Modifier.size(46.dp),
                        tonearmAngle = angle.takeIf { visible.value }, tonearmAlpha = { alpha.floatValue },
                        frameCornerRadius = { 10.dp })
                }
            }
        }
        fun image() = compose.onNodeWithTag("small-vinyl").captureToImage().toPixelMap()
        val bareDisc = image()
        compose.runOnIdle { visible.value = true }
        val parked = changedPixels(bareDisc, image())
        compose.runOnIdle { alpha.floatValue = 0.6f }
        val fadedParked = changedPixels(bareDisc, image(), threshold = 0.03f)

        val inset = with(density) { 5.dp.roundToPx() }
        val side = with(density) { 46.dp.roundToPx() }
        fun inCover(point: IntOffset) = point.x in inset until inset + side && point.y in inset until inset + side
        fun x(point: IntOffset) = (point.x + 0.5f - inset) / side
        fun y(point: IntOffset) = (point.y + 0.5f - inset) / side
        fun inParkedHead(point: IntOffset) =
            x(point) in 0.95f..0.99f && y(point) in 0.21f..0.25f
        assertTrue("the fixed pivot remains outside the disc during the cover morph", parked.any { point ->
            x(point) in 0.78f..0.82f && y(point) in 0.048f..0.08f
        })
        assertTrue("parked needle shows outside the grooves", parked.any(::inParkedHead))
        assertTrue("parked arm and shadow fit within the small cover", parked.all(::inCover))
        assertTrue("fading preserves the arm silhouette", fadedParked.containsAll(parked))

        compose.runOnIdle { playing.value = true; alpha.floatValue = 1f }
        val lowered = changedPixels(bareDisc, image())
        assertTrue("playing needle reaches the middle of the groove band", lowered.any { point ->
            x(point) in 0.77f..0.81f && y(point) in 0.28f..0.32f
        })
        assertTrue("the parked end clears when playing", lowered.none(::inParkedHead))
        assertTrue("lowered arm and shadow fit within the small cover", lowered.all(::inCover))
    }

    @Test fun vinylTonearmHandoffKeepsTheCurrentFrameWhenPlaybackChangesMidDrag() {
        val playing = mutableStateOf(true)
        val expanded = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                val angle = rememberVinylTonearmAngle(playing.value, motionEnabled = true)
                val artwork = testPlayerArtwork()
                Row {
                    NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                        Modifier.size(88.dp).testTag("shared-vinyl"), tonearmAngle = angle)
                    NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                        Modifier.size(88.dp).testTag("full-vinyl"), motionEnabled = expanded.value, tonearmAngle = angle)
                }
            }
        }
        fun image(tag: String) = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        val lowered = image("shared-vinyl")
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { playing.value = false }
            compose.mainClock.advanceTimeBy(176)
            val midSwing = image("shared-vinyl")
            assertTrue("the media pause starts the swing before handoff", changedPixels(lowered, midSwing).isNotEmpty())
            assertTrue("both layers read the same in-flight frame even before expansion",
                changedPixels(midSwing, image("full-vinyl")).isEmpty())

            compose.runOnIdle { expanded.value = true }
            compose.mainClock.advanceTimeByFrame()
            assertTrue("expanding during the swing keeps the two layers in sync",
                changedPixels(image("shared-vinyl"), image("full-vinyl")).isEmpty())

            compose.mainClock.advanceTimeBy(600)
            assertTrue("handoff takes place before the needle finishes parking",
                changedPixels(midSwing, image("full-vinyl")).isNotEmpty())
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun changedPixels(base: PixelMap, compared: PixelMap, threshold: Float = 0.08f): Set<IntOffset> =
        buildSet {
            for (y in 0 until base.height) for (x in 0 until base.width) {
                val first = base[x, y]
                val second = compared[x, y]
                if (maxOf(abs(first.red - second.red), abs(first.green - second.green),
                        abs(first.blue - second.blue)) >= threshold) add(IntOffset(x, y))
            }
        }

    private fun verifyArtworkMorph(motionEnabled: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "cover-morph-red.png")
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val selected = mutableStateOf(PlayerCoverStyle.Default)
        try {
            compose.setContent {
                Box(Modifier.size(160.dp).background(Color.Green).testTag("cover-morph")) {
                    NowPlayingArtwork(testPlayerArtwork(file.toURI().toString()), selected.value,
                        Modifier.size(160.dp), motionEnabled = motionEnabled)
                }
            }
            compose.waitUntil(5_000) { redSpan() > 0.9f }
            val squareArea = redCoverage()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { selected.value = PlayerCoverStyle.Circle }
            compose.mainClock.advanceTimeBy(96)
            val roundingArea = redCoverage()
            compose.mainClock.advanceTimeBy(600)
            val circleArea = redCoverage()
            assertTrue("circle must crop the square corners", circleArea < squareArea - 0.1f)
            if (motionEnabled) assertTrue("corners must morph through intermediate geometry: $squareArea -> $roundingArea -> $circleArea",
                roundingArea < squareArea - 0.005f && roundingArea > circleArea + 0.01f)
            else assertEquals(circleArea, roundingArea, 0.01f)
            compose.runOnIdle { selected.value = PlayerCoverStyle.Vinyl }
            compose.mainClock.advanceTimeBy(96)
            val middle = redSpan()
            compose.mainClock.advanceTimeBy(600)
            val vinyl = redSpan()
            assertTrue("vinyl label should occupy roughly half of the disc: $vinyl", vinyl in 0.35f..0.53f)
            if (motionEnabled) {
                assertTrue("label must shrink continuously, not switch instantly: $middle -> $vinyl", middle > vinyl + 0.03f && middle < 0.98f)
                compose.runOnIdle { selected.value = PlayerCoverStyle.Default }
                compose.mainClock.advanceTimeBy(96)
                val growing = redSpan()
                compose.runOnIdle { selected.value = PlayerCoverStyle.Vinyl }
                assertEquals("retarget must preserve the currently drawn label", growing, redSpan(), 0.02f)
                compose.mainClock.advanceTimeBy(600)
                assertEquals(vinyl, redSpan(), 0.02f)
            } else {
                assertEquals("reduced motion must already be at its target", vinyl, middle, 0.02f)
            }
        } finally {
            compose.mainClock.autoAdvance = true
            file.delete()
        }
    }

    private fun redSpan(): Float {
        val pixels = compose.onNodeWithTag("cover-morph").captureToImage().toPixelMap()
        val y = pixels.height / 2
        val red = (0 until pixels.width).filter { x ->
            val color = pixels[x, y]
            color.red > 0.9f && color.green < 0.1f && color.blue < 0.1f
        }
        // 中心轴盖遮住部分像素，尺寸应按纸标两端的间距测量。
        return if (red.isEmpty()) 0f else (red.last() - red.first() + 1f) / pixels.width
    }

    private fun redCoverage(): Float {
        val pixels = compose.onNodeWithTag("cover-morph").captureToImage().toPixelMap()
        var red = 0
        var total = 0
        for (y in 0 until pixels.height step 6) for (x in 0 until pixels.width step 6) {
            val color = pixels[x, y]
            if (color.red > 0.9f && color.green < 0.1f && color.blue < 0.1f) red++
            total++
        }
        return red.toFloat() / total
    }

}
