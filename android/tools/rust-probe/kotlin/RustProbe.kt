package com.leyu.melora.playback

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import com.leyu.melora.playback.local.FlacRead
import com.leyu.melora.playback.local.LocalTagReader
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin

/** 仅由工具清单加载。没有播放器、Activity 或设备文件输入。 */
@Keep
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RustProbe : Instrumentation() {
    private external fun process(op: Int, rate: Int, input: ByteBuffer, output: ByteBuffer): Int
    private var only = ""
    private val report = StringBuilder()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        only = arguments?.getString("only").orEmpty()
        start()
    }

    override fun onStart() {
        val status = runCatching {
            if (only == "stream") return@runCatching stream()
            require(only in listOf("", "kt", "rs"))
            if (only != "kt") System.loadLibrary("probe")
            if (only.isEmpty()) checkPcmBoundaries()
            for (rate in listOf(44_100, 96_000, 192_000, 384_000)) {
                val input = signal(rate)
                for (op in listOf(16, 24, 32, 2, 3, 4)) compare(op, rate, input)
            }
            compare(5, 0, library())
            report.appendLine("OK rows=25 mode=$only pssKiB=${Debug.getPss()}")
        }.exceptionOrNull()
        if (status != null) report.appendLine(status.stackTraceToString())
        finish(if (status == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", report.toString()) })
    }

    private fun direct(n: Int): ByteBuffer = ByteBuffer.allocateDirect(n).order(ByteOrder.LITTLE_ENDIAN)

    // 同一个入口分别在前后两个版本上运行。首轮校验不计时，后续只消费缓冲区。
    private fun stream() {
        for (rate in listOf(44_100, 96_000, 384_000)) {
            val input = signal(rate)
            val format = Format.Builder().setSampleRate(rate).setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
            for ((encoding, speed) in listOf(
                C.ENCODING_PCM_16BIT to 1f, C.ENCODING_PCM_24BIT to 1f, C.ENCODING_PCM_32BIT to 1f,
                C.ENCODING_PCM_FLOAT to 1.5f, C.ENCODING_PCM_24BIT to 1.5f, C.ENCODING_PCM_16BIT to 0.75f,
            )) {
                val cpu = LongArray(8)
                val elapsed = LongArray(cpu.size * ((rate + 1023) / 1024))
                val digest = java.util.zip.CRC32()
                var count = 0
                var bytes = 0
                var pss = 0L
                val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
                for (round in -3 until cpu.size) {
                    val pipe = PcmPipeline(format, null, encoding, true, speed != 1f, PlaybackParameters(speed), chain)
                    var written = 0
                    val sink: (ByteBuffer) -> Boolean = {
                        written += it.remaining()
                        if (round == -3) digest.update(it) else it.position(it.limit())
                        true
                    }
                    input.clear()
                    val start = Debug.threadCpuTimeNanos()
                    while (input.position() < input.capacity()) {
                        input.limit(minOf(input.capacity(), input.position() + 1024 * 8))
                        val t = System.nanoTime()
                        check(pipe.write(input, sink))
                        if (round >= 0) elapsed[count++] = System.nanoTime() - t
                    }
                    check(pipe.drain(true, sink))
                    if (round >= 0) cpu[round] = Debug.threadCpuTimeNanos() - start
                    if (round == -3) bytes = written
                    check(written > 0 && written == bytes)
                    if (round == -1) {
                        Runtime.getRuntime().gc()
                        Thread.sleep(60)
                        pss = Debug.getPss()
                    }
                    pipe.reset()
                }
                check(count == elapsed.size)
                elapsed.sort()
                report.appendLine("stream $rate/$encoding/$speed bytes=$bytes crc=${digest.value} cpuNs=${cpu.joinToString(",")} " +
                    "p95Ns=${elapsed[count * 95 / 100]} p99Ns=${elapsed[count * 99 / 100]} pssKiB=$pss")
            }
        }
        report.appendLine("OK streams=18")
    }

    private fun checkPcmBoundaries() {
        for (bits in listOf(16, 24, 32)) {
            val half = 0.5f / (1L shl (bits - 1))
            val samples = floatArrayOf(-2f, -1f, -0.5f, -half, 0f, half, 0.5f, 1f,
                2f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)
            val input = direct(samples.size * 4)
            input.asFloatBuffer().put(samples)
            val output = direct(samples.size * (bits / 8))
            val n = process(bits, 44_100, input, output)
            check(n == output.capacity())
            check(output == reference(bits, 44_100, input)()) { "PCM$bits boundary mismatch" }
        }
    }

    // 一秒双声道信号，周期分量叠加确定性噪声。
    private fun signal(rate: Int): ByteBuffer {
        val input = direct(rate * 8)
        var state = 123
        repeat(rate * 2) { i ->
            state = state * 1664525 + 1013904223
            val hz = if (i % 2 == 0) 191.0 else 259.0
            input.putFloat((0.75 * sin(2 * Math.PI * hz * (i / 2) / rate) + state * 1e-10).toFloat())
        }
        return input.apply { flip() }
    }

    private fun compare(op: Int, rate: Int, input: ByteBuffer) {
        val capacity = when (op) {
            16, 24, 32 -> rate * 2 * (op / 8)
            3 -> 48_000 * 8
            4 -> (rate * 2 + 1) / 3 * 8
            else -> input.capacity()
        }
        val key = "$op/$rate"
        val native = if (only == "kt") null else direct(capacity)
        val kotlin = if (only == "rs") null else reference(op, rate, input)
        fun run(rust: Boolean): ByteBuffer {
            input.rewind()
            if (!rust) return checkNotNull(kotlin).invoke()
            val output = checkNotNull(native).apply { clear() }
            val n = process(op, rate, input, output)
            check(n in 1..capacity) { "$key invalid size $n" }
            return output.apply { limit(n) }
        }
        if (only.isNotEmpty()) {
            repeat(3) { check(run(only == "rs").hasRemaining()) }
            // 固定输入和可复用工作区仍被下一次调用持有，避免把已失效批次当成常驻内存。
            Runtime.getRuntime().gc()
            System.runFinalization()
            Thread.sleep(80)
            report.appendLine("active $key ${Debug.getPss()}")
            check(run(only == "rs").hasRemaining())
            return
        }
        val ref = run(false)
        val actual = run(true)
        check(actual.remaining() == ref.remaining()) { "$key bytes Kotlin=${ref.remaining()} Rust=${actual.remaining()}" }
        val bytes = ref.remaining()
        var error = 0f
        if (op in 2..4) {
            while (actual.hasRemaining()) error = maxOf(error, abs(actual.float - ref.float))
            check(error <= 1e-6f) { "$key maxAbs=$error" }
        } else {
            check(actual == ref) { "$key PCM or index mismatch" }
        }
        val times = Array(2) { LongArray(10) }
        val wall = Array(2) { LongArray(10) }
        repeat(13) { round ->
            var first: ByteBuffer? = null
            for (order in 0..1) {
                val side = order xor (round and 1)
                val start = System.nanoTime()
                val cpu = Debug.threadCpuTimeNanos()
                val result = run(side == 1)
                val cost = Debug.threadCpuTimeNanos() - cpu
                val elapsed = System.nanoTime() - start
                check(result.remaining() == bytes && cost > 0)
                if (order == 0) first = result else {
                    check(first == result) { "$key repeated batch mismatch" }
                }
                if (round >= 3) {
                    times[side][round-3] = cost / 1000
                    wall[side][round-3] = elapsed / 1000
                }
            }
        }
        report.appendLine("$key bytes=$bytes error=$error cpu_us=${times[0].joinToString(",")}/${times[1].joinToString(",")} wall_us=${wall[0].joinToString(",")}/${wall[1].joinToString(",")}")
    }

    private fun reference(op: Int, rate: Int, input: ByteBuffer): () -> ByteBuffer {
        if (op == 5) return { index(input) }
        if (op == 3) {
            val format = Format.Builder().setSampleRate(rate).setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
            val output = direct(48_000 * 8)
            val sink: (ByteBuffer) -> Boolean = { output.put(it); true }
            return {
                val pipe = PcmPipeline(format, null, C.ENCODING_PCM_FLOAT, true, false, PlaybackParameters.DEFAULT,
                    PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), 48_000)
                output.clear()
                check(pipe.write(input, sink) && pipe.drain(true, sink))
                output.apply { flip() }
            }
        }
        val processor: AudioProcessor = when (op) {
            2 -> PcmEffectsAudioProcessor(AudioEffects.preset("pop").copy(concert = true))
            4 -> FastSonicAudioProcessor().apply { setSpeed(1.5f) }
            16 -> ToInt16PcmAudioProcessor()
            24 -> FloatToWidePcmProcessor(C.ENCODING_PCM_24BIT)
            32 -> FloatToWidePcmProcessor(C.ENCODING_PCM_32BIT)
            else -> error("unknown operation")
        }
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        return {
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
            processor.queueInput(input)
            processor.queueEndOfStream()
            processor.output
        }
    }

    private fun library(): ByteBuffer {
        val data = direct(4096 * 192)
        val info = ByteArray(34)
        ByteBuffer.wrap(info).putShort(4096).putShort(4096).putLong(10,
            (44100L shl 44) or (1L shl 41) or (15L shl 36) or 441000L)
        repeat(4096) { row ->
            val id = row * 7919 % 3500
            val offset = data.position()
            data.putInt(0).putInt(0x43614c66).putInt(0x22000000).put(info)
            val header = data.position()
            data.putInt(0).putInt(0).putInt(2)
            for (tag in listOf("TITLE=曲目$id", "ARTIST=歌手${id % 123}")) {
                val bytes = tag.toByteArray()
                data.putInt(bytes.size).put(bytes)
            }
            val length = data.position() - header - 4
            data.putInt(header, Integer.reverseBytes(0x84000000.toInt() or length))
            data.putInt(offset, data.position() - offset - 4)
        }
        data.flip()
        return data.slice().order(ByteOrder.LITTLE_ENDIAN)
    }

    // 使用实际曲库读取器，除这两个字段外它还解析 STREAMINFO、其他标签与歌词。
    private fun index(input: ByteBuffer): ByteBuffer {
        val keys = sortedSetOf<String>()
        while (input.hasRemaining()) {
            val record = ByteArray(input.int)
            input.get(record)
            val tags = checkNotNull(LocalTagReader.readFlac(ByteArrayInputStream(record), FlacRead.TAGS)).tags
            keys.add("${tags.title}\t${tags.artist}\n")
        }
        check(keys.size == 3500)
        return ByteBuffer.wrap(keys.joinToString("").toByteArray())
    }
}
