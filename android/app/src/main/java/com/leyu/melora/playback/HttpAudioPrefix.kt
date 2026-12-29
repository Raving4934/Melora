package com.leyu.melora.playback

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal enum class PrefixAvailability { RESPONDED, INVALID, INCONCLUSIVE, PLAYLIST }

private val unavailableHttpCodes = setOf(401, 403, 404, 410)

internal data class HttpAudioPrefix(
    val message: String,
    val spec: AudioSpecification? = null,
    val durationMs: Long? = null,
    val availability: PrefixAvailability = PrefixAvailability.RESPONDED,
)

internal suspend fun probeHttpAudioPrefix(
    url: String,
    timeoutMs: Long,
    verifyAvailability: Boolean = true,
    calls: Call.Factory = AudioCacheStore.mediaHttpClient,
): HttpAudioPrefix {
    val address = url.toHttpUrlOrNull() ?: return HttpAudioPrefix("播放链接格式错误", availability = PrefixAvailability.INVALID)
    val rangeRequest = Request.Builder().url(address)
        .header("User-Agent", AudioCacheStore.USER_AGENT)
        .header("Accept-Encoding", "identity")
        .header("Range", "bytes=0-${AUDIO_PREFIX_PROBE_BYTES - 1}")
        .build()
    suspend fun inspect(request: Request): HttpAudioPrefix? {
        val call = calls.newCall(request)
        val retryWithoutRange = verifyAvailability && request.header("Range") != null
        return call.readResponse { response ->
            var consumed = 0
            try {
                if (response.code != 200 && response.code != 206) {
                    val unavailable = response.code in unavailableHttpCodes
                    // 服务器可能拒绝 Range，但允许首播用的普通 GET。
                    if (retryWithoutRange && (unavailable || response.code == 416)) return@readResponse null
                    val availability = if (verifyAvailability && unavailable) PrefixAvailability.INVALID
                        else PrefixAvailability.INCONCLUSIVE
                    return@readResponse HttpAudioPrefix("打开链接失败 · HTTP ${response.code}", availability = availability)
                }
                if (response.code == 206 && response.header("Content-Range")?.startsWith("bytes 0-", true) != true)
                    return@readResponse HttpAudioPrefix("链接未返回音频起始片段")
                if (retryWithoutRange && response.body.contentLength() == 0L) return@readResponse null
                val type = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                if (isNonAudioResponseContentType(type)) {
                    val html = type == "text/html" || type == "application/xhtml+xml"
                    return@readResponse HttpAudioPrefix(if (html) "链接返回网页" else "链接返回非音频内容",
                        availability = PrefixAvailability.INVALID)
                }
                // 原生 FLAC 的 42 字节已包含音质和时长。仅在前导空白可能截断文本标记时多等一段。
                fun leadingText(bytes: Long) = response.peekBody(bytes).string().trimStart { it.isWhitespace() || it == '\uFEFF' }
                val first = leadingText(FLAC_STREAM_INFO_HEADER_BYTES.toLong())
                val lead = if (first.length < "<!doctype html".length) leadingText(512) else first
                if (lead.startsWith("<!doctype html", true) || lead.startsWith("<html", true))
                    return@readResponse HttpAudioPrefix("链接返回网页", availability = PrefixAvailability.INVALID)
                if (lead.startsWith("#EXTM3U")) return@readResponse HttpAudioPrefix(
                    "链接返回播放列表，尚未验证音频", availability = PrefixAvailability.PLAYLIST,
                )
                val probe = probeDownloadUpgrade(response.body.byteStream())
                consumed = probe.prefix.size
                when {
                    probe.spec != null -> HttpAudioPrefix("已识别音频", probe.spec, probe.durationMs)
                    consumed == 0 && retryWithoutRange -> null
                    consumed == 0 -> HttpAudioPrefix("链接返回空内容", availability =
                        if (verifyAvailability) PrefixAvailability.INVALID else PrefixAvailability.INCONCLUSIVE)
                    else -> HttpAudioPrefix("链接已响应，暂无法确认音频格式")
                }
            } finally {
                if (response.body.contentLength() !in 0L..consumed.toLong()) call.cancel()
            }
        }
    }
    return try {
        withTimeoutOrNull(timeoutMs) {
            inspect(rangeRequest) ?: inspect(rangeRequest.newBuilder().removeHeader("Range").build())
        } ?: HttpAudioPrefix("链接读取超时", availability = PrefixAvailability.INCONCLUSIVE)
    } catch (_: InterruptedIOException) {
        HttpAudioPrefix("链接读取超时", availability = PrefixAvailability.INCONCLUSIVE)
    } catch (error: IOException) {
        if (verifyAvailability && generateSequence<Throwable>(error) { it.cause }.any { it is UnknownHostException })
            HttpAudioPrefix("播放链接域名解析失败", availability = PrefixAvailability.INVALID)
        else HttpAudioPrefix("播放链接读取失败", availability = PrefixAvailability.INCONCLUSIVE)
    }
}
