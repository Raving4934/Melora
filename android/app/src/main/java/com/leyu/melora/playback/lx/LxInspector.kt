package com.leyu.melora.playback.lx

import android.content.Context
import com.leyu.melora.playback.PrefixAvailability
import com.leyu.melora.playback.probeHttpAudioPrefix
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.NetworkState
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** 用户主动检查时使用独立的脚本实例和有限的媒体前缀，不写入播放解析或磁盘音频缓存。 */
internal object LxInspector {
    private const val CATALOG_TIMEOUT_MS = 5_000L
    private const val SCRIPT_TIMEOUT_MS = 6_000L
    private const val MEDIA_TIMEOUT_MS = 4_000L
    private val sample = OnlineSong(JSONObject()
        .put("source", "kw")
        .put("songmid", "296504")
        .put("name", "遇见")
        .put("singer", "孙燕姿")
        .put("albumName", "The Moment")
        .put("interval", "03:30"))
    val sampleLabel = "${sample.name} · ${sample.singer}"

    enum class LinkStatus { VALID, INVALID, INCONCLUSIVE }

    data class LinkProbe(
        val status: LinkStatus,
        val message: String,
        val spec: AudioSpecification? = null,
    )

    data class PlatformTest(
        val source: String,
        val requestedQuality: String?,
        val result: LinkProbe? = null,
        val elapsedMs: Long? = null,
    )

    data class ValidityTest(
        val declaredPlatforms: List<String>,
        val platforms: List<PlatformTest>,
    )

    fun testValidity(
        context: Context,
        store: LxScriptStore,
        script: LxScript,
        includePlayback: Boolean = true,
    ): Flow<ValidityTest> = flow {
        val code = store.code(script.id) ?: error("脚本文件不存在")
        LxScriptEngine(context.applicationContext).use { engine ->
            val sources = LxScriptPool.declaredPlatforms(engine.inspectSource(code, script.id))
            val tests = mutableListOf<PlatformTest>()
            if (includePlayback) {
                val qualities = SourceResolver.qualityAttempts(NetworkState.playQuality(context))
                PlatformSource.boardOrder.mapNotNullTo(tests) { platform ->
                    val support = sources[platform.id]?.takeIf { "musicUrl" in it.actions } ?: return@mapNotNullTo null
                    val quality = qualities.firstNotNullOfOrNull { SourceResolver.selectQuality(it, support.qualitys) }
                    PlatformTest(platform.id, quality)
                }
            }
            val report = ValidityTest(sources.keys.toList(), tests.toList())
            emit(report)
            for (index in tests.indices) {
                tests[index] = testPlatform(context, engine, script.id, tests[index])
                emit(report.copy(platforms = tests.toList()))
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun testPlatform(
        context: Context,
        engine: LxScriptEngine,
        scriptId: String,
        test: PlatformTest,
    ): PlatformTest {
        val start = System.nanoTime()
        fun finish(result: LinkProbe) = test.copy(
            result = result,
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
        )
        val quality = test.requestedQuality
            ?: return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "当前播放音质没有兼容档位"))
        val page = try {
            withTimeoutOrNull(CATALOG_TIMEOUT_MS) {
                OnlineRepository.search(context, test.source, "${sample.name} ${sample.singer}", limit = 12, background = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "目录查询失败"))
        } ?: return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "目录查询超时"))
        val song = pickCatalogSample(test.source, page.list)
            ?: return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "目录中找不到这首测试录音"))

        val info = JSONObject().put("type", quality).put("musicInfo", song.raw)
        val data = try {
            withTimeoutOrNull(SCRIPT_TIMEOUT_MS) {
                engine.withCancellation { token ->
                    engine.request(token, test.source, "musicUrl", info)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: LxScriptRequestException) {
            val message = if (error.isMediaUnavailable) "这首录音在该档位无资源" else "脚本解析失败"
            return finish(LinkProbe(LinkStatus.INCONCLUSIVE, message))
        } catch (_: Exception) {
            return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "脚本解析失败"))
        } ?: return finish(LinkProbe(LinkStatus.INCONCLUSIVE, "脚本解析超时"))
        val resolved = SourceResolver.scriptResolution(song, LxScriptPool.ScriptResult(quality, scriptId, data))
            ?: return finish(LinkProbe(
                LinkStatus.INVALID,
                if (SourceResolver.extractUrl(data) == null) "脚本未返回播放链接" else "返回的录音与测试曲目不匹配",
            ))
        return finish(probeMedia(resolved.url))
    }

    internal fun pickCatalogSample(source: String, songs: List<OnlineSong>): OnlineSong? =
        songs.asSequence().filter { it.source == source }
            .mapNotNull { song -> SourceResolver.alternativeScore(sample, song)?.let { score -> song to score } }
            .maxByOrNull { it.second }?.first

    suspend fun probeMedia(url: String): LinkProbe {
        val probe = probeHttpAudioPrefix(url, MEDIA_TIMEOUT_MS)
        val status = when {
            probe.spec != null -> LinkStatus.VALID
            probe.availability == PrefixAvailability.INVALID -> LinkStatus.INVALID
            else -> LinkStatus.INCONCLUSIVE
        }
        return LinkProbe(status, probe.message, probe.spec)
    }
}
