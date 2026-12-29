package com.leyu.melora.playback

import com.leyu.melora.releaseAudioCacheFixture
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalMediaScanner
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

/** 从独立完整缓存导出真实MP3/FLAC到测试SAF provider；不联网、不播放、不访问用户目录。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4::class)
class DownloadQualityInstrumentedTest {
    @get:Rule val isolatedSettings: TestRule = IsolatedSettingsRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = FixtureContext(instrumentation.targetContext)
    private val tree get() = DocumentsContract.buildTreeDocumentUri("${instrumentation.context.packageName}.download-fixture", "root")
    private val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "download-quality-test")
        .put("name", "Fixture").put("singer", "Test Artist").put("albumName", "Fixture Album").put("interval", "00:01"))
    private var localMediaBinding: AutoCloseable? = null

    @Before fun setup() {
        resetDownloadCenterStorage()
        DownloadFixtureProvider.grantTree(instrumentation, false)
        context.contentResolver.call(tree, "reset", null, null)
        MeloraSettings.init(context)
        MeloraSettings.downloadPath.value = tree.toString()
        MeloraSettings.downloadAutoSwitchSource.value = false
        MeloraSettings.downloadSkipSameName.value = true
        MeloraSettings.downloadEmbedCover.value = false
        MeloraSettings.downloadEmbedLyric.value = false
        MeloraSettings.downloadFileNameFormat.value = "song-artist"
        DownloadCenter.init(context.filesDir)
        DownloadCenter.remove(song.uid)
        localMediaBinding = bindLocalMediaIndex(context)
        LocalMediaStore.clear()
        SourceResolver.clearCache()
    }

    @After fun cleanup() {
        try {
            DownloadCenter.remove(song.uid)
            SourceResolver.clearCache()
            runBlocking { releaseAudioCacheFixture() }
            context.getSystemService(android.app.NotificationManager::class.java)?.cancel(song.uid.hashCode())
            context.contentResolver.call(tree, "reset", null, null)
            context.getSharedPreferences(MeloraSettings.PREFS, 0).edit().clear().commit()
            resetDownloadCenterStorage()
        } finally {
            localMediaBinding?.close()
        }
        context.root.deleteRecursively()
    }

    @Test fun removingRecordReportsWriteFailureAndNeverDeletesAudio() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        download("128k")
        val record = requireNotNull(DownloadCenter.saved(song.uid))
        val original = bytes(record.savedUri!!)
        val blocker = File(context.filesDir, "downloads.json.tmp")
        try {
            assertTrue(blocker.mkdir())
            File(blocker, "keep").writeText("block persistence")
            val result = Downloader.removeRecordOnly(context, song.uid)
            assertTrue("写入失败不能报告移除成功", result.isFailure)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("存储"))
            assertEquals(record, DownloadCenter.saved(song.uid))
            assertArrayEquals(original, bytes(record.savedUri))
        } finally { blocker.deleteRecursively() }
        val _ = Downloader.removeRecordOnly(context, song.uid).getOrThrow()
        assertNull(DownloadCenter.saved(song.uid))
        assertArrayEquals(original, bytes(record.savedUri))
    }

    @Test fun permanentDeletionReportsRecordWriteFailureAndCanFinishOnRetry() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        download("128k")
        val record = requireNotNull(DownloadCenter.saved(song.uid))
        val blocker = File(context.filesDir, "downloads.json.tmp")
        try {
            assertTrue(blocker.mkdir())
            File(blocker, "keep").writeText("block persistence")
            val result = Downloader.delete(context, record)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("记录"))
            assertTrue("文件删除的事实不能被伪造回滚", files().isEmpty())
            assertNull(DownloadCenter.saved(song.uid))
            assertFalse(LocalMediaStore.songs.value.any { it.uri == record.savedUri })
        } finally { blocker.deleteRecursively() }
        val pending = DownloadCenter.records.value.first { it.id == song.uid }
        val _ = Downloader.delete(context, pending).getOrThrow()
        assertFalse(DownloadCenter.records.value.any { it.id == song.uid })
        assertTrue(files().isEmpty())
    }

    @Test fun safScanKeepsOpaqueLegacyIdsAcrossDocumentHashCollision() = runBlocking<Unit> {
        val oldUseMediaStore = MeloraSettings.localUseMediaStore.value
        val oldFolders = MeloraSettings.localFolders.value.toList()
        val oldExcludeShort = MeloraSettings.localExcludeShort.value
        val oldExcludeSmall = MeloraSettings.localExcludeSmall.value
        val previousSongs = LocalMediaStore.songs.value
        try {
            MeloraSettings.updateLocalUseMediaStore(false)
            MeloraSettings.updateLocalFolders(listOf(tree.toString()))
            MeloraSettings.updateLocalExcludeShort(false)
            MeloraSettings.updateLocalExcludeSmall(false)

            val bytes = instrumentation.context.assets.open("audio/fixture-128.mp3").use { it.readBytes() }
            fun create(name: String): Uri {
                val created = requireNotNull(DocumentsContract.createDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, "root"), "audio/mpeg", name))
                context.contentResolver.openOutputStream(created, "w")!!.use { it.write(bytes) }
                val documentId = DocumentsContract.getDocumentId(created)
                return DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            }
            val firstUri = create("Aa.mp3")
            val secondUri = create("BB.mp3")
            val oldId = "doc_${firstUri.toString().hashCode().toUInt().toString(16)}"
            LocalMediaStore.replaceAll(listOf(LocalSong(
                id = oldId,
                uri = firstUri.toString(),
                title = "legacy entry",
                artist = "",
                album = "",
                durationMs = 0,
                sizeBytes = bytes.size.toLong(),
                mimeType = "audio/mpeg",
                sampleRate = 0,
                bitrate = 0,
                modifiedAt = 0,
                addedAt = 0,
                folder = "root",
            )))

            LocalMediaScanner.scan(context)
            val scanned = LocalMediaStore.songs.value
            assertEquals(2, scanned.size)
            val first = scanned.single { it.uri == firstUri.toString() }
            val second = scanned.single { it.uri == secondUri.toString() }
            assertEquals(oldId, first.id)
            assertNotEquals(first.id, second.id)
            val firstSnapshot = scanned.map { it.id to it.uri }.toSet()

            LocalMediaScanner.scan(context)
            assertEquals(firstSnapshot, LocalMediaStore.songs.value.map { it.id to it.uri }.toSet())
            LocalMediaStore.init(context)
            assertEquals(firstSnapshot, LocalMediaStore.songs.value.map { it.id to it.uri }.toSet())
            assertEquals(oldId, LocalMediaStore.songs.value.single { it.uri == firstUri.toString() }.id)
        } finally {
            LocalMediaStore.replaceAll(previousSongs)
            MeloraSettings.updateLocalUseMediaStore(oldUseMediaStore)
            MeloraSettings.updateLocalFolders(oldFolders)
            MeloraSettings.updateLocalExcludeShort(oldExcludeShort)
            MeloraSettings.updateLocalExcludeSmall(oldExcludeSmall)
            context.contentResolver.call(tree, "reset", null, null)
        }
    }

    private fun seed(requested: String, file: String, reported: String = requested, payloadOverride: ByteArray? = null) {
        val payload = payloadOverride ?: instrumentation.context.assets.open("audio/$file").use { it.readBytes() }
        val resource = AudioCacheStore.registerResolved(context, song.uid, requested,
            SourceResolver.Resolved("https://example.test/$requested/$file", reported, song, false, "lx:download-test:$requested:$file"))
        val cache = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(AudioCacheStore) as SimpleCache
        val hole = cache.startReadWrite(resource.key, 0, payload.size.toLong())
        try {
            val data = cache.startFile(resource.key, 0, payload.size.toLong())
            data.writeBytes(payload); cache.commitFile(data, payload.size.toLong())
            cache.applyContentMetadataMutations(resource.key, ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, payload.size.toLong())
            })
        } finally { cache.releaseHoleSpan(hole) }
    }
    private suspend fun download(quality: String): String {
        MeloraSettings.downloadQuality.value = quality
        return Downloader.enqueue(context, song).await().getOrThrow()
    }
    private fun files(): List<String> = context.contentResolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, "root"),
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }
    private fun bytes(uri: String) = context.contentResolver.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }

    private fun downloadGate(): DynamicDownloadGate =
        Downloader.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(Downloader) as DynamicDownloadGate

    private suspend fun awaitQueuedRecord(): DownloadCenter.Record {
        // 落盘先于状态发布；必须等待可观察状态，不能把磁盘可见当作内存已更新。
        val snapshot = withTimeout(2_000) {
            DownloadCenter.records.first { records ->
                records.any { it.id == song.uid && it.status == DownloadCenter.Status.Downloading }
            }
        }
        val record = snapshot.first { it.id == song.uid }
        val persisted = JSONArray(File(context.filesDir, "downloads.json").readText())
        assertTrue("队列状态发布前必须已落盘", (0 until persisted.length()).any { index ->
            persisted.optJSONObject(index)?.optString("id") == record.id
        })
        return record
    }

    @Test fun ordinaryQueuedRecordIsPersistedBeforeWaitingForConcurrencySlot() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        MeloraSettings.downloadQuality.value = "128k"
        MeloraSettings.downloadConcurrentTasks.value = 1
        val gate = downloadGate()
        gate.acquire()
        val task = async { Downloader.enqueue(context, song).await() }
        try {
            awaitQueuedRecord()
        } finally {
            gate.release()
            val _ = task.await().getOrThrow()
        }
    }

    @Test fun pauseDuringFinalRegistrationCannotLeaveAnIndexForADeletedFile() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        MeloraSettings.downloadQuality.value = "128k"
        DownloadCenter.start(song, "等待下载", id = song.uid)
        val record = DownloadCenter.records.value.first { it.id == song.uid }
        val indexLock = requireNotNull(
            LocalMediaStore.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(LocalMediaStore),
        )
        var task: kotlinx.coroutines.Deferred<Result<String>>? = null
        val pauseFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val pause = Thread({
            try { Downloader.pause(context, song.uid) } catch (error: Throwable) { pauseFailure.set(error) }
        }, "pause-final-registration")
        fun awaitCondition(message: String, condition: () -> Boolean) {
            val deadline = android.os.SystemClock.uptimeMillis() + 5_000
            while (!condition()) {
                assertTrue(message, android.os.SystemClock.uptimeMillis() < deadline)
                Thread.sleep(5)
            }
        }
        try {
            synchronized(indexLock) {
                task = Downloader.retry(context, record)
                // 精确停在最终本地登记的入口，而不是按下载耗时猜测竞态时刻。
                awaitCondition("下载未到达最终索引登记") {
                    Thread.getAllStackTraces().any { (thread, stack) ->
                        thread.state == Thread.State.BLOCKED && stack.any {
                            it.className == LocalMediaStore::class.java.name && it.methodName == "registerDownloaded"
                        }
                    }
                }
                pause.start()
                awaitCondition("暂停未进入任务边界") {
                    pause.state == Thread.State.BLOCKED || pause.state == Thread.State.TERMINATED
                }
            }
            withTimeout(5_000) { requireNotNull(task).join() }
            pause.join(5_000)
            assertFalse("暂停任务未退出", pause.isAlive)
            assertNull(pauseFailure.get())
            assertEquals("完成/暂停交错后不得保留失效的本地索引", files().size, LocalMediaStore.songs.value.size)
            val finished = requireNotNull(DownloadCenter.saved(song.uid))
            assertEquals(DownloadCenter.Status.Done, finished.status)
            assertEquals(1, files().size)
            assertTrue(LocalMediaStore.songs.value.any { it.uri == finished.savedUri })
        } finally {
            task?.cancel()
            task?.join()
            if (pause.state != Thread.State.NEW) pause.join(5_000)
        }
    }

    @Test fun deletingWithOldDownloadingSnapshotKeepsTheJustCompletedFile() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        MeloraSettings.downloadQuality.value = "128k"
        MeloraSettings.downloadConcurrentTasks.value = 1
        val gate = downloadGate()
        gate.acquire()
        var slotReleased = false
        val task = async { Downloader.enqueue(context, song).await() }
        try {
            val oldRecord = awaitQueuedRecord()
            assertEquals(DownloadCenter.Status.Downloading, oldRecord.status)
            assertFalse(oldRecord.hasSavedResource)

            gate.release()
            slotReleased = true
            val _ = task.await().getOrThrow()

            val completed = requireNotNull(DownloadCenter.saved(song.uid))
            val savedUri = requireNotNull(completed.savedUri)
            assertEquals(DownloadCenter.Status.Done, completed.status)
            assertEquals(1, files().size)
            assertTrue(LocalMediaStore.songs.value.any { it.uri == savedUri })

            val _ = Downloader.delete(context, oldRecord).getOrThrow()

            assertEquals(1, files().size)
            assertTrue(LocalMediaStore.songs.value.any { it.uri == savedUri })
            assertEquals(completed, DownloadCenter.saved(song.uid))
        } finally {
            if (!slotReleased) gate.release()
        }
    }

    @Test fun deletingActiveOrPausedRedownloadKeepsPreviousCompletedFile() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        download("128k")
        val previous = requireNotNull(DownloadCenter.saved(song.uid))
        val original = bytes(requireNotNull(previous.savedUri))
        MeloraSettings.downloadConcurrentTasks.value = 1
        MeloraSettings.downloadQuality.value = "flac24bit"
        val gate = downloadGate()
        for (pause in listOf(false, true)) {
            gate.acquire()
            val task = Downloader.retry(context, previous)
            try {
                val downloading = awaitQueuedRecord()
                if (pause) Downloader.pause(context, downloading.id)
                val selected = requireNotNull(DownloadCenter.saved(song.uid))
                assertEquals(if (pause) DownloadCenter.Status.Paused else DownloadCenter.Status.Downloading, selected.status)
                assertEquals(previous.savedUri, selected.savedUri)
                val message = Downloader.delete(context, selected).getOrThrow()
                withTimeout(5_000) { task.join() }
                assertTrue(task.isCancelled)
                assertTrue(message.contains("旧文件仍保留"))
                val retained = requireNotNull(DownloadCenter.saved(song.uid))
                assertEquals(DownloadCenter.Status.Done, retained.status)
                assertEquals(previous.savedUri, retained.savedUri)
                assertEquals(previous.audioSpec, retained.audioSpec)
                assertArrayEquals(original, bytes(requireNotNull(retained.savedUri)))
                assertTrue(LocalMediaStore.songs.value.any { it.uri == previous.savedUri })
            } finally {
                task.cancel()
                gate.release()
            }
        }
    }

    @Test fun deletingOldSnapshotAfterUpgradeKeepsNewFileRecordAndLocalEntry() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        download("128k")
        val oldRecord = requireNotNull(DownloadCenter.saved(song.uid))
        val oldUri = requireNotNull(oldRecord.savedUri)
        val oldName = requireNotNull(oldRecord.fileName)

        seed("flac24bit", "fixture-24.flac")
        download("flac24bit")
        val upgraded = requireNotNull(DownloadCenter.saved(song.uid))
        val newUri = requireNotNull(upgraded.savedUri)
        val newName = requireNotNull(upgraded.fileName)
        val upgradedBytes = bytes(newUri)
        assertNotEquals(oldUri, newUri)
        assertTrue(LocalMediaStore.songs.value.any { it.uri == oldUri })
        assertTrue(LocalMediaStore.songs.value.any { it.uri == newUri })

        val _ = Downloader.delete(context, oldRecord).getOrThrow()

        assertFalse(files().contains(oldName))
        assertTrue(files().contains(newName))
        assertArrayEquals(upgradedBytes, bytes(newUri))
        assertFalse(LocalMediaStore.songs.value.any { it.uri == oldUri })
        assertTrue(LocalMediaStore.songs.value.any { it.uri == newUri })
        assertEquals(newUri, DownloadCenter.saved(song.uid)?.savedUri)
    }

    @Test fun sameIdRetryDuringPermanentDeleteIsRejectedWithoutLosingDeletionState() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        download("128k")
        val record = requireNotNull(DownloadCenter.saved(song.uid))
        val indexLock = requireNotNull(
            LocalMediaStore.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(LocalMediaStore),
        )
        val gate = downloadGate()
        gate.acquire()
        var slotReleased = false
        var deletion: kotlinx.coroutines.Deferred<Result<String>>? = null
        var retry: kotlinx.coroutines.Deferred<Result<String>>? = null
        fun awaitCondition(message: String, condition: () -> Boolean) {
            val deadline = android.os.SystemClock.uptimeMillis() + 5_000
            while (!condition()) {
                assertTrue(message, android.os.SystemClock.uptimeMillis() < deadline)
                Thread.sleep(5)
            }
        }

        try {
            synchronized(indexLock) {
                deletion = async(Dispatchers.IO) { Downloader.delete(context, record) }
                // 删除已清除旧URI、正等待本地索引同步；此时让同ID重试尝试提交。
                awaitCondition("永久删除未到达索引交接") { DownloadCenter.saved(song.uid) == null }
                retry = Downloader.retry(context, record)
            }
            val _ = requireNotNull(deletion).await().getOrThrow()
            gate.release()
            slotReleased = true
            val retryResult = requireNotNull(retry).await()
            assertTrue(retryResult.isFailure)
            assertTrue(retryResult.exceptionOrNull()?.message.orEmpty().contains("删除"))
            assertTrue(files().isEmpty())
            assertNull(DownloadCenter.records.value.firstOrNull { it.id == song.uid })
            assertFalse(LocalMediaStore.songs.value.any { it.uri == record.savedUri })
        } finally {
            if (!slotReleased) gate.release()
            retry?.cancel()
            retry?.join()
            if (deletion?.isCompleted == false) {
                val _ = runCatching { withTimeout(5_000) { requireNotNull(deletion).await() } }
            }
        }
    }

    @Test fun conflictingUpgradeIsRejectedWithoutReplacingOrdinaryTask() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3")
        val local = localFixture("fixture-128.mp3")
        MeloraSettings.downloadQuality.value = "128k"
        MeloraSettings.downloadConcurrentTasks.value = 1
        val gate = downloadGate()
        gate.acquire()
        val ordinary = async { Downloader.enqueue(context, song).await() }
        try {
            awaitQueuedRecord()
            MeloraSettings.downloadQuality.value = "flac24bit"
            val conflict = Downloader.upgrade(context, song, local).await()

            assertTrue(conflict.isFailure)
            assertEquals("已有任务在进行，请先暂停后重试", conflict.exceptionOrNull()?.message)
            assertEquals("已有任务在进行，请先暂停后重试", PlaybackController.state.value.message)
            assertEquals(1, DownloadCenter.records.value.count { it.id == song.uid })
            assertEquals(DownloadCenter.Status.Downloading, DownloadCenter.records.value.first { it.id == song.uid }.status)
        } finally {
            gate.release()
            val _ = ordinary.await().getOrThrow()
        }
    }

    @Test fun equivalentUpgradeRequestsShareOneInFlightTask() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        seed("flac24bit", "fixture-24.flac")
        MeloraSettings.downloadQuality.value = "flac24bit"
        MeloraSettings.downloadConcurrentTasks.value = 1
        val gate = downloadGate()
        gate.acquire()
        var slotReleased = false
        try {
            val first = Downloader.upgrade(context, song, local)
            val second = Downloader.upgrade(context, song, local)
            assertSame(first, second)
            gate.release()
            slotReleased = true
            val _ = first.await().getOrThrow()
        } finally {
            if (!slotReleased) gate.release()
        }
    }

    @Test fun mp3CanUpgradeToReal24bitWithoutDeletingOriginalAndRepeatedDownloadSkips() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3"); download("128k")
        val old = requireNotNull(DownloadCenter.saved(song.uid)); val original = bytes(old.savedUri!!)
        assertEquals("SD 128K", old.audioSpec?.qualityBadge?.label)
        assertEquals(1, old.audioSpec?.channelCount)
        seed("flac24bit", "fixture-24.flac"); assertTrue(download("flac24bit").contains("缓存"))
        val upgraded = requireNotNull(DownloadCenter.saved(song.uid))
        assertEquals(24, upgraded.audioSpec?.bitDepth)
        assertEquals(1, upgraded.audioSpec?.channelCount)
        assertArrayEquals(original, bytes(old.savedUri))
        assertEquals(2, files().size)
        assertTrue(download("flac24bit").contains("已跳过"))
        assertEquals(2, files().size)
        assertEquals(upgraded.savedUri, DownloadCenter.saved(song.uid)?.savedUri)
    }

    @Test fun missingDownloadRetainsAddressAndConfirmedDeletionClearsLocalMarkers() = runBlocking<Unit> {
        val deleted = File(context.filesDir, "externally-deleted.mp3")
        deleted.writeBytes(byteArrayOf(1, 2, 3))
        val uri = Uri.fromFile(deleted).toString()
        val local = LocalMediaStore.registerDownloaded(song, uri,
            AudioSpecification("audio/mpeg", 44100, 128000, -1), 1000, 3, deleted.name)
        DownloadCenter.start(song, "fixture")
        DownloadCenter.done(song.uid, "fixture", deleted.name, uri)
        assertTrue(deleted.delete())

        assertFailedDownloadResolution(uri)
        assertEquals(com.leyu.melora.playback.local.LocalFilePresence.Missing,
            com.leyu.melora.playback.local.localFilePresence(context, uri))
        // 与播放错误处理共用已确认删除入口；只移除该URI，不进行全库扫描。
        PlaybackController.onLocalFilesDeleted(context, emptySet(), setOf(uri)).join()
        assertNull(DownloadCenter.saved(song.uid))
        assertNull(LocalMediaStore.find(local.id))
        assertNull(LocalMediaStore.matchTrack(UiTrack.fromOnline(song)))
    }

    @Test fun unavailableDownloadRetainsAddressAndSavedRecordForPermissionRecovery() {
        val uri = "content://fixture.unavailable/tree/root/document/audio.mp3"
        DownloadCenter.start(song, "fixture")
        DownloadCenter.done(song.uid, "fixture", "unavailable.mp3", uri)
        assertFailedDownloadResolution(uri)
        assertEquals(com.leyu.melora.playback.local.LocalFilePresence.Unknown,
            com.leyu.melora.playback.local.localFilePresence(context, uri))
        assertEquals(uri, DownloadCenter.saved(song.uid)?.savedUri)
        assertEquals(DownloadCenter.Status.Failed, DownloadCenter.saved(song.uid)?.status)
    }

    @Test fun unavailableOldDownloadDoesNotOverwriteActiveOrPausedReplacement() {
        val uri = "content://fixture.unavailable/tree/root/document/audio.mp3"
        DownloadCenter.start(song, "fixture")
        DownloadCenter.done(song.uid, "fixture", "unavailable.mp3", uri)

        DownloadCenter.start(song, "retry")
        assertFailedDownloadResolution(uri)
        assertEquals(DownloadCenter.Status.Downloading, DownloadCenter.saved(song.uid)?.status)

        DownloadCenter.paused(song.uid)
        assertFailedDownloadResolution(uri)
        assertEquals(DownloadCenter.Status.Paused, DownloadCenter.saved(song.uid)?.status)
        assertEquals(uri, DownloadCenter.saved(song.uid)?.savedUri)
    }

    private fun assertFailedDownloadResolution(expectedUri: String) {
        TrackRegistry.register(UiTrack.fromOnline(song))
        val source = MeloraDataSourceFactory(context,
            androidx.media3.datasource.DataSource.Factory { androidx.media3.datasource.ByteArrayDataSource(byteArrayOf(0)) })
            .createDataSource()
        val itemUri = TrackRegistry.songUri(song.uid)
        try {
            assertThrows(java.io.FileNotFoundException::class.java) {
                source.open(androidx.media3.datasource.DataSpec(itemUri))
            }
            assertEquals("读取失败仍须留下原URI，供已有的删除/权限判定使用", expectedUri,
                TrackRegistry.resolved(song.uid, itemUri)?.downloadUri)
        } finally {
            source.close()
            TrackRegistry.forgetSlots(setOf(PlaybackSlotKey(song.uid, itemUri.toString())))
        }
    }

    @Test fun sameFlacExtensionUpgradesAndStaleDeleteCannotRemoveNewFile() = runBlocking<Unit> {
        seed("flac", "fixture-16.flac"); download("flac")
        val old = requireNotNull(DownloadCenter.saved(song.uid)); val original = bytes(old.savedUri!!)
        seed("flac24bit", "fixture-24.flac"); download("flac24bit")
        val upgraded = requireNotNull(DownloadCenter.saved(song.uid))
        assertTrue(upgraded.fileName!!.contains("[HR]"))
        assertArrayEquals(original, bytes(old.savedUri))
        val _ = Downloader.deleteSaved(context, old).getOrThrow()
        assertEquals(upgraded.savedUri, DownloadCenter.saved(song.uid)?.savedUri)
        assertEquals(24, inspectDownloadAudio(context, Uri.parse(upgraded.savedUri))?.spec?.bitDepth)
        assertEquals(1, files().size)
    }

    @Test fun falselyClaimedHrThatIs128kDoesNotCreateDuplicateOrMislabelHr() = runBlocking<Unit> {
        seed("128k", "fixture-128.mp3"); download("128k")
        val oldUri = DownloadCenter.saved(song.uid)!!.savedUri
        seed("flac24bit", "fixture-128.mp3", "flac24bit")
        assertTrue(download("flac24bit").contains("已跳过"))
        assertEquals(1, files().size)
        assertEquals(oldUri, DownloadCenter.saved(song.uid)?.savedUri)
        assertEquals("SD 128K", DownloadCenter.saved(song.uid)?.audioSpec?.qualityBadge?.label)
    }

    @Test fun failedPublicationKeepsOldResourceAndRemovesOnlyStagingFile() = runBlocking<Unit> {
        seed("flac", "fixture-16.flac"); download("flac")
        val old = requireNotNull(DownloadCenter.saved(song.uid)); val original = bytes(old.savedUri!!)
        seed("flac24bit", "fixture-24.flac")
        context.contentResolver.call(tree, "failNextWrite", null, null)
        MeloraSettings.downloadQuality.value = "flac24bit"
        assertTrue(Downloader.enqueue(context, song).await().isFailure)
        assertEquals(old.savedUri, DownloadCenter.saved(song.uid)?.savedUri)
        assertEquals(16, DownloadCenter.saved(song.uid)?.audioSpec?.bitDepth)
        assertArrayEquals(original, bytes(old.savedUri))
        assertEquals(1, files().size)
    }

    @Test fun headerOnlyFlacIsNotSkippedEvenWhenOldUriIsTrusted() = runBlocking<Unit> {
        seed("flac24bit", "fixture-24.flac"); download("flac24bit")
        val old = requireNotNull(DownloadCenter.saved(song.uid))
        val uri = Uri.parse(old.savedUri!!)
        val original = bytes(old.savedUri)
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(original, 0, 42) }
        assertNull(inspectDownloadAudio(context, uri))
        assertFalse(download("flac24bit").contains("已跳过"))
        val repaired = requireNotNull(DownloadCenter.saved(song.uid))
        assertNotEquals(old.savedUri, repaired.savedUri)
        assertTrue(bytes(repaired.savedUri!!).size > 42)
        assertEquals(24, repaired.audioSpec?.bitDepth)
    }

    private fun localFixture(asset: String): LocalSong {
        val file = File(context.cacheDir, "upgrade-local-$asset")
        instrumentation.context.assets.open("audio/$asset").use { input -> file.outputStream().use(input::copyTo) }
        val audio = requireNotNull(inspectDownloadAudio(context, Uri.fromFile(file)))
        return LocalSong("upgrade-fixture", Uri.fromFile(file).toString(), song.name, song.singer, song.albumName,
            audio.durationMs, file.length(), audio.spec.mimeType.orEmpty(), audio.spec.sampleRate, audio.spec.bitrate,
            0, 0, folder = file.parent.orEmpty(), bitDepth = audio.spec.bitDepth)
    }

    @Test fun audioCleanupWorksBeforeEvictorAttachmentCompletes() = runBlocking {
        seed("flac", "fixture-16.flac")
        val owner = AudioCacheStore.javaClass
        val shared = owner.getDeclaredField("cache").apply { isAccessible = true }.get(AudioCacheStore) as SimpleCache
        assertTrue(shared.cacheSpace > 0)
        val evictor = owner.getDeclaredField("evictor").apply { isAccessible = true }.get(AudioCacheStore) as DynamicCacheEvictor
        // 重现异步attach尚未赋值的窗口；实际文件和SimpleCache索引均已存在。
        evictor.javaClass.getDeclaredField("cache").apply { isAccessible = true }.set(evictor, null)
        AudioCacheStore.clearAll(context)
        assertEquals(0L, shared.cacheSpace)
        // SimpleCache允许保留只有元数据的别名key；应验证音频span而非索引key数量。
        assertTrue(shared.keys.all { shared.getCachedSpans(it).isEmpty() })
        assertEquals(0L, evictor.trackedBytes())
    }

    @Test fun unrecognizedPrefixDoesNotFabricateAudioQuality() {
        val stream = java.io.ByteArrayInputStream(ByteArray(128 * 1024 + 17))
        val probe = probeDownloadUpgrade(stream)
        assertNull(probe.spec)
        assertEquals(128 * 1024, probe.prefix.size)
        assertEquals(17, stream.available())
    }

    @Test fun alreadySufficientLocalQualitySkipsWithoutSourceOrDownloadRecord() = runBlocking<Unit> {
        val local = localFixture("fixture-24.flac")
        MeloraSettings.downloadQuality.value = "flac24bit"
        val original = local.toOnlineSong()
        val result = Downloader.upgrade(context, original, local).await().getOrThrow()
        assertTrue(result.contains("已达到"))
        assertFalse(DownloadCenter.records.value.any { it.id == original.uid })
        assertTrue(files().isEmpty())
        assertEquals(result, PlaybackController.state.value.message)
    }

    @Test fun interruptedUpgradeRecognizesPublishedFileAndCompletesTheOriginalRecord() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        val original = bytes(local.uri)
        seed("320k", "fixture-320.mp3")
        download("320k")
        val published = requireNotNull(DownloadCenter.saved(song.uid))
        // 保留已发布文件，但回到写文件后、完成记录提交前的持久化状态。
        DownloadCenter.remove(song.uid)
        DownloadCenter.start(song, "升级下载", id = song.uid, upgradeFrom = local)
        DownloadCenter.paused(song.uid)
        val interrupted = DownloadCenter.records.value.first { it.id == song.uid }
        assertFalse(interrupted.hasSavedResource)
        repeat(2) {
            val _ = Downloader.retry(context, interrupted).await().getOrThrow()
            val recovered = DownloadCenter.records.value.first { it.id == song.uid }
            assertEquals(DownloadCenter.Status.Done, recovered.status)
            assertEquals(published.savedUri, recovered.savedUri)
            assertEquals("HQ", recovered.audioSpec?.qualityBadge?.label)
            assertEquals(local, recovered.upgradeFrom)
            assertEquals(1, files().size)
            assertArrayEquals(original, bytes(local.uri))
        }
    }

    @Test fun sameActualQualityNeverAppearsInDownloadHistory() = runBlocking<Unit> {
        val local = localFixture("fixture-16.flac")
        seed("flac24bit", "fixture-16.flac", "flac")
        MeloraSettings.downloadQuality.value = "flac24bit"
        val snapshots = mutableListOf<List<DownloadCenter.Record>>()
        val observer = launch(Dispatchers.Unconfined) { DownloadCenter.records.collect { snapshots += it } }
        try {
            val result = Downloader.upgrade(context, song, local).await().getOrThrow()
            assertTrue(result.contains("暂无更优"))
            assertTrue(snapshots.all { list -> list.none { it.id == song.uid } })
            assertTrue(files().isEmpty())
            assertEquals(result, PlaybackController.state.value.message)
        } finally { observer.cancel() }
    }

    @Test fun claimedHrWithSameActualQualityPreservesExistingRecordAndFile() = runBlocking<Unit> {
        seed("flac", "fixture-16.flac"); download("flac")
        val old = requireNotNull(DownloadCenter.saved(song.uid))
        val before = bytes(old.savedUri!!)
        val local = localFixture("fixture-16.flac")
        seed("flac24bit", "fixture-16.flac", "flac24bit")
        MeloraSettings.downloadQuality.value = "flac24bit"
        val snapshots = mutableListOf<DownloadCenter.Record?>()
        val observer = launch(Dispatchers.Unconfined) {
            DownloadCenter.records.collect { snapshots += it.firstOrNull { record -> record.id == song.uid } }
        }
        try {
            assertTrue(Downloader.upgrade(context, song, local).await().getOrThrow().contains("暂无更优"))
            assertTrue(snapshots.all { it == old })
            assertArrayEquals(before, bytes(old.savedUri))
            assertEquals(1, files().size)
        } finally { observer.cancel() }
    }

    @Test fun sameMp3ClaimedAsHrDoesNotCreateARecord() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        seed("flac24bit", "fixture-128.mp3", "flac24bit")
        MeloraSettings.downloadQuality.value = "flac24bit"
        assertTrue(Downloader.upgrade(context, song, local).await().getOrThrow().contains("暂无更优"))
        assertFalse(DownloadCenter.records.value.any { it.id == song.uid })
        assertTrue(files().isEmpty())
    }

    @Test fun real320kCanUpgrade128kWithoutStartingAnotherResolver() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        seed("320k", "fixture-320.mp3")
        MeloraSettings.downloadQuality.value = "320k"
        val _ = Downloader.upgrade(context, song, local).await().getOrThrow()
        assertEquals("HQ", DownloadCenter.saved(song.uid)?.audioSpec?.qualityBadge?.label)
        assertEquals(1, files().size)
    }

    @Test fun actualUpgradeReusesPrefixAndPreservesOriginalFile() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        val before = bytes(local.uri)
        seed("flac24bit", "fixture-24.flac")
        MeloraSettings.downloadQuality.value = "flac24bit"
        val _ = Downloader.upgrade(context, song, local).await().getOrThrow()
        val record = requireNotNull(DownloadCenter.saved(song.uid))
        assertEquals(DownloadCenter.Status.Done, record.status)
        assertEquals(24, inspectDownloadAudio(context, Uri.parse(record.savedUri))?.spec?.bitDepth)
        assertEquals(local, record.upgradeFrom)
        assertArrayEquals(before, bytes(local.uri))
        assertEquals(1, files().size)
    }

    @Test fun missingSourceIsAnErrorNotNoBetterQualityAndCreatesNoRecord() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        MeloraSettings.downloadQuality.value = "flac24bit"
        val original = local.toOnlineSong()
        val result = Downloader.upgrade(context, original, local).await()
        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull()?.message.orEmpty().contains("暂无更优"))
        assertFalse(DownloadCenter.records.value.any { it.id == original.uid })
        assertTrue(files().isEmpty())
    }

    @Test fun nonAudioSourceResponseIsNotReportedAsNoBetterQuality() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        seed("flac24bit", "fixture-24.flac", payloadOverride = "{\"error\":\"unavailable\"}".toByteArray())
        MeloraSettings.downloadQuality.value = "flac24bit"
        val result = Downloader.upgrade(context, song, local).await()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("无法确认"))
        assertFalse(DownloadCenter.records.value.any { it.id == song.uid })
        assertTrue(files().isEmpty())
    }

    @Test fun upgradeRetryKeepsOriginalTaskIdAndUpgradeIntent() = runBlocking<Unit> {
        val local = localFixture("fixture-128.mp3")
        val id = "local_upgrade-retry"
        try {
            DownloadCenter.start(song, "升级下载", id = id, upgradeFrom = local)
            DownloadCenter.paused(id)
            val record = DownloadCenter.records.value.first { it.id == id }
            seed("flac24bit", "fixture-24.flac")
            MeloraSettings.downloadQuality.value = "flac24bit"
            val _ = Downloader.retry(context, record).await().getOrThrow()
            assertEquals(DownloadCenter.Status.Done, DownloadCenter.records.value.first { it.id == id }.status)
            assertFalse(DownloadCenter.records.value.any { it.id == song.uid })
            assertEquals(local, DownloadCenter.saved(id)?.upgradeFrom)
        } finally { DownloadCenter.remove(id) }
    }

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = File(base.cacheDir, "isolated-download-quality-tests").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile?.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?) =
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, handler: android.database.DatabaseErrorHandler?) =
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, handler)
        override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences("isolated-download-quality-tests.$name", mode)
    }

    private fun resetDownloadCenterStorage() {
        DownloadCenter.javaClass.getDeclaredField("file").apply { isAccessible = true }.set(DownloadCenter, null)
    }
}
