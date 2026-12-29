package com.leyu.melora.playback

import com.leyu.melora.R
import com.leyu.melora.releaseAudioCacheFixture
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实 loopback HTTP 下载回归；只用测试 APK 脚本、测试 SAF provider 与 androidTest 音频资产。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4::class)
class DownloadTransferInstrumentedTest {
    @get:Rule val isolatedSettings: TestRule = IsolatedSettingsRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = TransferFixtureContext(instrumentation.targetContext)
    private val scriptStore by lazy { LxScriptStore(context) }
    private val tree get() = DocumentsContract.buildTreeDocumentUri("${instrumentation.context.packageName}.download-fixture", "root")
    private val songs = mutableSetOf<String>()
    private var localMediaBinding: AutoCloseable? = null

    @Before fun setup() = runBlocking<Unit> {
        // 前面的 Service 用例可能创建全局缓存；先退役，避免本组首例复用其它目录的完整音频。
        releaseAudioCacheFixture()
        resetDownloadCenterStorage()
        context.root.deleteRecursively()
        context.root.mkdirs()
        DownloadFixtureProvider.grantTree(instrumentation, false)
        context.contentResolver.call(tree, "reset", null, null)
        MeloraSettings.init(context)
        MeloraSettings.downloadPath.value = tree.toString()
        MeloraSettings.downloadQuality.value = "320k"
        MeloraSettings.downloadAutoSwitchSource.value = true
        MeloraSettings.downloadSkipSameName.value = false
        MeloraSettings.downloadEmbedCover.value = false
        MeloraSettings.downloadEmbedLyric.value = false
        MeloraSettings.downloadFileNameFormat.value = "song-artist"
        DownloadCenter.init(context.filesDir)
        localMediaBinding = bindLocalMediaIndex(context)
        SourceResolver.clearCache()
        LxScriptPool.reload(context)
    }

    @After fun cleanup() = runBlocking<Unit> {
        try {
            songs.forEach(DownloadCenter::remove)
            songs.clear()
            SourceResolver.clearCache()
            scriptStore.list().forEach { scriptStore.remove(it.id) }
            LxScriptPool.reload(context)
            releaseAudioCacheFixture()
            context.contentResolver.call(tree, "reset", null, null)
            context.getSharedPreferences(MeloraSettings.PREFS, 0).edit().clear().commit()
            // DownloadCenter.init 是进程级单次初始化，不能让下一组测试继续写已删除的夹具目录。
            resetDownloadCenterStorage()
        } finally {
            localMediaBinding?.close()
        }
        context.root.deleteRecursively()
    }

    @Test fun recordCommitFailureRollsBackOnlyNewFileAndCanRetry() =
        assertPublicationAfterWriteFailure(indexFailure = false)

    @Test fun indexFailureAfterRecordCommitPreservesPublishedResource() =
        assertPublicationAfterWriteFailure(indexFailure = true)

    @Test fun clearingCompletedRecordsDuringIndexFailureKeepsPublishedResource() =
        assertPublicationAfterWriteFailure(indexFailure = true, clearCompletedRecords = true)

    @Test fun masterDownloadRequestsItsOwnTierDespiteAnExistingHiResFile() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/flac24bit" to HttpResponse(200, asset("audio/fixture-24.flac")),
            "/master" to HttpResponse(200, asset("audio/fixture-master-24.flac")),
        )).use { server ->
            installMasterSource(server)
            val song = song("transfer-master")
            MeloraSettings.downloadSkipSameName.value = true
            MeloraSettings.downloadQuality.value = "flac24bit"
            val _ = download(song).getOrThrow()
            val ordinary = requireNotNull(DownloadCenter.saved(song.uid))
            assertEquals(48_000, ordinary.audioSpec?.sampleRate)
            assertEquals(null, ordinary.sourceQuality)

            MeloraSettings.downloadQuality.value = "master"
            assertTrue(download(song).getOrThrow().contains("母带档"))
            val master = requireNotNull(DownloadCenter.saved(song.uid))
            assertTrue(ordinary.savedUri != master.savedUri)
            assertEquals(192_000, master.audioSpec?.sampleRate)
            assertEquals(24, master.audioSpec?.bitDepth)
            assertEquals("flac24bit", master.audioSpec?.verifiedQuality)
            assertEquals("master", master.sourceQuality)
            assertEquals(2, listFiles().size)

            releaseAudioCacheFixture()
            SourceResolver.clearCache()
            assertTrue(download(song).getOrThrow().contains("已跳过"))
            assertEquals(master.savedUri, DownloadCenter.saved(song.uid)?.savedUri)
            assertEquals(1, server.count("/flac24bit"))
            assertEquals(1, server.count("/master"))
            assertEquals(2, listFiles().size)
            assertTemporaryFilesClean()
        }
    }

    @Test fun masterDownloadStopsAtStreamInfoWhenTheSavedFileHasTheSamePcm() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val audio = asset("audio/fixture-24.flac")
        LoopbackAudioServer(mapOf(
            "/flac24bit" to HttpResponse(200, audio),
            "/master" to HttpResponse(200, audio, bytesToSend = 42),
        )).use { server ->
            installMasterSource(server)
            val song = song("transfer-master-same-pcm")
            MeloraSettings.downloadSkipSameName.value = true
            MeloraSettings.downloadQuality.value = "flac24bit"
            val _ = download(song).getOrThrow()
            val savedUri = requireNotNull(DownloadCenter.saved(song.uid)?.savedUri)

            MeloraSettings.downloadQuality.value = "master"
            assertTrue(download(song).getOrThrow().contains("已有相同音频"))
            assertEquals(1, server.count("/master"))
            assertEquals(1, listFiles().size)
            assertEquals(savedUri, DownloadCenter.saved(song.uid)?.savedUri)
            assertEquals("master", DownloadCenter.saved(song.uid)?.sourceQuality)
            assertTemporaryFilesClean()
        }
    }

    @Test fun masterDeduplicationKeepsTheBetterWholeDownload() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        // 合成静音。ffmpeg -f lavfi -i anullsrc=r=44100:cl=mono -t 1 -c:a flac -sample_fmt s16
        // -map_metadata -1 -metadata_header_padding 0 fixture-16-44100.flac
        val original = asset("audio/fixture-16-44100.flac")
        LoopbackAudioServer(mapOf(
            "/old" to HttpResponse(200, original),
            "/better" to HttpResponse(200, asset("audio/fixture-16.flac"), supportsProbe = false),
            "/duplicate" to HttpResponse(200, original, supportsProbe = false),
        )).use { server ->
            val track = song("master-better-than-duplicate")
            installSources(server, Source("initial", "/old"))
            MeloraSettings.downloadSkipSameName.value = true
            MeloraSettings.downloadQuality.value = "flac"
            val _ = download(track).getOrThrow()
            val old = requireNotNull(DownloadCenter.saved(track.uid))
            assertEquals(44_100, old.audioSpec?.sampleRate)

            AudioCacheStore.clearAll(context)
            replaceSources(server, Source("better", "/better"), Source("duplicate", "/duplicate"))
            MeloraSettings.downloadQuality.value = "master"
            val _ = withTimeout(25_000) { download(track) }.getOrThrow()

            assertEquals(1, server.count("/better"))
            assertEquals(1, server.count("/duplicate"))
            val saved = requireNotNull(DownloadCenter.saved(track.uid))
            assertEquals(48_000, saved.audioSpec?.sampleRate)
            assertEquals(48_000, inspectDownloadAudio(context, Uri.parse(requireNotNull(saved.savedUri)))?.spec?.sampleRate)
            assertEquals(44_100, inspectDownloadAudio(context, Uri.parse(requireNotNull(old.savedUri)))?.spec?.sampleRate)
            assertEquals(2, listFiles().size)
            assertTemporaryFilesClean()
        }
    }

    @Test fun masterDownloadContinuesWhenItsInitiallyMatchingFileDisappears() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val audio = asset("audio/fixture-24.flac")
        val opened = CountDownLatch(1)
        val sendBody = CountDownLatch(1)
        LoopbackAudioServer(mapOf(
            "/flac24bit" to HttpResponse(200, audio),
            "/master" to HttpResponse(200, audio, headersSent = opened, waitBeforeBody = sendBody),
        )).use { server ->
            installMasterSource(server)
            val song = song("transfer-master-file-disappears")
            MeloraSettings.downloadSkipSameName.value = true
            MeloraSettings.downloadQuality.value = "flac24bit"
            val _ = download(song).getOrThrow()
            val savedUri = Uri.parse(requireNotNull(DownloadCenter.saved(song.uid)?.savedUri))

            MeloraSettings.downloadQuality.value = "master"
            val task = async(Dispatchers.IO) { download(song) }
            try {
                assertTrue(opened.await(8, TimeUnit.SECONDS))
                assertTrue(DocumentsContract.deleteDocument(context.contentResolver, savedUri))
                assertTrue(listFiles().isEmpty())
                sendBody.countDown()

                assertTrue(withTimeout(15_000) { task.await() }.getOrThrow().startsWith("已下载"))
                val replacement = requireNotNull(DownloadCenter.saved(song.uid))
                assertNotNull(inspectDownloadAudio(context, Uri.parse(requireNotNull(replacement.savedUri))))
                assertEquals("master", replacement.sourceQuality)
                assertEquals(1, server.count("/master"))
                assertEquals(1, listFiles().size)
                assertTemporaryFilesClean()
            } finally {
                sendBody.countDown()
                withTimeout(8_000) { task.join() }
            }
        }
    }

    private fun assertPublicationAfterWriteFailure(
        indexFailure: Boolean,
        clearCompletedRecords: Boolean = false,
    ) = runBlocking<Unit> {
        val headersSent = CountDownLatch(1)
        val resumeBody = CountDownLatch(1)
        val blocker = File(context.filesDir, if (indexFailure) "local_media.json.tmp" else "downloads.json.tmp")
        LoopbackAudioServer(mapOf(
            "/commit" to HttpResponse(200, asset("audio/fixture-320.mp3"),
                headersSent = headersSent, waitBeforeBody = resumeBody),
        )).use { server ->
            installSources(server, Source("commit", "/commit"))
            val song = song("transfer-commit-$indexFailure")
            val task = async(Dispatchers.IO) { download(song) }
            val clearedUri = AtomicReference<String>()
            try {
                assertTrue("download did not open response", headersSent.await(8, TimeUnit.SECONDS))
                assertTrue(blocker.mkdir()) // 模拟原子写入不可用，不触及用户文件或填满设备磁盘。
                File(blocker, "keep").writeText("fault fixture")
                if (clearCompletedRecords) context.onFilesDirRead = {
                    val done = DownloadCenter.saved(song.uid)?.takeIf { it.status == DownloadCenter.Status.Done }
                    if (done != null && clearedUri.compareAndSet(null, requireNotNull(done.savedUri))) {
                        assertTrue(DownloadCenter.clearFinished())
                    }
                }
                resumeBody.countDown()
                val result = withTimeout(20_000) { task.await() }
                if (indexFailure) {
                    assertTrue("已保存的音频不因索引失败而改报失败", result.isSuccess)
                    val uri = if (clearCompletedRecords) {
                        assertTrue(DownloadCenter.records.value.none { it.id == song.uid })
                        requireNotNull(clearedUri.get())
                    } else {
                        val saved = requireNotNull(DownloadCenter.saved(song.uid))
                        assertEquals(DownloadCenter.Status.Done, saved.status)
                        requireNotNull(saved.savedUri)
                    }
                    assertEquals(1, listFiles().size)
                    assertNotNull(inspectDownloadAudio(context, Uri.parse(uri)))
                } else {
                    assertTrue("完成记录未落盘时下载不能返回成功", result.isFailure)
                    assertEquals(DownloadCenter.Status.Failed, DownloadCenter.records.value.first { it.id == song.uid }.status)
                    assertEquals("未提交的新文件必须回滚", emptyList<String>(), listFiles())
                    assertEquals(null, DownloadCenter.saved(song.uid))
                }
                assertTrue(LocalMediaStore.songs.value.isEmpty())
                assertTemporaryFilesClean()
                if (clearCompletedRecords) return@use
                assertTrue(blocker.deleteRecursively())
                MeloraSettings.downloadSkipSameName.value = true
                val _ = withTimeout(20_000) { download(song) }.getOrThrow()
                assertEquals(DownloadCenter.Status.Done, DownloadCenter.records.value.first { it.id == song.uid }.status)
                assertEquals("失败重试不得留下重复文件", 1, listFiles().size)
            } finally {
                context.onFilesDirRead = null
                blocker.deleteRecursively()
                resumeBody.countDown()
                withTimeout(8_000) { task.join() }
            }
        }
    }

    @Test fun unprobeableFalseFlacSwitchesToVerifiedLossless() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/claimed" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
            "/lossless" to HttpResponse(200, asset("audio/fixture-16.flac")),
        )).use { server ->
            installSources(server, Source("primary", "/claimed"), Source("backup", "/lossless"))
            MeloraSettings.downloadQuality.value = "flac"
            val track = song("transfer-false-flac")
            val _ = withTimeout(25_000) { download(track) }.getOrThrow()
            assertEquals(1, server.count("/claimed"))
            assertEquals(1, server.count("/lossless"))
            assertSavedQuality(track, "flac")
        }
    }

    @Test fun qualityFallbackKeepsBestWholeFileWithinSharedTransferBudget() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/low" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
            "/better" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
            "/denied" to HttpResponse(403, byteArrayOf()),
            "/unused" to HttpResponse(200, asset("audio/fixture-24.flac")),
        )).use { server ->
            installSources(server, Source("first", "/low"), Source("second", "/better"),
                Source("third", "/denied"), Source("fourth", "/unused"))
            MeloraSettings.downloadQuality.value = "flac24bit"
            val track = song("transfer-best-fallback")
            val result = withTimeout(25_000) { download(track) }.getOrThrow()
            assertEquals(listOf(1, 1, 1, 0), listOf("/low", "/better", "/denied", "/unused").map(server::count))
            assertTrue(result, result.contains("已使用 320k"))
            assertSavedQuality(track, "320k")
        }
    }

    @Test fun exhaustedSourcesNeverReplaceBetterAudioWithTheLastDownload() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/better" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
            "/low" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
        )).use { server ->
            installSources(server, Source("primary", "/better"), Source("backup", "/low"))
            MeloraSettings.downloadQuality.value = "flac"
            val track = song("transfer-worse-backup")
            val _ = withTimeout(25_000) { download(track) }.getOrThrow()
            assertEquals(1, server.count("/better"))
            assertEquals(1, server.count("/low"))
            assertSavedQuality(track, "320k")
        }
    }

    @Test fun emptyBackupKeepsTheBestWholeDownload() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/candidate" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
            "/empty" to HttpResponse(200, byteArrayOf(), supportsProbe = false),
        )).use { server ->
            installSources(server, Source("primary", "/candidate"), Source("backup", "/empty"))
            MeloraSettings.downloadQuality.value = "flac"
            val track = song("transfer-empty-backup")
            val _ = withTimeout(25_000) { download(track) }.getOrThrow()

            assertEquals(1, server.count("/candidate"))
            assertEquals(1, server.count("/empty"))
            assertSavedQuality(track, "320k")
        }
    }

    @Test fun disabledAutoSwitchKeepsMeasuredQualityOfMislabelledAudio() = runBlocking<Unit> {
        LoopbackAudioServer(mapOf(
            "/claimed" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
            "/unused" to HttpResponse(200, asset("audio/fixture-16.flac")),
        )).use { server ->
            installSources(server, Source("primary", "/claimed"), Source("backup", "/unused"))
            MeloraSettings.downloadAutoSwitchSource.value = false
            MeloraSettings.downloadQuality.value = "flac"
            val track = song("transfer-single-fallback")
            val _ = withTimeout(15_000) { download(track) }.getOrThrow()
            assertEquals(0, server.count("/unused"))
            assertSavedQuality(track, "128k")
        }
    }

    private fun assertSavedQuality(track: OnlineSong, quality: String, fileCount: Int = 1) {
        val record = requireNotNull(DownloadCenter.saved(track.uid))
        assertEquals(quality, record.audioSpec?.verifiedQuality)
        assertEquals(quality, inspectDownloadAudio(context, Uri.parse(requireNotNull(record.savedUri)))?.spec?.verifiedQuality)
        assertEquals(fileCount, listFiles().size)
        assertTemporaryFilesClean()
    }

    @Test fun interruptedReadExcludesFirstResourceAndUsesOnlyTheNewTransfer() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val firstBytes = asset("audio/fixture-128.mp3")
        val fallbackBytes = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/interrupted" to HttpResponse(200, firstBytes, bytesToSend = 512, supportsProbe = false),
            "/fallback" to HttpResponse(200, fallbackBytes),
        )).use { server ->
            installSources(server, Source("primary", "/interrupted"), Source("backup", "/fallback"))
            val song = song("transfer-read-interrupted")

            val result = withTimeout(25_000) { download(song) }

            assertTrue(result.exceptionOrNull()?.message.orEmpty(), result.isSuccess)
            assertEquals(1, server.count("/interrupted"))
            assertEquals(1, server.count("/fallback"))
            val record = requireNotNull(DownloadCenter.saved(song.uid))
            val savedAudio = requireNotNull(inspectDownloadAudio(context, Uri.parse(requireNotNull(record.savedUri))))
            assertTrue("must contain the fallback's measured quality", SourceResolver.qualityRank(savedAudio.spec.verifiedQuality.orEmpty()) >=
                SourceResolver.qualityRank("320k"))
            assertTemporaryFilesClean()
        }
    }

    @Test fun forbiddenHttpOpenCanSwitchToAnotherResource() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val payload = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/forbidden" to HttpResponse(403, byteArrayOf()),
            "/available" to HttpResponse(200, payload),
        )).use { server ->
            installSources(server, Source("primary", "/forbidden"), Source("backup", "/available"))
            val song = song("transfer-open-403")

            val result = withTimeout(25_000) { download(song) }

            assertTrue(result.exceptionOrNull()?.message.orEmpty(), result.isSuccess)
            assertEquals(1, server.count("/forbidden"))
            assertEquals(1, server.count("/available"))
            assertNotNull(DownloadCenter.saved(song.uid)?.savedUri)
        }
    }

    @Test fun expiredSignatureCanRefreshOnceWithoutChangingTheResource() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/1" to HttpResponse(403, byteArrayOf()),
            "/2" to HttpResponse(200, asset("audio/fixture-128.mp3")),
        )).use { server ->
            val source = scriptStore.import("rotating", """
                lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['128k']}}});
                let attempt = 0;
                lx.on('request', () => ({
                    url: 'http://127.0.0.1:${server.port}/' + (++attempt),
                    type: '128k', resourceId: 'stable'
                }));
            """.trimIndent())
            scriptStore.setEnabled(source.id, true)
            LxScriptPool.reload(context)
            MeloraSettings.downloadQuality.value = "128k"
            val _ = withTimeout(25_000) { download(song("rotating-url")) }.getOrThrow()
            assertEquals(1, server.count("/1"))
            assertEquals(1, server.count("/2"))
            assertEquals(1, listFiles().size)
            assertTemporaryFilesClean()
        }
    }

    @Test fun repeatedHttpErrorAcrossThreeTiersLeavesRoomForWorkingAudio() =
        assertRepeatedUrlLeavesRoomForWorkingAudio(HttpResponse(403, byteArrayOf()))

    @Test fun repeatedInvalidBodyAcrossThreeTiersLeavesRoomForWorkingAudio() =
        assertRepeatedUrlLeavesRoomForWorkingAudio(HttpResponse(200, ByteArray(8192) { 0x1c }, supportsProbe = false))

    private fun assertRepeatedUrlLeavesRoomForWorkingAudio(failed: HttpResponse) = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val broken = "/audio?variant=invalid"
        val working = "/audio?variant=valid"
        LoopbackAudioServer(mapOf(
            broken to failed,
            working to HttpResponse(200, asset("audio/fixture-128.mp3")),
        )).use { server ->
            val source = scriptStore.import("same link", """
                lx.send('inited', {sources: {kw: {
                    actions: ['musicUrl'], qualitys: ['flac24bit','flac','320k','128k']
                }}});
                lx.on('request', ({info}) => ({
                    url: 'http://127.0.0.1:${server.port}' + (info.type === '128k' ? '$working' : '$broken'),
                    type: info.type, resourceId: 'audio'
                }));
            """.trimIndent())
            scriptStore.setEnabled(source.id, true)
            LxScriptPool.reload(context)
            MeloraSettings.downloadQuality.value = "flac24bit"
            val song = song("same-link")
            val result = withTimeout(25_000) { download(song) }.getOrThrow()
            assertTrue(result, result.contains("128k"))
            assertEquals(1, server.count(broken))
            assertEquals(1, server.count(working))
            assertTemporaryFilesClean()
        }
    }

    @Test fun exhaustedSourcesCanExportVerifiedCacheOnlyWhenAutoSwitchIsEnabled() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/cached" to HttpResponse(200, asset("audio/fixture-16.flac")),
            "/unverified" to HttpResponse(200, ByteArray(8192) { 0x1c }),
            "/offline" to HttpResponse(403, byteArrayOf()),
        )).use { server ->
            val track = song("cache-backup")
            MeloraSettings.downloadQuality.value = "flac"
            installSources(server, Source("first", "/cached"))
            val _ = download(track).getOrThrow()
            val _ = Downloader.deleteSaved(context, requireNotNull(DownloadCenter.saved(track.uid))).getOrThrow()
            assertTrue(listFiles().isEmpty())
            // 同曲另一份缓存虽然标称 Hi-Res 且字节齐全，实际上并不是可用音频。
            scriptStore.list().forEach { scriptStore.remove(it.id) }
            installSources(server, Source("claimed-hr", "/unverified"))
            AudioCacheStore.openForDownload(context, track, "flac24bit", allowSwitch = false).stream.use {
                assertEquals(8192, it.readBytes().size)
            }
            scriptStore.list().forEach { scriptStore.remove(it.id) }
            installSources(server, Source("unavailable", "/offline"))
            SourceResolver.clearCache()
            MeloraSettings.downloadQuality.value = "flac24bit"
            MeloraSettings.downloadAutoSwitchSource.value = false
            assertTrue(download(track).isFailure)
            assertTrue(listFiles().isEmpty())
            MeloraSettings.downloadAutoSwitchSource.value = true
            val result = withTimeout(25_000) { download(track) }.getOrThrow()
            assertTrue(result, result.startsWith("已从缓存导出") && result.contains("已使用 flac"))
            assertEquals("flac", DownloadCenter.saved(track.uid)?.audioSpec?.verifiedQuality)
            assertEquals(16, DownloadCenter.saved(track.uid)?.audioSpec?.bitDepth)
            assertEquals(1, server.count("/cached"))
            assertEquals(1, server.count("/unverified"))
            assertEquals(1, server.count("/offline"))
            assertEquals(1, listFiles().size)
            assertTemporaryFilesClean()
        }
    }

    @Test fun exhaustedSourcesKeepTheLastTransferReasonEvenWithoutACache() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf("/expired" to HttpResponse(403, byteArrayOf()))).use { server ->
            installSources(server, Source("expired", "/expired"))
            val track = song("no-cached-version")
            assertTrue(withTimeout(25_000) { download(track) }.isFailure)
            assertEquals("HTTP 403", DownloadCenter.records.value.first { it.id == track.uid }.detail)
            assertEquals(1, server.count("/expired"))
            assertTrue(listFiles().isEmpty())
            assertTemporaryFilesClean()
        }
    }

    @Test fun successfulFirstResourceMakesExactlyOneHttpRequest() = runBlocking<Unit> {
        val payload = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/success" to HttpResponse(200, payload),
            "/unused" to HttpResponse(200, payload),
        )).use { server ->
            installSources(server, Source("primary", "/success"), Source("backup", "/unused"))
            val song = song("transfer-first-path-success")

            val result = withTimeout(25_000) { download(song) }

            assertTrue(result.exceptionOrNull()?.message.orEmpty(), result.isSuccess)
            assertEquals("normal success must not probe another URL", 1, server.count("/success"))
            assertEquals(0, server.count("/unused"))
        }
    }

    @Test fun cancellingDuringReadDoesNotResolveAnotherResource() = cancelBlockedTransfer(false)

    @Test fun cancellingDuringQualityRetryDiscardsBothFiles() = cancelBlockedTransfer(true)

    private fun cancelBlockedTransfer(withCandidate: Boolean) = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val payload = asset("audio/fixture-320.mp3")
        val headersSent = CountDownLatch(1)
        val resumeBody = CountDownLatch(1)
        LoopbackAudioServer(mapOf(
            "/claimed" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
            "/blocked" to HttpResponse(200, payload, headersSent = headersSent, waitBeforeBody = resumeBody),
            "/unused" to HttpResponse(200, payload),
        )).use { server ->
            val sources = buildList {
                if (withCandidate) add(Source("claimed", "/claimed"))
                add(Source("primary", "/blocked"))
                add(Source("backup", "/unused"))
            }
            installSources(server, *sources.toTypedArray())
            val song = song("transfer-cancel")
            val task = Downloader.enqueue(context, song)
            try {
                assertTrue("download did not open the loopback response", headersSent.await(8, TimeUnit.SECONDS))
                Downloader.pause(context, song.uid)
                // 服务端仍然阻塞：不能先放行响应再把任务退出当作取消成功。
                withTimeout(2_000) { task.join() }
                assertTrue("pause must cancel the in-flight download", task.isCancelled)
            } finally {
                resumeBody.countDown()
                withTimeout(8_000) { task.join() }
            }
            assertEquals(1, server.count("/blocked"))
            assertEquals(if (withCandidate) 1 else 0, server.count("/claimed"))
            assertTrue(listFiles().isEmpty())
            assertEquals("cancellation must not switch resources", 0, server.count("/unused"))
            assertTemporaryFilesClean()
        }
    }

    @Test fun cancellingPrefetchReleasesBlockedHttpWithoutWaitingForTheBody() = runBlocking<Unit> {
        assertTrue("fixture needs unmetered emulator Wi-Fi", NetworkState.isUnmetered(context))
        val headersSent = CountDownLatch(1)
        val resumeBody = CountDownLatch(1)
        LoopbackAudioServer(mapOf(
            "/blocked" to HttpResponse(200, asset("audio/fixture-320.mp3"), headersSent = headersSent, waitBeforeBody = resumeBody),
        )).use { server ->
            installSources(server, Source("primary", "/blocked"))
            val song = song("prefetch-cancel")
            val resolved = SourceResolver.resolve(context, song, "320k")
            AudioCacheStore.prefetchCurrent(context, AudioCacheStore.registerResolved(context, song.uid, "320k", resolved))
            val job = AudioCacheStore.javaClass.getDeclaredField("prefetchJob").apply { isAccessible = true }
                .get(AudioCacheStore) as kotlinx.coroutines.Job
            try {
                assertTrue("prefetch did not open response", headersSent.await(8, TimeUnit.SECONDS))
                AudioCacheStore.cancelPrefetch()
                withTimeout(2_000) { job.join() }
                assertEquals(1, server.count("/blocked"))
            } finally {
                AudioCacheStore.cancelPrefetch()
                resumeBody.countDown()
                withTimeout(8_000) { job.join() }
            }
        }
    }

    @Test fun safWriteFailureDoesNotRetryAnotherResource() = runBlocking<Unit> {
        val payload = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/download" to HttpResponse(200, payload),
            "/unused" to HttpResponse(200, payload),
        )).use { server ->
            installSources(server, Source("primary", "/download"), Source("backup", "/unused"))
            val song = song("transfer-saf-write-failure")
            context.contentResolver.call(tree, "failNextWrite", null, null)

            val result = withTimeout(25_000) { download(song) }

            assertTrue("fixture SAF write failure must fail the task", result.isFailure)
            assertEquals(1, server.count("/download"))
            assertEquals("destination write failure is not a network retry", 0, server.count("/unused"))
            assertTrue(listFiles().isEmpty())
            assertTemporaryFilesClean()
        }
    }

    @Test fun disabledAutoSwitchMakesOnlyTheInitialRequest() = runBlocking<Unit> {
        val payload = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/forbidden" to HttpResponse(403, byteArrayOf()),
            "/unused" to HttpResponse(200, payload),
        )).use { server ->
            installSources(server, Source("primary", "/forbidden"), Source("backup", "/unused"))
            MeloraSettings.downloadAutoSwitchSource.value = false
            val song = song("transfer-switch-disabled")

            val result = withTimeout(15_000) { download(song) }

            assertTrue(result.isFailure)
            assertEquals(1, server.count("/forbidden"))
            assertEquals(0, server.count("/unused"))
        }
    }

    @Test fun retryAfterPreviewFetchesRepairedAudioWithoutClearingCaches() = runBlocking<Unit> {
        val responses = ConcurrentHashMap<String, HttpResponse>()
        responses["/same"] = HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false)
        LoopbackAudioServer(responses).use { server ->
            installSources(server, Source("only", "/same"))
            MeloraSettings.downloadQuality.value = "128k"
            MeloraSettings.updateDownloadAutoSwitchSource(false)
            val track = song("repaired-preview", "00:12")
            assertTrue(download(track).isFailure)
            assertTrue(listFiles().isEmpty())
            responses["/same"] = HttpResponse(200, asset("audio/scheduling-12s.mp3"))

            val record = DownloadCenter.records.value.first { it.id == track.uid }
            assertTrue(record.detail, record.detail.startsWith("duration 12 "))
            assertEquals(context.getString(R.string.download_error_preview),
                downloadFailureMessage(context, record.detail))
            val _ = withTimeout(15_000) { Downloader.retry(context, record).await() }.getOrThrow()
            assertEquals(2, server.count("/same"))
            val saved = requireNotNull(DownloadCenter.saved(track.uid)?.savedUri)
            assertTrue(requireNotNull(inspectDownloadAudio(context, Uri.parse(saved))).durationMs >= 11_000L)
            assertTemporaryFilesClean()
        }
    }

    @Test fun protectedPreviewIsBypassedWithoutEvictingThePlayingTrack() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val responses = ConcurrentHashMap<String, HttpResponse>()
        val short = asset("audio/fixture-128.mp3")
        responses["/playing"] = HttpResponse(200, short, supportsProbe = false)
        LoopbackAudioServer(responses).use { server ->
            installSources(server, Source("only", "/playing"))
            MeloraSettings.downloadQuality.value = "128k"
            MeloraSettings.updateDownloadAutoSwitchSource(false)
            val track = song("protected-preview", "00:12")
            val cached = AudioCacheStore.openForDownload(context, track, "128k", false)
            cached.stream.use { assertEquals(short.size, it.readBytes().size) }
            val store = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }
                .get(AudioCacheStore) as SimpleCache
            AudioCacheStore.protectPlayingResource(cached.resourceKey)
            try {
                val full = asset("audio/scheduling-12s.mp3")
                responses["/playing"] = HttpResponse(200, full)
                val _ = withTimeout(15_000) { download(track) }.getOrThrow()
                assertEquals(2, server.count("/playing"))
                assertTrue(store.isCached(cached.resourceKey, 0L, short.size.toLong()))
                assertNull(AudioCacheStore.cachedPlaybackResource(context, track, "128k"))
                // 旧播放尚未释放时，新一次播放解析到同一资源也不能再读到试听分片。
                val id = requireNotNull(audioResourceId(cached.resourceKey))
                val resolved = SourceResolver.Resolved(requireNotNull(cached.requestUrl), "128k", track, false, id)
                val next = AudioCacheStore.registerResolved(context, track.uid, "128k", resolved)
                val spec = AudioCacheStore.applyToDataSpec(next, DataSpec(Uri.parse(resolved.url)),
                    TrackRegistry.Resolution("128k", id, cacheResource = next))
                val player = AudioCacheStore.playbackDataSourceFactory(context).createDataSource()
                assertTrue(DataSourceInputStream(player, spec).use { full.contentEquals(it.readBytes()) })
                assertEquals(3, server.count("/playing"))
                assertEquals(short.size.toLong(), store.getCachedSpans(cached.resourceKey).sumOf { it.length })
                val saved = requireNotNull(DownloadCenter.saved(track.uid)?.savedUri)
                assertTrue(requireNotNull(inspectDownloadAudio(context, Uri.parse(saved))).durationMs >= 11_000L)
                assertEquals(1, listFiles().size)
                assertTemporaryFilesClean()
            } finally {
                AudioCacheStore.protectPlayingResource(null)
            }

            SourceResolver.clearCache()
            assertNull(AudioCacheStore.openDownloadFallback(context, track, "128k", emptySet())
                .also { it?.stream?.close() })
            withTimeout(5_000) {
                while (store.getCachedSpans(cached.resourceKey).isNotEmpty()) delay(25)
            }
        }
    }

    @Test fun invalidPreferredCacheDoesNotHideAnotherCompleteCopy() = checkAlternateCache(hasSource = true)

    @Test fun invalidPreferredCacheCanRecoverWithoutAnEnabledSource() = checkAlternateCache(hasSource = false)

    private fun checkAlternateCache(hasSource: Boolean) = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val full = asset("audio/scheduling-12s.mp3")
        val preview = asset("audio/fixture-128.mp3")
        LoopbackAudioServer(mapOf(
            "/full" to HttpResponse(200, full, supportsProbe = false),
            "/preview" to HttpResponse(200, preview, supportsProbe = false),
            "/unavailable" to HttpResponse(403, byteArrayOf()),
        )).use { server ->
            val track = song("transfer-other-complete-cache", "00:12")
            MeloraSettings.downloadQuality.value = "128k"
            installSources(server, Source("full", "/full"))
            val fullCache = AudioCacheStore.openForDownload(context, track, "128k", allowSwitch = false)
            fullCache.stream.use { assertTrue(full.contentEquals(it.readBytes())) }
            replaceSources(server, Source("preview", "/preview"))
            val previewCache = AudioCacheStore.openForDownload(context, track, "128k", allowSwitch = false,
                excludedResources = setOf(requireNotNull(audioResourceId(fullCache.resourceKey))))
            previewCache.stream.use { assertTrue(preview.contentEquals(it.readBytes())) }
            if (hasSource) {
                replaceSources(server, Source("unavailable", "/unavailable"))
            } else {
                scriptStore.list().forEach { scriptStore.remove(it.id) }
                SourceResolver.clearCache()
                LxScriptPool.reload(context)
                assertTrue(!LxScriptPool.hasEnabledScripts(context))
            }
            assertEquals(previewCache.resourceKey, AudioCacheStore.cachedPlaybackResource(context, track, "128k")?.key)

            val _ = withTimeout(25_000) { download(track) }.getOrThrow()

            assertEquals(listOf(1, 1, 0), listOf("/full", "/preview", "/unavailable").map(server::count))
            assertEquals(fullCache.resourceKey, AudioCacheStore.cachedPlaybackResource(context, track, "128k")?.key)
            val saved = requireNotNull(DownloadCenter.saved(track.uid)?.savedUri)
            assertTrue(requireNotNull(inspectDownloadAudio(context, Uri.parse(saved))).durationMs >= 11_000L)
            assertSavedQuality(track, "128k")
        }
    }

    @Test fun retryWithAutoSwitchDownloadsTheFullTrackInsteadOfThePreview() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/preview" to HttpResponse(200, asset("audio/fixture-128.mp3"), supportsProbe = false),
            "/full" to HttpResponse(200, asset("audio/scheduling-12s.mp3")),
        )).use { server ->
            installSources(server, Source("primary", "/preview"), Source("backup", "/full"))
            MeloraSettings.downloadQuality.value = "128k"
            MeloraSettings.updateDownloadAutoSwitchSource(false)
            val song = song("transfer-audio-preview", interval = "00:12")

            val failed = withTimeout(15_000) { download(song) }

            assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("试听片段"))
            assertEquals(1, server.count("/preview"))
            assertEquals(0, server.count("/full"))
            assertTrue(listFiles().isEmpty())
            assertTemporaryFilesClean()

            val record = requireNotNull(DownloadCenter.records.value.firstOrNull { it.id == song.uid })
            // 保留所有缓存，重试必须能重新读取同一资源，再切到完整备源。
            server.resetGate("/preview")
            MeloraSettings.updateDownloadAutoSwitchSource(true)

            val stages = java.util.concurrent.CopyOnWriteArrayList<DownloadCenter.Record>()
            val observer = launch(Dispatchers.Unconfined) {
                DownloadCenter.records.collect { rows -> rows.firstOrNull { it.id == record.id }?.let(stages::add) }
            }
            try {
                val _ = withTimeout(25_000) { Downloader.retry(context, record).await() }.getOrThrow()
            } finally { observer.cancel() }
            assertTrue(stages.none { it.status == DownloadCenter.Status.Downloading && it.percent == 100 })
            for (label in listOf(R.string.download_stage_verify, R.string.download_stage_switch, R.string.download_stage_save)) {
                assertTrue(stages.any { it.detail == context.getString(label) })
            }
            assertEquals(100, stages.last().percent)
            assertEquals(2, server.count("/preview"))
            assertEquals(1, server.count("/full"))
            assertEquals(1, listFiles().size)
            val saved = requireNotNull(DownloadCenter.saved(song.uid)?.savedUri)
            val audio = requireNotNull(inspectDownloadAudio(context, Uri.parse(saved)))
            assertTrue("full track expected, got ${audio.durationMs} ms", audio.durationMs >= 11_000L)
            assertTemporaryFilesClean()
        }
    }

    @Test fun failedResourcesAreDistinctAndCappedAtThree() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val payload = asset("audio/fixture-320.mp3")
        LoopbackAudioServer(mapOf(
            "/one" to HttpResponse(403, byteArrayOf()),
            "/two" to HttpResponse(403, byteArrayOf()),
            "/three" to HttpResponse(403, byteArrayOf()),
            "/four" to HttpResponse(200, payload),
        )).use { server ->
            installSources(server,
                Source("primary", "/one"), Source("backup-two", "/two"),
                Source("backup-three", "/three"),
                Source("backup-four", "/four"),
            )
            val song = song("transfer-resource-cap")

            val result = withTimeout(25_000) { download(song) }

            assertTrue(result.isFailure)
            assertEquals(1, server.count("/one"))
            assertEquals(1, server.count("/two"))
            assertEquals(1, server.count("/three"))
            assertEquals("the fourth resource is outside the cap", 0, server.count("/four"))
            assertTemporaryFilesClean()
        }
    }

    @Test fun upgradePreviewThenSameQualityRestoresTheCompletedRecord() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        // 用同一脚本的两个档位确定顺序。真实下载先收到 320k 试听，再回退到 128k 正版。
        LoopbackAudioServer(mapOf(
            "/128k" to HttpResponse(200, asset("audio/scheduling-12s.mp3")),
            "/320k" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
        )).use { server ->
            val source = scriptStore.import("upgrade rollback fixture", """
                lx.send('inited', {sources: {kw: {
                    actions: ['musicUrl'], qualitys: ['320k', '128k']
                }}});
                lx.on('request', ({info}) => ({
                    url: 'http://127.0.0.1:${server.port}/' + info.type, type: info.type
                }));
            """.trimIndent())
            scriptStore.setEnabled(source.id, true)
            LxScriptPool.reload(context)
            val song = song("transfer-upgrade-rollback", interval = "00:12")
            MeloraSettings.downloadQuality.value = "128k"
            val _ = download(song).getOrThrow()
            val before = requireNotNull(DownloadCenter.saved(song.uid))
            val uri = Uri.parse(requireNotNull(before.savedUri))
            val local = requireNotNull(LocalMediaStore.findByUri(uri.toString()))
            fun bytes() = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
            val original = bytes()
            assertEquals(DownloadCenter.Status.Done, before.status)
            assertEquals("128k", before.audioSpec?.verifiedQuality)
            // 让降档的 128k 也走真实 HTTP，避免上一次完整缓存掩盖本次换源。
            AudioCacheStore.clearAll(context)
            SourceResolver.clearCache()
            MeloraSettings.downloadQuality.value = "320k"
            val started = AtomicInteger()
            val observer = launch(Dispatchers.Unconfined) {
                DownloadCenter.records.collect { records ->
                    if (records.any { it.id == song.uid && it.status == DownloadCenter.Status.Downloading }) {
                        started.incrementAndGet()
                    }
                }
            }
            try {
                val message = withTimeout(30_000) { Downloader.upgrade(context, song, local).await() }.getOrThrow()
                assertTrue(message, message.contains("暂无更优"))
                assertTrue("必须先真实进入升级传输", started.get() > 0)
                assertEquals(1, server.count("/320k"))
                assertEquals(2, server.count("/128k"))
                assertEquals(1, listFiles().size)
                assertTrue("原音频内容被改动", original.contentEquals(bytes()))
                assertTemporaryFilesClean()
                val after = requireNotNull(DownloadCenter.saved(song.uid))
                assertEquals("没有更优版本时必须退出下载中并恢复旧成品", before.status, after.status)
                assertTrue("不应改变旧成品状态或规格", after.sameDownloadStateAs(before))
            } finally {
                observer.cancel()
            }
        }
    }

    @Test fun upgradeRetryDoesNotResetThePreviouslyCompletedRecordDuringProbe() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/old" to HttpResponse(200, asset("audio/fixture-128.mp3")),
            "/forbidden" to HttpResponse(403, byteArrayOf()),
            "/upgrade" to HttpResponse(200, asset("audio/fixture-24.flac")),
        )).use { server ->
            val song = song("transfer-upgrade-history")
            installSources(server, Source("initial", "/old"))
            val _ = download(song).getOrThrow()
            val old = requireNotNull(DownloadCenter.saved(song.uid))
            val local = requireNotNull(LocalMediaStore.findByUri(requireNotNull(old.savedUri)))
            scriptStore.list().forEach { scriptStore.remove(it.id) }
            installSources(server, Source("primary", "/forbidden"), Source("backup", "/upgrade"))
            SourceResolver.clearCache()
            MeloraSettings.downloadQuality.value = "flac24bit"
            val snapshots = mutableListOf<DownloadCenter.Record>()
            val observer = launch(Dispatchers.Unconfined) {
                DownloadCenter.records.collect { list -> list.firstOrNull { it.id == song.uid }?.let(snapshots::add) }
            }
            try {
                val _ = withTimeout(25_000) { Downloader.upgrade(context, song, local).await() }.getOrThrow()
                assertTrue(snapshots.filter { it.status == DownloadCenter.Status.Done && it.savedUri == old.savedUri }
                    .all { it.percent == old.percent && it.detail == old.detail })
                assertEquals(24, DownloadCenter.saved(song.uid)?.audioSpec?.bitDepth)
                assertEquals(1, server.count("/forbidden"))
                assertEquals(1, server.count("/upgrade"))
            } finally { observer.cancel() }
        }
    }

    @Test fun invalidUpgradeProbeKeepsTheBestWholeDownload() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        LoopbackAudioServer(mapOf(
            "/old" to HttpResponse(200, asset("audio/fixture-128.mp3")),
            "/better" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
            "/invalid" to HttpResponse(200, ByteArray(32_768) { 1 }, supportsProbe = false),
        )).use { server ->
            val track = song("upgrade-invalid-backup")
            val local = downloadUpgradeBaseline(server, track)
            replaceSources(server, Source("primary", "/better"), Source("backup", "/invalid"))
            val _ = withTimeout(25_000) { Downloader.upgrade(context, track, local).await() }.getOrThrow()

            assertEquals(1, server.count("/better"))
            assertEquals(1, server.count("/invalid"))
            assertEquals("128k", inspectDownloadAudio(context, Uri.parse(local.uri))?.spec?.verifiedQuality)
            assertSavedQuality(track, "320k", fileCount = 2)
        }
    }

    @Test fun upgradeProbeAndTransferShareTheThreeResourceLimit() = runBlocking<Unit> {
        requireValidatedNetworkForRetry()
        val low = asset("audio/fixture-128.mp3")
        LoopbackAudioServer(mapOf(
            "/old" to HttpResponse(200, low),
            "/first" to HttpResponse(200, low, supportsProbe = false),
            "/second" to HttpResponse(200, low, supportsProbe = false),
            "/third" to HttpResponse(200, asset("audio/fixture-320.mp3"), supportsProbe = false),
            "/fourth" to HttpResponse(200, asset("audio/fixture-24.flac"), supportsProbe = false),
        )).use { server ->
            val track = song("upgrade-resource-cap")
            val local = downloadUpgradeBaseline(server, track)
            replaceSources(server, Source("one", "/first"), Source("two", "/second"),
                Source("three", "/third"), Source("four", "/fourth"))
            val _ = withTimeout(25_000) { Downloader.upgrade(context, track, local).await() }.getOrThrow()

            assertEquals(listOf(1, 1, 1, 0), listOf("/first", "/second", "/third", "/fourth").map(server::count))
            assertSavedQuality(track, "320k", fileCount = 2)
        }
    }

    private suspend fun downloadUpgradeBaseline(server: LoopbackAudioServer, track: OnlineSong): LocalSong {
        installSources(server, Source("initial", "/old"))
        MeloraSettings.downloadQuality.value = "128k"
        val _ = download(track).getOrThrow()
        val uri = requireNotNull(DownloadCenter.saved(track.uid)?.savedUri)
        val local = requireNotNull(LocalMediaStore.findByUri(uri))
        AudioCacheStore.clearAll(context)
        MeloraSettings.downloadQuality.value = "flac24bit"
        return local
    }

    private suspend fun replaceSources(server: LoopbackAudioServer, vararg sources: Source) {
        scriptStore.list().forEach { scriptStore.remove(it.id) }
        SourceResolver.clearCache()
        installSources(server, *sources)
    }

    private suspend fun installSources(server: LoopbackAudioServer, vararg sources: Source) {
        val imported = sources.mapIndexed { index, source ->
            // DOWNLOAD 会竞速全部脚本；备源只有在前一资源真的开始 HTTP 下载后才能返回 URL。
            val gate = sources.getOrNull(index - 1)?.let { server.gateAfterRequest(it.path) }
            scriptStore.import(source.name, script(source, server.port, gate))
        }
        scriptStore.setEnabled(imported.first().id, true)
        LxScriptPool.reload(context)
    }

    private suspend fun installMasterSource(server: LoopbackAudioServer) {
        val source = scriptStore.import("master fixture", """
            lx.send('inited', {sources: {kw: {
                actions: ['musicUrl'], qualitys: ['flac24bit', 'master']
            }}});
            lx.on('request', ({info}) => ({
                url: 'http://127.0.0.1:${server.port}/' + info.type, type: info.type
            }));
        """.trimIndent())
        scriptStore.setEnabled(source.id, true)
        LxScriptPool.reload(context)
    }

    private fun script(source: Source, port: Int, gate: String?): String {
        val ready = if (gate == null) "Promise.resolve()" else
            "lx.request('http://127.0.0.1:$port$gate', {timeout: 5000, responseType: 'text'})"
        return """
        // @name ${source.name}
        // @version 1
        const initialize = () => lx.send('inited', {sources: {kw: {
            name: 'download fixture', actions: ['musicUrl'], qualitys: ['flac24bit', 'flac', '320k', '128k']
        }}});
        initialize();
        lx.on('request', ({info}) => $ready.then(() => ({
            url: 'http://127.0.0.1:$port${source.path}',
            type: info.type, resourceId: '${source.name}-resource'
        })));
        """.trimIndent()
    }

    private fun song(uid: String, interval: String = "00:01"): OnlineSong {
        return OnlineSong(JSONObject().put("source", "kw").put("songmid", uid)
            .put("name", "Fixture").put("singer", "Test Artist").put("albumName", "Fixture Album").put("interval", interval))
            .also { songs += it.uid }
    }

    private fun asset(path: String): ByteArray = instrumentation.context.assets.open(path).use { it.readBytes() }

    private suspend fun download(song: OnlineSong): Result<String> {
        return Downloader.enqueue(context, song).await()
    }

    private fun requireValidatedNetworkForRetry() = assumeTrue("retry policy requires a validated active network", NetworkState.isConnected(context))

    private fun listFiles(): List<String> = context.contentResolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, "root"),
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun assertTemporaryFilesClean() {
        assertTrue(File(context.cacheDir, Downloader.TEMP_DIRECTORY).listFiles().orEmpty().isEmpty())
    }

    private data class Source(val name: String, val path: String)

    private data class HttpResponse(
        val status: Int,
        val body: ByteArray,
        val bytesToSend: Int = body.size,
        val headersSent: CountDownLatch? = null,
        val waitBeforeBody: CountDownLatch? = null,
        val supportsProbe: Boolean = true,
    )

    private class LoopbackAudioServer(private val responses: Map<String, HttpResponse>) : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val running = AtomicInteger(1)
        private val counts = ConcurrentHashMap<String, AtomicInteger>()
        private val requestsStarted = ConcurrentHashMap<String, CountDownLatch>()
        private val gates = ConcurrentHashMap<String, String>()
        private val clients = ConcurrentHashMap.newKeySet<Socket>()
        val port: Int get() = server.localPort
        private val acceptThread = Thread({
            while (running.get() == 1) {
                try {
                    val socket = server.accept()
                    clients.add(socket)
                    executor.execute {
                        try { serve(socket) }
                        catch (_: java.io.IOException) { /* 客户端取消会关闭连接，服务端不能因此终止测试进程。 */ }
                        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                        finally { clients.remove(socket) }
                    }
                } catch (_: Exception) { if (running.get() != 1) break }
            }
        }, "melora-download-loopback").apply { isDaemon = true; start() }

        fun count(path: String): Int = counts[path]?.get() ?: 0

        fun gateAfterRequest(path: String): String {
            val gate = "/__resolve_gate/${gates.size}"
            gates[gate] = path
            return gate
        }

        fun resetGate(path: String) {
            requestsStarted.remove(path)
        }

        private fun serve(socket: Socket) {
            socket.use { client ->
                client.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
                val request = reader.readLine()?.split(' ') ?: return
                val target = request.getOrNull(1) ?: return
                val path = if (target in responses) target else target.substringBefore('?')
                var range: String? = null
                while (true) {
                    val header = reader.readLine()?.takeIf { it.isNotEmpty() } ?: break
                    if (header.substringBefore(':').equals("Range", ignoreCase = true)) {
                        range = header.substringAfter(':').trim()
                    }
                }
                val probeLimit = 128 * 1024
                val probing = request.firstOrNull() == "GET" && range == "bytes=0-${probeLimit - 1}"
                val gate = gates[path]
                if (gate != null) {
                    // 超时只关闭连接，绝不能让未发生音频请求的备源胜出；关闭服务器会中断等待。
                    if (!requestsStarted.computeIfAbsent(gate) { CountDownLatch(1) }.await(8, TimeUnit.SECONDS)) return
                } else if (path in responses && !probing) {
                    counts.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
                    requestsStarted.computeIfAbsent(path) { CountDownLatch(1) }.countDown()
                }
                // 候选探测不计入真实传输，不触发主备门控或故障注入。
                val response = if (gate != null) HttpResponse(200, byteArrayOf()) else
                    responses[path] ?: HttpResponse(404, byteArrayOf())
                val status = when {
                    !probing || response.status != 200 -> response.status
                    !response.supportsProbe || response.body.isEmpty() -> 416
                    else -> 206
                }
                val reason = when (status) {
                    200 -> "OK"
                    206 -> "Partial Content"
                    403 -> "Forbidden"
                    416 -> "Range Not Satisfiable"
                    else -> "Not Found"
                }
                val length = when (status) {
                    206 -> minOf(probeLimit, response.body.size)
                    416 -> 0
                    else -> response.body.size
                }
                val contentRange = if (status == 206) "Content-Range: bytes 0-${length - 1}/${response.body.size}\r\n" else ""
                val output = client.getOutputStream()
                output.write(("HTTP/1.1 $status $reason\r\n" +
                    "Content-Type: audio/mpeg\r\nContent-Length: $length\r\n${contentRange}Connection: close\r\n\r\n")
                    .toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                if (!probing) {
                    response.headersSent?.countDown()
                    response.waitBeforeBody?.await(10, TimeUnit.SECONDS)
                }
                val bytesToSend = if (probing) length else response.bytesToSend.coerceAtMost(length)
                if (bytesToSend > 0) {
                    output.write(response.body, 0, bytesToSend)
                    output.flush()
                }
            }
        }

        override fun close() {
            running.set(0)
            server.close()
            acceptThread.join(1_000)
            clients.forEach { it.close() }
            executor.shutdownNow()
            executor.awaitTermination(1, TimeUnit.SECONDS)
        }
    }

    private class TransferFixtureContext(base: Context) : ContextWrapper(base) {
        val root = File(base.cacheDir, "isolated-download-transfer-tests")
        @Volatile var onFilesDirRead: (() -> Unit)? = null
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply {
            mkdirs()
            onFilesDirRead?.invoke()
        }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile?.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?) =
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: android.database.sqlite.SQLiteDatabase.CursorFactory?,
            errorHandler: android.database.DatabaseErrorHandler?,
        ) = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences("isolated-download-transfer-tests.$name", mode)
    }

    private fun resetDownloadCenterStorage() {
        DownloadCenter.javaClass.getDeclaredField("file").apply { isAccessible = true }.set(DownloadCenter, null)
    }
}
