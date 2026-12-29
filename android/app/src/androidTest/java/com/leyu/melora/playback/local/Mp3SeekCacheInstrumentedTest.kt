package com.leyu.melora.playback.local

import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 27)
@androidx.annotation.OptIn(UnstableApi::class)
class Mp3SeekCacheInstrumentedTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = Files.createTempDirectory(app.cacheDir.toPath(), "seek-index").toFile()
    private val context = object : ContextWrapper(app) {
        override fun getCacheDir(): File = root
    }
    private val audio = root.resolve("long.mp3").apply { writeBytes(ByteArray(64 * 1024)) }
    private val dir = root.resolve(Mp3SeekCache.DIRECTORY)

    @After fun clean() {
        root.deleteRecursively()
    }

    private fun open(duration: Long = 1_800_000_000L, first: Long = 128, size: Long = audio.length()) =
        Mp3SeekCache.open(LocalStreamInfo(context, Uri.fromFile(audio), Long.MAX_VALUE, emptyMap()) {}, size, first, duration)

    private fun Mp3SeekCache.Session.record(range: IntRange) = runBlocking {
        for (i in range) append(i * 1_010_000L, 128 + i * 100L, scanning = true)
        requireNotNull(save()).join()
    }

    private fun restoredPosition() = requireNotNull(open()).index.getSeekPoints(100_000_000).first.position

    @Test fun shortOrUnidentifiedAudioDoesNotCreateAnIndex() {
        assertNull(open(duration = 1_799_998_999))
        assertNotNull(open(duration = 1_799_999_977))
        val changed = LocalStreamInfo(context, Uri.fromFile(audio), 1L, emptyMap()) {}
        assertNull(Mp3SeekCache.open(changed, audio.length(), 128, 1_800_000_000L))
        assertNull(open(duration = -1))
        assertNull(open(size = audio.length() + 1))
        assertNull(open(first = audio.length()))
        assertFalse(dir.exists())
    }

    @Test fun longerPrefixSurvivesLateWritersAndCanGrowAfterReopen() {
        val late = requireNotNull(open())
        requireNotNull(open()).record(1..50)
        late.record(1..30)
        assertEquals(5128L, restoredPosition())
        requireNotNull(open()).record(51..70)
        assertEquals(7128L, restoredPosition())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun replacementWithSameNameLengthAndTimestampCannotReuseOldOffsets() {
        requireNotNull(open()).record(1..40)
        assertEquals(4128L, restoredPosition())
        assertEquals(129L, requireNotNull(open(first = 129)).index.getSeekPoints(80_000_000).first.position)
        val replacement = root.resolve("replacement.mp3")
        replacement.writeBytes(ByteArray(audio.length().toInt()) { 1 })
        assertTrue(replacement.setLastModified(audio.lastModified()))
        assertTrue(replacement.renameTo(audio))
        assertEquals(128L, restoredPosition())
    }

    @Test fun corruptionAndInvalidOffsetsFallBackToFirstFrame() {
        requireNotNull(open()).record(1..40)
        val file = dir.listFiles()!!.single()
        val good = file.readBytes()
        fun invalidOffset(offset: Long) = good.copyOf().apply {
            val buffer = ByteBuffer.wrap(this)
            buffer.putLong(12, offset)
            val crc = CRC32().apply { update(buffer.array(), 4, buffer.capacity() - 4) }
            buffer.putInt(0, crc.value.toInt())
        }
        for (bad in listOf(good.copyOf(15), good.copyOf().apply { this[19] = (this[19].toInt() xor 1).toByte() },
            invalidOffset(128), invalidOffset(audio.length()))) {
            file.writeBytes(bad)
            assertEquals(128L, restoredPosition())
            assertFalse(file.exists())
        }
    }

    @Test fun clearDoesNotAllowAPlayingSessionToWriteBack() = runBlocking {
        val session = requireNotNull(open())
        for (i in 1..90) session.append(i * 1_010_000L, 128 + i * 100L, scanning = true)
        val pending = requireNotNull(session.save())
        Mp3SeekCache.clear(context)
        pending.join()
        session.append(100_000_000, 10_128, scanning = false)
        assertNull(session.save())
        assertFalse(dir.exists())
    }
}
