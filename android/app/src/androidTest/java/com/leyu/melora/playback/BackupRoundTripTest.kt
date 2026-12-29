package com.leyu.melora.playback

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings as AndroidSettings
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.releaseAudioCacheFixture
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistImportLink
import com.leyu.melora.playback.sdk.PlaylistImportResult
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.BeforeClass
import org.junit.AfterClass
import org.junit.Test
import org.junit.runner.RunWith

/** 使用独立files/cache目录和偏好名。只走真实ContentResolver/文件，不读写用户库或用户音源。 */
@RunWith(AndroidJUnit4::class)
class BackupRoundTripTest {
    private val restoreJournal get() = BackupRestoreTransaction.directory(context)

    companion object {
        private val context by lazy { BackupContext(InstrumentationRegistry.getInstrumentation().targetContext) }
        private val transactionPreferences = listOf(MeloraSettings.PREFS, LxScriptStore.PREFS, BookListeningProgress.PREFS)
        private val fixturePreferences = transactionPreferences + listOf(PlaylistAutoUpdate.PREFS, "melora-backup-schedule")
        private const val PROGRESS_FIXTURE_UID = "kw_backup_fixture"
        private lateinit var libraryBinding: AutoCloseable
        private val settingsPrefs = MeloraSettings.javaClass.getDeclaredField("prefs").apply { isAccessible = true }
        private val settingsInitialized = MeloraSettings.javaClass.getDeclaredField("initialized").apply { isAccessible = true }
        private var previousPrefs: Any? = null
        private var previousInitialized = false
        private val previousFlows = mutableListOf<Pair<MutableStateFlow<Any?>, Any?>>()

        // init是生产进程的单次绑定；测试临时目录必须独占绑定，并在删除前归还。
        @BeforeClass @JvmStatic fun isolateFixture() {
            runBlocking { UserLibrary.enqueueWrite { }.await() }
            synchronized(BackupStateLock.monitor) {
                libraryBinding = bindLibraryDatabase(null)
                previousPrefs = settingsPrefs.get(MeloraSettings)
                previousInitialized = settingsInitialized.getBoolean(MeloraSettings)
                for (field in MeloraSettings.javaClass.declaredFields) {
                    if (!MutableStateFlow::class.java.isAssignableFrom(field.type)) continue
                    field.isAccessible = true
                    @Suppress("UNCHECKED_CAST")
                    val flow = field.get(MeloraSettings) as MutableStateFlow<Any?>
                    previousFlows += flow to flow.value
                }
                settingsPrefs.set(MeloraSettings, null)
                settingsInitialized.setBoolean(MeloraSettings, false)
            }
        }

        @AfterClass @JvmStatic fun cleanupFixture() {
            try {
                runBlocking {
                    UserLibrary.enqueueWrite { }.await()
                    releaseAudioCacheFixture()
                }
                context.commitAction = null
                BackupRestoreTransaction.recover(context)
            } finally {
                synchronized(BackupStateLock.monitor) {
                    libraryBinding.close()
                    settingsPrefs.set(MeloraSettings, previousPrefs)
                    settingsInitialized.setBoolean(MeloraSettings, previousInitialized)
                    previousFlows.forEach { (flow, value) -> flow.value = value }
                    previousFlows.clear()
                }
                context.cleanup()
            }
        }
    }

    @Before
    fun resetFixture() {
        context.commitAction = null
        context.resetPreferenceFailureModel()
        BackupManager.recoverInterruptedRestore(context)
        // 恢复设置会异步裁剪音频缓存，先归还实例再删除它所在的测试目录。
        runBlocking {
            UserLibrary.enqueueWrite { }.await()
            releaseAudioCacheFixture()
        }
        context.filesDir.deleteRecursively(); context.filesDir.mkdirs()
        context.cacheDir.deleteRecursively(); context.cacheDir.mkdirs()
        for (name in fixturePreferences) {
            assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
        MeloraSettings.init(context)
        MeloraSettings.reloadAfterRestore()
        UserLibrary.init(context)
        UserLibrary.replaceFromBackup("{}")
        LxScriptStore(context)
    }

    @Test
    fun backupWaitsForAPreviouslySubmittedLibraryEdit() = runBlocking<Unit> {
        val editing = CompletableDeferred<Unit>()
        val allowCommit = CountDownLatch(1)
        val write = UserLibrary.enqueueWrite {
            editing.complete(Unit)
            check(allowCommit.await(5, TimeUnit.SECONDS))
            UserLibrary.createPlaylist("已排队的歌单")
        }
        editing.await()
        val backup = async { BackupManager.snapshot(context) }
        try {
            assertNull(withTimeoutOrNull(300L) { backup.await() })
        } finally {
            allowCommit.countDown()
        }

        val saved = write.await()
        val library = JSONObject(requireNotNull(decodeBackup(backup.await().bytes).library))
        assertEquals(saved.id, library.getJSONArray("playlists").getJSONObject(0).getString("id"))
    }

    private fun chapter(id: String, book: String = "backup-book", interval: String? = "01:00") =
        OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", id)
            .put("albumId", book).put("interval", interval).put("isBookChapter", true))

    @Test
    fun backupUnifiesChapterAliasesAcrossBoundPlaylistsAndKeepsTheirSourceEdits() = runBlocking<Unit> {
        fun music(id: String) = OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", id))
        fun sourcePlaylist(id: String, vararg songs: OnlineSong) = PlaylistImportResult(
            "酷我音乐", "来源歌单", null, songs.toList(), songs.size, 0, true,
            PlaylistImportLink.parse("https://www.kuwo.cn/playlist/$id"),
        )
        val book = chapter("123", "11")
        val sameNumberMusic = music("123")
        val removed = music("321")
        val other = music("456")
        val mixedSource = sourcePlaylist("101", sameNumberMusic, removed)
        val otherSource = sourcePlaylist("102", other)
        val mixed = UserLibrary.createImportedPlaylist("同号音乐", mixedSource)
        val separate = UserLibrary.createImportedPlaylist("其他音乐", otherSource)
        UserLibrary.removeFromPlaylist(mixed.id, removed.uid)
        assertEquals(1, UserLibrary.addToPlaylist(mixed.id, listOf(book)))
        assertEquals(1, UserLibrary.addToPlaylist(separate.id, listOf(book)))
        fun playlist(id: String) = UserLibrary.playlists.value.single { it.id == id }
        assertEquals(setOf("kw_MUSIC_123"), playlist(mixed.id).locallyAddedUids)
        assertEquals(setOf("kw_123"), playlist(separate.id).locallyAddedUids)
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        BookListeningProgress.persist(prefs, book, 31_000L, 60_000L, completed = false)
        val before = UserLibrary.exportSnapshot()

        val snapshot = BackupManager.snapshot(context, setOf(BackupSection.PLAYLISTS, BackupSection.PLAYBACK_PROGRESS))
        assertEquals(before, UserLibrary.exportSnapshot())
        UserLibrary.replaceFromBackup("{}")
        assertTrue(prefs.edit().clear().commit())
        BackupManager.restore(context, snapshot.bytes)

        assertEquals("kw_MUSIC_123", BookListeningProgress.readAlbum(context, "kw", "11")?.song?.uid)
        assertEquals(31_000L, BookListeningProgress.readChapter(context, book).positionMs)
        assertEquals(listOf(sameNumberMusic.audioUid, book.audioUid), playlist(mixed.id).songs.map { it.audioUid })
        assertEquals(listOf(other.audioUid, book.audioUid), playlist(separate.id).songs.map { it.audioUid })
        val added = setOf("kw_MUSIC_123")
        assertEquals(added, playlist(mixed.id).locallyAddedUids)
        assertEquals(added, playlist(separate.id).locallyAddedUids)
        assertEquals(setOf(sameNumberMusic.uid, removed.uid), playlist(mixed.id).lastSyncedUids)
        assertEquals(setOf(removed.uid), playlist(mixed.id).excludedImportedUids)
        assertEquals(setOf(other.uid), playlist(separate.id).lastSyncedUids)
        assertFalse(previewPlaylistSync(playlist(mixed.id), mixedSource).hasChanges)

        val newSong = music("789")
        val updated = UserLibrary.commitPlaylistSync(previewPlaylistSync(
            playlist(separate.id), sourcePlaylist("102", newSong),
        ))
        assertEquals(listOf(newSong.audioUid, book.audioUid), updated.songs.map { it.audioUid })
        assertEquals(added, updated.locallyAddedUids)
        UserLibrary.removeFromPlaylist(separate.id, book.audioUid)
        assertTrue(playlist(separate.id).locallyAddedUids.isEmpty())
        assertTrue(playlist(separate.id).excludedImportedUids.isEmpty())
    }

    @Test
    fun fullBackupRestoresEarlierChaptersAndLegacyBackupKeepsExistingPoints() = runBlocking<Unit> {
        val first = chapter("first", interval = null)
        val current = chapter("current", interval = null)
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        BookListeningProgress.persist(prefs, first, 60_000L, 60_000L, completed = true)
        BookListeningProgress.persist(prefs, current, 31_000L, 60_000L, completed = false)

        val snapshot = BackupManager.snapshot(context)
        BackupManager.restore(context, """{"settings":{"showExitButton":false}}""".encodeUtf8())
        assertEquals(31_000L, BookListeningProgress.readAlbum(context, "kw", "backup-book")?.positionMs)
        assertTrue(prefs.edit().clear().commit())
        assertNull(BookListeningProgress.readAlbum(context, "kw", "backup-book"))

        BackupManager.restore(context, snapshot.bytes)
        assertEquals(current.uid, BookListeningProgress.readAlbum(context, "kw", "backup-book")?.song?.uid)
        assertEquals(31_000L, BookListeningProgress.readChapter(context, current).positionMs)
        assertTrue(BookListeningProgress.readChapter(context, first).completed)
    }

    @Test
    fun failedRestoreRollsBackPlaybackProgress() {
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putLong("kw_saved", 42_000L).commit())
        val original = prefs.all
        assertThrows(IOException::class.java) {
            BackupRestoreTransaction.run(context, {}) {
                BookListeningProgress.restoreBackup(context, mapOf("kw_replacement" to 1_000L))
                throw IOException("fixture aborts after restoring progress")
            }
        }
        assertEquals(original, prefs.all)
    }

    @Test
    fun failedBookSyncRestoresTheCheckpointBeforePublishingAnyUpdate() {
        val progress = BookListeningProgress
        val prefs = context.getSharedPreferences(progress.PREFS, Context.MODE_PRIVATE)
        val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "sync-failure-chapter")
            .put("name", "测试章节").put("albumId", "sync-failure-book").put("isBookChapter", true))
        val originalPosition = 31_000L
        val incomingPosition = 7_000L
        progress.persist(prefs, chapter, originalPosition, 60_000L, completed = false)
        val original = prefs.all
        val previous = progress.syncSnapshot(context)
        val merged = JSONArray(previous.toString())
        val record = merged.getJSONObject(0)
        record.put("positionMs", incomingPosition).put("updatedAt", record.getLong("updatedAt") + 1L)
        val revision = progress.syncRevision
        val updates = progress.updates.value
        val localUpdates = progress.localUpdates.value
        context.emulateMemoryFirstCommitFailures()
        var commits = 0
        context.commitAction = { name ->
            assertEquals(progress.PREFS, name)
            if (++commits == 1) false else {
                // 回滚写入前，失败提交已经改了可读内存，持久化快照仍是旧值。
                assertEquals(incomingPosition, prefs.getLong(chapter.uid, 0L))
                assertEquals(original, context.persistedPreferenceValues(progress.PREFS))
                true
            }
        }
        try {
            val error = assertThrows(IllegalStateException::class.java) { progress.applySync(context, previous, merged) }
            assertEquals("无法保存听书进度", error.message)
            assertEquals(2, commits)
            assertEquals(original, prefs.all)
            assertEquals(original, context.persistedPreferenceValues(progress.PREFS))
            assertEquals(originalPosition, progress.readChapter(context, chapter).positionMs)
            assertEquals(revision, progress.syncRevision)
            assertFalse(progress.wasSyncedAfter(chapter, revision))
            assertEquals(updates, progress.updates.value)
            assertEquals(localUpdates, progress.localUpdates.value)
        } finally {
            context.commitAction = null
        }

        progress.applySync(context, previous, merged)
        assertEquals(incomingPosition, progress.readChapter(context, chapter).positionMs)
        assertEquals(revision + 1L, progress.syncRevision)
        assertTrue(progress.wasSyncedAfter(chapter, revision))
        assertEquals(updates + 1L, progress.updates.value)
        assertEquals(localUpdates, progress.localUpdates.value)
    }

    @Test
    fun nonFinitePreferencesCanBeRestoredAndSurviveInterruptedSettingsRollback() = runBlocking<Unit> {
        val settings = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val invalid = mapOf(MeloraSettings.KEY_LYRICS_ALPHA to Float.NaN, "oldInfinity" to Float.POSITIVE_INFINITY)
        settings.replaceValues(invalid)
        val progressBackup = """{"playbackProgress":{"kw_backup_fixture":42000}}""".encodeUtf8()

        assertEquals("已恢复听书断点。", BackupManager.restore(context, progressBackup))
        assertEquals(42_000L, context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
            .getLong(PROGRESS_FIXTURE_UID, 0L))

        BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.SETTINGS))
        settings.replaceValues(invalid.mapValues { 0f })
        BackupRestoreTransaction.recover(context)
        invalid.forEach { (key, value) ->
            assertEquals(value.toRawBits(), settings.getFloat(key, 0f).toRawBits())
        }

        assertEquals("已恢复应用设置。",
            BackupManager.restore(context, """{"settings":{"showExitButton":false}}""".encodeUtf8()))
        assertFalse(MeloraSettings.showExitButton.value)
    }

    @Test
    fun settingsOnlyRestoreSnapshotsAndRollsBackOnlySettings() = runBlocking<Unit> {
        seedExistingData()
        val before = diskSnapshot()
        val journal = restoreJournal
        val commits = mutableListOf<String>()
        val stores = mutableListOf<Set<String>>()
        context.commitAction = { name ->
            commits.add(name)
            stores.add(journal.list().orEmpty().toSet())
            if (name == MeloraSettings.PREFS && commits.size == 1) {
                // 让设置保存成功，再让最终提交标记失败以执行回滚。
                check(File(journal, "committed.tmp").mkdir())
            }
            true
        }
        try {
            val result = runCatching {
                BackupManager.restore(context, """{"settings":{"showExitButton":false}}""".encodeUtf8())
            }
            assertTrue(result.isFailure)
        } finally {
            context.commitAction = null
        }
        assertEquals(listOf(MeloraSettings.PREFS, MeloraSettings.PREFS), commits)
        assertEquals(setOf("preferences.json", "ready"), stores.first())
        assertEquals(before, diskSnapshot())
        assertTrue(MeloraSettings.showExitButton.value)
    }

    @Test
    fun playbackSpeedsPersistIndependentlyAndSurviveOlderBackups() = runBlocking<Unit> {
        assertEquals(1f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(1f, MeloraSettings.bookPlaybackSpeed.value, 0f)

        MeloraSettings.updatePlaybackSpeed(isBook = false, speed = 1.2f)
        MeloraSettings.updatePlaybackSpeed(isBook = true, speed = 1.7f)
        val backup = BackupManager.snapshot(context)

        MeloraSettings.updatePlaybackSpeed(isBook = false, speed = 2f)
        MeloraSettings.updatePlaybackSpeed(isBook = true, speed = 0.8f)
        BackupManager.restore(context, """{"settings":{"showExitButton":false}}""".encodeUtf8())
        assertEquals(2f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(0.8f, MeloraSettings.bookPlaybackSpeed.value, 0f)

        BackupManager.restore(context, backup.bytes)
        MeloraSettings.musicPlaybackSpeed.value = 1f
        MeloraSettings.bookPlaybackSpeed.value = 1f
        MeloraSettings.reloadAfterRestore()
        assertEquals(1.2f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(1.7f, MeloraSettings.bookPlaybackSpeed.value, 0f)
    }

    @Test
    fun restoredCacheLimitIsAppliedToAllStoresBeforeReturning() = runBlocking<Unit> {
        val previous = MeloraSettings.maxCacheMb.value
        try {
            for (mb in listOf(5120, 0)) {
                BackupManager.restore(context, """{"settings":{"maxCacheMb":$mb}}""".encodeUtf8())
                assertEquals(mb, MeloraSettings.maxCacheMb.value)
                assertEquals(cacheLimits(mb), CacheBudget.limits)
            }
        } finally {
            MeloraSettings.updateMaxCacheMb(previous)
            CacheBudget.applyLimit(context).join()
        }
    }

    @Test
    fun simulatedWordLyricsPersistsAndSurvivesOlderBackups() = runBlocking<Unit> {
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val key = MeloraSettings.KEY_SIMULATE_WORD_LYRICS
        assertFalse(prefs.contains(key))
        assertFalse(MeloraSettings.simulateWordLyrics.value)

        MeloraSettings.updateSimulateWordLyrics(true)
        assertTrue(prefs.getBoolean(key, false))
        MeloraSettings.reloadAfterRestore()
        assertTrue(MeloraSettings.simulateWordLyrics.value)
        val backup = BackupManager.snapshot(context)

        BackupManager.restore(context, """{"settings":{"showExitButton":false}}""".encodeUtf8())
        assertTrue(MeloraSettings.simulateWordLyrics.value)
        MeloraSettings.updateSimulateWordLyrics(false)

        BackupManager.restore(context, backup.bytes)
        assertTrue(prefs.getBoolean(key, false))
        assertTrue(MeloraSettings.simulateWordLyrics.value)
    }

    @Test
    fun legacyPlaybackSpeedPreferencesAreNormalizedOnLoad() {
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        assertTrue(prefs.edit()
            .putFloat(MeloraSettings.KEY_MUSIC_PLAYBACK_SPEED, 0.75f)
            .putFloat(MeloraSettings.KEY_BOOK_PLAYBACK_SPEED, 2.75f)
            .commit())

        MeloraSettings.reloadAfterRestore()

        assertEquals(0.8f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(2f, MeloraSettings.bookPlaybackSpeed.value, 0f)
    }

    @Test
    fun legacyBackupPlaybackSpeedsAreNormalizedAndPersisted() = runBlocking<Unit> {
        val previousBackup = """{"settings":{"musicPlaybackSpeed":1.25,"bookPlaybackSpeed":"3.0"}}""".encodeUtf8()
        BackupManager.restore(context, previousBackup)

        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        assertEquals(1.3f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(2f, MeloraSettings.bookPlaybackSpeed.value, 0f)
        assertEquals(1.3f, prefs.getFloat(MeloraSettings.KEY_MUSIC_PLAYBACK_SPEED, -1f), 0f)
        assertEquals(2f, prefs.getFloat(MeloraSettings.KEY_BOOK_PLAYBACK_SPEED, -1f), 0f)
    }

    @Test
    fun nonFinitePlaybackSpeedRejectsTheWholeBackupWithoutOverwritingSettings() = runBlocking<Unit> {
        MeloraSettings.updatePlaybackSpeed(isBook = false, speed = 1.3f)
        MeloraSettings.updatePlaybackSpeed(isBook = true, speed = 1.8f)
        val originalShowExit = MeloraSettings.showExitButton.value
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val original = prefs.all

        for ((field, value) in listOf(
            "musicPlaybackSpeed" to "NaN",
            "bookPlaybackSpeed" to "Infinity",
            "bookPlaybackSpeed" to "-Infinity",
            "musicPlaybackSpeed" to "1e309",
        )) {
            val settings = JSONObject().put("showExitButton", !originalShowExit)
                .put("musicPlaybackSpeed", 0.75).put("bookPlaybackSpeed", 1.5).put(field, value)
            val result = runCatching { BackupManager.restore(context, JSONObject().put("settings", settings).toString().encodeUtf8()) }
            assertTrue("非有限倍速应报错：$field=$value", result.exceptionOrNull()?.message.orEmpty().contains("播放倍速"))
            assertEquals(original, prefs.all)
            assertEquals(originalShowExit, MeloraSettings.showExitButton.value)
            assertEquals(1.3f, MeloraSettings.musicPlaybackSpeed.value, 0f)
            assertEquals(1.8f, MeloraSettings.bookPlaybackSpeed.value, 0f)
        }
    }

    @Test
    fun finiteBackupPlaybackSpeedsClampBeforeConvertingToFloat() = runBlocking<Unit> {
        BackupManager.restore(context, """{"settings":{"musicPlaybackSpeed":-1e100,"bookPlaybackSpeed":"1e100"}}""".encodeUtf8())
        assertEquals(0.5f, MeloraSettings.musicPlaybackSpeed.value, 0f)
        assertEquals(2f, MeloraSettings.bookPlaybackSpeed.value, 0f)
    }

    @Test
    fun corruptedDeviceIdKeepsTheOriginalReplicaIdentity() {
        val directory = context.noBackupFilesDir
        val id = java.util.UUID.randomUUID().toString()
        val current = File(directory, "webdav-device-id").apply { writeText("truncated") }
        File(directory, "webdav-device-id.bak").delete()
        val ledger = File(directory, "records-fixture").apply { mkdirs() }
        File(ledger, "confirmed").writeText("melora-records-v2-$id-1-${"0".repeat(64)}.json")
        assertEquals(id, WebDavConfigStore.deviceId(context))
        assertEquals(id, current.readText())
        ledger.deleteRecursively()
        current.writeText("truncated again")
        assertEquals(id, WebDavConfigStore.deviceId(context))
    }

    @Test
    fun localSortSelectionSurvivesSettingsReload() {
        MeloraSettings.updateLocalSortField(LocalSortField.AddedAt)
        MeloraSettings.updateLocalSortAscending(false)
        assertEquals("added_at", context.getSharedPreferences(MeloraSettings.PREFS, 0)
            .getString(MeloraSettings.KEY_LOCAL_SORT_FIELD, null))
        assertFalse(context.getSharedPreferences(MeloraSettings.PREFS, 0)
            .getBoolean(MeloraSettings.KEY_LOCAL_SORT_ASCENDING, true))

        MeloraSettings.localSortField.value = LocalSortField.FileName
        MeloraSettings.localSortAscending.value = true
        MeloraSettings.reloadAfterRestore()

        assertEquals(LocalSortField.AddedAt, MeloraSettings.localSortField.value)
        assertFalse(MeloraSettings.localSortAscending.value)
    }

    @Test
    fun qualityBadgeModeSurvivesSettingsReloadAndDefaultsForOlderInstallations() {
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        assertEquals(QualityBadgeMode.Compact, MeloraSettings.qualityBadgeMode.value)

        QualityBadgeMode.entries.forEach { mode ->
            MeloraSettings.updateQualityBadgeMode(mode)
            assertTrue(prefs.edit().commit())
            assertEquals(mode.storageValue, prefs.getString(MeloraSettings.KEY_QUALITY_BADGE_MODE, null))

            MeloraSettings.qualityBadgeMode.value = QualityBadgeMode.entries.first { it != mode }
            MeloraSettings.reloadAfterRestore()
            assertEquals(mode, MeloraSettings.qualityBadgeMode.value)
        }

        assertTrue(prefs.edit().putString(MeloraSettings.KEY_QUALITY_BADGE_MODE, "text-only").commit())
        MeloraSettings.reloadAfterRestore()
        assertEquals(QualityBadgeMode.Compact, MeloraSettings.qualityBadgeMode.value)
    }

    @Test
    fun speedAndTuningRemainIndependent() = runBlocking<Unit> {
        MeloraSettings.updatePlaybackSpeed(false, 1.5f)
        val player = withContext(Dispatchers.Main) { ExoPlayer.Builder(context).build() }
        val speedSettings = withContext(Dispatchers.Main) { PlaybackSpeedSettings(player, this@runBlocking) }
        try {
            kotlinx.coroutines.withTimeout(3000) {
                while (withContext(Dispatchers.Main) { player.playbackParameters.speed } != 1.5f) {
                    kotlinx.coroutines.delay(10)
                }
            }
            MeloraSettings.updateSoundTuning(SoundTuning("vocal", concert = true))
            assertEquals(1.5f, withContext(Dispatchers.Main) { player.playbackParameters.speed }, 0f)
            assertTrue(MeloraSettings.soundTuning.value.preset.equalizer.active)
        } finally {
            withContext(Dispatchers.Main) {
                speedSettings.close()
                player.release()
            }
        }
    }

    @Test fun tuningPersistsAndSurvivesBackupRestore() = runBlocking<Unit> {
        val pop = SoundTuning("pop", concert = true)
        val tuning = pop.withGain(2, 4.2f).copy(tone = "warm")
        MeloraSettings.updateSoundTuning(tuning)
        UserLibrary.enqueueWrite { }.await()
        MeloraSettings.soundTuning.value = SoundTuning()
        MeloraSettings.reloadAfterRestore()
        assertEquals(tuning, MeloraSettings.soundTuning.value)
        val backup = BackupManager.snapshot(context)
        MeloraSettings.updateSoundTuning(SoundTuning())
        BackupManager.restore(context, backup.bytes)
        MeloraSettings.reloadAfterRestore()
        assertEquals(tuning, MeloraSettings.soundTuning.value)
        assertEquals(pop, MeloraSettings.soundTuning.value.copy(tone = SoundTuning.MANUAL).resetManual())
        val legacy = """{"settings":{"musicPlaybackSpeed":1.25}}"""
        BackupManager.restore(context, legacy.encodeUtf8())
        assertEquals(tuning, MeloraSettings.soundTuning.value)
        assertEquals(1.3f, MeloraSettings.musicPlaybackSpeed.value, 0f)

        val curve = tuning.copy(tone = SoundTuning.MANUAL).encode().apply { remove("manualBase") }
        val old = JSONObject().put("settings", JSONObject().put("soundTuning", curve))
        BackupManager.restore(context, old.toString().encodeUtf8())
        MeloraSettings.reloadAfterRestore()
        val migrated = MeloraSettings.soundTuning.value
        assertEquals(tuning.manual, migrated.curve)
        assertEquals(SoundTuning(concert = true), migrated.resetManual())
    }

    @Test fun tuningPreviewDoesNotWaitForBackupAndItsLatestEditWins() = runBlocking<Unit> {
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val original = prefs.getString(MeloraSettings.KEY_SOUND_TUNING, null)
        val latest = SoundTuning("vocal", concert = true).withGain(4, 2.5f)
        val restored = SoundTuning("vocal")
        val writing = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        val backup = async(Dispatchers.IO) {
            BackupStateLock.withPlaybackDeferred {
                writing.countDown()
                check(finishWrite.await(8, TimeUnit.SECONDS))
                BackupSettings.apply(JSONObject().put("soundTuning", restored.encode()))
                assertEquals(restored, MeloraSettings.committedSoundTuning())
                assertEquals(latest, MeloraSettings.soundTuning.value)
            }
        }
        try {
            assertTrue(writing.await(2, TimeUnit.SECONDS))
            val preview = withTimeoutOrNull(3_000) {
                withContext(Dispatchers.Main) {
                    MeloraSettings.updateSoundTuning(SoundTuning("rock"))
                    MeloraSettings.updateSoundTuning(latest)
                    MeloraSettings.soundTuning.value
                }
            }
            assertEquals(latest, preview)
            assertEquals(original, prefs.getString(MeloraSettings.KEY_SOUND_TUNING, null))
        } finally {
            finishWrite.countDown()
        }
        backup.await()
        UserLibrary.enqueueWrite { }.await()
        val saved = checkNotNull(prefs.getString(MeloraSettings.KEY_SOUND_TUNING, null))
        assertEquals(latest, SoundTuning.decode(JSONObject(saved)))
        assertEquals(latest, MeloraSettings.committedSoundTuning())
    }

    @Test fun restoresLiveAudioSettingsOnlyAfterAllSectionsCommit() = runBlocking<Unit> {
        val original = MeloraSettings.soundTuning.value to MeloraSettings.musicPlaybackSpeed.value
        val tuning = SoundTuning("vocal", concert = true)
        val settings = JSONObject().put("soundTuning", tuning.encode()).put("musicPlaybackSpeed", 1.5f)
        val script = JSONObject().put("fileName", "audio-transaction.js").put("code", "// fixture").put("enabled", false)
        val backup = JSONObject().put("version", 1).put("settings", settings)
            .put("scripts", JSONArray().put(script)).toString().encodeUtf8()
        var beforeScriptCommit: Pair<SoundTuning, Float>? = null
        context.commitAction = { name ->
            if (name == LxScriptStore.PREFS) {
                beforeScriptCommit = MeloraSettings.soundTuning.value to MeloraSettings.musicPlaybackSpeed.value
                context.commitAction = null
                false
            } else true
        }

        try {
            assertTrue(runCatching { BackupManager.restore(context, backup) }.isFailure)
            assertEquals(original, beforeScriptCommit)
            assertEquals(original, MeloraSettings.soundTuning.value to MeloraSettings.musicPlaybackSpeed.value)
        } finally {
            context.commitAction = null
        }

        BackupManager.restore(context, backup)
        assertEquals(tuning, MeloraSettings.soundTuning.value)
        assertEquals(1.5f, MeloraSettings.musicPlaybackSpeed.value, 0f)
    }

    @Test fun invalidTuningDoesNotPartiallyRestoreSettings() = runBlocking<Unit> {
        val current = MeloraSettings.soundTuning.value
        val speed = MeloraSettings.musicPlaybackSpeed.value
        val invalid = """{"settings":{"musicPlaybackSpeed":1.75,"soundTuning":{"tone":"manual","concert":true,"manual":[]}}}"""
        assertTrue(runCatching { BackupManager.restore(context, invalid.encodeUtf8()) }.isFailure)
        assertEquals(current, MeloraSettings.soundTuning.value)
        assertEquals(speed, MeloraSettings.musicPlaybackSpeed.value, 0f)
    }

    @Test
    fun musicPlayModePersistsAndReloadsFromRealPreferences() {
        val originalMode = MeloraSettings.musicPlayMode.value
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        try {
            listOf(PlayMode.List, PlayMode.Single, PlayMode.Shuffle).forEach { selected ->
                MeloraSettings.updateMusicPlayMode(selected)
                assertTrue(prefs.edit().commit())
                assertEquals(selected.storageValue, prefs.getString(MeloraSettings.KEY_MUSIC_PLAY_MODE, null))

                MeloraSettings.musicPlayMode.value = if (selected == PlayMode.List) PlayMode.Shuffle else PlayMode.List
                MeloraSettings.reloadAfterRestore()
                assertEquals(selected, MeloraSettings.musicPlayMode.value)
            }

            assertTrue(prefs.edit().putString(MeloraSettings.KEY_MUSIC_PLAY_MODE, "legacy-random").commit())
            MeloraSettings.musicPlayMode.value = PlayMode.Shuffle
            MeloraSettings.reloadAfterRestore()
            assertEquals(PlayMode.List, MeloraSettings.musicPlayMode.value)

            assertTrue(prefs.edit().remove(MeloraSettings.KEY_MUSIC_PLAY_MODE).commit())
            MeloraSettings.musicPlayMode.value = PlayMode.Single
            MeloraSettings.reloadAfterRestore()
            assertEquals(PlayMode.List, MeloraSettings.musicPlayMode.value)
        } finally {
            MeloraSettings.updateMusicPlayMode(originalMode)
            assertTrue(prefs.edit().commit())
        }
    }

    @Test
    fun playerLyricsPersistAndReloadIndependentlyOfDesktopLyrics() {
        val selected = LyricsUiConfig(28f, true, true, true)
        MeloraSettings.updateLyricFontSize(18f)
        MeloraSettings.updatePlayerLyrics(selected)
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        // 等待此前apply完成，再通过启动同用的load链路读取，而非继续使用页面内存。
        assertTrue(prefs.edit().commit())
        assertEquals(selected, LyricsUiConfig.fromJson(JSONObject(prefs.getString(MeloraSettings.KEY_PLAYER_LYRICS, null)!!)))
        MeloraSettings.playerLyrics.value = LyricsUiConfig()
        MeloraSettings.lyricFontSize.value = 20f
        MeloraSettings.reloadAfterRestore()
        assertEquals(selected, MeloraSettings.playerLyrics.value)
        assertEquals(18f, MeloraSettings.lyricFontSize.value, 0f)
        MeloraSettings.updatePlayerLyrics(selected.resetFontSize())
        MeloraSettings.reloadAfterRestore()
        assertEquals(selected.copy(fontSizeSp = 22f), MeloraSettings.playerLyrics.value)
    }

    @Test
    fun corruptPlayerLyricsStorageFallsBackWithoutResettingOtherSettings() {
        MeloraSettings.updateLyricFontSize(18f)
        assertTrue(context.getSharedPreferences(MeloraSettings.PREFS, 0).edit()
            .putString(MeloraSettings.KEY_PLAYER_LYRICS, "{broken").commit())
        MeloraSettings.reloadAfterRestore()
        assertEquals(LyricsUiConfig(), MeloraSettings.playerLyrics.value)
        assertEquals(18f, MeloraSettings.lyricFontSize.value, 0f)
    }

    @Test
    fun missingDesktopLyricPositionPreferenceRestoresDefaultForLegacyInstall() {
        MeloraSettings.updateDesktopLyricPosition(DesktopLyricPosition(0.35f, 0.65f))
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        assertTrue(prefs.edit().remove(MeloraSettings.KEY_DESKTOP_LYRIC_POSITION).commit())

        MeloraSettings.reloadAfterRestore()

        assertEquals(DesktopLyricPosition(), MeloraSettings.desktopLyricPosition.value)
    }

    @Test
    fun desktopLyricsPersistReloadAndRestoreThroughBackupImport() = runBlocking<Unit> {
        assertTrue(
            "该持久化用例需要测试目标包已获 overlay 授权：${context.packageName}",
            AndroidSettings.canDrawOverlays(context),
        )
        MeloraSettings.updateShowDesktopLyrics(true)
        MeloraSettings.updateLockLyrics(true)
        MeloraSettings.updateSingleLine(true)
        MeloraSettings.updateLyricFontSize(24.5f)
        MeloraSettings.updateLyricMaxLines(4f)
        MeloraSettings.updateLyricAlpha(63f)
        MeloraSettings.updateLyricHAlign(2)
        MeloraSettings.updateLyricVAlign(0)
        val selectedPosition = DesktopLyricPosition(0.24f, -0.24f)
        MeloraSettings.updateDesktopLyricPosition(selectedPosition)
        assertEquals(-0.24f, MeloraSettings.desktopLyricPosition.value.yFraction!!, 0f)
        MeloraSettings.updateLyricColorIndex(7)
        MeloraSettings.updateLyricBackground(true)
        MeloraSettings.updateNotificationLyrics(true)
        val expected = desktopLyricSnapshot()

        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        val savedPosition = JSONObject(prefs.getString(MeloraSettings.KEY_DESKTOP_LYRIC_POSITION, "{}")!!)
        assertEquals(-0.24, savedPosition.getDouble("yFraction"), 1e-6)
        assertTrue(prefs.edit().putBoolean("lyrics.anim", false).commit())
        MeloraSettings.showDesktopLyrics.value = false
        MeloraSettings.lockLyrics.value = false
        MeloraSettings.singleLineLyric.value = false
        MeloraSettings.lyricFontSize.value = 20f
        MeloraSettings.lyricMaxLines.value = 2f
        MeloraSettings.lyricAlpha.value = 90f
        MeloraSettings.lyricHAlign.value = 1
        MeloraSettings.lyricVAlign.value = 1
        MeloraSettings.desktopLyricPosition.value = DesktopLyricPosition()
        MeloraSettings.lyricColorIndex.value = 1
        MeloraSettings.lyricBackground.value = false
        MeloraSettings.notificationLyrics.value = false
        MeloraSettings.reloadAfterRestore()
        assertEquals(expected, desktopLyricSnapshot())

        withLocalBackup { target ->
            MeloraSettings.updateShowDesktopLyrics(false)
            MeloraSettings.updateLockLyrics(false)
            MeloraSettings.updateSingleLine(false)
            MeloraSettings.updateLyricFontSize(18f)
            MeloraSettings.updateLyricMaxLines(2f)
            MeloraSettings.updateLyricAlpha(82f)
            MeloraSettings.updateLyricHAlign(0)
            MeloraSettings.updateLyricVAlign(2)
            MeloraSettings.updateDesktopLyricPosition(DesktopLyricPosition(0.9f, 0.1f))
            MeloraSettings.updateLyricColorIndex(3)
            MeloraSettings.updateLyricBackground(false)
            MeloraSettings.updateNotificationLyrics(false)

            val _ = BackupManager.import(context, target).getOrThrow()
            assertEquals(expected, desktopLyricSnapshot())
        }
    }

    @Test
    fun realFileExportImportRoundTripRestoresAllPortableDataAndKeepsOtherSources() = runBlocking<Unit> {
        MeloraSettings.updateEInkMode(true)
        MeloraSettings.updatePlayerLyrics(LyricsUiConfig(26f, true, true, true))
        MeloraSettings.updatePlaylistTag("tag-id", "测试分类")
        MeloraSettings.updatePlaylistSort(1)
        MeloraSettings.updateLyricBackground(true)
        MeloraSettings.updateNotificationLyrics(true)
        MeloraSettings.updateLocalAutoFillInfo(true)
        UserLibrary.replaceFromBackup(library("original").toString())
        val store = LxScriptStore(context)
        val originUrl = "https://example.test/saved.js"
        store.import("saved.js", "// original test source", originUrl)
        withLocalBackup { target ->
            val parsed = decodeBackup(context.contentResolver.openInputStream(target)!!.use { it.readBackupBytes() })
            val exportedScripts = requireNotNull(parsed.scripts)
            assertEquals("测试分类", parsed.settings!!.getString("playlistTagName"))
            assertEquals("saved.js", exportedScripts.single().fileName)
            assertEquals(originUrl, exportedScripts.single().originUrl)

            MeloraSettings.updateEInkMode(false)
            MeloraSettings.updatePlayerLyrics(LyricsUiConfig())
            MeloraSettings.updatePlaylistTag("different", "changed")
            MeloraSettings.updateLyricBackground(false)
            UserLibrary.replaceFromBackup(library("changed").toString())
            store.import("saved.js", "// changed test source", "https://stale.example.test/saved.js")
            store.import("other.js", "// not part of backup")
            val _ = BackupManager.import(context, target).getOrThrow()
            assertTrue(MeloraSettings.eInkMode.value)
            MeloraSettings.eInkMode.value = false
            assertEquals(LyricsUiConfig(26f, true, true, true), MeloraSettings.playerLyrics.value)
            MeloraSettings.playerLyrics.value = LyricsUiConfig()
            MeloraSettings.reloadAfterRestore()
            assertTrue(MeloraSettings.eInkMode.value)
            assertEquals(LyricsUiConfig(26f, true, true, true), MeloraSettings.playerLyrics.value)
            assertEquals("original", UserLibrary.favorites.value.single().name)
            assertEquals("tag-id", MeloraSettings.playlistTagId.value)
            assertEquals("测试分类", MeloraSettings.playlistTagName.value)
            assertTrue(MeloraSettings.lyricBackground.value)
            assertTrue(MeloraSettings.notificationLyrics.value)
            assertTrue(MeloraSettings.localAutoFillInfo.value)
            assertEquals(setOf("saved.js", "other.js"), store.list().map { it.id }.toSet())
            assertEquals("// original test source", store.code("saved.js"))
            assertEquals(originUrl, store.list().single { it.id == "saved.js" }.originUrl)
            val first = UserLibrary.exportSnapshot()
            val sourceFile = File(context.filesDir, "lx-sources/saved.js")
            val previousStamp = sourceFile.lastModified()
            val _ = BackupManager.import(context, target).getOrThrow()
            assertEquals("unchanged scripts must not be rewritten/restarted", previousStamp, sourceFile.lastModified())
            assertEquals(first, UserLibrary.exportSnapshot())
            assertEquals(2, store.list().size)
            assertFalse(restoreJournal.exists())
        }
    }

    @Test
    fun restoringAFileUsesSavedSkipRulesAndPreservesSkippedAndAbsentLibraryGroups() = runBlocking<Unit> {
        val original = library("saved favorite")
            .put("playlists", JSONArray().put(JSONObject().put("id", "saved").put("name", "saved list").put("songs", JSONArray())))
            .put("recents", JSONArray().put(JSONObject().put("source", "kw").put("songmid", "recent").put("name", "saved recent")))
            .put("searchHistory", JSONArray().put("saved search"))
        UserLibrary.replaceFromBackup(original.toString())
        MeloraSettings.updateEInkMode(true)
        val sections = setOf(BackupSection.FAVORITES, BackupSection.PLAYLISTS, BackupSection.SETTINGS)
        val snapshot = BackupManager.snapshot(context, sections)
        val uri = document("selected.zip")
        File(requireNotNull(uri.path)).outputStream().use { snapshot.bytes.write(it) }
        val exported = decodeBackup(snapshot.bytes)
        assertEquals(sections, exported.availableSections)
        val exportedLibrary = JSONObject(requireNotNull(exported.library))
        assertFalse(exportedLibrary.has("recents"))
        assertFalse(exportedLibrary.has("searchHistory"))

        val current = library("phone favorite")
            .put("playlists", JSONArray().put(JSONObject().put("id", "phone").put("name", "phone list").put("songs", JSONArray())))
            .put("recents", JSONArray().put(JSONObject().put("source", "kw").put("songmid", "recent").put("name", "phone recent")))
            .put("historyClearedAt", 5_000)
            .put("searchHistory", JSONArray().put("phone search"))
        UserLibrary.replaceFromBackup(current.toString())
        MeloraSettings.updateEInkMode(false)
        BackupSchedule.setIgnoredSections(context, forRestore = false, ignored = setOf(BackupSection.FAVORITES))
        BackupSchedule.setIgnoredSections(context, forRestore = true, ignored = sections)
        assertEquals("这份备份中的内容均已跳过，未恢复数据。", BackupManager.import(context, uri).getOrThrow())
        assertEquals("phone favorite", UserLibrary.favorites.value.single().name)

        BackupSchedule.setIgnoredSections(context, forRestore = true, ignored = setOf(BackupSection.PLAYLISTS, BackupSection.SETTINGS))
        assertEquals("已恢复收藏。", BackupManager.import(context, uri).getOrThrow())
        UserLibrary.reloadAfterRestore()
        assertEquals("saved favorite", UserLibrary.favorites.value.single().name)
        assertEquals("phone list", UserLibrary.playlists.value.single().name)
        assertEquals("phone recent", UserLibrary.recents.value.single().name)
        assertEquals(5_000L, JSONObject(UserLibrary.exportSnapshot()).getLong("historyClearedAt"))
        assertEquals(listOf("phone search"), UserLibrary.searchHistory.value)
        assertFalse(MeloraSettings.eInkMode.value)
    }

    @Test
    fun explicitlyEmptyHistoryCanClearThatGroupWithoutClearingFavorites() = runBlocking<Unit> {
        UserLibrary.replaceFromBackup(library("favorite").put("searchHistory", JSONArray().put("old search"))
            .put("historyClearedAt", 5_000).toString())
        val emptyHistory = """{"library":{"searchHistory":[]}}""".encodeUtf8()
        BackupManager.restore(context, emptyHistory)
        UserLibrary.reloadAfterRestore()
        assertTrue(UserLibrary.searchHistory.value.isEmpty())
        assertEquals("favorite", UserLibrary.favorites.value.single().name)
        assertEquals(5_000L, JSONObject(UserLibrary.exportSnapshot()).getLong("historyClearedAt"))
    }

    @Test
    fun brokenBackupSelectionRetriesWithoutSendingAndCanBeReplaced() = runBlocking<Unit> {
        val prefs = context.getSharedPreferences("melora-backup-schedule", Context.MODE_PRIVATE)
        val staged = File(context.noBackupFilesDir, "auto-backup-snapshot.json").apply { writeText("pending") }
        try {
            prefs.edit().putString("automatic", "LOCAL").putString("backupIgnored", "FAVORITES")
                .putStringSet("restoreIgnored", setOf("SETTINGS")).putString("pending", "old").commit()
            repeat(2) { attempt ->
                if (attempt == 1) {
                    prefs.edit().putStringSet("backupIgnored", BackupSection.entries.map { it.name }.toSet()).commit()
                }
                val failure = runCatching { BackupSchedule.backupNow(context, BackupDestination.LOCAL) }.exceptionOrNull()
                assertEquals("请重新设置「备份时跳过」", failure?.message)
                assertEquals(setOf(BackupSection.SETTINGS), BackupSchedule.restoreIgnored(context))
                assertTrue(BackupSchedule.runAutomatic(context, 0x4D4201))
                assertTrue(prefs.getString("lastResult", null).orEmpty().contains("自动备份未完成"))
                assertEquals("pending", staged.readText())
                assertEquals("old", prefs.getString("pending", null))
                assertFalse(prefs.contains("done.LOCAL"))
            }
            val skipped = setOf(BackupSection.FAVORITES)
            val settings = BackupSchedule.setIgnoredSections(context, forRestore = false, ignored = skipped)
            assertEquals(skipped, settings.backupIgnored)
            assertEquals(setOf(BackupSection.SETTINGS), settings.restoreIgnored)
            assertFalse(staged.exists())
            assertFalse(prefs.contains("pending"))
        } finally {
            prefs.edit().clear().commit()
            staged.delete()
            BackupSchedule.load(context)
        }
    }

    @Test
    fun changingBackupIgnorePreferencesDropsTheStagedSnapshotAndRestoresDefaultsIndependently() = runBlocking<Unit> {
        val exportIgnored = setOf(BackupSection.RECENT_PLAYS, BackupSection.SEARCH_HISTORY)
        val restoreIgnored = setOf(BackupSection.SETTINGS)
        val prefs = context.getSharedPreferences("melora-backup-schedule", Context.MODE_PRIVATE)
        val staged = File(context.noBackupFilesDir, "auto-backup-snapshot.json").apply { writeText("old payload") }
        try {
            assertTrue(prefs.edit().putString("pending", """{"name":"old"}""").commit())
            BackupSchedule.setIgnoredSections(context, forRestore = true, ignored = restoreIgnored)
            assertTrue(staged.exists())
            assertTrue(prefs.contains("pending"))
            BackupSchedule.setIgnoredSections(context, forRestore = false, ignored = exportIgnored)
            assertFalse(staged.exists())
            assertFalse(prefs.contains("pending"))
            val loaded = BackupSchedule.load(context)
            assertEquals(exportIgnored, loaded.backupIgnored)
            assertEquals(restoreIgnored, loaded.restoreIgnored)
            assertTrue(runCatching {
                BackupSchedule.setIgnoredSections(context, forRestore = false, ignored = BackupSection.entries.toSet())
            }.isFailure)
            assertEquals(exportIgnored, BackupSchedule.load(context).backupIgnored)
        } finally {
            prefs.edit().clear().commit()
            BackupSchedule.load(context)
        }
    }

    @Test
    fun manualAndAutomaticLocalBackupsBothRespectTheSavedExportSelection() = runBlocking<Unit> {
        UserLibrary.replaceFromBackup(library("exported").put("searchHistory", JSONArray().put("private")).toString())
        val prefs = context.getSharedPreferences("melora-backup-schedule", Context.MODE_PRIVATE)
        val included = setOf(BackupSection.FAVORITES)
        withBackupTree { tree ->
            try {
                BackupSchedule.chooseDirectory(context, tree)
                BackupSchedule.setIgnoredSections(context, forRestore = false, ignored = BackupSection.entries.toSet() - included)
                // 恢复选项损坏只能阻止恢复，不能让有效的备份选择失效。
                prefs.edit().putString("restoreIgnored", "invalid").commit()
                assertTrue(runCatching { BackupSchedule.restoreIgnored(context) }.isFailure)
                assertEquals("本地已备份", BackupSchedule.backupNow(context, BackupDestination.LOCAL))
                // 直接到期触发任务，避免系统调度与测试竞争。
                assertTrue(prefs.edit().putString("automatic", BackupDestination.LOCAL.name).remove("success.LOCAL").commit())
                assertFalse(BackupSchedule.runAutomatic(context, 0x4D4201))

                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val column = DocumentsContract.Document.COLUMN_DOCUMENT_ID
                val documents = requireNotNull(context.contentResolver.query(children, arrayOf(column), null, null, null)).use { rows ->
                    buildList { while (rows.moveToNext()) add(DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))) }
                }
                assertEquals(2, documents.size)
                for (document in documents) {
                    val backup = requireNotNull(context.contentResolver.openInputStream(document)).use {
                        decodeBackup(it.readBackupBytes())
                    }
                    assertEquals(included, backup.availableSections)
                    assertFalse(JSONObject(requireNotNull(backup.library)).has("searchHistory"))
                }
            } finally {
                BackupSchedule.setAutomatic(context, BackupDestination.OFF)
                prefs.edit().clear().commit()
                BackupSchedule.load(context)
            }
        }
    }

    @Test
    fun legacyBackupClearsAStaleLinkedSourceOriginWithoutRewritingCode() = runBlocking<Unit> {
        val store = LxScriptStore(context)
        val code = "// legacy source"
        store.import("legacy.js", code, "https://example.test/legacy.js")
        val sourceFile = File(context.filesDir, "lx-sources/legacy.js")
        val previousStamp = sourceFile.lastModified()
        val target = document("legacy-origin.json")
        File(target.path!!).writeText(JSONObject()
            .put("version", 1)
            .put("scripts", JSONArray().put(JSONObject()
                .put("fileName", "legacy.js")
                .put("code", code)
                .put("enabled", false)))
            .toString())

        val _ = BackupManager.import(context, target).getOrThrow()

        assertNull(store.list().single().originUrl)
        assertEquals(previousStamp, sourceFile.lastModified())
    }

    @Test
    fun malformedAndOversizedDocumentsNeverChangeExistingState() = runBlocking<Unit> {
        seedExistingData()
        val before = diskSnapshot()
        val malformed = document("bad.json")
        File(malformed.path!!).writeText("""{"settings":{"showExitButton":false},"library":{"favorites":[42]}}""")
        assertTrue(BackupManager.import(context, malformed).isFailure)
        assertEquals(before, diskSnapshot())
        val large = document("too-large.json")
        File(large.path!!).outputStream().use { output ->
            val block = ByteArray(64 * 1024) { ' '.code.toByte() }
            repeat(MAX_BACKUP_BYTES / block.size + 1) { output.write(block) }
        }
        assertTrue(BackupManager.import(context, large).isFailure)
        assertEquals(before, diskSnapshot())
        assertEquals("existing", UserLibrary.favorites.value.single().name)
    }

    @Test
    fun sourcePreferenceCommitFailureRollsBackSettingsLibraryAndEverySourceFile() = runBlocking<Unit> {
        seedExistingData()
        val before = diskSnapshot()
        context.commitAction = { name -> if (name == LxScriptStore.PREFS) {
            context.commitAction = null; false
        } else true }
        assertTrue(BackupManager.import(context, incoming()).isFailure)
        assertEquals(before, diskSnapshot())
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        assertNull(LxScriptStore(context).code("new.js"))
    }

    private suspend fun failCommitAndRollback(memoryFirstFailure: Boolean = false) {
        seedExistingData()
        if (memoryFirstFailure) context.emulateMemoryFirstCommitFailures()
        var rollingBack = false
        context.commitAction = { name ->
            when {
                !rollingBack && name == LxScriptStore.PREFS -> { rollingBack = true; false }
                rollingBack && name == MeloraSettings.PREFS -> false
                else -> true
            }
        }
        assertTrue(BackupManager.import(context, incoming()).isFailure)
        assertNotNull(BackupRestoreTransaction.failure.value)
        assertTrue(File(restoreJournal, "ready").isFile)
    }

    @Test
    fun failedRollbackCannotAcceptWritesThatTheNextRecoveryWouldErase() = runBlocking<Unit> {
        failCommitAndRollback()
        val favorites = UserLibrary.favorites.value
        val recents = UserLibrary.recents.value
        val exit = MeloraSettings.showExitButton.value
        MeloraSettings.updateShowExit(!exit)
        UserLibrary.markPlayed(favorites.single())
        assertEquals(exit, MeloraSettings.showExitButton.value)
        assertEquals(recents, UserLibrary.recents.value)
        assertTrue(runCatching { UserLibrary.createPlaylist("must-not-save") }.isFailure)
        assertTrue(runCatching { LxScriptStore(context).import("blocked.js", "// blocked") }.isFailure)
        assertFalse(File(context.filesDir, "lx-sources/blocked.js").exists())
        assertTrue(UserLibrary.playlists.value.isEmpty())

        // 存储恢复后，普通保存仍不能替恢复入口清除失败标记。
        context.commitAction = null
        assertTrue(runCatching { UserLibrary.createPlaylist("still-needs-retry") }.isFailure)
        assertNotNull(BackupRestoreTransaction.failure.value)
        BackupManager.recoverInterruptedRestore(context)
        val saved = UserLibrary.createPlaylist("saved-after-recovery")
        assertNull(BackupRestoreTransaction.failure.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        BackupManager.recoverInterruptedRestore(context)
        UserLibrary.reloadAfterRestore()
        assertEquals(listOf(saved.id), UserLibrary.playlists.value.map { it.id })
        assertFalse(restoreJournal.exists())
    }

    @Test
    fun runtimeRecoveryRetryReloadsMemoryAndReopensAllStores() = runBlocking<Unit> {
        failCommitAndRollback()
        context.commitAction = null
        BackupManager.recoverInterruptedRestore(context)
        assertNull(BackupRestoreTransaction.failure.value)
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        MeloraSettings.updateShowExit(false)
        UserLibrary.markPlayed(UserLibrary.favorites.value.single())
        LxScriptStore(context).import("after-retry.js", "// after retry")
        BackupManager.recoverInterruptedRestore(context)
        MeloraSettings.reloadAfterRestore(); UserLibrary.reloadAfterRestore()
        assertFalse(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.recents.value.single().name)
        assertNotNull(LxScriptStore(context).code("after-retry.js"))
    }

    @Test
    fun bookCheckpointReturnsWhileRecoveryCommitWaitsAndSavesAfterward() =
        playbackCheckpointDuringRecovery(book = true)

    @Test
    fun longMusicCheckpointDoesNotOverwriteTheRestoredRecord() =
        playbackCheckpointDuringRecovery(book = false)

    private fun playbackCheckpointDuringRecovery(book: Boolean) = runBlocking<Unit> {
        val song = OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "restoring-progress")
            .put("name", "恢复检查点夹具").put("interval", "10:00").apply {
                if (book) put("albumId", "backup-book").put("isBookChapter", true)
            })
        val track = UiTrack.fromOnline(song)
        val key = song.uid
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putLong(key, 8_000L).commit())
        BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.PROGRESS))
        assertTrue(prefs.edit().putLong(key, 11_000L).commit())
        val item = MediaItem.Builder().setMediaId(track.audioUid).build()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "addListener", "removeListener" -> null
                "getCurrentMediaItem" -> item
                "getCurrentPosition" -> 20_000L
                "getDuration" -> 600_000L
                "getPlaybackState" -> Player.STATE_READY
                else -> error(method.name)
            }
        } as Player
        val progress = withContext(Dispatchers.Main) {
            PlaybackProgress(player, prefs, { uid -> track.takeIf { it.audioUid == uid } }, { true })
        }
        val committing = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        context.commitAction = { name ->
            if (name != BookListeningProgress.PREFS) true else {
                committing.countDown()
                releaseCommit.await(10, TimeUnit.SECONDS)
            }
        }
        val recovery = async(Dispatchers.IO) { BackupManager.recoverInterruptedRestore(context) }
        try {
            try {
                assertTrue(committing.await(5, TimeUnit.SECONDS))
                val checkpoint = async(Dispatchers.Main) { progress.checkpoint() }
                assertTrue(withTimeoutOrNull(3_000L) { checkpoint.await(); true } == true)
                assertEquals(11_000L, prefs.getLong(key, 0L))
            } finally {
                releaseCommit.countDown()
            }
            recovery.await()
            assertEquals(8_000L, prefs.getLong(key, 0L))
        } finally {
            context.commitAction = null
            withContext(Dispatchers.Main) { progress.close() }
        }
        assertEquals(if (book) 20_000L else 8_000L, prefs.getLong(key, 0L))
    }

    @Test
    fun chapterFinishingDuringSettingsRestoreIsSavedAfterPlayerCloses() = runBlocking<Unit> {
        finishChapterDuringRestore(restoreProgress = false)
    }

    @Test
    fun chapterFinishingDuringProgressRestoreCannotReplaceTheImportedPoint() = runBlocking<Unit> {
        finishChapterDuringRestore(restoreProgress = true)
    }

    @Test
    fun slowSyncPreservesCompletionAndLetsTheRemoteChangeWinForTheSameBook() = runBlocking<Unit> {
        finishChapterDuringSync(remoteBookIsPlaying = false)
        finishChapterDuringSync(remoteBookIsPlaying = true)
    }

    @Test
    fun slowSyncDoesNotBlockChangingAndRememberingSpeedsAcrossTracks() = runBlocking<Unit> {
        val library = JSONObject(UserLibrary.exportSnapshot())
        val sent = RecordSyncMerge.project(library, BookListeningProgress.syncSnapshot(context))
        val book = OnlineSong(JSONObject().put("source", "kw").put("songmid", "slow-sync-speed-book")
            .put("name", "测试章节").put("albumId", "slow-sync-speed-album").put("isBookChapter", true))
        TrackRegistry.register(UiTrack.fromOnline(book))
        MeloraSettings.updatePlaybackSpeed(isBook = false, 1f)
        MeloraSettings.updatePlaybackSpeed(isBook = true, 1f)
        val player = withContext(Dispatchers.Main) { ExoPlayer.Builder(context).build() }
        val speedSettings = withContext(Dispatchers.Main) { PlaybackSpeedSettings(player, this@runBlocking) }
        val committing = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            withContext(Dispatchers.Main) {
                val uri = Uri.fromFile(File(context.cacheDir, "paused-speed-fixture.wav"))
                player.setMediaItems(listOf(
                    MediaItem.Builder().setMediaId("kw_slow_sync_speed_music").setUri(uri).build(),
                    MediaItem.Builder().setMediaId(book.audioUid).setUri(uri).build(),
                ))
            }
            val sync = async(Dispatchers.IO) {
                WebDavSync.applyAgreement(context, sent, sent, {
                    committing.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }, {})
            }
            try {
                assertTrue(committing.await(5, TimeUnit.SECONDS))
                val change = async(Dispatchers.Main) {
                    val fast = PlaybackParameters(1.3f, 1f)
                    player.playbackParameters = PlaybackParameters(1.25f, 0.8f)
                    assertEquals(fast, player.playbackParameters)
                    player.playbackParameters = PlaybackParameters(1.5f, 1f)
                    player.seekTo(1, 0L)
                    assertEquals(PlaybackParameters.DEFAULT, player.playbackParameters)
                    player.playbackParameters = PlaybackParameters(2.75f, 1f)
                    assertEquals(PlaybackParameters(2f, 1f), player.playbackParameters)
                    player.seekTo(0, 0L)
                    assertEquals(PlaybackParameters(1.5f, 1f), player.playbackParameters)
                    player.playbackParameters = fast
                }
                assertTrue(withTimeoutOrNull(3_000L) { change.await(); true } == true)
                assertEquals(1f, MeloraSettings.musicPlaybackSpeed.value, 0f)
                assertEquals(1f, MeloraSettings.bookPlaybackSpeed.value, 0f)
            } finally {
                release.countDown()
            }
            assertTrue(sync.await())
            UserLibrary.enqueueWrite { }.await()
            val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
            assertEquals(1.3f, prefs.getFloat(MeloraSettings.KEY_MUSIC_PLAYBACK_SPEED, 0f), 0f)
            assertEquals(2f, prefs.getFloat(MeloraSettings.KEY_BOOK_PLAYBACK_SPEED, 0f), 0f)
            withContext(Dispatchers.Main) {
                assertEquals(PlaybackParameters(1.3f, 1f), player.playbackParameters)
            }
        } finally {
            release.countDown()
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) { speedSettings.close() }
                UserLibrary.enqueueWrite { }.await()
                withContext(Dispatchers.Main) { player.release() }
                TrackRegistry.forget(listOf(book.audioUid))
            }
        }
    }

    private suspend fun finishChapterDuringSync(remoteBookIsPlaying: Boolean) = coroutineScope {
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        val suffix = remoteBookIsPlaying.toString()
        val current = chapter("playing-$suffix", "current-book-$suffix")
        val remote = if (remoteBookIsPlaying) current else chapter("incoming-sync", "another-book")
        val item = MediaItem.Builder().setMediaId(current.audioUid).build()
        var state = Player.STATE_READY
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "addListener", "removeListener" -> null
                "getCurrentMediaItem" -> item
                "getCurrentPosition" -> 12_000L
                "getDuration" -> 60_000L
                "getPlaybackState" -> state
                else -> error(method.name)
            }
        } as Player
        val progress = withContext(Dispatchers.Main) {
            PlaybackProgress(player, prefs, { UiTrack.fromOnline(current) }, { true }).also { it.checkpoint() }
        }
        val sent = RecordSyncMerge.project(JSONObject(UserLibrary.exportSnapshot()), BookListeningProgress.syncSnapshot(context))
        val agreed = JSONObject(sent.toString())
        val book = JSONObject().put("song", remote.raw).put("positionMs", 42_000L)
            .put("durationMs", 60_000L).put("completed", false).put("updatedAt", System.currentTimeMillis())
        agreed.getJSONArray("books").apply {
            val index = (0 until length()).firstOrNull { getJSONObject(it).getJSONObject("song").optString("songmid") == remote.songmid }
            if (index == null) put(book) else put(index, book)
        }
        val committing = CountDownLatch(1)
        val release = CountDownLatch(1)
        context.commitAction = { name ->
            if (name != BookListeningProgress.PREFS) true else {
                committing.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val sync = async(Dispatchers.IO) { WebDavSync.applyAgreement(context, sent, agreed, {}, {}) }
        try {
            assertTrue(committing.await(5, TimeUnit.SECONDS))
            val finished = async(Dispatchers.Main) {
                progress.checkpoint()
                state = Player.STATE_ENDED
                progress.close()
            }
            assertTrue(withTimeoutOrNull(3_000L) { finished.await(); true } == true)
            assertFalse(prefs.getBoolean("completed:${current.uid}", false))
        } finally {
            release.countDown()
            context.commitAction = null
        }
        assertTrue(sync.await())
        assertEquals(!remoteBookIsPlaying, prefs.getBoolean("completed:${current.uid}", false))
        assertEquals(42_000L, prefs.getLong(remote.uid, 0L))
    }

    private suspend fun finishChapterDuringRestore(restoreProgress: Boolean) = coroutineScope {
        val prefs = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
        val first = chapter("first-before-restore")
        val next = chapter("next-after-restore")
        val firstItem = MediaItem.Builder().setMediaId(first.audioUid).build()
        val nextItem = MediaItem.Builder().setMediaId(next.audioUid).build()
        var currentItem = firstItem
        var position = 12_000L
        val metadata = listOf(first, next).associate { it.audioUid to UiTrack.fromOnline(it) }
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "addListener", "removeListener" -> null
                "getCurrentMediaItem" -> currentItem
                "getCurrentPosition" -> position
                "getDuration" -> 60_000L
                "getPlaybackState" -> Player.STATE_READY
                else -> error(method.name)
            }
        } as Player
        val progress = withContext(Dispatchers.Main) {
            PlaybackProgress(player, prefs, metadata::get, { true }).also { it.checkpoint() }
        }
        val committing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = if (restoreProgress) BookListeningProgress.PREFS else MeloraSettings.PREFS
        context.commitAction = { name ->
            if (name != store) true else {
                committing.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val doc = JSONObject().apply {
            if (restoreProgress) put("playbackProgress", JSONObject().put(first.uid, 42_000L))
            else put("settings", JSONObject().put("showExitButton", false))
        }
        val recovery = async(Dispatchers.IO) { BackupManager.restore(context, doc.toString().encodeUtf8()) }
        try {
            assertTrue(committing.await(5, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) {
                currentItem = nextItem
                position = 0L
                progress.onPositionDiscontinuity(
                    Player.PositionInfo("first", 0, firstItem, "first", 0, 60_000L, 60_000L, -1, -1),
                    Player.PositionInfo("next", 1, nextItem, "next", 1, 0L, 0L, -1, -1),
                    Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                )
                progress.close()
            }
            assertFalse(prefs.getBoolean("completed:${first.uid}", false))
        } finally {
            release.countDown()
        }
        recovery.await()
        context.commitAction = null
        assertEquals(!restoreProgress, prefs.getBoolean("completed:${first.uid}", false))
        assertEquals(if (restoreProgress) 42_000L else 0L, prefs.getLong(first.uid, 0L))
    }

    @Test
    fun retainingFailedRuntimeRestoreReloadsTheKeptDiskBeforeAllowingWrites() = runBlocking<Unit> {
        failCommitAndRollback()
        context.commitAction = null
        val journal = restoreJournal
        val bytes = journal.walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(journal).path to it.readBytes().toList() }
        val retained = BackupRestoreTransaction.retain(context)
        assertNull(BackupRestoreTransaction.failure.value)
        assertEquals(bytes, retained.walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(retained).path to it.readBytes().toList() })
        // 文件回滚已完成，偏好回滚失败；保留继续必须显示实际保留的这份状态。
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        assertFalse(MeloraSettings.showExitButton.value)
        val saved = UserLibrary.createPlaylist("after-retention")
        BackupManager.recoverInterruptedRestore(context)
        UserLibrary.reloadAfterRestore()
        assertEquals(saved.id, UserLibrary.playlists.value.single().id)
        assertTrue(retained.isDirectory)
    }

    @Test
    fun retainingMemoryFirstCommitFailurePersistsEverySnapshotBeforeAllowingWrites() = runBlocking<Unit> {
        failCommitAndRollback(memoryFirstFailure = true)
        val settings = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE).all
        val scripts = context.getSharedPreferences(LxScriptStore.PREFS, Context.MODE_PRIVATE).all
        val progress = context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE).all
        assertEquals(true, settings[MeloraSettings.KEY_SHOW_EXIT])
        assertTrue("导入未提交时应保留原运行态", MeloraSettings.showExitButton.value)
        assertEquals(false, context.persistedPreferenceValues(MeloraSettings.PREFS)[MeloraSettings.KEY_SHOW_EXIT])
        assertTrue(scripts.containsKey("new.js"))
        assertFalse(context.persistedPreferenceValues(LxScriptStore.PREFS).containsKey("new.js"))
        assertEquals(42_000L, progress[PROGRESS_FIXTURE_UID])

        val journal = restoreJournal
        val commits = mutableListOf<String>()
        context.commitAction = { name ->
            assertNotNull(BackupRestoreTransaction.failure.value)
            assertTrue(journal.isDirectory)
            commits += name
            true
        }
        val retained = BackupRestoreTransaction.retain(context)
        context.commitAction = null
        assertEquals(transactionPreferences.toSet(), commits.toSet())
        assertNull(BackupRestoreTransaction.failure.value)
        assertEquals(settings, context.persistedPreferenceValues(MeloraSettings.PREFS))
        assertEquals(scripts, context.persistedPreferenceValues(LxScriptStore.PREFS))
        assertEquals(progress, context.persistedPreferenceValues(BookListeningProgress.PREFS))

        // 丢弃进程可读值后，只从故障模型已确认持久化的快照恢复。
        context.reloadPersistedPreferences()
        MeloraSettings.reloadAfterRestore()
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals(settings, context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE).all)
        assertEquals(scripts, context.getSharedPreferences(LxScriptStore.PREFS, Context.MODE_PRIVATE).all)
        assertEquals(progress, context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE).all)
        val saved = UserLibrary.createPlaylist("after-memory-first-retention")
        BackupManager.recoverInterruptedRestore(context)
        UserLibrary.reloadAfterRestore()
        assertEquals(saved.id, UserLibrary.playlists.value.single().id)
        assertTrue(retained.isDirectory)
    }

    @Test
    fun retentionCommitFailureKeepsJournalAndWritesBlockedForEveryPreferenceStore() = runBlocking<Unit> {
        for (failedName in transactionPreferences) {
            failCommitAndRollback(memoryFirstFailure = true)
            val journal = restoreJournal
            val bytes = journal.walkTopDown().filter(File::isFile)
                .associate { it.relativeTo(journal).path to it.readBytes().toList() }
            context.commitAction = { name -> name != failedName }
            val failure = runCatching { BackupRestoreTransaction.retain(context) }.exceptionOrNull()
            assertNotNull(failure)
            assertSame(failure, BackupRestoreTransaction.failure.value)
            assertTrue(File(journal, "ready").isFile)
            assertEquals(bytes, journal.walkTopDown().filter(File::isFile)
                .associate { it.relativeTo(journal).path to it.readBytes().toList() })
            assertFalse(context.filesDir.listFiles().orEmpty().any { it.name.startsWith("backup-restore-retained-") })
            assertTrue(runCatching { UserLibrary.createPlaylist("must-stay-blocked") }.isFailure)
            assertNotNull(BackupRestoreTransaction.failure.value)

            context.commitAction = null
            BackupManager.recoverInterruptedRestore(context)
            assertNull(BackupRestoreTransaction.failure.value)
            assertFalse(journal.exists())
        }
    }

    @Test
    fun retentionJournalRenameFailureDoesNotPublishBookProgress() = runBlocking<Unit> {
        failCommitAndRollback(memoryFirstFailure = true)
        val progress = BookListeningProgress
        val revision = progress.backupRevision
        val updates = progress.updates.value
        val localUpdates = progress.localUpdates.value
        val files = context.filesDir
        val journal = restoreJournal
        val marker = File(journal, "ready").readText()
        val commits = mutableListOf<String>()
        context.commitAction = { name -> commits += name; true }

        // 禁止在同一父目录重命名日志，偏好仍写入单独的测试偏好目录。
        assertTrue(files.setWritable(false, false))
        try {
            val error = assertThrows(IllegalStateException::class.java) { BackupRestoreTransaction.retain(context) }
            assertEquals("无法保留恢复快照，请释放存储空间后重试", error.message)
            assertEquals(transactionPreferences.toSet(), commits.toSet())
            assertEquals(42_000L, context.persistedPreferenceValues(progress.PREFS)[PROGRESS_FIXTURE_UID])
            assertSame(error, BackupRestoreTransaction.failure.value)
            assertEquals(marker, File(journal, "ready").readText())
            assertFalse(files.listFiles().orEmpty().any { it.name.startsWith("backup-restore-retained-") })
            assertEquals(revision, progress.backupRevision)
            assertEquals(updates, progress.updates.value)
            assertEquals(localUpdates, progress.localUpdates.value)
        } finally {
            context.commitAction = null
            assertTrue(files.setWritable(true))
        }

        val retained = BackupRestoreTransaction.retain(context)
        assertFalse(journal.exists())
        assertEquals(marker, File(retained, "ready").readText())
        assertNull(BackupRestoreTransaction.failure.value)
        assertEquals(revision + 1L, progress.backupRevision)
        assertEquals(updates + 1L, progress.updates.value)
        assertEquals(localUpdates + 1L, progress.localUpdates.value)
    }

    @Test
    fun cancellationAfterSettingsCommitRollsBackBeforeReturning() = runBlocking<Unit> {
        seedExistingData()
        val before = diskSnapshot()
        val uri = incoming()
        var cancelled = false
        val task = launch {
            val job = currentCoroutineContext()[Job]!!
            context.commitAction = { name ->
                if (name == MeloraSettings.PREFS) { context.commitAction = null; job.cancel() }
                true
            }
            try { BackupManager.import(context, uri) } catch (_: CancellationException) { cancelled = true }
        }
        task.join()
        assertTrue(cancelled)
        assertEquals(before, diskSnapshot())
        assertEquals("existing", UserLibrary.favorites.value.single().name)
    }

    @Test
    fun interruptedReadyJournalRecoversOriginalDataAndRecoveryIsIdempotent() {
        seedExistingData()
        val before = diskSnapshot()
        BackupRestoreTransaction.prepare(context)
        MeloraSettings.updateShowExit(false)
        UserLibrary.replaceFromBackup(library("partially-restored").toString())
        LxScriptStore(context).import("partial.js", "// partial source")
        BackupManager.recoverInterruptedRestore(context)
        MeloraSettings.reloadAfterRestore(); UserLibrary.reloadAfterRestore()
        assertEquals(before, diskSnapshot())
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        BackupManager.recoverInterruptedRestore(context)
        assertEquals(before, diskSnapshot())
    }

    @Test
    fun preUpgradeRestoreJournalWinsOverPartiallyMigratedDatabase() {
        seedExistingData()
        BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.LIBRARY))
        val journal = moveJournalToLegacyDirectory()
        LibraryDatabase.files.forEach { File(journal, it).delete() }
        File(journal, "user-library.json").writeText(library("before upgrade").toString())
        UserLibrary.replaceFromBackup(library("uncommitted").toString())

        bindLibraryDatabase(null).use {
            BackupRestoreTransaction.recover(context)
            UserLibrary.init(context)
            assertEquals("before upgrade", UserLibrary.favorites.value.single().name)
        }
        repeat(2) {
            UserLibrary.reloadAfterRestore()
            assertEquals("before upgrade", UserLibrary.favorites.value.single().name)
            assertTrue(physicalLibraryFile(File(context.filesDir, LibraryDatabase.NAME)).isFile)
            assertTrue(JSONObject(File(context.filesDir, "user-library.json").readText()).hasReadableLibraryCollections())
        }
    }

    @Test fun replayingLegacyJournalAfterDowngradeKeepsSqliteOnlyEdits() {
        val legacy = File(context.filesDir, "user-library.json")
        val original = library("original")
        legacy.writeText(original.toString())
        UserLibrary.reloadAfterRestore()
        UserLibrary.addSearchKeyword("sqlite only")
        BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.LIBRARY))
        val journal = moveJournalToLegacyDirectory()
        LibraryDatabase.files.forEach { File(journal, it).delete() }
        File(journal, legacy.name).writeText(library("legacy edit").toString())
        legacy.writeText(library("uncommitted").toString())
        BackupRestoreTransaction.recover(context)
        UserLibrary.reloadAfterRestore()
        assertEquals("legacy edit", UserLibrary.favorites.value.single().name)
        assertEquals(listOf("sqlite only"), UserLibrary.searchHistory.value)
    }

    @Test
    fun aDowngradedRestoreCannotReplaceThePendingSqliteJournal() {
        seedExistingData()
        val stores = setOf(BackupRestoreTransaction.Store.SETTINGS, BackupRestoreTransaction.Store.LIBRARY)
        BackupRestoreTransaction.prepare(context, stores)
        val legacy = File(context.filesDir, "backup-restore")
        assertTrue(legacy.mkdir())
        val preferences = JSONObject(File(restoreJournal, "preferences.json").readText())
        preferences.getJSONObject(MeloraSettings.PREFS)
            .put(MeloraSettings.KEY_SHOW_EXIT, JSONArray().put("boolean").put(false))
        File(legacy, "preferences.json").writeText(preferences.toString())
        File(legacy, "ready").writeText("""["SETTINGS"]""")
        MeloraSettings.updateShowExit(false)
        UserLibrary.replaceFromBackup(library("uncommitted").toString())

        BackupRestoreTransaction.recover(context)

        assertFalse(BackupRestoreTransaction.hasJournal(context))
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
    }

    @Test
    fun unreadableOrMissingStagedDatabasesKeepTheActiveLibraryAndReadyJournalUntilRetry() {
        seedExistingData()
        BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.LIBRARY))
        val journal = restoreJournal
        val staged = File(journal, LibraryDatabase.NAME)
        val saved = listOf(staged, libraryBackup(staged)).associateWith(File::readBytes)
        UserLibrary.replaceFromBackup(library("active").toString())
        val active = physicalLibraryFile(File(context.filesDir, LibraryDatabase.NAME))
        try {
            bindLibraryDatabase(null).use {
                for (missing in listOf(false, true)) {
                    saved.keys.forEach { slot ->
                        if (missing) assertTrue(slot.delete()) else slot.writeText("bad")
                    }
                    assertTrue(runCatching { BackupRestoreTransaction.recover(context) }.isFailure)
                    assertTrue(File(journal, "ready").exists())
                    val rows = LibraryDatabase.read(active).getJSONArray("favorites")
                    assertEquals("active", rows.getJSONObject(0).getString("name"))
                }
            }
        } finally {
            saved.forEach { (slot, bytes) -> slot.writeBytes(bytes) }
            BackupRestoreTransaction.recover(context)
        }
        assertEquals("existing", UserLibrary.favorites.value.single().name)
    }

    @Test
    fun legacyReadyJournalWithoutProgressStillRollsBackFinitePreferences() {
        seedExistingData()
        val prefs = context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
        prefs.replaceValues(mapOf(MeloraSettings.KEY_LYRICS_ALPHA to 0.5f))
        val before = diskSnapshot()
        BackupRestoreTransaction.prepare(context)
        val journal = moveJournalToLegacyDirectory()
        File(journal, "ready").writeText("1")
        val file = File(journal, "preferences.json")
        val snapshot = JSONObject(file.readText())
        snapshot.remove(BookListeningProgress.PREFS)
        snapshot.getJSONObject(MeloraSettings.PREFS)
            .put(MeloraSettings.KEY_LYRICS_ALPHA, JSONArray().put("float").put(0.5))
        file.writeText(snapshot.toString())

        writeRestoreCandidate()
        BackupRestoreTransaction.recover(context)
        assertEquals(before, diskSnapshot())
        assertEquals(0.5f, prefs.getFloat(MeloraSettings.KEY_LYRICS_ALPHA, 1f), 0f)
    }

    @Test
    fun malformedRecoveryJsonNeverChangesLiveDataOnRepeatedAttempts() = assertBlockedRecovery { journal ->
        File(journal, "preferences.json").writeText("{broken-json")
    }

    @Test
    fun missingRecoveryPreferencesNeverChangesLiveData() = assertBlockedRecovery { journal ->
        assertTrue(File(journal, "preferences.json").delete())
    }

    @Test
    fun malformedSecondPreferenceIsRejectedBeforeAnyRollbackWrite() = assertBlockedRecovery { journal ->
        val file = File(journal, "preferences.json")
        val preferences = JSONObject(file.readText())
        preferences.getJSONObject(LxScriptStore.PREFS).put("broken", JSONArray().put("unknown-type").put(1))
        file.writeText(preferences.toString())
    }

    @Test
    fun emptyCommitMarkerLeftByAFailedWriteDoesNotSuppressRollback() {
        seedExistingData()
        val before = diskSnapshot()
        val failure = runCatching {
            BackupRestoreTransaction.run(context, {}) {
                writeRestoreCandidate()
                // 模拟最终标记已创建，但第一个字节写入失败；覆盖旧版本遗留日志。
                File(restoreJournal, "committed").writeText("")
                throw IOException("commit marker write failed")
            }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(before, diskSnapshot())
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        assertNull(BackupRestoreTransaction.failure.value)
    }

    @Test
    fun stagedCommitPublicationFailureRollsBackEveryStore() {
        seedExistingData()
        val before = diskSnapshot()
        val failure = runCatching {
            BackupRestoreTransaction.run(context, {}) {
                writeRestoreCandidate()
                // 真实文件故障：提交暂存路径不可作为文件打开。
                assertTrue(File(restoreJournal, "committed.tmp").mkdir())
            }
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(before, diskSnapshot())
        assertTrue(MeloraSettings.showExitButton.value)
        assertEquals("existing", UserLibrary.favorites.value.single().name)
        assertNull(BackupRestoreTransaction.failure.value)
    }

    @Test
    fun markerFailureWithMemoryFirstRollbackFailureCannotEraseALaterAcceptedSave() {
        seedExistingData()
        context.emulateMemoryFirstCommitFailures()
        val failure = runCatching {
            BackupRestoreTransaction.run(context, {}) {
                writeRestoreCandidate()
                assertTrue(File(restoreJournal, "committed.tmp").mkdir())
                context.commitAction = { name -> name != MeloraSettings.PREFS }
            }
        }.exceptionOrNull()

        assertNotNull(failure)
        assertNotNull(BackupRestoreTransaction.failure.value)
        assertTrue(File(restoreJournal, "ready").isFile)
        // commit=false 已把旧值写入可读内存，但模拟持久化仍是候选 false。
        assertEquals(true, context.getSharedPreferences(MeloraSettings.PREFS, 0)
            .getBoolean(MeloraSettings.KEY_SHOW_EXIT, false))
        assertEquals(false, context.persistedPreferenceValues(MeloraSettings.PREFS)[MeloraSettings.KEY_SHOW_EXIT])
        assertTrue(runCatching { UserLibrary.createPlaylist("blocked-marker-save") }.isFailure)
        MeloraSettings.updateShowExit(false)

        context.commitAction = null
        assertTrue(runCatching { UserLibrary.createPlaylist("still-needs-marker-retry") }.isFailure)
        assertNotNull(BackupRestoreTransaction.failure.value)
        BackupManager.recoverInterruptedRestore(context)
        val accepted = UserLibrary.createPlaylist("accepted-after-marker-recovery")
        assertNull(BackupRestoreTransaction.failure.value)
        assertEquals(true, context.persistedPreferenceValues(MeloraSettings.PREFS)[MeloraSettings.KEY_SHOW_EXIT])
        BackupManager.recoverInterruptedRestore(context)
        UserLibrary.reloadAfterRestore()
        assertEquals(listOf(accepted.id), UserLibrary.playlists.value.map { it.id })
        assertEquals("existing", UserLibrary.favorites.value.single().name)
    }

    private fun writeRestoreCandidate() {
        MeloraSettings.updateShowExit(false)
        UserLibrary.replaceFromBackup(library("candidate").toString())
        LxScriptStore(context).import("candidate.js", "// candidate source")
    }

    @Test
    fun committedCleanupFailureCannotRollbackABusinessSaveAcceptedLater() {
        seedExistingData()
        BackupRestoreTransaction.prepare(context)
        writeRestoreCandidate()
        val journal = restoreJournal
        File(journal, "committed").writeText("1")
        assertTrue(journal.setWritable(false, false))
        try {
            BackupManager.recoverInterruptedRestore(context)
            assertFalse(journal.exists())
            val accepted = UserLibrary.createPlaylist("accepted-after-commit")
            BackupManager.recoverInterruptedRestore(context)
            UserLibrary.reloadAfterRestore()
            assertEquals(listOf(accepted.id), UserLibrary.playlists.value.map { it.id })
            assertEquals("candidate", UserLibrary.favorites.value.single().name)
        } finally {
            journal.setWritable(true, false)
            context.filesDir.listFiles { file -> file.name.startsWith("backup-restore-cleanup-") }
                ?.forEach { it.setWritable(true, false); it.deleteRecursively() }
        }
    }

    @Test
    fun committedJournalDoesNotNeedAnIntactRollbackSnapshot() {
        seedExistingData()
        val before = diskSnapshot()
        BackupRestoreTransaction.prepare(context)
        val journal = restoreJournal
        File(journal, "preferences.json").writeText("broken")
        File(journal, "committed").writeText("1")
        BackupManager.recoverInterruptedRestore(context)
        assertEquals(before, diskSnapshot())
    }

    @Test
    fun repairedJournalCanRetryOriginalRollbackWithoutLosingTheSnapshot() {
        seedExistingData()
        val before = diskSnapshot()
        BackupRestoreTransaction.prepare(context)
        val preferences = File(restoreJournal, "preferences.json")
        val original = preferences.readBytes()
        preferences.writeText("broken")
        MeloraSettings.updateShowExit(false)
        UserLibrary.replaceFromBackup(library("partial").toString())
        assertTrue(runCatching { BackupManager.recoverInterruptedRestore(context) }.isFailure)
        preferences.writeBytes(original)
        BackupManager.recoverInterruptedRestore(context)
        assertEquals(before, diskSnapshot())
        BackupManager.recoverInterruptedRestore(context)
        assertEquals(before, diskSnapshot())
    }

    @Test
    fun explicitRetentionKeepsEveryJournalByteAndAllowsFutureRestore() {
        seedExistingData()
        BackupRestoreTransaction.prepare(context)
        val journal = restoreJournal
        File(journal, "preferences.json").writeText("{broken-json")
        UserLibrary.replaceFromBackup(library("current").toString())
        val retainedBytes = journal.walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(journal).path to it.readBytes().toList() }
        val retained = BackupRestoreTransaction.retain(context)
        assertFalse(journal.exists())
        assertEquals(retainedBytes, retained.walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(retained).path to it.readBytes().toList() })
        BackupManager.recoverInterruptedRestore(context)
        assertEquals("current", UserLibrary.favorites.value.single().name)
        BackupRestoreTransaction.run(context, {}) { MeloraSettings.updateShowExit(false) }
        assertFalse(MeloraSettings.showExitButton.value)
        assertEquals(retainedBytes, retained.walkTopDown().filter(File::isFile)
            .associate { it.relativeTo(retained).path to it.readBytes().toList() })
    }

    private fun moveJournalToLegacyDirectory() = File(context.filesDir, "backup-restore").also { legacy ->
        assertTrue(restoreJournal.renameTo(legacy))
    }

    private data class DesktopLyricSnapshot(
        val enabled: Boolean,
        val locked: Boolean,
        val singleLine: Boolean,
        val fontSize: Float,
        val maxLines: Float,
        val alpha: Float,
        val horizontalAlignment: Int,
        val verticalAlignment: Int,
        val position: DesktopLyricPosition,
        val colorIndex: Int,
        val background: Boolean,
        val notificationLyrics: Boolean,
    )

    private fun desktopLyricSnapshot() = DesktopLyricSnapshot(
        enabled = MeloraSettings.showDesktopLyrics.value,
        locked = MeloraSettings.lockLyrics.value,
        singleLine = MeloraSettings.singleLineLyric.value,
        fontSize = MeloraSettings.lyricFontSize.value,
        maxLines = MeloraSettings.lyricMaxLines.value,
        alpha = MeloraSettings.lyricAlpha.value,
        horizontalAlignment = MeloraSettings.lyricHAlign.value,
        verticalAlignment = MeloraSettings.lyricVAlign.value,
        position = MeloraSettings.desktopLyricPosition.value,
        colorIndex = MeloraSettings.lyricColorIndex.value,
        background = MeloraSettings.lyricBackground.value,
        notificationLyrics = MeloraSettings.notificationLyrics.value,
    )

    private fun assertBlockedRecovery(corrupt: (File) -> Unit) {
        seedExistingData()
        BackupRestoreTransaction.prepare(context)
        // 让当前状态与原始快照不同，才能发现回滚是否在校验失败前就覆盖了数据。
        MeloraSettings.updateShowExit(false)
        UserLibrary.replaceFromBackup(library("current").toString())
        LxScriptStore(context).import("current.js", "// keep current source")
        val journal = restoreJournal
        corrupt(journal)
        val before = diskSnapshot()
        try {
            repeat(2) {
                assertTrue(runCatching { BackupManager.recoverInterruptedRestore(context) }.isFailure)
                assertEquals(before, diskSnapshot())
                assertFalse(MeloraSettings.showExitButton.value)
                assertEquals("current", UserLibrary.favorites.value.single().name)
            }
        } finally {
            // 只清理测试沙箱，避免故意损坏的日志影响下一个用例的@Before。
            journal.deleteRecursively()
        }
    }

    @Test
    fun bluetoothLyricsSurviveReloadAndRoundTripsAndOlderBackupsLeaveThemAlone() = runBlocking<Unit> {
        for (enabled in listOf(true, false)) {
            MeloraSettings.updateBluetoothLyrics(enabled)
            MeloraSettings.bluetoothLyrics.value = !enabled
            MeloraSettings.reloadAfterRestore()
            assertEquals(enabled, MeloraSettings.bluetoothLyrics.value)
            withLocalBackup { backup ->
                MeloraSettings.updateBluetoothLyrics(!enabled)
                val _ = BackupManager.import(context, backup).getOrThrow()
                assertEquals(enabled, MeloraSettings.bluetoothLyrics.value)
            }
        }
        MeloraSettings.updateBluetoothLyrics(true)
        val older = document("before-bluetooth-lyrics.json")
        File(older.path!!).writeText("""{"settings":{"notificationLyrics":false}}""")
        val _ = BackupManager.import(context, older).getOrThrow()
        assertTrue(MeloraSettings.bluetoothLyrics.value)
        assertFalse(MeloraSettings.notificationLyrics.value)
    }

    @Test
    fun unknownFieldsAreIgnoredAndOtherSettingsStillRestore() = runBlocking<Unit> {
        MeloraSettings.updateEInkMode(true)
        val uri = document("legacy.json")
        File(uri.path!!).writeText(JSONObject().put("settings", JSONObject()
            .put("followSystemTheme", "FaLsE").put("playQuality", "flac")
            .put("unknownObjectSetting", JSONObject()).put("unknownArraySetting", JSONArray())
            .put("lyricWindowPercent", "not-a-number").put("lyricFontSize", 24f)
            .put("showExitButton", false).put("dataChannel", "app")
            .put("localFolders", JSONArray().put("content://missing/tree/music"))
            .put("downloadPath", "content://missing/tree/downloads")).toString())
        val result = BackupManager.import(context, uri).getOrThrow()
        assertTrue(MeloraSettings.eInkMode.value)
        assertEquals(ThemeMode.Light, MeloraSettings.themeMode.value)
        assertEquals("flac", MeloraSettings.playQualityWifi.value)
        assertEquals(24f, MeloraSettings.lyricFontSize.value, 0f)
        assertFalse(MeloraSettings.showExitButton.value)
        assertFalse(BackupSettings.collect().has("lyricWindowPercent"))
        assertFalse(BackupSettings.collect().has("dataChannel"))
        assertTrue(MeloraSettings.localFolders.value.isEmpty())
        assertEquals(MeloraSettings.DEFAULT_DOWNLOAD_PATH, MeloraSettings.downloadPath.value)
        assertTrue(result.contains("授权"))
    }

    @Test
    fun recoveryExportFailureRestoresDestinationAndKeepsTheSourceForRetry() = runBlocking<Unit> {
        val authority = InstrumentationRegistry.getInstrumentation().context.packageName + ".backup-fixture"
        val uri = Uri.parse("content://$authority/backup/fail-once.json")
        context.contentResolver.call(uri, "reset", null, null)
        val previous = "{\"keep\":\"previous backup\"}"
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(previous.toByteArray()) }
        context.contentResolver.call(uri, "failNextWrite", null, null)
        val saved = File(context.filesDir, "backup-export-recovery-legacy.json").apply { writeText(previous + "\n") }
        BackupManager.recoverInterruptedRestore(context)
        assertTrue(BackupManager.saveExportRecovery(context, uri).isFailure)
        assertTrue(saved.exists())
        assertEquals(previous, context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        val _ = BackupManager.saveExportRecovery(context, uri).getOrThrow()
        assertEquals(previous + "\n", context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        assertFalse(saved.exists())
        context.contentResolver.call(uri, "reset", null, null)
    }

    @Test
    fun permanentlyFailingProviderKeepsTheOnlyOriginalCopyInPrivateStorage() = runBlocking<Unit> {
        val authority = InstrumentationRegistry.getInstrumentation().context.packageName + ".backup-fixture"
        val uri = Uri.parse("content://$authority/backup/fail-both.json")
        context.contentResolver.call(uri, "reset", null, null)
        val original = "{\"original\":\"do not lose\"}"
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(original.toByteArray()) }
        context.contentResolver.call(uri, "failBothWrites", null, null)
        val source = File(context.filesDir, "backup-export-recovery-legacy.json").apply {
            writeText("original from an older installation")
            assertTrue(setLastModified(1_000L))
        }
        val failure = BackupManager.saveExportRecovery(context, uri).exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("副本已保留"))
        val saved = context.filesDir.listFiles()!!.single { it.name.startsWith("backup-export-recovery-") && it != source }
        assertEquals(original, saved.readText())
        BackupManager.recoverInterruptedRestore(context) // 重启后仍发现待取回副本。
        assertTrue(BackupManager.hasExportRecovery.value)
        val first = document("saved-legacy.json")
        val _ = BackupManager.saveExportRecovery(context, first).getOrThrow()
        assertEquals("original from an older installation", File(first.path!!).readText())
        assertTrue(BackupManager.hasExportRecovery.value)
        val recovered = document("saved-original.json")
        val _ = BackupManager.saveExportRecovery(context, recovered).getOrThrow()
        assertEquals(original, File(recovered.path!!).readText())
        assertFalse(saved.exists())
        assertFalse(BackupManager.hasExportRecovery.value)
        context.contentResolver.call(uri, "reset", null, null)
    }

    @Test
    fun failedBackupDirectorySaveRestoresPreferencesAndOnlyReleasesNewGrants() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val tree = DocumentsContract.buildTreeDocumentUri("${instrumentation.context.packageName}.download-fixture", "root")
        val resolver = context.contentResolver
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val name = "melora-backup-schedule"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        DownloadFixtureProvider.grantTree(instrumentation, true)
        resolver.takePersistableUriPermission(tree, read)
        try {
            val original = prefs.all
            context.emulateMemoryFirstCommitFailures()
            context.commitAction = { it != name }
            repeat(2) {
                val error = requireNotNull(runCatching { BackupSchedule.chooseDirectory(context, tree) }.exceptionOrNull())
                assertEquals("无法保存备份设置", error.message)
                assertNotNull("二次写盘失败应保留原因", error.cause)
                assertEquals(original, prefs.all)
                val grant = resolver.persistedUriPermissions.single { it.uri == tree }
                assertTrue(grant.isReadPermission)
                assertFalse(grant.isWritePermission)
            }
            context.commitAction = null
            assertEquals(tree, BackupSchedule.chooseDirectory(context, tree).directory)
            assertEquals(tree.toString(), prefs.getString("directory", null))
        } finally {
            context.commitAction = null
            resolver.releasePersistableUriPermission(tree, read or write)
            prefs.edit().clear().commit()
            BackupSchedule.load(context)
        }
    }

    private suspend fun withLocalBackup(verify: suspend (Uri) -> Unit) = withBackupTree { tree ->
        val snapshot = BackupManager.snapshot(context)
        LocalBackup.write(context, tree, snapshot, keepLatest = false)
        verify(DocumentsContract.buildDocumentUriUsingTree(tree, snapshot.id.localName))
    }

    private suspend fun withBackupTree(verify: suspend (Uri) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val tree = DocumentsContract.buildTreeDocumentUri("${instrumentation.context.packageName}.download-fixture", "root")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        DownloadFixtureProvider.grantTree(instrumentation, true)
        context.contentResolver.takePersistableUriPermission(tree, flags)
        try {
            verify(tree)
        } finally {
            context.contentResolver.call(tree, "reset", null, null)
            context.contentResolver.releasePersistableUriPermission(tree, flags)
        }
    }

    private fun seedExistingData() {
        MeloraSettings.updateShowExit(true)
        UserLibrary.replaceFromBackup(library("existing").toString())
        LxScriptStore(context).import("existing.js", "// existing test source")
        assertTrue(context.getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE)
            .edit().putLong(PROGRESS_FIXTURE_UID, 19_000L).commit())
    }
    private fun incoming(): Uri = document("incoming.json").also { uri ->
        File(uri.path!!).writeText(JSONObject().put("version", 1)
            .put("settings", JSONObject().put("showExitButton", false))
            .put("library", library("incoming"))
            .put("playbackProgress", JSONObject().put(PROGRESS_FIXTURE_UID, 42_000L))
            .put("scripts", JSONArray().put(JSONObject().put("fileName", "new.js").put("code", "// new test source").put("enabled", false)))
            .toString())
    }
    private fun library(name: String) = JSONObject().put("favorites", JSONArray().put(
        JSONObject().put("source", "kw").put("songmid", "test-id").put("name", name)))
    private fun document(name: String): Uri = Uri.fromFile(File(context.cacheDir, name).apply { createNewFile() })
    private fun diskSnapshot(): Map<String, String> = buildMap {
        context.filesDir.walkTopDown().filter { it.isFile }.forEach { put(it.relativeTo(context.filesDir).path, it.readBytes().toByteString().sha256().hex()) }
        for (name in transactionPreferences) {
            put("prefs:$name", context.getSharedPreferences(name, Context.MODE_PRIVATE).all.toSortedMap().toString())
        }
    }

    private class BackupContext(base: Context) : ContextWrapper(base) {
        private val root = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "isolated-backup-").toFile()
        var commitAction: ((String) -> Boolean)? = null
        private var memoryFirstCommitFailure = false
        private val persistedPreferences = mutableMapOf<String, Map<String, *>>()

        fun emulateMemoryFirstCommitFailures() {
            memoryFirstCommitFailure = true
            for (name in transactionPreferences) {
                persistedPreferences[name] = super.getSharedPreferences("${root.name}.$name", Context.MODE_PRIVATE).all
            }
        }

        fun persistedPreferenceValues(name: String): Map<String, *> = persistedPreferences.getValue(name)

        fun reloadPersistedPreferences() {
            for ((name, values) in persistedPreferences) {
                super.getSharedPreferences("${root.name}.$name", Context.MODE_PRIVATE)
                    .replaceValues(values, clear = true)
            }
        }

        fun resetPreferenceFailureModel() {
            memoryFirstCommitFailure = false
            persistedPreferences.clear()
        }

        fun cleanup() {
            commitAction = null
            resetPreferenceFailureModel()
            root.deleteRecursively()
            for (name in fixturePreferences) {
                super.deleteSharedPreferences("${root.name}.$name")
            }
        }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(root, "no-backup").apply { mkdirs() }
        override fun startService(service: Intent): ComponentName? = service.component
        override fun startForegroundService(service: Intent): ComponentName? = service.component
        override fun stopService(name: Intent): Boolean = true
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences("${root.name}.$name", mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor {
                    val editor = real.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun commit(): Boolean {
                            val persist = commitAction?.invoke(name) != false
                            if (!persist && !memoryFirstCommitFailure) return false
                            // real 承载可读内存；失败时更新它，但不推进模型的持久化快照。
                            val committed = editor.commit()
                            if (committed && persist && memoryFirstCommitFailure) persistedPreferences[name] = real.all
                            return persist && committed
                        }

                        override fun apply() {
                            editor.apply()
                            if (memoryFirstCommitFailure) persistedPreferences[name] = real.all
                        }
                    }
                }
            }
        }
    }
}
