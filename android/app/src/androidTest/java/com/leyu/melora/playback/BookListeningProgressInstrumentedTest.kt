package com.leyu.melora.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookListeningProgressInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs: SharedPreferences
        get() = context.getSharedPreferences("melora-progress", Context.MODE_PRIVATE)
    private var rememberProgress = true

    @Before
    fun setUp() {
        rememberProgress = MeloraSettings.rememberProgress.value
        MeloraSettings.rememberProgress.value = true
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        prefs.edit().clear().commit()
        MeloraSettings.rememberProgress.value = rememberProgress
    }

    @Test
    fun syncOfSameRidBooksKeepsSeparateSlotsAcrossAliasSelectionAndArchiveRestore() {
        val a = chapter("kw", "123", "11")
        val b = chapter("kw", "123", "22")
        val alias = chapter("kw", "MUSIC_123", "kw:book_album_22")
        val next = chapter("kw", "124", "11")
        fun entry(song: OnlineSong, position: Long, duration: Long) = JSONObject().put("song", song.raw)
            .put("positionMs", position).put("durationMs", duration).put("completed", false).put("updatedAt", 100L)
        val merged = org.json.JSONArray().put(entry(a, 21_000L, 90_000L)).put(entry(b, 42_000L, 120_000L))
        BookListeningProgress.applySync(context, org.json.JSONArray(), merged)
        assertTrue(RecordSyncMerge.contentEquals(merged, BookListeningProgress.syncSnapshot(context)))
        assertEquals(42_000L, BookListeningProgress.readChapter(context, alias).positionMs)
        BookListeningProgress.select(prefs, alias)
        BookListeningProgress.select(prefs, b)
        assertEquals(42_000L, BookListeningProgress.read(context, b).positionMs)
        BookListeningProgress.persist(prefs, b, 87_000L, 120_000L, false)
        assertEquals(21_000L, BookListeningProgress.readChapter(context, a).positionMs)
        val active = BookListeningProgress.backupSnapshot(context)
        assertEquals(21_000L, active.getLong("kw_123"))
        assertEquals(87_000L, active.getLong("kw_MUSIC_123"))
        val pointer = JSONObject(active.getString("book:2:kw:22"))
        assertEquals("kw_MUSIC_123", pointer.getString("uid"))
        assertEquals("MUSIC_123", pointer.getJSONObject("raw").getString("songmid"))
        assertEquals("123", b.songmid)

        BookListeningProgress.persist(prefs, next, 9_000L, 45_000L, false)
        val archive = BookListeningProgress.backupSnapshot(context)
        assertEquals(1L, archive.getLong("chapter:owner:kw:11:kw_123"))
        BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(archive))
        assertEquals(9_000L, BookListeningProgress.read(context, a).positionMs)
        assertEquals(BookResumePoint(a, 21_000L, 90_000L, false), BookListeningProgress.readChapter(context, a))
        assertEquals(BookResumePoint(alias, 87_000L, 120_000L, false), BookListeningProgress.readChapter(context, alias))
        BookListeningProgress.persist(prefs, alias, 120_000L, 120_000L, true)
        assertTrue(BookListeningProgress.readChapter(context, b).completed)
        assertFalse(BookListeningProgress.readChapter(context, a).completed)
        BookListeningProgress.restart(context, a)
        assertTrue(BookListeningProgress.readChapter(context, b).completed)
    }

    @Test
    fun backupMovesOnlyTheChapterFromTheOldMusicSplitIncludingItsHistoricalOwner() {
        val a = chapter("kw", "123", "11")
        for (completed in listOf(false, true)) {
            val split = JSONObject().put("kind:kw_123", 1L).put("kw_123", 9_000L).put("duration:kw_123", 240_000L)
                .put("duration:chapter:kw_123", 600_000L).put("chapter:owner:kw:11:kw_123", 1L)
            if (completed) split.put("completed:kw_123", true) else split.put("chapter:kw_123", 21_000L)
            BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(split))
            val ids = PortableChapterIds().apply { reserve("kw_123") }
            val moved = BookListeningProgress.backupSnapshot(context, ids)
            assertEquals(9_000L, moved.getLong("kw_123"))
            assertEquals(240_000L, moved.getLong("duration:kw_123"))
            assertEquals(1L, moved.getLong("kind:kw_123"))
            assertEquals(2L, moved.getLong("kind:kw_MUSIC_123"))
            assertEquals(600_000L, moved.getLong("duration:kw_MUSIC_123"))
            assertEquals(1L, moved.getLong("chapter:owner:kw:11:kw_MUSIC_123"))
            assertFalse(moved.has("completed:kw_123") || moved.has("chapter:kw_123") || moved.has("duration:chapter:kw_123"))
            BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(moved))
            assertEquals(BookResumePoint(a, if (completed) 0L else 21_000L, 600_000L, completed),
                BookListeningProgress.readChapter(context, a))
        }
    }

    @Test
    fun oldSelectionsWithNoPositionDoNotPermanentlyBlockExportOfTheThirdBook() {
        val third = chapter("kw", "123", "33")
        BookListeningProgress.select(prefs, chapter("kw", "123", "11"))
        BookListeningProgress.select(prefs, chapter("kw", "123", "22"))
        BookListeningProgress.persist(prefs, third, 45_000L, 90_000L, false)
        assertEquals(CHAPTER_CONFLICT, runCatching { BookListeningProgress.backupSnapshot(context) }.exceptionOrNull()?.message)
        for (album in listOf("11", "22", "33")) BookListeningProgress.select(prefs, chapter("kw", album, album))
        val exported = BookListeningProgress.backupSnapshot(context)
        assertEquals(45_000L, exported.getLong("kw_123"))
        assertEquals(1L, exported.getLong("chapter:owner:kw:33:kw_123"))
        BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(exported))
        assertEquals(45_000L, BookListeningProgress.readChapter(context, third).positionMs)
    }

    @Test
    fun upgradingNumericChaptersRestoresOlderSlotsAndDoesNotClaimMusicOrUntypedData() {
        val last = chapter("kw", "103", "11")
        val pointer = JSONObject().put("uid", last.uid).put("raw", last.raw).toString()
        prefs.edit().putString("book:2:kw:11", pointer)
            .putLong("kind:kw_101", 2L).putBoolean("completed:kw_101", true)
            .putLong("kind:kw_102", 2L).putLong("kw_102", 27_500L)
            .putLong("kind:kw_103", 2L).putLong("kw_103", 52_000L)
            .putLong("kind:kw_104", 1L).putLong("kw_104", 8_000L).putLong("chapter:kw_104", 19_000L)
            .putLong("kw_105", 7_000L).putLong("kind:kw_106", 1L).putLong("kw_106", 9_000L).commit()
        fun checkPositions() {
            fun read(mid: String) = BookListeningProgress.readChapter(context, chapter("kw", mid, "11"))
            assertTrue(read("101").completed)
            assertEquals(27_500L, read("MUSIC_102").positionMs)
            assertEquals(52_000L, read("103").positionMs)
            assertEquals(19_000L, read("104").positionMs)
            assertEquals(8_000L, prefs.getLong("kw_104", 0L))
            assertEquals(0L, read("105").positionMs)
            assertEquals(0L, read("106").positionMs)
            assertEquals(0L, BookListeningProgress.readChapter(context, chapter("kw", "102", "22")).positionMs)
        }
        BookListeningProgress.migrateLegacyChapters(context)
        checkPositions()
        val upgraded = prefs.all
        BookListeningProgress.migrateLegacyChapters(context)
        assertEquals(upgraded, prefs.all)
        val archive = BookListeningProgress.backupSnapshot(context)
        prefs.edit().clear().commit()
        BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(archive))
        checkPositions()
    }

    @Test
    fun historicalOwnerWithoutAValidCurrentBookCannotClaimOtherChapters() {
        val legacy = JSONObject().put("kind:kw_101", 2L).put("kw_101", 20_000L)
            .put("chapter:owner:kw:11:kw_101", 1L).put("kind:kw_102", 2L).put("kw_102", 25_000L)
        BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(legacy))
        assertEquals(20_000L, BookListeningProgress.readChapter(context, chapter("kw", "101", "11")).positionMs)
        assertEquals(0L, BookListeningProgress.readChapter(context, chapter("kw", "102", "11")).positionMs)
        assertEquals(25_000L, prefs.getLong("kw_102", 0L))
    }

    @Test
    fun multiBookBackupUsesUniqueHistoryOnlyAndKeepsUnresolvedSlotsIntact() {
        val progress = JSONObject()
        for (album in listOf("11", "22")) {
            val last = chapter("kw", "7$album", album)
            progress.put("book:2:kw:$album", JSONObject().put("uid", last.uid).put("raw", last.raw).toString())
        }
        for (mid in 101..103) progress.put("kind:kw_$mid", 2L).put("kw_$mid", 18_000L)
        val recents = org.json.JSONArray().put(chapter("kw", "MUSIC_101", "22").raw)
            .put(chapter("kw", "102", "11").raw).put(chapter("kw", "MUSIC_102", "22").raw)
        val parsed = parseBackupDocument(JSONObject().put("library", JSONObject().put("recents", recents))
            .put("playbackProgress", progress))
        BookListeningProgress.restoreBackup(context, requireNotNull(parsed.playbackProgress))
        fun read(mid: String, album: String) = BookListeningProgress.readChapter(context, chapter("kw", mid, album)).positionMs
        assertEquals(0L, read("101", "11"))
        assertEquals(18_000L, read("101", "22"))
        for (mid in listOf("102", "103")) {
            assertEquals(0L, read(mid, "11"))
            assertEquals(0L, read(mid, "22"))
            assertEquals(18_000L, prefs.getLong("kw_$mid", 0L))
        }
    }

    @Test
    fun migrationDoesNotClaimAnAmbiguousLegacyPositionOrOverwriteMusic() {
        val a = chapter("kw", "123", "11")
        val b = chapter("kw", "123", "22")
        val shared = JSONObject().put("kind:kw_123", 1L).put("kw_123", 9_000L).put("duration:kw_123", 240_000L)
            .put("chapter:kw_123", 21_000L).put("duration:chapter:kw_123", 600_000L)
        for (song in listOf(a, b)) {
            shared.put("book:2:kw:${song.albumId}", JSONObject().put("uid", song.uid).put("raw", song.raw).toString())
        }
        BookListeningProgress.restoreBackup(context, BookListeningProgress.parseBackup(shared))
        assertEquals(0L, BookListeningProgress.read(context, a).positionMs)
        assertEquals(0L, BookListeningProgress.read(context, b).positionMs)
        BookListeningProgress.persist(prefs, a, 36_000L, 90_000L, false)
        BookListeningProgress.persist(prefs, b, 57_000L, 120_000L, false)
        assertEquals(36_000L, BookListeningProgress.readChapter(context, a).positionMs)
        assertEquals(57_000L, BookListeningProgress.readChapter(context, b).positionMs)
        assertEquals(21_000L, prefs.getLong("chapter:kw_123", 0L))
        assertEquals(9_000L, prefs.getLong("kw_123", 0L))
        assertEquals(240_000L, prefs.getLong("duration:kw_123", 0L))
        val error = runCatching { BookListeningProgress.backupSnapshot(context) }.exceptionOrNull()
        assertEquals(CHAPTER_CONFLICT, error?.message)
    }

    @Test
    fun sharedBookRewindUsesTheExistingResumePointWithoutTouchingMusicOrOtherChapters() {
        val book = chapter("kw", "shared-chapter", "shared-book")
        val other = chapter("kw", "previous-chapter", "shared-book")
        BookListeningProgress.persist(prefs, other, 19_000, 90_000, false)
        BookListeningProgress.persist(prefs, book, 48_000, 90_000, false)
        prefs.edit().putLong("wy_ordinary-music", 12_000L).commit()
        val before = BookListeningProgress.syncSnapshot(context)
        val updated = org.json.JSONArray(before.toString())
        val entry = updated.getJSONObject(0)
        entry.put("positionMs", 7_000L).put("updatedAt", entry.getLong("updatedAt") + 1)
        BookListeningProgress.applySync(context, before, updated)
        assertEquals(7_000L, BookListeningProgress.readAlbum(context, "kw", "shared-book")!!.positionMs)
        assertEquals(12_000L, prefs.getLong("wy_ordinary-music", 0))
        assertEquals(19_000L, prefs.getLong(other.uid, 0))
        assertEquals(updated.toString(), BookListeningProgress.syncSnapshot(context).toString())
    }

    @Test
    fun switchingBooksKeepsEachBookLastChapterAndUidPosition() {
        val firstA = chapter("kw", "resume-a-1", "kw:book_album_book-a")
        val lastA = chapter("kw", "resume-a-2", "book-a")
        val onlyB = chapter("kw", "resume-b-1", "book-b")

        BookListeningProgress.persist(prefs, firstA, 15_000L, 90_000L, completed = false)
        BookListeningProgress.persist(prefs, onlyB, 35_000L, 80_000L, completed = false)
        BookListeningProgress.persist(prefs, lastA, 42_000L, 90_000L, completed = false)

        val resumedA = BookListeningProgress.read(context, firstA)
        val resumedB = BookListeningProgress.read(context, onlyB)
        assertEquals(lastA.uid, resumedA.song.uid)
        assertEquals(42_000L, resumedA.positionMs)
        assertEquals(90_000L, resumedA.durationMs)
        assertEquals(onlyB.uid, resumedB.song.uid)
        assertEquals(35_000L, resumedB.positionMs)
        assertEquals(15_000L, prefs.getLong(firstA.uid, 0L))
        assertEquals(35_000L, prefs.getLong(onlyB.uid, 0L))
        assertEquals(42_000L, prefs.getLong(lastA.uid, 0L))

        val pointer = prefs.all.values.filterIsInstance<String>().first { value ->
            runCatching { JSONObject(value).optString("uid") == lastA.uid }.getOrDefault(false)
        }
        val pointerJson = JSONObject(pointer)
        assertEquals(lastA.uid, pointerJson.optString("uid"))
        assertTrue(pointerJson.has("raw"))
        assertFalse("章节位置仍只放在 UID Long 键", pointerJson.has("positionMs"))
    }

    @Test
    fun sameSourceAndBookSharePointerButDifferentSourceOrBookNeverCrosses() {
        val first = chapter("kw", "same-first", "book-shared")
        val last = chapter("kw", "same-last", "book-shared")
        val otherSource = chapter("wy", "same-id", "book-shared")
        val otherBook = chapter("kw", "other-book", "different-book")

        BookListeningProgress.persist(prefs, first, 10_000L, 70_000L, completed = false)
        BookListeningProgress.persist(prefs, last, 20_000L, 70_000L, completed = false)
        BookListeningProgress.persist(prefs, otherSource, 30_000L, 70_000L, completed = false)

        assertEquals(last.uid, BookListeningProgress.read(context, first).song.uid)
        assertEquals(20_000L, BookListeningProgress.read(context, first).positionMs)
        assertEquals(otherSource.uid, BookListeningProgress.read(context, otherSource).song.uid)
        assertEquals(30_000L, BookListeningProgress.read(context, otherSource).positionMs)
        assertEquals(otherBook.uid, BookListeningProgress.read(context, otherBook).song.uid)
        assertNotEquals(last.uid, BookListeningProgress.read(context, otherSource).song.uid)
    }

    @Test
    fun chapterReadsUseTheirOwnPositionAndCompletionWhileBookReadUsesLatestChapter() {
        val completed = chapter("kw", "finished-first", "chapter-history-book")
        val earlier = chapter("kw", "history-earlier", "chapter-history-book")
        val latest = chapter("kw", "history-latest", "chapter-history-book")
        BookListeningProgress.persist(prefs, completed, 90_000L, 90_000L, completed = true)
        BookListeningProgress.persist(prefs, earlier, 12_000L, 88_000L, completed = false)
        BookListeningProgress.persist(prefs, latest, 35_000L, 100_000L, completed = false)
        val revision = BookListeningProgress.updates.value

        assertEquals(BookResumePoint(earlier, 12_000L, 88_000L, false), BookListeningProgress.readChapter(context, earlier))
        assertEquals(BookResumePoint(completed, 0L, 90_000L, true), BookListeningProgress.readChapter(context, completed))
        assertEquals(latest.uid, BookListeningProgress.read(context, earlier).song.uid)
        assertEquals(revision, BookListeningProgress.updates.value)
    }

    @Test
    fun upgradeMarksOnlyUnownedPositionsWithMatchingBookPointersOnce() {
        val legacy = chapter("kw", "old", "old_book")
        val shared = chapter("kw", "shared", "mixed_book")
        BookListeningProgress.persist(prefs, legacy, 14_000, 90_000, false)
        BookListeningProgress.persist(prefs, shared, 18_000, 90_000, false)
        prefs.edit().remove("kind:${legacy.uid}").putLong("kind:${shared.uid}", 1L)
            .putLong("chapter:${shared.uid}", 30_000L).putLong("kw_unknown", 42_000L)
            .putString("book:2:kw:other", JSONObject().put("uid", "kw_unknown")
                .put("raw", chapter("kw", "unknown", "unrelated").raw).toString()).commit()

        BookListeningProgress.migrateLegacyChapters(context)
        val upgraded = prefs.all
        assertEquals(2L, upgraded["kind:${legacy.uid}"])
        assertEquals(1L, upgraded["kind:${shared.uid}"])
        assertEquals(30_000L, BookListeningProgress.readChapter(context, shared).positionMs)
        assertFalse(upgraded.containsKey("kind:kw_unknown"))
        BookListeningProgress.migrateLegacyChapters(context)
        assertEquals(upgraded, prefs.all)
    }

    @Test
    fun legacyUidBookmarkWithoutBookPointerUsesFallbackSong() {
        val legacy = chapter("kw", "legacy-no-book-pointer", "legacy-book")
        prefs.edit()
            .putLong(legacy.uid, 27_500L)
            .putLong("duration:${legacy.uid}", 80_000L)
            .commit()

        val point = BookListeningProgress.read(context, legacy)
        assertEquals(legacy.uid, point.song.uid)
        assertEquals(27_500L, point.positionMs)
        assertEquals(80_000L, point.durationMs)
        assertFalse(point.completed)
    }

    @Test
    fun restartPointsBookAtTargetAndClearsOnlyItsPositionAndCompletion() {
        val target = chapter("kw", "restart-target", "restart-book")
        val otherChapter = chapter("kw", "restart-other", "restart-book")
        BookListeningProgress.persist(prefs, target, 50_000L, 80_000L, completed = true)
        BookListeningProgress.persist(prefs, otherChapter, 31_000L, 90_000L, completed = false)
        val before = BookListeningProgress.updates.value

        BookListeningProgress.restart(context, target)

        val point = BookListeningProgress.read(context, otherChapter)
        assertEquals(target.uid, point.song.uid)
        assertEquals(0L, point.positionMs)
        assertFalse(point.completed)
        assertFalse(prefs.contains(target.uid))
        assertFalse(prefs.contains("completed:${target.uid}"))
        assertEquals(31_000L, prefs.getLong(otherChapter.uid, 0L))
        assertNotEquals(before, BookListeningProgress.updates.value)
    }

    @Test
    fun readWhenRememberProgressOffIgnoresOldChapterAndPosition() {
        val previous = chapter("kw", "disabled-previous", "disabled-book")
        val fallback = chapter("kw", "disabled-fallback", "disabled-book")
        BookListeningProgress.persist(prefs, fallback, 25_000L, 90_000L, completed = false)
        BookListeningProgress.persist(prefs, previous, 40_000L, 90_000L, completed = true)
        MeloraSettings.rememberProgress.value = false

        val point = BookListeningProgress.read(context, fallback)
        assertEquals(fallback.uid, point.song.uid)
        assertEquals(0L, point.positionMs)
        assertFalse(point.completed)
        assertEquals(point, BookListeningProgress.readChapter(context, fallback))
        assertFalse(BookListeningProgress.readChapter(context, previous).completed)
    }

    @Test
    fun updatesOnlyEmitsWhenProgressPreferencesActuallyChange() {
        val song = chapter("kw", "updates-noop", "updates-book")
        val before = BookListeningProgress.updates.value
        BookListeningProgress.persist(prefs, song, 15_000L, 90_000L, completed = false)
        val changed = BookListeningProgress.updates.value
        BookListeningProgress.persist(prefs, song, 15_000L, 90_000L, completed = false)

        assertEquals(before + 1L, changed)
        assertEquals("same checkpoint must not emit or rewrite", changed, BookListeningProgress.updates.value)
    }

    private fun chapter(source: String, uid: String, bookId: String): OnlineSong = OnlineSong(
        JSONObject()
            .put("source", source)
            .put("songmid", uid)
            .put("name", uid)
            .put("albumId", bookId)
            .put("isBookChapter", true)
            .put("interval", "01:30"),
    )
}
