package com.leyu.melora.ui.leaderboard

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GenreBoardLoadingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun delayedPosterKeepsTheTitleBackgroundAndPlayTargetInPlace() {
        DelayedPoster().use { poster ->
            val previousTheme = MeloraSettings.themeMode.value
            val previousInk = MeloraSettings.eInkMode.value
            val previousPlatform = MeloraSettings.leaderboardPlatform.value
            val previousBoards = OnlineCache.peek<List<BoardItem>>("boards.kw")
            val fixturePrefix = "genre-loading-${System.nanoTime()}"
            val featured = (1..3).map { BoardItem("$fixturePrefix-$it", "主榜 $it", "$fixturePrefix-$it") }
            val genre = BoardItem("$fixturePrefix-genre", "夜间轻音乐榜", "$fixturePrefix-genre", poster.url)
            val preview = OnlineSong(
                JSONObject().put("source", "kw").put("songmid", fixturePrefix)
                    .put("name", "试听").put("img", "file:///$fixturePrefix-unused.png"),
            )
            val visible = mutableStateOf(true)
            try {
                featured.forEach {
                    OnlineCache.put("boardSongsPage.kw.${it.bangid}", SongPage(listOf(preview), total = 1, page = 1, allPage = 1))
                }
                OnlineCache.put("boards.kw", featured + genre)
                MeloraSettings.leaderboardPlatform.value = "kw"
                compose.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                        MeloraTheme {
                            Box(Modifier.requiredSize(392.dp, 940.dp)) {
                                if (visible.value) SongListStateProvider { LeaderboardScreen() }
                            }
                        }
                    }
                }

                assertTrue("应开始请求垂类榜单封面", poster.requested.await(5, TimeUnit.SECONDS))
                val boardLabel = hasText(genre.name) and hasClickAction()
                val card = compose.onNode(boardLabel)
                val title = compose.onNodeWithText(genre.name, useUnmergedTree = true)
                val play = compose.onNode(hasAnyAncestor(boardLabel) and hasClickAction() and hasContentDescription("播放"))
                val before = compose.awaitStable(card)
                val buttonBefore = compose.awaitStable(play)
                val titleBefore = compose.awaitStable(title)
                assertEquals(before.width, before.height, 1f)
                for ((theme, ink) in listOf(ThemeMode.Dark to false, ThemeMode.Light to true, ThemeMode.Light to false)) {
                    compose.runOnIdle {
                        MeloraSettings.themeMode.value = theme
                        MeloraSettings.eInkMode.value = ink
                    }
                    compose.waitUntil(3_000) {
                        MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                    }
                    card.assertIsEnabled()
                    title.assertIsDisplayed()
                    play.assertIsDisplayed().assertIsEnabled()
                    val pixels = card.captureToImage().toPixelMap()
                    val center = pixels[pixels.width / 2, pixels.height / 3]
                    assertNotEquals("慢网时不能露出画布", MeloraAppearance.canvas.toArgb(), center.toArgb())
                    assertTrue("慢网时应有渐变衬底", center.red < 0.9f)
                    if (ink) assertEquals(center.blue, center.red, 0.02f)
                }

                poster.release()
                compose.waitUntil(5_000) {
                    val pixels = card.captureToImage().toPixelMap()
                    val center = pixels[pixels.width / 2, pixels.height / 3]
                    center.red > 0.9f && center.green < 0.1f
                }
                card.assertIsEnabled()
                play.assertIsDisplayed().assertIsEnabled()
                assertEquals(buttonBefore, compose.awaitStable(play))
                assertEquals(titleBefore, compose.awaitStable(title))
                val after = compose.awaitStable(card)
                assertEquals("封面到达后卡片的位置和尺寸保持一致", before, after)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                OnlineCache.clear("boardSongsPage.kw.$fixturePrefix")
                if (previousBoards == null) OnlineCache.clear("boards.kw")
                else OnlineCache.put("boards.kw", previousBoards)
                MeloraSettings.leaderboardPlatform.value = previousPlatform
                MeloraSettings.themeMode.value = previousTheme
                MeloraSettings.eInkMode.value = previousInk
            }
        }
    }

    private class DelayedPoster : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val responseGate = CountDownLatch(1)
        val requested = CountDownLatch(1)
        val url = "http://127.0.0.1:${server.localPort}/${System.nanoTime()}.png"
        private val png = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.RED)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        private val worker = thread(name = "genre-loading-cover", isDaemon = true) {
            // 墨水屏切换会改变淡入配置，图片请求可能被取消并重新连接。
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (!reader.readLine().isNullOrEmpty()) { }
                        requested.countDown()
                        responseGate.await()
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
                                "Content-Length: ${png.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(png)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // 旧连接关闭后继续响应仍在等待的请求。
                }
            }
        }

        fun release() = responseGate.countDown()

        override fun close() {
            release()
            server.close()
            worker.join(1_000)
        }
    }
}
