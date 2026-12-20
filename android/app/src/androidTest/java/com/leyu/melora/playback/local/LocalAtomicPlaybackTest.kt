package com.leyu.melora.playback.local

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.MeloraDataSourceFactory
import com.leyu.melora.playback.patchMp3Tags
import com.leyu.melora.playback.replaceFile
import com.leyu.melora.playback.skipId3Prefix
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class LocalAtomicPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = Files.createTempDirectory(context.cacheDir.toPath(), "local-atomic-playback-").toFile()
    private val factory = MeloraDataSourceFactory(context, DefaultDataSource.Factory(context))

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun existingStreamSurvivesReplacementButAnOldSeekOffsetReadsDifferentBytes() {
        val file = fixture("track.mp3")
        val uri = Uri.fromFile(file)
        val original = file.readBytes()
        val staged = stageTagWrite(file)
        val rewritten = staged.readBytes()
        val originalAudioOffset = audioOffset(original)
        val rewrittenAudioOffset = audioOffset(rewritten)
        // fixture-128 的首个 MPEG 帧是 Info 帧，占 417 字节。
        val oldSeekOffset = originalAudioOffset + 417
        val newSeekOffset = rewrittenAudioOffset + 417
        assertTrue("旧定位点在新 ID3 标签内部", oldSeekOffset < rewrittenAudioOffset)
        assertArrayEquals("音频帧相同，仅 ID3 前缀增长",
            original.copyOfRange(originalAudioOffset, original.size),
            rewritten.copyOfRange(rewrittenAudioOffset, rewritten.size))

        stream(uri).use { playing ->
            // 模拟播放器已经计算了拖动位置，并读到了该字节。
            val prefix = ByteArray(oldSeekOffset).also { DataInputStream(playing).readFully(it) }
            assertArrayEquals(original.copyOfRange(0, oldSeekOffset), prefix)
            // 在隔离夹具上故意绕开写租约，测量原子替换本身的行为。
            replaceFile(staged, file, requireAtomicMove = true)
            val oldAudio = original.copyOfRange(oldSeekOffset, original.size)
            assertArrayEquals("已打开的描述符继续读取原文件", oldAudio, playing.readBytes())
            val reopened = stream(uri, oldSeekOffset).use { it.readBytes() }
            assertArrayEquals(rewritten.copyOfRange(oldSeekOffset, rewritten.size), reopened)
            assertFalse("按旧字节位置重新打开会从新标签中读取", oldAudio.contentEquals(reopened))
            assertArrayEquals("按新布局计算的位置仍能读取相同音频",
                oldAudio, stream(uri, newSeekOffset).use { it.readBytes() })
        }
        assertArrayEquals("从头打开可以读取完整的新文件", rewritten, stream(uri).use { it.readBytes() })
    }

    @Test
    fun playbackReadLeaseHoldsBackAtomicReplacementUntilClose() = runBlocking<Unit> {
        val file = fixture("track.mp3")
        val uri = Uri.fromFile(file)
        val original = file.readBytes()
        val staged = stageTagWrite(file)
        val rewritten = staged.readBytes()
        val writer = stream(uri).use { playing ->
            assertTrue(playing.read() >= 0) // 首次读取打开 DataSource 并持有读租约。
            async(start = CoroutineStart.UNDISPATCHED) {
                LocalMediaIoCoordinator.withWrite(context, uri) { replaceFile(staged, file, requireAtomicMove = true) }
            }.also {
                assertNull("播放流保持打开时写入应等待", withTimeoutOrNull(200L) { it.await() })
                assertArrayEquals(original, file.readBytes())
                assertTrue(staged.isFile)
            }
        }
        withTimeout(5_000L) { writer.await() }
        assertFalse(staged.exists())
        assertArrayEquals(rewritten, stream(uri).use { it.readBytes() })
    }

    @Test
    fun waitingWriteCanBeCancelledBeforeSwitchingTracks() = runBlocking<Unit> {
        val file = fixture("track.mp3")
        val next = fixture("next.mp3")
        val uri = Uri.fromFile(file)
        val original = file.readBytes()
        val staged = stageTagWrite(file)
        val rewritten = staged.readBytes()
        stream(uri).use { playing ->
            assertTrue(playing.read() >= 0)
            val writer = async(start = CoroutineStart.UNDISPATCHED) {
                LocalMediaIoCoordinator.withWrite(context, uri) { replaceFile(staged, file, requireAtomicMove = true) }
            }
            assertNull(withTimeoutOrNull(200L) { writer.await() })
            withTimeout(5_000L) { writer.cancelAndJoin() }
            assertArrayEquals("取消等待不影响打开中的播放器",
                original.copyOfRange(1, original.size), playing.readBytes())
            assertArrayEquals(original, file.readBytes())
            assertTrue(staged.isFile)
        }
        assertArrayEquals(next.readBytes(), stream(Uri.fromFile(next)).use { it.readBytes() })
        withTimeout(5_000L) {
            LocalMediaIoCoordinator.withWrite(context, uri) { replaceFile(staged, file, requireAtomicMove = true) }
        }
        assertArrayEquals(rewritten, file.readBytes())
    }

    private fun fixture(name: String): File = File(root, name).also { file ->
        instrumentation.context.assets.open("audio/fixture-128.mp3").use { input ->
            file.outputStream().use(input::copyTo)
        }
    }

    private fun stageTagWrite(file: File): File = file.copyTo(File(root, "staged.mp3")).also { staged ->
        val lyrics = "[00:00.00]验证标签变长后 MP3 音频帧的读取位置\n".repeat(32)
        patchMp3Tags(staged, LocalTagPatch(lyrics = lyrics))
    }

    private fun audioOffset(bytes: ByteArray): Int = bytes.inputStream().buffered().use { it.skipId3Prefix().toInt() }

    private fun stream(uri: Uri, position: Int = 0) =
        DataSourceInputStream(factory.createDataSource(), DataSpec(uri).subrange(position.toLong()))
}
