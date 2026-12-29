package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.IsolatedSettingsRule
import com.leyu.melora.releaseAudioCacheFixture
import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.prefetchPlaybackUrl
import com.leyu.melora.playback.AudioCacheResource
import com.leyu.melora.playback.AudioCacheStore
import com.leyu.melora.playback.AudioCacheIndex
import com.leyu.melora.playback.AudioOutputMonitor
import com.leyu.melora.playback.AudioOutputProbe
import com.leyu.melora.playback.CACHE_MIB
import com.leyu.melora.playback.CacheBudget
import com.leyu.melora.playback.MeloraDataSourceFactory
import com.leyu.melora.playback.PcmEffectsAudioProcessor
import com.leyu.melora.playback.PlaybackQualityRequest
import com.leyu.melora.playback.PlaybackRenderersFactory
import com.leyu.melora.playback.PlaybackSlotKey
import com.leyu.melora.playback.TrackRegistry
import com.leyu.melora.playback.UiTrack
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.sdk.LxScriptPool.CandidateVerdict
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith

/** 合成脚本和回环媒体服务，不访问公网或用户的音源、媒体与设置。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackResolutionInstrumentedTest {
    @get:Rule val isolatedSettings: TestRule = IsolatedSettingsRule()

    private val context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private lateinit var media: ResolutionMediaServer
    private val store get() = LxScriptStore(context)
    private val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fixture")
        .put("name", "Fixture").put("singer", "Test Artist").put("_types", JSONObject().put("128k", JSONObject())))

    @Before fun setup() = runBlocking<Unit> {
        // 前一组播放器测试可能仍持有默认目录的进程级缓存。
        releaseAudioCacheFixture()
        media = ResolutionMediaServer()
        context.filesDir.deleteRecursively()
        context.filesDir.mkdirs()
        context.getSharedPreferences("lx-sources", 0).edit().clear().commit()
        context.getSharedPreferences(MeloraSettings.PREFS, 0).edit().clear().commit()
        MeloraSettings.init(context)
        LxScriptPool.reload(context)
        SourceResolver.clearCache()
    }

    @After fun cleanup() = runBlocking<Unit> {
        media.close()
        SourceResolver.clearCache()
        context.filesDir.deleteRecursively()
        context.filesDir.mkdirs()
        LxScriptPool.reload(context)
        context.getSharedPreferences("lx-sources", 0).edit().clear().commit()
        context.getSharedPreferences(MeloraSettings.PREFS, 0).edit().clear().commit()
        releaseAudioCacheFixture()
        context.root.deleteRecursively()
    }

    @Test fun readySourceDoesNotWaitForSlowSiblingInitialization() = runBlocking<Unit> {
        store.import("slow.js", source("slow", initDelay = 2000))
        store.import("fast.js", source("fast"))
        val started = android.os.SystemClock.elapsedRealtime()
        val result = LxScriptPool.race(context, "kw", LxScriptPool.ScriptScope.ALL, 900,
            request = { script, _ -> LxScriptPool.ScriptRequest("320k", script.id, "kw", "musicUrl",
                JSONObject().put("type", "320k"), 900) },
            accept = { CandidateVerdict.Accepted(it) })
        assertNotNull("冷源已经就绪时不应被慢源初始化阻挡", result)
        assertEquals("fast.js", result!!.scriptId)
        assertTrue("快源胜出后不能等待慢源初始化窗口", android.os.SystemClock.elapsedRealtime() - started < 800)
    }

    @Test fun foregroundReceivesReadySourceWhileBackgroundReloadStillInitializesSlowSibling() = runBlocking<Unit> {
        store.import("slow.js", source("slow", initDelay = 2000))
        store.import("fast.js", source("fast", initDelay = 200))
        store.setEnabled("fast.js", true)
        val reload = async { LxScriptPool.reload(context) }
        try {
            delay(50)
            val result = LxScriptPool.race(context, "kw", LxScriptPool.ScriptScope.ENABLED, 900,
                request = { script, _ -> LxScriptPool.ScriptRequest("320k", script.id, "kw", "musicUrl",
                    JSONObject().put("type", "320k"), 900) },
                accept = { CandidateVerdict.Accepted(it) })
            assertEquals("fast.js", result?.scriptId)
        } finally { reload.cancelAndJoin() }
    }

    @Test fun repeatedlyInvalidPrimaryIsSkippedForHealthyBackupOnTheFourthTrack() = runBlocking<Unit> {
        prepareCandidateHealthSources()
        repeat(4) { index ->
            media.requests.clear()
            val songmid = "page-${index + 1}"
            resolveWithHealthyBackup(songmid)
            val expected = if (index < 3) listOf("GET /$songmid-candidate.flac") else emptyList()
            assertEquals(expected + "GET /verified-flac24bit.flac", media.requests.toList())
        }
        media.requests.clear()
        val singleSource = SourceResolver.resolve(context, candidateHealthSong("verified-single-source"),
            "flac24bit", allowSwitch = false)
        assertEquals("${media.url}/verified-single-source-candidate.flac", singleSource.url)
        assertTrue("关闭换源时单源解析仍交给播放器", media.requests.isEmpty())

        for ((songmid, backupRequests) in listOf(
            "verified-recovery" to listOf("GET /page-backup-flac24bit.flac"),
            "verified-primary-again" to emptyList(),
        )) {
            media.requests.clear()
            val result = SourceResolver.resolve(context, candidateHealthSong(songmid), "flac24bit", allowSwitch = true)
            val path = "/$songmid-candidate.flac"
            assertEquals("${media.url}$path", result.url)
            assertEquals(SourceResolver.scriptResourceId("candidate.js", result.url), result.resourceId)
            assertEquals("flac24bit", result.effectiveQuality)
            assertEquals(backupRequests + "GET $path", media.requests.toList())
        }
    }

    @Test fun recoveredPrimaryCanWinWhileThePreferredBackupStalls() = runBlocking<Unit> {
        prepareCandidateHealthSources()
        repeat(3) { resolveWithHealthyBackup("page-${it + 1}") }

        media.requests.clear()
        val result = SourceResolver.resolve(context, candidateHealthSong("verified-stalled-backup"),
            "flac24bit", allowSwitch = true)
        assertEquals("${media.url}/verified-stalled-backup-candidate.flac", result.url)
        assertEquals(SourceResolver.scriptResourceId("candidate.js", result.url), result.resourceId)
        assertEquals("flac24bit", result.effectiveQuality)
        assertEquals(listOf("GET /verified-stalled-backup-candidate.flac"), media.requests.toList())
        assertEquals("stalls:1", LxScriptPool.resolve(context, "backup.js", "kw", "musicUrl",
            JSONObject().put("type", "stall_count"), 1_000))
    }

    @Test fun importingADisabledFallbackInvalidatesThePreviousPlaybackUrl() = runBlocking<Unit> {
        preparePlaybackHealthSources(withBackup = false)
        val chapter = chapterSong("verified-before-fallback")
        val resolved = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = false)
        assertEquals(resolved, SourceResolver.peek(chapter, "flac24bit", allowSwitch = false))
        installPlaybackHealthBackup()
        assertNull(SourceResolver.peek(chapter, "flac24bit", allowSwitch = false))
    }

    @Test fun singleSourcePlaybackClearsFailuresAndCacheReplaysDoNotEraseNewFailures() = runBlocking<Unit> {
        // 备用源仅用于观察冷却，须在首次解析前装好。中途导入会主动清空 URL 缓存。
        preparePlaybackHealthSources(withBackup = true)
        assertEquals(listOf("feedback-primary.js"), LxScriptPool.scriptsFor(context, "kw").map { it.first.id })
        recordPlaybackHealthFailure(1)
        recordPlaybackHealthFailure(2)
        assertFalse("主源两次失败尚未进入冷却", prefersHealthBackup())
        val chapter = chapterSong("verified-unprobed")
        withPlaybackSettings(allowSwitch = false) {
            playAndObserveOutput(chapter) { resolution ->
                assertFalse(resolution.fromCompleteCache)
                assertTrue(resolution.resourceId.orEmpty().startsWith("lx:feedback-primary.js:"))
                assertTrue("单源播放无需前缀探测", media.prefixRequests.isEmpty())
            }
            val resolved = checkNotNull(SourceResolver.peek(chapter, "flac24bit", allowSwitch = false))
            recordPlaybackHealthFailure(3)
            assertFalse("实际播放后的一次失败不能触发冷却", prefersHealthBackup())

            recordPlaybackHealthFailure(4)
            recordPlaybackHealthFailure(5)
            assertTrue("之后连续三次失败应开始冷却", prefersHealthBackup())

            media.requests.clear()
            playAndObserveOutput(chapter) { resolution ->
                assertTrue("回放应直接命中完整磁盘缓存", resolution.fromCompleteCache)
                assertEquals(resolved.resourceId, resolution.resourceId)
            }
            assertTrue("完整缓存播放无需联网", media.requests.isEmpty())
            assertTrue("旧磁盘缓存播放不能清除近期失败", prefersHealthBackup())

            AudioCacheStore.clearAll(context)
            assertEquals(resolved, SourceResolver.peek(chapter, "flac24bit", allowSwitch = false))
            playAndObserveOutput(chapter) { resolution ->
                assertFalse(resolution.fromCompleteCache)
                assertEquals(resolved.resourceId, resolution.resourceId)
            }
            assertTrue("URL 缓存回放也实际请求了原媒体", "GET /verified-unprobed.flac" in media.requests)
            assertTrue("已经确认的旧解析再次播放不能清除近期失败", prefersHealthBackup())
        }
    }

    @Test fun actualPlaybackRestoresCoolingPrimaryWhenMediaPrefixTimesOut() = runBlocking<Unit> {
        preparePlaybackHealthSources(withBackup = true)
        repeat(3) { recordPlaybackHealthFailure(it + 1) }
        assertTrue(prefersHealthBackup())
        val chapter = chapterSong("verified-slow-probe-recovery")
        withPlaybackSettings(allowSwitch = true) {
            playAndObserveOutput(chapter) { resolution ->
                assertFalse(resolution.fromCompleteCache)
                assertTrue(resolution.resourceId.orEmpty().startsWith("lx:feedback-primary.js:"))
                assertEquals(listOf("/verified-slow-probe-recovery.flac"), media.prefixRequests.toList())
                assertTrue("探测超时后仅准备音轨不能解除冷却", prefersHealthBackup())
            }
        }
        assertFalse("同一主源实际输出后应恢复优先级", prefersHealthBackup())
        val next = SourceResolver.resolve(context, chapterSong("verified-after-recovery"), "flac24bit", allowSwitch = true)
        assertTrue(next.resourceId.startsWith("lx:feedback-primary.js:"))
    }

    @Test fun preloadedOccurrenceWithSameSongIdNeedsItsOwnAudioOutput() = runBlocking<Unit> {
        preparePlaybackHealthSources(withBackup = true)
        val chapter = chapterSong("verified-duplicate-occurrence")
        // 两个媒体项实际加载不同的音频地址，避免完整磁盘缓存短路第二次解析。
        val factory = MeloraDataSourceFactory(context, DefaultHttpDataSource.Factory())
        withPlaybackSettings(allowSwitch = false) {
            withPreparedHealthPlayer(chapter, factory) { first ->
                val originalResource = checkNotNull(TrackRegistry.resolved(chapter.audioUid, first.uri)?.resourceId)
                assertEquals("${media.url}/verified-duplicate-occurrence-1.flac",
                    TrackRegistry.cacheResourceFor(chapter.audioUid, first.uri)?.sourceUrl)
                withContext(Dispatchers.Main) { first.player.play() }
                repeat(3) { recordPlaybackHealthFailure(it + 1) }
                assertTrue(prefersHealthBackup())
                SourceResolver.clearCache()

                withPreparedHealthPlayer(chapter, factory) { second ->
                    assertNotEquals(first.uri, second.uri)
                    val preloadedResource = checkNotNull(TrackRegistry.resolved(chapter.audioUid, second.uri)?.resourceId)
                    assertNotEquals("预读要保留自己的解析快照", originalResource, preloadedResource)
                    assertEquals(originalResource, TrackRegistry.resolved(chapter.audioUid, first.uri)?.resourceId)
                    assertEquals("${media.url}/verified-duplicate-occurrence-1.flac",
                        TrackRegistry.cacheResourceFor(chapter.audioUid, first.uri)?.sourceUrl)
                    assertEquals("${media.url}/verified-duplicate-occurrence-2.flac",
                        TrackRegistry.cacheResourceFor(chapter.audioUid, second.uri)?.sourceUrl)
                    assertNull(TrackRegistry.cacheResourceFor(chapter.audioUid, null))
                    assertTrue("两项都应已打开独立的媒体地址",
                        listOf("GET /verified-duplicate-occurrence-1.flac", "GET /verified-duplicate-occurrence-2.flac")
                            .all { it in media.requests })

                    first.observeAudioOutput()
                    assertTrue("首项的音频输出不能替尚未播放的同 UID 项解除冷却", prefersHealthBackup())

                    withContext(Dispatchers.Main) { first.player.pause() }
                    second.observeAudioOutput()
                    assertFalse("预读项真正持续输出后才应解除冷却", prefersHealthBackup())
                }
            }
        }
    }

    @Test fun verifiedLowerTierClearsFailuresWithoutWinningTheRequestedTier() = runBlocking<Unit> {
        prepareCandidateHealthSources()
        resolveWithHealthyBackup("page-first")
        resolveWithHealthyBackup("page-second")
        resolveWithHealthyBackup("lower-full-length")
        assertTrue("完整低档应经过实际音频探测", "GET /lower-full-length-candidate.flac" in media.requests)
        resolveWithHealthyBackup("page-third")
        assertEquals("candidate.js", requestHealthCandidate()?.scriptId)
    }

    @Test fun previewAndExcludedResourcesKeepProviderHealthUnchanged() = runBlocking<Unit> {
        prepareCandidateHealthSources()
        resolveWithHealthyBackup("page-first")
        resolveWithHealthyBackup("page-second")
        resolveWithHealthyBackup("preview-first")
        val excluded = SourceResolver.scriptResourceId("candidate.js", "${media.url}/verified-excluded-candidate.flac")
        resolveWithHealthyBackup("verified-excluded", setOf(excluded))
        assertTrue("试听应经过实际音频探测", "GET /preview-first-candidate.flac" in media.requests)
        assertFalse("本轮排除的资源无需发出探测", "GET /verified-excluded-candidate.flac" in media.requests)
        assertEquals("试听和排除不能触发熔断", "candidate.js", requestHealthCandidate()?.scriptId)
        resolveWithHealthyBackup("page-third")
        assertNull("试听和排除不能清除已有失败", requestHealthCandidate())
    }

    @Test fun cancellingColdSourceInitializationAfterGcCanReleaseAndReloadRuntimes() = runBlocking<Unit> {
        repeat(3) {
            store.import("slow.js", source("slow", initDelay = 1000))
            val resolving = async {
                LxScriptPool.race(context, "kw", LxScriptPool.ScriptScope.ALL, 1500,
                    request = { script, _ -> LxScriptPool.ScriptRequest("320k", script.id, "kw", "musicUrl",
                        JSONObject().put("type", "320k"), 1500) }, accept = { CandidateVerdict.Accepted(it) })
            }
            delay(100)
            System.gc()
            val cancelledAt = android.os.SystemClock.elapsedRealtime()
            resolving.cancelAndJoin()
            assertTrue("初始化取消应立即退出定时器等待", android.os.SystemClock.elapsedRealtime() - cancelledAt < 700)
            store.remove("slow.js")
            LxScriptPool.reload(context)
        }
    }

    @Test fun quickHtmlResultCannotWinOrSeedTheLowerQualityCache() = runBlocking<Unit> {
        for (reported in listOf("320k", "128k")) {
            media.requests.clear()
            val page = if (reported == "320k") "page" else "opaque-page"
            store.import("page.js", source(page, reportedQuality = reported))
            store.import("music.js", source("verified-music", responseDelay = 800))
            store.setEnabled("page.js", true)
            val song = chapterSong("page-before-media-$reported")
            val result = SourceResolver.resolve(context, song, "320k", allowSwitch = true)
            assertEquals("${media.url}/verified-music-320k.flac", result.url)
            assertEquals(result, SourceResolver.peek(song, "320k", allowSwitch = true))
            assertEquals(1, media.requests.count { it == "GET /$page-320k.flac" })
            assertEquals(1, media.requests.count { it == "GET /verified-music-320k.flac" })
        }
    }

    @Test fun failedOrUnsupportedMediaProbeLeavesPlaybackToThePlayer() = runBlocking<Unit> {
        for (name in listOf("head-page", "get-only", "range-unavailable", "range-forbidden")) {
            store.import("music.js", source(name))
            store.import("slow.js", source("slow", responseDelay = 1500))
            store.setEnabled("music.js", true)
            val quality = if (name == "range-unavailable") "128k" else "320k"
            val result = SourceResolver.resolve(context, chapterSong(name), quality, allowSwitch = true)
            val path = "/$name-$quality.flac"
            assertEquals("${media.url}$path", result.url)
            assertEquals(if (name.startsWith("range-")) 2 else 1, media.requests.count { it == "GET $path" })
            if (name == "range-forbidden") assertEquals("flac24bit", result.effectiveQuality)
            if (name == "range-unavailable") assertEquals("128k", result.effectiveQuality)
        }
        assertTrue(media.requests.none { it.startsWith("HEAD ") })
    }

    @Test fun coldSinglePlatformSourceResolvesWithoutMediaProbeEvenWithAutoSwitch() = runBlocking<Unit> {
        store.import("primary.js", source("verified", initDelay = 900))
        store.setEnabled("primary.js", true)
        val track = candidateHealthSong("cold-single-source")
        // 冷启动可能先检查其它平台。预填目录缓存，确保它只访问回环媒体服务。
        for (platform in listOf("kg", "wy", "tx", "mg")) {
            OnlineCache.put(SourceResolver.matchingCacheKey(track, platform), emptyList<OnlineSong>())
        }

        val result = SourceResolver.resolve(context, track, "flac24bit", allowSwitch = true)
        assertEquals("${media.url}/verified-flac24bit.flac", result.url)
        assertEquals("flac24bit", result.effectiveQuality)
        assertTrue("单源直出无需 Range 探测：${media.requests}", media.requests.isEmpty())
    }

    @Test fun candidateProbeMeasuresFlacAndMp3AndLeavesUnverifiedDurationUnknown() = runBlocking<Unit> {
        val flac = checkNotNull(AudioCacheStore.probePlaybackCandidate("${media.url}/verified-audio"))
        assertEquals(24, flac.spec?.bitDepth)
        assertEquals(12_000L, flac.durationMs)

        val short = checkNotNull(AudioCacheStore.probePlaybackCandidate("${media.url}/preview-audio"))
        assertEquals("audio/mpeg", short.spec?.mimeType)
        // Media3 用含编码填充的音频字节数和剪除填充后的可听时长计算平均码率。
        val shortSpec = checkNotNull(short.spec) { "MP3 试听规格：$short" }
        assertTrue("MP3 试听规格：$short", shortSpec.bitrate in 120_000..140_000)
        assertEquals("MP3 试听档位：$short", SourceResolver.qualityRank("128k"),
            SourceResolver.qualityRank(shortSpec.verifiedQuality.orEmpty()))
        assertTrue("MP3 试听时长：$short", short.durationMs?.let { it in 990L..1_100L } == true)

        val unindexed = checkNotNull(AudioCacheStore.probePlaybackCandidate("${media.url}/unindexed-audio"))
        assertEquals("audio/mpeg", unindexed.spec?.mimeType)
        assertEquals("无索引 MP3 规格：$unindexed", -1, unindexed.spec?.bitrate)
        assertNull("无索引 MP3 时长：$unindexed", unindexed.durationMs)
        assertEquals(listOf("GET /verified-audio", "GET /preview-audio", "GET /unindexed-audio"), media.requests)
    }

    @Test fun highTierCanFinishAfterFormer128kHedgeWouldHaveWon() = runBlocking<Unit> {
        store.import("primary.js", source("primary", responseDelay = 1800))
        store.setEnabled("primary.js", true)
        val result = SourceResolver.resolve(context, song, "flac24bit", allowSwitch = false)
        assertEquals("flac24bit", result.quality)
        assertTrue("单源直出不应预检", media.requests.isEmpty())
        assertTrue(result.resourceId.startsWith("lx:primary.js:"))
    }

    @Test fun playbackWaitsForTheRequestedTierWhenThePrimaryReportsADowngrade() = runBlocking<Unit> {
        val chapter = chapterSong("playback-highest-tier")
        store.import("primary.js", prioritySource("mp3-320-primary", "320k"))
        store.import("backup.js", prioritySource("verified-backup", "flac24bit", responseDelay = 1200))
        store.setEnabled("primary.js", true)

        val result = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true)
        assertEquals("flac24bit", result.quality)
        assertTrue(result.resourceId.startsWith("lx:backup.js:"))
    }

    @Test fun verifiedLosslessWinsOverHiResClaimWhenBackupProbeTimesOut() = runBlocking<Unit> {
        val track = prepareVerifiedLosslessPrimary(source("chapter-slow-probe-hi-res"))

        val result = SourceResolver.resolve(context, track, "flac24bit", allowSwitch = true)

        assertEquals(listOf("/verified-16-flac24bit.flac", "/chapter-slow-probe-hi-res-flac24bit.flac"),
            media.prefixRequests.toList())
        assertEquals("${media.url}/verified-16-flac24bit.flac", result.url)
        assertEquals("flac", result.effectiveQuality)
        assertEquals(SourceResolver.MediaEvidence.QUALITY, result.evidence)
    }

    @Test fun promptlyVerifiedHiResBackupCanWinOverVerifiedLossless() = runBlocking<Unit> {
        val track = prepareVerifiedLosslessPrimary(source("verified-hi-res-backup", responseDelay = 100))

        val result = SourceResolver.resolve(context, track, "flac24bit", allowSwitch = true)

        assertEquals(listOf("/verified-16-flac24bit.flac", "/verified-hi-res-backup-flac24bit.flac"),
            media.prefixRequests.toList())
        assertEquals("${media.url}/verified-hi-res-backup-flac24bit.flac", result.url)
        assertEquals("flac24bit", result.effectiveQuality)
        assertEquals(SourceResolver.MediaEvidence.QUALITY, result.evidence)
    }

    @Test fun verifiedLosslessStartsBeforeStalledHiResBackupResponds() = runBlocking<Unit> {
        val track = prepareVerifiedLosslessPrimary(
            prioritySource("verified-stalled-hi-res-backup", "flac24bit", responseDelay = 4_000)
        )

        val result = withTimeout(3_500L) {
            SourceResolver.resolve(context, track, "flac24bit", allowSwitch = true)
        }

        assertEquals("${media.url}/verified-16-flac24bit.flac", result.url)
        assertEquals("flac", result.effectiveQuality)
        assertEquals(SourceResolver.MediaEvidence.QUALITY, result.evidence)
        assertEquals("calls:1", LxScriptPool.resolve(context, "backup.js", "kw", "musicUrl",
            JSONObject().put("type", "probe_count"), 1_000))
    }

    @Test fun stalledMasterDoesNotConsumeTheWholeHiResFallbackWindow() = runBlocking<Unit> {
        val result = resolveMasterWithBackup("verified-master", 4_000)
        assertEquals("${media.url}/verified-hr.flac", result.url)
        assertEquals("flac24bit", result.effectiveQuality)
        assertNull(result.sourceQuality)
        assertEquals(1, media.prefixRequests.count { it == "/verified-hr.flac" })
    }

    @Test fun verifiedMasterStillBeatsEarlierHiResFallback() = runBlocking<Unit> {
        val result = resolveMasterWithBackup("verified-master", 420)
        assertEquals("${media.url}/verified-master.flac", result.url)
        assertEquals("flac24bit", result.quality)
        assertEquals("master", result.effectiveQuality)
        assertTrue(media.prefixRequests.indexOf("/verified-hr.flac") in 0 until
            media.prefixRequests.indexOf("/verified-master.flac"))
    }

    @Test fun unverifiedMasterCannotSkipTheActualHiResTier() = runBlocking<Unit> {
        val result = resolveMasterWithBackup("temporary-error-master", 0)
        assertEquals("flac24bit", result.effectiveQuality)
        assertEquals(SourceResolver.MediaEvidence.QUALITY, result.evidence)
        assertEquals(1, media.prefixRequests.count { it == "/verified-hr.flac" })
    }

    @Test fun chaptersUseTheirOwnIdsEvenWhenAScriptSearchesMusicByTitle() = runBlocking<Unit> {
        store.import("primary.js", prioritySource("unavailable", "128k", unavailable = true))
        store.setEnabled("primary.js", true)
        store.import("lookup.js", """
            // @name lookup
            lx.send('inited', {sources: {kw: {name:'fixture', actions:['musicUrl'], qualitys:['128k']}}});
            lx.on('request', ({info: {musicInfo: m}}) => {
                if (m.songName || m.name || m.singer || m.albumName) return '${media.url}/song.mp3';
                if (m.isBookChapter && m.rid === m.songmid && m.albumId === '9678192') {
                    return '${media.url}/chapter-' + m.rid + '.mp3';
                }
                return null;
            });
        """.trimIndent())
        store.setEnabled("lookup.js", false)
        for ((id, title) in listOf("75452057" to "第526集 孤独患者", "75451935" to "第527集 解药")) {
            val chapter = OnlineSong(chapterSong(id).raw.put("rid", id).put("name", title).put("songName", title)
                .put("albumName", "大王饶命").put("albumId", "9678192").put("singer", "刺儿&八音六合"))
            val music = OnlineSong(JSONObject(chapter.raw.toString()).put("isBookChapter", false))
            assertEquals("${media.url}/song.mp3", SourceResolver.resolve(context, music, "128k", allowSwitch = true).url)
            val result = SourceResolver.resolve(context, chapter, "128k", allowSwitch = true)
            assertEquals("${media.url}/chapter-$id.mp3", result.url)
            assertTrue(result.resourceId.startsWith("lx:lookup.js:"))
            assertEquals(title, result.song.name)
            assertEquals("刺儿&八音六合", chapter.singer)
        }
    }

    @Test fun unusableChapterBackupUrlsDoNotInterruptAPlayablePrimary() = runBlocking<Unit> {
        store.import("primary.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['128k']}}});
            lx.on('request', ({info: {musicInfo}}) => {
                const id = musicInfo.songmid;
                if (id === 'backup-only') return null;
                return new Promise(resolve => setTimeout(() => {
                    resolve('${media.url}/chapter-primary-' + id + '.mp3');
                }, 2000));
            });
        """.trimIndent())
        store.setEnabled("primary.js", true)
        store.import("backup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['128k']}}});
            let attempt = 0;
            lx.on('request', ({info: {musicInfo}}) => {
                const id = musicInfo.songmid;
                if (!musicInfo.isBookChapter || musicInfo.name) return null;
                const path = id === 'backup-only' ? 'chapter-backup-' + id : id + '-backup';
                return '${media.url}/' + path + '.mp3?attempt=' + (++attempt);
            });
        """.trimIndent())
        LxScriptPool.reload(context)

        val chapter = chapterSong("missing-chapter")
        val primaryPath = "/chapter-primary-missing-chapter.mp3"
        for (allowSwitch in listOf(false, true)) {
            media.requests.clear()
            media.prefixRequests.clear()
            withPlaybackSettings(allowSwitch, quality = "128k") {
                playAndObserveOutput(chapter) { resolution ->
                    assertFalse(resolution.fromCompleteCache)
                    assertEquals(SourceResolver.scriptResourceId("primary.js", "${media.url}$primaryPath"),
                        resolution.resourceId)
                }
            }
            val expectedProbes = if (allowSwitch) listOf("/missing-chapter-backup.mp3?attempt=1", primaryPath)
                else emptyList()
            assertEquals(expectedProbes, media.prefixRequests.toList())
            val probeCount = if (allowSwitch) 1 else 0
            assertTrue("真实播放应打开主源 MP3", media.requests.count { it == "GET $primaryPath" } > probeCount)
            AudioCacheStore.clearAll(context)
        }

        for ((index, id) in listOf("expired-chapter", "empty-chapter").withIndex()) {
            media.prefixRequests.clear()
            val result = SourceResolver.resolve(context, chapterSong(id), "128k", allowSwitch = true)
            assertEquals("${media.url}/chapter-primary-$id.mp3", result.url)
            assertEquals(listOf("/$id-backup.mp3?attempt=${index + 2}", "/chapter-primary-$id.mp3"),
                media.prefixRequests.toList())
        }

        val backupOnly = chapterSong("backup-only")
        withPlaybackSettings(allowSwitch = true, quality = "128k") {
            playAndObserveOutput(backupOnly) { resolution ->
                val url = "${media.url}/chapter-backup-backup-only.mp3?attempt=4"
                assertEquals(SourceResolver.scriptResourceId("backup.js", url), resolution.resourceId)
            }
        }
    }

    @Test fun playableChapterDowngradeWinsOverUnconfirmedBackupWithoutWaitingForStalledSource() = runBlocking<Unit> {
        store.import("primary.js", source("lower-chapter", reportedQuality = "128k"))
        store.setEnabled("primary.js", true)
        installSlowChapterBackup()
        store.import("stalled.js", source("verified-late-chapter", responseDelay = 4_000))
        LxScriptPool.reload(context)

        val result = withTimeout(3_000L) {
            SourceResolver.resolve(context, chapterSong("verified-downgrade"), "320k", allowSwitch = true)
        }
        assertEquals("${media.url}/lower-chapter-320k.flac", result.url)
        assertEquals("128k", result.effectiveQuality)
        assertTrue("备用源应实际触发超时探测", "/chapter-slow-probe-backup.mp3" in media.prefixRequests)
        assertTrue("确认主源可播后不必等慢源返回", media.requests.none { it.startsWith("GET /verified-late-chapter-") })
    }

    @Test fun chapterKeepsSearchingWhenItsVerifiedDowngradeIsRejectedDuringTheUpgradeWindow() = runBlocking<Unit> {
        store.import("primary.js", source("lower-expiring-chapter", reportedQuality = "128k"))
        store.setEnabled("primary.js", true)
        store.import("backup.js", source("verified-late-chapter", responseDelay = 1_800))
        LxScriptPool.reload(context)

        val pending = async {
            SourceResolver.resolve(context, chapterSong("expiring-downgrade"), "320k", allowSwitch = true)
        }
        val primaryPath = "/lower-expiring-chapter-320k.flac"
        withTimeout(2_500L) {
            while (primaryPath !in media.prefixRequests) delay(20L)
        }
        // 等回环服务将前缀交给探测器，再让全局拒绝发生在提升音质的等待窗内。
        delay(250L)
        SourceResolver.rejectResource(SourceResolver.scriptResourceId("primary.js", "${media.url}$primaryPath"))

        val result = withTimeout(4_000L) { pending.await() }
        assertEquals("${media.url}/verified-late-chapter-320k.flac", result.url)
        assertEquals("flac24bit", result.effectiveQuality)
    }

    @Test fun timedOutChapterBackupStillPlaysWhenPrimaryHasNoResource() = runBlocking<Unit> {
        store.import("primary.js", prioritySource("unavailable", "320k", unavailable = true))
        store.setEnabled("primary.js", true)
        installSlowChapterBackup()
        LxScriptPool.reload(context)

        withPlaybackSettings(allowSwitch = true, quality = "320k") {
            playAndObserveOutput(chapterSong("unconfirmed-backup-only")) { resolution ->
                val path = "/chapter-slow-probe-backup.mp3"
                assertEquals(SourceResolver.scriptResourceId("backup.js", "${media.url}$path"), resolution.resourceId)
                assertEquals(listOf(path), media.prefixRequests.toList())
                assertTrue("备用地址探测超时后仍可实际打开", media.requests.count { it == "GET $path" } > 1)
            }
        }
    }

    @Test fun unknownChapterPayloadCannotDisplaceVerifiedLowerBitrate() = runBlocking<Unit> {
        store.import("direct.js", source("lower-verified", reportedQuality = "128k"))
        store.setEnabled("direct.js", true)
        store.import("opaque.js", source("opaque-unknown", reportedQuality = "320k"))
        LxScriptPool.reload(context)

        val result = SourceResolver.resolve(context, chapterSong("unknown-body"), "320k", allowSwitch = true)
        assertEquals("${media.url}/lower-verified-320k.flac", result.url)
        assertEquals("128k", result.effectiveQuality)
        assertEquals(listOf("/lower-verified-320k.flac", "/opaque-unknown-320k.flac"),
            media.prefixRequests.sorted())
    }

    @Test fun verifiedChapterBackupReplacesAnUnverifiedPrimaryAtTheSameLowerBitrate() = runBlocking<Unit> {
        store.import("primary.js", source("opaque-unknown", reportedQuality = "128k"))
        store.setEnabled("primary.js", true)
        store.import("verified.js", source("lower-verified", responseDelay = 250, reportedQuality = "128k"))
        LxScriptPool.reload(context)

        val result = SourceResolver.resolve(context, chapterSong("same-lower-tier"), "320k", allowSwitch = true)
        assertEquals("${media.url}/lower-verified-320k.flac", result.url)
        assertEquals("128k", result.effectiveQuality)
        assertEquals(listOf("/lower-verified-320k.flac", "/opaque-unknown-320k.flac"),
            media.prefixRequests.sorted())
    }

    @Test fun temporaryFailureFromAnEnabledSourceDoesNotBeatPlayableChapter() = runBlocking<Unit> {
        store.import("error.js", source("temporary-error-enabled", reportedQuality = "320k"))
        store.setEnabled("error.js", true)
        store.import("direct.js", source("lower-verified", responseDelay = 300, reportedQuality = "128k"))
        store.setEnabled("direct.js", true)
        LxScriptPool.reload(context)

        val result = SourceResolver.resolve(context, chapterSong("enabled-error"), "320k", allowSwitch = true)
        assertEquals("${media.url}/lower-verified-320k.flac", result.url)
        assertEquals("128k", result.effectiveQuality)
        assertEquals(listOf("/lower-verified-320k.flac", "/temporary-error-enabled-320k.flac"),
            media.prefixRequests.sorted())
    }

    @Test fun rebufferRequiresAVerifiedResourceAtTheCurrentQuality() = runBlocking<Unit> {
        store.import("primary.js", source("verified-primary"))
        store.setEnabled("primary.js", true)
        store.import("error.js", source("temporary-error-recovery"))
        store.import("opaque.js", source("opaque-unknown"))
        store.import("verified.js", source("verified-full", responseDelay = 350))
        LxScriptPool.reload(context)
        val chapter = chapterSong("buffering")
        val first = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true)

        val recovered = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.REBUFFER, excludedResources = setOf(first.resourceId))
        assertEquals("${media.url}/verified-full-flac24bit.flac", recovered.url)
        assertEquals("flac24bit", recovered.effectiveQuality)
        assertTrue(listOf("/temporary-error-recovery-flac24bit.flac", "/opaque-unknown-flac24bit.flac")
            .all { it in media.prefixRequests })
        assertEquals(first, SourceResolver.peek(chapter, "flac24bit", allowSwitch = true))
    }

    @Test fun rebufferUsesMeasured256kWhenTheScriptDeclaresOrReturnsIt() = runBlocking<Unit> {
        store.import("primary.js", prioritySource("unavailable", "320k", unavailable = true))
        store.setEnabled("primary.js", true)
        store.import("mismatch.js", source("mp3-320-mismatch", reportedQuality = "320k"))
        store.import("mapped.js", source("mp3-256-mapped", responseDelay = 350, reportedQuality = "320k"))
        LxScriptPool.reload(context)
        val chapter = chapterSong("recover-256k")

        val mapped = SourceResolver.resolve(context, chapter, "256k", allowSwitch = true,
            purpose = SourceResolver.Purpose.REBUFFER)
        assertEquals("${media.url}/mp3-256-mapped-320k.flac", mapped.url)
        assertEquals("256k", mapped.effectiveQuality)
        assertTrue("/mp3-320-mismatch-320k.flac" in media.prefixRequests)

        store.remove("mapped.js")
        store.import("explicit.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['256k']}}});
            lx.on('request', ({info}) => '${media.url}/mp3-256-explicit-' + info.type + '.mp3');
        """.trimIndent())
        LxScriptPool.reload(context)
        val explicit = SourceResolver.resolve(context, chapter, "256k", allowSwitch = true,
            purpose = SourceResolver.Purpose.REBUFFER)
        assertEquals("${media.url}/mp3-256-explicit-256k.mp3", explicit.url)
        assertEquals("256k", explicit.effectiveQuality)
    }

    @Test fun unverifiedDownloadLinkCannotBypassThePlaybackAvailabilityCheck() = runBlocking<Unit> {
        store.import("primary.js", source("missing-chapter"))
        store.setEnabled("primary.js", true)
        store.import("backup.js", source("verified-backup"))
        LxScriptPool.reload(context)
        val chapter = chapterSong("expired-download")

        val download = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.DOWNLOAD)
        assertEquals("${media.url}/missing-chapter-flac24bit.flac", download.url)
        assertNull("未验证的下载解析不能给播放写入缓存",
            SourceResolver.peek(chapter, "flac24bit", allowSwitch = true))

        val playback = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true)
        assertEquals("${media.url}/verified-backup-flac24bit.flac", playback.url)
        assertEquals(2, media.prefixRequests.count { it == "/missing-chapter-flac24bit.flac" })
    }

    @Test fun neteasePlaylistUrlOnlyDowngradeAndPreviewCannotBeatFullLengthHiRes() = runBlocking<Unit> {
        val playlistSong = OnlineSong(JSONObject(song.raw.toString()).put("source", "wy")
            .put("songmid", "123456").put("interval", "00:12").put("albumName", "Fixture Album"))
        val track = requireNotNull(OnlineSong.from(UiTrack.fromOnline(playlistSong).raw))
        assertEquals(12, track.intervalSeconds)
        for (name in listOf("preview", "lower")) {
            SourceResolver.clearCache()
            store.import("fast.js", source(name, urlOnly = true, platform = "wy"))
            store.import("full.js", source("verified", responseDelay = 900, platform = "wy"))
            store.setEnabled("fast.js", true)
            val resolved = SourceResolver.resolve(context, track, "flac24bit", allowSwitch = true)
            assertTrue("先返回的 $name 不能抢占完整 24-bit 文件", resolved.resourceId.startsWith("lx:full.js:"))
            assertEquals("flac24bit", resolved.quality)
            assertEquals(resolved, SourceResolver.peek(track, "flac24bit"))
        }
    }

    @Test fun playbackFallsBackWhenPrimaryHasNoCandidateWithinHedgeWindow() = runBlocking<Unit> {
        val chapter = chapterSong("playback-primary-slow")
        store.import("primary.js", prioritySource("primary", "320k", responseDelay = 3000, unavailable = true))
        store.import("backup.js", prioritySource("verified-backup", "flac24bit"))
        store.setEnabled("primary.js", true)
        val started = android.os.SystemClock.elapsedRealtime()

        val result = withTimeout(4_000) {
            SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
                purpose = SourceResolver.Purpose.PLAYBACK)
        }

        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        assertTrue(result.resourceId.startsWith("lx:backup.js:"))
        assertEquals("flac24bit", result.quality)
        assertTrue("备用接管不应等待主源的长响应窗口（${elapsed}ms）", elapsed < 2500)
    }

    @Test fun latePrimaryDowngradeCannotCancelAnInFlightHigherTierBackup() = runBlocking<Unit> {
        val chapter = chapterSong("playback-primary-late-candidate")
        store.import("primary.js", prioritySource("mp3-320-primary", "320k", responseDelay = 1200))
        store.import("backup.js", prioritySource("verified-backup", "flac24bit", responseDelay = 1000))
        store.setEnabled("primary.js", true)
        val started = android.os.SystemClock.elapsedRealtime()

        val result = withTimeout(4_000) {
            SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
                purpose = SourceResolver.Purpose.PLAYBACK)
        }

        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        assertTrue("候选到达前应经过600ms宽限", elapsed >= 600)
        assertTrue(result.resourceId.startsWith("lx:backup.js:"))
        assertEquals("flac24bit", result.quality)
        assertTrue("同档备源应在预算内接管（${elapsed}ms）", elapsed < 2500)
    }

    @Test fun rejectedPlayableUrlIsNotSelectedAgainAndBackupStaysSameQuality() = runBlocking<Unit> {
        store.import("primary.js", source("primary"))
        store.import("backup.js", source("backup"))
        store.setEnabled("primary.js", true)
        val first = SourceResolver.resolve(context, song, "320k", allowSwitch = true)
        assertTrue(first.resourceId.startsWith("lx:primary.js:"))
        SourceResolver.rejectResource(first.resourceId)
        val second = SourceResolver.resolve(context, song, "320k", allowSwitch = true)
        assertEquals("320k", second.quality)
        assertTrue(second.resourceId.startsWith("lx:backup.js:"))
        assertNotEquals(first.resourceId, second.resourceId)
    }

    @Test fun rejectedSharedScriptUrlIsSkippedForAnotherUidWhileBackupRemainsUsable() = runBlocking<Unit> {
        val suffix = System.nanoTime().toString()
        val primary = store.import("shared-primary-$suffix", source("verified-shared-$suffix"))
        val backup = store.import("shared-backup-$suffix", source("verified-good-$suffix"))
        store.setEnabled(primary.id, true)
        LxScriptPool.reload(context)
        val firstSong = OnlineSong(JSONObject(song.raw.toString())
            .put("songmid", "shared-owner-$suffix").put("isBookChapter", true))
        val nextSong = OnlineSong(JSONObject(song.raw.toString())
            .put("songmid", "shared-next-$suffix").put("isBookChapter", true))
        try {
            val failed = SourceResolver.resolve(context, firstSong, "320k", allowSwitch = true)
            assertTrue(failed.resourceId.startsWith("lx:${primary.id}:"))
            assertEquals("同一脚本对不同 UID 返回相同 URL，应具有相同物理资源身份",
                SourceResolver.scriptResourceId(primary.id, failed.url), failed.resourceId)
            assertTrue(failed.url.startsWith("${media.url}/verified-shared-$suffix-"))

            SourceResolver.rejectResource(failed.resourceId)
            assertTrue(SourceResolver.isRejected(failed.resourceId))
            val recovered = SourceResolver.resolve(context, nextSong, "320k", allowSwitch = true)
            assertTrue("另一 UID 不得再次解析命中已拒绝 URL", recovered.resourceId.startsWith("lx:${backup.id}:"))
            assertNotEquals(failed.resourceId, recovered.resourceId)
            assertTrue("未被拒绝的备用 URL 仍可解析", recovered.url.startsWith("${media.url}/verified-good-$suffix-"))
            assertFalse(SourceResolver.isRejected(recovered.resourceId))
        } finally {
            store.remove(primary.id)
            store.remove(backup.id)
            LxScriptPool.reload(context)
            SourceResolver.clearCache()
        }
    }

    private fun disconnectedContext() = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? =
            if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
    }

    @Test fun offlineResolutionFailureIsDistinguishableFromDisabledScripts() = runBlocking<Unit> {
        val chapter = candidateHealthSong("offline-lookup")
        val script = store.import("offline-lookup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['128k']}}});
            lx.on('request', () => Promise.reject('offline fixture'));
        """.trimIndent())
        suspend fun failure(enabled: Boolean): PlaybackException {
            store.setEnabled(script.id, enabled)
            LxScriptPool.reload(context)
            val uri = TrackRegistry.songUri(chapter.audioUid)
            val source = AudioCacheStore.playbackDataSourceFactory(disconnectedContext())
            return withContext(Dispatchers.Main) {
                val player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
                try {
                    TrackRegistry.register(UiTrack.fromOnline(chapter))
                    player.setMediaItem(MediaItem.Builder().setMediaId(chapter.audioUid).setUri(uri).build())
                    player.prepare()
                    withTimeout(8_000) {
                        while (player.playerError == null) delay(25)
                        checkNotNull(player.playerError)
                    }
                } finally {
                    player.release()
                    TrackRegistry.forget(listOf(chapter.audioUid))
                }
            }
        }
        withPlaybackSettings(allowSwitch = false, quality = "128k") {
            assertNotEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, failure(false).errorCode)
            val error = failure(true)
            assertEquals(error.cause.toString(), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, error.errorCode)
        }
    }

    @Test fun networkQualityChangeKeepsOpenFileAndAppliesToNextPlaybackPeriod() = runBlocking<Unit> {
        store.import("handoff.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['flac24bit', '128k']}}});
            lx.on('request', ({info}) => '${media.url}' +
                (info.type === 'flac24bit' ? '/verified-handoff.flac' : '/song.mp3'));
        """.trimIndent())
        store.setEnabled("handoff.js", true)
        LxScriptPool.reload(context)
        val chapter = chapterSong("handoff")
        TrackRegistry.register(UiTrack.fromOnline(chapter))
        val uri = TrackRegistry.songUri(chapter.audioUid)
        try {
            withPlaybackSettings(allowSwitch = false) {
                val factory = AudioCacheStore.playbackDataSourceFactory(context)
                fun read(source: DataSource, start: Long) =
                    DataSourceInputStream(source, DataSpec(uri).subrange(start, 4096)).use { it.readBytes() }
                val playing = factory.createDataSource()
                val first = read(playing, 0)
                // 模拟网络切换后的有效偏好，保持测试设备的实际连接。
                MeloraSettings.playQualityWifi.value = "128k"
                MeloraSettings.playQualityMobile.value = "128k"
                val rest = read(playing, 4096)
                val next = read(factory.createDataSource(), 0)
                fun prefix(file: String, size: Int) = InstrumentationRegistry.getInstrumentation().context.assets
                    .open("audio/$file").use { it.readBytes().copyOf(size) }
                assertArrayEquals(prefix("scheduling-12s-24.flac", 8192), first + rest)
                assertArrayEquals(prefix("scheduling-12s.mp3", 4096), next)
            }
        } finally {
            TrackRegistry.forget(listOf(chapter.audioUid))
        }
    }

    @Test fun interruptedResponseReusesCachedPrefixWithoutRefetchingTheWholeFile() = runBlocking<Unit> {
        preparePlaybackHealthSources(withBackup = false)
        withPlaybackSettings(allowSwitch = false) {
            val factory = AudioCacheStore.playbackDataSourceFactory(context)
            withPreparedHealthPlayer(candidateHealthSong("verified-drop"), factory) { fixture ->
                withContext(Dispatchers.Main) {
                    withTimeout(6000) {
                        while (fixture.player.bufferedPosition < 11_950) {
                            assertNull(fixture.player.playerError)
                            delay(25)
                        }
                    }
                }
                val data = DataSourceInputStream(factory.createDataSource(), DataSpec(fixture.uri)).use { it.readBytes() }
                val expected = InstrumentationRegistry.getInstrumentation().context.assets
                    .open("audio/scheduling-12s-24.flac").use { it.readBytes() }
                assertArrayEquals(expected, data)
                assertEquals(listOf("GET /verified-drop.flac", "GET /verified-drop.flac"), media.requests.toList())
                assertEquals("/verified-drop.flac 131072-${expected.lastIndex}", media.rangeRequests.single())
            }
        }
    }

    @Test fun seekPastStalledBodyDoesNotWaitForOldSocketOrUndoPause() = runBlocking<Unit> {
        preparePlaybackHealthSources(withBackup = false)
        withPlaybackSettings(allowSwitch = false) {
            withPreparedHealthPlayer(candidateHealthSong("verified-hold"), AudioCacheStore.playbackDataSourceFactory(context)) { fixture ->
                withContext(Dispatchers.Main) {
                    val player = fixture.player
                    assertTrue(player.isCurrentMediaItemSeekable)
                    // 冷启动时 READY 可能比第一份缓冲位置早到，确认实际有部分缓存再开始计时。
                    withTimeout(1_000) {
                        while (player.bufferedPosition == 0L) {
                            assertNull(player.playerError)
                            delay(25)
                        }
                    }
                    assertTrue(player.isLoading && player.bufferedPosition in 1..7_999)
                    player.play()
                    player.seekTo(8_000)
                    player.seekTo(10_000)
                    player.pause()
                    withTimeout(3_000) {
                        while (player.playbackState != Player.STATE_READY || player.currentPosition < 9_950) {
                            assertNull(player.playerError)
                            delay(25)
                        }
                    }
                    assertFalse(player.playWhenReady)
                    assertTrue(media.rangeRequests.any { it.startsWith("/verified-hold.flac ") && !it.endsWith(" 0-") })
                }
            }
        }
    }

    private suspend fun installExpiringLink(first: String): String {
        val script = store.import("stable-playback-link.js", """
            // @name stable playback link
            // @version 1
            lx.send('inited', {sources: {kw: {
                name: 'fixture', actions: ['musicUrl'], qualitys: ['flac24bit']
            }}});
            let count = 0;
            lx.on('request', ({info}) => Promise.resolve({
                url: '${media.url}' + (++count === 1 ? '/$first.flac' : '/verified-fresh-playback-link.flac'),
                type: info.type, resourceId: 'same-physical-fixture'
            }));
        """.trimIndent())
        store.setEnabled(script.id, true)
        LxScriptPool.reload(context)
        return script.id
    }

    @Test fun expiredAfterCachedPrefixResumesAtFirstMissingByteAndKeepsRangeEnd() = runBlocking<Unit> {
        installExpiringLink("verified-partial")
        val chapter = chapterSong("partial-link")
        TrackRegistry.register(UiTrack.fromOnline(chapter))
        val uri = TrackRegistry.songUri(chapter.audioUid)
        try {
            withPlaybackSettings(allowSwitch = false, quality = "flac24bit") {
                val factory = AudioCacheStore.playbackDataSourceFactory(context)
                val expected = InstrumentationRegistry.getInstrumentation().context.assets
                    .open("audio/scheduling-12s-24.flac").use { it.readBytes() }
                fun read(start: Int, end: Int) {
                    val spec = DataSpec(uri).subrange(start.toLong(), (end - start).toLong())
                    val source = factory.createDataSource()
                    val data = DataSourceInputStream(source, spec).use { input ->
                        input.open()
                        if (start == 0) assertEquals("bytes 0-65535/${expected.size}",
                            source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", true) }?.value?.single())
                        input.readBytes()
                    }
                    assertArrayEquals(expected.copyOfRange(start, end), data)
                }
                read(0, 65_536)
                val key = checkNotNull(TrackRegistry.resolved(chapter.audioUid, uri)?.cacheResource?.key)
                read(8192, 98_304)
                assertEquals(key, TrackRegistry.resolved(chapter.audioUid, uri)?.cacheResource?.key)
                assertEquals(listOf("/verified-partial.flac 0-65535", "/verified-partial.flac 65536-98303",
                    "/verified-fresh-playback-link.flac 65536-98303"), media.rangeRequests.toList())
            }
        } finally {
            TrackRegistry.forget(listOf(chapter.audioUid))
        }
    }

    private suspend fun installUpgradeSource(upgradePath: String, upgradeDelayMs: Int = 0) {
        val script = store.import("upgrade.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['128k', 'flac24bit']}}});
            let calls = 0;
            lx.on('request', ({info}) => {
                if (info.type === 'probe_count') return 'calls:' + calls;
                calls++;
                const result = {url: '${media.url}' + (info.type === '128k' ? '/song.mp3' : '$upgradePath'), type: info.type};
                if (info.type === 'flac24bit' && $upgradeDelayMs > 0) {
                    return new Promise(resolve => setTimeout(() => resolve(result), $upgradeDelayMs));
                }
                return result;
            });
        """.trimIndent())
        store.setEnabled(script.id, true)
        LxScriptPool.reload(context)
    }

    private suspend fun upgradeCalls() = LxScriptPool.resolve(context, "upgrade.js", "kw", "musicUrl",
        JSONObject().put("type", "probe_count"), 1_000)

    private suspend fun readSong(offline: Boolean = false) = withContext(Dispatchers.IO) {
        val uri = TrackRegistry.songUri(song.audioUid)
        val data = AudioCacheStore.playbackDataSourceFactory(if (offline) disconnectedContext() else context).createDataSource()
        val bytes = DataSourceInputStream(data, DataSpec(uri)).use { it.readBytes() }
        checkNotNull(TrackRegistry.resolved(song.audioUid, uri)) to bytes
    }

    private suspend fun withCachedMp3(test: suspend (AudioCacheResource, ByteArray) -> Unit) {
        TrackRegistry.register(UiTrack.fromOnline(song))
        try {
            withPlaybackSettings(allowSwitch = false, quality = "128k") {
                val (first, bytes) = readSong()
                assertFalse(first.fromCompleteCache)
                assertTrue(bytes.isNotEmpty())
                AudioCacheStore.recordObservedQuality(context, checkNotNull(first.resourceId), "128k")
                media.requests.clear()
                withPlaybackSettings(allowSwitch = false, quality = "flac24bit") {
                    test(checkNotNull(first.cacheResource), bytes)
                }
            }
        } finally {
            AudioCacheStore.protectPlayingResource(null)
            TrackRegistry.forget(listOf(song.audioUid))
        }
    }

    @Test fun slowHigherTierCanWinWithACompleteLowerTierCache() = runBlocking<Unit> {
        val upgradePath = "/verified-slow-upgrade.flac"
        installUpgradeSource(upgradePath, upgradeDelayMs = 1_600)
        withCachedMp3 { low, original ->
            val (better, bytes) = readSong()
            assertEquals("flac24bit", better.quality)
            assertEquals(low.key, better.upgradeFallbackKey)
            assertFalse(better.fromCompleteCache)
            assertFalse(original.contentEquals(bytes))
            assertEquals(listOf(upgradePath), media.prefixRequests.toList())
            assertEquals("calls:2", upgradeCalls())
        }
    }

    @Test fun replayImmediatelyAfterUpgradeTimeoutReadsTheCompleteCache() = runBlocking<Unit> {
        installUpgradeSource("/verified-late-upgrade.flac", upgradeDelayMs = 3_200)
        withCachedMp3 { low, original ->
            repeat(2) {
                val (replay, bytes) = readSong()
                assertTrue(replay.fromCompleteCache)
                assertEquals(low.key, replay.cacheResource?.key)
                assertArrayEquals(original, bytes)
                assertEquals("calls:2", upgradeCalls())
            }
            assertTrue(media.requests.isEmpty())
            val cache = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }
                .get(AudioCacheStore) as SimpleCache
            val metadata = cache.getContentMetadata(low.key)
            val request = PlaybackQualityRequest("flac24bit")
            val now = System.currentTimeMillis()
            assertTrue(request.recentlyFailed(metadata, now))
            assertFalse(request.recentlyFailed(metadata, now + 45_000))
        }
    }

    @Test fun slowHigherTierBackupWinsBeforeCachedPlaybackDeadline() = runBlocking<Unit> {
        store.import("primary.js", prioritySource("primary", "320k", responseDelay = 3_000, unavailable = true))
        store.import("backup.js", prioritySource("verified-backup", "flac24bit", responseDelay = 1_000))
        store.setEnabled("primary.js", true)
        val result = SourceResolver.resolve(context, song, "flac24bit", allowSwitch = true, upgradeFrom = "128k")
        assertTrue(result.resourceId.startsWith("lx:backup.js:"))
        assertEquals("flac24bit", result.quality)
        assertFalse(result.upgradeTimedOut)
    }

    @Test fun incompleteUpgradeUnderQuotaPressureKeepsTheFallbackUntilRetry() = runBlocking<Unit> {
        installUpgradeSource("/verified-quota-pressure.flac")
        val previousLimit = MeloraSettings.maxCacheMb.value
        try {
            MeloraSettings.maxCacheMb.value = 1
            CacheBudget.applyLimit(context).join()
            withCachedMp3 { low, original ->
                withContext(Dispatchers.IO) {
                    assertTrue(AudioCacheStore.isComplete(context, low.key))
                    val uri = TrackRegistry.songUri(song.audioUid)
                    val factory = AudioCacheStore.playbackDataSourceFactory(context)
                    val source = factory.createDataSource()
                    val initialLength = CACHE_MIB + 64 * 1024
                    // 跨过首个缓存分片，但高档文件还没读完。
                    val upgrading = DataSourceInputStream(source, DataSpec(uri).subrange(0, initialLength)).use { input ->
                        input.open()
                        val selected = checkNotNull(TrackRegistry.resolved(song.audioUid, uri))
                        assertEquals("flac24bit", selected.quality)
                        assertEquals(low.key, selected.upgradeFallbackKey)
                        val highKey = checkNotNull(selected.cacheResource).key
                        AudioCacheStore.protectPlayingResource(highKey)
                        assertEquals(initialLength.toInt(), input.readBytes().size)
                        assertFalse(AudioCacheStore.isComplete(context, highKey))
                        assertTrue(AudioCacheStore.isComplete(context, low.key))
                        selected
                    }
                    assertTrue(checkNotNull(AudioCacheStore.trackedBytes()) <= CacheBudget.audioBytes)
                    // 播放器形成有效播放记录后可能并发启动整曲补齐，仍不能挤掉回退整曲。
                    AudioCacheStore.prefetchCurrent(context, checkNotNull(upgrading.cacheResource))
                    val fill = AudioCacheStore.javaClass.getDeclaredField("prefetchJob").apply { isAccessible = true }
                        .get(AudioCacheStore) as kotlinx.coroutines.Job
                    withTimeout(5_000) { fill.join() }
                    assertTrue(AudioCacheStore.isComplete(context, low.key))
                    assertEquals(original.size.toLong(), AudioCacheStore.trackedBytes())
                    val error = assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
                        DataSourceInputStream(source, DataSpec(uri).subrange(initialLength, 4_096)).use { it.open() }
                    }
                    assertEquals(403, error.responseCode)
                    val slot = checkNotNull(TrackRegistry.slot(song.audioUid, uri))
                    val failedUrl = checkNotNull(upgrading.cacheResource.sourceUrl)
                    assertTrue(slot.reselect(upgrading, TrackRegistry.NextSource.Retry(emptySet(), setOf(failedUrl))))
                    media.requests.clear()
                    val replay = DataSourceInputStream(factory.createDataSource(), DataSpec(uri)).use { it.readBytes() }
                    assertTrue(checkNotNull(TrackRegistry.resolved(song.audioUid, uri)).fromCompleteCache)
                    assertArrayEquals(original, replay)
                    assertTrue(media.requests.isEmpty())
                    AudioCacheStore.protectPlayingResource(null)
                    AudioCacheStore.clearAll(context)
                    assertFalse(AudioCacheStore.isComplete(context, low.key))
                }
            }
        } finally {
            MeloraSettings.maxCacheMb.value = previousLimit
            CacheBudget.applyLimit(context).join()
        }
    }

    @Test fun evictionAfterPrefetchCannotPinAnAbsentResourceOrBlockTheNextFill() = runBlocking<Unit> {
        installUpgradeSource("/verified-upgrade.flac")
        withCachedMp3 { low, original ->
            withPlaybackSettings(allowSwitch = false, quality = "128k") {
                SourceResolver.clearCache()
                prefetchPlaybackUrl(context, song)
                assertEquals("calls:1", upgradeCalls())
                val cache = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }
                    .get(AudioCacheStore) as SimpleCache
                cache.removeResource(low.key)
                assertFalse(AudioCacheStore.hasPlaybackCandidate(context, song))
                val (network, bytes) = readSong()
                assertFalse(network.fromCompleteCache)
                assertArrayEquals(original, bytes)
                assertEquals("calls:2", upgradeCalls())

                SourceResolver.clearCache()
                media.requests.clear()
                prefetchPlaybackUrl(context, song)
                val (replay, cached) = readSong()
                assertTrue(replay.fromCompleteCache)
                assertArrayEquals(original, cached)
                assertTrue(media.requests.isEmpty())
                assertEquals("calls:2", upgradeCalls())
            }
        }
    }

    @Test fun mislabeledUpgradeFallsBackAndSkipsFurtherResolutionAcrossCacheReopen() = runBlocking<Unit> {
        installUpgradeSource("/lower-fake-hr.mp3")
        withCachedMp3 { low, original ->
            suspend fun replay(offline: Boolean = false) {
                val (hit, bytes) = readSong(offline)
                assertTrue(hit.fromCompleteCache)
                assertEquals(low.key, hit.cacheResource?.key)
                assertEquals("128k", hit.quality)
                assertArrayEquals(original, bytes)
            }
            prefetchPlaybackUrl(context, song)
            replay(offline = true)
            assertEquals("calls:1", upgradeCalls())
            assertTrue(media.requests.isEmpty())
            replay()
            assertEquals("calls:2", upgradeCalls())
            assertEquals(listOf("/lower-fake-hr.mp3"), media.prefixRequests.toList())
            media.requests.clear()
            releaseAudioCacheFixture()
            SourceResolver.clearCache()
            prefetchPlaybackUrl(context, song)
            replay()
            assertEquals("calls:2", upgradeCalls())
            assertTrue(media.requests.isEmpty())

            // 即使调回同一档，用户主动改过音质也应允许重试。
            MeloraSettings.updatePlayQualityWifi("flac")
            MeloraSettings.updatePlayQualityWifi("flac24bit")
            replay()
            assertEquals("calls:3", upgradeCalls())
            store.setEnabled("upgrade.js", false)
            store.setEnabled("upgrade.js", true)
            replay()
            assertEquals(3, media.prefixRequests.size)
        }
    }

    @Test fun expiredUpgradeReopensOriginalCacheAtTheNextPeriodWithoutSwitchingBytes() = runBlocking<Unit> {
        installUpgradeSource("/verified-partial.flac")
        withCachedMp3 { low, original ->
            withContext(Dispatchers.IO) {
                val uri = TrackRegistry.songUri(song.audioUid)
                val factory = AudioCacheStore.playbackDataSourceFactory(context)
                val data = factory.createDataSource()
                val first = DataSourceInputStream(data, DataSpec(uri).subrange(0, 4096)).use { it.readBytes() }
                assertFalse(first.contentEquals(original.copyOf(first.size)))
                val failed = checkNotNull(TrackRegistry.resolved(song.audioUid, uri))
                assertEquals(low.key, failed.upgradeFallbackKey)
                val error = runCatching {
                    DataSourceInputStream(data, DataSpec(uri).subrange(8192, 4096)).use { it.readBytes() }
                }.exceptionOrNull()
                assertTrue(error is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException && error.responseCode == 403)
                val slot = checkNotNull(TrackRegistry.slot(song.audioUid, uri))
                assertTrue(slot.reselect(failed, TrackRegistry.NextSource.Retry(emptySet(), setOf(checkNotNull(failed.cacheResource?.sourceUrl)))))
                media.requests.clear()
                val retry = DataSourceInputStream(factory.createDataSource(), DataSpec(uri)).use { it.readBytes() }
                assertTrue(checkNotNull(TrackRegistry.resolved(song.audioUid, uri)).fromCompleteCache)
                assertArrayEquals(original, retry)
                assertTrue(media.requests.isEmpty())
                assertEquals("calls:2", upgradeCalls())
            }
        }
    }

    @Test fun verifiedHigherTierReplacesOnlyAnIdleCompleteCopyAndReplaysAtLowerPreference() = runBlocking<Unit> {
        installUpgradeSource("/verified-upgrade.flac")
        withCachedMp3 { low, original ->
            AudioCacheStore.protectPlayingResource(low.key)
            val (better, bytes) = readSong()
            assertFalse(better.fromCompleteCache)
            assertEquals("flac24bit", better.quality)
            assertEquals(low.key, better.upgradeFallbackKey)
            assertFalse(original.contentEquals(bytes))
            assertTrue(AudioCacheStore.isComplete(context, low.key))
            AudioCacheStore.recordObservedQuality(context, checkNotNull(better.resourceId), better.quality)
            withTimeout(5_000) {
                while (AudioCacheStore.cachedSongs.value[song.audioUid]?.quality?.compactLabel != "HR") delay(20)
            }
            assertTrue(AudioCacheStore.isComplete(context, low.key))
            // 正在读取的旧版必须保留。改为仅作兜底后，高档完整且已验证即可回收旧版。
            AudioCacheStore.protectPlayingResource(checkNotNull(better.cacheResource).key, low.key)
            withTimeout(5_000) {
                while (AudioCacheStore.isComplete(context, low.key)) delay(20)
            }
            SourceResolver.clearCache()
            media.requests.clear()
            withPlaybackSettings(allowSwitch = false, quality = "flac") {
                val (hit, replay) = readSong()
                assertTrue(hit.fromCompleteCache)
                assertEquals("flac24bit", hit.quality)
                assertArrayEquals(bytes, replay)
                assertEquals("calls:2", upgradeCalls())
                assertTrue(media.requests.isEmpty())
            }
        }
    }

    @Test fun stalePlaybackLinkRefreshesTheSameFileAndItsCompletedCacheStillPlaysOffline() = runBlocking<Unit> {
        val chapter = chapterSong("stable-playback-link")
        val scriptId = installExpiringLink("expired-playback-link")
        TrackRegistry.register(UiTrack.fromOnline(chapter))
        val uri = TrackRegistry.songUri(chapter.audioUid)

        suspend fun readAudio() = withContext(Dispatchers.IO) {
            val data = AudioCacheStore.playbackDataSourceFactory(context).createDataSource()
            DataSourceInputStream(data, DataSpec(uri)).use { it.readBytes() }
        }

        try {
            withPlaybackSettings(allowSwitch = false, quality = "flac24bit") {
                val original = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = false)
                assertEquals("${media.url}/expired-playback-link.flac", original.url)
                val physical = AudioCacheStore.registerResolved(context, chapter.uid, "flac24bit", original)
                val bytes = readAudio()
                assertTrue(bytes.isNotEmpty())
                val current = checkNotNull(TrackRegistry.resolved(chapter.audioUid, uri))
                assertEquals(original.resourceId, current.resourceId)
                assertEquals(physical.key, current.cacheResource?.key)
                assertEquals("${media.url}/verified-fresh-playback-link.flac", current.cacheResource?.sourceUrl)
                assertFalse(SourceResolver.isRejected(original.resourceId))
                assertEquals(listOf("GET /expired-playback-link.flac", "GET /verified-fresh-playback-link.flac"),
                    media.requests.toList())

                store.setEnabled(scriptId, false)
                LxScriptPool.reload(context)
                // 分别核实当前缓存和仅凭磁盘索引重开的缓存，禁用音源后不应再访问网络。
                repeat(2) { pass ->
                    if (pass == 1) {
                        releaseAudioCacheFixture()
                        SourceResolver.clearCache()
                    }
                    assertArrayEquals(bytes, readAudio())
                    val cached = checkNotNull(TrackRegistry.resolved(chapter.audioUid, uri))
                    assertTrue(cached.fromCompleteCache)
                    assertEquals(physical.key, cached.cacheResource?.key)
                    assertEquals(original.resourceId, cached.resourceId)
                    assertEquals(2, media.requests.size)
                }
            }
        } finally {
            TrackRegistry.forget(listOf(chapter.audioUid))
        }
    }

    @Test fun slowSourceCandidateDoesNotPoisonActiveUrlCacheOrRejectCurrentResource() = runBlocking<Unit> {
        // 标记章节避免测试任何跨平台公网搜索；脚本返回回环服务上的合成音频。
        val chapter = OnlineSong(JSONObject(song.raw.toString()).put("isBookChapter", true))
        store.import("primary.js", source("verified-primary"))
        store.import("backup.js", source("verified-backup"))
        store.setEnabled("primary.js", true)
        val first = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true)
        val generation = SourceResolver.cacheGeneration
        val candidate = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.REBUFFER, excludedResources = setOf(first.resourceId))
        assertEquals("flac24bit", candidate.quality)
        assertTrue(candidate.resourceId.startsWith("lx:backup.js:"))
        assertFalse(SourceResolver.isRejected(first.resourceId))
        assertEquals(first, SourceResolver.peek(chapter, "flac24bit", allowSwitch = true))
        assertEquals(first, SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true))
        val firstSlot = PlaybackSlotKey(chapter.audioUid, TrackRegistry.songUri(chapter.audioUid).toString())
        val nextSlot = PlaybackSlotKey(chapter.audioUid, TrackRegistry.songUri(chapter.audioUid).toString())
        try {
            val slot = checkNotNull(TrackRegistry.slot(firstSlot))
            val playing = TrackRegistry.Resolution(first.quality, first.resourceId)
            val initial = TrackRegistry.createPeriodId()
            slot.beginPeriod(initial)
            slot.publish(initial, playing)
            assertTrue(slot.reselect(playing, TrackRegistry.NextSource.Alternative("flac24bit", candidate, generation)))
            assertEquals(first, SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true))
            val other = checkNotNull(TrackRegistry.slot(nextSlot))
            val period = TrackRegistry.createPeriodId()
            assertNull(other.beginPeriod(period))
            assertEquals(candidate, (slot.beginPeriod(period) as? TrackRegistry.NextSource.Alternative)?.source)
            assertNull(slot.beginPeriod(TrackRegistry.createPeriodId()))
        } finally {
            TrackRegistry.forgetSlots(setOf(firstSlot, nextSlot))
        }
    }

    @Test fun failedSlowSourceRecoveryDoesNotDowngradeOrDisableOriginal() = runBlocking<Unit> {
        val chapter = OnlineSong(JSONObject(song.raw.toString()).put("isBookChapter", true))
        store.import("primary.js", source("verified-primary"))
        store.import("backup.js", source("lower-backup", reportedQuality = "flac"))
        store.setEnabled("primary.js", true)
        val first = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true)
        val result = runCatching {
            SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
                purpose = SourceResolver.Purpose.REBUFFER, excludedResources = setOf(first.resourceId))
        }
        assertTrue(result.isFailure)
        assertFalse(SourceResolver.isRejected(first.resourceId))
        assertEquals(first, SourceResolver.peek(chapter, "flac24bit", allowSwitch = true))
    }

    @Test fun downloadReportedPrimaryDowngradeDoesNotBeatHighQualityBackup() = runBlocking<Unit> {
        val chapter = chapterSong("download-reported-downgrade")
        store.import("primary.js", source("primary", reportedQuality = "128k"))
        store.import("backup.js", source("backup"))
        store.setEnabled("primary.js", true)
        val result = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.DOWNLOAD)
        assertEquals("flac24bit", result.quality)
        assertTrue(result.resourceId.startsWith("lx:backup.js:"))
    }

    @Test fun downloadQualityChoiceDoesNotPollutePlaybackUrlResolution() = runBlocking<Unit> {
        val chapter = chapterSong("download-then-playback")
        store.import("primary.js", prioritySource("primary", "320k"))
        store.import("backup.js", prioritySource("backup", "flac24bit", responseDelay = 120))
        store.setEnabled("primary.js", true)

        val downloaded = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.DOWNLOAD)
        assertEquals("flac24bit", downloaded.quality)
        assertTrue(downloaded.resourceId.startsWith("lx:backup.js:"))

        // Intentionally keep resolver/script caches intact between purposes.
        assertNull("DOWNLOAD结果不能进入默认PLAYBACK peek缓存",
            SourceResolver.peek(chapter, "flac24bit", allowSwitch = true))
        val playback = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.PLAYBACK)
        assertEquals("flac24bit", playback.quality)
        assertEquals(downloaded.resourceId, playback.resourceId)
    }

    @Test fun playbackPrimaryHrResolutionIsSharedWithDownloadWithoutRefetch() = runBlocking<Unit> {
        val chapter = chapterSong("playback-hr-then-download")
        val primary = store.import("primary.js", prioritySource("primary", "flac24bit"))
        store.setEnabled(primary.id, true)

        val playback = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.PLAYBACK)
        assertEquals("flac24bit", playback.quality)
        assertTrue(playback.resourceId.startsWith("lx:${primary.id}:"))
        val callsAfterPlayback = LxScriptPool.resolve(context, primary.id, "kw", "musicUrl",
            JSONObject().put("type", "probe_count"), 1_000)

        val downloaded = SourceResolver.resolve(context, chapter, "flac24bit", allowSwitch = true,
            purpose = SourceResolver.Purpose.DOWNLOAD)

        assertEquals(playback.url, downloaded.url)
        assertEquals(playback.resourceId, downloaded.resourceId)
        val callsAfterDownload = LxScriptPool.resolve(context, primary.id, "kw", "musicUrl",
            JSONObject().put("type", "probe_count"), 1_000)
        assertEquals("满足请求档位的主源缓存应跨purpose共享，不重复请求", callsAfterPlayback, callsAfterDownload)
    }

    @Test fun verifiedQualitySurvivesCacheLookupAndDownloadExtractionWithoutRelabellingAnotherFile() = runBlocking<Unit> {
        val original = SourceResolver.Resolved("https://example.test/file-a.flac", "flac24bit", song, false, "lx:fixture:file-a")
        assertNull(AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(AudioCacheStore))
        val resource = AudioCacheStore.registerResolved(context, song.uid, "flac24bit", original)
        val cache = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }
            .get(AudioCacheStore) as SimpleCache
        val bytes = "synthetic cached audio bytes for metadata test".toByteArray()
        val hole = cache.startReadWrite(resource.key, 0, bytes.size.toLong())
        try {
            val file = cache.startFile(resource.key, 0, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
            cache.applyContentMetadataMutations(resource.key, ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, bytes.size.toLong())
            })
        } finally { cache.releaseHoleSpan(hole) }
        SourceResolver.confirmQuality(original.resourceId, "128k")
        AudioCacheStore.recordObservedQuality(context, original.resourceId, "128k")
        SourceResolver.clearCache() // 模拟解析层没有内存音质观察记录。
        val downloaded = AudioCacheStore.openForDownload(context, song, "128k", allowSwitch = false)
        downloaded.stream.use { assertArrayEquals(bytes, it.readBytes()) }
        assertTrue(downloaded.completeCacheHit)
        assertEquals("128k", downloaded.actualQuality)
        assertEquals(resource.key, downloaded.resourceKey)
        assertEquals("128k", SourceResolver.observedQuality(original.resourceId))

        val offlineExport = AudioCacheStore.openForDownload(disconnectedContext(), song, "flac24bit", allowSwitch = false)
        offlineExport.stream.use { assertArrayEquals(bytes, it.readBytes()) }
        assertTrue(offlineExport.completeCacheHit)
        assertEquals("128k", offlineExport.actualQuality)

        val other = original.copy(url = "https://example.test/file-b.flac", resourceId = "lx:fixture:file-b")
        val next = AudioCacheStore.registerResolved(context, song.uid, "flac24bit", other)
        assertNotEquals(resource.key, next.key)
        assertEquals("flac24bit", next.actualQuality)
        assertTrue(cache.getCachedSpans(next.key).isEmpty())
        SourceResolver.rejectResource(original.resourceId)
        assertNull(AudioCacheIndex(cache).find(song, "128k", online = true))
    }

    @Test fun cacheMissClearsOnlyItsStaleResolutionBeforeSlowFactoryResolve() = runBlocking<Unit> {
        val suffix = System.nanoTime().toString()
        val target = OnlineSong(JSONObject(song.raw.toString())
            .put("songmid", "factory-$suffix").put("name", "Factory Fixture").put("isBookChapter", true))
        val untouched = OnlineSong(JSONObject(song.raw.toString())
            .put("source", "tx").put("songmid", "untouched-$suffix"))
        val script = store.import("factory-slow-$suffix", source("factory-slow", responseDelay = 1800))
        val scriptId = script.id
        store.setEnabled(scriptId, true)
        LxScriptPool.reload(context)
        SourceResolver.clearCache()

        val cacheField = AudioCacheStore.javaClass.getDeclaredField("cache").apply { isAccessible = true }
        assertNull("factory fixture must start with an uninitialized AudioCacheStore cache", cacheField.get(AudioCacheStore))
        TrackRegistry.register(UiTrack.fromOnline(target))
        TrackRegistry.register(UiTrack.fromOnline(untouched))
        val targetUri = TrackRegistry.songUri(target.audioUid)
        val untouchedUri = TrackRegistry.songUri(untouched.audioUid)
        val targetSlot = checkNotNull(TrackRegistry.slot(target.audioUid, targetUri))
        val untouchedSlot = checkNotNull(TrackRegistry.slot(untouched.audioUid, untouchedUri))
        val untouchedResolution = TrackRegistry.Resolution("128k", "fixture:untouched", "128k", "fixture", fromCompleteCache = true)
        val initial = TrackRegistry.createPeriodId()
        targetSlot.beginPeriod(initial)
        untouchedSlot.beginPeriod(initial)
        targetSlot.publish(initial, TrackRegistry.Resolution("320k", "fixture:old-cache", "320k", "fixture", fromCompleteCache = true))
        untouchedSlot.publish(initial, untouchedResolution)
        val targetEvents = CopyOnWriteArrayList<TrackRegistry.Resolution?>()
        val targetCleared = CompletableDeferred<Unit>()
        val listener: (String) -> Unit = { uid ->
            if (uid == target.audioUid) {
                val resolution = TrackRegistry.resolved(uid, targetUri)
                targetEvents += resolution
                if (resolution == null) targetCleared.complete(Unit)
            }
        }
        TrackRegistry.onResolved(listener)
        val dataSource = MeloraDataSourceFactory(context,
            DataSource.Factory { ByteArrayDataSource("fixture stream".toByteArray()) }).createDataSource()
        val opening = async(Dispatchers.IO) {
            dataSource.open(DataSpec(targetUri))
        }
        try {
            withTimeout(1_000) { targetCleared.await() }
            delay(100)
            assertTrue("慢源解析仍在进行", opening.isActive)
            assertNull("缓存未命中后应先撤销旧来源", TrackRegistry.resolved(target.audioUid, targetUri))
            assertSame("清理目标 UID 不得影响其它 UID 的预加载来源", untouchedResolution,
                TrackRegistry.resolved(untouched.audioUid, untouchedUri))

            val openedLength = withTimeout(8_000) { opening.await() }
            assertTrue(openedLength > 0)
            val resolved = checkNotNull(TrackRegistry.resolved(target.audioUid, targetUri))
            assertFalse(resolved.fromCompleteCache)
            assertTrue(resolved.resourceId.orEmpty().startsWith("lx:$scriptId:"))
            assertEquals(listOf(null, resolved), targetEvents.toList())
        } finally {
            opening.cancelAndJoin()
            dataSource.close()
            TrackRegistry.removeResolvedListener(listener)
            TrackRegistry.clear()
            store.remove(scriptId)
            LxScriptPool.reload(context)
            SourceResolver.clearCache()
        }
    }

    @Test fun lateScriptPromiseCannotMasqueradeAsNextQualityResponse() {
        com.leyu.melora.playback.lx.LxScriptEngine(context).use { engine ->
            engine.load("""
                let count = 0;
                lx.on('request', ({info}) => new Promise(resolve => {
                    const wait = ++count === 1 ? 80 : 160;
                    setTimeout(() => resolve('https://example.test/' + info.type), wait);
                }));
            """.trimIndent(), "late-result.js")
            try {
                engine.request("kw", "musicUrl", JSONObject().put("type", "flac24bit"), 30)
                fail("first request must time out")
            } catch (_: IllegalStateException) { }
            assertEquals("https://example.test/flac",
                engine.request("kw", "musicUrl", JSONObject().put("type", "flac"), 800))
        }
    }

    private suspend fun prepareCandidateHealthSources() {
        store.import("candidate.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['flac24bit']}}});
            lx.on('request', ({info}) => '${media.url}/' + info.musicInfo.songmid + '-candidate.flac');
        """.trimIndent())
        store.import("backup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['flac24bit']}}});
            let stalls = 0;
            lx.on('request', ({info}) => {
                if (info.type === 'stall_count') return 'stalls:' + stalls;
                const songmid = info.musicInfo.songmid;
                const path = songmid === 'verified-recovery' ? 'page-backup' : 'verified';
                const url = '${media.url}/' + path + '-' + info.type + '.flac';
                if (songmid === 'verified-stalled-backup') {
                    stalls++;
                    return new Promise(resolve => setTimeout(() => resolve(url), 10_000));
                }
                return url;
            });
        """.trimIndent())
        store.setEnabled("candidate.js", true)
        assertEquals(2, LxScriptPool.reload(context))
    }

    private suspend fun preparePlaybackHealthSources(withBackup: Boolean) {
        store.import("feedback-primary.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['flac24bit']}}});
            let duplicateCount = 0;
            lx.on('request', ({info}) => {
                const songmid = info.musicInfo.songmid;
                if (songmid.startsWith('feedback-failure-')) throw new Error('temporary network failure');
                const suffix = songmid === 'verified-duplicate-occurrence' ? '-' + (++duplicateCount) : '';
                return '${media.url}/' + songmid + suffix + '.flac';
            });
        """.trimIndent())
        store.setEnabled("feedback-primary.js", true)
        if (withBackup) installPlaybackHealthBackup() else LxScriptPool.reload(context)
    }

    private suspend fun installPlaybackHealthBackup() {
        store.import("feedback-backup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['flac24bit']}}});
            lx.on('request', ({info}) => {
                if (info.musicInfo.songmid.startsWith('verified-slow-probe-')) {
                    throw Object.assign(new Error('no matching track'), {code: 'MUSIC_UNAVAILABLE'});
                }
                return '${media.url}/verified-backup.flac';
            });
        """.trimIndent())
        assertEquals(listOf("feedback-backup.js"), LxScriptPool.scriptsFor(context, "kw",
            scope = LxScriptPool.ScriptScope.DISABLED).map { it.first.id })
    }

    private fun installSlowChapterBackup() {
        store.import("backup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['320k']}}});
            lx.on('request', () => '${media.url}/chapter-slow-probe-backup.mp3');
        """.trimIndent())
    }

    private suspend fun recordPlaybackHealthFailure(index: Int) {
        val result = runCatching {
            SourceResolver.resolve(context, chapterSong("feedback-failure-$index"), "flac24bit", allowSwitch = false)
        }
        assertTrue("主源应发生第 $index 次解析失败：$result", result.exceptionOrNull() is IllegalStateException)
    }

    private suspend fun prefersHealthBackup(): Boolean =
        LxScriptPool.shouldPreferBackup(context, "kw") { "flac24bit" in it.qualitys }

    private suspend fun withPlaybackSettings(
        allowSwitch: Boolean,
        quality: String = "flac24bit",
        test: suspend () -> Unit,
    ) {
        val settings = mapOf(
            MeloraSettings.playQualityWifi to MeloraSettings.playQualityWifi.value,
            MeloraSettings.playQualityMobile to MeloraSettings.playQualityMobile.value,
        )
        val originalSwitch = MeloraSettings.autoSwitchSource.value
        settings.keys.forEach { it.value = quality }
        MeloraSettings.autoSwitchSource.value = allowSwitch
        try {
            test()
        } finally {
            settings.forEach { (setting, value) -> setting.value = value }
            MeloraSettings.autoSwitchSource.value = originalSwitch
        }
    }

    private suspend fun playAndObserveOutput(
        song: OnlineSong,
        onPrepared: suspend (TrackRegistry.Resolution) -> Unit,
    ) = withPreparedHealthPlayer(song, AudioCacheStore.playbackDataSourceFactory(context)) { fixture ->
        onPrepared(checkNotNull(TrackRegistry.resolved(song.audioUid, fixture.uri)))
        fixture.observeAudioOutput()
    }

    private suspend fun withPreparedHealthPlayer(
        song: OnlineSong,
        dataSource: DataSource.Factory,
        test: suspend (HealthPlayer) -> Unit,
    ) {
        val uri = TrackRegistry.songUri(song.audioUid)
        val renderers = PlaybackRenderersFactory(context, PcmEffectsAudioProcessor())
        val fixture = withContext(Dispatchers.Main) {
            val player = ExoPlayer.Builder(context, renderers)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource)).build()
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            player.volume = 0f
            HealthPlayer(player, AudioOutputMonitor(player, renderers.outputProbe), renderers.outputProbe, uri)
        }
        try {
            TrackRegistry.register(UiTrack.fromOnline(song))
            withContext(Dispatchers.Main) {
                val player = fixture.player
                player.setMediaItem(MediaItem.Builder().setMediaId(song.audioUid).setUri(uri).build())
                player.prepare()
                withTimeout(7_000L) {
                    while (player.playbackState != Player.STATE_READY) {
                        assertNull(player.playerError)
                        delay(50L)
                    }
                }
                assertFalse(player.isPlaying)
            }
            test(fixture)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                fixture.monitor.close()
                fixture.player.release()
            }
            TrackRegistry.forgetSlots(setOf(PlaybackSlotKey(song.audioUid, uri.toString())))
        }
    }

    private class HealthPlayer(
        val player: ExoPlayer,
        val monitor: AudioOutputMonitor,
        private val outputProbe: AudioOutputProbe,
        val uri: android.net.Uri,
    ) {
        suspend fun observeAudioOutput() = withContext(Dispatchers.Main) {
            player.play()
            withTimeout(8_000L) {
                var previous = outputProbe.snapshot
                var progressing = 0
                while (progressing < 5) {
                    // 先读上一轮已完成的采样，避免本轮异步消息抢先更新后下轮重复计数。
                    val output = outputProbe.snapshot
                    monitor.check()
                    assertNull(player.playerError)
                    progressing = if (player.isPlaying && output.generation == previous.generation &&
                        output.playedFrames > previous.playedFrames) progressing + 1 else 0
                    previous = output
                    if (progressing < 5) delay(500L)
                }
            }
        }
    }

    private fun candidateHealthSong(songmid: String) = OnlineSong(JSONObject(song.raw.toString())
        .put("songmid", songmid).put("interval", "00:12"))

    private suspend fun resolveMasterWithBackup(backup: String, delayMs: Int): SourceResolver.Resolved {
        store.import("primary.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['master', 'flac24bit']}}});
            lx.on('request', ({info}) => ({
                type: info.type,
                url: '${media.url}/' + (info.type === 'master' ? 'verified-16-master' : 'verified-hr') + '.flac'
            }));
        """.trimIndent())
        store.import("backup.js", """
            lx.send('inited', {sources: {kw: {actions: ['musicUrl'], qualitys: ['master']}}});
            lx.on('request', () => new Promise(resolve => setTimeout(() =>
                resolve({type: 'master', url: '${media.url}/$backup.flac'}), $delayMs)));
        """.trimIndent())
        store.setEnabled("primary.js", true)
        LxScriptPool.reload(context)
        val track = OnlineSong(JSONObject(song.raw.toString()).put("singer", ""))
        return withTimeout(3_500L) { SourceResolver.resolve(context, track, "master", allowSwitch = true) }
    }

    private suspend fun prepareVerifiedLosslessPrimary(backupScript: String): OnlineSong {
        store.import("primary.js", source("verified-16", reportedQuality = "flac24bit"))
        store.import("backup.js", backupScript)
        store.setEnabled("primary.js", true)
        LxScriptPool.reload(context)
        // 普通歌曲进入候选比较。没有歌手，跨平台匹配不会访问目录。
        return OnlineSong(JSONObject(song.raw.toString()).put("singer", ""))
    }

    private suspend fun resolveWithHealthyBackup(songmid: String, excludedResources: Set<String> = emptySet()) {
        val result = SourceResolver.resolve(context, candidateHealthSong(songmid), "flac24bit",
            allowSwitch = true, excludedResources = excludedResources)
        assertEquals("${media.url}/verified-flac24bit.flac", result.url)
        assertEquals("flac24bit", result.effectiveQuality)
    }

    private suspend fun requestHealthCandidate() = LxScriptPool.race(
        context, "kw", LxScriptPool.ScriptScope.ALL, 2_000,
        request = { script, _ ->
            val info = JSONObject().put("type", "flac24bit")
                .put("musicInfo", candidateHealthSong("verified-health-check").raw)
            LxScriptPool.ScriptRequest("flac24bit", script.id, "kw", "musicUrl", info, 1_000)
        },
        // 同档备用源可调度。只观察候选是否获准请求，避免在检查时更新健康状态。
        accept = { if (it.scriptId == "candidate.js") CandidateVerdict.Accepted(it) else CandidateVerdict.Skipped },
    )

    private fun source(name: String, initDelay: Int = 0, responseDelay: Int = 0, reportedQuality: String? = null, urlOnly: Boolean = false, platform: String = "kw"): String = """
        // @name $name
        // @version 1
        const initialize = () => lx.send('inited', {sources: {$platform: {
            name: 'fixture', actions: ['musicUrl'], qualitys: ['flac24bit', 'flac', '320k', '128k']
        }}});
        if ($initDelay > 0) setTimeout(initialize, $initDelay); else initialize();
        lx.on('request', ({info}) => new Promise(resolve => {
            const result = {url: '${media.url}/$name-' + info.type + '.flac',
                type: ${reportedQuality?.let(JSONObject::quote) ?: "info.type"}};
            const payload = $urlOnly ? result.url : result;
            if ($responseDelay > 0) setTimeout(() => resolve(payload), $responseDelay); else resolve(payload);
        }));
    """.trimIndent()

    private fun prioritySource(
        name: String,
        reportedQuality: String,
        responseDelay: Int = 0,
        unavailable: Boolean = false,
    ): String = """
        // @name $name
        // @version 1
        lx.send('inited', {sources: {kw: {
            name: 'fixture', actions: ['musicUrl'], qualitys: ['flac24bit', 'flac', '320k', '128k']
        }}});
        let musicUrlCalls = 0;
        lx.on('request', ({info}) => {
            if (info.type === 'probe_count') return 'calls:' + musicUrlCalls;
            musicUrlCalls++;
            const result = ${if (unavailable) "null" else "{url: '${media.url}/$name-' + info.type + '.flac', type: ${JSONObject.quote(reportedQuality)}}"};
            if ($responseDelay > 0) return new Promise(resolve => setTimeout(() => resolve(result), $responseDelay));
            return Promise.resolve(result);
        });
    """.trimIndent()

    private fun chapterSong(songmid: String) = OnlineSong(JSONObject(song.raw.toString())
        .put("songmid", songmid).put("isBookChapter", true))

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = File(base.cacheDir, "isolated-resolution-tests").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply { parentFile?.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?) =
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, errorHandler: android.database.DatabaseErrorHandler?) =
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences("isolated-resolution-tests.$name", mode)
    }
}
