package com.leyu.melora.playback.local

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.Id3Writer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class LocalCoverReadTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val root = File(target.cacheDir, "cover-test-${System.nanoTime()}").apply { mkdirs() }
    private val audio = File(root, "track.mp3").apply {
        instrumentation.context.assets.open("audio/fixture-128.mp3").use { input -> outputStream().use(input::copyTo) }
    }
    private val opens = AtomicInteger()
    private val started = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val authority = "media"
    private val queried = CountDownLatch(1)
    private val queries = AtomicInteger()
    private val provider = object : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opens.incrementAndGet()
            started.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            return ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            queries.incrementAndGet()
            queried.countDown()
            return MatrixCursor(arrayOf("_data")).apply { addRow(arrayOf(audio.absolutePath)) }
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    private val resolver = ContentResolver.wrap(provider.apply {
        attachInfo(target, ProviderInfo().apply { this.authority = this@LocalCoverReadTest.authority })
    })
    private val context = object : ContextWrapper(target) {
        override fun getCacheDir() = root
        override fun getContentResolver() = resolver
    }
    private val song = LocalSong("test", "content://$authority/${root.name}.mp3", "测试", "", "",
        1000, audio.length(), "audio/mpeg", 44100, 128000, 1, 1, folder = root.path)

    @After fun cleanup() {
        resume.countDown()
        root.deleteRecursively()
    }

    private fun embed() {
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        bmp.recycle()
        Id3Writer.write(audio, null, null, null, out.toByteArray(), null)
    }

    @Test fun oneReadForConcurrentRowsEvenIfFirstRowLeaves() = runBlocking {
        embed()
        val leader = async(Dispatchers.IO) { LocalTagReader.listCoverUri(context, song) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val others = List(12) { async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            LocalTagReader.listCoverUri(context, song.copy(id = "cue-$it"))
        } }
        leader.cancelAndJoin()
        resume.countDown()
        val results = others.awaitAll().distinct()
        assertNotNull(results.single())
        assertEquals(1, opens.get())
        assertEquals(0, queries.get())
    }

    @Test fun pendingCoverBlocksSameFileWriteOnlyAndCancellationReleasesTheGate() = runBlocking {
        val file = Uri.fromFile(audio)
        val uri = Uri.parse(song.uri)
        val read = async(Dispatchers.IO) {
            LocalMediaIoCoordinator.withCoverRead(context, uri) {
                started.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(0, queries.get())
            val write = async(Dispatchers.IO) {
                LocalMediaIoCoordinator.withWrite(context, file) { fail("不应覆盖正在读取的音频") }
            }
            assertTrue(queried.await(3, TimeUnit.SECONDS))
            LocalMediaIoCoordinator.withWrite(context, Uri.fromFile(File(root, "other.mp3"))) { Unit }
            LocalMediaIoCoordinator.withWrite(context, file, allowOpenReaders = true) { Unit }
            write.cancelAndJoin()
            val count = queries.get()
            LocalMediaIoCoordinator.withCoverRead(context, uri) { Unit }
            assertEquals(count, queries.get())
        } finally {
            resume.countDown()
            read.await()
        }
        LocalMediaIoCoordinator.withWrite(context, file) { Unit }
    }

    @Test fun coverWaitsForAnExistingFileWriter() = runBlocking {
        val read = LocalMediaIoCoordinator.withWrite(context, Uri.fromFile(audio)) {
            val waiting = async(Dispatchers.IO) {
                LocalMediaIoCoordinator.withCoverRead(context, Uri.parse(song.uri)) { started.countDown() }
            }
            assertTrue(queried.await(3, TimeUnit.SECONDS))
            assertFalse(started.await(75, TimeUnit.MILLISECONDS))
            waiting
        }
        read.await()
        assertEquals(0L, started.count)
    }

    @Test fun confirmedAbsenceExpiresOnFileChange() = runBlocking {
        resume.countDown()
        assertNull(LocalTagReader.listCoverUri(context, song))
        val first = opens.get()
        assertTrue(first > 0)
        repeat(3) { assertNull(LocalTagReader.listCoverUri(context, song)) }
        assertEquals(first, opens.get())
        embed()
        assertNotNull(LocalTagReader.listCoverUri(context, song.copy(sizeBytes = audio.length())))
    }

    @Test fun diskBudgetShrinksOriginalsAndThumbnailsIndependently() {
        val covers = File(root, LOCAL_COVER_CACHE_DIR).apply { mkdirs() }
        val thumbnails = File(covers, "thumbs").apply { mkdirs() }
        fun fixture(directory: File, name: String, bytes: Int, modifiedAt: Long) =
            File(directory, name).apply {
                writeBytes(ByteArray(bytes))
                assertTrue(setLastModified(modifiedAt))
            }
        val old = System.currentTimeMillis() - 120_000
        val recent = old + 60_000
        val oldCover = fixture(covers, "old.img", 20, old)
        val newCover = fixture(covers, "new.img", 20, recent)
        val oldThumbnail = fixture(thumbnails, "old.img", 10, old)
        val newThumbnail = fixture(thumbnails, "new.img", 10, recent)
        val otherFile = fixture(covers, "unmanaged.txt", 10, old)

        assertEquals(60L, LocalTagReader.trimDisk(context, Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(30L, LocalTagReader.trimDisk(context, coverBytes = 20, thumbnailBytes = 10))
        assertFalse(oldCover.exists())
        assertTrue(newCover.isFile)
        assertFalse(oldThumbnail.exists())
        assertTrue(newThumbnail.isFile)
        assertEquals(0L, LocalTagReader.trimDisk(context, coverBytes = 0, thumbnailBytes = 0))
        assertFalse(newCover.exists())
        assertFalse(newThumbnail.exists())
        assertTrue(audio.isFile)
        assertTrue(otherFile.isFile)
    }
}
