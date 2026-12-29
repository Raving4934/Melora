package com.leyu.melora.playback.sdk

import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.AUDIO_PREFIX_PROBE_BYTES
import com.leyu.melora.playback.CACHE_MIB
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** 给真实解析和探测链路提供离线可重放的媒体、错误页与 Range 特例。 */
internal class ResolutionMediaServer : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val shortMp3 by lazy { fixture("fixture-128.mp3") }
    private val unindexedMp3 by lazy {
        shortMp3.copyOf().apply {
            val info = toString(Charsets.ISO_8859_1).indexOf("Info")
            check(info >= 0)
            fill(0, info, info + 4)
        }
    }
    private val fullMp3 by lazy { fixture("scheduling-12s.mp3") }
    private val fullFlac by lazy { fixture("scheduling-12s-24.flac") }
    private val flac16 by lazy { fixture("fixture-16.flac") }
    // 只用于验证传输和缓存分片，解码探测仍使用原始 FLAC 前缀。
    private val quotaPressureFlac by lazy { fullFlac.copyOf((2 * CACHE_MIB).toInt()) }
    private val midBitrateMp3 by lazy { fixture("fixture-256.mp3") }
    private val highBitrateMp3 by lazy { fixture("fixture-320.mp3") }
    private val html = "<html>unavailable</html>".toByteArray()
    private val unknown = "unidentified media fixture".toByteArray()
    val url = "http://127.0.0.1:${server.localPort}"
    val requests = CopyOnWriteArrayList<String>()
    val prefixRequests = CopyOnWriteArrayList<String>()
    val rangeRequests = CopyOnWriteArrayList<String>()
    private val worker = thread(isDaemon = true, name = "resolution-media-fixture") {
        while (!server.isClosed) {
            try {
                server.accept().use { peer ->
                    peer.soTimeout = 2_000
                    val reader = peer.getInputStream().bufferedReader()
                    val line = reader.readLine() ?: return@use
                    val headers = generateSequence(reader::readLine).takeWhile(String::isNotEmpty).toList()
                    val (method, path) = line.split(' ', limit = 3)
                    requests += "$method $path"
                    val range = headers.firstOrNull { it.startsWith("Range: bytes=", ignoreCase = true) }
                        ?.substringAfter('=')
                    if (range != null) rangeRequests += "$path $range"
                    val start = range?.substringBefore('-')?.toInt() ?: 0
                    if (range == "0-${AUDIO_PREFIX_PROBE_BYTES - 1}") {
                        prefixRequests += path
                        if (path.startsWith("/verified-slow-probe-") || path.startsWith("/chapter-slow-probe-")) {
                            Thread.sleep(1_000)
                        }
                    }
                    val (mime, body) = when {
                        path.startsWith("/page-") || method == "HEAD" && path.startsWith("/head-page-") -> "text/html" to html
                        path.startsWith("/opaque-page-") -> "application/octet-stream" to html
                        path.startsWith("/preview-") -> "audio/mpeg" to shortMp3
                        path.startsWith("/unindexed-") -> "audio/mpeg" to unindexedMp3
                        path.startsWith("/empty-chapter-") -> "audio/mpeg" to byteArrayOf()
                        path.startsWith("/chapter-") || path == "/song.mp3" -> "audio/mpeg" to fullMp3
                        path.startsWith("/lower-") || path.startsWith("/range-unavailable-") -> "audio/mpeg" to fullMp3
                        path.startsWith("/mp3-256-") -> "audio/mpeg" to midBitrateMp3
                        path.startsWith("/mp3-320-") -> "audio/mpeg" to highBitrateMp3
                        path.startsWith("/verified-16-") -> "audio/flac" to flac16
                        path == "/verified-quota-pressure.flac" -> "audio/flac" to quotaPressureFlac
                        path.startsWith("/verified-") || path.startsWith("/range-forbidden-") -> "audio/flac" to fullFlac
                        path.startsWith("/head-page-") || path.startsWith("/get-only-") -> "audio/flac" to fullFlac
                        else -> "application/octet-stream" to unknown
                    }
                    val status = when {
                        path.startsWith("/missing-chapter-") -> "404 Not Found"
                        path.startsWith("/expired-chapter-") -> "410 Gone"
                        path == "/expired-playback-link.flac" -> "403 Forbidden"
                        path == "/verified-partial.flac" && start > 0 -> "403 Forbidden"
                        path == "/verified-quota-pressure.flac" && start > 0 -> "403 Forbidden"
                        path.startsWith("/temporary-error-") -> "503 Service Unavailable"
                        method == "HEAD" && path.startsWith("/get-only-") -> "405 Method Not Allowed"
                        range != null && path.startsWith("/range-forbidden-") -> "403 Forbidden"
                        range != null && (path.startsWith("/range-unavailable-") || start >= body.size) -> "416 Range Not Satisfiable"
                        range != null && mime.startsWith("audio/") -> "206 Partial Content"
                        else -> "200 OK"
                    }
                    val length = when {
                        status.startsWith("206") -> minOf(body.lastIndex, range!!.substringAfter('-').toIntOrNull() ?: body.lastIndex) - start + 1
                        status.startsWith("200") -> body.size
                        else -> 0
                    }
                    val contentRange = if (status.startsWith("206")) "Content-Range: bytes $start-${start + length - 1}/${body.size}\r\n" else ""
                    val output = peer.getOutputStream()
                    output.write(("HTTP/1.1 $status\r\nContent-Type: $mime\r\n" +
                        "${contentRange}Content-Length: $length\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    if (method == "HEAD" || length == 0) return@use
                    if (path == "/verified-drop.flac" && range == null) {
                        output.write(body, 0, 131_072)
                    } else if (path == "/verified-hold.flac" && range == null) {
                        // 缓冲足以进入 READY，余下正文悬挂，直到拖动取消旧连接。
                        output.write(body, 0, 170_000)
                        output.flush()
                        peer.soTimeout = 6_000
                        peer.getInputStream().read()
                    } else {
                        output.write(body, if (status.startsWith("206")) start else 0, length)
                    }
                }
            } catch (_: IOException) {
                // 竞速结束可能先取消客户端；下一条连接仍要正常服务。
            }
        }
    }

    private fun fixture(name: String) =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name").use { it.readBytes() }

    override fun close() {
        server.close()
        worker.join(2_500)
    }
}
