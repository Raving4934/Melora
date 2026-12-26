package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.session.MediaController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.leyu.melora.playback.sdk.BOOK_RANK_TABS_KEY
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.BookShelfTitles
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.audiobook.AudiobooksScreen
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 点击真实听书首页，只在媒体服务连接前截取选中的章节。 */
@RunWith(AndroidJUnit4::class)
class BookResumeEntryInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recentBookCardKeepsUnfinishedChapterAndSkipsACompletedOne(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "book-resume-entry-").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = root.resolve("cache").apply { mkdirs() }
            override fun getFilesDir(): File = root.resolve("files").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                baseContext.getSharedPreferences("${root.name}.$name", mode)
        }
        val library = UserLibrary
        val libraryFile = library.fixtureField("file")
        val libraryReadable = library.fixtureField("hasReadablePrimary")
        library.enqueueWrite {}.await()
        val previousLibrary = library.exportSnapshot()
        val previousLibraryFile = libraryFile.get(library)
        val previousLibraryReadable = libraryReadable.getBoolean(library)

        val downloads = DownloadCenter
        val downloadsFile = downloads.fixtureField("file")
        val downloadsReadable = downloads.fixtureField("hasReadablePrimary")
        val downloadRecords = downloads.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previousDownloads = downloadRecords.value
        val previousDownloadsFile = downloadsFile.get(downloads)
        val previousDownloadsReadable = downloadsReadable.getBoolean(downloads)

        val player = PlaybackController
        val future = player.fixtureField("controllerFuture")
        val pending = player.fixtureField("pendingPlayback")
        val appContext = player.fixtureField("appContext")
        @Suppress("UNCHECKED_CAST")
        val state = player.fixtureField("_state").get(player) as MutableStateFlow<PlayerUiState>
        val previousState = state.value
        val previousAppContext = appContext.get(player)
        val previousRemember = MeloraSettings.rememberProgress.value

        val album = BookAlbumRef("kw", root.name)
        val title = "离线续听夹具"
        val playlist = OnlinePlaylist(JSONObject().put("source", album.source).put("id", album.playlistId)
            .put("kind", "book").put("name", title))
        val chapters = (1..2).map { ordinal ->
            OnlineSong(JSONObject().put("source", album.source).put("songmid", "${album.id}-$ordinal")
                .put("name", "第${ordinal}集").put("albumId", album.id).put("albumName", title)
                .put("singer", "测试主播").put("isBookChapter", true).put("bookPage", 1)
                .put("img", "file://${root.path}/chapter-$ordinal.png")
                .put("bookOrdinal", ordinal).put("bookTotal", 2).put("interval", "01:00")
                .put("bookPageEnd", ordinal == 2).put("bookHasMore", false))
        }
        val chapterPage = KwBookApi.BookChapters(chapters, false, KwBookApi.BookMetadata(total = 2), page = 1)
        val cacheFixtures = mapOf<String, Any>(
            BookChapterCache.key(album, 1) to chapterPage,
            KwBookApi.HOME_SECTIONS_KEY to BookShelfTitles.mapIndexed { index, label ->
                KwBookApi.BookSection("resume-$index", label, listOf(playlist))
            },
            BOOK_RANK_TABS_KEY to listOf(KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜")))),
        )
        val previousCache = cacheFixtures.keys.associateWith { OnlineCache.peek<Any>(it) }
        val visible = mutableStateOf(true)
        var patched = false
        var contentSet = false
        try {
            instrumentation.runOnMainSync {
                assertNull(player.fixtureField("controller").get(player))
                assertNull(future.get(player))
                assertNull(pending.get(player))
                // 只截断媒体服务连接。生产代码仍决定待播放队列和选中位置。
                future.set(player, Futures.immediateFailedFuture<MediaController>(IllegalStateException("等待测试连接")))
                patched = true
            }
            libraryFile.set(library, root.resolve("user-library.json"))
            libraryReadable.setBoolean(library, false)
            library.replaceFromBackup("{}")
            library.recents.value = listOf(chapters.first())
            downloadsFile.set(downloads, null)
            downloads.init(root)
            chapters.forEachIndexed { index, song ->
                assertTrue(downloads.start(song, "隔离章节"))
                // 下载记录只用于命中可用性分支。不存在音频文件，也不会启动解码。
                assertTrue(downloads.done(song.audioUid, "隔离章节", fileName = "fixture-$index.wav"))
            }
            assertTrue(BookChapterCache.accepts(album, 1, chapterPage))
            cacheFixtures.forEach { (key, fixture) -> OnlineCache.put(key, fixture) }
            MeloraSettings.rememberProgress.value = true
            val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
            val first = chapters.first()
            BookListeningProgress.persist(prefs, first, 24_000, 60_000, completed = false)
            assertEquals(24_000L, BookListeningProgress.read(context, first).positionMs)

            compose.setContent {
                if (visible.value) CompositionLocalProvider(LocalContext provides context) {
                    MeloraTheme { SongListStateProvider { AudiobooksScreen() } }
                }
            }
            contentSet = true
            compose.awaitStable(compose.onNodeWithTag("book-recent"))
            val button = compose.onNode(hasContentDescription("播放") and hasAnyAncestor(hasTestTag("book-recent")))
            fun selection() = pending.get(player) as? PendingPlaybackSelection
            fun assertChoice(expected: OnlineSong) {
                compose.waitUntil(5_000) { compose.runOnUiThread { selection() != null } }
                val request = compose.runOnIdle { checkNotNull(selection()) }
                assertEquals(expected.audioUid, request.tracks[request.index].audioUid)
            }

            button.performClick()
            assertChoice(first)
            assertEquals(24_000L, BookListeningProgress.read(context, first).positionMs)
            compose.runOnIdle { player.cancelPendingPlayback() }

            BookListeningProgress.persist(prefs, first, 60_000, 60_000, completed = true)
            assertTrue(BookListeningProgress.read(context, first).completed)
            compose.awaitStable(button)
            button.performClick()
            assertChoice(chapters.last())
            assertEquals(chapters.last().img, compose.runOnIdle { selection()?.container?.img })
            assertTrue(player.state.value.queue.isEmpty())
            library.enqueueWrite {}.await()
            assertTrue("尚未连接和起播时不登记最近容器", library.recentContainers.value.isEmpty())
        } finally {
            try {
                if (contentSet) {
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                }
            } finally {
                if (patched) instrumentation.runOnMainSync {
                    player.cancelPendingPlayback()
                    future.set(player, null)
                    appContext.set(player, previousAppContext)
                    state.value = previousState
                }
                library.enqueueWrite {}.await()
                try {
                    if (libraryFile.get(library) != previousLibraryFile) library.replaceFromBackup(previousLibrary)
                } finally {
                    libraryFile.set(library, previousLibraryFile)
                    libraryReadable.setBoolean(library, previousLibraryReadable)
                    downloadsFile.set(downloads, previousDownloadsFile)
                    downloadsReadable.setBoolean(downloads, previousDownloadsReadable)
                    downloadRecords.value = previousDownloads
                    MeloraSettings.rememberProgress.value = previousRemember
                    previousCache.forEach { (key, old) -> if (old == null) OnlineCache.clear(key) else OnlineCache.put(key, old) }
                    base.deleteSharedPreferences("${root.name}.${BookListeningProgress.PREFS}")
                    root.deleteRecursively()
                }
            }
        }
    }

    private fun Any.fixtureField(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }
}
