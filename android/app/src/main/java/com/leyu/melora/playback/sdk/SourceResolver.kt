package com.leyu.melora.playback.sdk

import android.content.Context
import android.util.Log
import com.leyu.melora.BuildConfig
import com.leyu.melora.playback.AudioCacheStore
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricParser
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackCandidateProbe
import com.leyu.melora.playback.isPreviewDuration
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.LxScriptPool.CandidateVerdict
import com.leyu.melora.playback.sdk.LxScriptPool.ScriptScope
import com.leyu.melora.playback.sha256Hex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/**
 * 播放解析链路。
 *
 * 1. 在线音频只由用户导入并启用的脚本解析；目录、封面和歌词不依赖音频源；
 * 2. 自动换源开启时才回退到未开启的备用源，并跨平台检索同曲解析；
 * 3. 歌词与封面由内置目录模块提供（音源脚本只负责播放解析）。
 */
object SourceResolver {
    private const val MASTER_QUALITY = "master"
    private val HI_RES_QUALITIES = listOf("flac24bit", "hires", "flac32bit", MASTER_QUALITY)

    // 质量从高到低；用户偏好决定起始档位，失败时按既定阶梯降级以优先保证可播放。
    private val QUALITY_ORDER = listOf(
        MASTER_QUALITY, "atmos_plus", "atmos", "hires", "flac24bit", "flac", "wav", "ape", "320k", "192k", "128k",
    )
    // 本地媒体歌曲的 source；联网取封面/歌词前先按标题/歌手搜出真实在线条目
    private const val LOCAL_SOURCE = "local"
    private const val LOCAL_MATCH_SOURCE = "kw"
    private const val LOCAL_MATCH_CACHE = "local:"

    enum class MediaEvidence { UNCHECKED, RESPONDED, AUDIO, QUALITY }

    data class Resolved(
        val url: String,
        val quality: String,
        val song: OnlineSong,
        val switched: Boolean,
        // 实际文件身份，不是歌曲ID；用于隔离不同解析后端、编码与资源的缓存分片。
        val resourceId: String,
        // 调度来源，不是音质证明；用于共享满足目标档位的主源 URL，隔离备用选优结果。
        val fromPrimary: Boolean = false,
        // 脚本母带档与解码器测得的音频规格分别保存。
        val sourceQuality: String? = null,
        internal val playbackConfirmation: LxScriptPool.PlaybackConfirmation? = null,
        internal val evidence: MediaEvidence = MediaEvidence.UNCHECKED,
        internal val upgradeTimedOut: Boolean = false,
    ) {
        internal val effectiveQuality: String get() = SourceResolver.effectiveQuality(quality, sourceQuality)
    }

    enum class Purpose { PLAYBACK, DOWNLOAD, REBUFFER }

    internal data class ResolveKey(
        val songUid: String,
        val preferredQuality: String,
        val allowSwitch: Boolean,
        // 播放有交互时限，下载可等待更久；仅满足目标档位的主源结果跨用途共享。
        val playback: Boolean = true,
        val bookChapter: Boolean = false,
    )

    private data class InFlightKey(
        val resolveKey: ResolveKey,
        val refresh: Boolean,
        val purpose: Purpose,
        val rejected: Set<String>,
        val rejectedUrls: Set<String>,
        val requiredResourceId: String?,
        val upgradeFrom: String?,
    ) {
        fun improvesCache(result: Resolved): Boolean {
            val baseline = upgradeFrom ?: return true
            val measured = observedQuality(result.resourceId)
                ?: result.quality.takeIf { result.evidence == MediaEvidence.QUALITY } ?: return false
            return improvesQuality(effectiveQuality(measured, result.sourceQuality), baseline)
        }

        fun accepts(result: Resolved): Boolean =
            (requiredResourceId == null || result.resourceId == requiredResourceId) &&
                result.resourceId !in rejected && result.url !in rejectedUrls && !isRejected(result.resourceId)
    }

    private data class CachedUrl(val resolved: Resolved, val expireAt: Long)

    internal const val LYRIC_LOOKUP_PREFIX = "lyric:lookup:"
    private val cacheLock = Any()
    // 播放地址缓存：按歌曲、目标音质与换源策略隔离，避免播放与下载相互污染。
    private val urlCache = object : LinkedHashMap<ResolveKey, CachedUrl>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<ResolveKey, CachedUrl>?) = size > 256
    }
    private val failedResources = mutableMapOf<String, Long>()
    private val observedQualities = linkedMapOf<String, String>()
    // 在应用级作用域合并同参数请求：调用方取消只停止等待，不会毒化其他播放/预取调用方。
    private val inFlight = SingleFlight<InFlightKey, Resolved>(CoroutineScope(SupervisorJob() + Dispatchers.IO), cacheLock)

    private const val URL_TTL_MS = 25 * 60 * 1000L
    private const val BOOK_URL_TTL_MS = 8 * 60 * 1000L
    private const val ALT_TTL_MS = 30 * 60 * 1000L
    private const val MATCH_CACHE_PREFIX = "resolver:matches:"
    private const val ALT_SEARCH_REQUEST_TIMEOUT_MS = 20_000L
    private const val ALT_SEARCH_TOTAL_BUDGET_MS = 35_000L
    private const val LOCAL_INFO_PLATFORM_WAIT_MS = 6_000L
    private const val LOCAL_INFO_TOTAL_BUDGET_MS = 20_000L
    private val localInfoSearchSlots = Semaphore(2)
    private const val PLAYBACK_TIER_BUDGET_MS = 6_000L
    private const val PLAYBACK_TOTAL_BUDGET_MS = 12_000L
    // 已有可播放的整曲时，升级不能占用普通首播的全部等待时间。
    private const val UPGRADE_BUDGET_MS = 2_500L
    private const val DOWNLOAD_TIER_BUDGET_MS = 20_000L
    private const val SOURCE_REQUEST_TIMEOUT_MS = 4_500L
    private const val BACKUP_START_DELAY_MS = 600L
    private const val PRIMARY_PROBE_GRACE_MS = 250L
    private const val LOSSLESS_UPGRADE_WAIT_MS = 1_000L
    private const val CHAPTER_UPGRADE_WAIT_MS = 1_200L
    private const val ALTERNATIVE_START_DELAY_MS = 1_200L
    private const val PLAYBACK_MATCH_TIMEOUT_MS = 3_000L
    private const val DEGRADED_URL_TTL_MS = 45_000L
    private const val FAILED_RESOURCE_TTL_MS = 5 * 60_000L

    internal val cacheGeneration: Long get() = inFlight.currentGeneration()

    fun clearCache(sourcesChanged: Boolean = false) {
        if (sourcesChanged) MeloraSettings.sourcesChanged()
        synchronized(cacheLock) {
            // 先推进统一代次并撤销旧 flight，再清理缓存；取消竞态完成也不得回填。
            inFlight.fence()
            urlCache.clear()
            failedResources.clear()
            observedQualities.clear()
            OnlineCache.clear(MATCH_CACHE_PREFIX)
        }
    }

    /** 解码后的规格只纠正同一物理资源，不能据此改写其它音源/URL的档位。 */
    fun confirmQuality(resourceId: String, quality: String) = synchronized(cacheLock) {
        observedQualities[resourceId] = quality
        while (observedQualities.size > 256) observedQualities.remove(observedQualities.keys.first())
        urlCache.replaceAll { _, cached ->
            if (cached.resolved.resourceId != resourceId) return@replaceAll cached
            val measured = cached.resolved.copy(quality = quality)
            cached.copy(
                resolved = measured,
                expireAt = if (cached.resolved.effectiveQuality == measured.effectiveQuality) cached.expireAt
                    else minOf(cached.expireAt, System.currentTimeMillis() + DEGRADED_URL_TTL_MS),
            )
        }
    }

    fun observedQuality(resourceId: String?): String? = synchronized(cacheLock) { observedQualities[resourceId] }

    /** 只隔离实际失败的物理资源；完整缓存与网络重解析共用，不封禁曲目或平台。 */
    fun rejectResource(resourceId: String) = synchronized(cacheLock) {
        failedResources[resourceId] = System.currentTimeMillis() + FAILED_RESOURCE_TTL_MS
        urlCache.entries.removeAll { it.value.resolved.resourceId == resourceId }
    }

    internal fun invalidateUrl(url: String) {
        synchronized(cacheLock) { urlCache.values.removeAll { it.resolved.url == url } }
    }

    fun isRejected(resourceId: String?): Boolean = synchronized(cacheLock) {
        val until = failedResources[resourceId] ?: return@synchronized false
        if (until > System.currentTimeMillis()) true else {
            failedResources.remove(resourceId)
            false
        }
    }

    private fun rejectedResources(): Set<String> = synchronized(cacheLock) {
        val now = System.currentTimeMillis()
        failedResources.entries.removeAll { it.value <= now }
        failedResources.keys.toSet()
    }

    /** 命中缓存则立即返回（非挂起），供预取判重与点击前的快速检查。 */
    fun peek(song: OnlineSong, preferredQuality: String, allowSwitch: Boolean = true): Resolved? =
        peek(ResolveKey(song.audioUid, normalizedQuality(preferredQuality), allowSwitch, bookChapter = song.isBookChapter))

    private fun peek(key: ResolveKey): Resolved? {
        synchronized(cacheLock) {
            val entry = urlCache[key] ?: return null
            if (entry.expireAt <= System.currentTimeMillis()) {
                urlCache.remove(key, entry)
                return null
            }
            return entry.resolved
        }
    }

    private fun cache(key: ResolveKey, resolved: Resolved, generation: Long): Boolean {
        synchronized(cacheLock) {
            if (generation != inFlight.currentGeneration() || isRejected(resolved.resourceId)) return false
            val measured = observedQualities[resolved.resourceId]?.let { resolved.copy(quality = it) } ?: resolved
            val sameTier = sameQualityTier(key.preferredQuality, measured.effectiveQuality)
            val ttlMs = when {
                !sameTier -> DEGRADED_URL_TTL_MS
                measured.song.isBookChapter -> BOOK_URL_TTL_MS
                else -> URL_TTL_MS
            }
            val now = System.currentTimeMillis()
            urlCache.entries.removeAll { it.value.expireAt <= now }
            val expireAt = now + ttlMs
            // 下载在实际传输前可以返回未验证地址；只有当前地址已验证才能供首播复用。
            val keys = if (measured.fromPrimary && sameTier && (key.playback || measured.evidence == MediaEvidence.QUALITY))
                listOf(key, key.copy(playback = !key.playback)) else listOf(key)
            for (target in keys) {
                urlCache[target] = CachedUrl(measured, expireAt)
                if (measured.song.audioUid != target.songUid) {
                    urlCache[target.copy(songUid = measured.song.audioUid)] = CachedUrl(measured.copy(switched = false), expireAt)
                }
            }
            return true
        }
    }

    suspend fun resolve(
        context: Context,
        song: OnlineSong,
        preferredQuality: String,
        allowSwitch: Boolean = true,
        isRefresh: Boolean = false,
        purpose: Purpose = Purpose.PLAYBACK,
        excludedResources: Set<String> = emptySet(),
        excludedUrls: Set<String> = emptySet(),
        requiredResourceId: String? = null,
        upgradeFrom: String? = null,
    ): Resolved {
        // 传输失败的地址只在本次解析中排除。刷新当前播放文件时要求保持物理身份。
        val rejectedUrls = excludedUrls.toSet()
        while (true) {
            // 完整缓存/本地文件在播放器与下载器的上游已处理；这里只允许启用源解析新的网络资源。
            check(LxScriptPool.hasEnabledScripts(context)) { NO_SOURCE_MESSAGE }
            val generation = inFlight.currentGeneration()
            val targetQuality = if (purpose == Purpose.REBUFFER) preferredQuality.trim().lowercase(Locale.ROOT)
                else normalizedQuality(preferredQuality)
            val key = ResolveKey(song.audioUid, targetQuality, allowSwitch, purpose == Purpose.PLAYBACK, song.isBookChapter)
            // 慢源只在本次恢复中排除，不污染下载、缓存或全局失败名单。
            val rejected = rejectedResources() + excludedResources
            val request = InFlightKey(key, isRefresh, purpose, rejected, rejectedUrls, requiredResourceId, upgradeFrom)
            val resolved = try {
                // 缓存命中与加入共享请求必须在同一把锁内决定，避免预取恰好结束时再次解析。
                inFlight.run(request, generation, cacheHit = {
                    if (isRefresh || purpose == Purpose.REBUFFER) null else peek(key)?.takeIf {
                        request.accepts(it) && request.improvesCache(it) &&
                            (purpose == Purpose.PLAYBACK || sameQualityTier(key.preferredQuality, it.effectiveQuality))
                    }
                }) {
                    resolveAndCache(context.applicationContext, song, request, generation)
                }
            } catch (_: FlightFencedException) {
                // 仅重建被 clearCache() 主动撤销的旧代次；普通调用方取消不进入此分支。
                currentCoroutineContext().ensureActive()
                continue
            }
            if (generation != inFlight.currentGeneration() || isRejected(resolved.resourceId)) continue
            if (!request.improvesCache(resolved)) {
                throw if (resolved.upgradeTimedOut) UpgradeTimedOut() else PlaybackUnavailable()
            }
            return observedQuality(resolved.resourceId)?.let { resolved.copy(quality = it) } ?: resolved
        }
    }

    private suspend fun resolveAndCache(
        context: Context,
        song: OnlineSong,
        request: InFlightKey,
        generation: Long,
    ): Resolved {
        val key = request.resolveKey
        val purpose = request.purpose
        val upgrading = request.upgradeFrom != null && purpose == Purpose.PLAYBACK
        val playbackBudget = if (upgrading) UPGRADE_BUDGET_MS else PLAYBACK_TOTAL_BUDGET_MS
        val startedAt = System.nanoTime()
        val resolved = supervisorScope {
            // 匹配任务跨音质档复用，按需启动；一个慢平台不再阻塞其它平台的有效候选。
            val resolutionAttempt = LxScriptPool.ResolutionAttempt()
            val matches = if (key.allowSwitch && !song.isBookChapter) {
                PlatformSource.musicIds.filterNot { it == song.source }.associateWith { source ->
                    async(start = CoroutineStart.LAZY) {
                        findMatchedSongs(song, source, PLAYBACK_MATCH_TIMEOUT_MS) { keyword ->
                            OnlineRepository.search(context, source, keyword, limit = 25,
                                background = purpose != Purpose.PLAYBACK,
                                timeoutMs = PLAYBACK_MATCH_TIMEOUT_MS).entries
                        }
                    }
                }
            } else emptyMap()
            val otherPlatforms = matches.keys.toList()
            val alternativeSlots = Semaphore(2)
            val competingSources = async(start = CoroutineStart.LAZY) {
                LxScriptPool.hasMultipleScripts(context, key.allowSwitch) ||
                    (otherPlatforms.isNotEmpty() && LxScriptPool.audioSearchPlatforms(context, otherPlatforms).isNotEmpty())
            }
            val rankChapterCandidates = song.isBookChapter && key.allowSwitch && purpose == Purpose.PLAYBACK &&
                competingSources.await()
            val musicStart = purpose == Purpose.PLAYBACK && !song.isBookChapter && !upgrading &&
                !request.refresh && request.requiredResourceId == null
            val losslessReady = if (musicStart && qualityRank(key.preferredQuality) > qualityRank("flac"))
                CompletableDeferred<Unit>() else null
            val playable = if (rankChapterCandidates && key.preferredQuality == "320k")
                CompletableDeferred<Unit>() else losslessReady
            val primaryProbes = AtomicInteger()
            val probes = ConcurrentHashMap<String, Deferred<PlaybackCandidateProbe?>>()
            val candidates = ConcurrentLinkedQueue<Resolved>()
            val priority = compareBy<Resolved> { if (rankChapterCandidates) it.evidence else MediaEvidence.UNCHECKED }
                .thenBy { qualityRank(it.effectiveQuality) }
                .thenBy { if (rankChapterCandidates) it.quality.removeSuffix("k").toIntOrNull() ?: 0 else 0 }
                .thenBy { it.fromPrimary }
            fun candidate(quality: String, minimum: MediaEvidence) = candidates.asSequence()
                .filter { it.evidence >= minimum && request.accepts(it) && meetsTier(quality, it, purpose) }
                .maxWithOrNull(priority)
            val tierEvidence = if (rankChapterCandidates || purpose == Purpose.REBUFFER) MediaEvidence.QUALITY else MediaEvidence.UNCHECKED
            fun verifiedLossless() = if (losslessReady?.isCompleted == true)
                candidate("flac", MediaEvidence.QUALITY) else null

            fun keepCandidate(actual: Resolved) {
                candidates.add(actual)
                if (rankChapterCandidates && actual.evidence >= MediaEvidence.AUDIO) playable?.complete(Unit)
                if (losslessReady != null && actual.evidence == MediaEvidence.QUALITY &&
                    qualitySatisfies("flac", actual.effectiveQuality)) losslessReady.complete(Unit)
            }

            suspend fun probe(url: String, primary: Boolean): PlaybackCandidateProbe? {
                val pending = probes.computeIfAbsent(url) {
                    async(start = CoroutineStart.LAZY) {
                        // 下载器在真实传输时处理失效链接并限制重试次数。
                        AudioCacheStore.probePlaybackCandidate(it, verifyAvailability = purpose != Purpose.DOWNLOAD)
                    }
                }
                if (!primary || !musicStart || !key.allowSwitch) return pending.await()
                primaryProbes.incrementAndGet()
                return try { pending.await() } finally { primaryProbes.decrementAndGet() }
            }

            suspend fun accept(result: Resolved, quality: String, scope: ScriptScope): CandidateVerdict<Resolved> {
                if (!request.accepts(result)) return CandidateVerdict.Skipped
                // 已实测的同一低档文件无需再发前缀请求，陌生资源必须实测后才能取代整曲。
                if (request.upgradeFrom != null && observedQuality(result.resourceId) != null &&
                    !request.improvesCache(result)) return CandidateVerdict.Skipped
                val verify = request.upgradeFrom != null || purpose == Purpose.REBUFFER || competingSources.await()
                val primary = scope == ScriptScope.ENABLED
                val checked = result.checkedCandidate(song, primary, if (verify) probe(result.url, primary) else null)
                if (checked !is CandidateVerdict.Accepted) return checked
                val actual = checked.value
                if (!request.improvesCache(actual)) {
                    return if (checked.verified) CandidateVerdict.Healthy else CandidateVerdict.Skipped
                }
                // 已有实测无损时，只有实测达标才能抢先结束本档。单个源探测失败仍可交给播放器。
                if (actual.evidence >= tierEvidence && meetsTier(quality, actual, purpose) &&
                    (actual.evidence == MediaEvidence.QUALITY || verifiedLossless() == null)) return checked
                if (purpose != Purpose.REBUFFER && qualityRank(actual.effectiveQuality) >= 0) {
                    keepCandidate(actual)
                }
                return if (checked.verified) CandidateVerdict.Healthy else CandidateVerdict.Skipped
            }
            val requestTimeout = if (purpose == Purpose.DOWNLOAD) 8_000L else SOURCE_REQUEST_TIMEOUT_MS
            val tierBudget = if (purpose == Purpose.DOWNLOAD) DOWNLOAD_TIER_BUDGET_MS else PLAYBACK_TIER_BUDGET_MS
            val allowMasterAlias = key.preferredQuality != MASTER_QUALITY
            suspend fun scripts(candidate: OnlineSong, scope: ScriptScope, quality: String): Resolved? =
                resolveOnScripts(
                    context, candidate, quality, scope, requestTimeout, tierBudget, resolutionAttempt,
                    allowMasterAlias = allowMasterAlias,
                ) { accept(it, quality, scope) }
            // 本平台母带不可用或实测只有普通无损时，让主源 HR 与剩余母带候选共享等待窗口。
            // 提前拿到的 HR 只进入候选池，不能抢先结束母带搜索。正常降档复用同一次请求。
            val primaryHiRes = if (losslessReady != null && key.preferredQuality == MASTER_QUALITY)
                async(start = CoroutineStart.LAZY) {
                    attempt { scripts(song, ScriptScope.ENABLED, "flac24bit") }?.also(::keepCandidate)
                } else null
            fun startHiResFallback() {
                if (primaryHiRes != null && candidate("flac24bit", MediaEvidence.QUALITY) == null)
                    primaryHiRes.start()
            }
            suspend fun samePlatform(quality: String, deadlineNanos: Long): Resolved? {
                suspend fun primary(): Resolved? {
                    if (quality != "flac24bit" || primaryHiRes == null) return scripts(song, ScriptScope.ENABLED, quality)
                    return try { primaryHiRes.await() } finally { primaryHiRes.cancel() }
                }
                if (!key.allowSwitch) return primary()
                val preferBackup = LxScriptPool.shouldPreferBackup(context, song.source) {
                    selectQuality(quality, it.qualitys, allowMasterAlias) != null
                }
                if (preferBackup) {
                    // 健康备用先试；在本档结束前留出一次原主源恢复的机会。
                    val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                    val reserveMs = minOf(ALTERNATIVE_START_DELAY_MS, remainingMs / 2)
                    return preferFirst(remainingMs - reserveMs,
                        primary = { scripts(song, ScriptScope.DISABLED, quality) },
                        fallback = { primary() })
                }
                return preferFirst(BACKUP_START_DELAY_MS,
                    primaryProbing = { primaryProbes.get() > 0 },
                    fallbackReady = losslessReady,
                    primary = { primary() },
                    fallback = { scripts(song, ScriptScope.DISABLED, quality) })
            }
            suspend fun chain(): Resolved = resolveTiers(key.preferredQuality, purpose,
                playbackDeadlineNanos = startedAt + playbackBudget * 1_000_000L,
                upgradeFrom = request.upgradeFrom,
            ) { quality, deadlineNanos ->
                val minimum = if (verifiedLossless() != null) MediaEvidence.QUALITY else tierEvidence
                candidate(quality, minimum)?.let { return@resolveTiers it }
                if (matches.isEmpty()) return@resolveTiers samePlatform(quality, deadlineNanos)
                val firstPlaybackTier = purpose == Purpose.PLAYBACK && quality == key.preferredQuality
                val tierStart = System.nanoTime()
                preferFirst(
                    delayMs = when {
                        firstPlaybackTier -> BACKUP_START_DELAY_MS
                        purpose == Purpose.PLAYBACK -> 0L
                        else -> ALTERNATIVE_START_DELAY_MS
                    },
                    primaryProbing = { primaryProbes.get() > 0 },
                    fallbackReady = losslessReady,
                    primary = {
                        val result = samePlatform(quality, deadlineNanos)
                        if (result == null && quality == MASTER_QUALITY) startHiResFallback()
                        result
                    },
                    fallback = { awaitOriginal ->
                        val platforms = LxScriptPool.audioSearchPlatforms(context, otherPlatforms) {
                            (!upgrading && quality != MASTER_QUALITY) ||
                                selectQuality(quality, it.qualitys, allowMasterAlias) != null
                        }
                        val useCachedMatches = firstPlaybackTier && song.canMatchAlternatives()
                        firstSuccessful(platforms) { platform ->
                            val cached = if (useCachedMatches) OnlineCache.get<List<OnlineSong>>(
                                matchingCacheKey(song, platform, generation = generation), ALT_TTL_MS,
                            ) else null
                            // 普通首播继续等待原平台。短时升档从同档备用启动时就可查新目录。
                            if (firstPlaybackTier && cached == null) {
                                val searchDelay = if (upgrading) BACKUP_START_DELAY_MS else ALTERNATIVE_START_DELAY_MS
                                val remainingMs = searchDelay - (System.nanoTime() - tierStart) / 1_000_000L
                                if (withTimeoutOrNull(remainingMs) { awaitOriginal() } == true) return@firstSuccessful null
                            }
                            (cached ?: matches.getValue(platform).await()).take(3).firstNotNullOfOrNull { matched ->
                                alternativeSlots.withPermit { scripts(matched, ScriptScope.ALL, quality) }
                            }
                        }
                    })
            }
            try {
                if (upgrading) {
                    try {
                        withTimeoutOrNull(playbackBudget) { chain() } ?: throw UpgradeTimedOut()
                    } catch (timeout: UpgradeTimedOut) {
                        candidate("128k", tierEvidence)?.copy(upgradeTimedOut = true) ?: throw timeout
                    } catch (unavailable: PlaybackUnavailable) {
                        candidate("128k", tierEvidence) ?: throw unavailable
                    }
                } else if (purpose == Purpose.PLAYBACK) {
                    val selected = withTimeoutOrNull(playbackBudget) {
                        if (playable == null) return@withTimeoutOrNull attempt { chain() }
                        val search = async { attempt { chain() } }
                        try {
                            select {
                                search.onAwait { it }
                                // 从首次确认可用候选开始计时。后续候选不能反复延长等待。
                                playable.onAwait {
                                    startHiResFallback()
                                    val waitMs = if (losslessReady != null) LOSSLESS_UPGRADE_WAIT_MS else CHAPTER_UPGRADE_WAIT_MS
                                    withTimeoutOrNull(waitMs) { search.await() }
                                        ?: (if (losslessReady != null) verifiedLossless() else candidate("128k", MediaEvidence.AUDIO))
                                        ?: search.await()
                                }
                            }
                        } finally { search.cancel() }
                    }
                    // 两个源可在同一时刻完成，最终交接时再核对一次实测结果。
                    selected?.takeIf { it.evidence == MediaEvidence.QUALITY } ?: verifiedLossless()
                        ?: selected ?: candidate("128k", MediaEvidence.UNCHECKED)
                        ?: throw PlaybackUnavailable()
                } else chain()
            } finally {
                primaryHiRes?.cancel()
                probes.values.forEach { it.cancel() }
                competingSources.cancel()
                matches.values.forEach { it.cancel() }
            }
        }
        // 重缓冲只把候选交给当前槽的下一次播放。地址刷新可复用同一文件的新地址。
        if (purpose != Purpose.REBUFFER) cache(key, resolved, generation)
        if (BuildConfig.DEBUG) Log.d("SourceResolver", "解析完成 ${song.source}: ${key.preferredQuality} → ${resolved.effectiveQuality}, ${(System.nanoTime() - startedAt) / 1_000_000}ms")
        return resolved
    }

    internal class PlaybackUnavailable : IllegalStateException("各档播放音质均不可用，请检查网络或音源")
    internal class UpgradeTimedOut : IOException("更高音质解析超时")
    internal class DownloadUnavailable(message: String) : IllegalStateException(message)

    /** 共用音质阶梯。播放在预算内给后续档位留出时间；下载与补齐保留逐档完整尝试。 */
    internal suspend fun resolveTiers(
        preferredQuality: String,
        purpose: Purpose,
        tierBudgetMs: Long = if (purpose == Purpose.DOWNLOAD) DOWNLOAD_TIER_BUDGET_MS else PLAYBACK_TIER_BUDGET_MS,
        playbackDeadlineNanos: Long = System.nanoTime() + PLAYBACK_TOTAL_BUDGET_MS * 1_000_000L,
        upgradeFrom: String? = null,
        resolve: suspend (quality: String, tierDeadlineNanos: Long) -> Resolved?,
    ): Resolved {
        val qualities = if (purpose == Purpose.REBUFFER) listOf(preferredQuality.trim().lowercase(Locale.ROOT))
            else qualityAttempts(preferredQuality).filter { upgradeFrom == null || improvesQuality(it, upgradeFrom) }
        val upgrading = upgradeFrom != null && purpose == Purpose.PLAYBACK
        var timedOut = false
        for ((index, quality) in qualities.withIndex()) {
            val budget = if (purpose == Purpose.PLAYBACK) {
                val remaining = (playbackDeadlineNanos - System.nanoTime()) / 1_000_000L
                if (remaining <= 0L) {
                    timedOut = true
                    break
                }
                val tiersLeft = qualities.size - index
                val weight = if (index == 0 || tiersLeft == 1) 2 else 1
                val weightsLeft = tiersLeft + 1 + (if (index == 0 && tiersLeft > 1) 1 else 0)
                // 已有整曲可回退，首选档留 80% 供解析与探测，余下时间仍可尝试其他升档。
                val share = if (upgrading && index == 0 && tiersLeft > 1) remaining * 4 / 5
                    else remaining * weight / weightsLeft
                minOf(tierBudgetMs, share)
            } else if (index == 0) tierBudgetMs else minOf(tierBudgetMs, 12_000L)
            val tierDeadlineNanos = System.nanoTime() + budget * 1_000_000L
            var result: Resolved? = null
            val completed = withTimeoutOrNull(budget) {
                result = attempt { resolve(quality, tierDeadlineNanos) }
                true
            }
            if (completed == null) {
                timedOut = true
                continue
            }
            result?.takeIf { meetsTier(quality, it, purpose) }?.let {
                return if (upgrading && timedOut && !qualitySatisfies(preferredQuality, it.effectiveQuality))
                    it.copy(upgradeTimedOut = true) else it
            }
        }
        if (purpose == Purpose.REBUFFER) throw IllegalStateException("同音质备用资源不可用")
        if (purpose == Purpose.DOWNLOAD) throw DownloadUnavailable("各档下载音质均不可用，请检查网络或音源")
        if (upgrading && timedOut) throw UpgradeTimedOut()
        throw PlaybackUnavailable()
    }

    internal fun qualityAttempts(preferred: String): List<String> {
        val normalized = normalizedQuality(preferred)
        val qualities = linkedSetOf(normalized)
        if (normalized == MASTER_QUALITY) qualities.add("flac24bit")
        if (QUALITY_ORDER.indexOf(normalized) < QUALITY_ORDER.indexOf("flac")) qualities.add("flac")
        if (QUALITY_ORDER.indexOf(normalized) <= QUALITY_ORDER.indexOf("320k")) qualities.add("320k")
        qualities.add("128k")
        return qualities.toList()
    }

    internal fun normalizedQuality(preferred: String, fallback: String = "320k"): String {
        fun supported(value: String) = value.trim().lowercase(Locale.ROOT).takeIf(QUALITY_ORDER::contains)
        return supported(preferred) ?: supported(fallback) ?: "320k"
    }

    private suspend fun resolveOnScripts(
        context: Context,
        song: OnlineSong,
        quality: String,
        scope: ScriptScope,
        timeoutMs: Long,
        budgetMs: Long,
        resolutionAttempt: LxScriptPool.ResolutionAttempt,
        allowMasterAlias: Boolean,
        accept: suspend (Resolved) -> CandidateVerdict<Resolved>,
    ): Resolved? {
        // 章节只按平台 ID 取流。保留旧脚本的字段类型，避免仅支持搜歌的源拿章节名去搜同名音乐。
        val musicInfo = if (song.isBookChapter) JSONObject(song.raw.toString()).apply {
            put("name", "")
            if (has("songName")) put("songName", "")
            put("singer", "")
            put("albumName", "")
        } else song.raw
        return LxScriptPool.race(context, song.source, scope, budgetMs, resolutionAttempt,
            request = { script, support ->
                selectQuality(quality, support.qualitys, allowMasterAlias)?.let { parameter ->
                    LxScriptPool.ScriptRequest(parameter, script.id, song.source, "musicUrl",
                        JSONObject().put("type", parameter).put("musicInfo", musicInfo), timeoutMs)
                }
            },
            accept = { result ->
                // 只在解析失败时区分无效链接与录音不符，正常响应只解析一次。
                scriptResolution(song, result)?.let { accept(it) }
                    ?: if (extractUrl(result.data) == null) CandidateVerdict.Invalid else CandidateVerdict.Skipped
            })
    }

    internal fun Resolved.checkedCandidate(
        requested: OnlineSong, primary: Boolean, probe: PlaybackCandidateProbe?,
    ): CandidateVerdict<Resolved> {
        if (probe?.invalid == true) return CandidateVerdict.Invalid
        if (isPreviewDuration(requested.intervalSeconds, probe?.durationMs ?: 0L)) {
            return CandidateVerdict.Skipped
        }
        val observed = observedQuality(resourceId)
        val spec = probe?.spec
        val measured = observed ?: spec?.verifiedStreamQuality(effectiveQuality)
        val evidence = when {
            probe == null -> MediaEvidence.UNCHECKED
            spec == null -> MediaEvidence.RESPONDED
            observed != null || spec.verifiedQuality != null -> MediaEvidence.QUALITY
            else -> MediaEvidence.AUDIO
        }
        val verified = spec != null
        val actual = copy(quality = measured ?: quality, switched = song.uid != requested.uid, fromPrimary = primary,
            playbackConfirmation = if (verified) null else playbackConfirmation, evidence = evidence)
        return CandidateVerdict.Accepted(actual, verified)
    }

    internal fun scriptResolution(song: OnlineSong, winner: LxScriptPool.ScriptResult): Resolved? {
        val response = extractScriptAudio(winner.data) { payload ->
            if (song.isBookChapter) matchesChapterResponse(song, payload)
            else payload.optJSONObject("musicInfo")?.optBoolean("isBookChapter") != true
        } ?: return null
        val info = response.payloads.firstNotNullOfOrNull { it.optJSONObject("musicInfo") }
        val actualSource = response.source ?: song.source
        val actualSong = if (song.isBookChapter) song else info?.let { raw ->
            OnlineSong(JSONObject(raw.toString()).put("source", actualSource))
        } ?: song.takeIf { actualSource == song.source } ?: return null
        if (actualSong.uid != song.uid && alternativeScore(song, actualSong) == null) return null
        val reported = response.field("type")?.trim()?.lowercase(Locale.ROOT)?.takeIf { qualityRank(it) >= 0 }
        val quality = reported ?: winner.requestId
        val sourceQuality = MASTER_QUALITY.takeIf { winner.requestId == it && quality == it }
        val stableId = response.field("resourceId")?.takeIf { it.length <= 1024 }
        // 物理资源标识由脚本命名空间、实际曲目和档位隔离，不能跨歌曲拼接缓存。
        val identity = stableId?.let { "${actualSong.audioUid}|$quality|$it" } ?: response.url
        return Resolved(
            response.url, quality, actualSong, actualSong.uid != song.uid, scriptResourceId(winner.scriptId, identity),
            sourceQuality = sourceQuality, playbackConfirmation = winner.playbackConfirmation,
        )
    }

    private fun matchesChapterResponse(chapter: OnlineSong, payload: JSONObject): Boolean {
        fun sameSource(raw: JSONObject) = raw.optString("source").ifBlank { chapter.source } == chapter.source
        if (!sameSource(payload)) return false
        val info = payload.optJSONObject("musicInfo") ?: return true
        if (!sameSource(info) || !info.optBoolean("isBookChapter", true)) return false
        val mid = info.optString("songmid")
        val album = info.optString("albumId")
        if (album.isBlank()) return mid == chapter.songmid
        val expected = canonicalBookId(chapter.source, chapter.albumId) ?: return false
        return canonicalBookId(chapter.source, album) == expected &&
            chapterMid(chapter.source, mid) == chapterMid(chapter.source, chapter.songmid)
    }

    const val NO_SOURCE_MESSAGE = "当前未启用可用音源，无法解析在线音频。请前往设置 → 自定义源导入并启用音源。"

    /** 脚本不提供稳定文件ID时保守按URL隔离；无法证明同一文件就不跨新链接拼接旧分片。 */
    internal fun scriptResourceId(scriptId: String, url: String): String =
        "lx:$scriptId:${url.sha256Hex()}"

    internal fun extractUrl(data: Any?): String? = extractScriptAudio(data) { true }?.url

    private class ScriptAudio(val url: String) {
        val payloads = mutableListOf<JSONObject>()
        private fun JSONObject.text(key: String) = optString(key).takeUnless { isNull(key) || it.isBlank() }
        val source: String? get() = payloads.firstNotNullOfOrNull {
            it.text("source") ?: it.optJSONObject("musicInfo")?.text("source")
        }
        fun field(key: String): String? = payloads.firstNotNullOfOrNull { it.text(key) }
    }

    private fun extractScriptAudio(data: Any?, accepts: (JSONObject) -> Boolean): ScriptAudio? {
        val obj = when (data) {
            is JSONObject -> data
            is String -> {
                val text = data.trim()
                if (text.toHttpUrlOrNull() != null) return ScriptAudio(text)
                if (!text.startsWith("{")) return null
                runCatching { JSONObject(text) }.getOrNull() ?: return null
            }
            else -> return null
        }
        if (!accepts(obj)) return null
        for (key in listOf("url", "surl", "musicUrl", "play_url", "urlHttps")) {
            val value = obj.optString(key).trim()
            if (value.toHttpUrlOrNull() != null) return ScriptAudio(value).apply { payloads.add(obj) }
        }
        for (key in listOf("data", "result", "body")) {
            // 最贴近播放链接的字段优先，保留外层响应里独有的元数据。
            extractScriptAudio(obj.opt(key), accepts)?.let { audio ->
                audio.payloads.add(obj)
                return audio
            }
        }
        return null
    }

    private fun equivalentQualities(quality: String): List<String> =
        if (quality != MASTER_QUALITY && quality in HI_RES_QUALITIES) HI_RES_QUALITIES else listOf(quality)

    /** 目录音质仅用于列表展示，不能否决脚本可提供的档位；脚本参数严格按其声明映射。 */
    internal fun selectQuality(preferred: String, scriptQualitys: List<String>, allowMasterAlias: Boolean = true): String? {
        val normalized = normalizedQuality(preferred)
        val supported = scriptQualitys.map { it.trim().lowercase(Locale.ROOT) }
        // 恢复保留实际码率。支持原始档位的脚本直接请求它，其余按标准档请求后再核验实测值。
        val exact = preferred.trim().lowercase(Locale.ROOT)
        if (exact in supported) return exact
        if (normalized == MASTER_QUALITY) return null
        if (supported.isEmpty()) return normalized
        if (normalized in supported) return normalized
        return equivalentQualities(normalized).firstOrNull { it in supported && (allowMasterAlias || it != MASTER_QUALITY) }
    }

    internal fun sameQualityTier(requested: String, actual: String): Boolean =
        actual.trim().lowercase(Locale.ROOT) in equivalentQualities(requested.trim().lowercase(Locale.ROOT))

    private fun improvesQuality(candidate: String, baseline: String): Boolean =
        qualityRank(candidate) > qualityRank(baseline) || (candidate == MASTER_QUALITY && baseline != MASTER_QUALITY)

    internal fun qualitySatisfies(requested: String, actual: String): Boolean {
        val normalized = normalizedQuality(requested)
        return if (normalized == MASTER_QUALITY) sameQualityTier(normalized, actual)
            else qualityRank(actual) >= qualityRank(normalized)
    }

    private fun meetsTier(requested: String, resolved: Resolved, purpose: Purpose): Boolean =
        if (purpose == Purpose.REBUFFER) sameQualityTier(requested, resolved.effectiveQuality)
        else qualitySatisfies(requested, resolved.effectiveQuality)

    internal fun verifiedSourceQuality(quality: String, sourceQuality: String?): String? =
        sourceQuality?.takeIf { it == MASTER_QUALITY && quality in HI_RES_QUALITIES }

    internal fun effectiveQuality(quality: String, sourceQuality: String?): String =
        verifiedSourceQuality(quality, sourceQuality) ?: quality

    internal fun qualityRank(quality: String): Int = when (quality.trim().lowercase(Locale.ROOT)) {
        MASTER_QUALITY, "atmos_plus", "atmos", "hires", "flac24bit", "flac32bit" -> 4
        "flac", "wav", "ape" -> 3
        "320k" -> 2
        "192k" -> 1
        "128k", "mp3", "aac", "ogg", "opus" -> 0
        // 编码专属标称码率不是MP3档位；只作为最低档兜底，仍保留原始AAC/OGG标签。
        else -> {
            val value = quality.lowercase(Locale.ROOT)
            val bitrate = value.takeIf { it.endsWith("k") }?.removeSuffix("k")?.toIntOrNull()
            when {
                bitrate != null && bitrate >= 320 -> 2
                bitrate != null && bitrate >= 192 -> 1
                bitrate != null && bitrate > 0 -> 0
                Regex("(?:aac|ogg)[1-9][0-9]*k").matches(value) -> 0
                else -> -1
            }
        }
    }

    /** 同档主源先行；失败立即启动后备，慢请求只让同档后备竞速，绝不对冲低音质。 */
    internal suspend fun <T : Any> preferFirst(
        delayMs: Long,
        primaryProbing: () -> Boolean = { false },
        fallbackReady: Deferred<Unit>? = null,
        primary: suspend () -> T?,
        fallback: suspend (awaitPrimary: suspend () -> Boolean) -> T?,
    ): T? = supervisorScope {
        val first = async(start = if (delayMs > 0) CoroutineStart.DEFAULT else CoroutineStart.UNDISPATCHED) {
            attempt { primary() }
        }
        // 确认普通无损后，同档备用与跨平台目录共享剩余的升档时间，不再消耗原平台的等待窗口。
        suspend fun awaitPreferred(): T? = if (fallbackReady == null) first.await() else select {
            first.onAwait { it }
            fallbackReady.onAwait { null }
        }
        val alternative: suspend () -> T? = { fallback { awaitPreferred() != null } }
        try {
            val preferred = if (first.isCompleted) first.await() else withTimeoutOrNull(delayMs) { awaitPreferred() }
            if (preferred != null) return@supervisorScope preferred
            // 主源已返回可用地址并正在验流时，给探测一次短宽限。失败、慢脚本和零延时竞速不等。
            if (delayMs > 0 && !first.isCompleted && primaryProbing()) {
                withTimeoutOrNull(PRIMARY_PROBE_GRACE_MS) { awaitPreferred() }?.let { return@supervisorScope it }
            }
            if (first.isCompleted) first.await() ?: attempt(alternative)
            else {
                val winner = firstSuccessful(listOf<suspend () -> T?>({ first.await() }, alternative)) { it() }
                (if (first.isCompleted) first.await() else null) ?: winner
            }
        } finally { first.cancel() }
    }

    internal suspend fun <I, O : Any> firstSuccessful(inputs: List<I>, resolve: suspend (I) -> O?): O? = supervisorScope {
        val results = Channel<O?>(inputs.size.coerceAtLeast(1))
        val jobs = inputs.map { input -> launch { results.send(attempt { resolve(input) }) } }
        try {
            repeat(inputs.size) { results.receive()?.let { return@supervisorScope it } }
            null
        } finally {
            jobs.forEach { it.cancel() }
            results.cancel()
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    /** 全平台兜底与内置定向解析共用匹配/缓存，不重复维护两套搜索。 */
    suspend fun findAlternatives(context: Context, song: OnlineSong, background: Boolean = false, force: Boolean = false): List<OnlineSong> =
        findAlternatives(song, force, song.source) { source, keyword -> searchMatches(context, source, keyword, background) }

    private suspend fun findAlternatives(
        song: OnlineSong,
        force: Boolean,
        excludedSource: String,
        search: suspend (String, String) -> List<OnlineSong>,
    ): List<OnlineSong> {
        if (!song.canMatchAlternatives()) return emptyList()
        // 有可信歌手时，本地补全与逐字查找的同录音条件相同，可共享匹配结果。
        val cacheNamespace = if (song.source == LOCAL_SOURCE) LOCAL_MATCH_CACHE else ""
        return parallelMapWithinBudget(
            inputs = PlatformSource.musicIds.filterNot { it == excludedSource },
            budgetMs = ALT_SEARCH_TOTAL_BUDGET_MS,
        ) { source ->
            findMatchedSongs(song, source, ALT_SEARCH_REQUEST_TIMEOUT_MS, cacheNamespace = cacheNamespace, force = force) { keyword ->
                search(source, keyword)
            }
        }.flatten().sortedByDescending { alternativeScore(song, it) }.distinctBy { it.uid }
    }

    /** 每个目标平台单飞；缓存仅保存有效匹配，网络故障/空结果不能阻塞恢复重试。 */
    internal suspend fun findMatchedSongs(
        song: OnlineSong,
        targetSource: String,
        timeoutMs: Long,
        requireArtist: Boolean = true,
        cacheNamespace: String = "",
        force: Boolean = false,
        search: suspend (String) -> List<OnlineSong>,
    ): List<OnlineSong> {
        if (!song.canMatchAlternatives(requireArtist)) return emptyList()
        val generation = inFlight.currentGeneration()
        val key = matchingCacheKey(song, targetSource, cacheNamespace, generation)
        val result = try {
            attempt {
                // 保留每个等待者的独立预算；最后一个等待者超时/取消时撤销旧flight，避免重试合并到空结果。
                withTimeoutOrNull(timeoutMs) {
                    OnlineCache.refresh(key, ALT_TTL_MS, force = force, cancelWhenUnobserved = true) {
                        withTimeoutOrNull(timeoutMs) {
                            search("${song.name} ${song.singer}".trim()).mapNotNull { candidate ->
                                if (candidate.source != targetSource) return@mapNotNull null
                                alternativeScore(song, candidate, requireArtist)?.let { it to candidate }
                            }.sortedByDescending { it.first }.map { it.second }.distinctBy { it.uid }
                        }.orEmpty()
                    }
                }
            }.orEmpty()
        } catch (cancelled: CancellationException) {
            // clearCache() 取消的是旧代次的匹配刷新；调用方自己的取消仍需传播。
            currentCoroutineContext().ensureActive()
            if (generation != inFlight.currentGeneration()) return emptyList()
            throw cancelled
        }
        return result.takeIf { generation == inFlight.currentGeneration() }.orEmpty()
    }

    private fun OnlineSong.canMatchAlternatives(requireArtist: Boolean = true): Boolean =
        !isBookChapter && source.isNotBlank() && songmid.isNotBlank() &&
            recordingTextKey(name).isNotBlank() && (!requireArtist || artistNames(singer).isNotEmpty())

    internal fun matchingCacheKey(
        song: OnlineSong,
        targetSource: String,
        cacheNamespace: String = "",
        generation: Long = inFlight.currentGeneration(),
    ): String = "$MATCH_CACHE_PREFIX$generation:$cacheNamespace$targetSource:${alternativeCacheKey(song)}"

    internal fun alternativeCacheKey(song: OnlineSong): String = listOf(
        song.source,
        recordingTextKey(song.name),
        artistNames(song.singer).sorted().joinToString(","),
        recordingTextKey(song.albumName),
        song.intervalSeconds.toString(),
        versionTags(song.name, song.albumName).joinToString(","),
    ).joinToString("|")

    /** 换源要求歌手相同。仅本地补全允许歌手缺失，此时已知专辑不能冲突。 */
    internal fun alternativeScore(song: OnlineSong, candidate: OnlineSong, requireArtist: Boolean = true): Int? {
        if (song.isBookChapter || candidate.isBookChapter || song.source.isBlank() || song.songmid.isBlank() ||
            candidate.source.isBlank() || candidate.songmid.isBlank()
        ) return null
        val name = recordingTextKey(song.name)
        if (name.isBlank() || recordingTextKey(candidate.name) != name) return null
        val artists = artistNames(song.singer)
        if (artists.isEmpty()) {
            if (requireArtist || !compatibleKnownAlbums(song.albumName, candidate.albumName)) return null
        } else if (artists != artistNames(candidate.singer)) return null
        if (!sameRecordingVersion(song, candidate)) return null

        val album = recordingTextKey(song.albumName)
        val albumMatch = album.isNotEmpty() && recordingTextKey(candidate.albumName) == album
        val knownDurations = song.intervalSeconds > 0 && candidate.intervalSeconds > 0
        if (knownDurations && kotlin.math.abs(candidate.intervalSeconds - song.intervalSeconds) > 5) return null
        if (!knownDurations && !albumMatch) return null
        val score = when {
            artists.isEmpty() && !knownDurations -> 8
            artists.isNotEmpty() && knownDurations -> 14
            else -> 12
        }
        return score + if (albumMatch) 2 else 0
    }

    private val punctuation = Regex("[\\p{P}\\p{Z}\\s]+")
    private val artistSeparator = Regex("\\s*(?:[、,，/&;；|]|\\s+(?:feat\\.?|ft\\.?|featuring|and|×|x)\\s+)\\s*", RegexOption.IGNORE_CASE)
    internal val unknownArtists = setOf("未知", "未知歌手", "未知艺术家", "群星", "unknown", "unknownartist", "variousartists", "va", "null")
    private val versions = listOf(
        "(?:\\blive\\b|live版|现场|演唱会)", "(?:\\bremix\\b|\\bdj\\b|混音)",
        "(?:\\binstrumental\\b|off[ -]?vocal|伴奏|纯音乐)", "(?:\\bcover\\b|翻唱)",
        "(?:sped[ -]?up|speed[ -]?up|加速)", "(?:\\bslowed\\b|慢速|降速)",
        "(?:\\bremaster(?:ed)?\\b|重制|重录)",
        "(?:\\bacoustic\\b|\\bunplugged\\b|不插电)", "(?:a[ -]?cappella|清唱)",
        "(?:\\bradio[ -]?edit\\b|电台剪辑版)", "(?:\\bdemo\\b|小样)",
        "(?:\\balternate[ -]?take\\b|另一录音版本)",
        "(?:和声版|\\(和声)",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    internal fun recordingTextKey(value: String?): String = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(punctuation, "")

    internal fun compatibleKnownAlbums(first: String, second: String): Boolean {
        val left = recordingTextKey(first)
        val right = recordingTextKey(second)
        return left.isEmpty() || right.isEmpty() || left == right
    }

    internal fun splitArtists(value: String): List<String> =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().split(artistSeparator)

    private fun artistNames(value: String): Set<String> {
        val artists = splitArtists(value)
            .map(::recordingTextKey).filter(String::isNotBlank).toSet()
        return artists.takeUnless { it.any(unknownArtists::contains) }.orEmpty()
    }

    internal fun sameRecordingVersion(song: OnlineSong, candidate: OnlineSong): Boolean =
        versionTags(song.name, song.albumName) == versionTags(candidate.name, candidate.albumName)

    internal fun versionTags(title: String, album: String): List<Int> {
        val text = Normalizer.normalize("$title $album", Normalizer.Form.NFKC)
        return versions.indices.filter { versions[it].containsMatchIn(text) }
    }

    /** 本地歌曲取封面和下载时使用默认平台解析。 */
    suspend fun matchOnline(context: Context, song: OnlineSong, background: Boolean = false, force: Boolean = false): OnlineSong? =
        findLocalMatches(song, force = force) { source, keyword ->
            searchMatches(context, source, keyword, background)
        }.firstOrNull()

    private suspend fun searchMatches(context: Context, source: String, keyword: String, background: Boolean): List<OnlineSong> =
        OnlineRepository.search(
            context, source, keyword, limit = 25,
            background = background, timeoutMs = ALT_SEARCH_REQUEST_TIMEOUT_MS,
        ).entries

    private suspend fun findLocalMatches(
        song: OnlineSong,
        source: String = LOCAL_MATCH_SOURCE,
        force: Boolean = false,
        search: suspend (String, String) -> List<OnlineSong>,
    ): List<OnlineSong> =
        findMatchedSongs(
            song = song,
            targetSource = source,
            timeoutMs = ALT_SEARCH_REQUEST_TIMEOUT_MS,
            requireArtist = false,
            cacheNamespace = LOCAL_MATCH_CACHE,
            force = force,
        ) { keyword -> search(source, keyword) }

    /** 补全会保存匹配结果，需先比较各目录的同录音证据。 */
    internal suspend fun matchLocalInfo(context: Context, song: OnlineSong, background: Boolean = true): OnlineSong? =
        matchLocalInfo(song) { source, keyword -> searchMatches(context, source, keyword, background) }

    internal suspend fun matchLocalInfo(
        song: OnlineSong,
        search: suspend (String, String) -> List<OnlineSong>,
    ): OnlineSong? {
        if (song.source != LOCAL_SOURCE || !song.canMatchAlternatives(requireArtist = false) ||
            genericLocalTitle.matches(recordingTextKey(song.name))
        ) return null

        val generation = inFlight.currentGeneration()
        val matches = parallelMapWithinBudget(PlatformSource.musicIds, LOCAL_INFO_TOTAL_BUDGET_MS) { source ->
            localInfoSearchSlots.withPermit {
                // 补全只等待这一小段时间。共享查询仍保留原预算，播放等待者可继续使用。
                withTimeoutOrNull(LOCAL_INFO_PLATFORM_WAIT_MS) {
                    findLocalMatches(song, source, search = search)
                }.orEmpty()
            }
        }.flatten()
        return if (generation == inFlight.currentGeneration()) selectLocalInfoMatch(song, matches) else null
    }

    private val genericLocalTitle = Regex("(?:track|audio|曲目|音轨)[0-9]+|untitled|未知歌曲|无标题")
    private val joinedVersionLabel = Regex("(dj|remix|instrumental|cover|acoustic)(?=版)", RegexOption.IGNORE_CASE)

    private fun OnlineSong.localInfoVersions(): List<Int> = versionTags(
        joinedVersionLabel.replace(name, " \$1 "), joinedVersionLabel.replace(albumName, " \$1 "),
    )

    private data class LocalInfoCandidate(
        val song: OnlineSong,
        val score: Int,
        val artists: Set<String>,
        val album: String,
    )

    private fun selectLocalInfoMatch(song: OnlineSong, matches: List<OnlineSong>): OnlineSong? {
        val versions = song.localInfoVersions()
        val candidates = matches.mapNotNull { candidate ->
            val score = alternativeScore(song, candidate, requireArtist = false) ?: return@mapNotNull null
            val artists = artistNames(candidate.singer)
            if (artists.isEmpty() || !compatibleKnownAlbums(song.albumName, candidate.albumName) ||
                versions != candidate.localInfoVersions()
            ) return@mapNotNull null
            LocalInfoCandidate(candidate, score, artists, recordingTextKey(candidate.albumName))
        }
        val highestScore = candidates.maxOfOrNull { it.score } ?: return null
        val best = candidates.filter { it.score == highestScore }
        if (best.map { it.artists }.distinct().size > 1 ||
            best.map { it.album }.filter(String::isNotEmpty).distinct().size > 1 ||
            best.mapNotNull { it.song.year }.distinct().size > 1
        ) return null

        // 只有标题和时长时，单个目录中的同名录音不足以补全歌手。
        val album = recordingTextKey(song.albumName)
        val albumMatch = album.isNotEmpty() && best.any { it.album == album }
        if (artistNames(song.singer).isEmpty() && !albumMatch && best.distinctBy { it.song.source }.size < 2) return null

        val duration = song.intervalSeconds
        return best.minWithOrNull(
            compareBy<LocalInfoCandidate> {
                val seconds = it.song.intervalSeconds
                if (duration > 0 && seconds > 0) kotlin.math.abs(seconds - duration) else Int.MAX_VALUE
            }.thenByDescending { candidate ->
                listOf(candidate.album.isNotEmpty(), candidate.song.year != null, candidate.song.img != null).count { it }
            },
        )?.song
    }

    /** 本地歌曲（source=local）没有平台 songmid：换出真实在线条目；在线歌曲原样返回。 */
    suspend fun localAsOnline(context: Context, song: OnlineSong, background: Boolean = false, force: Boolean = false): OnlineSong? =
        if (song.source != LOCAL_SOURCE) song
        else matchOnline(context, song, background, force)

    /**
     * 歌词：由内置目录模块提供（音源脚本只负责播放解析）。
     * 当前平台无词时按同曲匹配换平台再取内置歌词。
     */
    suspend fun lyric(
        context: Context, song: OnlineSong, background: Boolean = false,
        preferWordTimings: Boolean = false, force: Boolean = false, localLines: List<LyricLine> = emptyList(),
    ): OnlineLyric? =
        lyric(song, preferWordTimings, force, localLines, search = { source, keyword -> searchMatches(context, source, keyword, background) }) { target ->
            OnlineRepository.lyric(context, target.source, target, background)
        }

    internal suspend fun lyric(
        song: OnlineSong,
        preferWordTimings: Boolean,
        force: Boolean = false,
        localLines: List<LyricLine> = emptyList(),
        search: suspend (String, String) -> List<OnlineSong>,
        loadLyrics: suspend (OnlineSong) -> OnlineLyric,
    ): OnlineLyric? {
        return try {
            val generation = cacheGeneration
            val base = if (song.source == LOCAL_SOURCE) {
                findLocalMatches(song, force = force, search = search).firstOrNull()
            } else song
            var plain: OnlineLyric? = null
            var unaligned: OnlineLyric? = null
            suspend fun fetch(target: OnlineSong): OnlineLyric? {
                val result = attempt {
                    OnlineCache.refresh("$LYRIC_LOOKUP_PREFIX${target.audioUid}", 30 * 60_000L, force = force, cancelWhenUnobserved = true) {
                        loadLyrics(target)
                    }
                }?.takeIf { it.hasLyrics } ?: return null
                if (!preferWordTimings) return result
                // 空壳、错版和损坏的逐字轨不能阻止后续候选；普通歌词仍可兜底。
                val lines = LyricParser.parse(result.lyric, wordByWord = result.lxlyric)
                if (lines.any { it.words.isNotEmpty() }) {
                    if (localLines.isEmpty() || LyricParser.enrich(localLines, lines) != localLines) return result
                    // 不能补本地正文的逐字仍可供手选，但不能挡住后面能补缺行的候选。
                    if (unaligned == null) unaligned = result
                } else if (plain == null && lines.isNotEmpty()) plain = result
                return null
            }
            if (generation != cacheGeneration) return null
            if (base != null) fetch(base)?.let { return it }
            // 默认平台未找到本地歌曲时以本地版本为准，继续同录音匹配。
            val alternatives = findAlternatives(base ?: song, force, base?.source ?: LOCAL_MATCH_SOURCE, search)
            for (candidate in alternatives.take(3)) {
                if (generation != cacheGeneration) return null
                fetch(candidate)?.let { return it }
            }
            unaligned ?: plain
        } catch (_: FlightFencedException) {
            // 清理歌词缓存只终止本轮查询，等待可选歌词的仍在运行的任务可以继续。
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** 目录与内置查图优先。失败的地址从查询资料和候选结果中一并排除。 */
    internal suspend fun picFast(context: Context, song: OnlineSong, excludedUrls: Set<String>): String? {
        val base = localAsOnline(context, song) ?: return null
        val advertised = base.img
        if (advertised != null && advertised !in excludedUrls) return advertised
        val query = if (advertised == null) base else OnlineSong(JSONObject(base.raw.toString()).apply { remove("img") })

        fun String?.available(): String? = this?.takeIf { it !in excludedUrls && supportsCoverRefresh(it) }

        OnlineRepository.pic(context, query.source, query, timeoutMs = 8_000, background = true).available()?.let { return it }
        val scripts = LxScriptPool.scriptsFor(context, query.source, "pic", ScriptScope.ENABLED)
        val info = JSONObject().put("musicInfo", query.raw)
        for ((script, _) in scripts) {
            val data = attempt { LxScriptPool.resolve(context, script.id, query.source, "pic", info, 8_000) }
            val url = when (data) {
                is String -> data
                is JSONObject -> data.optString("url")
                else -> null
            }
            url.available()?.let { return it }
        }
        return null
    }

}

internal class SingleFlight<K : Any, V : Any>(
    private val scope: CoroutineScope,
    private val lock: Any = Any(),
) {
    private var generation = 0L
    private class Pending<V>(
        val task: Deferred<V>,
        val cancelWhenUnobserved: Boolean,
        var waiters: Int = 0,
    )
    private val requests = mutableMapOf<K, Pending<V>>()
    // 当前可共享请求与仍有等待者的被替换请求同属一个生命周期。
    private val active = mutableMapOf<Deferred<V>, K>()

    fun currentGeneration(): Long = synchronized(lock) { generation }

    internal fun pending(key: K): Deferred<V>? = synchronized(lock) { requests[key]?.task }

    /** 原子失效并主动取消旧代次；普通waiter取消只在无人等待时撤销真正的解析。 */
    fun fence(): Long {
        val (nextGeneration, retired) = synchronized(lock) {
            generation += 1
            generation to active.keys.toList().also { requests.clear(); active.clear() }
        }
        retired.forEach { it.cancel(FlightFencedException()) }
        return nextGeneration
    }

    /** 按key撤销请求而不推进全局代次，供命名空间缓存清理使用。 */
    fun cancelWhere(predicate: (K) -> Boolean) {
        val retired = synchronized(lock) {
            requests.keys.removeAll(predicate)
            active.filterValues(predicate).keys.toList().also { tasks -> tasks.forEach(active::remove) }
        }
        retired.forEach { it.cancel(FlightFencedException()) }
    }

    /**
     * 单key共享任务。默认末等待者离开时取消；缓存刷新可选择后台继续。
     * restart可选择只撤销旧任务的提交资格、保留旧等待者，供强刷保持既有返回语义。
     */
    suspend fun run(
        key: K,
        generation: Long = currentGeneration(),
        restart: Boolean = false,
        cancelReplaced: Boolean = true,
        cancelWhenUnobserved: Boolean = true,
        cacheHit: (() -> V?)? = null,
        block: suspend () -> V,
    ): V {
        val pending = synchronized(lock) {
            if (generation != this.generation) throw FlightFencedException()
            cacheHit?.invoke()?.let { return it }
            if (restart) requests.remove(key)?.let { old ->
                if (cancelReplaced) old.task.cancel(FlightFencedException())
            }
            // await may observe completion before invokeOnCompletion acquires this lock.
            // Only share unfinished work; a completed failure/empty result must allow retry.
            (requests[key]?.takeUnless { it.task.isCompleted } ?: run {
                lateinit var next: Pending<V>
                val task = scope.async(start = CoroutineStart.LAZY) { block() }
                next = Pending(task, cancelWhenUnobserved)
                requests[key] = next
                active[task] = key
                task.invokeOnCompletion {
                    synchronized(lock) {
                        active.remove(task)
                        if (requests[key] === next) requests.remove(key)
                    }
                }
                next
            }).also { it.waiters++; it.task.start() }
        }
        return try {
            pending.task.await()
        } finally {
            synchronized(lock) {
                pending.waiters--
                if (pending.waiters == 0 && pending.cancelWhenUnobserved) {
                    if (requests[key] === pending) requests.remove(key)
                    pending.task.cancel()
                }
            }
        }
    }

}

internal class FlightFencedException : CancellationException("single-flight fenced")

internal suspend fun <I, O : Any> parallelMapWithinBudget(
    inputs: List<I>,
    budgetMs: Long,
    transform: suspend (I) -> O,
): List<O> {
    require(budgetMs > 0) { "budgetMs must be positive" }
    return supervisorScope {
        inputs.map { input ->
            async {
                try {
                    withTimeoutOrNull(budgetMs) { transform(input) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            }
        }.mapNotNull { request -> request.await() }
    }
}
