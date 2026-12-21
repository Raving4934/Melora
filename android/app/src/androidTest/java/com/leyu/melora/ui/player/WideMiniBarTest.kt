package com.leyu.melora.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayMode
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class WideMiniBarTest {
    @get:Rule val compose = createComposeRule()

    private enum class Viewport(val width: Int, val height: Int) {
        Compact(720, 540),
        Expanded(1120, 700),
    }

    @Test
    fun sixControlsStayAlignedThroughPlaybackAndFavoriteChanges() {
        val track = UiTrack.fromOnline(OnlineSong(JSONObject()
            .put("source", "kw")
            .put("songmid", "wide-mini-bar-fixture")
            .put("name", "远山来信")
            .put("singer", "晚风乐队")
            .put("albumName", "沿海公路")
            .put("interval", "04:13")))
        val initial = PlayerUiState(
            ready = true,
            current = track,
            currentIndex = 0,
            queue = listOf(track),
            positionMs = 57_000L,
            durationMs = 253_000L,
        )
        val playback = mutableStateOf(initial)
        val viewport = mutableStateOf(Viewport.Compact)
        val originalFavorites = UserLibrary.favoriteUids.value
        val originalTheme = MeloraSettings.themeMode.value
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        var previousClicks = 0
        var nextClicks = 0

        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            UserLibrary.favoriteUids.value = originalFavorites - track.uid
            compose.setContent {
                BoxWithConstraints(
                    Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                ) {
                    val size = viewport.value
                    // 模拟器空间足够时沿用原始密度，窄设备也能跑同一套逻辑尺寸。
                    val density = minOf(
                        LocalDensity.current.density,
                        constraints.maxWidth.toFloat() / size.width,
                        constraints.maxHeight.toFloat() / size.height,
                    )
                    CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
                        MeloraTheme {
                            SongListStateProvider {
                                Box(Modifier.size(size.width.dp, size.height.dp)) {
                                    ContinuousPlayerSheet(
                                        playback = playback,
                                        onPrevious = { previousClicks++ },
                                        onNext = { nextClicks++ },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { MeloraAppearance.mode.themeMode == ThemeMode.Light && !MeloraAppearance.isEInk }

            for (size in Viewport.entries) {
                compose.runOnIdle {
                    viewport.value = size
                    playback.value = initial
                    UserLibrary.favoriteUids.value = originalFavorites - track.uid
                }
                compose.awaitStable(MiniBar)
                val paused = controlBounds("播放", "收藏")
                saveScreenshot("${size.name.lowercase()}-light")

                // 使用固定进度的播放状态和内存收藏集合，保持夹具不依赖播放器服务及用户库磁盘。
                compose.runOnIdle {
                    playback.value = initial.copy(playing = true)
                }
                assertEquals("${size.width}dp 播放后按钮位置不变", paused, controlBounds("暂停", "收藏"))

                compose.runOnIdle {
                    playback.value = playback.value.copy(mode = PlayMode.Shuffle)
                    UserLibrary.favoriteUids.value = originalFavorites + track.uid
                }
                assertEquals("${size.width}dp 收藏与播放模式切换不移位", paused, controlBounds("暂停", "取消收藏"))
                saveScreenshot("${size.name.lowercase()}-playing")

                control("上一首").performClick()
                control("下一首").performClick()
            }
            assertEquals(Viewport.entries.size, previousClicks)
            assertEquals(Viewport.entries.size, nextClicks)

            val playing = controlBounds("暂停", "取消收藏")
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            assertEquals("深色主题切换不改变控件布局", playing, controlBounds("暂停", "取消收藏"))
            saveScreenshot("expanded-dark")

            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            assertEquals("墨水屏模式保持控件布局", playing, controlBounds("暂停", "取消收藏"))
            saveScreenshot("expanded-ink")
        } finally {
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.eInkMode.value = originalInk
            UserLibrary.favoriteUids.value = originalFavorites
            compose.waitForIdle()
            MeloraAppearance.mode = originalAppearance
        }
    }

    private fun control(label: String) =
        compose.onNode(hasContentDescription(label) and hasAnyAncestor(hasTestTag(MiniBar)))

    private fun controlBounds(play: String, favorite: String): List<Rect> {
        val controls = listOf("上一首", play, "下一首", favorite, "循环模式", "播放队列").map { label ->
            control(label).assertIsDisplayed().assertHasClickAction().assertIsEnabled()
        }
        val frame = compose.boundsInSameFrame(compose.onNodeWithTag(MiniBar), *controls.toTypedArray())
        val barBounds = frame.first()
        val bounds = frame.drop(1)
        val (previous, toggle, next, heart, mode) = bounds
        val queue = bounds.last()

        assertTrue("宽屏播放条的按钮按顺序排列且互不重叠", bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        assertEquals("播放按钮居中", barBounds.center.x, toggle.center.x, 1f)
        assertEquals("上一首和下一首关于播放按钮对称", toggle.center.x, (previous.center.x + next.center.x) / 2, 1f)
        assertEquals("上一首与播放图标对齐", toggle.center.y, previous.center.y, 1f)
        assertEquals("下一首与播放图标对齐", toggle.center.y, next.center.y, 1f)
        assertEquals("右侧循环按钮与两旁间距一致", mode.center.x, (heart.center.x + queue.center.x) / 2, 1f)
        assertEquals("收藏与循环图标对齐", mode.center.y, heart.center.y, 1f)
        assertEquals("队列与循环图标对齐", mode.center.y, queue.center.y, 1f)
        return bounds
    }

    private fun saveScreenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("wideMiniBarScreenshots") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = compose.onNodeWithTag(MiniBar, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val file = File(context.cacheDir, "wide-mini-bar-$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val MiniBar = "player-mini-bar"
    }
}
