package com.leyu.melora.playback.local

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.IndexSeekMap
import com.leyu.melora.playback.CacheBudget
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.writeCacheFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 只保存实际读过的 MP3 帧锚点。缓存缺失、损坏或被系统回收时仍从首帧准确定位。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object Mp3SeekCache {
    const val DIRECTORY = "mp3-seek"
    private const val MIN_DURATION_US = 30L * 60 * 1_000_000
    private const val POINT_BYTES = 2 * Long.SIZE_BYTES
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val CRC_BYTES = Int.SIZE_BYTES
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var generation = 0L

    fun open(stream: LocalStreamInfo, size: Long, first: Long, durationUs: Long): Session? {
        // Xing 时长按最后一个采样点计算，整 30 分钟可能差不到 1 ms。
        if (durationUs < MIN_DURATION_US - 1_000L || first !in 0 until size || Build.VERSION.SDK_INT < 27) return null
        val epoch = generation
        val uri = stream.uri
        return try {
            // 不用曲库中可能过期的秒级时间。只接受与提取器长度一致的整文件，排除管道和片段。
            val stat = if (uri.scheme == "file") {
                Os.stat(uri.path ?: return null)
            } else {
                val options = Bundle().apply {
                    if (Build.VERSION.SDK_INT >= 31) putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true)
                }
                stream.context.contentResolver.openTypedAssetFileDescriptor(uri, "*/*", options)?.use { fd ->
                    if (fd.startOffset != 0L || fd.length != size) return null
                    Os.fstat(fd.fileDescriptor)
                } ?: return null
            }
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != size || stat.st_ino == 0L ||
                stat.st_mtime <= 0L || stat.st_ctime <= 0L) return null
            // 从打开播放流到读取身份之间若发生写入或替换，本次不跨播放期复用。
            if (stat.st_ctime * 1000L + stat.st_ctim.tv_nsec / 1_000_000L >= stream.openedAtMs) return null
            val key = ("v1|$uri|$size|$first|$durationUs|${stat.st_dev}|${stat.st_ino}|" +
                "${stat.st_mtime}.${stat.st_mtim.tv_nsec}|${stat.st_ctime}.${stat.st_ctim.tv_nsec}").sha256Hex()
            val file = stream.context.cacheDir.resolve(DIRECTORY).resolve("$key.idx")
            Session(file, epoch, first, durationUs, read(file, first, size, durationUs))
        } catch (_: Exception) {
            null
        }
    }

    // 文件头为 CRC32，后续每个点为一对 64 位时间和字节偏移。首帧已由本次探测取得。
    private fun read(file: File, first: Long, size: Long, durationUs: Long): ByteArray? {
        if (!file.isFile) return null
        // 原子替换保证同一个描述符只读到一版，命中时无需等待其他文件落盘或淘汰。
        fun load() = file.inputStream().use { input ->
            val length = input.channel.size()
            if (length in (CRC_BYTES + POINT_BYTES).toLong()..MAX_BYTES.toLong() &&
                (length - CRC_BYTES) % POINT_BYTES == 0L) {
                ByteArray(length.toInt()).also { DataInputStream(input).readFully(it) }
                    .takeIf { valid(it, first, size, durationUs) }
            } else null
        }
        load()?.let {
            file.setLastModified(System.currentTimeMillis())
            return it
        }
        synchronized(this) {
            if (file.isFile && load() == null && file.delete()) CacheBudget.changed()
        }
        return null
    }

    private fun checksum(raw: ByteArray) = CRC32().apply {
        update(raw, CRC_BYTES, raw.size - CRC_BYTES)
    }.value.toInt()

    private fun valid(raw: ByteArray, first: Long, size: Long, durationUs: Long): Boolean {
        val buffer = ByteBuffer.wrap(raw)
        if (buffer.int != checksum(raw)) return false
        var time = 0L
        var position = first
        while (buffer.hasRemaining()) {
            val next = buffer.long
            val offset = buffer.long
            if (next < time + C.MICROS_PER_SECOND || next > durationUs || offset <= position || offset >= size) return false
            time = next
            position = offset
        }
        return true
    }

    class Session internal constructor(
        private val file: File, private val epoch: Long, first: Long, durationUs: Long, raw: ByteArray?,
    ) {
        val index = IndexSeekMap(longArrayOf(first), longArrayOf(0L), durationUs)
        private val bytes = ByteArrayOutputStream((raw?.size ?: 0) + 4096)
        private val output = DataOutputStream(bytes)
        private var saved = raw?.size ?: CRC_BYTES

        init {
            if (raw == null) {
                output.writeInt(0)
            } else {
                output.write(raw)
                val buffer = ByteBuffer.wrap(raw)
                buffer.position(CRC_BYTES)
                while (buffer.hasRemaining()) index.addSeekPoint(buffer.long, buffer.long)
            }
        }

        fun append(timeUs: Long, position: Long, scanning: Boolean) {
            if (epoch != generation || bytes.size() + POINT_BYTES > MAX_BYTES || timeUs > index.durationUs) return
            output.writeLong(timeUs)
            output.writeLong(position)
            // 远跳时整段只写一次，顺播时每约五分钟留一个恢复点。
            if (!scanning && bytes.size() - saved >= 300 * POINT_BYTES) save()
        }

        fun save(): Job? {
            if (epoch != generation || bytes.size() == saved || bytes.size() < CRC_BYTES + 30 * POINT_BYTES) return null
            val raw = bytes.toByteArray()
            saved = raw.size
            return writer.launch {
                ByteBuffer.wrap(raw).putInt(checksum(raw))
                try {
                    synchronized(Mp3SeekCache) {
                        // 旧播放期晚释放时不得覆盖更完整的索引，清空前排队的任务也不能复活。
                        if (epoch != generation || raw.size > CacheBudget.limits.mp3IndexBytes || file.length() >= raw.size) return@launch
                        file.parentFile!!.mkdirs()
                        writeCacheFile(file, raw)
                    }
                    CacheBudget.changed()
                } catch (_: IOException) {
                    // 设备空间不足时丢弃缓存，当前播放期的内存索引不受影响。
                } catch (_: SecurityException) {
                    // 存储不可用。
                }
            }
        }
    }

    @Synchronized
    fun trimDisk(context: Context, maxBytes: Long): Long {
        val files = context.cacheDir.resolve(DIRECTORY).listFiles() ?: return 0L
        val entries = files.filter { it.extension == "idx" || !it.delete() }
        var used = entries.sumOf { it.length() }
        var count = entries.size
        if (count <= 128 && used <= maxBytes) return used
        for ((file, _) in entries.map { it to it.lastModified() }.sortedBy { it.second }) {
            val size = file.length()
            if (file.delete()) {
                used -= size
                count--
            }
            if (count <= 128 && used <= maxBytes) break
        }
        return used
    }

    @Synchronized
    fun clear(context: Context) {
        generation++
        val dir = context.cacheDir.resolve(DIRECTORY)
        if (dir.exists() && !dir.deleteRecursively()) throw IOException("MP3 定位索引清理失败")
        CacheBudget.changed()
    }
}
