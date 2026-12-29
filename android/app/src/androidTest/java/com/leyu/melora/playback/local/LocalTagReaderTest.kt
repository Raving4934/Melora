package com.leyu.melora.playback.local

import com.leyu.melora.playback.FlacMetadataWriter
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.PlaybackNotice
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.LyricRepository
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bindLocalMediaIndex
import com.leyu.melora.playback.detectAudioExtension
import com.leyu.melora.playback.inspectDownloadAudio
import com.leyu.melora.playback.libraryBackup
import com.leyu.melora.playback.readLibraryFixture
import com.leyu.melora.playback.sameDownloadedBytes
import com.leyu.melora.playback.withFailedLibraryWrite
import com.leyu.melora.playback.withLibraryDatabase
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import com.leyu.melora.playback.CacheBudget
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class LocalTagReaderTest {
    private lateinit var context: Context
    private lateinit var cacheRoot: File
    private lateinit var filesRoot: File
    private var localMediaBinding: AutoCloseable? = null

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        cacheRoot = File(target.cacheDir, "local-tag-reader-test-$suffix")
        filesRoot = File(target.filesDir, "local-tag-reader-test-$suffix")
        cacheRoot.mkdirs()
        filesRoot.mkdirs()
        context = IsolatedContext(target, cacheRoot, filesRoot)
        localMediaBinding = bindLocalMediaIndex(context)
        LocalTagReader.clearCoverCache(context)
    }

    @After
    fun tearDown() {
        val _ = runCatching { LocalTagReader.clearCoverCache(context) }
        localMediaBinding?.close()
        cacheRoot.deleteRecursively()
        filesRoot.deleteRecursively()
    }

    @Test fun legacyIndexKeepsAndroidJsonRulesAcrossBatches() {
        val index = File.createTempFile("legacy-index", ".json", filesRoot)
        try {
            val comment = "/*" + "],}".repeat(12_000) + "*/"
            val row = """{id:'old',uri:'file:a',title:'It\'s [a],b'}"""
            val body = """{songs:[];other:[{songs:[1]}];'so\u006egs'=>[$comment$row;,# ]
                {id:second,uri:'file:b'},];extra:[]}"""
            index.writeText("\uFEFF$body")
            val songs = LocalMediaStore.readIndex(index)
            assertEquals(listOf("old", "second"), songs.map { it.id })
            assertEquals("It's [a],b", songs.first().title)
            index.writeText("{songs:[$row],songs:{}}")
            org.junit.Assert.assertThrows(java.io.IOException::class.java) { LocalMediaStore.readIndex(index) }
        } finally {
            index.delete()
        }
    }

    @Test fun editAndRescanMp3() = editAndRescan("fixture-128.mp3", "audio/mpeg")
    @Test fun editAndRescanFlac() = editAndRescan("fixture-24.flac", "audio/flac")
    @Test fun editAndRescanAac() = editAndRescan("fixture-lyrics.m4a", "audio/mp4")
    @Test fun editAndRescanAlac() = editAndRescan("fixture-alac.m4a", "audio/mp4")
    @Test fun editAndRescanOpus() = editAndRescan("fixture-lyrics.opus", "audio/opus")
    @Test fun editAndRescanVorbis() = editAndRescan("scheduling-short-blocks.ogg", "audio/vorbis")
    @Test fun editAndRescanWma() = editAndRescan("fixture-v2.wma", "audio/x-ms-wma")

    @Test fun flacEditorUsesPhysicalTagsAndDurationInsteadOfStaleIndex() = runBlocking {
        withTagWriteFixture("fixture-24.flac", "audio/flac") { file, song, player ->
            val cover = pngCover(android.graphics.Color.BLUE)
            val patch = LocalTagPatch("真实歌名", "文件歌手", "文件专辑", 2023, "[00:01]文件歌词", cover)
            patchLocalTags(file, ".flac", patch)
            val stale = song.copy(title = "错误标题", artist = "", album = "", durationMs = 0,
                sizeBytes = file.length(), modifiedAt = file.lastModified())
            LocalMediaStore.replaceAll(listOf(stale))
            val draft = readLocalMetadata(context, stale)
            assertTrue(draft.local.durationMs > 0)
            assertEquals(patch.title, draft.local.title)
            assertEquals(patch.artist, draft.local.artist)
            assertEquals(patch.album, draft.local.album)
            assertEquals(patch.copy(cover = null), draft.fileTags.copy(cover = null))
            assertArrayEquals(cover, draft.fileTags.cover)
            val actual = requireNotNull(file.inputStream().use { LocalTagReader.readFlac(it, FlacRead.FULL) })
            for (wrong in listOf(LocalTagPatch(title = "错误"), LocalTagPatch(artist = ""), LocalTagPatch(album = ""),
                LocalTagPatch(year = 0), LocalTagPatch(lyrics = ""), LocalTagPatch(cover = byteArrayOf()))) {
                assertTrue(runCatching { verifyFlacChanges(wrong, actual) }.isFailure)
            }
            LocalTagFiller.requestMetadataWrite(context, draft, LocalTagPatch(year = 2025))
            flushTagWrites(player)
            val saved = requireNotNull(LocalMediaStore.find(song.id))
            assertEquals(2025, saved.year)
            assertEquals(patch.title, saved.title)
            assertEquals(patch.artist, saved.artist)
            assertEquals(patch.album, saved.album)
            assertEquals(draft.local.durationMs, saved.durationMs)
            assertEquals(saved, preserveLocalEnrichment(saved.copy(artist = "", album = "", tagEditId = null), saved))
        }
    }

    @Test fun editHighResolutionFlacWithUnspecifiedPictureType() {
        val original = InstrumentationRegistry.getInstrumentation().context.assets
            .open("audio/fixture-24.flac").use { it.readBytes() }
        val picture = FlacMetadataWriter.buildPicture(pngCover(android.graphics.Color.BLUE)).apply { fill(-1, 0, 4) }
        val block = ByteBuffer.allocate(picture.size + 4).putInt((6 shl 24) or picture.size).put(picture).array()
        // 插入到 STREAMINFO 后面，保留样本的评论、音频和末块标志。
        val bytes = original.copyOf(42) + block + original.copyOfRange(42, original.size)
        editAndRescan("unknown-cover-24.flac", "audio/flac", bytes)
    }

    @Test fun editAndRescanWav() {
        val wav = littleBuffer(44 + 512)
            .put("RIFF".encodeToByteArray()).putInt(36 + 512).put("WAVEfmt ".encodeToByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
            .put("data".encodeToByteArray()).putInt(512).array()
        editAndRescan("sample.wav", "audio/wav", wav)
    }

    @Test fun editAndRescanDsf() {
        val size = 28 + 52 + 12 + 4096
        val dsf = littleBuffer(size).put("DSD ".encodeToByteArray()).putLong(28).putLong(size.toLong()).putLong(0)
            .put("fmt ".encodeToByteArray()).putLong(52).putInt(1).putInt(0).putInt(1).putInt(1).putInt(2_822_400)
            .putInt(1).putLong(4096 * 8L).putInt(4096).putInt(0)
            .put("data".encodeToByteArray()).putLong(12 + 4096L).put(ByteArray(4096) { 0x69 }).array()
        editAndRescan("sample.dsf", "audio/dsf", dsf)
    }

    @Test fun editAndRescanApe() = editAndRescan("sample.ape", "audio/ape", apeWithoutTags())

    // 合成 APE 描述块只用于标签边界验证，无需可解码的音频帧。
    private fun apeWithoutTags() = littleBuffer(52 + 24 + 4 + 600).put("MAC ".encodeToByteArray())
        .putShort(3990).putShort(0).putInt(52).putInt(24).putInt(4).putInt(0).putInt(600).putInt(0).putInt(0).array()

    private fun littleBuffer(size: Int) = ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN)

    private fun editAndRescan(fixture: String, mime: String, bytes: ByteArray? = null) = runBlocking {
        val cover = pngCover(android.graphics.Color.RED)
        val change = LocalTagPatch("测试标题", "测试歌手", "测试专辑", 2025, "[00:01.00]测试歌词", cover)
        withTagWriteFixture(fixture, mime, bytes) { file, song, player ->
            val before = readLocalMetadata(context, song)
            val message = LocalTagFiller.requestMetadataWrite(context, before, change)
            assertTrue(message, message.contains("排队"))
            awaitTagJobs()
            assertEquals(fixture, before.revision, LocalTagFiller.readRevision(context, song))
            flushTagWrites(player)
            val saved = requireNotNull(LocalMediaStore.find(song.id))
            assertEquals(fixture, change.title, saved.title)
            val tag = requireNotNull(LocalTagReader.read(context, saved.uri, mime, file.name)) { fixture }
            assertEquals(fixture, change.title, tag.title)
            assertEquals(fixture, change.artist, tag.artist)
            assertEquals(fixture, change.album, tag.album)
            assertEquals(fixture, change.year, tag.year)
            val after = readLocalMetadata(context, saved)
            assertEquals(fixture, change.lyrics, after.fileTags.lyrics)
            assertArrayEquals(fixture, cover, after.fileTags.cover)
            LocalTagFiller.requestMetadataWrite(context, after, LocalTagPatch(album = "另一张专辑"))
            awaitTagJobs()
            val partial = readLocalMetadata(context, requireNotNull(LocalMediaStore.find(song.id))).fileTags
            assertEquals(fixture, "另一张专辑", partial.album)
            assertEquals(fixture, change.lyrics, partial.lyrics)
            assertArrayEquals(fixture, cover, partial.cover)
            val edited = requireNotNull(LocalMediaStore.find(song.id))
            val staleScan = edited.copy(title = "旧索引", tagEditId = null)
            assertEquals(edited, preserveLocalEnrichment(staleScan, edited))
            LocalTagFiller.requestMetadataWrite(context, readLocalMetadata(context, edited),
                LocalTagPatch(artist = "", album = "", year = 0, lyrics = "", cover = byteArrayOf()))
            awaitTagJobs()
            val cleared = readLocalMetadata(context, requireNotNull(LocalMediaStore.find(song.id))).fileTags
            assertEquals(fixture, change.title, cleared.title)
            assertTrue(fixture, cleared.artist.isNullOrBlank())
            assertTrue(fixture, cleared.album.isNullOrBlank())
            assertEquals(fixture, 0, cleared.year ?: 0)
            assertTrue(fixture, cleared.lyrics.isNullOrBlank())
            assertNull(fixture, cleared.cover)
        }
    }

    @Test fun metadataWriteRetainsPriorityWhileWaitingForExclusiveAccess() = runBlocking {
        withTagWriteFixture { _, song, player ->
            val track = requireNotNull(player.value.current)
            val draft = readLocalMetadata(context, song)
            val lease = LocalMediaIoCoordinator.acquireRead(context, Uri.parse(song.uri))
            try {
                player.value = PlayerUiState()
                LocalTagFiller.requestMetadataWrite(context, draft, LocalTagPatch(title = "保留修改"))
                withTimeout(5_000) {
                    while (queuedTagWrites().containsKey(song.id)) kotlinx.coroutines.delay(10)
                }
                val lyric = PlayerLyric(track.audioUid, song.title, song.artist, listOf(LyricLine(0, "新歌词")), "local")
                val message = LocalTagFiller.requestLyricWrite(context, track, lyric, song)
                assertTrue(message, message.contains("歌曲信息正在等待写入"))
            } finally {
                lease.close()
            }
            awaitTagJobs()
            assertEquals("保留修改", LocalMediaStore.find(song.id)?.title)
        }
    }

    @Test fun queuedEditRejectsReplacementWithSameLengthAndTimestamp() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val draft = readLocalMetadata(context, song)
            LocalTagFiller.requestMetadataWrite(context, draft, LocalTagPatch(title = "不应写入"))
            awaitTagJobs()
            val replacement = file.readBytes().apply { this[lastIndex] = (last() + 1).toByte() }
            file.writeBytes(replacement)
            assertTrue(file.setLastModified(song.modifiedAt))
            flushTagWrites(player)
            assertArrayEquals(replacement, file.readBytes())
            assertEquals(song.title, LocalMediaStore.find(song.id)?.title)
        }
    }

    @Test fun metadataEditWritesBackToDocumentProvider() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val draft = readLocalMetadata(context, local)
                LocalTagFiller.requestMetadataWrite(context, draft, LocalTagPatch(artist = "文档歌手"))
                flushTagWrites(player)
                assertEquals("文档歌手", LocalMediaStore.find(song.id)?.artist)
                assertEquals("文档歌手", LocalTagReader.read(context, uri.toString(), song.mimeType, file.name)?.artist)
            }
        }
    }

    @Test fun newContainersDeferWriteUntilPlaybackMovesAndPreserveAudio() = runBlocking {
        for ((fixture, mime) in listOf("fixture-lyrics.m4a" to "audio/mp4", "fixture-lyrics.opus" to "audio/opus",
            "scheduling-short-blocks.ogg" to "audio/vorbis")) {
            withTagWriteFixture(fixture, mime) { file, song, player ->
                val track = requireNotNull(player.value.current)
                val before = file.readBytes()
                val line = LyricLine(0, "逐字", translation = "Test", endMs = 200,
                    words = listOf(LyricWord("逐", 0, 100), LyricWord("字", 100, 200)))
                val lyric = PlayerLyric(track.audioUid, song.title, song.artist, listOf(line), "local")
                val message = LocalTagFiller.requestLyricWrite(context, track, lyric, song)
                assertTrue(message, message.contains("排队"))
                awaitTagJobs()
                assertArrayEquals(before, file.readBytes())
                flushTagWrites(player)
                val saved = requireNotNull(LocalMediaStore.find(song.id))
                assertEquals(file.length(), saved.sizeBytes)
                assertEquals(fixture, lyric.lines, LocalTagReader.embeddedLyrics(context, saved.uri)?.parse())
                assertEquals(fixture, detectAudioExtension(file), saved.tagExtension())
                assertTrue(fixture, audioSamples(before, fixture).contentEquals(audioSamples(file.readBytes(), fixture)))
            }
        }
    }

    private fun audioSamples(bytes: ByteArray, fixture: String): ByteArray {
        val input = File(filesRoot, fixture).apply { writeBytes(bytes) }
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            extractor.selectTrack(0)
            val output = ByteArrayOutputStream()
            val sample = ByteBuffer.allocate(64 * 1024)
            while (true) {
                sample.clear()
                val count = extractor.readSampleData(sample, 0)
                if (count < 0) break
                output.write(sample.array(), 0, count)
                if (!extractor.advance()) break
            }
            assertTrue(output.size() > 0)
            return output.toByteArray()
        } finally {
            extractor.release()
        }
    }

    @Test fun queuedLyricWriteRejectsReplacedFileWithOrWithoutRescan() = runBlocking {
        for (rescan in listOf(false, true)) for (empty in listOf(false, true)) withTagWriteFixture { file, song, player ->
            val track = requireNotNull(player.value.current)
            LocalTagFiller.requestLyricWrite(context, track, PlayerLyric(track.uid, song.title, song.artist,
                listOf(LyricLine(0, "旧曲歌词")), "local"), song)
            val replacement = if (empty) byteArrayOf() else InstrumentationRegistry.getInstrumentation().context.assets
                .open("audio/fixture-320.mp3").use { it.readBytes() }
            file.writeBytes(replacement)
            assertTrue(file.setLastModified(song.modifiedAt)) // 同mtime下仍须检测变长或被截断的文件。
            if (rescan) LocalMediaStore.replaceAll(listOf(song.copy(title = "新文件",
                sizeBytes = file.length(), modifiedAt = file.lastModified())))
            val latest = LocalMediaStore.find(song.id)
            player.value = PlayerUiState()
            LocalTagFiller.consider(context, null)
            awaitTagJobs()
            org.junit.Assert.assertArrayEquals(replacement, file.readBytes())
            assertEquals(latest, LocalMediaStore.find(song.id))
        }
    }

    @Test fun embeddedLyricsAndExplicitWriteUseTheSelectedCopyOfAnOnlineTrack() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val otherFile = File(filesRoot, "another-copy.mp3")
            file.copyTo(otherFile)
            DownloadMetadataWriter.write(file, ".mp3", song.title, song.artist, song.album, null,
                EmbeddedLyrics("[00:00.00]当前文件歌词"))
            DownloadMetadataWriter.write(otherFile, ".mp3", song.title, song.artist, song.album, null,
                EmbeddedLyrics("[00:00.00]另一份文件歌词"))
            val selected = song.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            val other = song.copy(id = "another-copy", uri = Uri.fromFile(otherFile).toString(),
                sizeBytes = otherFile.length(), modifiedAt = otherFile.lastModified(), bitrate = 320_000)
            val track = UiTrack.fromOnline(OnlineSong(JSONObject(song.toOnlineSong().raw.toString())
                .put("source", "kw").put("songmid", "same-recording")))
            val activeFile = LocalPlaybackFile(selected.uri, selected)
            val updatedLyric = PlayerLyric(track.uid, song.title, song.artist,
                listOf(LyricLine(0, "只写入选中的文件")), "fixture")
            val unchanged = otherFile.readBytes()
            LocalMediaStore.replaceAll(listOf(selected, other))
            assertEquals(other.id, LocalMediaStore.matchTrack(track)?.id)

            player.value = PlayerUiState(current = track, localPlaybackFile = activeFile)
            assertEquals("当前文件歌词", LyricRepository.embedded(context, track, activeFile)?.lines?.single()?.text)
            LocalTagFiller.requestLyricWrite(context, track, updatedLyric, selected)
            assertTrue(queuedTagWrites().containsKey(selected.id))
            assertFalse(queuedTagWrites().containsKey(other.id))
            flushTagWrites(player)

            assertTrue(requireNotNull(LocalTagReader.embeddedLyrics(context, selected.uri)).plain.contains("只写入选中的文件"))
            assertArrayEquals(unchanged, otherFile.readBytes())
        }
    }

    @Test fun failedAudioSpecificationWriteKeepsIndexAndCanRecover() = runBlocking {
        withTagWriteFixture { _, song, _ ->
            val index = File(filesRoot, "local_media.json")
            val original = index.readBytes()
            val blockedTemp = File(filesRoot, "local_media.json.tmp")
            assertTrue(blockedTemp.mkdir())
            File(blockedTemp, "keep-directory").writeText("block both writes")
            val spec = AudioSpecification("audio/mpeg", 48_000, 192_000)

            val failed = LocalMediaStore.recordAudioSpecification(song, spec)
            withTimeout(5_000) { failed.join() }
            assertFalse(failed.isCancelled)
            assertEquals(song, LocalMediaStore.find(song.id))
            assertArrayEquals(original, index.readBytes())

            assertTrue(blockedTemp.deleteRecursively())
            withTimeout(5_000) { LocalMediaStore.recordAudioSpecification(song, spec).join() }
            LocalMediaStore.init(context)
            val recovered = requireNotNull(LocalMediaStore.find(song.id))
            assertEquals(48_000, recovered.sampleRate)
            assertEquals(192_000, recovered.bitrate)
        }
    }

    @Test fun retryAfterWrittenTagUpdatesOnlyTheIndex() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val resolver = context.contentResolver
                val writesBefore = requireNotNull(resolver.call(uri, "writeCount", null, null)).getInt("count")
                val temp = File(filesRoot, "local_media.json.tmp")
                // 第一次打开临时文件必失败。写入器清理软链后，延迟重试可写入实际文件。
                Files.createSymbolicLink(temp.toPath(), filesRoot.toPath())
                queueLyric(player, local, "一次标签写入，只重试索引")
                flushTagWrites(player)
                val written = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written))
                    .plain.contains("一次标签写入，只重试索引"))
                assertEquals(writesBefore + 1, requireNotNull(resolver.call(uri, "writeCount", null, null)).getInt("count"))
                assertFalse(Files.isSymbolicLink(temp.toPath()))

                LocalMediaStore.init(context)
                val recovered = requireNotNull(LocalMediaStore.find(local.id))
                assertEquals(written.size.toLong(), recovered.sizeBytes)
                assertTrue(recovered.sizeBytes != local.sizeBytes)
            }
        }
    }

    @Test fun sqliteFailureRetriesLocalReferencesAfterIndexCommit() = withLibraryDatabase { database ->
        runBlocking {
            withTagWriteFixture { file, song, _ ->
                UserLibrary.setFavorites(listOf(song.toOnlineSong()), favorite = true)
                val original = readLibraryFixture(database).toString()
                val patch = LocalTagPatch(title = "重试后恢复的标题")
                patchLocalTags(file, ".mp3", patch)
                val edited = song.copy(title = requireNotNull(patch.title), sizeBytes = file.length(),
                    modifiedAt = file.lastModified(), tagEditId = "fixture-edit")
                val index = File(filesRoot, "local_media.json")

                val update = withFailedLibraryWrite(database) {
                    // 首次提交在当前线程执行，移除触发器后才允许延迟重试继续。
                    async(start = CoroutineStart.UNDISPATCHED) { LocalMediaStore.updateMetadata(song, edited) }.also {
                        assertTrue(it.isActive)
                        assertEquals(edited, LocalMediaStore.find(song.id))
                        assertEquals(song.title, UserLibrary.favorites.value.single().name)
                        assertEquals(original, readLibraryFixture(database).toString())
                    }
                }
                val committedIndex = index.readBytes()
                assertEquals(edited, withTimeout(5_000) { update.await() })
                assertArrayEquals(committedIndex, index.readBytes())

                UserLibrary.reloadAfterRestore()
                val favorite = UserLibrary.favorites.value.single()
                assertEquals(edited.title, favorite.name)
                assertEquals(song.localUid(), favorite.uid)
            }
        }
    }

    @Test fun persistentSqliteFailureRecoversLocalReferencesOnUnchangedScan() = withLibraryDatabase { database ->
        runBlocking {
            withTagWriteFixture { file, song, player ->
                withProviderSong(file, song, player) { uri, local ->
                    val reference = local.toOnlineSong()
                    UserLibrary.setFavorites(listOf(reference), favorite = true)
                    val playlist = UserLibrary.createPlaylist("保留的歌单", listOf(reference))
                    UserLibrary.markPlayed(reference)
                    val playedAt = UserLibrary.recents.value.single().raw.getLong("playedAt")
                    val current = readLibraryFixture(database).toString()
                    val previous = readLibraryFixture(libraryBackup(database)).toString()
                    val resolver = context.contentResolver
                    fun writeCount() = requireNotNull(resolver.call(uri, "writeCount", null, null)).getInt("count")
                    val initialWrites = writeCount()
                    val snapshot = readLocalMetadata(context, local)
                    val title = "重扫后恢复的标题"

                    withFailedLibraryWrite(database) {
                        LocalTagFiller.requestMetadataWrite(context, snapshot, LocalTagPatch(title = title))
                        runBlocking { flushTagWrites(player) }
                        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                        val notice = player.value.message.orEmpty()
                        assertTrue(notice, notice.contains("重新扫描可更新索引"))
                        assertLocalReferences(local)
                        assertEquals(current, readLibraryFixture(database).toString())
                        assertEquals(previous, readLibraryFixture(libraryBackup(database)).toString())
                        assertEquals(title, LocalMediaStore.find(local.id)?.title)
                        assertEquals(title, LocalTagReader.read(context, local.uri, local.mimeType, file.name)?.title)
                        assertEquals(initialWrites + 1, writeCount())
                    }

                    val baseline = LocalMediaStore.snapshot()
                    LocalMediaStore.commitScanned(baseline, baseline.songs)
                    UserLibrary.reloadAfterRestore()
                    assertLocalReferences(local.copy(title = title))
                    assertEquals(playlist.id, UserLibrary.playlists.value.single().id)
                    assertEquals(playedAt, UserLibrary.recents.value.single().raw.getLong("playedAt"))
                    assertEquals(initialWrites + 1, writeCount())
                }
            }
        }
    }

    private fun assertLocalReferences(song: LocalSong) {
        val references = listOf(
            UserLibrary.favorites.value.single(),
            UserLibrary.playlists.value.single().songs.single(),
            UserLibrary.recents.value.single(),
        )
        references.forEach { reference ->
            assertEquals(song.localUid(), reference.uid)
            assertEquals(song.title, reference.name)
            assertEquals(song.uri, reference.raw.getString("localUri"))
        }
    }

    @Test fun legacyUnknownFileVersionCanStillWriteAndAcquireRealMetadata() = runBlocking {
        withTagWriteFixture { file, song, player ->
            LocalMediaStore.replaceAll(listOf(song.copy(sizeBytes = 0L, modifiedAt = 0L)))
            val track = requireNotNull(player.value.current)
            LocalTagFiller.requestLyricWrite(context, track, PlayerLyric(track.uid, song.title, song.artist,
                listOf(LyricLine(0, "旧索引仍可写入")), "local"), LocalMediaStore.find(song.id))
            player.value = PlayerUiState()
            LocalTagFiller.consider(context, null)
            awaitTagJobs()
            assertTrue(requireNotNull(LocalTagReader.embeddedLyrics(context, song.uri)).plain.contains("旧索引仍可写入"))
            assertEquals(file.length(), LocalMediaStore.find(song.id)?.sizeBytes)
            assertEquals(file.lastModified(), LocalMediaStore.find(song.id)?.modifiedAt)
        }
    }

    @Test fun queuedLyricWriteRejectsSameSizeProviderReplacementWithOrWithoutRescan() = runBlocking {
        for (rescan in listOf(false, true)) withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                queueLyric(player, local, "不得写到替换文件")
                val replacement = file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
                requireNotNull(context.contentResolver.openOutputStream(uri, "rwt")).use { it.write(replacement) }
                val changedTime = local.modifiedAt + 10_000L
                context.contentResolver.call(uri, "setModified", changedTime.toString(), null)
                if (rescan) LocalMediaStore.replaceAll(listOf(local.copy(title = "替换文件", modifiedAt = changedTime)))
                val latest = LocalMediaStore.find(local.id)

                flushTagWrites(player)

                org.junit.Assert.assertArrayEquals(replacement,
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                assertEquals(latest, LocalMediaStore.find(local.id))
            }
        }
    }

    @Test fun legacyUnknownProviderVersionCanStillWriteAndAcquireRealMetadata() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val legacy = local.copy(sizeBytes = 0L, modifiedAt = 0L)
                LocalMediaStore.replaceAll(listOf(legacy))
                player.value = player.value.copy(localPlaybackFile = LocalPlaybackFile(legacy.uri, legacy))
                queueLyric(player, legacy, "未知版本仍可写入")

                flushTagWrites(player)

                val written = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written))
                    .plain.contains("未知版本仍可写入"))
                val document = androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)!!
                assertEquals(document.length(), LocalMediaStore.find(local.id)?.sizeBytes)
                assertEquals(document.lastModified(), LocalMediaStore.find(local.id)?.modifiedAt)
            }
        }
    }

    @Test fun automaticWriteFailureLeavesTheNextTrackMessageUntouchedAndManualFailureIsVisible() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val current = requireNotNull(player.value.current)
                val next = UiTrack("next-track", "下一首", "另一位歌手", "")
                val nextMessage = "下一首的提示"
                suspend fun switchTrackAndDrainWrites() {
                    player.value = PlayerUiState(current = next, notice = PlaybackNotice(nextMessage))
                    LocalTagFiller.consider(context, next)
                    awaitTagJobs()
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                }

                queueAutomaticWrite(local, lyricOnly = true)
                context.contentResolver.call(uri, "setModified", (local.modifiedAt + 10_000L).toString(), null)
                switchTrackAndDrainWrites()
                assertFalse("版本校验失败的请求应退出队列", queuedTagWrites().containsKey(local.id))
                assertEquals(next, player.value.current)
                assertEquals(nextMessage, player.value.message)

                player.value = PlayerUiState(current = current, localPlaybackFile = LocalPlaybackFile(local.uri, local))
                queueLyric(player, local, "明确请求写入的歌词")
                switchTrackAndDrainWrites()
                assertFalse(queuedTagWrites().containsKey(local.id))
                assertEquals(next, player.value.current)
                assertTrue(player.value.message.orEmpty().contains("歌词写入失败"))
                assertArrayEquals(file.readBytes(),
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
            }
        }
    }

    @Test fun automaticWriteStillWarnsIfTheOriginalNeedsRecovery() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val original = file.readBytes()
                queueAutomaticWrite(local, lyricOnly = true)
                // 提供器截断文件后抛错，真实写入会保留原件与待恢复日志。
                context.contentResolver.call(uri, "failNextWrite", null, null)
                flushTagWrites(player)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()

                val pending = File(filesRoot, "local-tag-writes").listFiles()!!.single { File(it, "pending").isFile }
                val backup = File(pending, "original")
                assertArrayEquals(original, backup.readBytes())
                val warning = player.value.message.orEmpty()
                assertTrue(warning.contains("原文件恢复失败"))
                assertTrue(warning.contains(backup.absolutePath))

                LocalTagFiller.recoverInterruptedWrites(context)
                assertFalse(pending.exists())
                assertArrayEquals(original,
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
            }
        }
    }

    @Test fun libraryFillSurvivesReloadAndLeavesAudioAndUnselectedFieldsAlone() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val local = song.copy(album = "", year = 0)
            val original = file.readBytes()
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillFields.value = LocalFillFields.ALBUM
            withAlbumMatch(local) {
                LocalTagFiller.consider(context, track, local)
                awaitTagJobs()
                val enriched = LocalMediaStore.find(local.id)!!
                assertEquals("目录专辑", enriched.album)
                assertEquals(0, enriched.year)
                assertTrue(enriched.infoFilled)
                assertFalse(queuedTagWrites().containsKey(local.id))
                val reloaded = LocalSong.fromJson(enriched.toJson())!!
                assertEquals("目录专辑", preserveLocalEnrichment(local, reloaded).album)
                assertFalse(shouldFillLocalInfo(reloaded))
                assertTrue(shouldFillLocalInfo(reloaded, LocalFillOptions(writeFile = true)))
                flushTagWrites(player)
                assertArrayEquals(original, file.readBytes())
            }
        }
    }

    @Test fun writingAfterLibraryFillUsesMissingApeTagsAndKeepsExistingValues() = runBlocking {
        withTagWriteFixture("sample.ape", "audio/ape", apeWithoutTags()) { file, song, player ->
            patchLocalTags(file, ".ape", LocalTagPatch(artist = song.artist, year = 2012))
            val original = file.readBytes()
            val audio = apeAudioDigest(file)
            val local = song.copy(album = "", year = 2012, sizeBytes = file.length(), modifiedAt = file.lastModified())
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillFields.value = LocalFillFields.ALBUM or LocalFillFields.YEAR

            withAlbumMatch(local) {
                LocalTagFiller.consider(context, track, local)
                awaitTagJobs()
            }
            val enriched = requireNotNull(LocalMediaStore.find(local.id))
            assertEquals("目录专辑", enriched.album)
            assertTrue(enriched.infoFilled)
            assertArrayEquals(original, file.readBytes())
            val snapshot = readLocalMetadata(context, enriched, requireReadable = true)
            assertNull(snapshot.fileTags.album)
            assertEquals("目录专辑", snapshot.editorTags.album)
            assertTrue(snapshot.fileGaps(LocalFillFields.ALBUM).album)

            MeloraSettings.localFillWriteFile.value = true
            player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, enriched))
            withAlbumMatch(enriched) {
                LocalTagFiller.consider(context, track, enriched)
                awaitTagJobs()
                assertTrue(queuedTagWrites().containsKey(local.id))
                assertFalse(requireNotNull(LocalMediaStore.find(local.id)).infoFilled)
                assertArrayEquals(original, file.readBytes())
                flushTagWrites(player)
            }

            val tags = requireNotNull(file.inputStream().use { readApeTags(it.channel) })
            assertEquals("目录专辑", tags.album)
            assertEquals(song.artist, tags.artist)
            assertEquals(2012, tags.year)
            assertArrayEquals(audio, apeAudioDigest(file))
            assertTrue(requireNotNull(LocalMediaStore.find(local.id)).infoFilled)
        }
    }

    @Test fun unreadableApeTagsLeaveExistingFileUntouched() = runBlocking {
        withTagWriteFixture("sample.ape", "audio/ape", apeWithoutTags()) { file, song, player ->
            patchLocalTags(file, ".ape", LocalTagPatch(album = "原有专辑"))
            val original = file.readBytes()
            withProviderSong(file, song.copy(album = "", probedDocumentName = "sample.ape"), player) { uri, local ->
                val resolver = context.contentResolver
                val track = requireNotNull(player.value.current)
                MeloraSettings.localAutoFillInfo.value = true
                MeloraSettings.localFillWriteFile.value = true
                MeloraSettings.localFillFields.value = LocalFillFields.ALBUM
                withAlbumMatch(local) {
                    // 首次读取可以计算文件摘要，后续真实标签读取才失败。
                    resolver.call(uri, "limitReads", "1", null)
                    try {
                        LocalTagFiller.consider(context, track, local)
                        awaitTagJobs()
                        assertFalse(queuedTagWrites().containsKey(local.id))
                        assertFalse(requireNotNull(LocalMediaStore.find(local.id)).infoFilled)
                    } finally {
                        resolver.call(uri, "limitReads", "-1", null)
                    }
                    flushTagWrites(player)
                }
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }
    }

    @Test fun libraryArtworkAndTimedLyricsSurviveCacheClearingButNotAnAudioReplacement() = runBlocking {
        withTagWriteFixture { file, song, _ ->
            file.writeBytes(audioAfterId3(file.readBytes()))
            val local = song.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            val text = "[00:00.000]<00:00.000>时<00:00.300>间<00:00.600>"
            val patch = LocalTagPatch(cover = pngCover(android.graphics.Color.BLUE), lyrics = text)
            val result = saveLibraryPatch(context, local, patch)
            val reloaded = LocalSong.fromJson(result.toJson())!!
            LocalMediaStore.replaceAll(listOf(reloaded))
            LocalTagReader.clearCoverCache(context)
            LyricRepository.clear(context)
            assertEquals(text, reloaded.libraryLyricText(context))
            assertTrue(LocalTagReader.isUsableCoverUri(requireNotNull(reloaded.coverUri)))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            val lyric = LyricRepository.observe(context, track, LocalPlaybackFile(local.uri, local)).first()
            assertEquals("曲库补全", lyric?.source)
            assertEquals(2, requireNotNull(lyric).lines.first().words.size)
            val replacement = preserveLocalEnrichment(local.copy(modifiedAt = local.modifiedAt + 1), reloaded)
            assertNull(replacement.libraryLyrics)
            assertNull(replacement.coverUri)
        }
    }

    @Test fun quickSkipAndDisabledWritingDoNotChangeTheFile() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val original = file.readBytes()
            val local = song.copy(album = "")
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillFields.value = LocalFillFields.ALBUM
            withAlbumMatch(local) {
                LocalTagFiller.consider(context, track, local)
                flushTagWrites(player)
                assertEquals("", LocalMediaStore.find(local.id)?.album)
                player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
                queueAutomaticWrite(local.copy(album = "未确认"), lyricOnly = false)
                assertTrue(queuedTagWrites().containsKey(local.id))
                MeloraSettings.localFillWriteFile.value = false
                flushTagWrites(player)
                assertFalse(queuedTagWrites().containsKey(local.id))
                assertArrayEquals(original, file.readBytes())
            }
        }
    }

    @Test fun fileModeFillsOnlyAfterPlaybackMovesAndKeepsManualBlanks() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val original = id3Tag(id3Frame("TPE1", byteArrayOf(3) + "测试歌手".toByteArray())) + audioAfterId3(file.readBytes())
            file.writeBytes(original)
            val local = song.copy(album = "", sizeBytes = file.length(), modifiedAt = file.lastModified(),
                tagEditId = "0123456789abcdef", manualFields = LocalFillFields.YEAR)
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillWriteFile.value = true
            MeloraSettings.localFillFields.value = LocalFillFields.ALBUM or LocalFillFields.YEAR
            withAlbumMatch(readLocalMetadata(context, local).local) {
                LocalTagFiller.consider(context, track, local)
                awaitTagJobs()
                assertTrue(queuedTagWrites().containsKey(local.id))
                assertArrayEquals(original, file.readBytes())
                flushTagWrites(player)
                assertEquals("目录专辑", LocalTagReader.read(context, local.uri)?.album)
                val saved = requireNotNull(LocalMediaStore.find(local.id))
                assertEquals(0, saved.year)
                assertEquals(LocalFillFields.YEAR, saved.manualFields)
                assertArrayEquals(audioAfterId3(original), audioAfterId3(file.readBytes()))
            }
        }
    }

    @Test fun wordPreferenceWorksWithoutAutoFillAndDoesNotReuseTheOtherMatchingPolicy() = runBlocking {
        withTagWriteFixture { file, song, _ ->
            val original = audioAfterId3(file.readBytes())
            file.writeBytes(original)
            val local = song.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            val playback = LocalPlaybackFile(local.uri, local)
            MeloraSettings.localFillFields.value = LocalFillFields.ALBUM
            withLyricMatches(local) {
                val gaps = localInfoGaps(local, hasCover = true, hasLyric = false, fields = LocalFillFields.LYRICS)
                for (enabled in listOf(false, true, false)) {
                    MeloraSettings.localFillWordLyrics.value = enabled
                    val lyric = requireNotNull(LyricRepository.observe(context, track, playback).last())
                    assertEquals(enabled, lyric.lines.single().words.isNotEmpty())
                    assertEquals(lyric, LyricRepository.candidate(context, track, playback))
                    val draft = requireNotNull(LocalTagFiller.suggest(context, local, gaps)?.lyrics)
                    assertEquals(enabled, com.leyu.melora.playback.LyricParser.parse(draft).single().words.isNotEmpty())
                }
                assertFalse(MeloraSettings.localAutoFillInfo.value)
                assertEquals(local, LocalMediaStore.find(local.id))
                assertArrayEquals(original, file.readBytes())
            }
        }
    }

    @Test fun ordinaryLibraryLyricsCanGainTimingForPlaybackWithoutChangingTheSavedText() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val original = audioAfterId3(file.readBytes())
            file.writeBytes(original)
            val local = song.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            val track = UiTrack.fromOnline(local.toOnlineSong())
            val playback = LocalPlaybackFile(local.uri, local)
            LocalMediaStore.replaceAll(listOf(local))
            player.value = PlayerUiState(current = track, localPlaybackFile = playback)
            MeloraSettings.localFillFields.value = LocalFillFields.LYRICS
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillWordLyrics.value = false
            withLyricMatches(local) {
                LocalTagFiller.consider(context, track, local)
                awaitTagJobs()
                val filled = requireNotNull(LocalMediaStore.find(local.id))
                val saved = requireNotNull(filled.libraryLyricText(context))
                assertFalse(saved.contains('<'))
                // 首个平台现在有完整逐字，但与刚保存的本地正文不符，仍须查找能对齐的候选。
                val wrong = OnlineSong(JSONObject(local.toOnlineSong().raw.toString()).put("source", "kw"))
                OnlineCache.put(SourceResolver.LYRIC_LOOKUP_PREFIX + wrong.audioUid,
                    OnlineLyric("[00:01.00]<0,600>错版", source = "kw", song = wrong))
                for (enabled in listOf(false, true, false)) {
                    MeloraSettings.localFillWordLyrics.value = enabled
                    val lyric = requireNotNull(LyricRepository.observe(context, track, playback).last())
                    assertEquals("时间", lyric.lines.single().text)
                    assertEquals(enabled, lyric.lines.single().words.isNotEmpty())
                    assertEquals(saved, filled.libraryLyricText(context))
                }
                assertArrayEquals(original, file.readBytes())
            }
        }
    }

    /** 主平台只有普通歌词，其他平台提供同一首的逐字时间。全部命中测试缓存。 */
    private suspend fun withLyricMatches(local: LocalSong, block: suspend () -> Unit) {
        val song = local.toOnlineSong()
        val base = OnlineSong(JSONObject(song.raw.toString()).put("source", "kw"))
        val keys = mutableListOf<String>()
        LyricRepository.clear(context)
        try {
            for (source in PlatformSource.musicIds) {
                val match = SourceResolver.matchingCacheKey(song, source, "local:")
                keys += match
                OnlineCache.put(match, listOf(base))
                val candidate = OnlineSong(JSONObject(base.raw.toString()).put("source", source))
                val key = SourceResolver.matchingCacheKey(base, source)
                keys += key
                OnlineCache.put(key, listOf(candidate))
                OnlineCache.put(SourceResolver.LYRIC_LOOKUP_PREFIX + candidate.audioUid, OnlineLyric(
                    lyric = "[00:01.00]时间", source = source, song = candidate,
                    lxlyric = if (source == "kw") "" else "[00:01.00]<0,300>时<300,300>间",
                ))
            }
            block()
        } finally {
            keys.forEach { OnlineCache.clear(it) }
            LyricRepository.clear(context)
        }
    }

    private suspend fun withAlbumMatch(local: LocalSong, block: suspend () -> Unit) {
        val song = local.toOnlineSong()
        val keys = PlatformSource.musicIds.map { source ->
            SourceResolver.matchingCacheKey(song, source, "local:").also { key ->
                val result = JSONObject(song.raw.toString()).put("source", source)
                    .put("albumName", "目录专辑").put("releaseDate", "2016-05-01")
                OnlineCache.put(key, listOf(OnlineSong(result)))
            }
        }
        try { block() } finally { keys.forEach { OnlineCache.clear(it) } }
    }

    @Test fun replayKeepsEmbeddedCoverAndSkipsWritingWhenNoMissingTagCanBeFilled() = runBlocking {
        for (year in listOf(0, 2001)) withTagWriteFixture { file, song, player ->
            val original = id3Tag(id3Frame("APIC", apicBody(3, "front", 0xFF336699.toInt())),
                id3Frame("USLT", usltBody("已有歌词"))) + audioAfterId3(file.readBytes())
            file.writeBytes(original)
            assertTrue(file.setLastModified(1_700_000_000_000L))
            val local = song.copy(year = year, sizeBytes = file.length(), modifiedAt = file.lastModified())
            LocalMediaStore.replaceAll(listOf(local))
            val track = UiTrack.fromOnline(local.toOnlineSong())
            val keys = PlatformSource.musicIds.map { source ->
                SourceResolver.matchingCacheKey(local.toOnlineSong(), source, "local:").also { key ->
                    OnlineCache.put(key, listOf(OnlineSong(JSONObject(local.toOnlineSong().raw.toString()).put("source", source).put("albumName", ""))))
                }
            }
            MeloraSettings.localAutoFillInfo.value = true
            try {
                repeat(2) {
                    player.value = PlayerUiState(current = track, localPlaybackFile = LocalPlaybackFile(local.uri, local))
                    LocalTagFiller.consider(context, track, local)
                    awaitTagJobs()
                    assertFalse("没有可写的新字段", queuedTagWrites().containsKey(song.id))
                    flushTagWrites(player)
                }
                val indexed = requireNotNull(LocalMediaStore.find(song.id))
                assertFalse(shouldFillLocalInfo(indexed))
                assertTrue(LocalTagReader.isUsableCoverUri(requireNotNull(indexed.coverUri)))
                assertEquals(local.modifiedAt, file.lastModified())
                assertArrayEquals(original, file.readBytes())
            } finally { keys.forEach { OnlineCache.clear(it) } }
        }
    }

    @Test fun automaticNonCoverUpdatesPreserveEveryOriginalApicFrameAndAudio() = runBlocking {
        for (provider in listOf(false, true)) for (lyricOnly in listOf(false, true)) {
            withTagWriteFixture { file, song, player ->
                val audio = audioAfterId3(file.readBytes())
                val existingLyric = id3Frame("USLT", usltBody("原有歌词"))
                val original = id3Tag(
                    id3Frame("APIC", apicBody(3, "front-original", 0xFF336699.toInt())),
                    id3Frame("APIC", apicBody(4, "back-original", 0xFF993366.toInt())),
                    existingLyric,
                ) + audio
                file.writeBytes(original)
                val prepared = song.copy(album = "补全专辑", sizeBytes = file.length(), modifiedAt = file.lastModified())
                suspend fun exercise(local: LocalSong) {
                    // 必须确实可解出封面，避免旧代码因解码失败而侥幸不重写 APIC。
                    assertNotNull(LocalTagReader.embeddedPicture(context, local.uri))
                    queueAutomaticWrite(local, lyricOnly)
                    flushTagWrites(player)
                    val written = if (provider) requireNotNull(context.contentResolver.openInputStream(
                        android.net.Uri.parse(local.uri))).use { it.readBytes() } else file.readBytes()
                    val before = id3Frames(original, "APIC")
                    val after = id3Frames(written, "APIC")
                    assertEquals(2, after.size)
                    before.zip(after).forEach { (expected, actual) -> org.junit.Assert.assertArrayEquals(expected, actual) }
                    org.junit.Assert.assertArrayEquals(audio, audioAfterId3(written))
                    if (lyricOnly) {
                        assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written))
                            .plain.contains("新增歌词"))
                    } else {
                        org.junit.Assert.assertArrayEquals(existingLyric, id3Frames(written, "USLT").single())
                        assertEquals("补全专辑", requireNotNull(LocalTagReader.read(context, local.uri)).album)
                    }
                }
                if (provider) withProviderSong(file, prepared, player) { _, local -> exercise(local) }
                else {
                    LocalMediaStore.replaceAll(listOf(prepared))
                    exercise(prepared)
                }
            }
        }
    }

    @Test fun lazyRecoveryAndStartupBeforeIndexLoadBothAllowAFreshProviderLyricWrite() = runBlocking {
        for (startup in listOf(false, true)) withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val root = prepareInterruptedProviderWrite(uri, file.readBytes())
                if (startup) {
                    resetIndex() // Application 实际在本地索引加载前恢复文件。
                    LocalTagFiller.recoverInterruptedWrites(context)
                    assertFalse(root.exists())
                    val receipt = File(filesRoot, "local-tag-writes").listFiles()!!
                        .single { it.name.startsWith("restored-") && it.extension == "json" }
                    val version = JSONObject(receipt.readText())
                    assertEquals(uri.toString(), version.getString("uri"))
                    assertEquals(local.sizeBytes, version.getLong("sizeBytes"))
                    assertEquals(androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)!!.lastModified(),
                        version.getLong("modifiedAt"))
                    seedIndex(local) // 持久化索引仍是恢复前的 mtime。
                }
                queueLyric(player, local, "恢复后新写入")

                flushTagWrites(player)

                assertFalse(root.exists())
                val written = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written))
                    .plain.contains("恢复后新写入"))
            }
        }
    }

    @Test fun aConfirmedProviderRestoreDoesNotExemptLaterSameSizeReplacement() = runBlocking {
        withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                prepareInterruptedProviderWrite(uri, file.readBytes())
                LocalTagFiller.recoverInterruptedWrites(context)
                queueLyric(player, local, "恢复凭据不能放行外部修改")
                val replacement = file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
                val document = androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)!!
                val changedTime = document.lastModified() + 10_000L
                requireNotNull(context.contentResolver.openOutputStream(uri, "rwt")).use { it.write(replacement) }
                context.contentResolver.call(uri, "setModified", changedTime.toString(), null)

                flushTagWrites(player)

                org.junit.Assert.assertArrayEquals(replacement,
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                assertEquals(local, LocalMediaStore.find(local.id))
            }
        }
    }

    @Test fun recoveryWithTemporarilyUnknownMetadataRequiresIdenticalContentWhenMetadataReturns() = runBlocking {
        for (replaced in listOf(false, true)) withTagWriteFixture { file, song, player ->
            withProviderSong(file, song, player) { uri, local ->
                val root = prepareInterruptedProviderWrite(uri, file.readBytes())
                context.contentResolver.call(uri, "hideMetadata", null, null)
                LocalTagFiller.recoverInterruptedWrites(context)
                assertFalse(root.exists())
                val receipt = File(filesRoot, "local-tag-writes").listFiles()!!
                    .single { it.name.startsWith("restored-") && it.extension == "json" }
                val version = JSONObject(receipt.readText())
                assertTrue(version.isNull("modifiedAt"))
                assertEquals(64, version.getString("sha256").length)
                seedIndex(local) // 从磁盘重载，不能依赖任何进程内“刚恢复过”标记。
                context.contentResolver.call(uri, "showMetadata", null, null)
                val replacement = file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
                if (replaced) {
                    val time = androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)!!.lastModified() + 10_000L
                    requireNotNull(context.contentResolver.openOutputStream(uri, "rwt")).use { it.write(replacement) }
                    context.contentResolver.call(uri, "setModified", time.toString(), null)
                }
                queueLyric(player, local, "版本恢复可见后仍可新写入")

                flushTagWrites(player)

                val written = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                if (replaced) {
                    org.junit.Assert.assertArrayEquals(replacement, written)
                    assertEquals(local, LocalMediaStore.find(local.id))
                } else assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written))
                    .plain.contains("版本恢复可见后仍可新写入"))
            }
        }
    }

    @Test fun restoredProviderTimestampDoesNotBlockANewLyricWrite() = runBlocking {
        withTagWriteFixture { file, song, player ->
            val uri = android.net.Uri.parse("content://${InstrumentationRegistry.getInstrumentation().context.packageName}.local-tag-fixture/document")
            val resolver = context.contentResolver
            resolver.call(uri, "reset", null, null)
            try {
                val original = file.readBytes()
                requireNotNull(resolver.openOutputStream(uri, "rwt")).use { it.write(original) }
                val previousTime = 1_600_000_000_000L
                resolver.call(uri, "setModified", previousTime.toString(), null)
                val local = song.copy(uri = uri.toString(), sizeBytes = original.size.toLong(), modifiedAt = previousTime)
                LocalMediaStore.replaceAll(listOf(local))
                player.value = PlayerUiState(current = UiTrack.fromOnline(local.toOnlineSong()), localPlaybackFile = LocalPlaybackFile(local.uri, local))
                val root = File(filesRoot, "local-tag-writes/restore-retry").apply { mkdirs() }
                ContentTagWrite(root).use { transaction ->
                    transaction.original.writeBytes(original)
                    transaction.rewritten.writeText("interrupted replacement")
                    resolver.call(uri, "failNextWrite", null, null)
                    org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                        transaction.overwrite(uri.toString(), { requireNotNull(resolver.openInputStream(uri)) }) {
                            requireNotNull(resolver.openOutputStream(uri, "rwt"))
                        }
                    }
                }
                LocalTagFiller.recoverInterruptedWrites(context)
                assertFalse(root.exists())
                val document = androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)!!
                assertTrue(document.lastModified() != previousTime)
                assertEquals(local.sizeBytes, document.length())
                val track = requireNotNull(player.value.current)
                LocalTagFiller.requestLyricWrite(context, track, PlayerLyric(track.uid, song.title, song.artist,
                    listOf(LyricLine(0, "恢复后仍可写入")), "local"), local)
                player.value = PlayerUiState()
                LocalTagFiller.consider(context, null)
                awaitTagJobs()
                val written = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                assertTrue(requireNotNull(LocalTagReader.embeddedLyricsFromBytes(written)).plain.contains("恢复后仍可写入"))
            } finally { resolver.call(uri, "reset", null, null) }
        }
    }

    @Test fun declinedAutomaticWriteDoesNotRestartButManualRetryStillWrites() = runBlocking {
        withTagWriteFixture { file, song, player ->
            @Suppress("UNCHECKED_CAST")
            val declined = LocalTagFiller.javaClass.getDeclaredField("authorizationDeclined")
                .apply { isAccessible = true }.get(LocalTagFiller) as MutableSet<String>
            val job = LocalTagFiller.javaClass.getDeclaredField("filling").apply { isAccessible = true }
            MeloraSettings.localAutoFillInfo.value = true
            MeloraSettings.localFillWriteFile.value = true
            declined += song.id
            try {
                LocalMediaIoCoordinator.withWrite(context, android.net.Uri.fromFile(file)) {
                    LocalTagFiller.consider(context, requireNotNull(player.value.current), song)
                    assertFalse("已拒绝授权的自动请求不能再次进入标签读取/网络匹配", job.get(LocalTagFiller) != null)
                }
                val track = requireNotNull(player.value.current)
                LocalTagFiller.requestLyricWrite(context, track, PlayerLyric(track.uid, song.title, song.artist,
                    listOf(LyricLine(0, "明确手动重试")), "local"), song)
                assertFalse(song.id in declined)
                player.value = PlayerUiState()
                LocalTagFiller.consider(context, null)
                awaitTagJobs()
                assertTrue(requireNotNull(LocalTagReader.embeddedLyrics(context, song.uri))
                    .plain.contains("明确手动重试"))
                assertEquals(file.length(), LocalMediaStore.find(song.id)?.sizeBytes)
            } finally { declined.remove(song.id) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun withTagWriteFixture(
        fixture: String = "fixture-128.mp3",
        mime: String = "audio/mpeg",
        bytes: ByteArray? = null,
        block: suspend (File, LocalSong, MutableStateFlow<PlayerUiState>) -> Unit,
    ) {
        val player = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val before = player.value
        val auto = MeloraSettings.localAutoFillInfo.value
        val wordLyrics = MeloraSettings.localFillWordLyrics.value
        val options = LocalFillOptions()
        MeloraSettings.localFillFields.value = LocalFillFields.ALL
        MeloraSettings.localFillWriteFile.value = false
        MeloraSettings.localFillWifiOnly.value = false
        val file = File(filesRoot, "tag-boundary." + fixture.substringAfterLast('.'))
        if (bytes != null) file.writeBytes(bytes)
        else InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$fixture")
            .use { input -> file.outputStream().use(input::copyTo) }
        val song = testSong("boundary").copy(uri = file.toURI().toString(), sizeBytes = file.length(), mimeType = mime,
            modifiedAt = file.lastModified(), folder = file.parent.orEmpty())
        LocalMediaStore.replaceAll(listOf(song))
        MeloraSettings.localAutoFillInfo.value = false
        player.value = PlayerUiState(current = UiTrack.fromOnline(song.toOnlineSong()), localPlaybackFile = LocalPlaybackFile(song.uri, song))
        try { block(file, song, player) } finally {
            MeloraSettings.localAutoFillInfo.value = false
            val jobs = tagScope().coroutineContext[Job]!!.children.toList()
            jobs.forEach { it.cancel() }
            withTimeout(5_000) { jobs.forEach { it.join() } }
            // 写入失败或断言提前退出时，不把本例的延迟请求泄漏到下一例。
            for (name in listOf("pendingWrites", "manualWrites", "authorizationDeclined", "writeFailureNotified", "retryAfter")) {
                val value = LocalTagFiller.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(LocalTagFiller)
                when (value) {
                    is MutableMap<*, *> -> value.remove(song.id)
                    is MutableSet<*> -> value.remove(song.id)
                }
            }
            player.value = before
            MeloraSettings.localAutoFillInfo.value = auto
            MeloraSettings.localFillWordLyrics.value = wordLyrics
            MeloraSettings.localFillFields.value = options.fields
            MeloraSettings.localFillWriteFile.value = options.writeFile
            MeloraSettings.localFillWifiOnly.value = options.wifiOnly
        }
    }

    private fun tagScope() = LocalTagFiller.javaClass.getDeclaredField("scope").apply { isAccessible = true }
        .get(LocalTagFiller) as CoroutineScope

    private suspend fun awaitTagJobs() {
        withTimeout(5_000) { tagScope().coroutineContext[Job]!!.children.toList().forEach { it.join() } }
    }

    private suspend fun withProviderSong(
        file: File,
        song: LocalSong,
        player: MutableStateFlow<PlayerUiState>,
        block: suspend (android.net.Uri, LocalSong) -> Unit,
    ) {
        val uri = android.net.Uri.parse("content://${InstrumentationRegistry.getInstrumentation().context.packageName}.local-tag-fixture/document")
        val resolver = context.contentResolver
        resolver.call(uri, "reset", null, null)
        try {
            requireNotNull(resolver.openOutputStream(uri, "rwt")).use { it.write(file.readBytes()) }
            val previousTime = 1_600_000_000_000L
            resolver.call(uri, "setModified", previousTime.toString(), null)
            val local = song.copy(uri = uri.toString(), sizeBytes = file.length(), modifiedAt = previousTime)
            LocalMediaStore.replaceAll(listOf(local))
            player.value = PlayerUiState(current = UiTrack.fromOnline(local.toOnlineSong()), localPlaybackFile = LocalPlaybackFile(local.uri, local))
            block(uri, local)
        } finally { resolver.call(uri, "reset", null, null) }
    }

    private fun queueLyric(player: MutableStateFlow<PlayerUiState>, song: LocalSong, text: String) {
        val track = requireNotNull(player.value.current)
        LocalTagFiller.requestLyricWrite(context, track, PlayerLyric(track.uid, song.title, song.artist,
            listOf(LyricLine(0, text)), "local"), song)
    }

    private suspend fun flushTagWrites(player: MutableStateFlow<PlayerUiState>) {
        player.value = PlayerUiState()
        LocalTagFiller.consider(context, null)
        awaitTagJobs()
    }

    private fun queueAutomaticWrite(song: LocalSong, lyricOnly: Boolean) {
        MeloraSettings.localAutoFillInfo.value = true
        MeloraSettings.localFillWriteFile.value = true
        val patch = if (lyricOnly) LocalTagPatch(lyrics = "[00:00.000]新增歌词") else LocalTagPatch(album = song.album)
        val edit = LocalMetadataEdit(LocalTagFiller.readRevision(context, song), patch)
        LocalTagFiller.queueAutomaticWrite(song, edit, LocalFillOptions(), resolved = true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun queuedTagWrites(): MutableMap<String, Any> =
        LocalTagFiller.javaClass.getDeclaredField("pendingWrites").apply { isAccessible = true }
            .get(LocalTagFiller) as MutableMap<String, Any>

    private fun prepareInterruptedProviderWrite(uri: android.net.Uri, original: ByteArray): File {
        val directory = Files.createTempDirectory(File(filesRoot, "local-tag-writes").apply { mkdirs() }.toPath(), "fixture-").toFile()
        ContentTagWrite(directory).use { transaction ->
            transaction.original.writeBytes(original)
            transaction.rewritten.writeText("interrupted replacement")
            context.contentResolver.call(uri, "failNextWrite", null, null)
            org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                val resolver = context.contentResolver
                transaction.overwrite(uri.toString(), { requireNotNull(resolver.openInputStream(uri)) }) {
                    requireNotNull(resolver.openOutputStream(uri, "rwt"))
                }
            }
        }
        assertTrue(File(directory, "pending").isFile)
        return directory
    }

    private fun pngCover(color: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val image = ByteArrayOutputStream()
        try {
            bitmap.eraseColor(color)
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, image))
        } finally { bitmap.recycle() }
        return image.toByteArray()
    }

    private fun apicBody(type: Int, description: String, color: Int): ByteArray =
        byteArrayOf(3) + "image/png".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, type.toByte()) +
            description.toByteArray(Charsets.UTF_8) + byteArrayOf(0) + pngCover(color)

    private fun id3Frames(bytes: ByteArray, id: String): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        val end = 10 + id3Size(bytes, 6)
        var offset = 10
        while (offset + 10 <= end && bytes[offset] != 0.toByte()) {
            val size = if (bytes[3].toInt() == 4) id3Size(bytes, offset + 4)
                else ByteBuffer.wrap(bytes, offset + 4, 4).int
            require(size >= 0 && offset + 10 + size <= end)
            if (String(bytes, offset, 4, Charsets.US_ASCII) == id) result += bytes.copyOfRange(offset, offset + 10 + size)
            offset += 10 + size
        }
        return result
    }

    private fun audioAfterId3(bytes: ByteArray): ByteArray {
        if (bytes.size < 10 || String(bytes, 0, 3, Charsets.US_ASCII) != "ID3") return bytes
        val footer = if (bytes[3].toInt() == 4 && bytes[5].toInt() and 0x10 != 0) 10 else 0
        return bytes.copyOfRange(10 + id3Size(bytes, 6) + footer, bytes.size)
    }

    private fun id3Size(bytes: ByteArray, offset: Int): Int = (0..3).fold(0) { size, index ->
        (size shl 7) or (bytes[offset + index].toInt() and 0x7F)
    }

    @Test
    fun interruptedProviderOverwriteRetriesStartupRecoveryWithoutLosingLyrics() {
        val provider = android.net.Uri.parse(
            "content://${InstrumentationRegistry.getInstrumentation().context.packageName}.local-tag-fixture/document",
        )
        val resolver = context.contentResolver
        val root = File(filesRoot, "local-tag-writes/write-fixture").apply { mkdirs() }
        val rich = "<tt><body><div><p begin=\"1s\">rich</p></div></body></tt>"
        val original = id3Tag(
            id3Frame("USLT", usltBody("plain lyrics")),
            id3Frame("TXXX", txxxBody("LYRICS_TTML", rich)),
        )
        resolver.call(provider, "reset", null, null)
        try {
            requireNotNull(resolver.openOutputStream(provider, "rwt")).use { it.write(original) }
            ContentTagWrite(root).use { transaction ->
                transaction.original.writeBytes(original)
                transaction.rewritten.writeText("replacement")
                resolver.call(provider, "failNextWrite", null, null)
                org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                    transaction.overwrite(provider.toString(), { requireNotNull(resolver.openInputStream(provider)) }) {
                        requireNotNull(resolver.openOutputStream(provider, "rwt"))
                    }
                }
            }
            assertTrue(File(root, "pending").isFile)
            val fromOriginal = requireNotNull(LocalTagReader.embeddedLyrics(
                context, File(root, "original").toURI().toString(),
            ))
            assertEquals("plain lyrics", fromOriginal.plain)
            assertEquals(rich, fromOriginal.ttml)
            resolver.call(provider, "failNextWrite", null, null)
            LocalTagFiller.recoverInterruptedWrites(context)
            assertTrue("提供器暂不可用时不能删除原件", File(root, "original").isFile)
            assertTrue(File(root, "pending").isFile)
            LocalTagFiller.recoverInterruptedWrites(context)
            LocalTagFiller.recoverInterruptedWrites(context)
            val restored = requireNotNull(resolver.openInputStream(provider)).use { it.readBytes() }
            org.junit.Assert.assertArrayEquals(original, restored)
            assertFalse(root.exists())
            val lyrics = requireNotNull(LocalTagReader.embeddedLyricsFromBytes(restored))
            assertEquals("plain lyrics", lyrics.plain)
            assertEquals(rich, lyrics.ttml)
        } finally { resolver.call(provider, "reset", null, null) }
    }

    @Test
    fun id3ScansUsltAndTheNamedTxxxFrameWithoutEarlyReturn() {
        val rich = "<tt><body><div><p begin=\"1s\">rich</p></div></body></tt>"
        val bytes = id3Tag(
            id3Frame("PRIV", byteArrayOf(1, 2, 3)),
            id3Frame("USLT", usltBody("plain lyrics")),
            id3Frame("TXXX", txxxBody("LYRICS_TTML", rich)),
        )

        val lyrics = requireNotNull(LocalTagReader.embeddedLyricsFromBytes(bytes))

        assertEquals("plain lyrics", lyrics.plain)
        assertEquals(rich, lyrics.ttml)
    }

    @Test
    fun taggedFlacSurvivesPhysicalMetadataRewriteAndStillHasActual24BitFrames() {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open("audio/fixture-24.flac").use { it.readBytes() }
        val prefix = id3Tag(id3Frame("PRIV", byteArrayOf(7, 8, 9)))
        val file = File(cacheRoot, "old-prefixed.flac").apply { writeBytes(prefix + bytes) }
        val uri = Uri.fromFile(file)
        val before = requireNotNull(inspectDownloadAudio(context, uri))
        assertEquals(".flac", detectAudioExtension(file))
        assertEquals("audio/flac", before.spec.mimeType)
        assertEquals(24, before.spec.bitDepth)

        val lyric = EmbeddedLyrics(plain = "[00:01.00]真实 FLAC 歌词")
        DownloadMetadataWriter.write(file, ".flac", "标题", "歌手", "", null, lyric)

        val after = requireNotNull(inspectDownloadAudio(context, uri))
        assertEquals(before.spec.bitDepth, after.spec.bitDepth)
        assertEquals(before.durationMs, after.durationMs)
        assertEquals(lyric, LocalTagReader.embeddedLyrics(context, uri.toString()))
        val rewritten = file.readBytes()
        assertArrayEquals(prefix, rewritten.copyOf(prefix.size))
        assertTrue(sameDownloadedBytes(bytes.inputStream(), rewritten.inputStream(), flac = true))
    }

    @Test
    fun flacScansAllCommentFieldsAndKeepsOrdinaryLyricsAfterTtml() {
        val rich = "<tt><body><div><p begin=\"1s\">rich</p></div></body></tt>"
        val bytes = flacCommentBlock(
            "LYRICS_TTML=$rich",
            "X_UNKNOWN=untouched",
            "UNSYNCED LYRICS=plain lyrics",
        )

        val lyrics = requireNotNull(LocalTagReader.embeddedLyricsFromBytes(bytes))

        assertEquals("plain lyrics", lyrics.plain)
        assertEquals(rich, lyrics.ttml)
    }

    @Test
    fun memoryCoverCacheIsBoundedAndUsesLeastRecentlyUsedEviction() = runBlocking {
        val songs = (0..256).map { testSong("song-$it") }
        songs.dropLast(1).forEach { song ->
            assertNotNull(LocalTagReader.cacheCover(context, song, byteArrayOf(1)))
        }

        assertNotNull(LocalTagReader.coverUri(context, songs.first()))
        assertNotNull(LocalTagReader.cacheCover(context, songs.last(), byteArrayOf(2)))

        val cache = coverCache()
        assertEquals(256, cache.size)
        assertTrue(cache.containsKey(LocalTagReader.coverCacheKey(songs[0])))
        assertFalse(cache.containsKey(LocalTagReader.coverCacheKey(songs[1])))
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 28)
    fun listThumbnailIsSharedAcrossTracksAndDoesNotReplaceEditableArtwork() = runBlocking {
        withTagWriteFixture { file, song, _ ->
            val image = android.graphics.Bitmap.createBitmap(920, 920, android.graphics.Bitmap.Config.ARGB_8888)
            val cover = ByteArrayOutputStream().use {
                image.eraseColor(android.graphics.Color.BLUE)
                image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it)
                image.recycle()
                it.toByteArray()
            }
            DownloadMetadataWriter.write(file, ".mp3", song.title, song.artist, song.album, cover, null)
            val track = song.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            val list = requireNotNull(LocalTagReader.listCoverUri(context, track))
            assertEquals(list, LocalTagReader.listCoverUri(context, track.copy(id = "cue-2")))
            val small = File(requireNotNull(Uri.parse(list).path))
            assertEquals(160, android.graphics.BitmapFactory.decodeFile(small.path).width)
            val original = requireNotNull(LocalTagReader.bestCoverUri(context, LocalPlaybackFile(track.uri, track)))
            assertTrue(original != list)
            assertArrayEquals(cover, File(requireNotNull(Uri.parse(original).path)).readBytes())
            val revised = track.copy(tagEditId = "updated")
            assertTrue(list != LocalTagReader.listCoverUri(context, revised))
            val filled = saveLibraryPatch(context, track, LocalTagPatch(cover = cover))
            val persistent = File(requireNotNull(Uri.parse(filled.coverUri).path))
            val fromLibrary = requireNotNull(LocalTagReader.listCoverUri(context, filled))
            assertTrue(fromLibrary != list && fromLibrary != filled.coverUri)
            LocalTagReader.clearCoverCache(context)
            assertFalse(small.exists())
            assertFalse(LocalTagReader.isUsableCoverUri(fromLibrary))
            assertArrayEquals(cover, persistent.readBytes())
        }
    }

    @Test
    fun recentlyReadCoverSurvivesEvictionAndOldestUnusedIsRemoved() =
        assertRecentlyReadCoverSurvivesEviction(ageMs = 2 * 3_600_000L)

    @Test
    fun aColdIndexKeepsRecentReadsWithoutTouchingFileTimestamps() =
        assertRecentlyReadCoverSurvivesEviction(ageMs = 5 * 60_000L)

    @Test
    fun aWarmIndexKeepsRecentReadsWithoutTouchingFileTimestamps() =
        assertRecentlyReadCoverSurvivesEviction(ageMs = 5 * 60_000L, primeIndex = true)

    @Test
    fun rebuildingAnIndexPreservesTheReadsAlreadyObserved() =
        assertRecentlyReadCoverSurvivesEviction(ageMs = 5 * 60_000L, primeIndex = true, rebuildIndex = true)

    private fun assertRecentlyReadCoverSurvivesEviction(
        ageMs: Long,
        primeIndex: Boolean = false,
        rebuildIndex: Boolean = false,
    ) = runBlocking<Unit> {
        val song = testSong("hot")
        val directory = File(cacheRoot, LOCAL_COVER_CACHE_DIR).apply { mkdirs() }
        val limits = CacheBudget.limits
        val limit = limits.localCoverBytes
        val time = System.currentTimeMillis() - ageMs
        fun fixture(name: String, length: Long, modifiedAt: Long) = File(directory, "$name.img").apply {
            RandomAccessFile(this, "rw").use { it.setLength(length) }
            assertTrue(setLastModified(modifiedAt))
        }
        val hot = fixture(LocalTagReader.coverCacheKey(song), 1, time)
        val cold = fixture("cold", 1, time + 2_000)
        // 用多个普通大小的文件填满当前原图额度，仅让最后 1 字节插入触发一项淘汰。
        val shards = 64
        val remaining = limit - hot.length() - cold.length()
        repeat(shards) { index ->
            val length = remaining / shards + if (index == 0) remaining % shards else 0
            fixture("unused-$index", length, time + 4_000 + index * 100L)
        }
        if (primeIndex) LocalTagReader.trimDisk(context, limit, limits.thumbnailBytes)
        val oldModified = hot.lastModified()

        assertEquals(Uri.fromFile(hot).toString(), LocalTagReader.coverUri(context, song))
        if (ageMs < 3_600_000L) assertEquals(oldModified, hot.lastModified())
        else assertTrue(hot.lastModified() > oldModified)
        if (rebuildIndex) assertTrue(directory.setLastModified(time))

        assertNotNull(LocalTagReader.cacheCover(context, testSong("insert"), byteArrayOf(1)))
        assertTrue(hot.isFile)
        assertFalse(cold.exists())
        val files = directory.listFiles { file -> file.extension == "img" && file.isFile }.orEmpty()
        assertEquals(shards + 2, files.size)
        assertEquals(limit, files.sumOf(File::length))
    }

    @Test
    fun diskCacheIsBoundedByCoverCount() {
        repeat(513) { index ->
            assertNotNull(LocalTagReader.cacheCover(context, testSong("disk-$index"), byteArrayOf(1)))
        }

        val files = File(cacheRoot, LOCAL_COVER_CACHE_DIR).listFiles().orEmpty()
        assertTrue(files.size <= 512)
    }

    @Test
    fun replacingCoverVersionRemovesStaleMemoryUri() {
        val oldSong = testSong("versioned")
        val newSong = oldSong.copy(modifiedAt = 2)
        val unrelated = File(cacheRoot, "$LOCAL_COVER_CACHE_DIR/unrelated.img")

        assertNotNull(LocalTagReader.cacheCover(context, oldSong, byteArrayOf(1)))
        assertNotNull(coverCache()[LocalTagReader.coverCacheKey(oldSong)])
        unrelated.writeBytes(byteArrayOf(9))

        assertNotNull(LocalTagReader.cacheCover(context, newSong, byteArrayOf(2)))

        assertNull(coverCache()[LocalTagReader.coverCacheKey(oldSong)])
        assertNotNull(coverCache()[LocalTagReader.coverCacheKey(newSong)])
        assertFalse(File(cacheRoot, "$LOCAL_COVER_CACHE_DIR/${LocalTagReader.coverCacheKey(oldSong)}.img").exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun diskCacheEvictsTheOldestCoverByModificationTime() {
        val directory = File(cacheRoot, LOCAL_COVER_CACHE_DIR).apply { mkdirs() }
        val baseTime = System.currentTimeMillis() - 3_600_000L
        val oldest = File(directory, "oldest.img").apply {
            writeBytes(byteArrayOf(1))
            assertTrue(setLastModified(baseTime))
        }
        repeat(511) { index ->
            File(directory, "newer-$index.img").apply {
                writeBytes(byteArrayOf(1))
                assertTrue(setLastModified(baseTime + (index + 1L) * 2_000L))
            }
        }

        assertNotNull(LocalTagReader.cacheCover(context, testSong("mtime"), byteArrayOf(2)))

        assertFalse(oldest.exists())
        assertTrue(File(directory, "newer-510.img").exists())
    }

    @Test
    fun diskCacheIsBoundedByByteSize() {
        val directory = File(cacheRoot, LOCAL_COVER_CACHE_DIR).apply { mkdirs() }
        val oversized = File(directory, "oversized.img")
        val limit = CacheBudget.limits.localCoverBytes
        RandomAccessFile(oversized, "rw").use { it.setLength(limit + 1) }
        assertTrue(oversized.setLastModified(System.currentTimeMillis() - 3_600_000L))

        assertNotNull(LocalTagReader.cacheCover(context, testSong("bytes"), byteArrayOf(1)))

        val files = directory.listFiles { file -> file.isFile && file.extension == "img" }.orEmpty()
        assertTrue(files.sumOf(File::length) <= limit)
        assertFalse(oversized.exists())
    }

    @Test
    fun diskCoverIndexRefreshesAfterTheCacheDirectoryChanges() {
        val directory = File(cacheRoot, LOCAL_COVER_CACHE_DIR)
        assertNotNull(LocalTagReader.cacheCover(context, testSong("initial"), byteArrayOf(1)))
        val oversized = File(directory, "external.img")
        val limit = CacheBudget.limits.localCoverBytes
        RandomAccessFile(oversized, "rw").use { it.setLength(limit + 1) }
        val oldTime = System.currentTimeMillis() - 3_600_000L
        assertTrue(oversized.setLastModified(oldTime))
        assertTrue(directory.setLastModified(oldTime))

        val current = requireNotNull(LocalTagReader.cacheCover(context, testSong("current"), byteArrayOf(2)))

        assertFalse(oversized.exists())
        assertTrue(File(requireNotNull(Uri.parse(current).path)).isFile)
    }

    @Test
    fun diskCacheSkipsDirectoriesAndDanglingLinksWhenTrimming() {
        val directory = File(cacheRoot, LOCAL_COVER_CACHE_DIR).apply { mkdirs() }
        val blockedDirectory = File(directory, "blocked.img").apply { mkdirs() }
        val danglingLink = File(directory, "dangling.img").toPath()
        Files.createSymbolicLink(danglingLink, File(directory, "missing.img").toPath())
        val oversized = File(directory, "oversized.img")
        val limit = CacheBudget.limits.localCoverBytes
        RandomAccessFile(oversized, "rw").use { it.setLength(limit + 1) }
        assertTrue(oversized.setLastModified(System.currentTimeMillis() - 3_600_000L))

        assertNotNull(LocalTagReader.cacheCover(context, testSong("bad-entries"), byteArrayOf(1)))

        assertFalse(oversized.exists())
        assertTrue(blockedDirectory.isDirectory)
        assertTrue(Files.isSymbolicLink(danglingLink))
    }

    @Test
    fun coverOfAnUnindexedPlaybackFileIsReadFromItsActualUri() = runBlocking {
        withTagWriteFixture { file, song, _ ->
            val other = File(filesRoot, "same-song.mp3").also { file.copyTo(it) }
            val selectedCover = pngCover(android.graphics.Color.RED)
            val otherCover = pngCover(android.graphics.Color.BLUE)
            DownloadMetadataWriter.write(file, ".mp3", song.title, song.artist, song.album, selectedCover, null)
            DownloadMetadataWriter.write(other, ".mp3", song.title, song.artist, song.album, otherCover, null)
            val indexed = song.copy(uri = Uri.fromFile(other).toString(), sizeBytes = other.length())
            seedIndex(indexed)

            val selectedUri = Uri.fromFile(file).toString()
            val extracted = requireNotNull(LocalTagReader.bestCoverUri(context, LocalPlaybackFile(selectedUri, null)))
            val otherExtracted = requireNotNull(LocalTagReader.bestCoverUri(context, LocalPlaybackFile(indexed.uri, indexed)))
            assertArrayEquals(selectedCover, File(requireNotNull(Uri.parse(extracted).path)).readBytes())
            assertArrayEquals(otherCover, File(requireNotNull(Uri.parse(otherExtracted).path)).readBytes())
        }
    }

    @Test
    fun staleEmbeddedReadCannotCommitAfterClear() {
        val generationField = LocalTagReader::class.java.getDeclaredField("coverGeneration").apply {
            isAccessible = true
        }
        val oldGeneration = generationField.getLong(LocalTagReader)
        val commit = LocalTagReader::class.java.getDeclaredMethod(
            "commitCover",
            Context::class.java,
            String::class.java,
            Long::class.javaPrimitiveType!!,
            ByteArray::class.java,
        ).apply { isAccessible = true }

        LocalTagReader.clearCoverCache(context)

        val result = commit.invoke(
            LocalTagReader,
            context,
            "stale-1",
            oldGeneration,
            byteArrayOf(1, 2, 3),
        ) as String?

        assertNull(result)
        assertFalse(File(cacheRoot, LOCAL_COVER_CACHE_DIR).exists())
        assertTrue(coverCache().isEmpty())
    }

    @Test
    fun clearingCacheRemovesFilesAndInvalidatesIndexedCover() {
        val song = testSong("indexed").copy(infoFilled = true)
        val cached = LocalTagReader.cacheCover(context, song, byteArrayOf(1, 2, 3))
        assertNotNull(cached)
        seedIndex(song.copy(coverUri = cached))

        LocalTagReader.clearCoverCache(context)

        assertFalse(File(cacheRoot, LOCAL_COVER_CACHE_DIR).exists())
        assertNull(LocalMediaStore.find(song.id)?.coverUri)
        assertFalse(LocalMediaStore.find(song.id)?.infoFilled == true)
    }

    private fun id3Tag(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArrayOutputStream()) { output, frame -> output.apply { write(frame) } }.toByteArray()
        return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0) +
            synchsafe(body.size) + body
    }

    private fun id3Frame(id: String, body: ByteArray): ByteArray =
        id.toByteArray(Charsets.ISO_8859_1) + synchsafe(body.size) + byteArrayOf(0, 0) + body

    private fun usltBody(text: String): ByteArray =
        byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + text.toByteArray(Charsets.UTF_8)

    private fun txxxBody(description: String, text: String): ByteArray =
        byteArrayOf(3) + description.toByteArray(Charsets.UTF_8) + byteArrayOf(0) + text.toByteArray(Charsets.UTF_8)

    private fun synchsafe(value: Int): ByteArray = byteArrayOf(
        ((value shr 21) and 0x7F).toByte(),
        ((value shr 14) and 0x7F).toByte(),
        ((value shr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    private fun flacCommentBlock(vararg comments: String): ByteArray {
        val vendor = "test".toByteArray(Charsets.UTF_8)
        val payload = ByteArrayOutputStream().apply {
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vendor.size).array())
            write(vendor)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(comments.size).array())
            comments.forEach { comment ->
                val value = comment.toByteArray(Charsets.UTF_8)
                write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.size).array())
                write(value)
            }
        }.toByteArray()
        require(payload.size <= 0xFFFFFF)
        return "fLaC".toByteArray(Charsets.US_ASCII) + byteArrayOf(
            0x84.toByte(),
            ((payload.size shr 16) and 0xFF).toByte(),
            ((payload.size shr 8) and 0xFF).toByte(),
            (payload.size and 0xFF).toByte(),
        ) + payload
    }

    private fun resetIndex() {
        File(filesRoot, "local_media.json").delete()
        File(filesRoot, "local_media.json.tmp").delete()
        LocalMediaStore.init(context)
    }

    private fun seedIndex(song: LocalSong) {
        File(filesRoot, "local_media.json").writeText(
            JSONObject()
                .put("version", 1)
                .put("savedAt", 0)
                .put("songs", JSONArray().put(song.toJson()))
                .toString(),
        )
        LocalMediaStore.init(context)
    }

    @Suppress("UNCHECKED_CAST")
    private fun coverCache(): Map<String, String> =
        LocalTagReader::class.java.getDeclaredField("coverCache").let { field ->
            field.isAccessible = true
            field.get(LocalTagReader) as Map<String, String>
        }

    private fun testSong(id: String): LocalSong = LocalSong(
        id = id,
        uri = "file:///nonexistent/$id.mp3",
        title = id,
        artist = "测试歌手",
        album = "测试专辑",
        durationMs = 180_000,
        sizeBytes = 1,
        mimeType = "audio/mpeg",
        sampleRate = 44_100,
        bitrate = 320_000,
        modifiedAt = 1,
        addedAt = 1,
        folder = "/nonexistent",
    )
}

private class IsolatedContext(
    base: Context,
    private val isolatedCacheDir: File,
    private val isolatedFilesDir: File,
) : ContextWrapper(base) {
    override fun getCacheDir(): File = isolatedCacheDir
    override fun getFilesDir(): File = isolatedFilesDir
    override fun getApplicationContext(): Context = this
}
