package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalPlaybackRecoveryTest {
    @Test fun writeFailureRunsOffTheCallerThreadAndPreservesTheIndexWithoutRetrying() = withIndex { fixture ->
        File(fixture.directory, "local_media.json.tmp").mkdir()
        val caller = Thread.currentThread()
        val writer = AtomicReference<Thread>()
        val reported = mutableListOf<IOException>()
        fixture.context.beforeFiles = { writer.set(Thread.currentThread()) }

        val retry = discardFailedLocalMatch(fixture.song, { true }) {
            assertSame("失败处理应返回调用方线程", caller, Thread.currentThread())
            reported += it
        }

        assertFalse("索引仍匹配坏文件时不能 prepare 重试", retry)
        assertEquals(1, reported.size)
        assertNotNull(writer.get())
        assertNotSame("磁盘写入不能占用播放/UI线程", caller, writer.get())
        assertEquals(fixture.song, LocalMediaStore.find(fixture.song.id))
        assertEquals("original-index", fixture.target.readText())
        assertTrue("清理索引不得删除用户音频", fixture.audio.exists())
    }

    @Test fun successfulIndexCommitAllowsRetryAndKeepsTheAudioFile() = withIndex { fixture ->
        val retry = discardFailedLocalMatch(fixture.song, { true }) { fail("正常提交不应报错: $it") }
        assertTrue(retry)
        assertNull(LocalMediaStore.find(fixture.song.id))
        assertEquals(0, JSONObject(fixture.target.readText()).getJSONArray("songs").length())
        assertTrue(fixture.audio.exists())
    }

    @Test fun replacementPublishedBeforeTheIoRunsCannotBeDiscardedAsTheOldFile() = withIndex { fixture ->
        val replacement = fixture.song.copy(modifiedAt = fixture.song.modifiedAt + 1, sizeBytes = fixture.song.sizeBytes + 1)
        LocalMediaStore.replaceAll(listOf(replacement))
        val saved = fixture.target.readText()
        val retry = discardFailedLocalMatch(fixture.song, { true }) { fail("新文件已替换旧匹配: $it") }
        assertTrue(retry)
        assertEquals(replacement, LocalMediaStore.find(replacement.id))
        assertEquals(saved, fixture.target.readText())
    }

    @Test(timeout = 10_000)
    fun lateSuccessAndFailureCannotTouchANewerGenerationOrPausedPlayback() = withIndex { fixture ->
        for (failWrite in listOf(false, true)) for (change in listOf("generation", "track", "pause")) {
            LocalMediaStore.replaceAll(listOf(fixture.song))
            val temp = File(fixture.directory, "local_media.json.tmp")
            if (failWrite) temp.mkdir()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            fixture.context.beforeFiles = {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS)) { "fixture IO wait expired" }
            }
            var generation = 1
            var uid = "failed-track"
            var playing = true
            var stopped = false
            val request = async(start = CoroutineStart.UNDISPATCHED) {
                discardFailedLocalMatch(fixture.song, {
                    generation == 1 && uid == "failed-track" && playing
                }, { stopped = true })
            }
            try {
                assertTrue("应进入真实索引持久化", entered.await(3, TimeUnit.SECONDS))
                when (change) {
                    "generation" -> generation++
                    "track" -> uid = "user-selected"
                    "pause" -> playing = false
                }
            } finally {
                release.countDown()
            }
            assertFalse("迟到结果不可重试: $failWrite/$change", request.await())
            assertFalse("迟到失败不可暂停新播放或覆盖提示: $failWrite/$change", stopped)
            fixture.context.beforeFiles = {}
            temp.delete()
        }
    }

    @Test(timeout = 5_000)
    fun cancellationIsNotConvertedIntoAPersistenceFailureOrRetry() = withIndex { fixture ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fixture.context.beforeFiles = {
            entered.countDown()
            check(release.await(3, TimeUnit.SECONDS)) { "fixture IO wait expired" }
        }
        var reported = false
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            discardFailedLocalMatch(fixture.song, { true }, { reported = true })
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            request.cancel()
        } finally {
            release.countDown()
        }
        try {
            request.await()
            fail("取消必须传播给调用方")
        } catch (_: CancellationException) {
            assertFalse(reported)
        }
        request.join()
    }

    private fun withIndex(test: suspend kotlinx.coroutines.CoroutineScope.(Fixture) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("local-playback-recovery").toFile()
        val audio = File(directory, "fixture.wav").apply { writeText("audio fixture") }
        val song = LocalSong("recovery-local", audio.toURI().toString(), "Fixture", "Fixture Artist", "Fixture",
            20_000L, audio.length(), "audio/wav", 8_000, 128_000, 1L, 1L, folder = directory.path)
        val context = FilesContext(directory)
        val contextField = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = contextField.get(LocalMediaStore)
        val previousSongs = LocalMediaStore.songs.value
        try {
            contextField.set(LocalMediaStore, null)
            LocalMediaStore.replaceAll(listOf(song))
            val target = File(directory, "local_media.json").apply { writeText("original-index") }
            contextField.set(LocalMediaStore, context)
            test(Fixture(directory, audio, target, song, context))
        } finally {
            context.beforeFiles = {}
            contextField.set(LocalMediaStore, null)
            LocalMediaStore.replaceAll(previousSongs)
            contextField.set(LocalMediaStore, previousContext)
            directory.deleteRecursively()
        }
    }

    private data class Fixture(val directory: File, val audio: File, val target: File, val song: LocalSong, val context: FilesContext)

    private class FilesContext(private val directory: File) : ContextWrapper(null) {
        @Volatile var beforeFiles: () -> Unit = {}
        override fun getFilesDir(): File = directory.also { beforeFiles() }
        override fun getApplicationContext(): Context = this
    }
}
