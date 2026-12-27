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
    private external fun process(rate: Int, input: ByteBuffer, output: ByteBuffer): Int
    private var only = ""
    private val report = StringBuilder()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        only = arguments?.getString("only").orEmpty()
        start()
    }

    override fun onStart() {
        val status = runCatching {
            if (only == "stream" || only == "rate") return@runCatching stream()
            if (only == "library") return@runCatching library()
            require(only in listOf("", "kt", "rs"))
            if (only != "kt") System.loadLibrary("probe")
            for (rate in listOf(44_100, 96_000, 192_000, 384_000)) {
                compare(rate, signal(rate))
            }
            report.appendLine("OK rows=4 mode=$only pssKiB=${Debug.getPss()}")
        }.exceptionOrNull()
        if (status != null) report.appendLine(status.stackTraceToString())
        finish(if (status == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", report.toString()) })
    }

    private fun direct(n: Int): ByteBuffer = ByteBuffer.allocateDirect(n).order(ByteOrder.LITTLE_ENDIAN)

    // 同一个入口分别在前后两个版本上运行。首轮校验不计时，后续只消费缓冲区。
    private fun stream() {
        val resampling = only == "rate"
        val routes = if (resampling) listOf(
            44_100 to 48_000, 48_000 to 44_100, 96_000 to 44_100,
            96_000 to 48_000, 192_000 to 48_000, 384_000 to 48_000, 768_000 to 384_000,
        ) else listOf(44_100, 96_000, 384_000).map { it to it }
        var cases = 0
        for ((rate, target) in routes) {
            val input = signal(rate)
            val format = Format.Builder().setSampleRate(rate).setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
            val formats = if (resampling) listOf(C.ENCODING_PCM_FLOAT to 1f, C.ENCODING_PCM_24BIT to 1.5f)
            else listOf(
                C.ENCODING_PCM_16BIT to 1f, C.ENCODING_PCM_24BIT to 1f, C.ENCODING_PCM_32BIT to 1f,
                C.ENCODING_PCM_FLOAT to 1.5f, C.ENCODING_PCM_24BIT to 1.5f, C.ENCODING_PCM_16BIT to 0.75f,
            )
            for ((encoding, speed) in formats) {
                val cpu = LongArray(8)
                val elapsed = LongArray(cpu.size * ((rate + 1023) / 1024))
                val digest = java.util.zip.CRC32()
                var count = 0
                var bytes = 0
                var pss = 0L
                val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
                for (round in -3 until cpu.size) {
                    val pipe = PcmPipeline(format, null, encoding, true, speed != 1f, PlaybackParameters(speed), chain, target)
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
                val route = if (resampling) "$rate-$target" else "$rate"
                cases++
                report.appendLine("stream $route/$encoding/$speed bytes=$bytes crc=${digest.value} cpuNs=${cpu.joinToString(",")} " +
                    "p95Ns=${elapsed[count * 95 / 100]} p99Ns=${elapsed[count * 99 / 100]} pssKiB=$pss")
            }
        }
        report.appendLine("OK streams=$cases")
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

    private fun compare(rate: Int, input: ByteBuffer) {
        val capacity = input.capacity()
        val key = "effects/$rate"
        val native = if (only == "kt") null else direct(capacity)
        val kotlin = if (only == "rs") null else reference(rate, input)
        fun run(rust: Boolean): ByteBuffer {
            input.rewind()
            if (!rust) return checkNotNull(kotlin).invoke()
            val output = checkNotNull(native).apply { clear() }
            val n = process(rate, input, output)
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
        while (actual.hasRemaining()) error = maxOf(error, abs(actual.float - ref.float))
        check(error <= 1e-6f) { "$key maxAbs=$error" }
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

    private fun reference(rate: Int, input: ByteBuffer): () -> ByteBuffer {
        val processor = PcmEffectsAudioProcessor(AudioEffects.preset("pop").copy(concert = true))
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        return {
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
            processor.queueInput(input)
            processor.queueEndOfStream()
            processor.output
        }
    }

    // 与分块测试一样，用同一个真实入口比较提交，保留同名文件和各自的标签。
    private fun library() {
        val info = ByteBuffer.allocate(34).putShort(4096).putShort(4096).putLong(10,
            (44100L shl 44) or (1L shl 41) or (15L shl 36) or 441000L).array()
        fun record(row: Int, cover: String): ByteArray {
            val fields = listOf("TITLE=曲目${row % 3500}", "ARTIST=歌手${row % 100}", "ALBUM=专辑", "DATE=2024",
                "LYRICS=test-$row", "METADATA_BLOCK_PICTURE=$cover").map { it.encodeToByteArray() }
            val size = 8 + fields.sumOf { 4 + it.size }
            return ByteBuffer.allocate(46 + size).putInt(0x664c6143).putInt(34).put(info)
                .putInt(0x84000000.toInt() or size).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(fields.size)
                .apply { fields.forEach { putInt(it.size).put(it) } }.array()
        }
        val cover = record(0, "A".repeat(256 * 1024))
        for (files in listOf(Array(4096) { record(it, "") }, Array(64) { cover })) {
            val cpu = LongArray(8)
            repeat(11) { round ->
                val start = Debug.threadCpuTimeNanos()
                val result = files.map { LocalTagReader.readFlac(ByteArrayInputStream(it), FlacRead.TAGS) }
                if (round >= 3) cpu[round - 3] = Debug.threadCpuTimeNanos() - start
                result.forEachIndexed { i, metadata ->
                    val row = if (files[i] === cover) 0 else i
                    val tags = checkNotNull(metadata).tags
                    check(tags.title == "曲目${row % 3500}" && tags.artist == "歌手${row % 100}" &&
                        tags.album == "专辑" && tags.year == 2024 && tags.cover == null && tags.lyrics == "test-$row")
                }
            }
            report.appendLine("library files=${files.size} cpuNs=${cpu.joinToString(",")}")
        }
        report.appendLine("OK library=2")
    }
}
