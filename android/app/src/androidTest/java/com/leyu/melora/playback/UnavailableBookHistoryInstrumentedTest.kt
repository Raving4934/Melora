package com.leyu.melora.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.OnlinePlaylist
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnavailableBookHistoryInstrumentedTest {
    @Test fun blockedBookLeavesRecentChaptersAndContainersUnchanged(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "book-history-").toFile()
        val file = directory.resolve("user-library.json")
        val library = UserLibrary
        val storage = library.javaClass.getDeclaredField("file").apply { isAccessible = true }
        val readable = library.javaClass.getDeclaredField("hasReadablePrimary").apply { isAccessible = true }
        withTimeout(5_000) { library.enqueueWrite {}.await() }
        val previousStorage = storage.get(library)
        val previousReadable = readable.getBoolean(library)
        val previousSnapshot = library.exportSnapshot()
        val previousExclusions = KwBookAvailability.exclusions.value
        val album = BookAlbumRef("kw", directory.name)
        val playlist = OnlinePlaylist(JSONObject().put("source", album.source).put("id", album.playlistId)
            .put("kind", "book").put("name", "不可用的离线听书夹具").put("author", "测试主播"))

        val exclusions = KwBookAvailability::class.java.getDeclaredField("blocked").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val blocked = exclusions.get(KwBookAvailability) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, KwBookAvailability.Block>>
        storage.set(library, file)
        readable.setBoolean(library, false)
        try {
            library.replaceFromBackup("{}")
            val original = UserLibrary.PlayContainer("book", "book_album_existing", "原来的听书", null, "kw", "book.kw.existing")
            library.enqueueWrite { library.markContainerPlayed(original) }.await()
            val previousHistory = library.recentContainers.value
            val previousBytes = file.readText()
            val unavailable = KwBookUnavailableException(restricted = false)
            val seeded = runCatching { KwBookAvailability.load(album.id) { throw unavailable } }
            assertTrue(seeded.exceptionOrNull() === unavailable)
            assertTrue(KwBookAvailability.exclusions.value.containsKey(album.id))

            withContext(Dispatchers.Main) {
                val before = PlaybackController.state.value
                assertNull(before.current)
                assertNull(before.pendingQueueId)
                assertTrue(before.queue.isEmpty())
                PlaybackController.playBook(context, playlist)
                val after = PlaybackController.state.value
                assertEquals(unavailable.message, after.message)
                assertEquals("只有播放失败提示发生改变", before, after.copy(notice = before.notice))
                PlaybackController.consumeMessage(after.notice)
            }
            withTimeout(5_000) { library.enqueueWrite {}.await() }

            assertEquals(previousHistory, library.recentContainers.value)
            assertTrue(library.recents.value.isEmpty())
            assertEquals(previousBytes, file.readText())
        } finally {
            // 先等本用例的记录操作结束，恢复内存时仍把文件写到本用例的临时路径。
            library.enqueueWrite {}.await()
            try {
                library.replaceFromBackup(previousSnapshot)
            } finally {
                storage.set(library, previousStorage)
                readable.setBoolean(library, previousReadable)
                blocked.value = previousExclusions
                directory.deleteRecursively()
            }
        }
    }
}
