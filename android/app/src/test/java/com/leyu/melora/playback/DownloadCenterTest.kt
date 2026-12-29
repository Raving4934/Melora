package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.local.LocalSong
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCenterTest {
    private val fileField = DownloadCenter.javaClass.getDeclaredField("file").apply { isAccessible = true }

    @Test
    fun validEmptyPrimaryDoesNotRestorePreviousRecords() = withRestartableStorage { storage, restart ->
        storage.writeText("[]")
        storage.resolveSibling("${storage.name}.bak").writeText(JSONArray(listOf(recordJson(songJson(null)))).toString())

        restart()

        assertTrue(DownloadCenter.records.value.isEmpty())
    }

    @Test
    fun oldChapterTasksKeepEveryFileAndNeverExposeTheAliasAsMusic() = withRestartableStorage { storage, restart ->
        fun chapter(album: String, mid: String = "123") = OnlineSong(songJson(null).put("isBookChapter", true)
            .put("songmid", mid).put("albumId", album))
        val first = chapter("11")
        val alias = chapter("11", "MUSIC_123")
        val second = chapter("22")
        val entries = listOf("book:kw_123" to first, alias.uid to alias, second.uid to second, "custom" to second)
        storage.writeText(JSONArray(entries.mapIndexed { i, (id, song) ->
            recordJson(song.raw).put("id", id).put("savedUri", "content://fixture/$i")
        }).toString())
        repeat(2) {
            restart()
            val rows = DownloadCenter.records.value
            assertEquals(4, rows.map { it.id }.toSet().size)
            assertEquals(entries.indices.map { "content://fixture/$it" }, rows.map { it.savedUri })
            assertEquals("content://fixture/0", DownloadCenter.saved(alias.audioUid)?.savedUri)
            assertEquals("content://fixture/2", DownloadCenter.saved(second.audioUid)?.savedUri)
            assertEquals("content://fixture/3", DownloadCenter.saved("custom")?.savedUri)
            assertNull(DownloadCenter.saved("kw_123"))
            assertNull(DownloadCenter.saved("kw_MUSIC_123"))
            storage.writeText(JSONArray(rows.map(DownloadCenter::recordToJson)).toString())
        }
    }

    @Test
    fun missingOrCorruptPrimaryRecoversPausedBatchAndLegacySavedResource() = withRestartableStorage { storage, restart ->
        val pendingIds = (0 until 205).map { "kw_batch-$it" }
        val legacy = JSONArray().apply {
            pendingIds.forEach { id ->
                put(recordJson(songJson(null).put("songmid", id.removePrefix("kw_")))
                    .put("id", id).put("status", "Downloading").put("percent", 70))
            }
            put(recordJson(songJson("https://img.example/old.jpg")))
        }
        storage.resolveSibling("${storage.name}.bak").writeText(legacy.toString())

        repeat(2) { attempt ->
            if (attempt == 1) storage.writeText("{")
            restart()

            val records = DownloadCenter.records.value
            assertEquals(pendingIds, records.dropLast(1).map { it.id })
            assertTrue(records.dropLast(1).all { it.status == DownloadCenter.Status.Paused && it.percent == 0 })
            assertEquals("测试歌曲.flac", DownloadCenter.saved("kw_123")?.fileName)
            assertEquals("https://img.example/old.jpg", DownloadCenter.saved("kw_123")?.img)
        }
    }

    @Test
    fun failedPublicationAfterRecoveryKeepsLastValidSnapshotForRetry() = withRestartableStorage { storage, restart ->
        val song = OnlineSong(songJson(null))
        val backup = storage.resolveSibling("${storage.name}.bak")
        val interrupted = recordJson(song.raw).put("status", "Downloading")
        val previous = JSONArray(listOf(interrupted)).toString()
        backup.writeText(previous)
        storage.writeText("{")
        // 在真实暂存写入和备份轮换之后，阻止最终替换主文件。
        val blockedPublication = object : File(storage.path) {
            override fun toPath(): Path = throw IOException("模拟下载记录替换失败")
        }
        restart()
        fileField.set(DownloadCenter, blockedPublication)

        assertEquals(DownloadCenter.Status.Paused, DownloadCenter.records.value.single().status)
        assertFalse(DownloadCenter.start(song, "重试下载"))
        assertEquals("{", storage.readText())
        assertEquals(previous, backup.readText())

        restart()
        assertEquals(DownloadCenter.Status.Paused, DownloadCenter.records.value.single().status)
        assertTrue(DownloadCenter.start(song, "重试下载"))
        val published = storage.readText()
        assertEquals(previous, backup.readText())
        assertTrue(DownloadCenter.paused(song.uid))
        assertEquals(published, backup.readText())
        restart()
        assertEquals("已暂停", DownloadCenter.records.value.single().detail)
    }

    @Test
    fun sameNumberChapterAndMusicDoNotInheritEachOthersSavedFile() {
        val music = OnlineSong(songJson(null))
        val chapter = OnlineSong(songJson(null).put("isBookChapter", true))
        assertEquals(listOf(music, chapter), distinctDownloadSongs(listOf(music, chapter, music)))
        for ((first, second) in listOf(music to chapter, chapter to music)) {
            withRestartableStorage { storage, restart ->
                // 旧版下载记录的任务 ID 是原 UID。
                storage.writeText(JSONArray().put(recordJson(first.raw)).toString())
                restart()
                val savedId = UiTrack.fromOnline(first).audioUid
                assertNotNull(DownloadCenter.saved(savedId))
                assertTrue(DownloadCenter.start(second, "准备下载"))
                assertNull(DownloadCenter.saved(second.audioUid))
                DownloadCenter.failed(second.audioUid, "网络中断")
                restart()
                assertNull(DownloadCenter.saved(UiTrack.fromOnline(second).audioUid))
                assertEquals("测试歌曲.flac", DownloadCenter.saved(savedId)?.fileName)
                assertEquals(2, DownloadCenter.records.value.size)
            }
        }
    }

    @Test
    fun repeatedPreparationDoesNotWriteOrReorderAnotherActiveTask() = withRestartableStorage { storage, _ ->
        val song = OnlineSong(songJson(null))
        val other = OnlineSong(songJson(null).put("songmid", "another"))
        assertTrue(DownloadCenter.start(song, "等待下载…"))
        assertTrue(DownloadCenter.start(song, "准备下载…"))
        assertTrue(DownloadCenter.start(other, "等待下载…"))
        val previous = DownloadCenter.records.value
        val saved = storage.readText()
        val backup = storage.resolveSibling("${storage.name}.bak").readText()
        assertTrue(storage.resolveSibling("${storage.name}.tmp").mkdir())

        assertTrue(DownloadCenter.start(song, "准备下载…"))
        assertSame(previous, DownloadCenter.records.value)
        assertEquals(saved, storage.readText())
        assertEquals(backup, storage.resolveSibling("${storage.name}.bak").readText())
    }

    @Test
    fun artworkBatchUsesLatestTaskStateAndDoesNotReappearAfterReplacement() = withRestartableStorage { storage, _ ->
        val first = OnlineSong(songJson(null).put("songmid", "artwork-first"))
        val second = OnlineSong(songJson(null).put("songmid", "artwork-second"))
        val removed = OnlineSong(songJson(null).put("songmid", "artwork-deleted"))
        val replacement = OnlineSong(songJson(null).put("songmid", "artwork-replacement"))
        val firstUrl = "https://example.test/first.jpg"
        val secondUrl = "https://example.test/second.jpg"
        val reusedId = "artwork-reused-task"
        val artworkLock = DownloadCenter.javaClass.getDeclaredField("artworkLock").apply { isAccessible = true }
            .get(DownloadCenter)!!
        val (beforeArtwork, finishedBeforeArtwork) = synchronized(artworkLock) {
            assertTrue(DownloadCenter.start(first, "正在下载"))
            assertTrue(DownloadCenter.start(second, "正在下载"))
            assertTrue(DownloadCenter.start(removed, "正在下载", id = reusedId))

            DownloadCenter.updateArtwork(first.audioUid, first, firstUrl)
            DownloadCenter.updateArtwork(second.audioUid, second, secondUrl)
            DownloadCenter.updateArtwork(reusedId, removed, "https://example.test/deleted.jpg")
            assertTrue(DownloadCenter.done(first.audioUid, "完成", fileName = "first.wav"))
            assertTrue(DownloadCenter.paused(second.audioUid))
            assertTrue(DownloadCenter.remove(reusedId))
            assertTrue(DownloadCenter.start(replacement, "新任务", id = reusedId))
            storage.readText() to requireNotNull(DownloadCenter.saved(first.audioUid))
        }

        val applied = runBlocking {
            withTimeout(5_000) { DownloadCenter.records.first { records -> records.count { it.img != null } >= 2 } }
        }.associateBy(DownloadCenter.Record::id)
        val finished = applied.getValue(first.audioUid)
        assertEquals(DownloadCenter.Status.Done, finished.status)
        assertEquals("first.wav", finished.fileName)
        assertEquals(firstUrl, finished.img)
        val paused = applied.getValue(second.audioUid)
        assertEquals(DownloadCenter.Status.Paused, paused.status)
        assertEquals(secondUrl, paused.img)
        assertEquals(replacement.audioUid, applied.getValue(reusedId).song?.audioUid)
        assertNull(applied.getValue(reusedId).img)
        assertEquals(beforeArtwork, storage.resolveSibling("${storage.name}.bak").readText())
        assertTrue(storage.readText().contains(firstUrl))
        assertTrue(storage.readText().contains(secondUrl))
        assertFalse(storage.readText().contains("deleted.jpg"))

        assertTrue(DownloadCenter.failed(first.audioUid, "文件暂时不可读", expectedSaved = finishedBeforeArtwork))
        assertEquals(finished.copy(status = DownloadCenter.Status.Failed, percent = 0, detail = "文件暂时不可读"),
            DownloadCenter.saved(first.audioUid)?.copy(updatedAt = finished.updatedAt))
    }

    @Test
    fun failedDoneCommitKeepsPreviousRecordAcrossRestartAndCanBeRetried() = withRestartableStorage { storage, _ ->
        val directory = storage.parentFile
        val id = "download-record-commit-test"
        val song = OnlineSong(songJson(null).put("songmid", id))
        val oldAudio = File(directory, "old.flac").apply { writeText("old audio") }
        val newAudio = File(directory, "new.flac").apply { writeText("new audio") }
        val oldUri = "file://${oldAudio.absolutePath}"
        val newUri = "file://${newAudio.absolutePath}"
        DownloadCenter.start(song, "旧文件", id = id)
        DownloadCenter.done(id, "旧文件完成", oldAudio.name, oldUri)
        DownloadCenter.start(song, "升级中", id = id)
        val inFlight = DownloadCenter.records.value.single { it.id == id }
        val durableInFlight = storage.readText()

        val blockedParent = File(directory, "not-a-directory").apply { writeText("block") }
        fileField.set(DownloadCenter, File(blockedParent, storage.name))
        assertFalse("persistence failure must reach the caller without crashing UI",
            DownloadCenter.done(id, "新文件完成", newAudio.name, newUri))
        assertEquals("failed commit must not publish Done", inFlight, DownloadCenter.records.value.single())
        assertEquals("failed commit must preserve the previous durable record", durableInFlight, storage.readText())
        assertTrue("the old audio remains intact", oldAudio.isFile)
        assertTrue("the caller still owns the new file until its rollback completes", newAudio.isFile)

        val persisted = JSONArray(storage.readText()).getJSONObject(0)
        val afterRestart = DownloadCenter.restoreInterrupted(DownloadCenter.recordFromJson(persisted)!!)
        assertEquals(DownloadCenter.Status.Paused, afterRestart.status)
        assertEquals(oldUri, afterRestart.savedUri)

        assertFalse(DownloadCenter.failed(id, "磁盘不可写"))
        assertEquals(DownloadCenter.Status.Failed, DownloadCenter.records.value.single().status)
        assertEquals("失败反馈不能丢失之前的资源", oldUri, DownloadCenter.saved(id)?.savedUri)
        fileField.set(DownloadCenter, storage)
        assertTrue(DownloadCenter.done(id, "新文件完成", newAudio.name, newUri))
        assertTrue(DownloadCenter.done(id, "新文件完成", newAudio.name, newUri))
        assertEquals(1, DownloadCenter.records.value.count { it.id == id })
        assertEquals(newUri, DownloadCenter.saved(id)?.savedUri)
        assertEquals(newUri, DownloadCenter.recordFromJson(JSONArray(storage.readText()).getJSONObject(0))?.savedUri)
        assertTrue("replacing the record must not delete the old audio", oldAudio.isFile)
    }

    @Test
    fun recordRemovalAndClearOnlyPublishAfterPersistence() = withRestartableStorage { storage, _ ->
        val directory = storage.parentFile
        val finished = OnlineSong(songJson(null).put("songmid", "delete-finished"))
        val paused = OnlineSong(songJson(null).put("songmid", "delete-paused"))
        DownloadCenter.start(finished, "test")
        DownloadCenter.done(finished.uid, "saved", "old.mp3", "file:///fixture/old.mp3")
        DownloadCenter.start(paused, "test")
        DownloadCenter.paused(paused.uid)
        val before = DownloadCenter.records.value
        val durable = storage.readText()
        val saved = requireNotNull(DownloadCenter.saved(finished.uid))
        val blockedParent = File(directory, "blocked").apply { writeText("not a directory") }
        fileField.set(DownloadCenter, File(blockedParent, storage.name))

        for (remove in listOf<() -> Boolean>(
            { DownloadCenter.remove(finished.uid) },
            { DownloadCenter.removeDeletedResource(saved) },
            { DownloadCenter.clearFinished() },
        )) {
            assertFalse(remove())
            assertEquals("未落盘不能让记录暂时消失", before, DownloadCenter.records.value)
            assertEquals(durable, storage.readText())
        }
        fileField.set(DownloadCenter, storage)
        assertTrue(DownloadCenter.clearFinished())
        assertEquals(listOf(paused.uid), DownloadCenter.records.value.map { it.id })
        assertEquals(paused.uid, JSONArray(storage.readText()).getJSONObject(0).getString("id"))
        assertTrue("重复移除保持幂等", DownloadCenter.remove(finished.uid))
    }

    @Test fun upgradeIntentSurvivesPauseAndJsonRoundTrip() {
        val local = LocalSong("fixture", "file:///fixture/audio.flac", "Fixture", "Artist", "Album",
            1000, 1000, "audio/flac", 44100, -1, 0, 0, folder = "/fixture", bitDepth = 16)
        val taskId = "upgrade-record-test"
        try {
            DownloadCenter.start(OnlineSong(songJson(null)), "下载", id = taskId, upgradeFrom = local)
            DownloadCenter.paused(taskId)
            val record = DownloadCenter.records.value.first { it.id == taskId }
            val restored = DownloadCenter.recordFromJson(DownloadCenter.recordToJson(record))!!
            assertEquals(taskId, restored.id)
            assertEquals(local, restored.upgradeFrom)
            assertEquals(DownloadCenter.Status.Paused, restored.status)
            DownloadCenter.start(OnlineSong(songJson(null)), "普通下载", id = taskId)
            assertNull(DownloadCenter.records.value.first { it.id == taskId }.upgradeFrom)
        } finally { DownloadCenter.remove(taskId) }
    }

    @Test fun rejectedUpgradeAndCancellationKeepRecoveredFileAddressAndMeasuredSpec() {
        val id = "upgrade-address-recovery"
        val song = OnlineSong(songJson(null))
        val spec = AudioSpecification("audio/flac", 48_000, -1, 24)
        try {
            for (cancel in listOf(false, true)) {
                DownloadCenter.start(song, "下载", id = id)
                DownloadCenter.done(id, "完成", "old.flac", "file:///fixture/old.flac")
                val old = requireNotNull(DownloadCenter.saved(id))
                DownloadCenter.start(song, "升级中", id = id)
                DownloadCenter.rememberSavedResource(old, "content://fixture/recovered", spec)
                if (cancel) DownloadCenter.cancelTask(id, old) else DownloadCenter.restoreRecord(id, old)
                assertEquals(old.copy(savedUri = "content://fixture/recovered", audioSpec = spec),
                    DownloadCenter.saved(id))
            }
        } finally { DownloadCenter.remove(id) }
    }

    @Test fun rejectedUpgradeRestoresOldResourceWithoutRemovingOtherRecords() {
        val id = "upgrade-restore-test"
        val otherId = "upgrade-restore-other"
        try {
            DownloadCenter.start(OnlineSong(songJson(null)), "旧记录", id = id)
            DownloadCenter.done(id, "完成", "old.flac", "file:///fixture/old.flac")
            val old = DownloadCenter.records.value.first { it.id == id }
            DownloadCenter.start(OnlineSong(songJson(null)), "本次任务", id = id)
            DownloadCenter.start(OnlineSong(songJson(null)), "另一首", id = otherId)
            DownloadCenter.restoreRecord(id, old)
            assertEquals(old, DownloadCenter.records.value.first { it.id == id })
            assertTrue(DownloadCenter.records.value.any { it.id == otherId })
            DownloadCenter.start(OnlineSong(songJson(null)), "升级期间删除旧文件", id = id)
            DownloadCenter.clearSaved(id, expectedUri = old.savedUri)
            DownloadCenter.restoreRecord(id, old)
            assertNull(DownloadCenter.saved(id))
            DownloadCenter.start(OnlineSong(songJson(null)), "无旧记录", id = id)
            DownloadCenter.restoreRecord(id, null)
            assertFalse(DownloadCenter.records.value.any { it.id == id })
            assertTrue(DownloadCenter.records.value.any { it.id == otherId })
        } finally { DownloadCenter.remove(id); DownloadCenter.remove(otherId) }
    }

    @Test
    fun transferStagesCannotCompleteOrReviveATask() {
        val song = OnlineSong(songJson(null).put("songmid", "progress-stages"))
        fun current() = DownloadCenter.records.value.first { it.id == song.uid }
        try {
            DownloadCenter.start(song, "准备下载")
            DownloadCenter.progress(song.uid, 100, "校验")
            assertEquals(99, current().percent)
            DownloadCenter.progress(song.uid, 0, "重新获取")
            assertEquals("重新获取", current().detail)
            DownloadCenter.done(song.uid, "完成", "audio.mp3")
            DownloadCenter.progress(song.uid, 30, "迟到的进度")
            assertEquals(100, current().percent)
            assertEquals("完成", current().detail)
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun explicitTaskIdSurvivesResolvedSongSnapshotAndPausedRoundTrip() {
        val taskId = "local_task-download-center"
        val resolved = OnlineSong(songJson(null).put("source", "kw").put("songmid", "resolved-online"))
        try {
            DownloadCenter.start(resolved, "等待下载…", id = taskId)
            DownloadCenter.progress(taskId, 38, "正在下载")
            DownloadCenter.paused(taskId, "已暂停")

            val record = DownloadCenter.records.value.first { it.id == taskId }
            assertEquals(taskId, record.id)
            assertEquals(resolved.uid, record.song?.uid)
            assertEquals(DownloadCenter.Status.Paused, record.status)
            assertEquals(38, record.percent)
            assertEquals(DownloadCenter.Status.Paused, DownloadCenter.recordFromJson(DownloadCenter.recordToJson(record))?.status)
        } finally {
            DownloadCenter.remove(taskId)
        }
    }

    @Test
    fun activeAndPausedRecordsAreNotEvictedByFinishedHistoryLimit() {
        val activeId = "retention-active"
        val pausedId = "retention-paused"
        val finishedIds = (0..200).map { "retention-finished-$it" }
        val ids = listOf(activeId, pausedId) + finishedIds
        fun song(id: String) = OnlineSong(songJson(null).put("songmid", id))

        try {
            DownloadCenter.start(song(activeId), "等待下载…", id = activeId)
            DownloadCenter.start(song(pausedId), "等待下载…", id = pausedId)
            DownloadCenter.paused(pausedId, "已暂停")
            finishedIds.forEach { id ->
                DownloadCenter.start(song(id), "下载", id = id)
                DownloadCenter.done(id, "完成")
            }

            val records = DownloadCenter.records.value
            assertEquals(DownloadCenter.Status.Downloading, records.first { it.id == activeId }.status)
            assertEquals(DownloadCenter.Status.Paused, records.first { it.id == pausedId }.status)
            assertEquals(
                200,
                records.count { it.status == DownloadCenter.Status.Done || it.status == DownloadCenter.Status.Failed },
            )
            assertFalse(records.any { it.id == finishedIds.first() })
            assertTrue(records.any { it.id == finishedIds.last() })
        } finally {
            ids.forEach(DownloadCenter::remove)
        }
    }

    @Test
    fun oldestActiveTasksThatFinishLastAreRetainedAcrossRestart() = withRestartableStorage { storage, restart ->
        fun download(id: String) = OnlineSong(songJson(null).put("songmid", id))
        val delayed = download("delayed")
        val interrupted = download("interrupted")
        assertTrue(DownloadCenter.start(delayed, "下载中"))
        assertTrue(DownloadCenter.start(interrupted, "下载中"))
        val completed = List(200) { download("completed-$it") }
        for (song in completed) {
            assertTrue(DownloadCenter.start(song, "下载中"))
            assertTrue(DownloadCenter.done(song.uid, "已下载"))
        }
        val savedAudio = storage.resolveSibling("delayed.wav").apply { writeText("test audio") }
        val uri = savedAudio.toPath().toUri().toString()
        assertTrue(DownloadCenter.done(delayed.uid, "已下载", savedAudio.name, uri))
        assertTrue(DownloadCenter.failed(interrupted.uid, "网络中断"))

        val expected = listOf(interrupted.uid, delayed.uid) + completed.drop(2).asReversed().map(OnlineSong::uid)
        fun assertHistory() {
            assertEquals(expected, DownloadCenter.records.value.map { it.id })
            assertEquals(uri, DownloadCenter.saved(delayed.uid)?.savedUri)
            assertTrue(savedAudio.isFile)
        }
        assertHistory()
        restart()
        assertHistory()
    }

    @Test
    fun largeActiveBatchWithPausedEntriesSurvivesFinishedHistoryAndCanResume() {
        val activeIds = (0 until 205).map { "retention-active-batch-$it" }
        val pausedIds = activeIds.filterIndexed { index, _ -> index % 3 == 0 }
        val finishedIds = (0..200).map { "retention-finished-batch-$it" }
        val ids = activeIds + finishedIds
        fun song(id: String) = OnlineSong(songJson(null).put("songmid", id))

        try {
            activeIds.forEach { id -> DownloadCenter.start(song(id), "等待下载…", id = id) }
            pausedIds.forEach { id -> DownloadCenter.paused(id, "已暂停") }
            finishedIds.forEach { id ->
                DownloadCenter.start(song(id), "下载", id = id)
                DownloadCenter.done(id, "完成")
            }

            val retained = DownloadCenter.records.value
            assertEquals(activeIds.asReversed(), retained.filter { it.id in activeIds }.map { it.id })
            assertEquals(205, retained.count { it.id in activeIds })
            assertEquals(205 - pausedIds.size, retained.count { it.id in activeIds && it.status == DownloadCenter.Status.Downloading })
            assertEquals(pausedIds.size, retained.count { it.id in pausedIds && it.status == DownloadCenter.Status.Paused })
            assertEquals(
                200,
                retained.count { it.status == DownloadCenter.Status.Done || it.status == DownloadCenter.Status.Failed },
            )

            val restored = retained.filter { it.id in activeIds }.map(DownloadCenter::restoreInterrupted)
            assertEquals(205, restored.size)
            assertTrue(restored.all { it.status == DownloadCenter.Status.Paused })

            val resumed = pausedIds.first()
            DownloadCenter.start(song(resumed), "继续下载", id = resumed)
            assertEquals(DownloadCenter.Status.Downloading, DownloadCenter.records.value.first { it.id == resumed }.status)
            assertEquals(205, DownloadCenter.records.value.count { it.id in activeIds })
        } finally {
            ids.forEach(DownloadCenter::remove)
        }
    }

    @Test
    fun interruptedDownloadingRecordBecomesPausedAndCanBeRetried() {
        val record = record(songJson(null)).copy(
            status = DownloadCenter.Status.Downloading,
            percent = 62,
            detail = "下载中",
        )

        val restored = DownloadCenter.restoreInterrupted(record)

        assertEquals(DownloadCenter.Status.Paused, restored.status)
        assertEquals(0, restored.percent)
        assertEquals("下载被中断", restored.detail)
    }

    @Test
    fun migratesLegacyTopLevelArtworkIntoSongSnapshot() {
        val record = DownloadCenter.recordFromJson(
            recordJson(songJson(img = null)).put("img", "https://example.com/legacy.jpg"),
        )!!

        assertEquals("https://example.com/legacy.jpg", record.img)
        assertEquals("https://example.com/legacy.jpg", record.song?.img)
        assertFalse(DownloadCenter.recordToJson(record).has("img"))
    }

    @Test
    fun keepsCanonicalSongArtworkWhenLegacyFieldDiffers() {
        val record = DownloadCenter.recordFromJson(
            recordJson(songJson(img = "https://example.com/song.jpg"))
                .put("img", "https://example.com/legacy.jpg"),
        )!!

        assertEquals("https://example.com/song.jpg", record.img)
    }

    @Test
    fun enrichesMissingArtworkWithoutMutatingOriginalSong() {
        val original = record(songJson(img = null))
        val enriched = DownloadCenter.withArtwork(original, "https://example.com/resolved.jpg")

        assertNull(original.img)
        assertEquals("https://example.com/resolved.jpg", enriched.img)
        assertEquals(original.id, enriched.id)
        assertEquals(original.updatedAt, enriched.updatedAt)
    }

    @Test
    fun artworkEnrichmentIsIdempotentAndRejectsInvalidUrls() {
        val existing = record(songJson(img = "https://example.com/existing.jpg"))
        assertSame(existing, DownloadCenter.withArtwork(existing, "https://example.com/other.jpg"))

        val missing = record(songJson(img = null))
        assertSame(missing, DownloadCenter.withArtwork(missing, "file:///tmp/cover.jpg"))
        assertSame(missing, DownloadCenter.withArtwork(missing, ""))
    }

    @Test
    fun savedFileUriRoundTripsWithoutLosingOnlineSongIdentity() {
        for (uri in listOf("content://media/external_primary/audio/media/42", "content://documents/document/music%3A42", "file:///storage/emulated/0/Music/Melora/test.flac")) {
            val saved = record(songJson(null)).copy(savedUri = uri)
            val restored = DownloadCenter.recordFromJson(DownloadCenter.recordToJson(saved))!!
            assertEquals(uri, restored.savedUri)
            assertEquals(saved.fileName, restored.fileName)
            assertEquals(saved.song?.uid, restored.song?.uid)
            assertEquals(saved.status, restored.status)
        }
    }

    @Test
    fun legacyJsonWithoutAudioSpecRemainsUnknownWithoutInferringFromDetail() {
        val restored = DownloadCenter.recordFromJson(
            recordJson(songJson(null)).put("detail", "已保存：HR"),
        )!!

        assertNull(restored.audioSpec)
        assertFalse(DownloadCenter.recordToJson(restored).has("audioSpec"))
    }

    @Test
    fun audioSpecJsonRoundTripsStructuredFieldsAndUnknownValues() {
        val spec = AudioSpecification("audio/flac", 96_000, -1, 24)
        val saved = record(songJson(null)).copy(audioSpec = spec)
        val audioSpecJson = DownloadCenter.recordToJson(saved).getJSONObject("audioSpec")

        assertEquals("audio/flac", audioSpecJson.getString("mimeType"))
        assertEquals(96_000, audioSpecJson.getInt("sampleRate"))
        assertEquals(-1, audioSpecJson.getInt("bitrate"))
        assertEquals(24, audioSpecJson.getInt("bitDepth"))
        assertEquals(spec, DownloadCenter.recordFromJson(DownloadCenter.recordToJson(saved))?.audioSpec)

        val unknownJson = DownloadCenter.recordToJson(
            saved.copy(audioSpec = AudioSpecification(null, -1, -1)),
        ).getJSONObject("audioSpec")
        assertTrue(unknownJson.has("mimeType"))
        assertTrue(unknownJson.isNull("mimeType"))
        assertEquals(-1, unknownJson.getInt("sampleRate"))
        assertEquals(-1, unknownJson.getInt("bitrate"))
        assertEquals(-1, unknownJson.getInt("bitDepth"))
    }

    @Test
    fun savedRecordRoundTripsAudioSpecArtworkAndResourceState() {
        val saved = record(songJson("https://example.com/cover.jpg")).copy(
            status = DownloadCenter.Status.Failed,
            percent = 0,
            detail = "网络失败",
            savedUri = "content://media/external_primary/audio/media/42",
            audioSpec = AudioSpecification("audio/flac", 192_000, -1, 24),
        )

        val restored = DownloadCenter.recordFromJson(DownloadCenter.recordToJson(saved))!!

        assertEquals(saved.audioSpec, restored.audioSpec)
        assertEquals(saved.fileName, restored.fileName)
        assertEquals(saved.savedUri, restored.savedUri)
        assertTrue(restored.hasSavedResource)
        assertEquals(saved.img, restored.img)
        assertEquals(saved.detail, restored.detail)
    }

    @Test
    fun oldFilenameOnlyRecordsRemainReadableButRemoteUrlsAreNotLocalFiles() {
        for (value in listOf(null, "", "https://example.com/audio.mp3", "null")) {
            val raw = recordJson(songJson(null))
            if (value != null) raw.put("savedUri", value)
            val restored = DownloadCenter.recordFromJson(raw)!!
            assertNull(restored.savedUri)
            assertEquals("测试歌曲.flac", restored.fileName)
            assertEquals(DownloadCenter.Status.Done, restored.status)
            assertTrue(restored.hasSavedResource)
        }
    }

    @Test
    fun masterSourceSurvivesRecordReloadAndClearsWhenSavedFileChanges() {
        val song = OnlineSong(songJson(null).put("songmid", "master-source"))
        val spec = AudioSpecification("audio/flac", 192_000, -1, 24, 2)
        val uri = "content://media/master"
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "done", "test.flac", uri, spec, sourceQuality = "master")
            val saved = requireNotNull(DownloadCenter.saved(song.uid))
            val restored = DownloadCenter.recordFromJson(DownloadCenter.recordToJson(saved))
            assertEquals("master", restored?.sourceQuality)
            assertEquals("flac24bit", restored?.audioSpec?.verifiedQuality)

            DownloadCenter.start(song, "retry")
            assertEquals("master", DownloadCenter.saved(song.uid)?.sourceQuality)
            DownloadCenter.rememberSavedResource(
                requireNotNull(DownloadCenter.saved(song.uid)),
                "content://media/replacement",
                spec,
            )
            assertNull(DownloadCenter.saved(song.uid)?.sourceQuality)
            assertEquals(spec, DownloadCenter.saved(song.uid)?.audioSpec)
        } finally {
            DownloadCenter.remove(song.uid)
        }
    }

    @Test
    fun savedResourceSurvivesRetryFailureAndIsClearedExplicitly() {
        val song = OnlineSong(songJson(null).put("songmid", "local-regression"))
        val spec = AudioSpecification("audio/flac", 96_000, -1, 24)
        try {
            DownloadCenter.start(song, "test")
            assertNull(DownloadCenter.saved(song.uid))
            DownloadCenter.done(song.uid, "done", "test.flac", audioSpec = spec)
            val uri = "content://media/external_primary/audio/media/42"
            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, uri, spec)
            val saved = DownloadCenter.saved(song.uid)!!
            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, uri)
            assertEquals(saved, DownloadCenter.saved(song.uid))
            assertEquals(uri, saved.savedUri)
            DownloadCenter.start(song, "retry")
            val inFlight = DownloadCenter.saved(song.uid)!!
            assertEquals(DownloadCenter.Status.Downloading, inFlight.status)
            assertEquals("test.flac", inFlight.fileName)
            assertEquals(uri, inFlight.savedUri)
            assertEquals(spec, inFlight.audioSpec)

            DownloadCenter.failed(song.uid, "network")
            val failed = DownloadCenter.saved(song.uid)!!
            assertEquals(DownloadCenter.Status.Failed, failed.status)
            assertEquals(uri, failed.savedUri)
            assertEquals(spec, failed.audioSpec)

            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, "content://media/other")
            assertEquals("content://media/other", DownloadCenter.saved(song.uid)?.savedUri)
            DownloadCenter.clearSaved(song.uid, "deleted")
            assertNull(DownloadCenter.saved(song.uid))
            val cleared = DownloadCenter.records.value.first { it.id == song.uid }
            assertNull(cleared.fileName)
            assertNull(cleared.savedUri)
            assertFalse(cleared.hasSavedResource)
            assertNull(cleared.audioSpec)
        } finally {
            DownloadCenter.remove(song.uid)
        }
    }

    @Test
    fun lateReadFailureCannotChangeAnActiveTaskOrAReplacementFile() {
        val song = OnlineSong(songJson(null).put("songmid", "old-resource-open"))
        val oldUri = "content://fixture/old"
        val newUri = "content://fixture/new"
        try {
            DownloadCenter.start(song, "fixture")
            DownloadCenter.done(song.uid, "fixture", "old.mp3", oldUri)
            val old = requireNotNull(DownloadCenter.saved(song.uid))

            DownloadCenter.start(song, "retry")
            val active = requireNotNull(DownloadCenter.saved(song.uid))
            DownloadCenter.failed(song.uid, "旧文件不可读", expectedSaved = old)
            assertEquals(active, DownloadCenter.saved(song.uid))

            DownloadCenter.done(song.uid, "replacement", "new.mp3", newUri)
            val replacement = requireNotNull(DownloadCenter.saved(song.uid))
            DownloadCenter.failed(song.uid, "旧文件不可读", expectedSaved = old)
            assertEquals(replacement, DownloadCenter.saved(song.uid))
            assertEquals(newUri, replacement.savedUri)
        } finally {
            DownloadCenter.remove(song.uid)
        }
    }

    @Test
    fun staleResourceBackfillCannotOverwriteAnUpgradeOrReplacement() {
        val song = OnlineSong(songJson(null).put("songmid", "stale-backfill"))
        val high = AudioSpecification("audio/flac", 96000, -1, 24)
        try {
            for (replacement in listOf("upgrade", "clear", "remove")) {
                DownloadCenter.start(song, "test")
                DownloadCenter.done(song.uid, "old", "old.mp3", "content://media/old")
                val observed = DownloadCenter.saved(song.uid)!!
                if (replacement == "clear") DownloadCenter.clearSaved(song.uid)
                if (replacement == "remove") DownloadCenter.remove(song.uid)
                DownloadCenter.start(song, "replacement")
                DownloadCenter.done(song.uid, "new", "new.flac", "content://media/new", high)
                val expected = DownloadCenter.saved(song.uid)
                DownloadCenter.rememberSavedResource(observed, "content://media/recovered-old", AudioSpecification("audio/mpeg", 44100, 128000))
                assertEquals(expected, DownloadCenter.saved(song.uid))
            }
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun resourceBackfillSurvivesProgressAndRepeatedSubmissionIsIdempotent() {
        val song = OnlineSong(songJson(null).put("songmid", "progress-backfill"))
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "old", "old.mp3")
            val observed = DownloadCenter.saved(song.uid)!!
            DownloadCenter.start(song, "upgrade")
            DownloadCenter.progress(song.uid, 40, "正在下载")
            DownloadCenter.rememberSavedResource(observed, "content://media/recovered", AudioSpecification("audio/mpeg", 44100, 128000))
            val saved = DownloadCenter.saved(song.uid)!!
            assertEquals(40, saved.percent)
            assertEquals(DownloadCenter.Status.Downloading, saved.status)
            assertEquals("content://media/recovered", saved.savedUri)
            DownloadCenter.rememberSavedResource(observed, "content://media/recovered", saved.audioSpec)
            assertEquals(saved, DownloadCenter.saved(song.uid))
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun changedSavedAddressWithoutAudioSpecDoesNotReusePreviousQuality() {
        val song = OnlineSong(songJson(null).put("songmid", "address-change"))
        val oldSpec = AudioSpecification("audio/flac", 96_000, -1, 24)
        val oldUri = "content://media/external_primary/audio/media/old"
        val newUri = "content://media/external_primary/audio/media/new"
        try {
            DownloadCenter.start(song, "first")
            DownloadCenter.done(song.uid, "已保存：HR", "old.flac", oldUri, oldSpec)
            DownloadCenter.start(song, "retry")

            DownloadCenter.done(song.uid, "已保存：HR", "new.mp3", newUri)

            val replaced = DownloadCenter.records.value.first { it.id == song.uid }
            assertEquals("new.mp3", replaced.fileName)
            assertEquals(newUri, replaced.savedUri)
            assertTrue(replaced.hasSavedResource)
            assertNull(replaced.audioSpec)
        } finally {
            DownloadCenter.remove(song.uid)
        }
    }

    @Test
    fun metadataBackfillOnlyUpdatesMatchingSavedResource() {
        val song = OnlineSong(songJson(null).put("songmid", "remember-spec"))
        val uri = "content://media/external_primary/audio/media/remember"
        val spec = AudioSpecification("audio/mpeg", 44_100, 320_000)
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "done", "test.mp3", uri)

            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!.copy(savedUri = "content://media/other"), uri, spec)
            assertNull(DownloadCenter.records.value.first { it.id == song.uid }.audioSpec)

            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, uri, spec)
            assertEquals(spec, DownloadCenter.records.value.first { it.id == song.uid }.audioSpec)
        } finally {
            DownloadCenter.remove(song.uid)
        }
    }

    @Test
    fun failedSavedResourceRoundTripsWithNewLifecycleMarker() {
        val failed = record(songJson(null)).copy(
            status = DownloadCenter.Status.Failed,
            detail = "network",
            savedUri = "content://media/external_primary/audio/media/42",
        )

        val restored = DownloadCenter.recordFromJson(DownloadCenter.recordToJson(failed))!!

        assertEquals(DownloadCenter.Status.Failed, restored.status)
        assertEquals(failed.fileName, restored.fileName)
        assertEquals(failed.savedUri, restored.savedUri)
        assertTrue(restored.hasSavedResource)
    }

    @Test
    fun legacyFailedFilenameIsNotTreatedAsSavedResource() {
        val legacy = recordJson(songJson(null)).put("status", "Failed")

        val restored = DownloadCenter.recordFromJson(legacy)!!

        assertEquals(DownloadCenter.Status.Failed, restored.status)
        assertNull(restored.fileName)
        assertNull(restored.savedUri)
        assertFalse(restored.hasSavedResource)
    }

    @Test
    fun relinkAndStaleDeletionNeverCarryOrClearAnotherResourcesQuality() {
        val song = OnlineSong(songJson(null).put("songmid", "relink-safe"))
        val high = AudioSpecification("audio/flac", 48000, -1, 24)
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "old", "old.flac", "content://media/old", high)
            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, "content://media/new")
            assertNull(DownloadCenter.saved(song.uid)?.audioSpec)
            DownloadCenter.rememberSavedResource(DownloadCenter.saved(song.uid)!!, "content://media/new", high)
            DownloadCenter.clearSaved(song.uid, expectedUri = "content://media/old")
            assertEquals("content://media/new", DownloadCenter.saved(song.uid)?.savedUri)
            assertEquals(high, DownloadCenter.saved(song.uid)?.audioSpec)
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun removingDeletedOldResourceDoesNotRemoveUpgradedRecord() {
        val song = OnlineSong(songJson(null).put("songmid", "delete-stale-upgrade"))
        val high = AudioSpecification("audio/flac", 48000, -1, 24)
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "old", "old.mp3", "content://media/old")
            val old = DownloadCenter.saved(song.uid)!!
            DownloadCenter.done(song.uid, "upgraded", "new.flac", "content://media/new", high)

            DownloadCenter.removeDeletedResource(old)
            assertEquals("content://media/new", DownloadCenter.saved(song.uid)?.savedUri)
            assertEquals(high, DownloadCenter.saved(song.uid)?.audioSpec)
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun removingDeletedMatchingResourceRemovesItsRecord() {
        val song = OnlineSong(songJson(null).put("songmid", "delete-matching-resource"))
        try {
            DownloadCenter.start(song, "test")
            DownloadCenter.done(song.uid, "saved", "saved.mp3", "content://media/saved")
            val saved = DownloadCenter.saved(song.uid)!!

            DownloadCenter.removeDeletedResource(saved)
            assertNull(DownloadCenter.records.value.firstOrNull { it.id == song.uid })
        } finally { DownloadCenter.remove(song.uid) }
    }

    @Test
    fun deletingSharedFileClearsAliasesButPreservesUpgradedRecord() {
        val original = OnlineSong(songJson(null).put("songmid", "shared-file-original"))
        val alias = OnlineSong(songJson(null).put("source", "tx").put("songmid", "shared-file-alias"))
        try {
            for (song in listOf(original, alias)) {
                DownloadCenter.start(song, "test")
                DownloadCenter.done(song.uid, "saved", "old.mp3", "content://media/shared")
            }
            DownloadCenter.done(original.uid, "upgraded", "new.flac", "content://media/hr")
            DownloadCenter.clearSaved(original.uid, expectedUri = "content://media/shared")
            assertNull(DownloadCenter.saved(alias.uid))
            assertEquals("content://media/hr", DownloadCenter.saved(original.uid)?.savedUri)
        } finally {
            DownloadCenter.remove(original.uid)
            DownloadCenter.remove(alias.uid)
        }
    }

    @Test
    fun sharedResourceDeletionDoesNotInterruptAnotherAliasUpgrade() {
        val song = OnlineSong(songJson(null).put("songmid", "alias-upgrading"))
        try {
            DownloadCenter.start(song, "first")
            DownloadCenter.done(song.uid, "saved", "old.mp3", "content://media/shared")
            DownloadCenter.start(song, "upgrading")
            DownloadCenter.progress(song.uid, 25, "正在下载")
            DownloadCenter.clearSaved("another-platform-id", expectedUri = "content://media/shared")
            val running = DownloadCenter.records.value.first { it.id == song.uid }
            assertEquals(DownloadCenter.Status.Downloading, running.status)
            assertEquals(25, running.percent)
            assertFalse(running.hasSavedResource)
            assertNull(running.audioSpec)
        } finally { DownloadCenter.remove(song.uid) }
    }

    private fun withRestartableStorage(block: (File, () -> Unit) -> Unit) {
        val directory = Files.createTempDirectory("melora-download-recovery").toFile()
        val primaryField = DownloadCenter.javaClass.getDeclaredField("hasReadablePrimary").apply { isAccessible = true }
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previousRecords = records.value
        val previousFile = fileField.get(DownloadCenter)
        val previousPrimary = primaryField.getBoolean(DownloadCenter)
        fun restart() {
            fileField.set(DownloadCenter, null)
            DownloadCenter.init(directory)
        }
        try {
            restart()
            block(directory.resolve("downloads.json"), ::restart)
        } finally {
            fileField.set(DownloadCenter, previousFile)
            primaryField.setBoolean(DownloadCenter, previousPrimary)
            records.value = previousRecords
            directory.deleteRecursively()
        }
    }

    private fun record(songRaw: JSONObject) = DownloadCenter.Record(
        id = "kw_123",
        name = "测试歌曲",
        song = OnlineSong(songRaw),
        status = DownloadCenter.Status.Done,
        percent = 100,
        detail = "已保存",
        fileName = "测试歌曲.flac",
        updatedAt = 123L,
    )

    private fun songJson(img: String?): JSONObject = JSONObject()
        .put("source", "kw")
        .put("songmid", "123")
        .put("name", "测试歌曲")
        .put("singer", "测试歌手")
        .put("albumName", "测试专辑")
        .apply { if (img != null) put("img", img) }

    private fun recordJson(song: JSONObject): JSONObject = JSONObject()
        .put("id", "kw_123")
        .put("name", "测试歌曲")
        .put("song", song)
        .put("status", "Done")
        .put("percent", 100)
        .put("detail", "已保存")
        .put("fileName", "测试歌曲.flac")
        .put("updatedAt", 123L)
}
