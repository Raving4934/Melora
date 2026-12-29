package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 真正读写媒体文件和应用缓存，不连接任何音源，不触碰日常应用数据。 */
@RunWith(AndroidJUnit4::class)
class LyricCacheInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = FixtureContext(instrumentation.targetContext)
    private var localMediaBinding: AutoCloseable? = null

    @Before fun setup() = runBlocking {
        LyricRepository.clear(context)
        localMediaBinding = bindLocalMediaIndex(context)
        LocalMediaStore.clear()
    }

    @After fun cleanup() = runBlocking {
        try {
            LyricRepository.clear(context)
        } finally {
            localMediaBinding?.close()
        }
        context.root.deleteRecursively()
        Unit
    }

    @Test fun chapterTranscriptAndSongLyricsRemainSeparateAcrossCacheLayers() = runBlocking {
        val music = OnlineSong(JSONObject().put("source", "kw").put("songmid", "same-number").put("name", "歌"))
        val chapter = OnlineSong(JSONObject(music.raw.toString()).put("isBookChapter", true).put("name", "章节"))
        for (song in listOf(music, chapter)) {
            OnlineCache.put(SourceResolver.LYRIC_LOOKUP_PREFIX + song.audioUid,
                OnlineLyric("[00:00.00]" + song.name, source = song.source, song = song))
        }
        for (song in listOf(music, chapter, music)) {
            val track = UiTrack.fromOnline(song)
            val lyric = checkNotNull(LyricRepository.observe(context, track, null).first())
            assertEquals(song.name, lyric.lines.single().text)
            assertEquals(song.audioUid, lyric.uid)
            assertEquals(song.name, notificationLyricCue(true, track.audioUid, 100L, lyric)?.text)
        }
        val selected = PlayerLyric(music.uid, "歌", "歌手", listOf(
            LyricLine(0, "唱词", endMs = 500, words = listOf(LyricWord("唱词", 0, 500))),
        ), "手选")
        LyricRepository.chooseSource(context, music.audioUid, LyricSourceMode.Matched, selected)
        val uri = Uri.fromFile(File(context.filesDir, "chapter.mp3")).toString()
        val indexed = LocalSong("chapter", uri, "歌", "歌手", "专辑", 1_000, 0, "audio/mpeg",
            44_100, 128_000, 0, 0, folder = context.filesDir.path)
        val file = LocalPlaybackFile(uri, indexed)
        val transcript = LyricRepository.observe(context, UiTrack.fromOnline(chapter), file).first()
        assertEquals("章节", transcript?.lines?.single()?.text)
        assertEquals(selected, LyricRepository.observe(context, UiTrack.fromOnline(music), file).first())
    }

    @Test fun sidecarAndEmbeddedTimingMergeWithoutChangingFileOrManualSelection() = runBlocking {
        val file = File(context.filesDir, "mixed.mp3")
        instrumentation.context.assets.open("audio/fixture-128.mp3").use { input -> file.outputStream().use(input::copyTo) }
        val embedded = EmbeddedLyrics("[00:01]<0,600>甲\n[00:02]<0,700>乙")
        DownloadMetadataWriter.write(file, ".mp3", "歌", "歌手", "专辑", null, embedded)
        val bytes = file.readBytes()
        File(context.filesDir, "mixed.lrc").writeText("[00:01]<0,300>甲\n[00:02]乙")
        val track = UiTrack("mixed", "歌", "歌手", "专辑")
        val local = LocalPlaybackFile(Uri.fromFile(file).toString(), null)
        val previous = MeloraSettings.localFillWordLyrics.value
        try {
            suspend fun updates() = LyricRepository.observe(context, track, local).toList().map { lyric ->
                requireNotNull(lyric).lines.map { it.words.lastOrNull()?.endMs }
            }
            val sidecar = listOf(1300L, null)
            val enriched = listOf(1300L, 2700L)
            MeloraSettings.localFillWordLyrics.value = false
            assertEquals(listOf(sidecar), updates())
            MeloraSettings.localFillWordLyrics.value = true
            assertEquals(listOf(sidecar, enriched), updates())
            LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Embedded)
            assertEquals(listOf(listOf(1600L, 2700L)), updates())
            LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Auto)
            assertEquals(listOf(sidecar, enriched), updates())
            assertArrayEquals(bytes, file.readBytes())
        } finally {
            MeloraSettings.localFillWordLyrics.value = previous
        }
    }

    @Test fun manualCandidateDoesNotBlockAutomaticTimingForTheCurrentSidecar() = runBlocking {
        val audio = File(context.filesDir, "candidate.mp3")
        instrumentation.context.assets.open("audio/fixture-128.mp3").use { input -> audio.outputStream().use(input::copyTo) }
        val sidecar = File(context.filesDir, "candidate.lrc").apply { writeText("[00:01.000]海边的风") }
        val first = OnlineSong(JSONObject().put("source", "kw").put("songmid", "candidate-fixture")
            .put("name", "逐字歌词回归").put("singer", "测试歌手").put("interval", "03:30"))
        val next = OnlineSong(JSONObject(first.raw.toString()).put("source", "kg"))
        val firstText = "山里的雨"
        OnlineCache.put(SourceResolver.LYRIC_LOOKUP_PREFIX + first.audioUid,
            OnlineLyric("[00:01.000]<0,400>$firstText", source = first.source, song = first))
        OnlineCache.put(SourceResolver.LYRIC_LOOKUP_PREFIX + next.audioUid,
            OnlineLyric("[00:01.000]<0,650>海边的风", source = next.source, song = next))
        PlatformSource.musicIds.filterNot { it == first.source }.forEach { source ->
            OnlineCache.put(SourceResolver.matchingCacheKey(first, source), listOf(next).filter { it.source == source })
        }

        val track = UiTrack.fromOnline(first)
        val local = LocalPlaybackFile(Uri.fromFile(audio).toString(), null)
        val preference = MeloraSettings.localFillWordLyrics.value
        try {
            MeloraSettings.localFillWordLyrics.value = true
            val manual = requireNotNull(LyricRepository.candidate(context, track, local))
            assertEquals(firstText, manual.lines.single().text)
            assertEquals(1_400L, manual.lines.single().words.single().endMs)

            val automatic = requireNotNull(LyricRepository.observe(context, track, local).toList().last())
            assertEquals("海边的风", automatic.lines.single().text)
            assertEquals(1_650L, automatic.lines.single().words.single().endMs)

            LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Matched, manual)
            assertEquals(manual, LyricRepository.observe(context, track, local).first())
            LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Auto)

            sidecar.writeText("[00:01.000]$firstText")
            val updated = requireNotNull(LyricRepository.observe(context, track, local).toList().last())
            assertEquals(firstText, updated.lines.single().text)
            assertEquals(1_400L, updated.lines.single().words.single().endMs)
        } finally {
            MeloraSettings.localFillWordLyrics.value = preference
        }
    }

    @Test fun physicalMp3TagChangeIsSeenWithoutRescanningLibrary() = checkPhysicalTags("fixture-128.mp3", ".mp3")
    @Test fun physicalFlacTagChangeIsSeenWithoutRescanningLibrary() = checkPhysicalTags("fixture-16.flac", ".flac")

    private fun checkPhysicalTags(asset: String, extension: String) = runBlocking {
        val file = File(context.filesDir, "song$extension")
        instrumentation.context.assets.open("audio/$asset").use { input -> file.outputStream().use(input::copyTo) }
        fun write(text: String) = DownloadMetadataWriter.write(file, extension, "测试歌曲", "测试歌手", "测试专辑", null, EmbeddedLyrics("[00:00.00]$text"))
        write("旧歌词")
        val indexed = LocalSong("lyric-local", Uri.fromFile(file).toString(), "测试歌曲", "测试歌手", "测试专辑",
            1_000, file.length(), if (extension == ".mp3") "audio/mpeg" else "audio/flac",
            44_100, 128_000, file.lastModified(), 0, folder = context.filesDir.path)
        LocalMediaStore.replaceAll(listOf(indexed))
        val track = UiTrack.fromOnline(indexed.toOnlineSong())
        val local = LocalPlaybackFile(indexed.uri, indexed)
        LyricRepository.chooseSource(context, track.uid, LyricSourceMode.Embedded)
        assertEquals("旧歌词", LyricRepository.observe(context, track, local).first()!!.lines.single().text)
        write("新的正确歌词内容")
        assertTrue(file.setLastModified(indexed.modifiedAt + 2_000))
        // 故意不更新LocalMediaStore：验证读取正在访问的文件版本，而不是只信旧索引。
        assertEquals("新的正确歌词内容", LyricRepository.observe(context, track, local).first()!!.lines.single().text)
        val audioBeforeClear = file.readBytes()
        LyricRepository.clear(context)
        assertFalse(File(context.cacheDir, "lyrics").exists())
        assertArrayEquals(audioBeforeClear, file.readBytes())
        assertEquals("新的正确歌词内容", LyricRepository.observe(context, track, local).first()!!.lines.single().text)
        val selected = PlayerLyric(track.uid, "确认版本", "歌手", listOf(
            LyricLine(0, "词", endMs = 500, words = listOf(LyricWord("词", 0, 500))),
        ), "fixture")
        LyricRepository.chooseSource(context, track.uid, LyricSourceMode.Matched, selected)
        LyricRepository.clear(context)
        assertEquals(LyricSourceMode.Matched, LyricRepository.sourceChoice(context, track.uid).mode)
        assertEquals(selected, LyricRepository.observe(context, track, local).first())
        assertArrayEquals(audioBeforeClear, file.readBytes())
    }

    @Test fun failedFilesystemCleanupIsNotReportedAsSuccess() {
        val dir = File(context.root, "readonly-cache").apply { mkdirs() }
        File(dir, "keep.json").writeText("cache")
        try {
            assertTrue(dir.setWritable(false, false))
            assertThrows(java.io.IOException::class.java) { LyricCacheStore().clear(dir) }
        } finally { dir.setWritable(true, true) }
    }

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = File(base.cacheDir, "lyric-lifecycle-tests").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
    }
}
