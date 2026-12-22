package com.leyu.melora.playback.local

import android.content.Context
import android.content.ContextWrapper
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.AudioSpecification
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 只读合成的离线文件；从不创建播放器，也不要求用户先播放或下拉刷新。 */
@RunWith(AndroidJUnit4::class)
class LocalAudioSpecificationProbeInstrumentedTest {
    private lateinit var context: Context
    private lateinit var root: File

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "local-spec-probe-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun actualFlacFilesExpose16And24BitBeforePlaybackOnAllSupportedApis() {
        for (depth in listOf(16, 24)) {
            val file = fixture("fixture-$depth.flac")
            val oldApiMetadata = AudioSpecification("audio/flac", 0, 0, -1)

            val spec = requireNotNull(LocalAudioSpecificationProbe.read(context, Uri.fromFile(file), oldApiMetadata))

            assertEquals("audio/flac", spec.mimeType)
            assertEquals(48_000, spec.sampleRate)
            assertEquals(depth, spec.bitDepth)
            assertEquals(1, spec.channelCount)
            assertEquals(if (depth == 16) "SQ" else "HR", spec.qualityBadge?.compactLabel)
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun indexReadsKnownFlacWithOneFileOpenAndKeepsItsBitrate() {
        val provider = ProbeFileProvider(fixture("fixture-24.flac"))
        val (isolated, uri) = fixtureSource(provider)
        val song = indexedFlac(uri)

        val spec = requireNotNull(LocalAudioSpecificationProbe.readForIndex(isolated, song))

        assertEquals(1, provider.opens)
        assertEquals("audio/flac", spec.mimeType)
        assertEquals(48_000, spec.sampleRate)
        assertEquals(24, spec.bitDepth)
        assertEquals(1, spec.channelCount)
        assertEquals(song.bitrate, spec.bitrate)
        assertEquals("HR", spec.qualityBadge?.compactLabel)
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun indexFallsBackWhenReadingTheFlacHeaderFails() {
        val provider = ProbeFileProvider(fixture("fixture-16.flac"), failNextRead = true)
        val (isolated, uri) = fixtureSource(provider)

        val spec = requireNotNull(LocalAudioSpecificationProbe.readForIndex(isolated, indexedFlac(uri)))

        assertTrue(provider.opens > 1)
        assertEquals(16, spec.bitDepth)
        assertEquals("SQ", spec.qualityBadge?.compactLabel)
    }

    @Test
    fun tagReaderReturnsFlacDepthWithoutRelyingOnApi31MetadataKeys() {
        val file = fixture("fixture-24.flac")

        val tag = requireNotNull(LocalTagReader.read(context, Uri.fromFile(file).toString()))

        assertEquals(24, tag.bitDepth)
        assertEquals(48_000, tag.sampleRate)
        assertEquals("Fixture", tag.title)
        assertEquals("Test Artist", tag.artist)
        assertTrue(tag.retrieverSucceeded)
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun flacCommentsRecoverTagsWhenSystemMetadataReadFails() {
        val provider = ProbeFileProvider(fixture("fixture-24.flac"), failNextRead = true)
        val (isolated, uri) = fixtureSource(provider)

        val tag = requireNotNull(LocalTagReader.read(isolated, uri))

        assertEquals(2, provider.opens)
        assertEquals(24, tag.bitDepth)
        assertEquals("Fixture", tag.title)
        assertEquals("Test Artist", tag.artist)
        assertTrue(tag.retrieverSucceeded)
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun specificationFallbackDoesNotMarkFailedTagsAsCacheable() {
        val file = fixture("fixture-24-no-comments.flac")
        val provider = ProbeFileProvider(file, failNextRead = true)
        val (isolated, uri) = fixtureSource(provider)

        // 第一次系统读取失败，原生解析只读到 STREAMINFO。
        val specificationOnly = requireNotNull(LocalTagReader.read(isolated, uri))
        assertEquals(2, provider.opens)
        assertEquals(24, specificationOnly.bitDepth)
        assertEquals(48_000, specificationOnly.sampleRate)
        assertEquals("", specificationOnly.title)
        assertEquals("", specificationOnly.artist)
        assertFalse(specificationOnly.retrieverSucceeded)

        // 在同一 URI 恢复完整标签，验证规格回退没有把空标签当成读取成功。
        fixture("fixture-24.flac").copyTo(file, overwrite = true)
        val retried = requireNotNull(LocalTagReader.read(isolated, uri))
        assertTrue(retried.retrieverSucceeded)
        assertEquals("Fixture", retried.title)
        assertEquals("Test Artist", retried.artist)
    }

    @Test
    fun prefixedFlacUsesStreamInfoEvenWhenPlatformRetrieverCannotReadIt() {
        val original = fixture("fixture-24.flac")
        val file = File(root, "prefixed.flac")
        val id3 = byteArrayOf(73, 68, 51, 4, 0, 0, 0, 0, 0, 8) + ByteArray(8)
        file.outputStream().use { output ->
            output.write(id3)
            original.inputStream().use { it.copyTo(output) }
        }

        val spec = requireNotNull(LocalAudioSpecificationProbe.read(context, Uri.fromFile(file)))

        assertEquals("audio/flac", spec.mimeType)
        assertEquals(24, spec.bitDepth)
        assertEquals(48_000, spec.sampleRate)
    }

    @Test
    fun extractorCompletesCompressedTrackWithoutInventingPcmDepth() {
        val file = fixture("fixture-128.mp3")
        val spec = requireNotNull(LocalAudioSpecificationProbe.read(context, Uri.fromFile(file),
            AudioSpecification("audio/mpeg", 0, 128_000)))

        assertEquals("audio/mpeg", spec.mimeType)
        assertEquals(44_100, spec.sampleRate)
        assertEquals(128_000, spec.bitrate)
        assertEquals(-1, spec.bitDepth)
        assertNotNull(spec.qualityBadge)
    }

    @Test
    fun nonAudioFileDoesNotReceiveAFlacBadgeFromItsExtension() {
        val file = File(root, "not-audio.flac").apply { writeText("not an audio file") }
        val uri = Uri.fromFile(file)

        assertNull(LocalAudioSpecificationProbe.read(context, uri))
        assertNull(LocalAudioSpecificationProbe.readForIndex(context, indexedFlac(uri.toString()))?.qualityBadge)
    }

    private fun indexedFlac(uri: String) = LocalSong(
        id = "fixture",
        uri = uri,
        title = "Fixture",
        artist = "Test Artist",
        album = "",
        durationMs = 0L,
        sizeBytes = 0L,
        mimeType = "audio/flac",
        sampleRate = 0,
        bitrate = 900_000,
        modifiedAt = 0L,
        addedAt = 0L,
        folder = "",
    )

    @androidx.annotation.RequiresApi(29)
    private fun fixtureSource(provider: ProbeFileProvider): Pair<Context, String> {
        val authority = "com.leyu.melora.probe-fixture"
        provider.attachInfo(context, ProviderInfo().apply { this.authority = authority })
        val resolver = ContentResolver.wrap(provider)
        val isolated = object : ContextWrapper(context) {
            override fun getContentResolver() = resolver
        }
        return isolated to "content://$authority/song.flac"
    }

    private fun fixture(name: String): File = File(root, name).also { file ->
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }

    private class ProbeFileProvider(
        private val file: File,
        private var failNextRead: Boolean = false,
    ) : ContentProvider() {
        var opens = 0
            private set

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opens++
            if (failNextRead) {
                failNextRead = false
                throw IllegalStateException("Injected first metadata read failure")
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/flac"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
