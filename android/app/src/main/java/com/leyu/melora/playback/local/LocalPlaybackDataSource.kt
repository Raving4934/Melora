package com.leyu.melora.playback.local

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.wav.WavExtractor
import com.leyu.melora.playback.TrackRegistry

/** 在文件读租约内打开扩展格式，常见格式和网络请求原样交给默认数据源。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlaybackDataSource(
    private val context: Context,
    private val upstream: DataSource,
) : DataSource {
    private val pcm = PcmSource()
    private var active: DataSource = upstream

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
        pcm.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        if (uri.scheme == "file" || uri.scheme == "content") {
            val resolution = dataSpec.customData as? TrackRegistry.Resolution
            val song = resolution?.localFile ?: LocalMediaStore.findByUri(uri.toString())
            val type = song?.mimeType ?: if (uri.scheme == "content") {
                runCatching { context.contentResolver.getType(uri) }.getOrNull()
            } else null
            if (needsNativeProbe(uri, type, song?.probedDocumentName)) {
                val audio = DecodedAudio.open(context, uri, playback = true)
                if (audio != null) {
                    pcm.audio = audio
                    active = pcm
                    resolution?.decodedSource = audio.metadata.spec
                }
            }
        }
        return active.open(dataSpec)
    }

    override fun getUri(): Uri? = active.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
    override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)
    override fun close() {
        try { active.close() } finally { active = upstream }
    }

    private class PcmSource : BaseDataSource(false) {
        var audio: DecodedAudio? = null
        private var current: Uri? = null
        private var remaining = 0L
        private var headers: Map<String, List<String>> = emptyMap()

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
            headers = NativePcmHeaders(stream.replayGainMetadata())
            transferStarted(dataSpec)
            return if (dataSpec.length == C.LENGTH_UNSET.toLong()) remaining else dataSpec.length
        }

        override fun getUri(): Uri? = current
        override fun getResponseHeaders(): Map<String, List<String>> = headers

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
            headers = emptyMap()
            if (current != null) {
                current = null
                transferEnded()
            }
        }
    }
}

/** Media3 把当前数据源的响应交给提取器工厂。标签随打开的原生 PCM 流进入音轨格式。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class NativePcmHeaders(val metadata: Metadata?) : AbstractMap<String, List<String>>() {
    override val entries = emptySet<Map.Entry<String, List<String>>>()
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlaybackExtractors : ForwardingExtractorsFactory(DefaultExtractorsFactory()) {
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val pcm = responseHeaders as? NativePcmHeaders
            ?: return super.createExtractors(uri, responseHeaders)
        val wav = WavExtractor()
        val metadata = pcm.metadata ?: return arrayOf(wav)
        return arrayOf(object : ForwardingExtractor(wav) {
            override fun init(output: ExtractorOutput) {
                super.init(object : ForwardingExtractorOutput(output) {
                    override fun track(id: Int, type: Int) =
                        object : ForwardingTrackOutput(super.track(id, type)) {
                            override fun format(format: Format) {
                                val merged = format.metadata?.copyWithAppendedEntriesFrom(metadata) ?: metadata
                                super.format(format.buildUpon().setMetadata(merged).build())
                            }
                        }
                })
            }
        })
    }
}
