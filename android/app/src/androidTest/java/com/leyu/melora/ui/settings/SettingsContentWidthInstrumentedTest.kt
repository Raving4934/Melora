package com.leyu.melora.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsContentWidthInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val page = mutableStateOf<SettingsSubPage>(SettingsSubPage.None)
    private val widthDp = mutableStateOf(1280)
    private val heightDp = mutableStateOf(800)
    private var density = 1f
    private fun showSettings(fontScale: Float? = null, constrainPopup: Boolean = false) {
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // 用真实像素构造逻辑窗口，在同一台模拟器上复测不同宽高。
                val logicalDensity = minOf(
                    constraints.maxWidth / widthDp.value.toFloat(),
                    constraints.maxHeight / heightDp.value.toFloat(),
                )
                val logicalFontScale = fontScale ?: LocalDensity.current.fontScale
                density = logicalDensity
                val window = LocalWindowInfo.current
                val viewport = if (constrainPopup) object : WindowInfo by window {
                    override val containerSize = IntSize(
                        (widthDp.value * logicalDensity).roundToInt(),
                        (heightDp.value * logicalDensity).roundToInt(),
                    )
                } else window
                CompositionLocalProvider(
                    LocalDensity provides Density(logicalDensity, logicalFontScale),
                    LocalWindowInfo provides viewport,
                ) {
                    MeloraTheme {
                        Box(
                            Modifier.requiredSize(widthDp.value.dp, heightDp.value.dp)
                                .consumeWindowInsets(WindowInsets.safeDrawing)
                                .testTag("settings-test-viewport"),
                        ) {
                            SettingsPageContent(
                                subPage = page.value,
                                onOpenDrawer = {},
                                onNavigate = { page.value = it },
                                onBack = { page.value = SettingsSubPage.None },
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertGeometry(subPage: SettingsSubPage, aboutUsesColumns: Boolean = false) {
        // 弹层也有滚动语义，宽度断言只测量设置页视口内的正文。
        val scroll = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("settings-test-viewport")))
        val nav = compose.onNodeWithContentDescription(if (subPage == SettingsSubPage.None) "打开侧栏" else "返回")
        compose.awaitStable(scroll)
        compose.awaitStable(nav)
        val (viewport, body, navigation) = compose.boundsInSameFrame(compose.onNodeWithTag("settings-test-viewport"), scroll, nav)
        // 自定义源和关于页将 16dp 留白放在 contentPadding，其余页面放在列表 Modifier。
        val outerGutters = when (subPage) {
            SettingsSubPage.CustomSource, SettingsSubPage.About -> 0
            else -> 32
        }
        val expectedBodyWidth = (widthDp.value - outerGutters) * density
        assertEquals("${subPage.title}正文宽度", expectedBodyWidth, body.width, 2f)
        assertEquals("${subPage.title}正文与原顶栏同起点", viewport.left + outerGutters / 2f * density, body.left, 1f)
        assertEquals("${subPage.title}右侧只保留统一边距，不能单独限宽留白", viewport.right - outerGutters / 2f * density, body.right, 1f)
        assertEquals("${subPage.title}滚动区域顶部不变", viewport.top, body.top, 1f)

        // 这两页把留白放在 contentPadding：仅检查滚动容器会漏掉卡片贴边或限宽回归。
        val card = when (subPage) {
            SettingsSubPage.CustomSource -> requireNotNull(
                compose.onNodeWithText("自动换源").fetchSemanticsNode().parent,
            )
            SettingsSubPage.About -> compose.onNodeWithTag("about-brand").fetchSemanticsNode()
            else -> null
        }?.boundsInRoot
        if (card != null) {
            val rightEdge = if (subPage == SettingsSubPage.About && aboutUsesColumns) {
                compose.onNodeWithTag("about-questions").fetchSemanticsNode().boundsInRoot.right
            } else {
                card.right
            }
            // LazyColumn 将左右 contentPadding 分别取整，再将剩余宽度分配给各列。
            val gutterPx = (16f * density).roundToInt()
            assertEquals("${subPage.title}卡片左侧16dp边距", viewport.left + gutterPx, card.left, 1f)
            assertEquals("${subPage.title}卡片右侧16dp边距", viewport.right - gutterPx, rightEdge, 1f)
        }

        assertTrue(
            "${subPage.title}顶栏导航应留在全宽外壳左侧",
            navigation.center.x - viewport.left < 64f * density,
        )
    }

    private fun checkAllPages(width: Int, aboutUsesColumns: Boolean = false) {
        widthDp.value = width
        showSettings(fontScale = 1f)
        SettingsSubPage.entries.forEach { subPage ->
            compose.runOnIdle { page.value = subPage }
            assertGeometry(subPage, aboutUsesColumns = aboutUsesColumns)
        }
    }

    @Test fun allSettingsPagesFillTheContentPaneWithConsistentGutters() = checkAllPages(1280, aboutUsesColumns = true)

    @Test fun allSettingsPagesKeepTheirPhoneWidthAndExistingGutters() = checkAllPages(390)

    @Test
    fun aboutBrandUsesQuestionCardBackgroundAndLimitsArtworkToBottomEnd() {
        val previousMode = MeloraSettings.themeMode.value
        val previousEInk = MeloraSettings.eInkMode.value
        widthDp.value = 390
        page.value = SettingsSubPage.About

        try {
            showSettings(fontScale = 1f)
            val brandCard = compose.onNodeWithTag("about-brand")
            val questionsCard = compose.onNodeWithTag("about-questions")
            for ((mode, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = mode
                    MeloraSettings.eInkMode.value = ink
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (mode == ThemeMode.Dark)
                }

                // 从卡片内部留白取样，避开图文、分隔线和圆角边缘。
                val brand = brandCard.assertIsDisplayed().captureToImage().toPixelMap()
                val questions = questionsCard.assertIsDisplayed().captureToImage().toPixelMap()
                val background = questions[questions.width / 2, questions.height / 30]
                val bottomEnd = brand[(brand.width * 0.90f).toInt(), (brand.height * 0.88f).toInt()]
                val appearance = "$mode，墨水屏 $ink"
                assertEquals("$appearance 的品牌卡顶部应与常见问题卡同色", background, brand[brand.width / 2, brand.height / 12])
                assertEquals("$appearance 的品牌卡左下应保留纯色", background, brand[brand.width / 5, brand.height * 11 / 12])
                if (ink) {
                    assertEquals("墨水屏品牌卡右下应保持纯色", background, bottomEnd)
                } else {
                    assertTrue("$appearance 的品牌卡右下应显示岛屿装饰", bottomEnd != background)
                }
            }
        } finally {
            MeloraSettings.themeMode.value = previousMode
            MeloraSettings.eInkMode.value = previousEInk
        }
    }

    @Test
    fun aboutKeepsBrandActionsReadableAndExpandsFaqInlineOnNarrowWindows() {
        widthDp.value = 320
        page.value = SettingsSubPage.About
        showSettings(fontScale = 1.5f)

        for (title in listOf("检测更新", "版本记录")) {
            compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction().assertIsEnabled()
            val layout = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(title, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layout)) }
            val text = layout.single()
            // 语义树重建的段落可能占满整行，按实际文字边界检查按钮内有无裁切。
            val diagnostic = "$title 在窄屏大字号下分配 ${text.size}，行末 ${text.getLineRight(0)}"
            assertEquals(diagnostic, 1, text.lineCount)
            assertEquals(diagnostic, title.length, text.getLineEnd(0, visibleEnd = true))
            assertFalse(diagnostic, text.isLineEllipsized(0))
            assertTrue(diagnostic, text.getLineLeft(0) >= -1f && text.getLineRight(0) <= text.size.width + 1f)
            assertTrue(diagnostic, text.getLineBottom(0) <= text.size.height + 1f)
        }

        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("常见问题"))
        compose.onNodeWithText("常见问题").assertIsDisplayed()
        list.performScrollToNode(hasText("如何获取官方版本？"))
        compose.onNodeWithText("如何获取官方版本？").assertIsDisplayed().assertHasClickAction()

        val question = hasText("遇到问题如何反馈？") and hasClickAction()
        val issue = hasText("前往 GitHub 提交 Issue") and hasClickAction()
        list.performScrollToNode(question)
        compose.onNode(issue).assertDoesNotExist()
        compose.onNode(question).assertIsDisplayed().performClick()
        list.performScrollToNode(issue)
        compose.onNode(issue).assertIsDisplayed().assertIsEnabled()

        list.performScrollToNode(question)
        compose.onNode(question).performClick()
        compose.onNode(issue).assertDoesNotExist()
    }

    @Test
    fun aboutResourceActionsStayReachableOnWideWindows() {
        widthDp.value = 1280
        page.value = SettingsSubPage.About
        showSettings(fontScale = 1f)

        assertAboutColumns()
        val (brand, resources) = compose.boundsInSameFrame(
            compose.onNodeWithTag("about-brand"),
            compose.onNodeWithTag("about-resources"),
        )
        assertEquals("资源卡与品牌卡左边缘对齐", brand.left, resources.left, 1f)
        assertEquals("资源卡与品牌卡右边缘对齐", brand.right, resources.right, 1f)
        assertTrue("资源卡位于品牌卡下方", resources.top > brand.bottom)
        val list = compose.onNode(hasScrollAction())
        for (title in listOf("崩溃日志", "用户隐私协议", "开源许可", "免责声明")) {
            val entry = hasText(title) and hasClickAction()
            list.performScrollToNode(entry)
            compose.onNode(entry).assertIsDisplayed().assertIsEnabled()
        }
    }

    @Test
    fun aboutShowsFaqOnTheFirstScreenInLandscapeAndKeepsItExpandedOnResize() {
        widthDp.value = 800
        heightDp.value = 360
        page.value = SettingsSubPage.About
        showSettings(fontScale = 1f)

        assertGeometry(SettingsSubPage.About, aboutUsesColumns = true)
        assertAboutColumns()
        compose.onAllNodes(hasScrollAction(), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("检测更新").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("版本记录").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("常见问题").assertIsDisplayed()
        compose.onNodeWithText("为什么能搜到歌曲却无法播放？").assertIsDisplayed()

        val question = hasText("如何获取官方版本？") and hasClickAction()
        val answer = hasText("乐屿只在 GitHub 发布", substring = true)
        compose.onNode(question).assertIsDisplayed().performClick()
        compose.onNode(answer).assertIsDisplayed()

        val list = compose.onNode(hasScrollAction())
        val disclaimer = hasText("免责声明") and hasClickAction()
        list.performScrollToNode(disclaimer)
        compose.onNode(disclaimer).assertIsDisplayed().assertIsEnabled()

        compose.runOnIdle {
            widthDp.value = 390
            heightDp.value = 800
        }
        list.performScrollToNode(question)
        val expanded = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开")
        compose.onNode(question and expanded).assertIsDisplayed()
        list.performScrollToNode(answer)
        compose.onNode(answer).assertIsDisplayed()
    }

    private fun assertAboutColumns() {
        val (brand, questions) = compose.boundsInSameFrame(
            compose.onNodeWithTag("about-brand"),
            compose.onNodeWithTag("about-questions"),
        )
        assertEquals("品牌卡与常见问题卡顶部对齐", brand.top, questions.top, 1f)
        assertTrue("常见问题卡位于品牌卡右侧", questions.left > brand.right)
    }

    @Test
    fun resizingKeepsSettingsNavigationWorking() {
        widthDp.value = 390
        showSettings()
        compose.onNodeWithText("基本设置").performClick()
        compose.waitForIdle()
        assertGeometry(SettingsSubPage.Basic)

        compose.runOnIdle { widthDp.value = 1280 }
        compose.waitForIdle()
        assertGeometry(SettingsSubPage.Basic)

        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitForIdle()
        assertGeometry(SettingsSubPage.None)
    }

    @Test
    fun playbackSettingsTogglesSimulatedWordLyricsOnANarrowWindow() {
        val previous = MeloraSettings.simulateWordLyrics.value
        try {
            MeloraSettings.updateSimulateWordLyrics(true)
            widthDp.value = 320
            showSettings(fontScale = 1.5f)
            compose.onNodeWithText("播放设置").performClick()

            val toggle = hasContentDescription("模拟逐字歌词")
            compose.onNode(hasScrollAction()).performScrollToNode(toggle)
            val row = compose.onNode(toggle)
            row.assertIsDisplayed().assertIsOn().performClick()
            row.assertIsOff()
            assertFalse(MeloraSettings.simulateWordLyrics.value)
            row.performClick().assertIsOn()
            assertTrue(MeloraSettings.simulateWordLyrics.value)
        } finally {
            MeloraSettings.updateSimulateWordLyrics(previous)
        }
    }

    @Test
    fun customEffectsOpensOnItsOwnAndReturnsToPlaybackSettings() {
        val previous = MeloraSettings.audioOutputMode.value
        try {
            MeloraSettings.audioOutputMode.value = AudioOutputMode.Auto
            widthDp.value = 360
            page.value = SettingsSubPage.Playback
            showSettings(fontScale = 1.4f)
            val entry = hasText(compose.activity.getString(R.string.eq_library)) and hasClickAction()
            compose.onNode(hasScrollAction()).performScrollToNode(entry)
            compose.awaitStable(compose.onNode(entry))
            compose.onNode(entry).performClick()
            val add = compose.onNodeWithContentDescription(compose.activity.getString(R.string.eq_add))
            compose.awaitStable(add)
            add.assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.dsp_tone_pop)).assertDoesNotExist()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.awaitStable(compose.onNode(entry))
            compose.onNode(entry).assertIsDisplayed()
            assertEquals(SettingsSubPage.Playback, page.value)
        } finally {
            MeloraSettings.audioOutputMode.value = previous
        }
    }

    @Test
    fun outputModesStayReachableInShortWindowsAcrossAppearances() {
        val originalMode = MeloraSettings.audioOutputMode.value
        val originalTheme = MeloraSettings.themeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        val originalBlur = MeloraSettings.componentBlurMode.value
        try {
            MeloraSettings.updateAudioOutputMode(AudioOutputMode.Auto)
            widthDp.value = 300
            heightDp.value = 220
            page.value = SettingsSubPage.Playback
            showSettings(fontScale = 1.8f, constrainPopup = true)

            val title = compose.activity.getString(R.string.audio_output_mode_title)
            val labels = AudioOutputMode.entries.associateWith { compose.activity.getString(it.title) }
            val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            val appearances = listOf(
                Triple(ThemeMode.Light, false, AudioOutputMode.HiRes),
                Triple(ThemeMode.Dark, false, AudioOutputMode.BitPerfect),
                Triple(ThemeMode.Light, true, AudioOutputMode.Auto),
            )
            for ((theme, ink, nextMode) in appearances) {
                val selected = MeloraSettings.audioOutputMode.value
                compose.runOnIdle {
                    MeloraSettings.updateThemeMode(theme)
                    MeloraSettings.updateEInkMode(ink)
                    MeloraSettings.updateComponentBlurMode(
                        if (theme == ThemeMode.Dark) ComponentBlurMode.All else ComponentBlurMode.Off,
                    )
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                }
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(title))
                val row = compose.onNode(hasText(title) and hasText(labels.getValue(selected)))
                compose.awaitStable(row.performScrollTo())
                compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
                row.assertIsDisplayed().assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(5_000) { compose.onAllNodes(radio).fetchSemanticsNodes().size == labels.size }
                compose.onNode(radio and hasText(labels.getValue(selected))).performScrollTo().assertIsSelected()
                val next = compose.onNode(radio and hasText(labels.getValue(nextMode)))
                compose.awaitStable(next.performScrollTo())
                next.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(5_000) {
                    compose.activity.hasWindowFocus() && compose.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(nextMode, MeloraSettings.audioOutputMode.value)
            }
        } finally {
            MeloraSettings.updateAudioOutputMode(originalMode)
            MeloraSettings.updateThemeMode(originalTheme)
            MeloraSettings.updateEInkMode(originalEInk)
            MeloraSettings.updateComponentBlurMode(originalBlur)
        }
    }

    @Test
    fun narrowSettingsOfferIndependentMasterQualityPreferences() {
        val previousWifi = MeloraSettings.playQualityWifi.value
        val previousMobile = MeloraSettings.playQualityMobile.value
        val previousDownload = MeloraSettings.downloadQuality.value
        try {
            MeloraSettings.updatePlayQualityWifi("320k")
            MeloraSettings.updatePlayQualityMobile("128k")
            MeloraSettings.updateDownloadQuality("flac24bit")
            widthDp.value = 320
            page.value = SettingsSubPage.Playback
            showSettings(fontScale = 1.5f)

            val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            fun chooseMaster(setting: String, currentLabel: String, touchNearTop: Boolean) {
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(setting))
                val row = compose.onNodeWithText(setting)
                compose.awaitStable(row)
                compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
                val node = row.fetchSemanticsNode()
                val (rowBounds, cardBounds) = compose.runOnIdle {
                    node.boundsInRoot to requireNotNull(node.parent).boundsInRoot
                }
                assertEquals(
                    "$setting 的按压范围应贴齐卡片边缘",
                    if (touchNearTop) cardBounds.top else cardBounds.bottom,
                    if (touchNearTop) rowBounds.top else rowBounds.bottom,
                    1f,
                )
                row.performTouchInput {
                    val inset = 2f * density
                    click(Offset(centerX, if (touchNearTop) inset else height - inset))
                }
                compose.waitUntil(5_000) { !compose.activity.hasWindowFocus() }
                for (badge in listOf("SD", "HQ", "SQ", "HR", "母带")) {
                    compose.onNodeWithText(badge, useUnmergedTree = true).assertExists()
                }
                val current = compose.onNode(radio and hasText(currentLabel))
                current.performScrollTo().assertIsSelected()
                val master = compose.onNode(radio and hasText("母带优先"))
                compose.awaitStable(master.performScrollTo())
                master.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(5_000) { compose.activity.hasWindowFocus() && compose.onAllNodes(radio).fetchSemanticsNodes().isEmpty() }
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(setting))
                compose.onNode(hasText(setting) and hasText("母带优先")).assertIsDisplayed()
            }

            compose.onNode(hasScrollAction()).performScrollToNode(hasText("WIFI/以太网首选音质，不可用时自动降级"))
            chooseMaster("WiFi 网络音质", "320k 高品", touchNearTop = true)
            assertEquals("master", MeloraSettings.playQualityWifi.value)
            assertEquals("128k", MeloraSettings.playQualityMobile.value)
            assertEquals("flac24bit", MeloraSettings.downloadQuality.value)

            chooseMaster("移动网络音质", "128k 标清", touchNearTop = false)
            assertEquals("master", MeloraSettings.playQualityMobile.value)
            assertEquals("flac24bit", MeloraSettings.downloadQuality.value)

            compose.runOnIdle { page.value = SettingsSubPage.Download }
            chooseMaster("下载音质", "Hi-Res 24bit", touchNearTop = true)
            assertEquals("master", MeloraSettings.downloadQuality.value)
        } finally {
            MeloraSettings.updatePlayQualityWifi(previousWifi)
            MeloraSettings.updatePlayQualityMobile(previousMobile)
            MeloraSettings.updateDownloadQuality(previousDownload)
        }
    }
}
