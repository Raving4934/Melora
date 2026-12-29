package com.leyu.melora.playback.local

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.OpusUtil
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.wav.WavExtractor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun isValidDsdByteRate(byteRate: Int): Boolean {
    val multiple = when {
        byteRate % 44_100 == 0 -> byteRate / 44_100
        byteRate % 48_000 == 0 -> byteRate / 48_000
        else -> return false
    }
    return multiple in 8..128 && Integer.bitCount(multiple) == 1
}

// 预热位置必须同时作用于首次选轨、缓冲内拖动与重新打开文件。播放器时钟始终使用用户目标。
@androidx.annotation.OptIn(UnstableApi::class)
internal fun playbackSources(data: DataSource.Factory): MediaSource.Factory {
    val sources = DefaultMediaSourceFactory(data, PlaybackExtractors())
    return object : MediaSource.Factory by sources {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource =
            object : WrappingMediaSource(sources.createMediaSource(mediaItem)) {
                override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long) =
                    AudioPeriod(super.createPeriod(id, allocator, startPositionUs))

                override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as AudioPeriod).source)
            }
    }
}

internal object IndexedMp3

@androidx.annotation.OptIn(UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)
private class AudioPeriod(val source: MediaPeriod) : MediaPeriod by source, MediaPeriod.Callback {
    private lateinit var callback: MediaPeriod.Callback
    private var mp3 = false

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        source.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this)
    override fun onContinueLoadingRequested(source: MediaPeriod) = callback.onContinueLoadingRequested(this)
    override fun setUsesStreamPrerollFlags() = source.setUsesStreamPrerollFlags()
    override fun setEndPositionUs(endPositionUs: Long) = source.setEndPositionUs(endPositionUs)

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray,
        streams: Array<out SampleStream?>, streamResetFlags: BooleanArray, positionUs: Long,
    ): Long {
        mp3 = selections.any { it?.selectedFormat?.customData === IndexedMp3 }
        return locate(positionUs) { source.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, it) }
    }

    override fun seekToUs(positionUs: Long) = locate(positionUs, source::seekToUs)

    private inline fun locate(positionUs: Long, load: (Long) -> Long): Long {
        if (!mp3 || positionUs <= 0) return load(positionUs)
        // Layer III 需要恢复位储存器及合成滤波器状态。队列还会丢掉跨越预热起点的整包。
        val start = (positionUs - 250_000L).coerceAtLeast(0)
        val actual = load(start)
        return if (actual == start) positionUs else actual
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class PlaybackExtractors : ExtractorsFactory {
    private val defaults = DefaultExtractorsFactory()

    override fun createExtractors() = build(false)

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        // 线上地址和缓存沿用源定位表，不能为一次拖动下载整个前缀。
        val stream = responseHeaders as? LocalStreamInfo
        return build(stream != null || uri.scheme == "file" || uri.scheme == "content", stream)
    }

    private fun build(local: Boolean, stream: LocalStreamInfo? = null): Array<Extractor> {
        val base = defaults.createExtractors()
        return Array(base.size + 1) { index ->
            if (index == 0) return@Array MeloraDsdExtractor()
            when (val extractor = base[index - 1]) {
                is Mp3Extractor -> GaplessMp3Extractor(extractor, local, stream)
                is WavExtractor, is FlacExtractor, is OggExtractor, is MatroskaExtractor, is Mp4Extractor, is FragmentedMp4Extractor ->
                    SampleAccurateExtractor(extractor)
                else -> extractor
            }
        }
    }
}

// SampleQueue 对可独立解码的格式会整包跳过定位点。保留覆盖目标的包，交给渲染器按样本裁剪。
private const val MELORA_FLAC_MIME_TYPE = "audio/x-melora-flac"
private const val MELORA_PCM_MIME_TYPE = "audio/x-melora-pcm"
internal val Format.sourceMimeType: String?
    get() = when (sampleMimeType) {
        MELORA_FLAC_MIME_TYPE -> MimeTypes.AUDIO_FLAC
        MELORA_PCM_MIME_TYPE -> MimeTypes.AUDIO_RAW
        else -> sampleMimeType
    }

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.outputFormat(decodedRate: Int = sampleRate): Format = when {
    sampleMimeType == MELORA_PCM_MIME_TYPE -> buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW).build()
    // 隐式 SBR 以 AAC 核心采样率记录首尾填充，解码器实际按双倍采样率交付 PCM。
    sampleMimeType == MimeTypes.AUDIO_AAC && codecs == "mp4a.40.2" && sampleRate > 0 &&
        decodedRate.toLong() == 2L * sampleRate && maxOf(encoderDelay, encoderPadding) in 1..Int.MAX_VALUE / 2 ->
        buildUpon().setEncoderDelay(encoderDelay * 2).setEncoderPadding(encoderPadding * 2).build()
    else -> this
}

internal data class PcmTrackEnd(val timeUs: Long, val preSkipUs: Long = 0)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.withPcmEnd(durationUs: Long): Format {
    if (durationUs <= 0 || customData != null || encoderPadding != 0) return this
    // MP4 若已通过编辑列表跳过首包，延迟为零，仍须按音轨时长裁尾。Ogg 计数和包时间戳均含预跳过帧。
    val end = when {
        sampleMimeType == MimeTypes.AUDIO_AAC && codecs == "mp4a.40.2" && sampleRate > 0 && encoderDelay >= 0 ->
            PcmTrackEnd(durationUs + Util.sampleCountToDurationUs(encoderDelay.toLong(), sampleRate))
        encoderDelay != 0 -> return this
        sampleMimeType == MimeTypes.AUDIO_OPUS -> {
            val header = initializationData.firstOrNull() ?: return this
            if (header.size < 12) return this
            val skipUs = Util.sampleCountToDurationUs(OpusUtil.getPreSkipSamples(header).toLong(), OpusUtil.SAMPLE_RATE)
            PcmTrackEnd(durationUs, skipUs)
        }
        sampleMimeType == MimeTypes.AUDIO_VORBIS -> PcmTrackEnd(durationUs)
        else -> return this
    }
    return if (end.timeUs > end.preSkipUs) buildUpon().setCustomData(end).build() else this
}

/** Xing 表只能估算字节位置。本地按实际包建立稀疏索引，未走过的区间只跳读，不送解码。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class GaplessMp3Extractor(
    source: Mp3Extractor, private val local: Boolean, private val stream: LocalStreamInfo?,
) : ForwardingExtractor(source) {
    private var readingHeader = true
    private var inputSize = C.LENGTH_UNSET.toLong()
    private var persistent: Mp3SeekCache.Session? = null
    private var index: IndexSeekMap? = null
    private var anchorUs = C.TIME_UNSET
    private var correctionUs = 0L
    private var discardUntilUs = C.TIME_UNSET
    private val discard get() = discardUntilUs != C.TIME_UNSET
    private var scanInput: ExtractorInput? = null

    override fun init(output: ExtractorOutput) {
        if (!local) return super.init(output)
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                if (!seekMap.isSeekable) return super.seekMap(seekMap)
                val first = seekMap.getSeekPoints(0).first.position
                val map = index ?: run {
                    persistent = stream?.let { Mp3SeekCache.open(it, inputSize, first, seekMap.durationUs) }
                    persistent?.index ?: IndexSeekMap(longArrayOf(first), longArrayOf(0L), seekMap.durationUs)
                }
                map.durationUs = seekMap.durationUs
                index = map
                super.seekMap(map)
            }

            override fun track(id: Int, type: Int): TrackOutput {
                val target = super.track(id, type)
                return if (type == C.TRACK_TYPE_AUDIO) Frames(target) else target
            }
        })
    }

    private inner class Frames(output: TrackOutput) : ForwardingTrackOutput(output) {
        private var endPosition = 0L

        override fun format(format: Format) {
            val mp3 = index != null && format.sampleMimeType == MimeTypes.AUDIO_MPEG
            super.format(if (mp3) format.buildUpon().setCustomData(IndexedMp3).build() else format)
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean): Int {
            val stream = input as ExtractorInput
            val count = if (discard) stream.skip(length) else super.sampleData(input, length, allowEndOfInput)
            endPosition = stream.position
            return count
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            // 重开后的首个时间戳来自 Xing 反查，以锚点校准，后续包仍按解封装器的累计样本数计时。
            if (anchorUs != C.TIME_UNSET) {
                correctionUs = anchorUs - timeUs
                anchorUs = C.TIME_UNSET
            }
            val time = timeUs + correctionUs
            val map = index
            if (map != null && !map.isTimeUsInIndex(time, C.MICROS_PER_SECOND)) {
                map.addSeekPoint(time, endPosition - size)
                persistent?.append(time, endPosition - size, discard)
            }
            if (!discard) super.sampleMetadata(time, flags, size, offset, cryptoData)
            if (discard && time >= discardUntilUs) {
                stopScan()
                persistent?.save()
            }
        }
    }

    private fun stopScan() {
        discardUntilUs = C.TIME_UNSET
        if (scanInput == null) return
        scanInput = null
        stream?.setMp3ScanReadAhead?.invoke(false)
    }

    override fun seek(position: Long, timeUs: Long) {
        anchorUs = index?.getTimeUs(position) ?: C.TIME_UNSET
        val targetUs = timeUs - 100_000L
        if (anchorUs != C.TIME_UNSET && anchorUs < targetUs) {
            discardUntilUs = targetUs
        } else {
            stopScan()
        }
        super.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // 读失败续传时 Media3 会重开数据源并替换输入，但不一定再次调用 seek。
        if (discard && stream != null && scanInput !== input) {
            scanInput = input
            stream.setMp3ScanReadAhead(true)
        }
        if (!readingHeader) return super.read(input, seekPosition).also {
            if (it == RESULT_END_OF_INPUT) {
                stopScan()
                persistent?.save()
            }
        }
        // Media3 1.11.2 对部分编码器重复补偿 529 帧（androidx/media#3425），仅修改首帧探测副本。
        inputSize = input.length
        val headerInput = object : ExtractorInput by input {
            override fun peekFully(target: ByteArray, offset: Int, length: Int) {
                input.peekFully(target, offset, length)
                if (offset == 0 && length == target.size) target.useRawXingTrim()
            }
        }
        return super.read(headerInput, seekPosition).also { readingHeader = false }
    }

    override fun release() {
        stopScan()
        persistent?.save()
        super.release()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun ByteArray.useRawXingTrim() {
    if (size < 4) return
    val buffer = ByteBuffer.wrap(this)
    val header = MpegAudioUtil.Header()
    if (!header.setForHeaderData(buffer.int) || header.frameSize != size) return
    val xing = when {
        header.version == 3 -> if (header.channels == 1) 21 else 36
        else -> if (header.channels == 1) 13 else 21
    }
    if (size < xing + 8) return
    val signature = String(this, xing, 4, Charsets.US_ASCII)
    if (signature != "Xing" && signature != "Info") return
    // 可选的帧数、字节数和质量字段各 4 字节，目录表 100 字节。
    val flags = buffer.getInt(xing + 4)
    val tag = xing + 8 + (flags and 0x0B).countOneBits() * 4 + if (flags and 4 != 0) 100 else 0
    if (size < tag + 24) return
    when (String(this, tag, 4, Charsets.US_ASCII)) {
        "LAME", "Lavc", "Lavf" -> this[tag] = 0
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SampleAccurateExtractor(source: Extractor) : ForwardingExtractor(source) {
    private val mp4 = source is Mp4Extractor
    private val ogg = source is OggExtractor

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                val target = super.track(id, type)
                if (type != C.TRACK_TYPE_AUDIO) return target
                return object : ForwardingTrackOutput(target) {
                    private var durationUs = C.TIME_UNSET
                    private var oggFormat: Format? = null

                    override fun durationUs(durationUs: Long) {
                        this.durationUs = durationUs
                        super.durationUs(durationUs)
                        // Ogg 先给格式，读完末页才知道最后一个有效采样的位置。
                        oggFormat?.let { super.format(it.withPcmEnd(durationUs)) }
                    }

                    override fun format(format: Format) {
                        val type = when (format.sampleMimeType) {
                            MimeTypes.AUDIO_FLAC -> MELORA_FLAC_MIME_TYPE
                            MimeTypes.AUDIO_RAW -> MELORA_PCM_MIME_TYPE
                            else -> {
                                if (ogg) {
                                    // Ogg 从命中包开始送样，没有另送 80 ms 预热包。刷新解码器后也只跳过首包延迟。
                                    val data = format.initializationData
                                    val input = if (format.sampleMimeType == MimeTypes.AUDIO_OPUS && data.size == 3) {
                                        format.buildUpon().setInitializationData(listOf(data[0], data[1], data[1])).build()
                                    } else format
                                    oggFormat = input
                                    return super.format(input.withPcmEnd(durationUs))
                                }
                                val timed = mp4 && format.sampleMimeType == MimeTypes.AUDIO_AAC
                                return super.format(if (timed) format.withPcmEnd(durationUs) else format)
                            }
                        }
                        super.format(format.buildUpon().setSampleMimeType(type).build())
                    }
                }
            }
        })
    }
}

/** 解封装内部 MDSD 原始 DSD 流，绝不将 DSD 码流伪装成 PCM WAV 交给平台混音器。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MeloraDsdExtractor : Extractor {
    private var output: ExtractorOutput? = null
    private var trackOutput: TrackOutput? = null
    private var headerParsed = false
    private var dsdByteRate = 0
    private var channels = 0
    private var totalFrames = 0L
    private var payloadBytes = 0L
    private var positionBytes = 0L
    private val readBuffer = ByteArray(CHUNK_BYTES)

    override fun sniff(input: ExtractorInput): Boolean {
        val magic = ByteArray(4)
        if (!input.peekFully(magic, 0, 4, true)) return false
        return magic[0] == MAGIC[0] && magic[1] == MAGIC[1] && magic[2] == MAGIC[2] && magic[3] == MAGIC[3]
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!headerParsed) {
            val header = ByteArray(MELORA_DSD_HEADER_SIZE)
            input.readFully(header, 0, header.size)
            parseHeader(header)
            headerParsed = true
            val out = checkNotNull(output)
            val durationUs = Util.scaleLargeTimestamp(totalFrames, C.MICROS_PER_SECOND, dsdByteRate.toLong())
            out.seekMap(DsdSeekMap(dsdByteRate, channels, totalFrames, durationUs))
            out.endTracks()
            checkNotNull(trackOutput).format(
                Format.Builder()
                    .setSampleMimeType(MELORA_DSD_MIME_TYPE)
                    .setSampleRate(dsdByteRate)
                    .setChannelCount(channels)
                    .setAverageBitrate(dsdByteRate * channels * 8)
                    .setMaxInputSize(CHUNK_BYTES)
                    .build(),
            )
            return Extractor.RESULT_CONTINUE
        }

        if (positionBytes >= payloadBytes) return Extractor.RESULT_END_OF_INPUT
        // 块长和总长度都按双声道字节帧对齐。短读由 ExtractorInput 补齐，提前 EOF 必须上报。
        val size = minOf(CHUNK_BYTES.toLong(), payloadBytes - positionBytes).toInt()
        input.readFully(readBuffer, 0, size)
        val frameIndex = positionBytes / channels
        val timeUs = Util.scaleLargeTimestamp(frameIndex, C.MICROS_PER_SECOND, dsdByteRate.toLong())
        val track = checkNotNull(trackOutput)
        track.sampleData(ParsableByteArray(readBuffer, size), size)
        track.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        positionBytes += size
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (!headerParsed || channels <= 0) {
            positionBytes = 0L
            return
        }
        val rawOffset = (position - MELORA_DSD_HEADER_SIZE).coerceIn(0L, payloadBytes)
        positionBytes = (rawOffset / channels) * channels
    }

    override fun release() = Unit

    private fun parseHeader(header: ByteArray) {
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) {
            if (bb.get() != MAGIC[i]) throw IOException("Invalid MDSD magic")
        }
        val version = bb.int
        val rate = bb.int
        val ch = bb.int
        val frames = bb.long
        if (version != 1 || ch != 2 || !isValidDsdByteRate(rate) || frames <= 0L || frames > Long.MAX_VALUE / ch) {
            throw IOException("Invalid MDSD header: v=$version ch=$ch rate=$rate frames=$frames")
        }
        dsdByteRate = rate
        channels = ch
        totalFrames = frames
        payloadBytes = frames * ch
        positionBytes = 0L
    }

    private class DsdSeekMap(
        private val dsdByteRate: Int,
        private val channels: Int,
        private val totalFrames: Long,
        private val durationUs: Long,
    ) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = durationUs

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val clampedTimeUs = timeUs.coerceIn(0L, durationUs)
            val targetFrame = Util.scaleLargeTimestamp(clampedTimeUs, dsdByteRate.toLong(), C.MICROS_PER_SECOND)
                .coerceIn(0L, totalFrames)
            val resolvedTimeUs = Util.scaleLargeTimestamp(targetFrame, C.MICROS_PER_SECOND, dsdByteRate.toLong())
            val position = MELORA_DSD_HEADER_SIZE + targetFrame * channels
            return SeekMap.SeekPoints(SeekPoint(resolvedTimeUs, position))
        }
    }

    private companion object {
        val MAGIC = "MDSD".toByteArray(Charsets.US_ASCII)
        const val CHUNK_BYTES = 16_384
    }
}
