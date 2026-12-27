package com.leyu.melora.ui.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.*
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalTagFiller
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 只在独立测试包单独运行。注入同曲新歌词尚未发布的时间窗，真实调用来源选择、确认和待写队列。
 * 播放流在选择期间由测试控制，不启动播放器、扫描媒体或触及曲库。只检查临时文件对应的待写内容。
 */
@RunWith(AndroidJUnit4::class)
class LyricsSourcePublicationTest {
    @get:Rule val compose = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T

    @Test fun delayedLyricPublicationMustNotQueuePreviousTextAfterSourceSwitch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val playback = field<MutableStateFlow<PlayerUiState>>(PlaybackController, "_state")
        val lyric = field<MutableStateFlow<PlayerLyric?>>(PlaybackController, "_lyric")
        val publications = field<MutableStateFlow<LyricPublication?>>(PlaybackController, "_lyricPublication")
        val previousPublication = publications.value
        val before = playback.value
        val previousLyric = lyric.value
        val pending = field<MutableMap<String, Any>>(LocalTagFiller, "pendingWrites")
        val manual = field<MutableMap<String, Any>>(LocalTagFiller, "manualWrites")
        val file = File.createTempFile("lyric-probe-", ".mp3", context.cacheDir)
        val id = file.nameWithoutExtension
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", "合成样本"))
        val track = UiTrack.fromOnline(song)
        val key = SourceResolver.LYRIC_LOOKUP_PREFIX + track.audioUid
        val local = LocalSong(id, file.toURI().toString(), track.title, "样本", "样本", 60000L, 0L,
            "audio/mpeg", 44100, 128000, 0L, 0L, folder = file.parent.orEmpty())
        val attached = LocalPlaybackFile(local.uri, local)
        val currentFile = mutableStateOf(LocalPlaybackFile(local.uri, null))
        val visible = mutableStateOf(true)
        val old = PlayerLyric(track.audioUid, track.title, track.artist, listOf(LyricLine(1000, "旧样本甲")), "外挂歌词")
        try {
            // 与 ImmersivePlayerInstrumentedTest.matchedWordsStaySelected... 一致，只取预置的内存候选。
            OnlineCache.put(key, OnlineLyric("[00:01]乙\n[00:02]丙", lxlyric = "[00:01]<0,500>乙",
                source = song.source, song = song))
            lyric.value = old
            compose.setContent {
                if (visible.value) PlayerAppearanceProvider(dark = true) {
                    LyricsSourceSheet(track, currentFile.value) { visible.value = false }
                }
            }
            val matched = compose.onNodeWithTag("lyrics-source-matched")
            compose.waitUntil("命中合成逐字候选", 5000) { runCatching { matched.assertIsEnabled() }.isSuccess }
            // 相同 URI 补入合成文件条目。候选已缓存，不查本地曲库。
            compose.runOnIdle { currentFile.value = attached }
            compose.onNodeWithTag("lyrics-source-auto").assertIsSelected()
            matched.performScrollTo().performClick()
            compose.waitUntil("切换来源落盘", 5000) {
                runCatching { matched.assertIsEnabled().assertIsSelected() }.isSuccess
            }
            val choice = LyricRepository.sourceChoice(context, track.audioUid)
            val fresh = checkNotNull(choice.lyric)
            assertTrue(fresh.lines.any { it.text == "乙" })
            // 手动注入发布顺序，只提前发布曲目，暂留旧正文。
            compose.runOnIdle {
                playback.value = PlayerUiState(current = track, currentIndex = 0, queue = listOf(track),
                    ready = true, localPlaybackFile = attached)
                lyric.value = old
                publications.value = LyricPublication(track.audioUid, attached, LyricChoice(), old)
            }
            val button = compose.onNodeWithTag("lyrics-source-write")
            button.performScrollTo().assertIsNotEnabled()
            compose.runOnIdle {
                lyric.value = fresh
                publications.value = LyricPublication(track.audioUid, attached.copy(uri = "file:///other.mp3"), choice, fresh)
            }
            button.assertIsNotEnabled()
            compose.runOnIdle { publications.value = LyricPublication(track.audioUid, attached, choice, fresh) }
            compose.waitUntil("新正文生效后允许写入", 5000) { runCatching { button.assertIsEnabled() }.isSuccess }
            button.performClick()
            compose.onNodeWithTag("lyrics-source-confirm-write").assertExists()
            // 相同文件、来源、内容重新发布，也不能复用旧确认。
            compose.runOnIdle { publications.value = LyricPublication(track.audioUid, attached, choice, fresh) }
            compose.waitUntil("上一次确认已失效", 5000) {
                compose.onAllNodesWithTag("lyrics-source-confirm-write").fetchSemanticsNodes().isEmpty()
            }
            assertTrue(id !in pending)
            button.performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithTag("lyrics-source-confirm-write").performScrollTo().performClick()
            compose.waitUntil("假文件的待写入请求", 5000) { id in pending }
            val payload = field<EmbeddedLyrics>(checkNotNull(pending[id]), "lyric")
            val expected = checkNotNull(EmbeddedLyrics.fromLines(fresh.lines))
            assertEquals("已切换为匹配逐字，不能把旧正文排入文件写入队列", expected.plain, payload.plain)
        } finally {
            compose.runOnIdle { visible.value = false }
            pending.remove(id)
            manual.remove(id)
            playback.value = before
            lyric.value = previousLyric
            publications.value = previousPublication
            runBlocking { LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Auto) }
            OnlineCache.clear(key)
            file.delete()
        }
    }
}
