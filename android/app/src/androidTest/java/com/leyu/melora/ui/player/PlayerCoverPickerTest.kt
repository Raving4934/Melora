package com.leyu.melora.ui.player

import android.graphics.Bitmap
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage

import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.withDialogViewport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.R
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.ceil

@Composable
internal fun testPlayerArtwork(url: String? = null): PlayerArtwork {
    val dark = LocalPlayerColors.current.isDark
    return rememberPlayerArtwork(
        url, uid = "test-artwork", sizePx = 512, retryOnError = false, motionEnabled = false,
        darkness = { if (dark) 1f else 0f },
    )
}

@RunWith(AndroidJUnit4::class)
class PlayerCoverPickerTest {
    @get:Rule val compose = createComposeRule()

    private val originalAppearance = MeloraAppearance.mode

    @Before
    fun useColorDisplay() {
        // 播放器配色和抽屉底板分别读取局部颜色与应用外观，不能继承上一用例的墨水屏底板。
        compose.runOnUiThread { MeloraAppearance.isEInk = false }
    }

    @After
    fun restoreAppearance() {
        compose.runOnUiThread { MeloraAppearance.mode = originalAppearance }
    }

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
    fun fluidStylesHaveDistinctPreviewContoursWithoutArtworkInBothThemes() {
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
        compose.awaitStable("player-cover-picker")
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark.value = isDark }
            val previews = listOf(PlayerCoverStyle.FluidGlow, PlayerCoverStyle.LiquidPlanet).map { style ->
                val option = compose.revealCover(style)
                compose.awaitStable(option)
                val pixels = compose.onNodeWithTag("player-cover-preview-${style.storageValue}", useUnmergedTree = true)
                    .assertIsDisplayed().captureToImage().toPixelMap()
                val background = pixels[0, 0]
                // 在中心音符之外取样，确认无图时可见的仍是各自的轮廓。
                val ringSamples = buildList {
                    for (y in -12..12) for (x in -12..12) {
                        val distanceSquared = x * x + y * y
                        if (distanceSquared in 40..144) {
                            add(pixels[(x + 13) * pixels.width / 26, (y + 13) * pixels.height / 26])
                        }
                    }
                }
                assertTrue("无图时 $style 外圈可辨，dark=$isDark",
                    ringSamples.count { colorDistance(it, background) >= 0.025f } >= 8)
                ringSamples
            }
            assertTrue("两种无图预览的外圈不同，dark=$isDark",
                previews[0].zip(previews[1]).count { (glow, planet) -> colorDistance(glow, planet) >= 0.025f } >= 8)
        }
    }

    private fun colorDistance(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    @Test
    fun lighterPlayerPickerHasOnlyItsScrimInBothAppThemes() {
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
            assertEquals("Picker background alpha when appDark=$appDark", 0.94f, pixel.alpha, 0.02f)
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

        val options = PlayerCoverStyle.entries
        fun awaitPickerClosed() = compose.waitUntil("等待抽屉收起后的回调", timeoutMillis = 5_000) {
            !visible.value
        }
        compose.onNodeWithTag("player-cover-default").assertIsNotSelected()
        compose.onNodeWithTag("player-cover-circle").assertIsSelected()
        options.forEach { style ->
            compose.awaitStable("player-cover-picker")
            val option = compose.revealCover(style)
            compose.awaitStable(option)
            option.assertIsDisplayed().assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            if (compose.runOnIdle { selected.value == style }) option.assertIsSelected() else option.assertIsNotSelected()
            option.performClick()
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
            val reopenedChoice = cover(style)
            compose.awaitStable(reopenedChoice)
            reopenedChoice.assertIsDisplayed().assertIsSelected()
            compose.onNodeWithTag("player-cover-check-${style.storageValue}", useUnmergedTree = true).assertIsDisplayed()
            options.filter { it != style }.forEach {
                compose.onNodeWithTag("player-cover-check-${it.storageValue}", useUnmergedTree = true).assertDoesNotExist()
            }
            compose.onNodeWithTag("player-cover-picker").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(options.toList(), selections.toList()) }
        compose.onNodeWithTag("player-cover-immersive").performScrollTo().also { compose.awaitStable(it) }.performClick()
        awaitPickerClosed()
        compose.runOnIdle {
            assertEquals(options.size, selections.size)
            assertEquals(1, immersiveCount.intValue)
            assertEquals(0, dismissCount.intValue)
        }
        compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        compose.awaitStable("player-cover-picker")
        compose.onNodeWithTag("player-cover-cancel").performScrollTo().also { compose.awaitStable(it) }.performClick()
        awaitPickerClosed()
        compose.runOnIdle {
            assertEquals(options.size, selections.size)
            assertEquals(1, immersiveCount.intValue)
            assertEquals(1, dismissCount.intValue)
        }
        compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
    }

    @Test
    fun longPressAppliesEachStyleWithDiffusionAndTapRestoresTheSameStyle() {
        val selected = mutableStateOf(PlayerCoverStyle.Default)
        val diffusion = mutableStateOf(false)
        val visible = mutableStateOf(true)
        val applications = mutableStateListOf<Pair<PlayerCoverStyle, Boolean>>()

        fun apply(style: PlayerCoverStyle, withDiffusion: Boolean) {
            applications.add(style to withDiffusion)
            selected.value = style
            diffusion.value = withDiffusion
            visible.value = false
        }

        compose.setContent {
            if (visible.value) PlayerAppearanceProvider(dark = true) {
                PlayerCoverPicker(
                    selected = selected.value,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = ThemeMode.Auto,
                    onThemeModeChange = {},
                    onSelect = { apply(it, false) },
                    onToggleImmersive = {},
                    onDismiss = { visible.value = false },
                    diffusionEnabled = diffusion.value,
                    onSelectDiffusion = { apply(it, true) },
                )
            }
        }

        val expected = mutableListOf<Pair<PlayerCoverStyle, Boolean>>()
        PlayerCoverStyle.entries.forEachIndexed { index, style ->
            compose.awaitStable("player-cover-picker")
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_hint)).assertIsDisplayed()
            val card = compose.revealCover(style)
            assertEquals(
                pickerString(R.string.player_cover_apply_diffusion),
                card.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label,
            )

            card.performTouchInput { longClick() }
            compose.waitUntil(5_000) { !visible.value }
            expected.add(style to true)
            compose.runOnIdle {
                assertEquals(expected, applications.toList())
                visible.value = true
            }

            compose.awaitStable("player-cover-picker")
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_active_hint)).assertIsDisplayed()
            compose.revealCover(style).assertIsSelected()
                .assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    pickerString(R.string.player_cover_diffusion_active),
                ))
                .performTouchInput { click() }
            compose.waitUntil(5_000) { !visible.value }
            expected.add(style to false)
            compose.runOnIdle {
                assertEquals(expected, applications.toList())
                visible.value = index < PlayerCoverStyle.entries.lastIndex
            }
        }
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
        val cards = compose.boundsInSameFrame(*options.map { (_, tag) -> compose.onNodeWithTag(tag) }.toTypedArray())
        val gap = with(compose.density) { 7.dp.toPx() }
        cards.sortedBy { it.left }.zipWithNext().forEach { (left, right) ->
            assertEquals("主题选项应分为三张独立卡片", gap, right.left - left.right, 1f)
            assertEquals(left.top, right.top, 1f)
            assertEquals(left.width, right.width, 1f)
            assertEquals(left.height, right.height, 1f)
        }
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
        assertTextColor(pickerString(R.string.player_cover_tap_hint), secondary)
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
    fun compactFanMovesContinuouslyAndWrapsWithoutApplyingTheFocusedCard() {
        val initial = PlayerCoverStyle.Circle
        val selected = mutableStateOf(initial)
        val selections = mutableStateListOf<PlayerCoverStyle>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
                PlayerAppearanceProvider(dark = true) {
                    PlayerCoverPicker(
                        selected = selected.value,
                        artwork = testPlayerArtwork(),
                        immersive = false,
                        motionEnabled = true,
                        themeMode = ThemeMode.Auto,
                        onThemeModeChange = {},
                        onSelect = { selections.add(it); selected.value = it },
                        onToggleImmersive = {},
                        onDismiss = {},
                        onSelectDiffusion = { error("横滑不能触发扩散") },
                    )
                }
            }
        }

        compose.awaitStable("player-cover-cards")
        compose.withDialogViewport(widthDp = 360, heightDp = 550) {
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_hint)).assertIsDisplayed()
            val cards = PlayerCoverStyle.entries.map { cover(it) }
            val deck = coverCarousel()
            cards.take(3).forEach { it.assertIsDisplayed() }
            cards.drop(3).forEach { it.assertIsNotDisplayed() }
            val (deckBounds, bounds) = compose.boundsInSameFrame(deck, *cards.take(3).toTypedArray())
                .let { it.first() to it.drop(1) }
            val lift = with(compose.density) { 12.dp.toPx() }
            assertTrue(bounds.zipWithNext().all { (left, right) -> right.center.x > left.center.x })
            assertTrue(bounds[1].center.y + lift < minOf(bounds[0].center.y, bounds[2].center.y))
            assertTrue("选中的卡片应位于滑轨中央", abs(bounds[1].center.x - deckBounds.center.x) < 2f)
            val circle = cover(PlayerCoverStyle.Circle)
            deck.performTouchInput {
                down(Offset(width * 0.68f, center.y))
                moveTo(Offset(width * 0.56f, center.y), delayMillis = 160)
            }
            try {
                val partway = compose.boundsInSameFrame(circle).single()
                deck.performTouchInput {
                    moveTo(Offset(width * 0.45f, center.y), delayMillis = 160)
                }
                val farther = compose.boundsInSameFrame(circle).single()
                assertTrue(farther.center.x < partway.center.x && partway.center.x < bounds[1].center.x)
                assertTrue(farther.center.y > partway.center.y && partway.center.y > bounds[1].center.y)
            } finally {
                deck.performTouchInput { up() }
            }
            val snapped = compose.awaitStable(cover(PlayerCoverStyle.Vinyl))
            assertTrue("慢速横滑松手后应吸附到一个完整卡片", abs(snapped.center.x - deckBounds.center.x) < 3f)

            val planet = cover(PlayerCoverStyle.LiquidPlanet)
            val square = cover(PlayerCoverStyle.Default)
            deck.performScrollToIndex(PlayerCoverStyle.LiquidPlanet.ordinal)
            assertEquals(deckBounds.center.x, compose.awaitStable(planet).center.x, 2f)
            deck.performTouchInput {
                swipe(Offset(width * 0.70f, center.y), Offset(width * 0.36f, center.y), durationMillis = 700)
            }
            assertEquals("末尾继续左滑回到方形", deckBounds.center.x, compose.awaitStable(square).center.x, 2f)
            deck.performTouchInput {
                swipe(Offset(width * 0.36f, center.y), Offset(width * 0.70f, center.y), durationMillis = 700)
            }
            assertEquals("首项继续右滑回到液态星球", deckBounds.center.x, compose.awaitStable(planet).center.x, 2f)
            compose.runOnIdle {
                assertEquals(initial, selected.value)
                assertTrue(selections.isEmpty())
            }
            planet.assertIsNotSelected().performTouchInput { click() }
            compose.waitUntil(5_000) { selections.isNotEmpty() }
            compose.runOnIdle {
                assertEquals(PlayerCoverStyle.LiquidPlanet, selected.value)
                assertEquals(listOf(PlayerCoverStyle.LiquidPlanet), selections.toList())
            }
        }
    }

    @Test
    fun compactFanKeyboardFocusWrapsWithoutSelectingUntilEnter() {
        val selections = mutableStateListOf<PlayerCoverStyle>()
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                PlayerCoverPicker(
                    selected = PlayerCoverStyle.LiquidPlanet,
                    artwork = testPlayerArtwork(),
                    immersive = false,
                    motionEnabled = false,
                    themeMode = ThemeMode.Auto,
                    onThemeModeChange = {},
                    onSelect = { selections.add(it) },
                    onToggleImmersive = {},
                    onDismiss = {},
                )
            }
        }
        compose.awaitStable(coverCarousel())
        compose.withDialogViewport(widthDp = 360, heightDp = 550) {
            val planet = cover(PlayerCoverStyle.LiquidPlanet)
            val square = cover(PlayerCoverStyle.Default)
            val dialogView = (planet.fetchSemanticsNode().root as ViewRootForTest).view
            val wasInTouchMode = compose.runOnUiThread { dialogView.isInTouchMode }
            try {
                // 焦点属于抽屉的独立窗口，先在这个窗口退出触摸模式。
                compose.runOnUiThread { dialogView.requestFocusFromTouch() }
                compose.waitUntil(5_000) { compose.runOnUiThread { !dialogView.isInTouchMode } }
                planet.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
                planet.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
                square.assertIsFocused().assertIsNotSelected()
                val (deckBounds, squareBounds) = compose.boundsInSameFrame(coverCarousel(), square)
                assertEquals(deckBounds.center.x, squareBounds.center.x, 2f)
                planet.assertIsSelected()
                compose.runOnIdle { assertTrue(selections.isEmpty()) }
                square.performKeyInput { pressKey(Key.Enter) }
                compose.waitUntil(5_000) { selections.isNotEmpty() }
                compose.runOnIdle { assertEquals(listOf(PlayerCoverStyle.Default), selections.toList()) }
            } finally {
                if (wasInTouchMode) InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
            }
        }
    }

    @Test
    fun allFiveCardsFitInOneRowWhenThePickerHasEnoughWidth() {
        var windowScale = 1f
        var systemBarsDp = 0f
        compose.setContent {
            val density = LocalDensity.current
            val windowWidth = LocalWindowInfo.current.containerSize.width
            val scale = (windowWidth / (680f * density.density)).coerceIn(0.1f, 1f)
            windowScale = scale
            val bars = WindowInsets.safeDrawing
            systemBarsDp = (bars.getTop(density) + bars.getBottom(density)) / density.density
            CompositionLocalProvider(LocalDensity provides Density(density.density * scale, fontScale = 1f)) {
                PlayerAppearanceProvider(dark = true) {
                    PlayerCoverPicker(
                        selected = PlayerCoverStyle.FluidGlow,
                        artwork = testPlayerArtwork(),
                        immersive = false,
                        motionEnabled = false,
                        themeMode = ThemeMode.Dark,
                        onThemeModeChange = {},
                        onSelect = {},
                        onToggleImmersive = {},
                        onDismiss = {},
                        onSelectDiffusion = {},
                    )
                }
            }
        }
        compose.awaitStable("player-cover-cards")
        val cards = PlayerCoverStyle.entries.map { compose.onNodeWithTag("player-cover-${it.storageValue}").assertIsDisplayed() }
        val bounds = compose.boundsInSameFrame(*cards.toTypedArray())
        assertEquals(5, bounds.size)
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right < right.left })
        assertTrue(bounds.maxOf { it.center.y } - bounds.minOf { it.center.y } < with(compose.density) { 12.dp.toPx() })
        compose.onNodeWithTag("player-cover-fluid_glow").assertIsSelected()
        // 模拟 360dp 横屏扣除上下各 24dp 后的可用高度。系统栏按宿主像素占位，不随内容密度缩小。
        val width = (640 * windowScale).toInt()
        val dark = compose.onNodeWithTag("player-cover-theme-dark")
        compose.withDialogViewport(width, ceil(312 * windowScale + systemBarsDp).toInt()) {
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_hint)).assertIsDisplayed()
            val (cancel, title, toggle, deck, theme) = compose.boundsInSameFrame(
                compose.onNodeWithTag("player-cover-cancel").assertIsDisplayed(),
                compose.onNodeWithTag("player-cover-heading").assertIsDisplayed(),
                compose.onNodeWithTag("player-cover-immersive").assertIsDisplayed(),
                coverCarousel().assertIsDisplayed(),
                dark.assertIsDisplayed(),
            )
            assertTrue(cancel.right <= title.left && title.right <= toggle.left)
            assertEquals(title.center.y, cancel.center.y, 2f)
            assertEquals(title.center.y, toggle.center.y, 2f)
            assertTrue(toggle.bottom <= deck.top && deck.bottom < theme.top)
            assertEquals("横屏主题卡片下沿不应被裁切", dark.fetchSemanticsNode().size.height.toFloat(), theme.height, 1f)
        }
        compose.withDialogViewport(width, ceil(220 * windowScale + systemBarsDp).toInt()) {
            dark.performScrollTo().assertIsDisplayed()
            val card = dark.fetchSemanticsNode()
            assertEquals("矮窗滚动后应露出完整主题卡片", card.size.height.toFloat(), card.boundsInRoot.height, 1f)
        }
    }

    @Test
    fun inkPickerKeepsCardsAndActionsReachableWithLargeTextInAShortWindow() {
        val changedTheme = mutableStateOf(ThemeMode.Auto)
        val selected = mutableStateOf(PlayerCoverStyle.FluidGlow)
        val open = mutableStateOf(true)
        compose.runOnUiThread { MeloraAppearance.isEInk = true }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                WithMeloraSheetTheme(darkTheme = false) {
                    if (open.value) PlayerAppearanceProvider(dark = false, eInk = true) {
                        PlayerCoverPicker(
                            selected = selected.value,
                            artwork = testPlayerArtwork(),
                            immersive = false,
                            motionEnabled = false,
                            themeMode = changedTheme.value,
                            onThemeModeChange = { changedTheme.value = it },
                            onSelect = { selected.value = it; open.value = false },
                            onToggleImmersive = {},
                            onDismiss = { open.value = false },
                            diffusionEnabled = true,
                            onSelectDiffusion = { error("墨水屏不能触发扩散") },
                        )
                    }
                }
            }
        }
        compose.awaitStable("player-cover-cards")
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            cover(PlayerCoverStyle.FluidGlow).assertIsSelected()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_hint)).assertDoesNotExist()
            compose.onNodeWithText(pickerString(R.string.player_cover_diffusion_active_hint)).assertDoesNotExist()
            compose.revealCover(PlayerCoverStyle.FluidGlow).assertIsDisplayed()
            assertTitleFits("流体光晕")
            compose.revealCover(PlayerCoverStyle.LiquidPlanet).assertIsDisplayed().assertIsNotSelected()
            assertTitleFits("液态星球")
            compose.onNodeWithTag("player-cover-theme-light").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("player-cover-immersive").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("player-cover-cancel").performScrollTo().assertIsDisplayed()
            compose.revealCover(PlayerCoverStyle.LiquidPlanet).assertIsDisplayed().assertHasClickAction().performClick()
            compose.waitUntil(5_000) { !open.value }
            compose.runOnIdle {
                assertEquals(PlayerCoverStyle.LiquidPlanet, selected.value)
                assertEquals(ThemeMode.Light, changedTheme.value)
            }
        }
        compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
    }

    private fun coverCarousel() = compose.onNodeWithTag("player-cover-cards")

    private fun cover(style: PlayerCoverStyle) = compose.onNodeWithTag("player-cover-${style.storageValue}")

    private fun pickerString(id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun assertTitleFits(title: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        assertFalse(
            "$title 的字号倍率为 ${layout.layoutInput.density.fontScale}，排版尺寸为 ${layout.size}，约束为 ${layout.layoutInput.constraints}，" +
                "段落尺寸为 ${layout.multiParagraph.width} × ${layout.multiParagraph.height}，行数为 ${layout.lineCount}",
            layout.hasVisualOverflow,
        )
        (0 until layout.lineCount).forEach { line ->
            assertFalse("$title 的第 ${line + 1} 行应完整显示", layout.isLineEllipsized(line))
        }
        assertEquals(title.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }
    @Test fun sameArtworkMorphsContinuouslyIntoVinylAndCanReverse() {
        verifyArtworkMorph(motionEnabled = true)
    }

    @Test fun disabledMotionAppliesTheCoverStyleWithoutIntermediateFrames() {
        verifyArtworkMorph(motionEnabled = false)
    }

    @Test fun vinylLabelIsUnobstructedAtMiniAndFullSizesAndDuringHandoff() {
        val file = createRedArtwork()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f)) {
                    val artwork = testPlayerArtwork(file.toURI().toString())
                    Column {
                        NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                            Modifier.size(46.dp).testTag("mini-vinyl"), cornerRadius = 11,
                            motionEnabled = false)
                        Row {
                            NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                                Modifier.size(88.dp).testTag("full-vinyl"), motionEnabled = false)
                            NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                                Modifier.size(88.dp).testTag("shared-vinyl"), motionEnabled = false,
                                frameCornerRadius = { 11.dp })
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { redSpan(artworkPixels("mini-vinyl")) > 0.5f }
            listOf("mini-vinyl", "full-vinyl", "shared-vinyl").forEach { tag ->
                assertVinylLabel(tag, artworkPixels(tag))
            }
        } finally {
            file.delete()
        }
    }

    @Test fun missingVinylArtworkAddsANoteOnlyInsideTheLabel() {
        val artwork = PlayerArtwork { 0f }
        compose.setContent {
            Box(Modifier.background(Color(0xFF8A7972))) {
                NowPlayingArtwork(artwork, PlayerCoverStyle.Vinyl,
                    Modifier.size(120.dp).testTag("vinyl-placeholder"), motionEnabled = false)
            }
        }
        val loading = artworkPixels("vinyl-placeholder")
        compose.runOnIdle { artwork.show(null, showsNote = true) }
        val missing = artworkPixels("vinyl-placeholder")
        var notePixels = 0
        for (y in 0 until missing.height) for (x in 0 until missing.width) {
            if (missing[x, y].luminance() - loading[x, y].luminance() <= 0.08f) continue
            assertTrue("缺图音符应留在盘心内",
                abs(x + 0.5f - missing.width / 2f) < missing.width * 0.13f &&
                    abs(y + 0.5f - missing.height / 2f) < missing.height * 0.13f)
            notePixels++
        }
        assertTrue("确认缺图后盘心应出现可见的音符", notePixels > 0)
    }

    private fun verifyArtworkMorph(motionEnabled: Boolean) {
        val file = createRedArtwork()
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
            assertVinylLabel("cover-morph", artworkPixels("cover-morph"))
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

    private fun createRedArtwork(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("vinyl-red-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun artworkPixels(tag: String): PixelMap =
        compose.onNodeWithTag(tag).captureToImage().toPixelMap()

    private fun isFixtureRed(color: Color): Boolean =
        color.red > 0.9f && color.green < 0.1f && color.blue < 0.1f

    private fun redSpan(pixels: PixelMap = artworkPixels("cover-morph")): Float =
        (0 until pixels.width).count { isFixtureRed(pixels[it, pixels.height / 2]) }.toFloat() / pixels.width

    private fun assertVinylLabel(tag: String, pixels: PixelMap) {
        val y = pixels.height / 2
        assertEquals("黑胶封面直径应占盘面的 62%，$tag", 0.96f * 0.62f, redSpan(pixels), 0.035f)
        for (x in pixels.width * 2 / 5..pixels.width * 3 / 5) {
            assertTrue("黑胶封面中央应保持无遮挡，$tag", isFixtureRed(pixels[x, y]))
        }
    }

    private fun redCoverage(): Float {
        val pixels = artworkPixels("cover-morph")
        var red = 0
        var total = 0
        for (y in 0 until pixels.height step 6) for (x in 0 until pixels.width step 6) {
            if (isFixtureRed(pixels[x, y])) red++
            total++
        }
        return red.toFloat() / total
    }

}

internal fun ComposeTestRule.revealCover(style: PlayerCoverStyle): SemanticsNodeInteraction {
    val tag = "player-cover-${style.storageValue}"
    // 短窗先滚回整排卡片，再使用循环卡片轨道的定位语义。
    val deck = onNodeWithTag("player-cover-cards").performScrollTo()
    awaitStable(deck)
    if (deck.fetchSemanticsNode().config.contains(SemanticsActions.ScrollToIndex)) {
        deck.performScrollToIndex(style.ordinal)
    }
    return onNodeWithTag(tag).performScrollTo().also { awaitStable(it) }
}
