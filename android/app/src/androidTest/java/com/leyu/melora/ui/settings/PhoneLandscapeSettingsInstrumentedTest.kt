package com.leyu.melora.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerCoverStyle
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
class PhoneLandscapeSettingsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val viewport = mutableStateOf(DpSize(850.dp, 394.dp))
    private val playerBar = "settings-test-player-bar"
    private val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test
    fun landscapeMenuShowsAllNineEntriesAbovePlayerAndReflowsWhenNarrowed() {
        showSettings()
        val titles = listOf("基本设置", "自定义源", "播放设置", "下载设置", "桌面歌词", "本地歌曲", "同步与备份", "其他设置", "关于乐屿")
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val entries = titles.map { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction().assert(button) }
        val bounds = compose.boundsInSameFrame(*entries.toTypedArray())
        val player = compose.onNodeWithTag(playerBar).fetchSemanticsNode().boundsInRoot
        for (row in bounds.chunked(3)) {
            assertEquals(row.first().top, row.last().top, 1f)
            assertTrue(row[0].right <= row[1].left && row[1].right <= row[2].left)
            assertTrue(row.last().bottom < player.top)
        }
        assertEquals(3, bounds.map { it.top }.distinct().size)

        compose.runOnIdle { viewport.value = DpSize(650.dp, 300.dp) }
        val (basic, source, playback) = compose.boundsInSameFrame(*entries.take(3).toTypedArray())
        assertEquals(basic.top, source.top, 1f)
        assertTrue(basic.right <= source.left)
        assertEquals(basic.left, playback.left, 1f)
        assertTrue(basic.bottom <= playback.top)
        entries.last().performScrollTo().assertIsDisplayed()
    }

    @Test
    fun landscapeFormsUseOneScrollAndPreserveCoverChoiceAndLocalActions() {
        val coverStyle = MeloraSettings.playerCoverStyle.value
        try {
            showSettings()
            compose.onNodeWithText("基本设置").performClick()
            val playerSection = compose.onNodeWithText("播放界面")
            compose.awaitStable(playerSection)
            val (left, right) = compose.boundsInSameFrame(compose.onNodeWithText("用户界面"), playerSection)
            assertEquals(left.top, right.top, 1f)
            assertTrue(left.right <= right.left)
            compose.onAllNodes(hasScrollAction()).assertCountEquals(1)

            val vinyl = compose.onNode(radioRole and hasText("黑胶唱片"))
            val (coverLabel, vinylChoice) = compose.boundsInSameFrame(compose.onNodeWithText("封面样式"), vinyl)
            assertEquals(coverLabel.center.y, vinylChoice.center.y, 1f)
            vinyl.assertIsDisplayed().performClick().assertIsSelected()
            assertEquals(PlayerCoverStyle.Vinyl, MeloraSettings.playerCoverStyle.value)
            compose.onNodeWithContentDescription("迷你歌词").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()

            compose.awaitStable(compose.onNodeWithText("本地歌曲"))
            compose.onNodeWithText("本地歌曲").performClick()
            val filters = compose.onNodeWithText("扫描过滤规则")
            compose.awaitStable(filters)
            val (media, rules) = compose.boundsInSameFrame(compose.onNodeWithText("本地媒体库"), filters)
            assertEquals(media.top, rules.top, 1f)
            assertTrue(media.right <= rules.left)
            compose.onNodeWithText("本地音乐索引").assertIsDisplayed()
            compose.onNodeWithText("添加").assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithContentDescription("优先获取逐字歌词").performScrollTo().assertIsDisplayed()
            compose.onAllNodes(hasScrollAction()).assertCountEquals(1)
        } finally {
            MeloraSettings.updatePlayerCoverStyle(coverStyle)
        }
    }

    @Test
    fun largeFontFallsBackToTwoMenuColumnsAndOneFormColumn() {
        showSettings(fontScale = 1.6f)
        val general = compose.onNodeWithText("基本设置")
        val (basic, source, playback) = compose.boundsInSameFrame(
            general,
            compose.onNodeWithText("自定义源"),
            compose.onNodeWithText("播放设置"),
        )
        assertEquals(basic.top, source.top, 1f)
        assertTrue(basic.right <= source.left)
        assertEquals(basic.left, playback.left, 1f)
        assertTrue(basic.bottom <= playback.top)

        general.performClick()
        val interfaceSection = compose.onNodeWithText("用户界面")
        val interfaceLeft = compose.awaitStable(interfaceSection).left
        val scroll = compose.onNode(hasScrollAction())
        scroll.performScrollToNode(hasText("播放界面"))
        val playerSection = compose.onNodeWithText("播放界面").assertIsDisplayed()
        assertEquals(interfaceLeft, playerSection.fetchSemanticsNode().boundsInRoot.left, 1f)
    }

    private fun showSettings(fontScale: Float = 1f) {
        compose.setContent {
            SettingsTestViewport(viewport.value, fontScale) {
                CompositionLocalProvider(LocalChromeSystemTopInset provides 24.dp) {
                    ChromeScaffold(
                        expectedTopBarHeight = 0.dp,
                        bottomBar = { Box(Modifier.fillMaxWidth().height(82.dp).testTag(playerBar)) },
                    ) {
                        SettingsMasterScreen(onOpenDrawer = {})
                    }
                }
            }
        }
    }
}
