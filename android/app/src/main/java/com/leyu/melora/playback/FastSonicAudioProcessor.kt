package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Media3 负责串行调度与时钟，Rust 侧持有当前流的音高、插值和未处理帧。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FastSonicAudioProcessor : AudioProcessor {
    private var pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
    private var speed = 1f
    private var pitch = 1f
    private var pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var streamSpeed = 1f
    private var streamPitch = 1f
    private var handle = 0L
    private var pendingBytes = 0L
    private var readableBytes = 0
    private var buffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputBytes = 0L
    private var outputBytes = 0L
    private var inputEnded = false

    fun setSpeed(speed: Float) {
        require(speed.isFinite() && speed > 0f)
        this.speed = speed
    }

    fun setPitch(pitch: Float) {
        require(pitch.isFinite() && pitch > 0f)
        this.pitch = pitch
    }

    fun setOutputSampleRateHz(sampleRateHz: Int) {
        require(sampleRateHz == SAMPLE_RATE_NO_CHANGE || sampleRateHz > 0)
        pendingOutputSampleRate = sampleRateHz
    }

    fun getMediaDuration(playoutDuration: Long): Long {
        if (outputBytes >= MIN_BYTES_FOR_DURATION_SCALING_CALCULATION) {
            val processedInputBytes = getProcessedInputBytes()
            return if (outputAudioFormat.sampleRate == inputAudioFormat.sampleRate) {
                Util.scaleLargeTimestamp(playoutDuration, processedInputBytes, outputBytes)
            } else {
                Util.scaleLargeTimestamp(
                    playoutDuration,
                    processedInputBytes * outputAudioFormat.sampleRate,
                    outputBytes * inputAudioFormat.sampleRate,
                )
            }
        }
        return (speed.toDouble() * playoutDuration).toLong()
    }

    fun getPlayoutDuration(mediaDuration: Long): Long {
        if (outputBytes >= MIN_BYTES_FOR_DURATION_SCALING_CALCULATION) {
            val processedInputBytes = getProcessedInputBytes()
            return if (outputAudioFormat.sampleRate == inputAudioFormat.sampleRate) {
                Util.scaleLargeTimestamp(mediaDuration, outputBytes, processedInputBytes)
            } else {
                Util.scaleLargeTimestamp(
                    mediaDuration,
                    outputBytes * inputAudioFormat.sampleRate,
                    processedInputBytes * outputAudioFormat.sampleRate,
                )
            }
        }
        return (mediaDuration / speed.toDouble()).toLong()
    }

    fun getProcessedInputBytes(): Long = inputBytes - pendingBytes

    override fun getDurationAfterProcessorApplied(durationUs: Long): Long = getPlayoutDuration(durationUs)

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val outputSampleRateHz = if (pendingOutputSampleRate == SAMPLE_RATE_NO_CHANGE) {
            inputAudioFormat.sampleRate
        } else {
            pendingOutputSampleRate
        }
        pendingInputAudioFormat = inputAudioFormat
        pendingOutputAudioFormat = AudioProcessor.AudioFormat(
            outputSampleRateHz,
            inputAudioFormat.channelCount,
            inputAudioFormat.encoding,
        )
        return pendingOutputAudioFormat
    }

    override fun isActive(): Boolean =
        pendingOutputAudioFormat.sampleRate != Format.NO_VALUE && !areParametersSetToDefaultValues()

    private fun areParametersSetToDefaultValues(): Boolean =
        abs(speed - 1f) < CLOSE_THRESHOLD &&
            abs(pitch - 1f) < CLOSE_THRESHOLD &&
            pendingOutputAudioFormat.sampleRate == pendingInputAudioFormat.sampleRate

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        check(inputAudioFormat != AudioProcessor.AudioFormat.NOT_SET && !inputEnded)
        require(size % inputAudioFormat.bytesPerFrame == 0)
        // Media3 的 reset 会先 flush。收到有效数据再分配，空段不创建 native 状态。
        if (handle == 0L) {
            handle = NativeDsp.create(
                inputAudioFormat.sampleRate, inputAudioFormat.channelCount, streamSpeed, streamPitch,
                outputAudioFormat.sampleRate, inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT,
            )
            check(handle != 0L)
        }
        updateCounts(NativeDsp.queue(handle, inputBuffer, inputBuffer.position(), size, integerWidth = 0))
        inputBuffer.position(inputBuffer.limit())
        inputBytes += size
    }

    private fun updateCounts(counts: Long) {
        check(counts >= 0)
        pendingBytes = counts ushr 32
        readableBytes = counts.toInt()
    }

    override fun queueEndOfStream() {
        if (inputEnded) return
        if (handle != 0L) updateCounts(NativeDsp.queue(handle, null, 0, 0, integerWidth = 0))
        inputEnded = true
        if (readableBytes == 0) releaseStream()
    }

    override fun getOutput(): ByteBuffer {
        if (readableBytes == 0) return AudioProcessor.EMPTY_BUFFER
        if (buffer.capacity() < readableBytes) {
            buffer = ByteBuffer.allocateDirect(readableBytes).order(ByteOrder.nativeOrder())
        }
        buffer.clear().limit(readableBytes)
        check(NativeDsp.read(handle, buffer, readableBytes) == readableBytes)
        outputBytes += readableBytes
        readableBytes = 0
        if (inputEnded) releaseStream()
        return buffer
    }

    override fun isEnded(): Boolean = inputEnded && readableBytes == 0

    @Deprecated("Use flush(streamMetadata)")
    override fun flush() = flush(AudioProcessor.StreamMetadata.DEFAULT)

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        val input = if (isActive) pendingInputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
        if (handle != 0L) {
            if (streamSpeed == speed && streamPitch == pitch &&
                inputAudioFormat == input && outputAudioFormat == pendingOutputAudioFormat
            ) NativeDsp.flush(handle) else releaseStream()
        }
        inputAudioFormat = input
        outputAudioFormat = pendingOutputAudioFormat
        streamSpeed = speed
        streamPitch = pitch
        clearCounts()
    }

    private fun clearCounts() {
        pendingBytes = 0L
        readableBytes = 0
        inputBytes = 0L
        outputBytes = 0L
        inputEnded = false
    }

    private fun releaseStream() {
        if (handle != 0L) NativeDsp.release(handle)
        handle = 0L
    }

    override fun reset() {
        releaseStream()
        clearCounts()
        speed = 1f
        pitch = 1f
        pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        buffer = AudioProcessor.EMPTY_BUFFER
        pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
    }

    companion object {
        const val SAMPLE_RATE_NO_CHANGE = -1
        private const val CLOSE_THRESHOLD = 1e-4f
        private const val MIN_BYTES_FOR_DURATION_SCALING_CALCULATION = 1024L
    }
}
