package com.leyu.melora.playback

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal data class HttpAudioPrefix(
    val message: String,
    val spec: AudioSpecification? = null,
    val durationMs: Long? = null,
    val invalid: Boolean = false,
    val nonAudio: Boolean = false,
)

internal suspend fun probeHttpAudioPrefix(url: String, timeoutMs: Long): HttpAudioPrefix {
    val address = url.toHttpUrlOrNull() ?: return HttpAudioPrefix("播放链接格式错误", invalid = true)
    val request = Request.Builder().url(address)
        .header("User-Agent", AudioCacheStore.USER_AGENT)
        .header("Accept-Encoding", "identity")
        .header("Range", "bytes=0-${AUDIO_PREFIX_PROBE_BYTES - 1}")
        .build()
    return try {
        withTimeoutOrNull(timeoutMs) {
            val call = AudioCacheStore.mediaHttpClient.newCall(request)
            call.readResponse { response ->
                var consumed = 0
                try {
                    if (response.code != 200 && response.code != 206) return@readResponse HttpAudioPrefix(
                        "打开链接失败 · HTTP ${response.code}", invalid = response.code in setOf(401, 403, 404, 410),
                    )
                    if (response.code == 206 && response.header("Content-Range")?.startsWith("bytes 0-", true) != true)
                        return@readResponse HttpAudioPrefix("链接未返回音频起始片段")
                    val type = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    if (isNonAudioResponseContentType(type)) {
                        val html = type == "text/html" || type == "application/xhtml+xml"
                        return@readResponse HttpAudioPrefix(if (html) "链接返回网页" else "链接返回非音频内容",
                            invalid = true, nonAudio = true)
                    }
                    val lead = response.peekBody(512).string().trimStart { it.isWhitespace() || it == '\uFEFF' }
                    if (lead.startsWith("<!doctype html", true) || lead.startsWith("<html", true))
                        return@readResponse HttpAudioPrefix("链接返回网页", invalid = true, nonAudio = true)
                    if (lead.startsWith("#EXTM3U")) return@readResponse HttpAudioPrefix("链接返回播放列表，尚未验证音频")
                    val probe = probeDownloadUpgrade(response.body.byteStream())
                    consumed = probe.prefix.size
                    when {
                        probe.spec != null -> HttpAudioPrefix("已识别音频", probe.spec, probe.durationMs)
                        consumed == 0 -> HttpAudioPrefix("链接返回空内容", invalid = true)
                        else -> HttpAudioPrefix("链接已响应，暂无法确认音频格式")
                    }
                } finally {
                    if (response.body.contentLength() !in 0L..consumed.toLong()) call.cancel()
                }
            }
        } ?: HttpAudioPrefix("链接读取超时")
    } catch (_: InterruptedIOException) {
        HttpAudioPrefix("链接读取超时")
    } catch (_: IOException) {
        HttpAudioPrefix("播放链接读取失败")
    }
}
