package com.leyu.melora.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.LocalChromeSystemTopInset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhonePortraitSettingsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val playerBar = "settings-portrait-test-player-bar"

    @Test
    fun portraitMenuGroupsAllEntriesAbovePlayerAndOpensTheirPages() {
        val destinations = mutableListOf<SettingsSubPage>()
        var drawerOpened = false
        showMenu(
            onOpenDrawer = { drawerOpened = true },
            onNavigate = { destinations += it },
        )

        val playback = "播放设置" to SettingsSubPage.Playback
        val groups = listOf(
            "界面与歌词" to listOf(
                "基本设置" to SettingsSubPage.Basic,
                "桌面歌词" to SettingsSubPage.DesktopLyrics,
            ),
            "音乐管理" to listOf(
                "自定义源" to SettingsSubPage.CustomSource,
                "本地歌曲" to SettingsSubPage.LocalMusic,
                "下载设置" to SettingsSubPage.Download,
            ),
            "应用与数据" to listOf(
                "同步与备份" to SettingsSubPage.Sync,
                "其他设置" to SettingsSubPage.Others,
                "关于乐屿" to SettingsSubPage.About,
            ),
        )
        val orderedNodes = listOf(entry(playback.first)) + groups.flatMap { (heading, entries) ->
            listOf(compose.onNodeWithText(heading).assertIsDisplayed()) + entries.map { entry(it.first) }
        }
        val player = compose.onNodeWithTag(playerBar)
        val bounds = compose.boundsInSameFrame(*(orderedNodes + player).toTypedArray())
        assertTrue("各组标题和入口应纵向顺排，最后一项位于播放条上方", bounds.zipWithNext().all { (upper, lower) ->
            upper.bottom <= lower.top + 1f
        })

        val entries = listOf(playback) + groups.flatMap { it.second }
        entries.forEach { (label, _) -> entry(label).performClick() }
        compose.onNodeWithContentDescription("打开侧栏").assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(entries.map { it.second }, destinations)
            assertTrue(drawerOpened)
        }
    }

    @Test
    fun cancellingMenuPressDoesNotNavigateOrMoveTheNextTap() {
        val destinations = mutableListOf<SettingsSubPage>()
        showMenu(onNavigate = { destinations += it })
        for (label in listOf("播放设置", "基本设置")) {
            val row = entry(label)
            val initial = compose.awaitStable(row)
            row.performTouchInput { down(center) }
            try {
                assertEquals(initial, compose.awaitStable(row))
            } finally {
                row.performTouchInput { cancel() }
            }
            assertEquals(initial, compose.awaitStable(row))
            compose.runOnIdle { assertTrue(destinations.isEmpty()) }
        }
        entry("基本设置").performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(SettingsSubPage.Basic), destinations) }
    }

    @Test
    fun shortPortraitLargeTextScrollsToAboutAndBackToPlayback() {
        val destinations = mutableListOf<SettingsSubPage>()
        var returnedToLibrary = false
        showMenu(
            size = DpSize(320.dp, 430.dp),
            fontScale = 1.8f,
            onBackToLibrary = { returnedToLibrary = true },
            onNavigate = { destinations += it },
        )

        val heading = compose.onNodeWithText("设置")
        val initialTitle = compose.awaitStable(heading)
        val player = compose.onNodeWithTag(playerBar)
        val scrollable = hasScrollAction()
        compose.onAllNodes(scrollable).assertCountEquals(1)

        for (label in listOf("关于乐屿", "播放设置")) {
            compose.onNode(scrollable).performScrollToNode(hasText(label) and hasClickAction())
            val row = entry(label)
            val (title, control, bar) = compose.boundsInSameFrame(heading, row, player)
            assertEquals(initialTitle, title)
            assertTrue("$label 应能滚到标题栏与播放条之间", control.top >= title.bottom && control.bottom <= bar.top)
            assertTrue("$label 触控高度至少为 48dp", row.getUnclippedBoundsInRoot().let { it.bottom - it.top >= 48.dp })
            row.performTouchInput { click() }
        }
        compose.onNodeWithContentDescription("返回我的").assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(listOf(SettingsSubPage.About, SettingsSubPage.Playback), destinations)
            assertTrue(returnedToLibrary)
        }
    }

    private fun entry(label: String): SemanticsNodeInteraction =
        compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    private fun showMenu(
        size: DpSize = DpSize(406.dp, 880.dp),
        fontScale: Float = 1f,
        onOpenDrawer: (() -> Unit)? = null,
        onBackToLibrary: (() -> Unit)? = null,
        onNavigate: (SettingsSubPage) -> Unit,
    ) {
        compose.setContent {
            SettingsTestViewport(size, fontScale) {
                CompositionLocalProvider(LocalChromeSystemTopInset provides 24.dp) {
                    ChromeScaffold(
                        expectedTopBarHeight = 0.dp,
                        bottomBar = { Box(Modifier.fillMaxWidth().height(82.dp).testTag(playerBar)) },
                    ) {
                        SettingsMainMenu(
                            onBackToLibrary = onBackToLibrary,
                            onOpenDrawer = onOpenDrawer,
                            onNavigate = onNavigate,
                        )
                    }
                }
            }
        }
    }
}
