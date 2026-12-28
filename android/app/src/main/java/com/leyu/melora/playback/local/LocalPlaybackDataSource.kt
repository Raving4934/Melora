package com.leyu.melora.playback.local

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.leyu.melora.playback.TrackRegistry
import java.io.IOException

// 提取器收到的是队列的虚拟 URI。随本次 open 的响应传递真实文件，避免下一播放期换源后认错文件。
// 不添加任何 HTTP 字段，网络返回的同名字符串也不能使在线音源进入本地扫描。
internal class LocalStreamInfo(
    val context: Context, val uri: Uri, val openedAtMs: Long, headers: Map<String, List<String>>,
) : AbstractMap<String, List<String>>() {
    override val entries = headers.entries
}

/** 在文件读租约内打开扩展格式，常见格式和网络请求原样交给默认数据源。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlaybackDataSource(
    private val context: Context,
    private val upstream: DataSource,
) : DataSource {
    private class CueSelection(val resolution: TrackRegistry.Resolution, val layout: DecodedAudio.Layout?)

    private val pcm = PcmSource()
    private var active: DataSource = upstream
    private var cueSelection: CueSelection? = null
    private var localStream: LocalStreamInfo? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
        pcm.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        var selection: CueSelection? = null
        if (uri.scheme == "file" || uri.scheme == "content") {
            val resolution = dataSpec.customData as? TrackRegistry.Resolution
            val cue = resolution?.takeIf { it.cue }
            val previous = cueSelection?.takeIf { it.resolution === cue }
            val audio = if (previous != null) {
                // 重开的字节位置来自此播放期的 seekMap，沿用首次成功打开的布局。
                previous.layout?.let { layout ->
                    DecodedAudio.open(context, uri, playback = true, cue = true, knownLayout = layout)
                        ?: throw IOException("本地分轨音频无法重新打开")
                }
            } else {
                val song = resolution?.localFile ?: LocalMediaStore.findByUri(uri.toString())
                val type = song?.mimeType ?: if (uri.scheme == "content") {
                    runCatching { context.contentResolver.getType(uri) }.getOrNull()
                } else null
                val decoded = if (needsNativeProbe(uri, type, song?.probedDocumentName, cue != null)) {
                    DecodedAudio.open(context, uri, playback = true, cue = cue != null)
                } else null
                selection = cue?.let { CueSelection(it, decoded?.layout) }
                decoded
            }
            if (audio != null) {
                pcm.audio = audio
                active = pcm
                resolution?.decodedSource = audio.metadata.spec
            }
        }
        val openedAtMs = System.currentTimeMillis()
        val length = active.open(dataSpec)
        if (uri.scheme == "file" || uri.scheme == "content") {
            localStream = LocalStreamInfo(context, uri, openedAtMs, active.responseHeaders)
        }
        if (selection != null) cueSelection = selection
        return length
    }

    override fun getUri(): Uri? = active.uri
    override fun getResponseHeaders(): Map<String, List<String>> = localStream ?: active.responseHeaders
    override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)
    override fun close() {
        localStream = null
        try { active.close() } finally { active = upstream }
    }

    private class PcmSource : BaseDataSource(false) {
        var audio: DecodedAudio? = null
        private var current: Uri? = null
        private var remaining = 0L

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val stream = requireNotNull(audio)
            if (dataSpec.position > stream.length) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            stream.seek(dataSpec.position)
            remaining = stream.length - dataSpec.position
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
            current = dataSpec.uri
            transferStarted(dataSpec)
            return if (dataSpec.length == C.LENGTH_UNSET.toLong()) remaining else dataSpec.length
        }

        override fun getUri(): Uri? = current

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val read = audio?.read(buffer, offset, minOf(remaining, length.toLong()).toInt()) ?: return C.RESULT_END_OF_INPUT
            if (read > 0) {
                remaining -= read
                bytesTransferred(read)
            }
            return read
        }

        override fun close() {
            audio?.close()
            audio = null
            if (current != null) {
                current = null
                transferEnded()
            }
        }
    }
}
