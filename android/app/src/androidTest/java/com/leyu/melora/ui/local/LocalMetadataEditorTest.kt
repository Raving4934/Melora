package com.leyu.melora.ui.local

import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.common.SongMoreSheet
import java.io.File
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.local.LocalInfoGaps
import com.leyu.melora.playback.local.LocalMetadataSnapshot
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LocalMetadataEditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val song = LocalSong("x", "file:///sample.mp3", "旧标题", "歌手甲", "原专辑",
        1000, 1024, "audio/mpeg", 44100, 128000, 1, 1, 2020, "测试")
    private val draft = MetadataDraft(LocalMetadataSnapshot(song, "test",
        LocalTagPatch(song.title, song.artist, song.album, song.year, "原歌词"), false))

    @Test fun failedCoverDoesNotBlockLaterLookupOrOverrideManualSelection() {
        val result = LocalSearchMetadata(coverUrl = "https://example.org/image.jpg")
        draft.apply(result, coverOnly = true)
        draft.finishCover(requireNotNull(draft.coverRequest), null)
        draft.apply(result, coverOnly = false)
        val auto = requireNotNull(draft.coverRequest)
        draft.apply(result, coverOnly = true)
        val selected = requireNotNull(draft.coverRequest)
        draft.finishCover(auto, byteArrayOf(1))
        assertNull(draft.cover)
        val manual = byteArrayOf(2)
        draft.finishCover(selected, manual)
        draft.apply(result, coverOnly = true)
        draft.finishCover(requireNotNull(draft.coverRequest), null)
        draft.apply(result, coverOnly = false)
        assertNull(draft.coverRequest)
        assertTrue(draft.cover === manual)
    }

    @Test fun onlyExplicitChangesAreWrittenAndManualCoverWins() {
        draft.manualCover = true
        draft.apply(LocalSearchMetadata(artist = "新歌手", coverUrl = "https://example.org/cover.jpg"), false)
        assertNull(draft.coverRequest)
        draft.year.setTextAndPlaceCursorAtEnd("")
        assertEquals(LocalTagPatch(artist = "新歌手", year = 0), draft.patch())
        draft.year.setTextAndPlaceCursorAtEnd("0000")
        assertTrue(runCatching { draft.patch() }.isFailure)
        draft.year.setTextAndPlaceCursorAtEnd("2020")
        draft.title.setTextAndPlaceCursorAtEnd(" ")
        assertTrue(runCatching { draft.patch() }.isFailure)
    }

    @Test fun suggestionKeepsExistingOrClearedTagsAndSidecarLyrics() {
        val editable = MetadataDraft(LocalMetadataSnapshot(song, "test",
            LocalTagPatch(title = song.title, artist = song.artist, cover = byteArrayOf(1)), true))
        editable.artist.setTextAndPlaceCursorAtEnd("")
        editable.apply(LocalSearchMetadata(album = "手选专辑"), coverOnly = false)
        editable.album.setTextAndPlaceCursorAtEnd("")
        val fields = editable.applySuggestion(LocalTagPatch(
            title = "错误标题", artist = "候选歌手", album = "候选专辑",
            year = 2023, lyrics = "[00:01]候选歌词", cover = byteArrayOf(2),
        ))
        assertEquals(listOf("年份"), fields)
        assertEquals(LocalTagPatch(artist = "", year = 2023), editable.patch())
    }

    @Test fun smartFillShowsPreviewWithoutWritingAndFitsShortWindow() {
        val local = song.copy(album = "")
        val editable = MetadataDraft(LocalMetadataSnapshot(local, "test",
            LocalTagPatch(title = local.title, artist = local.artist, year = local.year), false))
        val model = MetadataEditorModel().also { it.open(local); it.draft = editable }
        val requested = AtomicReference<Pair<LocalSong, LocalInfoGaps>>()
        val result = CompletableDeferred<LocalTagPatch?>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MeloraTheme {
                    LocalMetadataEditor(local, model) { _, target, gaps ->
                        requested.set(target to gaps)
                        result.await()
                    }
                }
            }
        }
        val fill = compose.onNodeWithText("智能补全")
        compose.awaitStable(fill)
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            compose.onNodeWithText("联网搜索").performScrollTo().assertIsDisplayed()
            fill.performScrollTo().assertIsDisplayed()
            val size = fill.fetchSemanticsNode().size
            fill.performClick()
            compose.waitUntil(5_000) { requested.get() != null }
            fill.assertIsNotEnabled()
            assertEquals(size, fill.fetchSemanticsNode().size)
            assertEquals(local, requested.get().first)
            assertEquals(
                LocalInfoGaps(artist = false, album = true, cover = true, lyric = true, year = false),
                requested.get().second,
            )
            compose.runOnIdle { editable.lyrics.setTextAndPlaceCursorAtEnd("手填歌词") }
            result.complete(LocalTagPatch(album = "补全专辑", lyrics = "候选歌词"))
            compose.waitUntil(5_000) { editable.album.text.toString() == "补全专辑" }
            compose.onNodeWithContentDescription("歌词").performScrollTo().assertTextContains("手填歌词")
            compose.onNodeWithText("确认写入原文件").assertDoesNotExist()
            compose.onNodeWithText("写入歌曲").performScrollTo().performClick()
            compose.onNodeWithText("补全专辑").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("确认写入").performScrollTo().assertIsEnabled()
            compose.onNodeWithText("返回编辑").performScrollTo().performClick()
            assertEquals(local, model.song)
        }
    }

    @Test fun localMenuReachesConfirmationAndWritesTheSelectedFile() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val file = File.createTempFile("tag-editor-", ".mp3", context.cacheDir)
        val directory = File(context.cacheDir, file.name + "-index").apply { mkdirs() }
        val indexContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = directory
        }
        val open = mutableStateOf(true)
        try {
            instrument.context.assets.open("audio/fixture-128.mp3").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val local = song.copy(id = file.name, uri = file.toURI().toString(), sizeBytes = file.length(),
                modifiedAt = file.lastModified())
            LocalMediaStore.init(indexContext)
            LocalMediaStore.replaceAll(listOf(local))
            compose.setContent {
                MeloraTheme {
                    SongListStateProvider {
                        if (open.value) SongMoreSheet(local.toOnlineSong(), localCoverSong = local,
                            onDeleteLocal = { error("误触删除") }, onDismiss = { open.value = false })
                    }
                }
            }
            val edit = compose.onNodeWithText("编辑歌曲信息")
            edit.performScrollTo().performClick()
            val title = compose.onNodeWithContentDescription("歌曲名")
            compose.awaitStable(title)
            title.performTextReplacement("写回测试")
            compose.onNodeWithText("写入歌曲").performClick()
            compose.awaitStable(compose.onNodeWithText("确认写入原文件"))
            compose.onNodeWithText("确认写入").performClick()
            compose.waitUntil(5_000) { LocalMediaStore.find(local.id)?.title == "写回测试" }
            assertEquals("写回测试", LocalTagReader.read(context, local.uri)?.title)
        } finally {
            LocalMediaStore.replaceAll(emptyList())
            file.delete()
            directory.deleteRecursively()
        }
    }

    @Test fun albumAndFourDigitYearShareOneRowOnPhone() {
        val model = MetadataEditorModel().also { it.open(song); it.draft = draft }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                MeloraTheme { LocalMetadataEditor(song, model) }
            }
        }
        compose.awaitStable(compose.onNodeWithText("编辑歌曲信息"))
        compose.withDialogViewport(widthDp = 360, heightDp = 640) {
            val album = compose.onNodeWithContentDescription("专辑")
            val year = compose.onNodeWithContentDescription("年份")
            year.performScrollTo().assertIsDisplayed().assertTextContains("2020")
            val left = album.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val right = year.fetchSemanticsNode().boundsInRoot
            assertEquals(left.top, right.top, 1f)
            assertTrue(left.right < right.left && left.width > right.width)
        }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun referenceDurationSurvivesShortWindowAndLargeText() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MeloraTheme {
                    MeloraBottomSheet(onDismissRequest = {}, sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)) {
                        LocalMetadataSearch("", false, song, onBack = {}) {}
                    }
                }
            }
        }
        val reference = compose.onNodeWithTag("local-metadata-search-reference")
        compose.awaitStable(reference)
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            reference.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("00:01", substring = true).assertIsDisplayed()
            compose.onNodeWithText("旧标题", substring = true).assertIsDisplayed()
            compose.onNodeWithText("歌手甲", substring = true).assertIsDisplayed()
            compose.onNodeWithContentDescription("返回编辑").performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun shortWindowKeepsLyricsAndBothReviewActionsReachable() {
        val model = MetadataEditorModel().also { it.open(song); it.draft = draft }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MeloraTheme { LocalMetadataEditor(song, model) }
            }
        }
        compose.awaitStable(compose.onNodeWithText("编辑歌曲信息"))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            compose.onNodeWithText("写入歌曲").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithContentDescription("歌词").performScrollTo().assertIsDisplayed()
            compose.runOnIdle { draft.lyrics.setTextAndPlaceCursorAtEnd("新歌词") }
            compose.onNodeWithText("写入歌曲").performScrollTo().performClick()
            compose.onNodeWithText("歌手").assertDoesNotExist()
            compose.onNodeWithText("新歌词").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("确认写入").performScrollTo().assertIsEnabled()
            compose.onNodeWithText("返回编辑").performScrollTo().performClick()
            compose.onNodeWithContentDescription("歌词").performScrollTo().assertTextContains("新歌词")
        }
    }
}
