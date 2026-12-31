package com.leyu.melora.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.ui.theme.LocalComponentBlurMode
import com.leyu.melora.ui.theme.MeloraAppearance
import dev.chrisbanes.haze.rememberHazeState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChromeHeaderInputTest {
    @get:Rule val compose = createComposeRule()
    private val original = MeloraAppearance.mode

    @After fun restoreAppearance() {
        compose.runOnIdle { MeloraAppearance.mode = original }
    }

    @Test fun fixedLocalActionsBlockTouchesOnScrolledSongs() = checkHeader(pinned = false, blur = false)
    @Test fun pinnedDetailActionsBlockTouchesOnScrolledSongs() = checkHeader(pinned = true, blur = true)
    @Test fun inkDetailActionsBlockTouchesWithoutBlur() = checkHeader(pinned = true, blur = false, ink = true)

    private fun checkHeader(pinned: Boolean, blur: Boolean, ink: Boolean = false) {
        var rowTaps = 0
        var rowHolds = 0
        var actions = 0
        var returnToTop = 0
        val mode = if (blur) ComponentBlurMode.Header else ComponentBlurMode.Off
        compose.runOnIdle { MeloraAppearance.mode = original.copy(dark = blur, eInk = ink) }

        @Composable fun Controls() {
            Row(Modifier.fillMaxWidth().height(48.dp).testTag("actions")) {
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(48.dp).testTag("action").clickable { actions++ })
            }
        }

        compose.setContent {
            CompositionLocalProvider(LocalComponentBlurMode provides mode) {
                val source = rememberHazeState()
                ChromeScaffold(
                    expectedTopBarHeight = if (pinned) 56.dp else 104.dp,
                    hasSecondaryRow = !pinned,
                    topBar = {
                        Box(Modifier.fillMaxWidth().height(56.dp).testTag("header")) {
                            Box(Modifier.size(56.dp).testTag("title").titleScrollToTop { returnToTop++ })
                        }
                        if (!pinned) Controls()
                    },
                ) {
                    LazyColumn(
                        state = rememberLazyListState(initialFirstVisibleItemIndex = 8),
                        modifier = Modifier.fillMaxSize().testTag("songs"),
                        contentPadding = chromeContentPadding(),
                    ) {
                        items(48) {
                            Box(Modifier.fillMaxWidth().height(64.dp).combinedClickable(
                                onClick = { rowTaps++ }, onLongClick = { rowHolds++ },
                            ))
                        }
                    }
                    if (pinned) {
                        val inset = LocalChromeTopInset.current
                        ChromeFloatingBar(source, inset, 48.dp, pinned = true,
                            modifier = Modifier.fillMaxWidth().padding(top = inset)) { Controls() }
                    }
                }
            }
        }

        // 走真实坐标命中，不能用 performClick 直接调用语义回调。
        val controls = compose.onNodeWithTag("actions")
        controls.performTouchInput { click() }
        controls.performTouchInput { longClick() }
        compose.onNodeWithTag("header").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals("遮挡行不应开始播放", 0, rowTaps)
            assertEquals("遮挡行不应触发长按", 0, rowHolds)
        }
        compose.onNodeWithTag("action").performTouchInput { click() }
        compose.onNodeWithTag("title").performTouchInput { doubleClick() }
        val songs = compose.onNodeWithTag("songs")
        val boundary = controls.fetchSemanticsNode().boundsInRoot.bottom - songs.fetchSemanticsNode().boundsInRoot.top
        songs.performTouchInput { click(Offset(center.x, boundary + 2f)) }
        compose.runOnIdle {
            assertEquals(1, actions)
            assertEquals(1, returnToTop)
            assertEquals("栏下的可见行仍可播放", 1, rowTaps)
        }
    }
}
