package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** 常驻Media3 PCM节点：主线程只发布目标，全部滤波/淡化状态留在音频线程。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmEffectsAudioProcessor(
    initialPreset: AudioEffects.Preset = AudioEffects.preset(AudioEffects.OFF),
    private val report: (AudioEffects.State) -> Unit = {},
) : BaseAudioProcessor() {
    private class Selection(val preset: AudioEffects.Preset)
    private val requestLock = Any()
    @Volatile private var selection = Selection(initialPreset)
    val requestedPreset get() = selection.preset
    // 仅由播放线程在输入处理结束后读取，未完成淡化时不确认目标音色。
    var renderedPreset: AudioEffects.Preset? = null
        private set
    @Volatile private var configured = false
    private var lastReported: AudioEffects.State? = null
    var retainHistoryOnNextFlush = false
    private var engine: PcmEffectsEngine? = null
    private var floatBlock = FloatArray(0)
    private var byteBlock = ByteArray(0)

    fun select(preset: AudioEffects.Preset) = synchronized(requestLock) {
        val phase = lastReported?.phase
        if (preset == selection.preset && (phase == AudioEffects.Phase.Applied || phase == AudioEffects.Phase.Applying)) {
            return@synchronized
        }
        selection = Selection(preset)
        publish(selection, if (configured) AudioEffects.Phase.Applying else AudioEffects.Phase.Idle)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT) ||
            inputAudioFormat.sampleRate !in PCM_PROCESSING_RATES || inputAudioFormat.channelCount !in 1..8) {
            publish(selection, AudioEffects.Phase.Failed, "不支持的PCM格式")
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        // 即使off也保持节点活动，预设热切不需要重建AudioSink/flush，off输出走原始字节复制。
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        renderedPreset = null
        val retainHistory = retainHistoryOnNextFlush
        retainHistoryOnNextFlush = false
        // Media3 Pipeline在reset时先flush；尚未配置/配置失败时不能用无效格式建立DSP。
        if (inputAudioFormat == AudioProcessor.AudioFormat.NOT_SET || inputAudioFormat != outputAudioFormat) {
            onReset()
            return
        }
        val request = selection
        val rate = inputAudioFormat.sampleRate
        val channels = inputAudioFormat.channelCount
        val current = engine
        if (current != null && current.sampleRate == rate && current.channelCount == channels) {
            // Sonic 切速仅重配时间拉伸器，同一 PCM 流的滤波器和混响应继续使用已有样本。
            if (!retainHistory) current.reset(request.preset)
        } else {
            engine = PcmEffectsEngine(rate, channels, request.preset)
        }
        configured = true
        publish(request, AudioEffects.Phase.Idle)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val request = selection
        try {
            val processor = checkNotNull(engine) { "PCM处理器尚未配置" }
            val frameBytes = inputAudioFormat.bytesPerFrame
            val totalBytes = inputBuffer.remaining()
            check(totalBytes % frameBytes == 0) { "PCM帧不完整" }
            processor.request(request.preset)
            val output = replaceOutputBuffer(totalBytes)
            val encoding = inputAudioFormat.encoding
            val channels = inputAudioFormat.channelCount
            if (processor.isBypassed) {
                output.put(inputBuffer).flip()
            } else if (encoding == C.ENCODING_PCM_FLOAT) {
                val totalFrames = totalBytes / frameBytes
                val totalSamples = totalFrames * channels
                if (floatBlock.size < totalSamples) floatBlock = FloatArray(totalSamples)
                inputBuffer.asFloatBuffer().get(floatBlock, 0, totalSamples)
                inputBuffer.position(inputBuffer.limit())
                processor.processBlock(floatBlock, totalFrames)
                output.asFloatBuffer().put(floatBlock, 0, totalSamples)
                output.position(0)
                output.limit(totalBytes)
            } else {
                output.put(inputBuffer).flip()
                val totalFrames = totalBytes / frameBytes
                val totalSamples = totalFrames * channels
                if (byteBlock.size < totalBytes) byteBlock = ByteArray(totalBytes)
                if (floatBlock.size < totalSamples) floatBlock = FloatArray(totalSamples)
                output.get(byteBlock, 0, totalBytes)
                val bytes = byteBlock
                val floats = floatBlock
                when (encoding) {
                    C.ENCODING_PCM_16BIT -> {
                        var bi = 0
                        for (si in 0 until totalSamples) {
                            val s = ((bytes[bi].toInt() and 0xFF) or (bytes[bi + 1].toInt() shl 8)).toShort()
                            floats[si] = (s / 32768.0).toFloat()
                            bi += 2
                        }
                    }
                    C.ENCODING_PCM_24BIT -> {
                        var bi = 0
                        for (si in 0 until totalSamples) {
                            val v = (bytes[bi].toInt() and 0xFF) or
                                ((bytes[bi + 1].toInt() and 0xFF) shl 8) or
                                (bytes[bi + 2].toInt() shl 16)
                            floats[si] = (v / 8388608.0).toFloat()
                            bi += 3
                        }
                    }
                    C.ENCODING_PCM_32BIT -> {
                        var bi = 0
                        for (si in 0 until totalSamples) {
                            val v = (bytes[bi].toInt() and 0xFF) or
                                ((bytes[bi + 1].toInt() and 0xFF) shl 8) or
                                ((bytes[bi + 2].toInt() and 0xFF) shl 16) or
                                (bytes[bi + 3].toInt() shl 24)
                            floats[si] = (v / 2147483648.0).toFloat()
                            bi += 4
                        }
                    }
                    else -> error("无效的 PCM 编码 $encoding")
                }
                if (processor.processBlock(floats, totalFrames)) {
                    val modStart = processor.modifiedStartFrame
                    val modEnd = processor.modifiedEndFrame
                    val startSample = modStart * channels
                    val endSample = modEnd * channels
                    val startByte = modStart * frameBytes
                    val byteCount = (modEnd - modStart) * frameBytes
                    when (encoding) {
                        C.ENCODING_PCM_16BIT -> {
                            var bi = startByte
                            for (si in startSample until endSample) {
                                val f = floats[si]
                                val d = if (f.isFinite()) f.toDouble() else 0.0
                                val v = (d * 32768.0).roundToInt().coerceIn(-32768, 32767)
                                bytes[bi] = v.toByte()
                                bytes[bi + 1] = (v shr 8).toByte()
                                bi += 2
                            }
                        }
                        C.ENCODING_PCM_24BIT -> {
                            var bi = startByte
                            for (si in startSample until endSample) {
                                val f = floats[si]
                                val d = if (f.isFinite()) f.toDouble() else 0.0
                                val v = (d * 8388608.0).roundToInt().coerceIn(-8388608, 8388607)
                                bytes[bi] = v.toByte()
                                bytes[bi + 1] = (v shr 8).toByte()
                                bytes[bi + 2] = (v shr 16).toByte()
                                bi += 3
                            }
                        }
                        C.ENCODING_PCM_32BIT -> {
                            var bi = startByte
                            for (si in startSample until endSample) {
                                val f = floats[si]
                                val d = if (f.isFinite()) f.toDouble() else 0.0
                                val v = (d * 2147483648.0).roundToInt()
                                bytes[bi] = v.toByte()
                                bytes[bi + 1] = (v shr 8).toByte()
                                bytes[bi + 2] = (v shr 16).toByte()
                                bytes[bi + 3] = (v shr 24).toByte()
                                bi += 4
                            }
                        }
                        else -> error("无效的 PCM 编码 $encoding")
                    }
                    output.position(startByte)
                    output.put(bytes, startByte, byteCount)
                }
                output.position(0)
                output.limit(totalBytes)
            }
            renderedPreset = request.preset.takeIf { processor.settledPresetId == it.id }
            publish(request, if (renderedPreset != null) {
                AudioEffects.Phase.Applied
            } else AudioEffects.Phase.Applying)
        } catch (error: RuntimeException) {
            renderedPreset = null
            publish(request, AudioEffects.Phase.Failed, error.message ?: "PCM音效处理失败")
            throw error
        }
    }

    override fun onReset() {
        renderedPreset = null
        retainHistoryOnNextFlush = false
        configured = false
        engine = null
        floatBlock = FloatArray(0)
        byteBlock = ByteArray(0)
        publish(selection, AudioEffects.Phase.Idle)
    }

    private fun publish(request: Selection, phase: AudioEffects.Phase, message: String? = null) = synchronized(requestLock) {
        // select与状态回报共用短锁，旧buffer完成不得把新请求覆盖为“已启用”。
        if (selection !== request) return@synchronized
        val next = AudioEffects.State(request.preset, phase, message)
        if (lastReported != next) {
            lastReported = next
            report(next)
        }
    }
}

/** 按既有字宽读取样本。观察播放数据时校正字节序，不改变缓冲区。 */
internal fun ByteBuffer.pcmSample(offset: Int, encoding: Int, swapBytes: Boolean = false): Double = when (encoding) {
    C.ENCODING_PCM_FLOAT -> if (swapBytes) Float.fromBits(Integer.reverseBytes(getInt(offset))).toDouble()
        else getFloat(offset).toDouble()
    C.ENCODING_PCM_16BIT -> pcmShort(offset, swapBytes) / 32768.0
    C.ENCODING_PCM_24BIT -> ((pcmShort(offset, swapBytes).toInt() and 65535) or
        (get(offset + 2).toInt() shl 16)) / 8388608.0
    C.ENCODING_PCM_32BIT -> getInt(offset).let { if (swapBytes) Integer.reverseBytes(it) else it } / 2147483648.0
    else -> error("无效的 PCM 编码 $encoding")
}

private fun ByteBuffer.pcmShort(offset: Int, swapBytes: Boolean): Short =
    getShort(offset).let { if (swapBytes) java.lang.Short.reverseBytes(it) else it }

internal fun ByteBuffer.putPcmSample(offset: Int, encoding: Int, sample: Double) {
    val safe = if (sample.isFinite()) sample else 0.0
    when (encoding) {
        C.ENCODING_PCM_FLOAT -> putFloat(offset, safe.toFloat())
        C.ENCODING_PCM_16BIT -> putShort(offset, (safe * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
        C.ENCODING_PCM_24BIT -> {
            val value = (safe * 8388608).roundToInt().coerceIn(-8388608, 8388607)
            putShort(offset, value.toShort())
            put(offset + 2, (value shr 16).toByte())
        }
        C.ENCODING_PCM_32BIT -> putInt(offset, (safe * 2147483648.0).roundToInt())
        else -> error("无效的 PCM 编码 $encoding")
    }
}
