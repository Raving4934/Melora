package com.leyu.melora.ui.common

import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.local.CueTrack
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SongShareTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val document = Uri.parse("content://${instrumentation.context.packageName}.local-tag-fixture/document")
    private val local = LocalSong(
        id = "single-file", uri = document.toString(), title = "测试歌曲", artist = "演唱者", album = "",
        durationMs = 90_000, sizeBytes = 4, mimeType = "audio/raw", sampleRate = 44_100,
        bitrate = 128_000, modifiedAt = 1, addedAt = 1, folder = "music",
    )

    @Test fun onlineSongKeepsOriginalPageEvenWithMatchingFileAndPlaybackUrl() = runBlocking<Unit> {
        val raw = local.toOnlineSong().raw.put("source", "wy").put("songmid", "12345")
            .put("url", "https://invalid.example/temporary").put("playSource", "kw")
        val target = requireNotNull(OnlineSong(raw).shareTarget(local))
        val send = requireNotNull(target.sendIntent(context))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("《测试歌曲》 - 演唱者\nhttps://music.163.com/song?id=12345", send.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
        assertNull(send.clipData)
        assertEquals(0, send.flags)
    }

    @Test fun unindexedFilesChaptersAndSplitTracksDoNotExposeTheUnderlyingFile() {
        val song = local.toOnlineSong()
        val cue = local.copy(cue = CueTrack(2, 30_000, 60_000))
        assertNull(song.shareTarget(null))
        assertNull(song.shareTarget(local.copy(id = "different")))
        assertNull(song.shareTarget(local.copy(uri = "content://media/external/audio/media/1")))
        assertNull(song.shareTarget(cue))
        assertNull(cue.toOnlineSong().shareTarget(local))
        assertNull(OnlineSong(song.raw.put("isBookChapter", true)).shareTarget(local))
    }

    @Test fun legacyFileOutsideTheDownloadDirectoryCannotBeShared() = runBlocking<Unit> {
        val file = local.copy(uri = Uri.fromFile(context.filesDir.resolve("private.mp3")).toString())
        assertNull(SongShare.Audio(file).sendIntent(context))
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun mediaStorePreviewSupportsChooserFlagsAndOpensOnlyForReading() = runBlocking<Unit> {
        val resolver = context.contentResolver
        val name = "melora-test-${System.nanoTime()}.wav"
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        assertNull(SongFileProvider.shareUri(context, collection))
        val original = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            // 与真实曲库一样，先让媒体库索引已写完的静音 WAV，待写入条目的大小尚未更新。
            val bytes = ByteBuffer.allocate(44 + 1600).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(capacity() - 8).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(capacity() - 44)
            }.array()
            resolver.openOutputStream(original)!!.use { it.write(bytes) }
            resolver.update(original, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val send = requireNotNull(SongShare.Audio(local.copy(uri = original.toString())).sendIntent(context))
            val shared = requireNotNull(send.clipData!!.getItemAt(0).uri)
            assertEquals("${context.packageName}.shared-audio", shared.authority)
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_FLAGS)
            resolver.query(shared, columns, null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(name, it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
                assertEquals(bytes.size.toLong(), it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
            }
            assertArrayEquals(bytes, resolver.openInputStream(shared)!!.use { it.readBytes() })
            assertTrue(runCatching { resolver.openFileDescriptor(shared, "rw")?.close() }.isFailure)
        } finally {
            resolver.delete(original, null, null)
        }
    }

    @Test fun localShareClosesTheSheetBeforeOfferingExactlyOneReadOnlyFile() = runBlocking<Unit> {
        val resolver = context.contentResolver
        resolver.call(document, "reset", null, null)
        try {
            val target = requireNotNull(local.toOnlineSong().shareTarget(local))
            assertNull("空文件不能启动分享", target.sendIntent(context))
            resolver.openOutputStream(document, "rwt")!!.use { it.write(byteArrayOf(1, 2, 3, 4)) }
            val opened = AtomicReference<Intent>()
            val visible = mutableStateOf(true)
            val state = SongListState(mutableStateOf(listOf(local)), mutableStateOf(false), mutableStateOf(null))
            compose.setContent {
                val activity = LocalContext.current
                val recorder = remember(activity) {
                    object : ContextWrapper(activity) {
                        override fun startActivity(intent: Intent) {
                            check(!visible.value)
                            check(opened.compareAndSet(null, intent))
                        }
                    }
                }
                MeloraTheme {
                    CompositionLocalProvider(LocalContext provides recorder, LocalSongListState provides state) {
                        if (visible.value) SongMoreSheet(local.toOnlineSong(), localCoverSong = local) { visible.value = false }
                    }
                }
            }
            val share = compose.onNodeWithContentDescription(context.getString(R.string.share_song_file))
            compose.awaitStable(share)
            share.assertIsDisplayed().assertHasClickAction().performClick()
            compose.waitUntil(5_000) { opened.get() != null }
            compose.onNode(isDialog()).assertDoesNotExist()
            val chooser = opened.get()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("audio/mpeg", send.type)
            assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
            @Suppress("DEPRECATION")
            assertEquals(document, send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals(1, send.clipData!!.itemCount)
            assertEquals(document, send.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
            assertEquals(document, chooser.clipData!!.getItemAt(0).uri)
        } finally {
            resolver.call(document, "reset", null, null)
        }
    }

    @Test fun inkShareButtonAndLastActionRemainReachableInShortLargeTextDialog() {
        val previous = MeloraSettings.eInkMode.value
        val song = OnlineSong(JSONObject().put("source", "wy").put("songmid", "12345")
            .put("name", "很长的歌名".repeat(15)).put("singer", "很长的歌手".repeat(12)))
        try {
            MeloraSettings.updateEInkMode(true)
            compose.setContent {
                MeloraTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                        SongListStateProvider { SongMoreSheet(song, onRemoveFromPlaylist = {}, onDismiss = {}) }
                    }
                }
            }
            val button = compose.onNodeWithContentDescription(context.getString(R.string.share_song_link))
            compose.awaitStable(button)
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                button.assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                val last = compose.onNodeWithText("从歌单移除").performScrollTo()
                compose.awaitStable(last)
                last.assertIsDisplayed().assertHasClickAction()
            }
        } finally {
            MeloraSettings.updateEInkMode(previous)
        }
    }
}
