package com.leyu.melora.playback.local

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.AudioSpecification
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun tagReaderReturnsFlacDepthWithoutRelyingOnApi31MetadataKeys() {
        val file = fixture("fixture-24.flac")

        val tag = requireNotNull(LocalTagReader.read(context, Uri.fromFile(file).toString()))

        assertEquals(24, tag.bitDepth)
        assertEquals(48_000, tag.sampleRate)
        assertEquals("Fixture", tag.title)
        assertEquals("Test Artist", tag.artist)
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

        assertNull(LocalAudioSpecificationProbe.read(context, Uri.fromFile(file)))
    }

    private fun fixture(name: String): File = File(root, name).also { file ->
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }


}
