package com.leyu.melora.ui.my

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.asAndroidBitmap
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.BackupStateLock
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.ui.common.rememberBookResumePoint
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val DELETE_AUDIO_DESCRIPTION = "从设备中删除该音频文件，无法恢复"

@RunWith(AndroidJUnit4::class)
class BookProgramUiTest {
    @get:Rule val compose = createComposeRule()
    private val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "book-ui-128")
        .put("albumId", "book-ui-fixture").put("albumName", "续听测试专辑").put("name", "第128集")
        .put("singer", "测试主播").put("isBookChapter", true).put("img", "file:///book-ui-fixture.jpg"))

    private fun showMusicMenu(heightDp: Float? = null, fontScale: Float = 1f, onDelete: () -> Unit = {}) {
        compose.setContent {
            val heightPx = LocalWindowInfo.current.containerSize.height
            val density = heightDp?.let { (heightPx / it).coerceAtLeast(0.1f) } ?: LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MeloraTheme {
                    SongListStateProvider {
                        SongMoreSheet(
                            OnlineSong(JSONObject().put("source", "kw").put("songmid", "music-menu-fixture")
                                .put("name", "普通音乐").put("img", "file:///music-menu-fixture.jpg")),
                            onRemoveFromPlaylist = {}, onDeleteLocal = onDelete, onDismiss = {},
                        )
                    }
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("普通音乐"))
    }

    @Test fun musicMenuFitsSingleLineActionsAlignedWithTheSongTitle() {
        showMusicMenu(heightDp = 780f)
        // 可容纳全部内容时，初次显示应直接露出底部操作。
        compose.onNodeWithText("永久删除").assertIsDisplayed().assertHasClickAction()
        val titles = listOf("收藏到我的列表", "下一首播放", "添加到歌单", "下载音频").map { title ->
            compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction().assertTextEquals(title)
            compose.onNodeWithText(title, useUnmergedTree = true).also { node ->
                val layout = node.textLayout()
                assertEquals(title, 1, layout.lineCount)
                assertFalse(title, layout.didOverflowHeight)
                assertFalse(title, layout.isLineEllipsized(0))
                assertEquals(title, title.length, layout.getLineEnd(0))
                assertTrue(title, layout.getLineRight(0) <= layout.size.width)
            }
        }
        val songTitle = compose.onNodeWithText("普通音乐", useUnmergedTree = true)
        val bounds = compose.boundsInSameFrame(songTitle, *titles.toTypedArray())
        for (title in bounds.drop(1)) {
            assertEquals("操作标题应与歌名左对齐", bounds.first().left, title.left, 1f)
        }
    }

    @Test fun musicMenuKeepsLastActionReachableInAShortWindowWithLargeText() {
        var deleted = 0
        showMusicMenu(fontScale = 1.8f, onDelete = { deleted++ })
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val lastAction = compose.onNodeWithText("永久删除")
            lastAction.assertIsNotDisplayed().performScrollTo()
            compose.awaitStable(lastAction)
            lastAction.assertIsDisplayed().assertTextEquals("永久删除", DELETE_AUDIO_DESCRIPTION)
            val description = compose.onNodeWithText(DELETE_AUDIO_DESCRIPTION, useUnmergedTree = true)
            val layout = description.assertIsDisplayed().textLayout()
            assertFalse("永久删除的说明在短窗大字号下也应完整显示", layout.hasVisualOverflow)
            lastAction.performClick()
        }
        compose.runOnIdle { assertEquals(1, deleted) }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single()
    }

    @Test fun chapterProgressDoesNotBlockCompositionWhileBackupOwnsTheStateLock() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        val enabled = MeloraSettings.rememberProgress.value
        val albumId = "book-ui-lock-${System.nanoTime()}"
        val song = OnlineSong(JSONObject(chapter.raw.toString()).put("albumId", albumId).put("songmid", albumId))
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, song, 62_000L, 360_000L, completed = false)
        val backup = thread {
            synchronized(BackupStateLock.monitor) {
                acquired.countDown()
                release.await(8, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(acquired.await(5, TimeUnit.SECONDS))
            compose.setContent { Text(rememberBookResumePoint(song, chapterOnly = true).positionMs.toString()) }
            compose.onNodeWithText("0").assertIsDisplayed()
            release.countDown()
            compose.awaitStable(compose.onNodeWithText("62000"))
        } finally {
            release.countDown()
            backup.join(5_000)
            MeloraSettings.rememberProgress.value = enabled
            val pointer = "book:2:kw:$albumId"
            prefs.edit().remove(song.uid).remove("duration:${song.uid}").remove(pointer).remove("updated:$pointer").commit()
        }
    }

    @Test fun recentChaptersKeepTheirOwnProgressAndActionsInBothTabs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
        val originalEnabled = MeloraSettings.rememberProgress.value
        val albumId = "book-program-ui-${System.nanoTime()}"
        val albumName = chapter.albumName
        fun episode(number: Int) = OnlineSong(JSONObject(chapter.raw.toString())
            .put("albumId", albumId).put("songmid", "$albumId-$number")
            .put("name", "$albumName 第${number}集"))
        val older = episode(128)
        val newer = episode(27)
        val resumed = mutableListOf<String>()
        val moreOpened = mutableListOf<String>()
        var albumsOpened = 0
        try {
            MeloraSettings.rememberProgress.value = true
            BookListeningProgress.persist(prefs, older, 62_000L, 360_000L, completed = false)
            BookListeningProgress.persist(prefs, newer, 193_000L, 360_000L, completed = false)
            assertEquals(newer.uid, BookListeningProgress.readAlbum(context, newer.source, albumId)?.song?.uid)

            compose.setContent {
                MeloraTheme {
                    SongListStateProvider {
                        RecentsPage(
                            listOf(newer, older), emptyList(), {}, { albumsOpened++ },
                            { resumed.add(it.uid) }, { moreOpened.add(it.uid) },
                        )
                    }
                }
            }

            val olderRow = compose.onNode(hasText("第128集") and hasText("已听 01:02", substring = true))
            val newerRow = compose.onNode(hasText("第27集") and hasText("已听 03:13", substring = true))
            val olderMore = compose.onNode(hasContentDescription("更多") and hasAnyAncestor(hasText("第128集")))
            for (tab in listOf("全部 2", "节目 2")) {
                compose.onNodeWithText(tab).assertIsDisplayed().performClick()
                compose.awaitStable(olderRow)
                newerRow.assertIsDisplayed()
                val (newerBounds, olderBounds) = compose.boundsInSameFrame(newerRow, olderRow)
                assertTrue("$tab 应按最近播放顺序列出章节", newerBounds.top < olderBounds.top)

                olderRow.performClick()
                olderMore.performClick()
            }
            compose.runOnIdle {
                assertEquals(listOf(older.uid, older.uid), resumed)
                assertEquals(listOf(older.uid, older.uid), moreOpened)
                assertEquals(0, albumsOpened)
            }
        } finally {
            MeloraSettings.rememberProgress.value = originalEnabled
            prefs.edit().apply { prefs.all.keys.filter { albumId in it }.forEach(::remove) }.commit()
        }
    }

    @Test fun programMenuKeepsBookActionsAndDispatchesResumeOnce() {
        val open = mutableStateOf(true)
        var resumed = 0
        compose.setContent {
            MeloraTheme {
                SongListStateProvider {
                    if (open.value) SongMoreSheet(chapter, onDismiss = { open.value = false },
                        onOpenBookAlbum = {}, onRemoveRecentProgram = {}, onResumeBook = { resumed++ })
                }
            }
        }
        compose.onNodeWithText("下一首播放").assertDoesNotExist()
        compose.onNodeWithText("添加到歌单").assertDoesNotExist()
        compose.onNodeWithText("下载更高音质").assertDoesNotExist()
        compose.onNodeWithText("从头播放本集").assertExists()
        compose.onNodeWithText("查看专辑").assertExists()
        compose.onNodeWithText("收藏专辑").assertExists()
        compose.onNodeWithText("下载本集").assertExists()
        compose.onNodeWithText("移除播放记录").assertExists()
        val resume = compose.onNodeWithText("继续收听").performScrollTo()
        compose.awaitStable(resume)
        captureMenu("book-program-menu.png")
        resume.performClick()
        compose.waitUntil(5_000) { resumed == 1 }
        compose.runOnIdle { assertFalse(open.value); assertEquals(1, resumed) }
    }

    @Test fun chapterMenuRetainsChapterFavoritesWithoutMusicTerminology() {
        compose.setContent {
            MeloraTheme { SongListStateProvider { SongMoreSheet(chapter, onDismiss = {}) } }
        }
        val play = compose.onNodeWithText("播放本集")
        compose.awaitStable(play)
        play.assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("从头播放本集").assertHasClickAction()
        compose.onNodeWithText("收藏本集").assertExists()
        compose.onNodeWithText("收藏专辑").assertExists()
        compose.onNodeWithText("添加到歌单").assertDoesNotExist()
        captureMenu("book-chapter-menu.png")
    }

    @Test fun favoritingAlbumKeepsChapterActionAndBothRowPositions() {
        val previous = UserLibrary.favoritePlaylists.value
        try {
            UserLibrary.favoritePlaylists.value = emptyList()
            compose.setContent {
                MeloraTheme { SongListStateProvider { SongMoreSheet(chapter, onDismiss = {}) } }
            }
            val episode = compose.onNodeWithText("收藏本集").performScrollTo()
            val album = compose.onNodeWithText("收藏专辑")
            compose.awaitStable(episode)
            val before = compose.boundsInSameFrame(album, episode)
            compose.runOnIdle { UserLibrary.favoritePlaylists.value = listOf(requireNotNull(bookAlbumOf(chapter))) }
            val remove = compose.onNodeWithText("取消收藏专辑")
            compose.awaitStable(remove)
            remove.assertHasClickAction()
            episode.assertHasClickAction()
            assertEquals(before, compose.boundsInSameFrame(remove, episode))
            captureMenu("book-album-favorite.png")
        } finally {
            UserLibrary.favoritePlaylists.value = previous
        }
    }

    private fun captureMenu(filename: String) {
        if (Build.VERSION.SDK_INT < 28) return
        val bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, filename)
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun programAlbumActionDoesNotPlayAndMusicActionsStayUnchanged() {
        val showBook = mutableStateOf(true)
        var album: String? = null
        var resumed = 0
        compose.setContent {
            MeloraTheme {
                SongListStateProvider {
                    if (showBook.value) SongMoreSheet(chapter, onDismiss = { showBook.value = false },
                        onOpenBookAlbum = { album = it.id }, onResumeBook = { resumed++ })
                    else SongMoreSheet(OnlineSong(JSONObject().put("source", "kw").put("songmid", "music-ui-fixture")
                        .put("name", "普通音乐").put("img", "file:///music-ui-fixture.jpg")), onDismiss = {})
                }
            }
        }
        val viewAlbum = compose.onNodeWithText("查看专辑").performScrollTo()
        compose.awaitStable(viewAlbum)
        viewAlbum.performClick()
        compose.waitUntil(5_000) { album != null }
        assertEquals("book_album_book-ui-fixture", album)
        assertEquals(0, resumed)
        compose.onNodeWithText("添加到歌单").assertExists()
        compose.onNodeWithText("下一首播放").assertExists()
        compose.onNodeWithText("下载本集").assertDoesNotExist()
        compose.onNodeWithText("从头播放本集").assertDoesNotExist()
    }
}
