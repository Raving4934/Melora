package com.leyu.melora.playback.local

import android.content.ContextWrapper
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.UiTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class LocalLyricWriteTest {
    @After
    fun tearDown() {
        LocalMediaStore.clear()
        LocalMediaStore.setScanning(false)
    }

    @Test
    fun requestRejectsLyricForDifferentTrackUid() {
        LocalMediaStore.replaceAll(listOf(localSong()))

        val message = LocalTagFiller.requestLyricWrite(
            context = ContextWrapper(null),
            track = localTrack(),
            lyric = lyric(uid = "different-uid"),
            song = LocalMediaStore.find("ms_1"),
        )

        assertEquals("歌词与当前歌曲不匹配，未写入", message)
    }

    @Test
    fun requestRejectsLyricWithNoContent() {
        LocalMediaStore.replaceAll(listOf(localSong()))

        val message = LocalTagFiller.requestLyricWrite(
            context = ContextWrapper(null),
            track = localTrack(),
            lyric = lyric(lines = emptyList()),
            song = LocalMediaStore.find("ms_1"),
        )

        assertEquals("没有可写入的歌词", message)
    }

    @Test
    fun requestRejectsRawAacOutsideMp4() {
        LocalMediaStore.replaceAll(listOf(localSong(mimeType = "audio/aac", uri = "file:///Music/test.aac")))

        val message = LocalTagFiller.requestLyricWrite(
            context = ContextWrapper(null),
            track = localTrack(),
            lyric = lyric(uid = "local_ms_1"),
            song = LocalMediaStore.find("ms_1"),
        )

        assertEquals("此文件暂不支持写入歌词", message)
    }

    @Test
    fun malformedContainersNeverReplaceSourceOrLeakTemporaryFiles() {
        val dir = Files.createTempDirectory("lyric-write").toFile()
        try {
            for (ext in listOf(".m4a", ".mp4", ".opus", ".ogg", ".ape", ".wav", ".wma", ".dsf")) {
                val file = File(dir, "broken$ext").apply { writeText("original") }
                val failure = runCatching {
                    DownloadMetadataWriter.write(file, ext, "", "", "", null, EmbeddedLyrics("[00:00]新歌词"))
                }
                assertTrue(failure.isFailure)
                assertEquals("original", file.readText())
                assertEquals(listOf(file), dir.listFiles()!!.toList())
                assertTrue(file.delete())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun authorizationRetryDefersToANewerQueuedManualLyric() {
        assertTrue(
            shouldDeferTagWriteForQueuedManual(
                requestIsManual = false,
                queuedIsManual = true,
                sameRequest = false,
            ),
        )
        assertTrue(
            shouldDeferTagWriteForQueuedManual(
                requestIsManual = true,
                queuedIsManual = true,
                sameRequest = false,
            ),
        )
        assertFalse(
            shouldDeferTagWriteForQueuedManual(
                requestIsManual = true,
                queuedIsManual = true,
                sameRequest = true,
            ),
        )
    }

    @Test
    fun explicitLyricEncodingPreservesWordTimingAndTranslation() {
        val sourceLines = listOf(
            LyricLine(
                startMs = 1_000,
                text = "Hello",
                translation = "你好",
                endMs = 2_000,
                words = listOf(LyricWord("Hel", 1_000, 1_400), LyricWord("lo", 1_400, 2_000)),
            ),
        )

        val embedded = EmbeddedLyrics.fromLines(sourceLines)

        assertNotNull(embedded)
        assertTrue(requireNotNull(embedded).ttml.isNotBlank())
        assertEquals(sourceLines, embedded.parse())
    }

    @Test fun killedWriterRestoresOriginalOnNextProcessAndRecoveryIsIdempotent() {
        val root = java.nio.file.Files.createTempDirectory("tag-process-death").toFile()
        try {
            val target = java.io.File(root, "audio").apply { writeText("original audio bytes") }
            val journal = java.io.File(root, "journal").apply { mkdir() }
            val classpath = listOf(ContentTagCrashProcess::class.java, ContentTagWrite::class.java, Unit::class.java)
                .map { java.io.File(requireNotNull(it.protectionDomain).codeSource.location.toURI()).path }
                .distinct().joinToString(java.io.File.pathSeparator)
            fun child(mode: String): String {
                val process = ProcessBuilder(
                    "${System.getProperty("java.home")}/bin/java", "-cp", classpath,
                    ContentTagCrashProcess::class.java.name, mode, journal.path, target.path,
                ).redirectErrorStream(true).start()
                if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    throw AssertionError("bounded child must exit")
                }
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(output, 0, process.exitValue())
                return output
            }
            child("interrupt")
            assertEquals("new", target.readText())
            assertTrue(java.io.File(journal, "pending").isFile)
            child("recover")
            assertEquals("original audio bytes", target.readText())
            assertFalse(journal.exists())
            child("recover")
            assertEquals("original audio bytes", target.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun completedWriteIsNotRolledBackWhenProcessEndsBeforeCleanup() {
        val directory = java.nio.file.Files.createTempDirectory("tag-committed").toFile()
        try {
            val transaction = ContentTagWrite(directory)
            transaction.original.writeText("old audio")
            transaction.rewritten.writeText("new tags")
            val target = java.io.ByteArrayOutputStream()
            transaction.original.inputStream().use { it.copyTo(target) }
            transaction.overwrite("content://fixture/audio", { target.toByteArray().inputStream() }) {
                target.apply { reset() }
            }
            assertFalse(transaction.pending)
            // 故意不close，模拟成功提交后、清理事务目录前进程退出。
            ContentTagWrite(directory).use { it.recover({ error("committed write must not be read for recovery") }) { error("committed write must not be restored") } }
            assertEquals("new tags", target.toString("UTF-8"))
            assertFalse(directory.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun unavailableRecoveryKeepsJournalAndOriginalUntilPermissionReturns() {
        val root = java.nio.file.Files.createTempDirectory("tag-recovery").toFile()
        try {
            val transaction = ContentTagWrite(root)
            transaction.original.writeText("original audio")
            transaction.rewritten.writeText("updated")
            var openAttempted = false
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                transaction.overwrite("content://fixture/audio", {
                    if (openAttempted) throw IOException("provider died before read")
                    transaction.original.inputStream()
                }) {
                    openAttempted = true
                    throw IOException("provider died")
                }
            }
            transaction.close()
            assertTrue(transaction.pending)
            org.junit.Assert.assertThrows(SecurityException::class.java) {
                ContentTagWrite(root).use { it.recover({ throw SecurityException("grant expired") }) { error("target not verified") } }
            }
            assertTrue(transaction.original.exists())
            assertTrue(transaction.pending)
            val output = java.io.ByteArrayOutputStream()
            ContentTagWrite(root).use { it.recover({ output.toByteArray().inputStream() }) { uri ->
                assertEquals("content://fixture/audio", uri)
                output
            } }
            assertEquals("original audio", output.toString("UTF-8"))
            assertFalse(root.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun silentShortWritesCannotPublishAndIncompleteRestoreRetainsBackup() {
        for (shortRestore in listOf(false, true)) {
            val root = Files.createTempDirectory("tag-silent-short").toFile()
            try {
                val target = File(root, "audio").apply { writeText("original audio") }
                val transaction = ContentTagWrite(File(root, "write").apply { mkdir() },
                    onWritten = { _, _ -> error("短写不能提交") })
                transaction.original.writeBytes(target.readBytes())
                transaction.rewritten.writeText("edited audio")
                var writes = 0
                org.junit.Assert.assertThrows(IOException::class.java) {
                    transaction.overwrite("content://fixture/audio", target::inputStream) {
                        val truncate = ++writes == 1 || shortRestore
                        object : java.io.ByteArrayOutputStream() {
                            override fun close() {
                                target.writeBytes(if (truncate) toByteArray().copyOf(3) else toByteArray())
                            }
                        }
                    }
                }
                assertEquals(2, writes)
                transaction.close()
                assertEquals(shortRestore, transaction.pending)
                if (shortRestore) {
                    assertEquals("original audio", transaction.original.readText())
                    transaction.use { it.recover({ target.inputStream() }) { target.outputStream() } }
                }
                assertEquals("original audio", target.readText())
                assertFalse(transaction.original.exists())
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun replacementBeforeReadbackIsPreservedAndBackupRemainsDiscoverable() {
        val directory = Files.createTempDirectory("tag-replaced").toFile()
        try {
            val transaction = ContentTagWrite(directory)
            transaction.original.writeText("original audio")
            transaction.rewritten.writeText("new tags")
            var target = "original audio"
            var opens = 0
            org.junit.Assert.assertThrows(IOException::class.java) {
                transaction.overwrite("content://fixture/audio", { target.byteInputStream() }) {
                    opens++
                    object : java.io.ByteArrayOutputStream() {
                        override fun close() { target = "external replacement" }
                    }
                }
            }
            transaction.close()
            assertEquals(1, opens)
            assertEquals("external replacement", target)
            assertFalse(transaction.pending)
            assertEquals("original audio", transaction.retainedBackup?.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun spaceBudgetCountsTransientCopiesAndRejectsOverflow() {
        checkTagSpace(210L, 100L, 10L, backup = false)
        checkTagSpace(310L, 100L, 10L, backup = true)
        for (backup in listOf(false, true)) {
            org.junit.Assert.assertThrows(TagSpaceException::class.java) {
                checkTagSpace(if (backup) 309L else 209L, 100L, 10L, backup)
            }
            org.junit.Assert.assertThrows(TagSpaceException::class.java) {
                checkTagSpace(Long.MAX_VALUE, Long.MAX_VALUE, 10L, backup)
            }
        }
    }

    @Test fun mp3AndFlacIgnoreTagsButDetectFrameAndStreamInfoChanges() {
        val file = File.createTempFile("audio-integrity", ".tmp")
        try {
            val audio = ByteArray(130000) { it.toByte() }
            file.writeBytes(audio)
            val mp3 = file.audioDigest(".mp3")
            val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, 1, 0)
            file.writeBytes(id3 + audio + "TAG".toByteArray() + ByteArray(125))
            assertTrue(mp3.contentEquals(file.audioDigest(".mp3")))
            file.writeBytes(id3 + audio.copyOf(audio.size - 1))
            assertFalse(mp3.contentEquals(file.audioDigest(".mp3")))

            val header = "fLaC".toByteArray() + byteArrayOf(0, 0, 0, 34) + ByteArray(34)
            val comment = byteArrayOf(0x84.toByte(), 0, 0, 1, 0)
            file.writeBytes(header + comment + audio)
            val flac = file.audioDigest(".flac")
            comment[4] = 1
            file.writeBytes(header + comment + audio)
            assertTrue(flac.contentEquals(file.audioDigest(".flac")))
            file.writeBytes(header + comment + audio + 1.toByte())
            assertFalse(flac.contentEquals(file.audioDigest(".flac")))
            header[12] = 1
            file.writeBytes(header + comment + audio)
            assertFalse(flac.contentEquals(file.audioDigest(".flac")))
        } finally { file.delete() }
    }

    @Test fun failedOpenRetiresOnlyAnUnchangedOriginal() {
        for (truncate in listOf(false, true)) {
            val root = Files.createTempDirectory("tag-open-failure").toFile()
            try {
                val directory = File(root, "transaction").apply { mkdir() }
                val target = File(root, "track.mp3").apply { writeText("original audio") }
                val failure = if (truncate) SecurityException("provider truncated before refusing")
                else IOException("provider did not open the file")
                val transaction = ContentTagWrite(directory)
                transaction.use {
                    it.original.writeBytes(target.readBytes())
                    it.rewritten.writeText("new tags")
                    var opens = 0
                    val error = org.junit.Assert.assertThrows(failure.javaClass) {
                        it.overwrite("content://fixture/audio", target::inputStream) {
                            opens++
                            if (truncate) target.outputStream().close()
                            throw failure
                        }
                    }
                    org.junit.Assert.assertSame(failure, error)
                    assertEquals(1, opens)
                    assertEquals(truncate, it.pending)
                }
                assertEquals(truncate, transaction.rewritten.exists())
                if (truncate) {
                    assertEquals("", target.readText())
                    assertEquals("original audio", transaction.original.readText())
                    ContentTagWrite(directory).use { it.recover({ target.inputStream() }) { target.outputStream() } }
                }
                assertFalse(directory.exists())
                assertEquals("original audio", target.readText())
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun missingOriginalNeverTruncatesTargetDuringRecovery() {
        val directory = java.nio.file.Files.createTempDirectory("tag-missing-original").toFile()
        try {
            java.io.File(directory, "pending").writeText("content://fixture/audio")
            var opened = false
            org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                ContentTagWrite(directory).use { it.recover({ byteArrayOf().inputStream() }) { opened = true; java.io.ByteArrayOutputStream() } }
            }
            assertFalse(opened)
            assertTrue(java.io.File(directory, "pending").exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun writePreservesExternalReplacementAndRetainsOriginalWithoutSchedulingRecovery() {
        val directory = Files.createTempDirectory("tag-conflict-before-write").toFile()
        try {
            val transaction = ContentTagWrite(directory)
            transaction.use {
                it.original.writeText("original audio")
                it.rewritten.writeText("edited audio")
                org.junit.Assert.assertThrows(IOException::class.java) {
                    it.overwrite("content://fixture/audio", { "different song".byteInputStream() }) {
                        error("Changed file must not be opened for writing")
                    }
                }
                assertFalse(it.pending)
                it.recover({ error("No pending write") }) { error("No pending write") }
            }
            assertEquals("original audio", transaction.original.readText())
            assertFalse(transaction.rewritten.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun interruptedWriteNeverOverwritesDifferentAudioNowAtTheSameAddress() {
        val root = Files.createTempDirectory("tag-replaced-target").toFile()
        try {
            val directory = File(root, "transaction").apply { mkdir() }
            val target = File(root, "track.mp3").apply { writeText("independent replacement") }
            val uri = "content://fixture/audio"
            File(directory, "original").writeText("previous audio")
            File(directory, "rewritten").writeText("edited previous audio")
            File(directory, "pending").writeText(uri)

            org.junit.Assert.assertThrows(IOException::class.java) {
                ContentTagWrite(directory).use { transaction ->
                    transaction.recover({ assertEquals(uri, it); target.inputStream() }) {
                        error("A different file must never be opened for overwrite")
                    }
                }
            }
            assertEquals("independent replacement", target.readText())
            assertEquals("previous audio", File(directory, "original").readText())
            ContentTagWrite(directory).use { transaction ->
                assertFalse(transaction.pending)
                transaction.recover({ error("Resolved conflict must not be read again") }) {
                    error("Resolved conflict must not be restored")
                }
            }
            assertTrue(File(directory, "original").isFile)
        } finally { root.deleteRecursively() }
    }

    @Test fun recoveryPublishesVersionOnlyAfterCloseAndBeforeRetiringJournal() {
        val directory = java.nio.file.Files.createTempDirectory("tag-version-receipt").toFile()
        try {
            val uri = "content://fixture/audio"
            java.io.File(directory, "original").writeText("original audio")
            java.io.File(directory, "pending").writeText(uri)
            var closed = false
            var receipts = 0
            val output = object : java.io.ByteArrayOutputStream() {
                override fun close() { closed = true; super.close() }
            }
            val transaction = ContentTagWrite(directory, onRestored = { restored, original ->
                assertEquals(uri, restored)
                assertEquals("original audio", original.readText())
                assertTrue(closed)
                assertTrue(java.io.File(directory, "pending").isFile)
                receipts++
            })
            transaction.use {
                it.recover({ output.toByteArray().inputStream() }) { output }
                it.recover({ error("已恢复的事务不应再次读取") }) { error("已恢复的事务不应再次申请写流") }
            }
            assertEquals(1, receipts)
            assertEquals("original audio", output.toString("UTF-8"))
            assertFalse(directory.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun failedRestoreCloseOrReceiptPublicationRetainsTheOriginalAndJournal() {
        for (failClose in listOf(false, true)) {
            val directory = java.nio.file.Files.createTempDirectory("tag-version-failure").toFile()
            try {
                java.io.File(directory, "original").writeText("original audio")
                java.io.File(directory, "pending").writeText("content://fixture/audio")
                var receipts = 0
                org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                    ContentTagWrite(directory, onRestored = { _, _ ->
                        receipts++
                        throw java.io.IOException("receipt unavailable")
                    }).use { transaction ->
                        val output = object : java.io.ByteArrayOutputStream() {
                            override fun close() {
                                if (failClose) throw java.io.IOException("close failed")
                                super.close()
                            }
                        }
                        transaction.recover({ output.toByteArray().inputStream() }) { output }
                    }
                }
                assertEquals(if (failClose) 0 else 1, receipts)
                assertEquals("original audio", java.io.File(directory, "original").readText())
                assertTrue(java.io.File(directory, "pending").isFile)
            } finally { directory.deleteRecursively() }
        }
    }

    @Test fun failedWriteReceiptPublicationRollsBackBeforeRetiringJournal() {
        val directory = java.nio.file.Files.createTempDirectory("tag-commit-receipt-failure").toFile()
        try {
            var bytes = "original audio".toByteArray()
            var closes = 0
            var restorations = 0
            val transaction = ContentTagWrite(directory, onRestored = { _, original ->
                assertEquals("original audio", original.readText())
                assertEquals(2, closes)
                restorations++
            }, onWritten = { uri, rewritten ->
                assertEquals("content://fixture/audio", uri)
                assertEquals("updated tags", rewritten.readText())
                assertTrue(java.io.File(directory, "pending").isFile)
                assertEquals(1, closes)
                throw java.io.IOException("receipt unavailable")
            })
            transaction.original.writeText("original audio")
            transaction.rewritten.writeText("updated tags")
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                transaction.overwrite("content://fixture/audio", { bytes.inputStream() }) {
                    bytes = byteArrayOf()
                    object : java.io.OutputStream() {
                        override fun write(value: Int) { bytes += value.toByte() }
                        override fun close() { closes++ }
                    }
                }
            }
            assertEquals("original audio", bytes.toString(Charsets.UTF_8))
            assertEquals(1, restorations)
            assertFalse(transaction.pending)
            transaction.close()
            assertFalse(directory.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun contentWriteFailureAndCancellationRestoreOriginalBytes() {
        for (failure in listOf(java.io.IOException("write failed"), kotlinx.coroutines.CancellationException("cancelled"))) {
            val directory = java.nio.file.Files.createTempDirectory("lyric-rollback").toFile()
            try {
                val transaction = ContentTagWrite(directory)
                val original = transaction.original.apply { writeText("original audio bytes") }
                    transaction.rewritten.writeText("new tags and original audio bytes")
                var bytes = original.readBytes()
                var opens = 0
                val thrown = org.junit.Assert.assertThrows(failure.javaClass) {
                    transaction.overwrite("content://fixture/audio", { bytes.inputStream() }) {
                        val attempt = ++opens
                        bytes = byteArrayOf()
                        object : java.io.OutputStream() {
                            override fun write(value: Int) {
                                bytes += value.toByte()
                                if (attempt == 1 && bytes.size == 5) throw failure
                            }
                        }
                    }
                }
                org.junit.Assert.assertSame(failure, thrown)
                assertEquals(2, opens)
                org.junit.Assert.assertArrayEquals(original.readBytes(), bytes)
                assertTrue(original.exists())
            } finally { directory.deleteRecursively() }
        }
    }

    @Test fun refusedInitialAccessDoesNotTryToWriteAgainAndFailedRestoreKeepsBackupReference() {
        val directory = java.nio.file.Files.createTempDirectory("lyric-restore-failure").toFile()
        try {
            val transaction = ContentTagWrite(directory)
            val original = transaction.original.apply { writeText("original audio") }
            transaction.rewritten.writeText("new")
            var opens = 0
            org.junit.Assert.assertThrows(SecurityException::class.java) {
                transaction.overwrite("content://fixture/audio", original::inputStream) {
                    opens++
                    throw SecurityException("denied")
                }
            }
            assertEquals(1, opens)
            opens = 0
            val thrown = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                transaction.overwrite("content://fixture/audio", {
                    if (opens == 0) original.inputStream() else byteArrayOf().inputStream()
                }) {
                    opens++
                    object : java.io.OutputStream() {
                        override fun write(value: Int) { throw java.io.IOException("provider unavailable") }
                    }
                }
            }
            assertEquals(2, opens)
            val retained = thrown.suppressed.filterIsInstance<ContentUriRestoreFailure>().single()
            assertEquals(original, retained.backup)
            assertEquals("original audio", retained.backup.readText())
        } finally { directory.deleteRecursively() }
    }

    private fun lyric(
        uid: String = "local_ms_1",
        lines: List<LyricLine> = listOf(LyricLine(startMs = 0, text = "歌词")),
    ) = PlayerLyric(uid, "歌曲", "歌手", lines, "test")

    private fun localTrack() = UiTrack(
        uid = "local_ms_1",
        title = "歌曲",
        artist = "歌手",
        album = "专辑",
        source = LocalSong.SOURCE,
    )

    private fun localSong(
        mimeType: String = "audio/mpeg",
        uri: String = "file:///Music/test.mp3",
    ) = LocalSong(
        id = "ms_1",
        uri = uri,
        title = "歌曲",
        artist = "歌手",
        album = "专辑",
        durationMs = 180_000,
        sizeBytes = 1_000_000,
        mimeType = mimeType,
        sampleRate = 44_100,
        bitrate = 320_000,
        modifiedAt = 1,
        addedAt = 1,
        folder = "Music",
    )
}

/** 真正终止独立 JVM，跳过 catch/finally；只操作测试创建的临时文件。 */
internal object ContentTagCrashProcess {
    @JvmStatic fun main(args: Array<String>) {
        val directory = java.io.File(args[1])
        val target = java.io.File(args[2])
        if (args[0] == "recover") {
            ContentTagWrite(directory).use { it.recover({ target.inputStream() }) { target.outputStream() } }
            return
        }
        ContentTagWrite(directory).use { transaction ->
            target.copyTo(transaction.original)
            transaction.rewritten.writeText("new audio tags")
            transaction.overwrite(target.toURI().toString(), target::inputStream) {
                val output = target.outputStream()
                object : java.io.OutputStream() {
                    private var written = 0
                    override fun write(value: Int) {
                        output.write(value)
                        if (++written == 3) {
                            output.fd.sync()
                            Runtime.getRuntime().halt(0)
                        }
                    }
                    override fun close() = output.close()
                }
            }
        }
    }
}
