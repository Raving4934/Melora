package com.leyu.melora.ui.player

import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.runtime.rememberUpdatedState
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.local.LocalSearchInput
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchInputSection
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerInputFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val query = TextFieldState()
    private var keyboard: SoftwareKeyboardController? = null
    private val track = UiTrack("focus-test", "焦点测试歌曲", "测试歌手", "测试专辑")

    private val search get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))

    private fun show(globalSearch: Boolean = false, draft: String = "爱") {
        // 与 MainActivity 使用相同的窗口布局，状态栏显隐不应改变测试宿主的内容高度。
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        compose.setContent {
            CompositionLocalProvider(LocalSongListState provides shared) {
                keyboard = LocalSoftwareKeyboardController.current
                MeloraTheme {
                    Box(Modifier.fillMaxSize()) {
                        val player = rememberPlayerSheetBackState()
                        CompositionLocalProvider(LocalPageActive provides !player.ownsBack) {
                            Box(Modifier.padding(top = 80.dp, start = 24.dp)) {
                                if (globalSearch) {
                                    SearchInputSection(
                                        SearchCategory.Song, query, PlatformSource.All, false, emptyList(),
                                        onSubmit = {}, onClear = {}, onPlatformMenuExpandedChange = {}, onPlatformChange = {},
                                    )
                                } else {
                                    LocalSearchInput(query, "搜索本地歌曲")
                                }
                            }
                        }
                        ContinuousPlayerSheet(
                            rememberUpdatedState(PlayerUiState(ready = true, current = track, queue = listOf(track), currentIndex = 0)),
                            backState = player,
                        )
                    }
                }
            }
        }
        search.performClick()
        if (draft.isNotEmpty()) search.performTextInput(draft)
        search.assertIsFocused()
    }

    private fun resumeActivity() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun assertKeepAwake(expected: Boolean) {
        compose.runOnUiThread {
            assertEquals(expected, compose.activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
        }
    }

    @Test fun onlyForegroundFullPlayerKeepsScreenOnEvenWithoutDimming() {
        val awake = MeloraSettings.keepScreenAwake.value
        val protect = MeloraSettings.screenProtection.value
        try {
            MeloraSettings.keepScreenAwake.value = false
            MeloraSettings.screenProtection.value = false
            show()
            compose.runOnIdle {
                keyboard?.hide()
                MeloraSettings.keepScreenAwake.value = true
            }
            compose.awaitStable("player-mini-track")
            assertKeepAwake(false)
            compose.onNodeWithContentDescription("播放队列").performClick()
            compose.awaitStable(compose.onNodeWithText("收起播放队列"))
            assertKeepAwake(false)
            Espresso.pressBack()
            compose.awaitStable("player-mini-track")
            compose.onNodeWithTag("player-mini-track").performClick()
            compose.awaitStable("player-artwork")
            assertKeepAwake(true)
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            assertKeepAwake(false)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.awaitStable("player-artwork")
            assertKeepAwake(true)
            compose.runOnIdle { MeloraSettings.keepScreenAwake.value = false }
            compose.waitForIdle()
            assertKeepAwake(false)
        } finally {
            MeloraSettings.keepScreenAwake.value = awake
            MeloraSettings.screenProtection.value = protect
        }
    }

    @Test fun expandingPlayerEndsHiddenSearchInputAndResumeDoesNotReopenKeyboard() {
        show()
        verifyPlayerTakesInput("爱")
    }

    @Test fun draggingPlayerOverFocusedEmptyLocalSearchDoesNotReopenKeyboard() {
        show(draft = "")
        verifyPlayerTakesInput("", drag = true)
    }

    @Test fun expandingPlayerEndsGlobalSearchInputWithoutLosingDraft() {
        show(globalSearch = true)
        verifyPlayerTakesInput("爱")
    }

    private fun awaitKeyboardHidden() {
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == false
        }
    }

    private fun verifyPlayerTakesInput(draft: String, drag: Boolean = false) {
        // Android 8.1 收起键盘后编辑框仍有焦点，播放器展开时系统可能再次选中它。
        compose.runOnIdle { keyboard?.hide() }
        awaitKeyboardHidden()
        search.assertIsFocused()
        val mini = compose.onNodeWithTag("player-mini-track")
        compose.awaitStable(mini)
        if (drag) {
            val start = mini.fetchSemanticsNode().boundsInRoot.center
            compose.onRoot().performTouchInput { swipe(start, start.copy(y = height * 0.2f), 450) }
        } else {
            mini.performTouchInput { click() }
        }
        compose.awaitStable("player-artwork")
        search.assertIsNotEnabled()
        awaitKeyboardHidden()
        resumeActivity()
        search.assertIsNotEnabled()
        awaitKeyboardHidden()
        Espresso.pressBack()
        compose.awaitStable(mini)
        search.assertIsEnabled().assertIsNotFocused()
        compose.runOnIdle { assertEquals(draft, query.text.toString()) }
        awaitKeyboardHidden()
        search.performClick().performTextInput("你")
        search.assertIsFocused().assertTextEquals(draft + "你")
    }

    @Test fun returningFromBackgroundOrCollapsingEndsIdleProtection() {
        val awake = MeloraSettings.keepScreenAwake.value
        val protect = MeloraSettings.screenProtection.value
        val hidden = MeloraSettings.hideStatusBar.value
        val window = compose.activity.window
        val brightness = window.attributes.screenBrightness
        fun awaitStatusBar(visible: Boolean) {
            val statusBars = WindowInsetsCompat.Type.statusBars()
            compose.waitUntil(5_000) {
                compose.runOnUiThread {
                    val insets = ViewCompat.getRootWindowInsets(window.decorView)
                    insets != null && insets.isVisible(statusBars) == visible &&
                        (insets.getInsets(statusBars).top > 0) == visible
                }
            }
            assertEquals(brightness, window.attributes.screenBrightness)
        }
        try {
            MeloraSettings.keepScreenAwake.value = true
            MeloraSettings.screenProtection.value = true
            MeloraSettings.hideStatusBar.value = false
            show()
            compose.runOnIdle { keyboard?.hide() }
            compose.onNodeWithTag("player-mini-track").performClick()
            val artwork = compose.awaitStable("player-artwork")
            compose.mainClock.advanceTimeBy(610_000)
            awaitStatusBar(false)
            assertKeepAwake(true)
            assertEquals(artwork.left + 2f, compose.awaitStable("player-artwork").left, 0.01f)
            resumeActivity()
            awaitStatusBar(true)
            assertEquals(artwork, compose.awaitStable("player-artwork"))
            compose.mainClock.advanceTimeBy(610_000)
            awaitStatusBar(false)
            Espresso.pressBack()
            compose.awaitStable("player-mini-track")
            awaitStatusBar(true)
            assertKeepAwake(false)
            compose.mainClock.advanceTimeBy(190_000)
            awaitStatusBar(true)
        } finally {
            MeloraSettings.keepScreenAwake.value = awake
            MeloraSettings.screenProtection.value = protect
            MeloraSettings.hideStatusBar.value = hidden
        }
    }

    @Test fun returningToAnActiveEditorKeepsItsFocusAndDraft() {
        show()
        resumeActivity()
        search.assertIsFocused().assertTextEquals("爱")
        search.performTextInput("你")
        search.assertTextEquals("爱你")
    }
}
