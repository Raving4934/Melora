package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 单一时间拉伸与变调处理器，替代 Media3 `SonicAudioProcessor`。
 *
 * `<= 48 kHz` 时完全沿用 Media3 Sonic 的两级 AMDF 搜索与帧运算，保证与参考实现逐样本一致；
 * `> 48 kHz`（88.2 / 96 / 176.4 / 192 / 352.8 / 384 kHz）时切换为四级分层由粗到精搜索与
 * `baseSkip` 步长精修，将 AMDF 开销从 `O(sampleRate²)` 降为近似 `O(1)`，并消除高采样率下
 * 16 位累加器的 32 位整数溢出。
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FastSonicAudioProcessor : AudioProcessor {
    private var pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
    private var speed = 1f
    private var pitch = 1f
    private var pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pendingSonicRecreation = false
    private var sonic: FastSonic? = null
    private var buffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputBytes = 0L
    private var outputBytes = 0L
    private var inputEnded = false

    fun setSpeed(speed: Float) {
        require(speed > 0f)
        if (this.speed != speed) {
            this.speed = speed
            pendingSonicRecreation = true
        }
    }

    fun setPitch(pitch: Float) {
        require(pitch > 0f)
        if (this.pitch != pitch) {
            this.pitch = pitch
            pendingSonicRecreation = true
        }
    }

    fun setOutputSampleRateHz(sampleRateHz: Int) {
        require(sampleRateHz == SAMPLE_RATE_NO_CHANGE || sampleRateHz > 0)
        pendingOutputSampleRate = sampleRateHz
    }

    fun getMediaDuration(playoutDuration: Long): Long {
        if (outputBytes >= MIN_BYTES_FOR_DURATION_SCALING_CALCULATION) {
            val processedInputBytes = inputBytes - checkNotNull(sonic).pendingInputBytes.toLong()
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
            val processedInputBytes = inputBytes - checkNotNull(sonic).pendingInputBytes.toLong()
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

    fun getProcessedInputBytes(): Long = inputBytes - checkNotNull(sonic).pendingInputBytes.toLong()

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
        pendingSonicRecreation = true
        return pendingOutputAudioFormat
    }

    override fun isActive(): Boolean =
        pendingOutputAudioFormat.sampleRate != Format.NO_VALUE && !areParametersSetToDefaultValues()

    private fun areParametersSetToDefaultValues(): Boolean =
        abs(speed - 1f) < CLOSE_THRESHOLD &&
            abs(pitch - 1f) < CLOSE_THRESHOLD &&
            pendingOutputAudioFormat.sampleRate == pendingInputAudioFormat.sampleRate

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val processor = checkNotNull(sonic)
        val remaining = inputBuffer.remaining()
        inputBytes += remaining.toLong()
        processor.queueInput(inputBuffer)
    }

    override fun queueEndOfStream() {
        sonic?.queueEndOfStream()
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val processor = sonic
        if (processor != null) {
            val outSize = processor.outputSize
            if (outSize > 0) {
                if (buffer.capacity() < outSize) {
                    buffer = ByteBuffer.allocateDirect(outSize).order(ByteOrder.nativeOrder())
                } else {
                    buffer.clear()
                }
                processor.getOutput(buffer)
                buffer.flip()
                outputBytes += outSize.toLong()
                outputBuffer = buffer
            }
        }
        val result = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return result
    }

    override fun isEnded(): Boolean = inputEnded && (sonic == null || sonic!!.outputSize == 0)

    @Deprecated("Use flush(streamMetadata)")
    override fun flush() = flush(AudioProcessor.StreamMetadata.DEFAULT)

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (isActive) {
            inputAudioFormat = pendingInputAudioFormat
            outputAudioFormat = pendingOutputAudioFormat
            if (pendingSonicRecreation) {
                sonic = FastSonic(
                    inputSampleRateHz = inputAudioFormat.sampleRate,
                    channelCount = inputAudioFormat.channelCount,
                    speed = speed,
                    pitch = pitch,
                    outputSampleRateHz = outputAudioFormat.sampleRate,
                    useFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT,
                )
                pendingSonicRecreation = false
            } else {
                sonic?.flush()
            }
        }
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputBytes = 0L
        outputBytes = 0L
        inputEnded = false
    }

    override fun reset() {
        speed = 1f
        pitch = 1f
        pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        buffer = AudioProcessor.EMPTY_BUFFER
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
        pendingSonicRecreation = false
        sonic = null
        inputBytes = 0L
        outputBytes = 0L
        inputEnded = false
    }

    companion object {
        const val SAMPLE_RATE_NO_CHANGE = -1
        private const val CLOSE_THRESHOLD = 1e-4f
        private const val MIN_BYTES_FOR_DURATION_SCALING_CALCULATION = 1024L
    }
}

private class FastSonic(
    val inputSampleRateHz: Int,
    val channelCount: Int,
    private val speed: Float,
    private val pitch: Float,
    outputSampleRateHz: Int,
    useFloat: Boolean,
) {
    private val rate = inputSampleRateHz.toFloat() / outputSampleRateHz.toFloat()
    private val minPeriod = inputSampleRateHz / MAXIMUM_PITCH
    private val maxPeriod = inputSampleRateHz / MINIMUM_PITCH
    val maxRequiredFrameCount = 2 * maxPeriod
    private val impl: Impl = if (useFloat) FloatImpl(this) else ShortImpl(this)

    var inputFrameCount = 0
        private set
    var outputFrameCount = 0
        private set
    var pitchFrameCount = 0
        private set
    var oldRatePosition = 0
        private set
    var newRatePosition = 0
        private set
    private var remainingInputToCopyFrameCount = 0
    var prevPeriod = 0
        private set
    private var accumulatedSpeedAdjustmentError = 0.0

    val pendingInputBytes: Int
        get() = inputFrameCount * channelCount * impl.bytesPerSample

    val outputSize: Int
        get() {
            check(outputFrameCount >= 0)
            return outputFrameCount * channelCount * impl.bytesPerSample
        }

    fun queueInput(buffer: ByteBuffer) {
        val remaining = buffer.remaining()
        val frames = remaining / (channelCount * impl.bytesPerSample)
        impl.ensureAdditionalFramesInInputBuffer(frames)
        impl.copyBufferToInputBuffer(buffer, remaining)
        inputFrameCount += frames
        processStreamInput()
    }

    fun getOutput(buffer: ByteBuffer) {
        check(outputFrameCount >= 0)
        val framesToRead = minOf(
            buffer.remaining() / (channelCount * impl.bytesPerSample),
            outputFrameCount,
        )
        impl.copyOutputToByteBuffer(buffer, framesToRead)
        outputFrameCount -= framesToRead
        impl.shiftOutputBuffer(framesToRead, outputFrameCount)
    }

    fun queueEndOfStream() {
        val remainingFrameCount = inputFrameCount
        val s = (speed / pitch).toDouble()
        val r = (rate * pitch).toDouble()
        val remainingUnprocessed = remainingFrameCount - remainingInputToCopyFrameCount
        val expectedOutputFrames = outputFrameCount + (
            (
                remainingUnprocessed.toDouble() / s +
                    remainingInputToCopyFrameCount.toDouble() +
                    accumulatedSpeedAdjustmentError +
                    pitchFrameCount.toDouble()
                ) / r + 0.5
            ).toInt()
        accumulatedSpeedAdjustmentError = 0.0
        impl.ensureAdditionalFramesInInputBuffer(remainingFrameCount + 2 * maxRequiredFrameCount)
        impl.zeroInputBuffer(remainingFrameCount * channelCount, 2 * maxRequiredFrameCount)
        inputFrameCount += 2 * maxRequiredFrameCount
        processStreamInput()
        if (outputFrameCount > expectedOutputFrames) {
            outputFrameCount = maxOf(expectedOutputFrames, 0)
        }
        inputFrameCount = 0
        remainingInputToCopyFrameCount = 0
        pitchFrameCount = 0
    }

    fun flush() {
        inputFrameCount = 0
        outputFrameCount = 0
        pitchFrameCount = 0
        oldRatePosition = 0
        newRatePosition = 0
        remainingInputToCopyFrameCount = 0
        prevPeriod = 0
        accumulatedSpeedAdjustmentError = 0.0
        impl.flush()
    }

    private fun copyToOutput(positionFrames: Int, frameCount: Int) {
        impl.ensureAdditionalFramesInOutputBuffer(frameCount)
        impl.copyInputToOutputBuffer(positionFrames, outputFrameCount, frameCount)
        outputFrameCount += frameCount
    }

    private fun copyInputToOutput(positionFrames: Int): Int {
        val frameCount = minOf(maxRequiredFrameCount, remainingInputToCopyFrameCount)
        copyToOutput(positionFrames, frameCount)
        remainingInputToCopyFrameCount -= frameCount
        return frameCount
    }

    private fun findPitchPeriod(position: Int): Int {
        val skip = if (inputSampleRateHz > AMDF_FREQUENCY) inputSampleRateHz / AMDF_FREQUENCY else 1
        var period = if (skip > HIGH_RATE_SKIP_THRESHOLD) {
            impl.findPitchPeriodHierarchical(position, skip, minPeriod, maxPeriod)
        } else if (channelCount == 1 && skip == 1) {
            impl.findPitchPeriodInRangeWithInputBuffer(position, minPeriod, maxPeriod)
        } else {
            impl.downSampleInput(position, skip)
            val coarse = impl.findPitchPeriodInRangeWithDownsampleBuffer(0, minPeriod / skip, maxPeriod / skip)
            if (skip != 1) {
                val base = coarse * skip
                val minP = maxOf(base - 4 * skip, minPeriod)
                val maxP = minOf(base + 4 * skip, maxPeriod)
                if (channelCount == 1) {
                    impl.findPitchPeriodInRangeWithInputBuffer(position, minP, maxP)
                } else {
                    impl.downSampleInput(position, 1)
                    impl.findPitchPeriodInRangeWithDownsampleBuffer(0, minP, maxP)
                }
            } else {
                coarse
            }
        }
        if (period <= 0) period = minPeriod
        val retPeriod = if (impl.isPreviousPeriodBetter()) prevPeriod else period
        impl.updatePreviousMinDiff()
        prevPeriod = period
        return retPeriod
    }

    private fun adjustRate(rate: Float, originalOutputFrameCount: Int) {
        if (outputFrameCount == originalOutputFrameCount) return
        var newSampleRate = (inputSampleRateHz.toFloat() / rate).toLong()
        var oldSampleRate = inputSampleRateHz.toLong()
        while (newSampleRate != 0L && oldSampleRate != 0L &&
            newSampleRate % 2L == 0L && oldSampleRate % 2L == 0L
        ) {
            newSampleRate /= 2L
            oldSampleRate /= 2L
        }
        moveNewSamplesToPitchBuffer(originalOutputFrameCount)
        for (position in 0 until pitchFrameCount - 1) {
            while ((oldRatePosition + 1).toLong() * newSampleRate > newRatePosition.toLong() * oldSampleRate) {
                impl.ensureAdditionalFramesInOutputBuffer(1)
                impl.interpolateFrame(position, oldSampleRate, newSampleRate)
                newRatePosition++
                outputFrameCount++
            }
            oldRatePosition++
            if (oldRatePosition.toLong() == oldSampleRate) {
                oldRatePosition = 0
                check(newRatePosition.toLong() == newSampleRate)
                newRatePosition = 0
            }
        }
        removePitchFrames(pitchFrameCount - 1)
    }

    private fun moveNewSamplesToPitchBuffer(originalOutputFrameCount: Int) {
        val frameCount = outputFrameCount - originalOutputFrameCount
        impl.ensureAdditionalFramesInPitchBuffer(frameCount)
        impl.copyOutputToPitchBuffer(originalOutputFrameCount, pitchFrameCount, frameCount)
        outputFrameCount = originalOutputFrameCount
        pitchFrameCount += frameCount
    }

    private fun removePitchFrames(frameCount: Int) {
        if (frameCount == 0) return
        impl.shiftPitchBuffer(frameCount, pitchFrameCount - frameCount)
        pitchFrameCount -= frameCount
    }

    private fun skipPitchPeriod(position: Int, speed: Double, period: Int): Int {
        val newFrameCount: Int
        if (speed >= 2.0) {
            val d = period.toDouble() / (speed - 1.0) + accumulatedSpeedAdjustmentError
            newFrameCount = d.roundToLong().toInt()
            accumulatedSpeedAdjustmentError = d - newFrameCount
        } else {
            newFrameCount = period
            val d = period.toDouble() * (2.0 - speed) / (speed - 1.0) + accumulatedSpeedAdjustmentError
            remainingInputToCopyFrameCount = d.roundToLong().toInt()
            accumulatedSpeedAdjustmentError = d - remainingInputToCopyFrameCount
        }
        impl.ensureAdditionalFramesInOutputBuffer(newFrameCount)
        impl.overlapAdd(newFrameCount, channelCount, outputFrameCount, position, position + period)
        outputFrameCount += newFrameCount
        return newFrameCount
    }

    private fun insertPitchPeriod(position: Int, speed: Double, period: Int): Int {
        val newFrameCount: Int
        if (speed < 0.5) {
            val d = period.toDouble() * speed / (1.0 - speed) + accumulatedSpeedAdjustmentError
            newFrameCount = d.roundToLong().toInt()
            accumulatedSpeedAdjustmentError = d - newFrameCount
        } else {
            newFrameCount = period
            val d = period.toDouble() * (2.0 * speed - 1.0) / (1.0 - speed) + accumulatedSpeedAdjustmentError
            remainingInputToCopyFrameCount = d.roundToLong().toInt()
            accumulatedSpeedAdjustmentError = d - remainingInputToCopyFrameCount
        }
        impl.ensureAdditionalFramesInOutputBuffer(period + newFrameCount)
        impl.copyInputToOutputBuffer(position, outputFrameCount, period)
        impl.overlapAdd(newFrameCount, channelCount, outputFrameCount + period, position + period, position)
        outputFrameCount += period + newFrameCount
        return newFrameCount
    }

    private fun changeSpeed(speed: Double) {
        if (inputFrameCount < maxRequiredFrameCount) return
        val frameCount = inputFrameCount
        var positionFrames = 0
        do {
            positionFrames += if (remainingInputToCopyFrameCount > 0) {
                copyInputToOutput(positionFrames)
            } else {
                val period = findPitchPeriod(positionFrames)
                if (speed > 1.0) {
                    period + skipPitchPeriod(positionFrames, speed, period)
                } else {
                    insertPitchPeriod(positionFrames, speed, period)
                }
            }
        } while (positionFrames + maxRequiredFrameCount <= frameCount)
        removeProcessedInputFrames(positionFrames)
    }

    private fun removeProcessedInputFrames(positionFrames: Int) {
        val remainingFrames = inputFrameCount - positionFrames
        impl.shiftInputBuffer(positionFrames, remainingFrames)
        inputFrameCount = remainingFrames
    }

    private fun processStreamInput() {
        val originalOutputFrameCount = outputFrameCount
        val s = (speed / pitch).toDouble()
        val r = rate * pitch
        if (s > MINIMUM_SPEEDUP_RATE || s < MINIMUM_SLOWDOWN_RATE) {
            changeSpeed(s)
        } else {
            copyToOutput(0, inputFrameCount)
            inputFrameCount = 0
        }
        if (r != 1f) {
            adjustRate(r, originalOutputFrameCount)
        }
    }

    private interface Impl {
        val bytesPerSample: Int
        fun interpolateFrame(position: Int, oldSampleRate: Long, newSampleRate: Long)
        fun isPreviousPeriodBetter(): Boolean
        fun downSampleInput(position: Int, skip: Int)
        fun findPitchPeriodInRangeWithDownsampleBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int
        fun findPitchPeriodInRangeWithInputBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int
        fun findPitchPeriodHierarchical(position: Int, skip: Int, minPeriod: Int, maxPeriod: Int): Int
        fun flush()
        fun overlapAdd(frameCount: Int, channelCount: Int, outPos: Int, rampDownPos: Int, rampUpPos: Int)
        fun updatePreviousMinDiff()
        fun ensureAdditionalFramesInInputBuffer(additionalFrames: Int)
        fun ensureAdditionalFramesInOutputBuffer(additionalFrames: Int)
        fun ensureAdditionalFramesInPitchBuffer(additionalFrames: Int)
        fun zeroInputBuffer(offsetSamples: Int, frameCount: Int)
        fun copyBufferToInputBuffer(buffer: ByteBuffer, bytes: Int)
        fun copyOutputToByteBuffer(buffer: ByteBuffer, frameCount: Int)
        fun copyInputToOutputBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int)
        fun copyOutputToPitchBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int)
        fun shiftInputBuffer(srcFrame: Int, frameCount: Int)
        fun shiftOutputBuffer(srcFrame: Int, frameCount: Int)
        fun shiftPitchBuffer(srcFrame: Int, frameCount: Int)
    }

    private class ShortImpl(private val sonic: FastSonic) : Impl {
        private val downSampleBuffer = ShortArray(sonic.maxRequiredFrameCount)
        private val baseSkipInit = maxOf(
            2,
            ((if (sonic.inputSampleRateHz > AMDF_FREQUENCY) sonic.inputSampleRateHz / AMDF_FREQUENCY else 1) + 11) / 12,
        )
        private val coarseFactorInit = maxOf(
            1,
            (if (sonic.inputSampleRateHz > AMDF_FREQUENCY) sonic.inputSampleRateHz / AMDF_FREQUENCY else 1) / baseSkipInit,
        )
        private val midStepInit = if (coarseFactorInit >= 6) 3 else 1
        private val baseBuf = ShortArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ) sonic.maxRequiredFrameCount / baseSkipInit else 0,
        )
        private val midBuf = ShortArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ && midStepInit > 1) baseBuf.size / midStepInit else 0,
        )
        private val coarseBuf = ShortArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ) baseBuf.size / coarseFactorInit else 0,
        )
        private var inputBuffer = ShortArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var outputBuffer = ShortArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var pitchBuffer = ShortArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var minDiff = 0
        private var maxDiff = 0
        private var prevMinDiff = 0

        override val bytesPerSample: Int = 2

        override fun interpolateFrame(position: Int, oldSampleRate: Long, newSampleRate: Long) {
            val channels = sonic.channelCount
            val outBase = sonic.outputFrameCount * channels
            val pitchBase = position * channels
            val newPos = sonic.newRatePosition.toLong() * oldSampleRate
            val oldPos = sonic.oldRatePosition.toLong() * newSampleRate
            val nextOldPos = (sonic.oldRatePosition + 1).toLong() * newSampleRate
            val leftWeight = nextOldPos - newPos
            val totalWeight = nextOldPos - oldPos
            val rightWeight = totalWeight - leftWeight
            for (ch in 0 until channels) {
                val left = pitchBuffer[pitchBase + ch].toLong()
                val right = pitchBuffer[pitchBase + channels + ch].toLong()
                outputBuffer[outBase + ch] = ((leftWeight * left + rightWeight * right) / totalWeight).toInt().toShort()
            }
        }

        override fun isPreviousPeriodBetter(): Boolean {
            if (minDiff == 0 || sonic.prevPeriod == 0) return false
            if (maxDiff > minDiff * 3) return false
            if (minDiff * 2 <= prevMinDiff * 3) return false
            return true
        }

        override fun downSampleInput(position: Int, skip: Int) {
            val input = inputBuffer
            val channels = sonic.channelCount
            val frameCount = sonic.maxRequiredFrameCount / skip
            val samplesPerValue = channels * skip
            var base = position * channels
            for (i in 0 until frameCount) {
                var value = 0
                for (j in 0 until samplesPerValue) {
                    value += input[base + j]
                }
                downSampleBuffer[i] = (value / samplesPerValue).toShort()
                base += samplesPerValue
            }
        }

        override fun findPitchPeriodInRangeWithDownsampleBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int =
            findPitchPeriodInRangeExact(downSampleBuffer, position, minPeriod, maxPeriod)

        override fun findPitchPeriodInRangeWithInputBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int =
            findPitchPeriodInRangeExact(inputBuffer, position, minPeriod, maxPeriod)

        override fun findPitchPeriodHierarchical(position: Int, skip: Int, minPeriod: Int, maxPeriod: Int): Int {
            val channels = sonic.channelCount
            val baseSkip = maxOf(2, (skip + 11) / 12)
            val coarseFactor = maxOf(1, skip / baseSkip)
            val coarseSkip = baseSkip * coarseFactor
            val midStep = if (coarseFactor >= 6) 3 else 1
            val midSkip = baseSkip * midStep

            val input = inputBuffer
            val baseCount = baseBuf.size
            val samplesPerBase = channels * baseSkip
            var inOffset = position * channels
            for (i in 0 until baseCount) {
                var sum = 0
                for (j in 0 until samplesPerBase) {
                    sum += input[inOffset + j]
                }
                baseBuf[i] = (sum / samplesPerBase).toShort()
                inOffset += samplesPerBase
            }

            val coarseCount = coarseBuf.size
            var baseOffset = 0
            for (i in 0 until coarseCount) {
                var sum = 0
                for (j in 0 until coarseFactor) {
                    sum += baseBuf[baseOffset + j]
                }
                coarseBuf[i] = (sum / coarseFactor).toShort()
                baseOffset += coarseFactor
            }

            if (midStep > 1) {
                val midCount = midBuf.size
                baseOffset = 0
                for (i in 0 until midCount) {
                    var sum = 0
                    for (j in 0 until midStep) {
                        sum += baseBuf[baseOffset + j]
                    }
                    midBuf[i] = (sum / midStep).toShort()
                    baseOffset += midStep
                }
            }

            val coarseMin = maxOf(1, minPeriod / coarseSkip)
            val coarseMax = maxPeriod / coarseSkip
            val pCoarse = findPitchPeriodInRangeWide(coarseBuf, coarseMin, coarseMax)
            var neighborhoodMaxDiff = lastWideMaxDiff

            val pBase: Int
            if (midStep > 1) {
                val centerMid = (pCoarse * coarseFactor + midStep / 2) / midStep
                val radiusMid = (4 * coarseFactor + midStep - 1) / midStep
                val midMin = maxOf(1, minPeriod / midSkip, centerMid - radiusMid)
                val midMax = minOf(maxPeriod / midSkip, centerMid + radiusMid)
                val pMid = findPitchPeriodInRangeWide(midBuf, midMin, midMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)

                val centerBase = pMid * midStep
                val radiusBase = 2 * midStep
                val baseMin = maxOf(1, minPeriod / baseSkip, centerBase - radiusBase)
                val baseMax = minOf(maxPeriod / baseSkip, centerBase + radiusBase)
                pBase = findPitchPeriodInRangeWide(baseBuf, baseMin, baseMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)
            } else {
                val centerBase = pCoarse * coarseFactor
                val radiusBase = 4 * coarseFactor
                val baseMin = maxOf(1, minPeriod / baseSkip, centerBase - radiusBase)
                val baseMax = minOf(maxPeriod / baseSkip, centerBase + radiusBase)
                pBase = findPitchPeriodInRangeWide(baseBuf, baseMin, baseMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)
            }

            val centerFine = pBase * baseSkip
            val radiusFine = baseSkip + 1
            val fineMin = maxOf(minPeriod, centerFine - radiusFine)
            val fineMax = minOf(maxPeriod, centerFine + radiusFine)
            val baseSample = position * channels
            var bestPeriod = 0
            var fineMinAvg = Double.POSITIVE_INFINITY
            var fineMaxAvg = 0.0
            for (period in fineMin..fineMax) {
                var diff = 0L
                var count = 0
                var i = 0
                when (channels) {
                    1 -> {
                        val b = baseSample
                        val bp = baseSample + period
                        while (i < period) {
                            diff += abs(input[b + i].toInt() - input[bp + i].toInt())
                            i += baseSkip
                            count++
                        }
                    }
                    2 -> {
                        val b = baseSample
                        val bp = baseSample + period * 2
                        while (i < period) {
                            val idx = i * 2
                            val sA = input[b + idx].toInt() + input[b + idx + 1].toInt()
                            val sB = input[bp + idx].toInt() + input[bp + idx + 1].toInt()
                            diff += abs(sA - sB)
                            i += baseSkip
                            count++
                        }
                    }
                    else -> {
                        while (i < period) {
                            val idxA = baseSample + i * channels
                            val idxB = baseSample + (period + i) * channels
                            var sA = 0
                            var sB = 0
                            for (ch in 0 until channels) {
                                sA += input[idxA + ch]
                                sB += input[idxB + ch]
                            }
                            diff += abs(sA - sB)
                            i += baseSkip
                            count++
                        }
                    }
                }
                val avg = diff.toDouble() / (count.toDouble() * channels)
                if (avg < fineMinAvg) {
                    fineMinAvg = avg
                    bestPeriod = period
                }
                if (avg > fineMaxAvg) {
                    fineMaxAvg = avg
                }
            }
            minDiff = fineMinAvg.toInt()
            maxDiff = maxOf(neighborhoodMaxDiff, fineMaxAvg).toInt()
            return if (bestPeriod > 0) bestPeriod else minPeriod
        }

        private var lastWideMaxDiff = 0.0

        private fun findPitchPeriodInRangeWide(samples: ShortArray, minPeriod: Int, maxPeriod: Int): Int {
            var bestPeriod = 0
            var minAvg = Double.POSITIVE_INFINITY
            var maxAvg = 0.0
            for (period in minPeriod..maxPeriod) {
                var diff = 0L
                for (i in 0 until period) {
                    diff += abs(samples[i].toInt() - samples[period + i].toInt())
                }
                val avg = diff.toDouble() / period
                if (avg < minAvg) {
                    minAvg = avg
                    bestPeriod = period
                }
                if (avg > maxAvg) {
                    maxAvg = avg
                }
            }
            lastWideMaxDiff = maxAvg
            return if (bestPeriod > 0) bestPeriod else minPeriod
        }

        private fun findPitchPeriodInRangeExact(
            samples: ShortArray,
            position: Int,
            minPeriod: Int,
            maxPeriod: Int,
        ): Int {
            var bestPeriod = 0
            var worstPeriod = 255
            var bestMinDiff = 1
            var bestMaxDiff = 0
            val base = position * sonic.channelCount
            for (period in minPeriod..maxPeriod) {
                var diff = 0
                for (i in 0 until period) {
                    diff += abs(samples[base + i].toInt() - samples[base + period + i].toInt())
                }
                if (diff * bestPeriod < bestMinDiff * period) {
                    bestMinDiff = diff
                    bestPeriod = period
                }
                if (diff * worstPeriod > bestMaxDiff * period) {
                    bestMaxDiff = diff
                    worstPeriod = period
                }
            }
            minDiff = bestMinDiff / bestPeriod
            maxDiff = bestMaxDiff / worstPeriod
            return bestPeriod
        }

        override fun flush() {
            prevMinDiff = 0
            minDiff = 0
            maxDiff = 0
            lastWideMaxDiff = 0.0
        }

        override fun overlapAdd(frameCount: Int, channelCount: Int, outPos: Int, rampDownPos: Int, rampUpPos: Int) {
            for (ch in 0 until channelCount) {
                var o = outPos * channelCount + ch
                var u = rampUpPos * channelCount + ch
                var d = rampDownPos * channelCount + ch
                for (t in 0 until frameCount) {
                    outputBuffer[o] = (
                        (inputBuffer[d].toInt() * (frameCount - t) + inputBuffer[u].toInt() * t) / frameCount
                        ).toShort()
                    o += channelCount
                    d += channelCount
                    u += channelCount
                }
            }
        }

        override fun updatePreviousMinDiff() {
            prevMinDiff = minDiff
        }

        override fun ensureAdditionalFramesInInputBuffer(additionalFrames: Int) {
            inputBuffer = ensureSpace(inputBuffer, sonic.inputFrameCount, additionalFrames)
        }

        override fun ensureAdditionalFramesInOutputBuffer(additionalFrames: Int) {
            outputBuffer = ensureSpace(outputBuffer, sonic.outputFrameCount, additionalFrames)
        }

        override fun ensureAdditionalFramesInPitchBuffer(additionalFrames: Int) {
            pitchBuffer = ensureSpace(pitchBuffer, sonic.pitchFrameCount, additionalFrames)
        }

        override fun zeroInputBuffer(offsetSamples: Int, frameCount: Int) {
            val count = frameCount * sonic.channelCount
            Arrays.fill(inputBuffer, offsetSamples, offsetSamples + count, 0.toShort())
        }

        override fun copyBufferToInputBuffer(buffer: ByteBuffer, bytes: Int) {
            buffer.asShortBuffer().get(inputBuffer, sonic.inputFrameCount * sonic.channelCount, bytes / 2)
            buffer.position(buffer.position() + bytes)
        }

        override fun copyOutputToByteBuffer(buffer: ByteBuffer, frameCount: Int) {
            buffer.asShortBuffer().put(outputBuffer, 0, frameCount * sonic.channelCount)
            buffer.position(buffer.position() + frameCount * bytesPerSample * sonic.channelCount)
        }

        override fun copyInputToOutputBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(inputBuffer, srcFrame * channels, outputBuffer, dstFrame * channels, frameCount * channels)
        }

        override fun copyOutputToPitchBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(outputBuffer, srcFrame * channels, pitchBuffer, dstFrame * channels, frameCount * channels)
        }

        override fun shiftInputBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(inputBuffer, srcFrame * channels, inputBuffer, 0, frameCount * channels)
        }

        override fun shiftOutputBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(outputBuffer, srcFrame * channels, outputBuffer, 0, frameCount * channels)
        }

        override fun shiftPitchBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(pitchBuffer, srcFrame * channels, pitchBuffer, 0, frameCount * channels)
        }

        private fun ensureSpace(buffer: ShortArray, frameCount: Int, additionalFrames: Int): ShortArray {
            val channels = sonic.channelCount
            val currentCapacityFrames = buffer.size / channels
            if (frameCount + additionalFrames <= currentCapacityFrames) return buffer
            val newCapacityFrames = currentCapacityFrames * 3 / 2 + additionalFrames
            return buffer.copyOf(newCapacityFrames * channels)
        }
    }

    private class FloatImpl(private val sonic: FastSonic) : Impl {
        private val downSampleBuffer = FloatArray(sonic.maxRequiredFrameCount)
        private val baseSkipInit = maxOf(
            2,
            ((if (sonic.inputSampleRateHz > AMDF_FREQUENCY) sonic.inputSampleRateHz / AMDF_FREQUENCY else 1) + 11) / 12,
        )
        private val coarseFactorInit = maxOf(
            1,
            (if (sonic.inputSampleRateHz > AMDF_FREQUENCY) sonic.inputSampleRateHz / AMDF_FREQUENCY else 1) / baseSkipInit,
        )
        private val midStepInit = if (coarseFactorInit >= 6) 3 else 1
        private val baseBuf = FloatArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ) sonic.maxRequiredFrameCount / baseSkipInit else 0,
        )
        private val midBuf = FloatArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ && midStepInit > 1) baseBuf.size / midStepInit else 0,
        )
        private val coarseBuf = FloatArray(
            if (sonic.inputSampleRateHz > HIGH_RATE_HZ) baseBuf.size / coarseFactorInit else 0,
        )
        private var inputBuffer = FloatArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var outputBuffer = FloatArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var pitchBuffer = FloatArray(sonic.maxRequiredFrameCount * sonic.channelCount)
        private var minDiff = 0.0
        private var maxDiff = 0.0
        private var prevMinDiff = 0.0

        override val bytesPerSample: Int = 4

        override fun interpolateFrame(position: Int, oldSampleRate: Long, newSampleRate: Long) {
            val channels = sonic.channelCount
            val outBase = sonic.outputFrameCount * channels
            val pitchBase = position * channels
            val newPos = sonic.newRatePosition.toLong() * oldSampleRate
            val oldPos = sonic.oldRatePosition.toLong() * newSampleRate
            val nextOldPos = (sonic.oldRatePosition + 1).toLong() * newSampleRate
            val leftWeight = (nextOldPos - newPos).toFloat()
            val totalWeight = (nextOldPos - oldPos).toFloat()
            val rightWeight = (nextOldPos - oldPos - (nextOldPos - newPos)).toFloat()
            for (ch in 0 until channels) {
                val left = pitchBuffer[pitchBase + ch]
                val right = pitchBuffer[pitchBase + channels + ch]
                outputBuffer[outBase + ch] = (leftWeight * left + rightWeight * right) / totalWeight
            }
        }

        override fun isPreviousPeriodBetter(): Boolean {
            if (minDiff == 0.0 || sonic.prevPeriod == 0) return false
            if (maxDiff > minDiff * 3.0) return false
            if (minDiff * 2.0 <= prevMinDiff * 3.0) return false
            return true
        }

        override fun downSampleInput(position: Int, skip: Int) {
            val input = inputBuffer
            val channels = sonic.channelCount
            val frameCount = sonic.maxRequiredFrameCount / skip
            val samplesPerValue = channels * skip
            var base = position * channels
            for (i in 0 until frameCount) {
                var value = 0.0
                for (j in 0 until samplesPerValue) {
                    value += input[base + j].toDouble()
                }
                downSampleBuffer[i] = (value / samplesPerValue).toFloat()
                base += samplesPerValue
            }
        }

        override fun findPitchPeriodInRangeWithDownsampleBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int =
            findPitchPeriodInRangeExact(downSampleBuffer, position, minPeriod, maxPeriod)

        override fun findPitchPeriodInRangeWithInputBuffer(position: Int, minPeriod: Int, maxPeriod: Int): Int =
            findPitchPeriodInRangeExact(inputBuffer, position, minPeriod, maxPeriod)

        override fun findPitchPeriodHierarchical(position: Int, skip: Int, minPeriod: Int, maxPeriod: Int): Int {
            val channels = sonic.channelCount
            val baseSkip = maxOf(2, (skip + 11) / 12)
            val coarseFactor = maxOf(1, skip / baseSkip)
            val coarseSkip = baseSkip * coarseFactor
            val midStep = if (coarseFactor >= 6) 3 else 1
            val midSkip = baseSkip * midStep

            val input = inputBuffer
            val baseCount = baseBuf.size
            val samplesPerBase = channels * baseSkip
            val invSamplesPerBase = 1f / samplesPerBase
            var inOffset = position * channels
            for (i in 0 until baseCount) {
                var sum = 0f
                for (j in 0 until samplesPerBase) {
                    sum += input[inOffset + j]
                }
                baseBuf[i] = sum * invSamplesPerBase
                inOffset += samplesPerBase
            }

            val coarseCount = coarseBuf.size
            val invCoarseFactor = 1f / coarseFactor
            var baseOffset = 0
            for (i in 0 until coarseCount) {
                var sum = 0f
                for (j in 0 until coarseFactor) {
                    sum += baseBuf[baseOffset + j]
                }
                coarseBuf[i] = sum * invCoarseFactor
                baseOffset += coarseFactor
            }

            if (midStep > 1) {
                val midCount = midBuf.size
                val invMidStep = 1f / midStep
                baseOffset = 0
                for (i in 0 until midCount) {
                    var sum = 0f
                    for (j in 0 until midStep) {
                        sum += baseBuf[baseOffset + j]
                    }
                    midBuf[i] = sum * invMidStep
                    baseOffset += midStep
                }
            }

            val coarseMin = maxOf(1, minPeriod / coarseSkip)
            val coarseMax = maxPeriod / coarseSkip
            val pCoarse = findPitchPeriodInRangeWide(coarseBuf, coarseMin, coarseMax)
            var neighborhoodMaxDiff = lastWideMaxDiff

            val pBase: Int
            if (midStep > 1) {
                val centerMid = (pCoarse * coarseFactor + midStep / 2) / midStep
                val radiusMid = (4 * coarseFactor + midStep - 1) / midStep
                val midMin = maxOf(1, minPeriod / midSkip, centerMid - radiusMid)
                val midMax = minOf(maxPeriod / midSkip, centerMid + radiusMid)
                val pMid = findPitchPeriodInRangeWide(midBuf, midMin, midMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)

                val centerBase = pMid * midStep
                val radiusBase = 2 * midStep
                val baseMin = maxOf(1, minPeriod / baseSkip, centerBase - radiusBase)
                val baseMax = minOf(maxPeriod / baseSkip, centerBase + radiusBase)
                pBase = findPitchPeriodInRangeWide(baseBuf, baseMin, baseMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)
            } else {
                val centerBase = pCoarse * coarseFactor
                val radiusBase = 4 * coarseFactor
                val baseMin = maxOf(1, minPeriod / baseSkip, centerBase - radiusBase)
                val baseMax = minOf(maxPeriod / baseSkip, centerBase + radiusBase)
                pBase = findPitchPeriodInRangeWide(baseBuf, baseMin, baseMax)
                neighborhoodMaxDiff = maxOf(neighborhoodMaxDiff, lastWideMaxDiff)
            }

            val centerFine = pBase * baseSkip
            val radiusFine = baseSkip + 1
            val fineMin = maxOf(minPeriod, centerFine - radiusFine)
            val fineMax = minOf(maxPeriod, centerFine + radiusFine)
            val baseSample = position * channels
            var bestPeriod = 0
            var fineMinAvg = Double.POSITIVE_INFINITY
            var fineMaxAvg = 0.0
            for (period in fineMin..fineMax) {
                var diff = 0.0
                var count = 0
                var i = 0
                when (channels) {
                    1 -> {
                        val b = baseSample
                        val bp = baseSample + period
                        while (i < period) {
                            diff += abs(input[b + i] - input[bp + i]).toDouble()
                            i += baseSkip
                            count++
                        }
                    }
                    2 -> {
                        val b = baseSample
                        val bp = baseSample + period * 2
                        while (i < period) {
                            val idx = i * 2
                            val sA = input[b + idx] + input[b + idx + 1]
                            val sB = input[bp + idx] + input[bp + idx + 1]
                            diff += abs(sA - sB).toDouble()
                            i += baseSkip
                            count++
                        }
                    }
                    else -> {
                        while (i < period) {
                            val idxA = baseSample + i * channels
                            val idxB = baseSample + (period + i) * channels
                            var sA = 0.0
                            var sB = 0.0
                            for (ch in 0 until channels) {
                                sA += input[idxA + ch]
                                sB += input[idxB + ch]
                            }
                            diff += abs(sA - sB)
                            i += baseSkip
                            count++
                        }
                    }
                }
                val avg = diff / (count.toDouble() * channels)
                if (avg < fineMinAvg) {
                    fineMinAvg = avg
                    bestPeriod = period
                }
                if (avg > fineMaxAvg) {
                    fineMaxAvg = avg
                }
            }
            minDiff = if (fineMinAvg.isFinite()) fineMinAvg else 0.0
            maxDiff = maxOf(neighborhoodMaxDiff, fineMaxAvg)
            return if (bestPeriod > 0) bestPeriod else minPeriod
        }

        private var lastWideMaxDiff = 0.0

        private fun findPitchPeriodInRangeWide(samples: FloatArray, minPeriod: Int, maxPeriod: Int): Int {
            var bestPeriod = 0
            var minAvg = Double.POSITIVE_INFINITY
            var maxAvg = 0.0
            for (period in minPeriod..maxPeriod) {
                var diff = 0.0
                for (i in 0 until period) {
                    diff += abs(samples[i] - samples[period + i]).toDouble()
                }
                val avg = diff / period
                if (avg < minAvg) {
                    minAvg = avg
                    bestPeriod = period
                }
                if (avg > maxAvg) {
                    maxAvg = avg
                }
            }
            lastWideMaxDiff = maxAvg
            return if (bestPeriod > 0) bestPeriod else minPeriod
        }

        private fun findPitchPeriodInRangeExact(
            samples: FloatArray,
            position: Int,
            minPeriod: Int,
            maxPeriod: Int,
        ): Int {
            var bestPeriod = 0
            var worstPeriod = 255
            var bestMinDiff = 1.0
            var bestMaxDiff = 0.0
            val base = position * sonic.channelCount
            for (period in minPeriod..maxPeriod) {
                var diff = 0.0
                for (i in 0 until period) {
                    diff += abs(samples[base + i] - samples[base + period + i]).toDouble()
                }
                if (diff * bestPeriod < bestMinDiff * period) {
                    bestMinDiff = diff
                    bestPeriod = period
                }
                if (diff * worstPeriod > bestMaxDiff * period) {
                    bestMaxDiff = diff
                    worstPeriod = period
                }
            }
            minDiff = bestMinDiff / bestPeriod
            maxDiff = bestMaxDiff / worstPeriod
            return bestPeriod
        }

        override fun flush() {
            prevMinDiff = 0.0
            minDiff = 0.0
            maxDiff = 0.0
            lastWideMaxDiff = 0.0
        }

        override fun overlapAdd(frameCount: Int, channelCount: Int, outPos: Int, rampDownPos: Int, rampUpPos: Int) {
            for (ch in 0 until channelCount) {
                var o = outPos * channelCount + ch
                var u = rampUpPos * channelCount + ch
                var d = rampDownPos * channelCount + ch
                for (t in 0 until frameCount) {
                    outputBuffer[o] = (
                        inputBuffer[d] * (frameCount - t).toFloat() + inputBuffer[u] * t.toFloat()
                        ) / frameCount.toFloat()
                    o += channelCount
                    d += channelCount
                    u += channelCount
                }
            }
        }

        override fun updatePreviousMinDiff() {
            prevMinDiff = minDiff
        }

        override fun ensureAdditionalFramesInInputBuffer(additionalFrames: Int) {
            inputBuffer = ensureSpace(inputBuffer, sonic.inputFrameCount, additionalFrames)
        }

        override fun ensureAdditionalFramesInOutputBuffer(additionalFrames: Int) {
            outputBuffer = ensureSpace(outputBuffer, sonic.outputFrameCount, additionalFrames)
        }

        override fun ensureAdditionalFramesInPitchBuffer(additionalFrames: Int) {
            pitchBuffer = ensureSpace(pitchBuffer, sonic.pitchFrameCount, additionalFrames)
        }

        override fun zeroInputBuffer(offsetSamples: Int, frameCount: Int) {
            val count = frameCount * sonic.channelCount
            Arrays.fill(inputBuffer, offsetSamples, offsetSamples + count, 0f)
        }

        override fun copyBufferToInputBuffer(buffer: ByteBuffer, bytes: Int) {
            buffer.asFloatBuffer().get(inputBuffer, sonic.inputFrameCount * sonic.channelCount, bytes / 4)
            buffer.position(buffer.position() + bytes)
        }

        override fun copyOutputToByteBuffer(buffer: ByteBuffer, frameCount: Int) {
            buffer.asFloatBuffer().put(outputBuffer, 0, frameCount * sonic.channelCount)
            buffer.position(buffer.position() + frameCount * bytesPerSample * sonic.channelCount)
        }

        override fun copyInputToOutputBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(inputBuffer, srcFrame * channels, outputBuffer, dstFrame * channels, frameCount * channels)
        }

        override fun copyOutputToPitchBuffer(srcFrame: Int, dstFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(outputBuffer, srcFrame * channels, pitchBuffer, dstFrame * channels, frameCount * channels)
        }

        override fun shiftInputBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(inputBuffer, srcFrame * channels, inputBuffer, 0, frameCount * channels)
        }

        override fun shiftOutputBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(outputBuffer, srcFrame * channels, outputBuffer, 0, frameCount * channels)
        }

        override fun shiftPitchBuffer(srcFrame: Int, frameCount: Int) {
            val channels = sonic.channelCount
            System.arraycopy(pitchBuffer, srcFrame * channels, pitchBuffer, 0, frameCount * channels)
        }

        private fun ensureSpace(buffer: FloatArray, frameCount: Int, additionalFrames: Int): FloatArray {
            val channels = sonic.channelCount
            val currentCapacityFrames = buffer.size / channels
            if (frameCount + additionalFrames <= currentCapacityFrames) return buffer
            val newCapacityFrames = currentCapacityFrames * 3 / 2 + additionalFrames
            return buffer.copyOf(newCapacityFrames * channels)
        }
    }

    private companion object {
        const val MINIMUM_PITCH = 65
        const val MAXIMUM_PITCH = 400
        const val AMDF_FREQUENCY = 4_000
        const val HIGH_RATE_SKIP_THRESHOLD = 12
        const val HIGH_RATE_HZ = AMDF_FREQUENCY * (HIGH_RATE_SKIP_THRESHOLD + 1) - 1
        val MINIMUM_SPEEDUP_RATE = 1.00001f.toDouble()
        val MINIMUM_SLOWDOWN_RATE = 0.99999f.toDouble()
    }
}
