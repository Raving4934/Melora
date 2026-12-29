package com.leyu.melora.playback.local

import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.LocalTagPatch

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.OnlineSong
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaTest {
    @After
    fun tearDown() {
        LocalMediaStore.clear()
        LocalMediaStore.setScanning(false)
        MeloraSettings.localAutoFillInfo.value = false
    }

    @Test fun localIndexReadsLargeRowsInOrderAndRejectsTruncatedBatches() {
        val file = Files.createTempFile("local-index", ".json").toFile()
        try {
            val large = localSong("wide", title = """汉字😀}],"\[""".repeat(8_000))
            val songs = List(480) { localSong("id$it") } + large + localSong("id0")
            val rows = songs.joinToString(",") { it.toJson().toString() }
            val document = """{"unused":[{"id":"skip","uri":"skip"}],"so\u006egs":[null,7,[$rows],$rows],"more":[]}"""
            file.writeText(document)
            assertEquals(songs, LocalMediaStore.readIndex(file))
            file.writeText(document.dropLast(1))
            assertThrows(IOException::class.java) { LocalMediaStore.readIndex(file) }
            file.writeText("""{"songs":[$rows,{"id":"bad"}""")
            assertThrows(IOException::class.java) { LocalMediaStore.readIndex(file) }
            file.writeText("")
            assertThrows(IOException::class.java) { LocalMediaStore.readIndex(file) }
            file.writeText("{" + " ".repeat(32 * 1024 - 1))
            assertThrows(IOException::class.java) { LocalMediaStore.readIndex(file) }
            for (invalid in listOf("{}", """{"songs":{}}""", """{"songs":null}""")) {
                file.writeText(invalid)
                assertThrows(IOException::class.java) { LocalMediaStore.readIndex(file) }
            }
            file.writeText("""{"songs":[]}""")
            assertTrue(LocalMediaStore.readIndex(file).isEmpty())
            file.writeText("""{"songs":[$rows]}""")
            assertEquals(songs, LocalMediaStore.readIndex(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun indexRoundTripsLargeRowsAcrossReopenEditsAndRescans() = withIndexFiles { root, context ->
        val file = File(root, "local_media.json")
        val source = List(420) { localSong("track$it", title = """曲目 $it 😃 ],[ " \\""") }
        LocalMediaStore.init(context)
        LocalMediaStore.replaceAll(source)
        LocalMediaStore.init(context)
        val updated = source.toMutableList()
        updated[179] = updated[179].copy(title = "新标题".repeat(12000))
        updated.add(localSong("extra"))
        LocalMediaStore.replaceAll(updated)
        assertEquals(updated, LocalMediaStore.readIndex(file))
        LocalMediaStore.init(context)
        updated.removeAt(4)
        updated[100] = updated[100].copy(title = "修改后的曲目")
        LocalMediaStore.replaceAll(updated)
        assertEquals(updated, LocalMediaStore.readIndex(file))
        val reordered = updated.take(210).reversed()
        LocalMediaStore.replaceAll(reordered)
        LocalMediaStore.init(context)
        assertEquals(reordered, LocalMediaStore.songs.value)
    }

    @Test
    fun previousIndexBlocksAreOnlyAnEncodingCache() = withIndexFiles { root, context ->
        val file = File(root, "local_media.json")
        val songs = MutableList(64) { localSong("track$it", title = "title-$it") }
        file.writeText(songs.joinToString(prefix = """{"version":1,"songs":[""", postfix = "]}") {
            it.toJson().put("legacy", true).put("sampleRate", "44100").toString()
        })
        LocalMediaStore.init(context)
        songs.add(localSong("extra"))
        LocalMediaStore.replaceAll(songs)
        val first = JSONObject(file.readText()).getJSONArray("songs").getJSONObject(0)
        assertFalse(first.has("legacy"))
        assertTrue(first.get("sampleRate") is Number)

        // 等长损坏、原列表复用和尾部截断均不能把旧字节带入新快照。
        file.writeText(file.readText().replace("title-0", "other-0"))
        songs[36] = songs[36].copy(title = "新标题")
        LocalMediaStore.replaceAll(songs)
        assertEquals(songs, LocalMediaStore.readIndex(file))
        file.writeText(file.readText().take(200))
        songs.removeAt(64)
        LocalMediaStore.replaceAll(songs)
        assertEquals(songs, LocalMediaStore.readIndex(file))
    }

    @Test
    fun stagedChangesInOtherBlocksSurviveAFailedCommitAndRetry() = withIndexFiles { root, context ->
        val songs = List(48) { localSong("id$it", sampleRate = 0) }
        LocalMediaStore.init(context)
        LocalMediaStore.replaceAll(songs)
        val measured = listOf(songs.first().copy(sampleRate = 48000)) + songs.drop(1)
        LocalMediaStore.publishScannedSpecifications(LocalMediaStore.snapshot(), measured)
        val edited = measured.dropLast(1) + measured.last().copy(title = "已编辑")
        val pending = File(root, "local_media.json.tmp").apply { mkdir() }
        assertThrows(IOException::class.java) { LocalMediaStore.replaceAll(edited) }
        val file = File(root, "local_media.json")
        assertEquals(songs, LocalMediaStore.readIndex(file))
        assertEquals(measured, LocalMediaStore.songs.value)
        pending.delete()
        LocalMediaStore.replaceAll(edited)
        assertEquals(edited, LocalMediaStore.readIndex(file))
    }

    @Test
    fun downloadRetriesUnreadIndexAndKeepsOriginalMetadata() = withIndexFiles { root, context ->
        val previous = localSong(id = "previous", infoFilled = true).copy(
            libraryLyrics = "a".repeat(64),
            tagEditId = "b".repeat(16),
            manualFields = LocalFillFields.ALL,
        )
        val document = """{"songs":[${previous.toJson()}]}"""
        val damaged = document.dropLast(1)
        val index = File(root, "local_media.json").apply { writeText(damaged) }
        val downloaded = online(name = "后续下载")
        val spec = AudioSpecification("audio/mpeg", 44_100, 320_000)

        repeat(2) {
            assertThrows(IOException::class.java) { LocalMediaStore.init(context) }
            assertThrows(IOException::class.java) {
                LocalMediaStore.registerDownloaded(downloaded, "file:///download.mp3", spec, 1000, 10, "download.mp3")
            }
            assertEquals(damaged, index.readText())
        }

        index.writeText(document)
        val registered = LocalMediaStore.registerDownloaded(downloaded, "file:///download.mp3", spec, 1000, 10, "download.mp3")
        assertEquals(listOf(previous, registered), LocalMediaStore.songs.value)
        assertEquals(listOf(previous, registered), LocalMediaStore.readIndex(index))
    }

    @Test
    fun firstEnrichmentUsesTheRepairedIndex() = withIndexFiles { root, context ->
        val song = localSong("recovered", sampleRate = 44_100, bitrate = 320_000)
        val file = File(root, "local_media.json").apply { writeText("{") }
        assertThrows(IOException::class.java) { LocalMediaStore.init(context) }
        file.writeText("""{"songs":[${song.toJson()}]}""")
        val totals = mutableListOf<Int>()
        runBlocking { LocalMediaScanner.enrich(context) { _, total -> totals.add(total) } }
        assertEquals(1, totals.first())
        assertEquals(listOf(song), LocalMediaStore.songs.value)
    }

    @Test
    fun completeScanArchivesCorruptIndexAndProtectsItsAttachments() = withIndexFiles { root, context ->
        val lyricId = "a".repeat(64)
        val previous = localSong(id = "previous").copy(libraryLyrics = lyricId)
        val damaged = """{"songs":[${previous.toJson()}]"""
        val index = File(root, "local_media.json").apply { writeText(damaged) }
        val attachment = File(File(root, "local_fill").apply { mkdir() }, "$lyricId.lrc")
        attachment.writeText("旧歌词")
        assertTrue(attachment.setLastModified(1000))
        assertThrows(IOException::class.java) { LocalMediaStore.init(context) }
        val baseline = LocalMediaStore.snapshot(canRebuild = true)
        val scanned = listOf(localSong(id = "rescanned"))

        assertThrows(IOException::class.java) { LocalMediaStore.commitScanned(baseline, scanned) }
        assertEquals(damaged, index.readText())

        val blocked = File(root, "local_media.json.tmp")
        repeat(2) {
            assertTrue(blocked.mkdir())
            assertThrows(IOException::class.java) { LocalMediaStore.commitScanned(baseline, scanned, canRebuild = true) }
            assertEquals(damaged, index.readText())
            assertTrue(attachment.isFile)
        }
        assertTrue(LocalMediaStore.commitScanned(baseline, scanned, canRebuild = true))
        val recovery = root.listFiles().orEmpty().single { it.extension == "recovery" }
        assertEquals(damaged, recovery.readText())
        assertEquals(scanned, LocalMediaStore.readIndex(index))
        LocalMediaStore.init(context)
        assertFalse(LocalMediaStore.commitScanned(LocalMediaStore.snapshot(), scanned))
        assertTrue(attachment.isFile)

        val changed = damaged.replace("previous", "modified")
        index.writeText(changed)
        assertThrows(IOException::class.java) { LocalMediaStore.init(context) }
        assertTrue(LocalMediaStore.commitScanned(baseline, scanned, canRebuild = true))
        val archives = root.listFiles().orEmpty().filter { it.extension == "recovery" }
        assertEquals(setOf(damaged, changed), archives.map { it.readText() }.toSet())
    }

    @Test
    fun scanDoesNotReplaceAnIndexThatCouldNotBeOpened() = withIndexFiles { root, context ->
        val baseline = LocalMediaStore.snapshot()
        val index = File(root, "local_media.json").apply { mkdir() }
        assertThrows(IOException::class.java) { LocalMediaStore.init(context) }
        assertThrows(IOException::class.java) { LocalMediaStore.snapshot(canRebuild = true) }
        assertThrows(IOException::class.java) {
            LocalMediaStore.commitScanned(baseline, emptyList(), canRebuild = true)
        }
        assertTrue(index.isDirectory)
        assertTrue(root.list().orEmpty().none { it.endsWith(".recovery") })
    }

    @Test
    fun localIndexWriteFailureKeepsPublishedAndPersistedSnapshot() {
        val root = Files.createTempDirectory("local-index-commit").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val target = File(filesDir, "local_media.json").apply { writeText("previous-index") }
        File(filesDir, "local_media.json.tmp").mkdir()
        val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = contextField.get(LocalMediaStore)
        val previousSongs = LocalMediaStore.songs.value
        val existing = localSong(id = "before-write", title = "旧快照")
        val candidate = localSong(id = "after-write", title = "候选快照")

        try {
            contextField.set(LocalMediaStore, null)
            LocalMediaStore.replaceAll(listOf(existing))
            contextField.set(LocalMediaStore, IndexFilesContext(filesDir))

            assertEquals(listOf(existing), LocalMediaStore.songs.value)
            assertThrows(IOException::class.java) {
                LocalMediaStore.replaceAll(listOf(candidate))
            }

            assertEquals(listOf(existing), LocalMediaStore.songs.value)
            assertEquals(existing, LocalMediaStore.find(existing.id))
            assertNull(LocalMediaStore.find(candidate.id))
            assertEquals("previous-index", target.readText())
        } finally {
            contextField.set(LocalMediaStore, null)
            LocalMediaStore.clear()
            if (previousSongs.isNotEmpty()) LocalMediaStore.replaceAll(previousSongs)
            contextField.set(LocalMediaStore, previousContext)
            root.deleteRecursively()
        }
    }

    @Test
    fun enrichmentPublishesBeforeWritingAndAFailedWriteKeepsTheLastDurableEdit() {
        val root = Files.createTempDirectory("local-enrichment-commit").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val target = File(filesDir, "local_media.json")
        val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = contextField.get(LocalMediaStore)
        val previousSongs = LocalMediaStore.snapshot().songs
        val baseline = (1..4).map { localSong(id = "staged-$it", sampleRate = 0, bitrate = 0, title = "曲目\n\"$it\" 🎧") }
        val firstMeasured = baseline[0].copy(sampleRate = 48_000, bitrate = 192_000)
        val secondMeasured = baseline[1].copy(sampleRate = 48_000, bitrate = 192_000)

        try {
            LocalMediaStore.init(IndexFilesContext(filesDir))
            LocalMediaStore.replaceAll(baseline)
            val originalBytes = target.readText()
            val savedIndex = JSONObject(originalBytes)
            assertEquals(1, savedIndex.getInt("version"))
            assertTrue(savedIndex.getLong("savedAt") > 0)
            val rows = savedIndex.getJSONArray("songs")
            assertEquals(baseline.map { it.title }, List(rows.length()) { rows.getJSONObject(it).getString("title") })
            val original = LocalMediaStore.snapshot()

            LocalMediaStore.publishScannedSpecifications(original, listOf(firstMeasured) + baseline.drop(1))
            assertEquals(firstMeasured, LocalMediaStore.songs.value.first())
            assertEquals(firstMeasured, LocalMediaStore.find(firstMeasured.id))
            assertEquals(originalBytes, target.readText())
            val firstTwoMeasured = listOf(firstMeasured, secondMeasured) + baseline.drop(2)
            LocalMediaStore.publishScannedSpecifications(original, firstTwoMeasured)
            assertEquals(secondMeasured, LocalMediaStore.songs.value[1])
            assertEquals(originalBytes, target.readText())
            LocalMediaStore.saveScannedSpecifications()
            LocalMediaStore.init(IndexFilesContext(filesDir))
            assertEquals(firstTwoMeasured, LocalMediaStore.songs.value)

            // A concurrent edit commits the displayed specifications along with the edit.
            val saved = LocalMediaStore.snapshot()
            val thirdMeasured = baseline[2].copy(sampleRate = 48_000, bitrate = 192_000)
            val firstThreeMeasured = listOf(firstMeasured, secondMeasured, thirdMeasured, baseline[3])
            LocalMediaStore.publishScannedSpecifications(saved, firstThreeMeasured)
            val edited = firstMeasured.copy(artist = "用户修改的歌手")
            val committed = listOf(edited, secondMeasured, thirdMeasured, baseline[3])
            LocalMediaStore.replaceAll(committed)
            val committedIndex = LocalMediaStore.snapshot()
            val editedBytes = target.readText()
            val fourthMeasured = baseline[3].copy(sampleRate = 48_000, bitrate = 192_000)
            val allMeasured = firstThreeMeasured.dropLast(1) + fourthMeasured
            LocalMediaStore.publishScannedSpecifications(saved, allMeasured)
            val expected = committed.dropLast(1) + fourthMeasured
            assertEquals(expected, LocalMediaStore.songs.value)
            val blockedTemp = File(filesDir, "local_media.json.tmp").apply { mkdir() }
            assertThrows(IOException::class.java) { LocalMediaStore.saveScannedSpecifications() }
            assertEquals(editedBytes, target.readText())
            org.junit.Assert.assertSame(committedIndex, LocalMediaStore.snapshot())
            assertEquals(committed, LocalMediaStore.songs.value)
            assertEquals(baseline[3], LocalMediaStore.find(fourthMeasured.id))

            blockedTemp.delete()
            LocalMediaStore.publishScannedSpecifications(saved, allMeasured)
            LocalMediaStore.saveScannedSpecifications()
            LocalMediaStore.init(IndexFilesContext(filesDir))
            assertEquals(expected, LocalMediaStore.songs.value)
        } finally {
            contextField.set(LocalMediaStore, null)
            LocalMediaStore.replaceAll(previousSongs)
            contextField.set(LocalMediaStore, previousContext)
            root.deleteRecursively()
        }
    }

    @Test
    fun matchKeyIgnoresCasePunctuationAndDecorations() {
        assertEquals(
            LocalSong.titleKeyOf("夜曲 (Live)"),
            LocalSong.titleKeyOf("夜曲"),
        )
        assertEquals(LocalSong.artistKeyOf("周杰伦"), LocalSong.artistKeyOf("周 杰 伦"))
        assertEquals(LocalSong.titleKeyOf("ABC!"), LocalSong.titleKeyOf("abc"))
        assertEquals(LocalSong.titleKeyOf("夜曲"), LocalSong.titleKeyOf("夜曲（Ｌｉｖｅ）"))
        assertEquals(LocalSong.artistKeyOf("A B"), LocalSong.artistKeyOf("Ａ　Ｂ"))
        assertEquals(
            LocalSong.artistKeyOf("A、B"),
            LocalSong.artistKeyOf("A B"),
        )
    }

    @Test
    fun matchesOnlineSongByTitleArtistAndLocalSongById() {
        val song = localSong()
        LocalMediaStore.replaceAll(listOf(song))
        assertEquals(song, LocalMediaStore.matchSong(online(name = "夜曲", singer = "周杰伦")))
        assertNull(LocalMediaStore.matchSong(online(name = "稻香", singer = "周杰伦")))
        assertEquals(song, LocalMediaStore.matchSong(online(source = "local", songmid = song.id)))
    }

    @Test
    fun matchTrackUsesLocalIdAndTitleArtist() {
        val song = localSong(id = "ms_9", title = "晴天", artist = "周杰伦")
        LocalMediaStore.replaceAll(listOf(song))
        assertEquals(song.id, LocalMediaStore.matchTrack(track(source = "local", uid = "local_ms_9", title = "x", artist = "y"))?.id)
        assertEquals(song.id, LocalMediaStore.matchTrack(track(source = "kw", uid = "kw_1", title = "晴天", artist = "周杰伦"))?.id)
        assertNull(LocalMediaStore.matchTrack(track(source = "kw", uid = "kw_2", title = "七里香", artist = "周杰伦")))
    }

    @Test
    fun audiobookChapterDoesNotMatchLocalMusicWithTheSameTitleArtistAndDuration() {
        val local = localSong(title = "孤独患者", artist = "测试主播")
        LocalMediaStore.replaceAll(listOf(local))
        val music = online(name = local.title, singer = local.artist).copyRaw(interval = "03:00")
        val chapter = OnlineSong(JSONObject(music.raw.toString())
            .put("songmid", "chapter-1")
            .put("isBookChapter", true))

        assertEquals(local, LocalMediaStore.matchTrack(UiTrack.fromOnline(music)))
        assertNull(LocalMediaStore.matchSong(chapter))
        assertNull(LocalMediaStore.matchTrack(UiTrack.fromOnline(chapter)))
    }

    @Test
    fun updateReplacesOneSongAndRebuildsMatchKey() = runBlocking {
        val original = localSong(artist = "")
        LocalMediaStore.replaceAll(listOf(original))
        assertNull(LocalMediaStore.match("夜曲", "周杰伦"))
        val renamed = original.copy(title = "晴天", artist = "周 杰 伦")
        LocalMediaStore.updateMetadata(original, renamed)
        assertNull(LocalMediaStore.match("夜曲", ""))
        assertEquals(renamed, LocalMediaStore.match("晴天", "周杰伦"))
        assertEquals(renamed, LocalMediaStore.find(original.id))
    }

    @Test
    fun staleMetadataCannotOverwriteAReplacementAtTheSameUri() = runBlocking {
        val observed = localSong(id = "same-uri", title = "原曲", modifiedAt = 10, sizeBytes = 100)
        for (replacement in listOf(
            observed.copy(title = "替换后", modifiedAt = 11),
            observed.copy(title = "替换后", sizeBytes = 101),
            observed.copy(title = "等长修改", tagEditId = "0123456789abcdef"),
        )) {
            LocalMediaStore.replaceAll(listOf(replacement))
            val snapshot = LocalMediaStore.songs.value
            LocalMediaStore.updateMetadata(observed, observed.copy(artist = "迟到匹配", infoFilled = true))
            org.junit.Assert.assertSame(snapshot, LocalMediaStore.songs.value)
            assertEquals(replacement, LocalMediaStore.find(observed.id))
        }
    }

    @Test
    fun localFirstMatchesMissingArtistByExactTitleAndDurationOnly() {
        val local = localSong(id = "blank-artist", artist = "")
        LocalMediaStore.replaceAll(listOf(local))
        val same = online(singer = "周杰伦").copyRaw(interval = "03:00")
        val wrongDuration = online(singer = "周杰伦").copyRaw(interval = "04:00")

        assertEquals(local.id, LocalMediaStore.matchSong(same)?.id)
        assertNull(LocalMediaStore.matchSong(wrongDuration))
    }

    @Test
    fun missingArtistCannotMatchAConflictingAlbumWithTheSameDuration() {
        val unrelated = localSong(id = "unrelated", artist = "", album = "另一张专辑", durationMs = 181_000)
        val correct = localSong(id = "correct", artist = "", bitrate = 128_000)
        val song = online().copyRaw(interval = "03:00")
        LocalMediaStore.replaceAll(listOf(unrelated))
        assertNull(LocalMediaStore.matchSong(song))
        LocalMediaStore.replaceAll(listOf(unrelated, correct))
        assertEquals(correct, LocalMediaStore.matchSong(song))
    }

    @Test
    fun normalizedVersionsUseClosestDurationInsteadOfHighestBitrate() {
        val studio = localSong(id = "studio", title = "夜曲", durationMs = 180_000, bitrate = 320_000)
        val live = localSong(id = "live", title = "夜曲 (Live)", durationMs = 240_000, bitrate = 128_000)
        LocalMediaStore.replaceAll(listOf(studio, live))

        assertEquals("live", LocalMediaStore.matchSong(online(name = "夜曲 (Live)").copyRaw(interval = "04:00"))?.id)
        val wrongDuration = online(name = "夜曲").copyRaw(interval = "05:00")
        assertNull(LocalMediaStore.matchSong(wrongDuration))
        assertNull(LocalMediaStore.matchTrack(UiTrack.fromOnline(wrongDuration)))
    }

    @Test
    fun backingVocalsCannotReplaceTheStudioTrackEvenWithTheSameArtistAndDuration() {
        val backing = localSong(id = "backing", title = "夜曲（和声版）")
        val studio = localSong(id = "studio", bitrate = 128_000)
        LocalMediaStore.replaceAll(listOf(backing))
        val original = online().copyRaw(interval = "03:00")
        assertNull(LocalMediaStore.matchSong(original))
        val withoutRaw = UiTrack.fromOnline(original).copy(raw = null)
        assertNull(LocalMediaStore.matchTrack(withoutRaw))
        LocalMediaStore.replaceAll(listOf(backing, studio))
        assertEquals(studio, LocalMediaStore.matchTrack(withoutRaw))
        assertEquals(studio, LocalMediaStore.matchSong(original))
        assertEquals(backing, LocalMediaStore.matchSong(online(name = "夜曲 (和声版)")))
    }

    @Test
    fun duplicateIndexUpdatesKeepTheSamePublishedSnapshot() = runBlocking {
        val song = localSong()
        LocalMediaStore.replaceAll(listOf(song))
        val snapshot = LocalMediaStore.songs.value
        assertEquals(song, LocalMediaStore.match(song.title, song.artist))
        assertEquals(song, LocalSong.fromJson(song.toJson()))
        LocalMediaStore.replaceAll(listOf(song.copy()))
        LocalMediaStore.updateMetadata(song, song.copy())
        org.junit.Assert.assertSame(snapshot, LocalMediaStore.songs.value)
    }

    @Test
    fun scanMergeKeepsConcurrentChangesAndNewEntriesWithoutRescan() {
        val deleted = localSong(id = "deleted")
        val concurrent = localSong(id = "updated", artist = "旧歌手", modifiedAt = 10)
        LocalMediaStore.replaceAll(listOf(deleted, concurrent))
        val baseline = LocalMediaStore.snapshot()

        LocalMediaStore.commitScanned(baseline, baseline.songs.toList())
        org.junit.Assert.assertSame(baseline, LocalMediaStore.snapshot())
        val current = concurrent.copy(artist = "新歌手", modifiedAt = 11)
        val currentNew = localSong(id = "current-new", title = "并发新增")
        LocalMediaStore.replaceAll(listOf(current, currentNew))

        val scannedNew = localSong(id = "scan-new", title = "扫描新增")
        val scanned = listOf(deleted, concurrent.copy(artist = "扫描旧歌手"), scannedNew)
        LocalMediaStore.commitScanned(baseline, scanned)

        assertEquals(
            setOf("updated", "current-new", "scan-new"),
            LocalMediaStore.songs.value.map { it.id }.toSet(),
        )
        assertEquals("新歌手", LocalMediaStore.find("updated")?.artist)
        assertEquals("并发新增", LocalMediaStore.find("current-new")?.title)
    }

    @Test
    fun sourceFailureIsNotAnEmptySuccessAndCancellationStillPropagates() = runBlocking {
        val failed = LocalMediaScanner.scanSource<List<LocalSong>> { throw SecurityException("revoked") }
        assertNull(failed)
        val empty = LocalMediaScanner.scanSource { emptyList<LocalSong>() }
        assertEquals(emptyList<LocalSong>(), empty)
        val recovered = LocalMediaScanner.scanSource { listOf(localSong()) }
        assertEquals(1, recovered?.size)
        try {
            LocalMediaScanner.scanSource { throw CancellationException("cancelled") }
            error("must propagate cancellation")
        } catch (_: CancellationException) { }
    }

    @Test
    fun enrichmentOnOlderAndroidSkipsKnownBitrateWithoutSampleRate() = runBlocking {
        val known = localSong(id = "known", sampleRate = 0, bitrate = 128_000)
        val unknown = localSong(id = "unknown", sampleRate = 0, bitrate = 0)
        val reads = mutableListOf<String>()
        var persisted: List<LocalSong>? = null
        enrichLocalSpecifications(listOf(known, unknown), supportsSampleRate = false, readSpec = {
            reads += it.id
            AudioSpecification("audio/mpeg", 0, 192_000)
        }) { persisted = it }

        assertEquals(listOf(unknown.id), reads)
        assertEquals(listOf(known, unknown.copy(bitrate = 192_000)), persisted)
    }

    @Test
    fun enrichmentStillReadsLosslessDepthWhenRateAndBitrateAreAlreadyKnown() = runBlocking {
        for (supportsSampleRate in listOf(false, true)) {
            val missingDepth = localSong(mimeType = "audio/flac", sampleRate = 48_000, bitrate = 900_000)
            val complete = missingDepth.copy(id = "complete", bitrate = 0, bitDepth = 24)
            val reads = mutableListOf<String>()
            var persisted: List<LocalSong>? = null
            assertNull(missingDepth.qualityBadge)

            enrichLocalSpecifications(listOf(missingDepth, complete), supportsSampleRate, readSpec = {
                reads += it.id
                AudioSpecification("audio/flac", 48_000, 900_000, bitDepth = 24, channelCount = 2)
            }) { persisted = it }

            assertEquals(listOf(missingDepth.id), reads)
            val enriched = requireNotNull(persisted).first()
            assertEquals(missingDepth.copy(bitDepth = 24, channelCount = 2), enriched)
            assertEquals("HR", enriched.qualityBadge?.compactLabel)
            assertEquals(complete, persisted.last())
        }
    }

    @Test
    fun enrichmentPersistsActualCodecFromAnAmbiguousContainer() = runBlocking {
        val container = localSong(uri = "content://media/external/audio/media/1", mimeType = "audio/mp4")
        var persisted: List<LocalSong>? = null

        enrichLocalSpecifications(listOf(container), supportsSampleRate = false, readSpec = {
            AudioSpecification("audio/alac", 44_100, 320_000, bitDepth = 16, channelCount = 2)
        }) { persisted = it }

        val enriched = requireNotNull(persisted).single()
        assertEquals("ALAC", enriched.audioSpecification.codecLabel)
        assertEquals("SQ", enriched.qualityBadge?.compactLabel)
        assertEquals(2, enriched.channelCount)
        assertEquals(container.title, enriched.title)
        assertEquals("audio/alac", measuredLocalMimeType("audio/mp4", enriched.mimeType))
        assertEquals("audio/flac", measuredLocalMimeType("audio/flac", "audio/raw"))
        assertEquals("audio/flac", measuredLocalMimeType("audio/flac", "application/octet-stream"))
    }

    @Test
    fun enrichmentPublishesCompletedBatchesBeforeReadingTheWholeLibrary() = runBlocking {
        val baseline = (1..3).map { localSong(id = "song-$it", sampleRate = 0, bitrate = 0) }
        val published = mutableListOf<List<LocalSong>>()
        val progress = mutableListOf<Pair<Int, Int>>()
        var now = 0L
        enrichLocalSpecifications(baseline, supportsSampleRate = true, readSpec = { song ->
            if (song == baseline[1]) {
                assertEquals(1, published.size)
                assertNotNull(published.single().first().qualityBadge)
                assertEquals(baseline[1], published.single()[1])
            }
            // 首首较慢，其余很快：既验证中途可见，也验证结束时会提交不足一批的尾部。
            now += if (song == baseline.first()) 1_000_000_000L else 10_000_000L
            AudioSpecification("audio/mpeg", 48_000, 192_000)
        }, onProgress = { completed, total -> progress += completed to total }, nanoTime = { now }) {
            published += it
        }

        assertEquals(2, published.size)
        // 后续更新没有原地修改首次已经发布的列表。
        assertEquals(baseline[1], published.first()[1])
        assertTrue(published.last().all { it.qualityBadge != null })
        assertEquals(listOf(0 to 3, 1 to 3, 3 to 3), progress)
    }

    @Test
    fun laterEnrichmentBatchesKeepConcurrentPlaybackEditsAndFileReplacements() = runBlocking {
        val baseline = (1..3).map { localSong(id = "song-$it", sampleRate = 0, bitrate = 0) }
        LocalMediaStore.replaceAll(baseline)
        val snapshot = LocalMediaStore.snapshot()
        val replacement = baseline[2].copy(title = "替换后的文件", modifiedAt = 2)
        var now = 0L
        var concurrent: LocalSong? = null
        enrichLocalSpecifications(baseline, supportsSampleRate = true, readSpec = { song ->
            if (song == baseline[1]) {
                concurrent = requireNotNull(LocalMediaStore.find(baseline[0].id))
                    .copy(artist = "用户修改的歌手", bitrate = 320_000)
                LocalMediaStore.replaceAll(listOf(requireNotNull(concurrent), baseline[1], replacement))
            }
            now += 1_000_000_000L
            AudioSpecification("audio/mpeg", 48_000, 192_000)
        }, nanoTime = { now }) { LocalMediaStore.publishScannedSpecifications(snapshot, it) }
        LocalMediaStore.saveScannedSpecifications()

        assertEquals(concurrent, LocalMediaStore.find(baseline[0].id))
        assertEquals(baseline[1].copy(sampleRate = 48_000, bitrate = 192_000), LocalMediaStore.find(baseline[1].id))
        assertEquals(replacement, LocalMediaStore.find(baseline[2].id))
    }

    @Test
    fun slowProvidersLimitTheFrequencyOfInMemoryPublications() = runBlocking {
        val baseline = (1..40).map { localSong(id = "slow-$it", sampleRate = 0, bitrate = 0) }
        var now = 0L
        var publications = 0
        var firstPublishedAfter = 0
        var reads = 0
        var latest = baseline
        enrichLocalSpecifications(baseline, supportsSampleRate = true, readSpec = {
            reads++
            now += 1_000_000_000L
            AudioSpecification("audio/mpeg", 48_000, 192_000)
        }, nanoTime = { now }) {
            if (publications == 0) firstPublishedAfter = reads
            publications++
            latest = it
        }

        assertEquals(1, firstPublishedAfter)
        assertTrue("slow reads must still be batched", publications <= 5)
        assertTrue(latest.all { it.qualityBadge != null })
    }

    @Test
    fun enrichmentPublicationFailureIsReportedOnceWithoutContinuingTheScan() = runBlocking {
        val baseline = (1..3).map { localSong(id = "song-$it", sampleRate = 0, bitrate = 0) }
        var now = 0L
        var reads = 0
        var publications = 0
        val failure = IllegalStateException("index publication failed")
        try {
            enrichLocalSpecifications(baseline, supportsSampleRate = true, readSpec = {
                reads++
                now += 1_000_000_000L
                AudioSpecification("audio/mpeg", 48_000, 192_000)
            }, nanoTime = { now }) {
                publications++
                throw failure
            }
            error("must report the failed publication")
        } catch (error: IllegalStateException) {
            org.junit.Assert.assertSame(failure, error)
        }
        assertEquals(1, reads)
        assertEquals(1, publications)
    }

    @Test
    fun cancellingEnrichmentPersistsOnlyCompletedReads() = runBlocking {
        val first = localSong(id = "finished", sampleRate = 0, bitrate = 0)
        val second = localSong(id = "interrupted", sampleRate = 0, bitrate = 0)
        val third = localSong(id = "pending", sampleRate = 0, bitrate = 0)
        val reads = mutableListOf<String>()
        var persisted: List<LocalSong>? = null
        val job = launch {
            val coroutine = currentCoroutineContext()
            enrichLocalSpecifications(listOf(first, second, third), supportsSampleRate = true, readSpec = {
                reads += it.id
                if (it == second) coroutine.cancel()
                AudioSpecification("audio/mpeg", 48_000, 192_000)
            }) { persisted = it }
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf(first.id, second.id), reads)
        assertEquals(listOf(first.copy(sampleRate = 48_000, bitrate = 192_000), second, third), persisted)
    }

    @Test
    fun mediaStoreFlacWithoutDurationRecoversNativeTagsAndReusesTheSameFile() = runBlocking {
        val row = localSong(id = "ms_5801", uri = "content://media/external/audio/media/5801",
            title = "旧文件名", artist = "", album = "", mimeType = "audio/flac", durationMs = 0,
            sampleRate = 0, bitrate = 0, year = 0)
        val tags = LocalTagReader.Tag("新歌名", "歌手", "专辑", 271_232, 192_000, 0, 2025,
            bitDepth = 24, mimeType = "audio/flac", channelCount = 2)
        val read = readIncompleteMediaStoreFlac(row, row, "旧文件名.flac") { tags }
        assertEquals(row.copy(title = tags.title, artist = tags.artist, album = tags.album, year = tags.year,
            durationMs = tags.durationMs, sampleRate = tags.sampleRate, bitDepth = tags.bitDepth,
            channelCount = tags.channelCount), read)

        val edited = read.copy(artist = "", album = "", year = 0, tagEditId = "0123456789abcdef")
        assertEquals(edited, readIncompleteMediaStoreFlac(row, edited, "旧文件名.flac") { error("同版本不重复读标签") })
        val legacyEdit = edited.copy(durationMs = 0)
        val recoveredEdit = readIncompleteMediaStoreFlac(row, legacyEdit, "旧文件名.flac") { tags }
        assertEquals(edited, preserveLocalEnrichment(recoveredEdit, legacyEdit))

        val replacement = row.copy(modifiedAt = row.modifiedAt + 2_000)
        val replacedTags = tags.copy(title = "替换的歌曲", artist = "另一位歌手", durationMs = 220_000)
        assertEquals("替换的歌曲", readIncompleteMediaStoreFlac(replacement, edited, "旧文件名.flac") { replacedTags }.title)
        assertEquals(replacement, readIncompleteMediaStoreFlac(replacement, edited, "旧文件名.flac") { null })
    }

    @Test
    fun mediaStoreFlacFallbackSkipsCompleteRowsCueTracksAndOtherFormats() = runBlocking {
        val complete = localSong(mimeType = "audio/flac")
        val cue = complete.copy(durationMs = 0, cue = CueTrack(1, 0, null))
        val mp3 = complete.copy(durationMs = 0, mimeType = "audio/mpeg")
        assertEquals(complete, readIncompleteMediaStoreFlac(complete, null, "song.flac") { error("时长已齐全") })
        assertEquals(cue, readIncompleteMediaStoreFlac(cue, null, "song.flac") { error("CUE 不使用整曲标签") })
        assertEquals(mp3, readIncompleteMediaStoreFlac(mp3, null, "song.mp3") { error("MP3 保留常规扫描流程") })
    }

    @Test
    fun scanningReadsNewSpecificationsOnlyForChangedSongsWithAnExistingBadge() = runBlocking {
        val played = localSong(id = "changed", mimeType = "audio/flac", sampleRate = 96_000, bitDepth = 24,
            coverUri = "file:///old.jpg", infoFilled = true).copy(channelCount = 6)
        val unchanged = played.copy(id = "unchanged")
        val unmeasured = localSong(id = "unmeasured", sampleRate = 0, bitrate = 0)
        val baseline = listOf(played, unchanged, unmeasured)
        LocalMediaStore.replaceAll(baseline)
        val snapshot = LocalMediaStore.snapshot()
        val discovered = baseline.map {
            it.copy(
                modifiedAt = it.modifiedAt + if (it.id == unchanged.id) 0L else 1L,
                sampleRate = 0, bitrate = 0, bitDepth = -1, channelCount = -1, coverUri = null, infoFilled = false,
            )
        } + localSong(id = "new", sampleRate = 0, bitrate = 0)
        val reads = mutableListOf<LocalSong>()
        val scanned = discovered.map { candidate ->
            readChangedLocalSpecifications(candidate, baseline.find { it.id == candidate.id }, supportsSampleRate = true) {
                reads += it
                assertEquals(played, LocalMediaStore.find(played.id))
                AudioSpecification("audio/flac", 44_100, 850_000, bitDepth = 16)
            }
        }
        LocalMediaStore.commitScanned(snapshot, scanned)

        val replacement = requireNotNull(LocalMediaStore.find(played.id))
        assertEquals(listOf(discovered.first()), reads)
        assertEquals(discovered.first().copy(sampleRate = 44_100, bitrate = 850_000, bitDepth = 16), replacement)
        assertEquals("LOSSLESS", replacement.qualityBadge?.label)
        assertEquals(unchanged, LocalMediaStore.find(unchanged.id))
        assertEquals(discovered[2], LocalMediaStore.find(unmeasured.id))
    }

    @Test
    fun partialScanKeepsFailedSourceAndReplacesSuccessfulSource() {
        val failedSourceSong = localSong(
            id = "failed-source",
            uri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fkeep.mp3",
        )
        val staleSuccessfulSong = localSong(id = "stale-success")
        LocalMediaStore.replaceAll(listOf(failedSourceSong, staleSuccessfulSong))
        val baseline = LocalMediaStore.snapshot()

        val successfulReplacement = localSong(id = "new-success", title = "扫描新增")
        LocalMediaStore.commitScanned(baseline, listOf(successfulReplacement, failedSourceSong))

        assertEquals(
            setOf("failed-source", "new-success"),
            LocalMediaStore.songs.value.map { it.id }.toSet(),
        )
        assertNotNull(LocalMediaStore.find("failed-source"))
        assertNull(LocalMediaStore.find("stale-success"))
    }

    @Test
    fun removedScanSourceIsNotReintroducedByThreeWayMerge() {
        val removedSourceSong = localSong(id = "removed-source")
        LocalMediaStore.replaceAll(listOf(removedSourceSong))
        val baseline = LocalMediaStore.snapshot()

        LocalMediaStore.commitScanned(baseline, emptyList())

        assertNull(LocalMediaStore.find("removed-source"))
    }

    @Test
    fun scanningStateRestoresAfterCancellationAndCanBeUsedAgain() = runBlocking {
        var cancelled = false
        try {
            LocalMediaStore.withScanning {
                assertTrue(LocalMediaStore.isScanning.value)
                throw CancellationException("test cancellation")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue(cancelled)
        assertFalse(LocalMediaStore.isScanning.value)

        LocalMediaStore.withScanning {
            assertTrue(LocalMediaStore.isScanning.value)
        }
        assertFalse(LocalMediaStore.isScanning.value)
    }

    @Test
    fun scannedNewFileVersionReplacesConcurrentOldVersionEnrichment() = runBlocking {
        val original = localSong(id = "replaced-during-scan", modifiedAt = 10, sizeBytes = 100,
            coverUri = "file:///old.jpg", infoFilled = true, bitDepth = 24)
        LocalMediaStore.replaceAll(listOf(original))
        val baseline = LocalMediaStore.snapshot()
        LocalMediaStore.updateMetadata(original, original.copy(sampleRate = 96_000, artist = "旧版本补全"))
        val replacement = original.copy(title = "新文件", artist = "新歌手", modifiedAt = 20,
            sizeBytes = 120, sampleRate = 44_100, bitDepth = -1, coverUri = null, infoFilled = false)

        LocalMediaStore.commitScanned(baseline, listOf(replacement))

        assertEquals(replacement, LocalMediaStore.find(original.id))
    }

    @Test
    fun currentNewFileVersionStillWinsOverAnOlderScannedVersion() {
        val original = localSong(id = "current-new-version", modifiedAt = 10, sizeBytes = 100)
        LocalMediaStore.replaceAll(listOf(original))
        val baseline = LocalMediaStore.snapshot()
        val replacement = original.copy(title = "较新文件", modifiedAt = 20, sizeBytes = 120)
        LocalMediaStore.replaceAll(listOf(replacement))

        LocalMediaStore.commitScanned(baseline, listOf(original.copy(artist = "旧扫描")))

        assertEquals(replacement, LocalMediaStore.find(original.id))
    }

    @Test
    fun sameStampConcurrentMetadataWinsOverScannedSnapshot() {
        val baselineSong = localSong(
            id = "same-stamp",
            artist = "旧歌手",
            coverUri = "file:///old-cover.jpg",
            bitDepth = 24,
            modifiedAt = 10,
            sizeBytes = 100,
        )
        LocalMediaStore.replaceAll(listOf(baselineSong))
        val baseline = LocalMediaStore.snapshot()

        val current = baselineSong.copy(
            artist = "并发歌手",
            coverUri = "file:///current-cover.jpg",
            bitDepth = 32,
        )
        LocalMediaStore.replaceAll(listOf(current))
        val scanned = baselineSong.copy(
            artist = "扫描旧歌手",
            coverUri = null,
            bitDepth = -1,
        )
        LocalMediaStore.commitScanned(baseline, listOf(scanned))

        assertEquals("并发歌手", LocalMediaStore.find("same-stamp")?.artist)
        assertEquals("file:///current-cover.jpg", LocalMediaStore.find("same-stamp")?.coverUri)
        assertEquals(32, LocalMediaStore.find("same-stamp")?.bitDepth)
    }

    @Test
    fun scanMergePreservesMeasuredBitDepthAndCoverWhenScanLacksThem() {
        val baselineSong = localSong(
            id = "preserve-measured",
            coverUri = "file:///measured-cover.jpg",
            bitDepth = 24,
            modifiedAt = 10,
            sizeBytes = 100,
        )
        LocalMediaStore.replaceAll(listOf(baselineSong))
        val baseline = LocalMediaStore.snapshot()
        val scanned = baselineSong.copy(coverUri = null, bitDepth = -1)

        LocalMediaStore.commitScanned(baseline, listOf(scanned))

        val merged = LocalMediaStore.find("preserve-measured")!!
        assertEquals("file:///measured-cover.jpg", merged.coverUri)
        assertEquals(24, merged.bitDepth)
    }

    @Test
    fun scanPreservesMeasuredBitrateForTheSameFileVersion() = runBlocking {
        val measured = localSong(uri = "content://media/external/audio/media/1", bitrate = 320_000)
        val indexed = measured.copy(bitrate = 192_000)

        suspend fun scan(song: LocalSong, previous: LocalSong) =
            readChangedLocalSpecifications(song, previous, supportsSampleRate = true) { null }

        assertEquals(measured, scan(indexed, measured))
        assertEquals(indexed, scan(indexed, measured.copy(bitrate = 0)))

        val replaced = indexed.copy(modifiedAt = indexed.modifiedAt + 1)
        assertEquals(replaced, scan(replaced, measured))
    }

    @Test
    fun scanOnlyKeepsMeasuredCodecOverGenericMimeForTheSameFile() {
        val played = localSong(mimeType = "audio/alac", bitDepth = 24)
        val scanned = played.copy(mimeType = "audio/mp4", sampleRate = 0, bitrate = 0, bitDepth = -1)
        assertEquals(played, preserveLocalEnrichment(scanned, played))
        val explicitCodec = scanned.copy(mimeType = "audio/mp4a-latm")
        assertEquals(explicitCodec.mimeType, preserveLocalEnrichment(explicitCodec, played).mimeType)
        val replacement = scanned.copy(modifiedAt = played.modifiedAt + 1)
        assertEquals(replacement, preserveLocalEnrichment(replacement, played))
    }

    @Test
    fun legacyIndexWithoutEnrichmentFieldsStillLoads() {
        val legacy = localSong().toJson().apply {
            remove("year")
            remove("coverUri")
            remove("infoFilled")
            remove("bitDepth")
        }
        val restored = LocalSong.fromJson(legacy)!!
        assertEquals("ms_1", restored.id)
        assertEquals("夜曲", restored.title)
        assertEquals(0, restored.year)
        assertNull(restored.coverUri)
        assertFalse(restored.infoFilled)
        assertEquals(-1, restored.bitDepth)
    }

    @Test
    fun duplicateLocalMatchesPreferHigherQualityFile() {
        val compressed = localSong(id = "mp3", bitrate = 320_000)
        val lossless = localSong(id = "flac", uri = "file:///Music/a.flac", mimeType = "audio/flac", bitrate = 900_000)
        LocalMediaStore.replaceAll(listOf(compressed, lossless))

        val withoutRaw = track(source = "kw", uid = "kw_1", title = "夜曲", artist = "周杰伦")
        assertEquals("flac", LocalMediaStore.matchTrack(withoutRaw)?.id)
    }

    @Test
    fun duplicateLosslessMatchesPreferMeasuredBitDepthBeforeRate() {
        val sixteenBitHighRate = localSong(
            id = "16bit-96k",
            uri = "file:///Music/a-16bit.flac",
            mimeType = "audio/flac",
            sampleRate = 96_000,
            bitrate = 4_608_000,
            bitDepth = 16,
        )
        val twentyFourBitLowerRate = localSong(
            id = "24bit-48k",
            uri = "file:///Music/a-24bit.flac",
            mimeType = "audio/flac",
            sampleRate = 48_000,
            bitrate = 1_152_000,
            bitDepth = 24,
        )
        LocalMediaStore.replaceAll(listOf(sixteenBitHighRate, twentyFourBitLowerRate))

        assertEquals("24bit-48k", LocalMediaStore.match("夜曲", "周杰伦")?.id)
    }

    @Test
    fun scanOnlyKeepsEnrichmentWhenFileIsUnchanged() {
        val previous = localSong(
            artist = "网络歌手",
            album = "网络专辑",
            coverUri = "file:///cover.jpg",
            infoFilled = true,
            sampleRate = 96_000,
            bitrate = 1_500_000,
            year = 2024,
            modifiedAt = 10,
            sizeBytes = 100,
        )
        val unchanged = localSong(
            artist = "",
            album = "",
            sampleRate = 0,
            bitrate = 0,
            year = 0,
            modifiedAt = 10,
            sizeBytes = 100,
        )
        val preserved = preserveLocalEnrichment(unchanged, previous)
        assertEquals("网络歌手", preserved.artist)
        assertEquals("file:///cover.jpg", preserved.coverUri)
        assertTrue(preserved.infoFilled)
        assertEquals(previous.bitDepth, preserved.bitDepth)

        val replaced = preserveLocalEnrichment(unchanged.copy(modifiedAt = 11), previous)
        assertEquals("", replaced.artist)
        assertNull(replaced.coverUri)
        assertFalse(replaced.infoFilled)
    }

    @Test
    fun jsonRoundTripKeepsNewMeasuredFieldsLosslessly() {
        val original = localSong(
            artist = "",
            coverUri = "file:///cover.jpg",
            infoFilled = true,
            sampleRate = 48_000,
            bitDepth = 24,
        )
        val raw = original.toJson()
        assertEquals(24, raw.optInt("bitDepth"))
        assertEquals(original, LocalSong.fromJson(raw))
    }

    @Test
    fun oldJsonWithoutMeasuredBitDepthUsesUnknownDefault() {
        val legacy = localSong(coverUri = "file:///old-cover.jpg", infoFilled = true).toJson().apply {
            remove("bitDepth")
        }
        val restored = LocalSong.fromJson(legacy)!!
        assertEquals(-1, restored.bitDepth)
        assertEquals("file:///old-cover.jpg", restored.coverUri)
        assertTrue(restored.infoFilled)
    }

    @Test
    fun cachedCoverDoesNotPretendPhysicalMetadataWriteCompleted() {
        assertTrue(shouldFillLocalInfo(localSong(coverUri = "file:///cache/cover.jpg", infoFilled = false)))
        assertTrue(shouldFillLocalInfo(localSong(coverUri = null, infoFilled = true)))
        assertFalse(shouldFillLocalInfo(localSong(coverUri = "file:///embedded-cover.jpg", infoFilled = true)))
    }

    @Test
    fun gapsOnlyFlagMissingFields() {
        val complete = localInfoGaps(localSong(), hasCover = true, hasLyric = true)
        assertFalse(complete.any)
        val missing = localInfoGaps(localSong(artist = "", album = ""), hasCover = false, hasLyric = false)
        assertTrue(missing.any)
        assertTrue(missing.artist)
        assertTrue(missing.album)
        assertTrue(missing.cover)
        assertTrue(missing.lyric)
        val artistOnly = localInfoGaps(localSong(artist = ""), hasCover = true, hasLyric = true)
        assertTrue(artistOnly.artist)
        assertFalse(artistOnly.album)
        assertFalse(artistOnly.cover)
        assertFalse(artistOnly.lyric)
        val optionalYear = localInfoGaps(localSong(year = 0), hasCover = true, hasLyric = true)
        assertTrue(optionalYear.any)
        assertTrue(optionalYear.year)
        assertFalse(optionalYear.unresolvedRequired)
    }

    @Test
    fun mergeFillsBlanksWithoutOverwritingExisting() {
        val merged = mergeLocalInfo(
            localSong(artist = "", album = "已有专辑", coverUri = null),
            LocalTagPatch(artist = "周杰伦", album = "网络专辑"),
            coverUri = "file:///cover.jpg",
        )
        assertEquals("周杰伦", merged.artist)
        assertEquals("已有专辑", merged.album)
        assertEquals("file:///cover.jpg", merged.coverUri)
        val keptCover = mergeLocalInfo(
            localSong(coverUri = "file:///old.jpg", bitDepth = 24),
            LocalTagPatch(year = 2005),
            coverUri = "file:///new.jpg",
        )
        assertEquals("file:///old.jpg", keptCover.coverUri)
        assertEquals(24, keptCover.bitDepth)

        val filledYear = mergeLocalInfo(
            localSong(year = 0),
            LocalTagPatch(year = 2005),
            coverUri = null,
        )
        assertEquals(2005, filledYear.year)
        val keptYear = mergeLocalInfo(localSong(year = 1999), LocalTagPatch(year = 2005), coverUri = null)
        assertEquals(1999, keptYear.year)
    }

    @Test
    fun manuallyClearedFieldsSurviveRescanAndLegacyEditsRemainProtected() {
        val patch = LocalTagPatch(artist = "", year = 0, cover = byteArrayOf())
        val old = localSong(artist = "", album = "", year = 0).copy(
            tagEditId = "0123456789abcdef", manualFields = patch.fieldMask(),
        )
        val reloaded = LocalSong.fromJson(old.toJson())!!
        val options = LocalFillOptions(fields = LocalFillFields.ALL)
        val rescanned = preserveLocalEnrichment(localSong(artist = "错误回填"), reloaded)
        val gaps = localInfoGaps(rescanned, false, false, options.enabledFor(rescanned))
        assertTrue(gaps.album && gaps.lyric)
        assertFalse(gaps.year || gaps.cover || gaps.artist)
        assertEquals("", rescanned.artist)
        assertTrue(shouldFillLocalInfo(rescanned, options))
        val legacy = LocalSong.fromJson(old.toJson().apply { remove("manualFields") })!!
        assertFalse(shouldFillLocalInfo(legacy, options))
        val replacement = preserveLocalEnrichment(localSong().copy(modifiedAt = old.modifiedAt + 100), reloaded)
        assertEquals(0, replacement.manualFields)
    }

    @Test
    fun changingFillOptionsRechecksTheFileWithoutDroppingManualProtection() {
        val chosen = LocalFillOptions(fields = LocalFillFields.ALBUM, writeFile = false)
        val done = localSong(infoFilled = true, coverUri = null).copy(fillProfile = chosen.profile)
        assertFalse(shouldFillLocalInfo(done, chosen))
        val old = LocalSong.fromJson(done.toJson().put("fillProfile", chosen.profile or 64))!!
        assertFalse(shouldFillLocalInfo(old, chosen))
        assertTrue(shouldFillLocalInfo(done, chosen.copy(writeFile = true)))
        assertTrue(shouldFillLocalInfo(done, chosen.copy(fields = LocalFillFields.ALL)))
        assertFalse(shouldFillLocalInfo(done, chosen.copy(fields = 0)))
        assertFalse(shouldFillLocalInfo(done.copy(manualFields = LocalFillFields.ALBUM), chosen.copy(writeFile = true)))
    }

    @Test
    fun onlineYearSupportsTextAndEpochFields() {
        assertEquals(2024, OnlineSong(JSONObject(online().raw.toString()).put("releaseDate", "2024-03-05")).year)
        assertEquals(2003, OnlineSong(JSONObject(online().raw.toString()).put("publishTime", 1_059_580_800_000L)).year)
        assertNull(OnlineSong(JSONObject(online().raw.toString()).put("releaseDate", "未知")).year)
    }

    @Test
    fun tagExtensionOnlyAllowsWritableContainers() {
        fun extension(mime: String, uri: String) = localSong(mimeType = mime, uri = uri).tagExtension()
        assertEquals(".mp3", extension("audio/mpeg", "content://media/1"))
        assertEquals(".mp3", extension("", "file:///a.mp3"))
        assertEquals(".flac", extension("audio/flac", "file:///a.flac"))
        assertEquals(".m4a", extension("audio/mp4", "file:///a.m4a"))
        assertEquals(".m4a", extension("audio/alac", "content://media/1"))
        assertEquals(".ogg", extension("audio/opus", "content://media/2"))
        assertEquals(".ogg", extension("audio/vorbis", "file:///a.OGG"))
        assertNull(extension("audio/mp4a-latm", "file:///a.aac"))
        assertNull(extension("audio/opus", "file:///a.webm"))
        assertTrue(DownloadMetadataWriter.supportsMetadata(".mp3"))
        assertTrue(DownloadMetadataWriter.supportsMetadata(".flac"))
        assertEquals(".wav", extension("audio/raw", "file:///song.WAV"))
        assertEquals(".wma", extension("audio/wma-lossless", "content://media/4"))
        assertEquals(".ape", extension("audio/ape", "content://media/5"))
        assertEquals(".dsf", extension("audio/dsd", "file:///song.dsf"))
        assertNull(extension("audio/dsd", "file:///song.dff"))
        for (ext in listOf(".m4a", ".mp4", ".ogg", ".opus", ".wav", ".wma", ".ape", ".dsf")) {
            assertTrue(DownloadMetadataWriter.supportsLyrics(ext))
            assertFalse(DownloadMetadataWriter.supportsMetadata(ext))
        }
    }

    @Test
    fun qualityBadgesUseMeasuredBitDepthAndDoNotMislabelCompressedFilesAs128k() {
        assertEquals(
            "HI-RES",
            localSong(mimeType = "audio/unknown", uri = "file:///Music/a.flac", sampleRate = 48_000, bitDepth = 24).qualityBadge?.label,
        )
        assertEquals(
            "LOSSLESS",
            localSong(mimeType = "audio/flac", sampleRate = 96_000, bitDepth = 16).qualityBadge?.label,
        )
        assertNull(
            localSong(mimeType = "audio/unknown", uri = "file:///Music/a.flac", bitrate = 900_000, bitDepth = -1).qualityBadge,
        )
        assertEquals(
            "DSD",
            localSong(mimeType = "audio/unknown", uri = "file:///Music/a.dsf", bitDepth = -1).qualityBadge?.label,
        )
        assertEquals("HQ", localSong(mimeType = "audio/mpeg", bitrate = 320_000).qualityBadge?.label)
        assertEquals("SD 128K", localSong(mimeType = "audio/mpeg", bitrate = 128_000).qualityBadge?.label)
        assertEquals("192K", localSong(mimeType = "audio/mpeg", bitrate = 192_000).qualityBadge?.label)
        assertEquals("flac", localSong(mimeType = "audio/flac", sampleRate = 192_000).playbackQuality)
    }

    @Test
    fun recordAudioSpecificationUpdatesLocalIndexAsynchronously() = runBlocking {
        val local = localSong(sampleRate = 0, bitrate = 0, bitDepth = -1)
        LocalMediaStore.replaceAll(listOf(local))

        val job = LocalMediaStore.recordAudioSpecification(
            observed = local,
            spec = AudioSpecification("audio/raw", 48_000, -1, 24, channelCount = 2),
        )
        job.join()

        val updated = LocalMediaStore.find(local.id)!!
        assertEquals(48_000, updated.sampleRate)
        assertEquals(24, updated.bitDepth)
        assertEquals(2, updated.channelCount)
        assertEquals(2, LocalSong.fromJson(updated.toJson())?.audioSpecification?.channelCount)
        assertEquals("HI-RES", updated.qualityBadge?.label)
    }

    @Test
    fun correctingAStaleCodecDropsItsBitrateAndChannelCount() = runBlocking {
        val indexed = localSong(mimeType = "audio/mpeg", bitrate = 320_000).copy(channelCount = 2)
        LocalMediaStore.replaceAll(listOf(indexed))
        LocalMediaStore.recordAudioSpecification(indexed, AudioSpecification("audio/opus", 48_000, -1)).join()
        val updated = LocalMediaStore.find(indexed.id)!!
        assertEquals("audio/opus", updated.mimeType)
        assertEquals("OPUS", updated.qualityBadge?.label)
        assertEquals(-1, updated.bitrate)
        assertEquals(-1, updated.channelCount)
    }

    @Test
    fun measuredAudioUpdatesOnlyTheObservedFileAndPreservesConcurrentMetadata() = runBlocking {
        val observed = localSong(mimeType = "audio/flac", bitDepth = -1)
        val enriched = observed.copy(coverUri = "file:///new-cover.jpg", artist = "Filled Artist")
        LocalMediaStore.replaceAll(listOf(enriched))
        LocalMediaStore.recordAudioSpecification(observed, AudioSpecification("audio/raw", 48000, -1, 24, channelCount = 2)).join()
        val updated = LocalMediaStore.find(observed.id)!!
        assertEquals("audio/flac", updated.mimeType)
        assertEquals(enriched.coverUri, updated.coverUri)
        assertEquals(enriched.artist, updated.artist)
        assertEquals(24, updated.bitDepth)
        // 较早启动的联网补全晚到，也不能把实测位深/采样率覆盖回旧快照。
        LocalMediaStore.updateMetadata(observed, observed.copy(coverUri = "file:///late.jpg", modifiedAt = observed.modifiedAt + 100))
        assertEquals(24, LocalMediaStore.find(observed.id)?.bitDepth)
        assertEquals(48000, LocalMediaStore.find(observed.id)?.sampleRate)
        assertEquals(2, LocalMediaStore.find(observed.id)?.channelCount)
        assertEquals("file:///late.jpg", LocalMediaStore.find(observed.id)?.coverUri)

        val replaced = observed.copy(modifiedAt = observed.modifiedAt + 1, bitDepth = 16)
        LocalMediaStore.replaceAll(listOf(replaced))
        LocalMediaStore.recordAudioSpecification(observed, AudioSpecification("audio/flac", 48000, -1, 24, channelCount = 2)).join()
        assertEquals(replaced, LocalMediaStore.find(observed.id))
        LocalMediaStore.clear()
        LocalMediaStore.recordAudioSpecification(observed, AudioSpecification("audio/flac", 48000, -1, 24)).join()
        assertNull(LocalMediaStore.find(observed.id))
    }

    @Test
    fun autoFillSwitchDefaultsOffAndCanEnable() {
        assertFalse(MeloraSettings.localAutoFillInfo.value)
        MeloraSettings.localAutoFillInfo.value = true
        assertTrue(MeloraSettings.localAutoFillInfo.value)
    }

    @Test
    fun downloadMetadataAlwaysWritesTitleArtistAlbum() {
        val file = java.io.File.createTempFile("melora-info-", ".mp3")
        try {
            file.writeBytes(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2, 3, 4, 5, 6, 7, 8))
            DownloadMetadataWriter.write(file, ".mp3", "标题", "歌手", "专辑", null, lyric = null, year = 2005)
            val tag = file.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue(tag.contains("TIT2"))
            assertTrue(tag.contains("TPE1"))
            assertTrue(tag.contains("TALB"))
            assertTrue(tag.contains("TYER"))
            assertFalse(tag.contains("APIC"))
            assertFalse(tag.contains("USLT"))
        } finally {
            file.delete()
        }
    }

    private fun OnlineSong.copyRaw(interval: String): OnlineSong = OnlineSong(JSONObject(raw.toString()).put("interval", interval))

    @Test fun sidecarLinksStayLocalAndSurviveConcurrentMetadataUpdates() = runBlocking {
        val original = localSong()
        val scanned = original.copy(lyricDocumentIds = listOf("tree/1", "tree/2"))
        val updated = original.copy(artist = "新歌手")
        assertEquals(scanned, LocalSong.fromJson(scanned.toJson()))
        assertEquals(original, LocalSong.fromJson(original.toJson()))
        assertFalse(scanned.toOnlineSong().raw.has("lyricDocumentIds"))
        assertEquals(scanned.copy(artist = updated.artist), mergeScannedSong(scanned, original, updated))
        LocalMediaStore.replaceAll(listOf(scanned))
        assertEquals(scanned.lyricDocumentIds, LocalMediaStore.updateMetadata(original, updated)?.lyricDocumentIds)
    }

    @Test fun localSearchRespectsFieldBoundariesAndTheDisplayedSortOrder() {
        val first = localSong("a", title = "First", artist = "Blue Whale", album = "Night")
        val second = localSong("b", uri = "file:///hidden/path/bluE.MP3")
        val library = listOf(second, first)
        val search = LocalSongSearch(library)
        assertEquals(library, search.filter("  BLUE  "))
        assertEquals(listOf(first), search.filter("nIGHT"))
        assertEquals(listOf(second), search.filter("blue.mp3"))
        assertTrue(search.filter("hidden").isEmpty())
        assertTrue(search.filter("FirstBlue").isEmpty())
        assertTrue(search.filter("   ") === library)
    }

    @Test fun localSearchKeepsUnicodeCaseRulesAndRepeatedSlotsAcrossQueries() {
        val first = localSong("a", title = "İzmir", artist = "ΟΣ", album = "春日")
        val second = first.copy(title = "春日", artist = "车站", album = "Live")
        val songs = listOf(first, second, first)
        val search = LocalSongSearch(songs)
        assertEquals(songs, search.filter("春日"))
        assertEquals(listOf(first, first), search.filter("i\u0307zm"))
        assertTrue(search.filter("izm").isEmpty())
        assertEquals(listOf(first, first), search.filter("ος"))
        assertEquals(listOf(second), search.filter("LIVE"))
        assertTrue(search.filter("车站Live").isEmpty())
        assertEquals(songs, search.filter("春日"))
    }

    @Test fun localSearchNarrowsByPositionAndRestoresCandidatesWhenQueryWidens() {
        val title = localSong("a", title = "Blue Whale")
        val artist = localSong("b", title = "First", artist = "Blue")
        val fileName = localSong("b", title = "Blue", uri = "file:///Blue-Whale.mp3")
        val library = listOf(artist, title, fileName, title)
        val search = LocalSongSearch(library)
        assertEquals(library, search.filter("blue"))
        val narrowed = search.filter("blue whale")
        assertEquals(listOf(title, title), narrowed)
        assertTrue(search.filter("  BLUE WHALE  ") === narrowed)
        assertTrue(search.filter("blue whale?").isEmpty())
        assertTrue(search.filter("blue whale?!").isEmpty())
        assertEquals(narrowed, search.filter("blue whale"))
        assertEquals(library, search.filter("blue"))
        assertEquals(listOf(fileName), search.filter("blue-whale.mp3"))
    }

    @Test fun canceledSearchCannotReplaceTheNewerQueryCache() = runBlocking {
        val match = localSong("match", title = "Blue Whale")
        val songs = listOf(localSong("first"), match, localSong("last"))
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val reads = AtomicInteger()
        val library = object : AbstractList<LocalSong>() {
            override val size = songs.size
            override fun get(index: Int): LocalSong {
                if (reads.getAndIncrement() == 0) {
                    entered.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                }
                return songs[index]
            }
        }
        val search = LocalSongSearch(library)
        val older = launch(Dispatchers.Default) { search.filter("missing") }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            older.cancel()
            assertEquals(listOf(match), search.filter("blue"))
        } finally {
            resume.countDown()
        }
        older.join()

        val before = reads.get()
        assertEquals(listOf(match), search.filter("blue whale"))
        assertEquals(1, reads.get() - before)
    }

    private fun withIndexFiles(test: (File, Context) -> Unit) {
        val root = Files.createTempDirectory("local-index-recovery").toFile()
        val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = contextField.get(LocalMediaStore)
        try {
            test(root, IndexFilesContext(root))
        } finally {
            LocalMediaStore.init(IndexFilesContext(File(root, "empty").apply { mkdir() }))
            contextField.set(LocalMediaStore, previousContext)
            root.deleteRecursively()
        }
    }

    private fun localSong(
        id: String = "ms_1",
        title: String = "夜曲",
        artist: String = "周杰伦",
        album: String = "十一月的萧邦",
        infoFilled: Boolean = false,
        coverUri: String? = null,
        uri: String = "file:///sdcard/Music/$id.mp3",
        mimeType: String = "audio/mpeg",
        sampleRate: Int = 44_100,
        bitrate: Int = 320_000,
        bitDepth: Int = -1,
        year: Int = 2005,
        durationMs: Long = 180_000,
        modifiedAt: Long = 1,
        sizeBytes: Long = 4_000_000,
    ) = LocalSong(
        id = id,
        uri = uri,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        sampleRate = sampleRate,
        bitrate = bitrate,
        bitDepth = bitDepth,
        modifiedAt = modifiedAt,
        addedAt = 1,
        year = year,
        folder = "Music",
        coverUri = coverUri,
        infoFilled = infoFilled,
    )

    private fun online(
        source: String = "kw",
        songmid: String = "1",
        name: String = "夜曲",
        singer: String = "周杰伦",
        album: String = "十一月的萧邦",
    ) = OnlineSong(
        JSONObject()
            .put("source", source)
            .put("songmid", songmid)
            .put("name", name)
            .put("singer", singer)
            .put("albumName", album),
    )

    private fun track(source: String, uid: String, title: String, artist: String) = UiTrack(
        uid = uid,
        title = title,
        artist = artist,
        album = "",
        source = source,
    )
}

private class IndexFilesContext(private val root: File) : ContextWrapper(null) {
    override fun getFilesDir(): File = root
    override fun getApplicationContext(): Context = this
}
