package com.leyu.melora.playback.local

import com.leyu.melora.playback.skipId3Prefix
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

internal fun File.audioRangeDigest(offset: Long, length: Long): ByteArray =
    RandomAccessFile(this, "r").use { input ->
        require(offset >= 0 && length >= 0 && length <= input.length() - offset)
        input.seek(offset)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(minOf(length, 64L * 1024).toInt())
        var remaining = length
        while (remaining > 0) {
            val count = minOf(remaining, buffer.size.toLong()).toInt()
            input.readFully(buffer, 0, count)
            digest.update(buffer, 0, count)
            remaining -= count
        }
        digest.digest()
    }

/** 只比较容器中应保持原样的编码数据，允许标签改变长度和位置。 */
internal fun File.audioDigest(extension: String): ByteArray = when (extension) {
    ".mp3", ".flac" -> {
        val offset = inputStream().buffered().use { it.skipId3Prefix() }
        RandomAccessFile(this, "r").use { input ->
            if (extension == ".flac") {
                input.seek(offset)
                require(input.readInt() == 0x664C6143) { "FLAC 文件头损坏" }
                var header = input.readInt()
                require(header and Int.MAX_VALUE == 34) { "FLAC STREAMINFO 损坏" }
                val streamInfo = ByteArray(34).also { input.readFully(it) }
                while (header >= 0) {
                    header = input.readInt()
                    input.seek(input.filePointer + (header and 0x00ffffff))
                }
                val start = input.filePointer
                require(start < input.length()) { "FLAC 音频数据缺失" }
                streamInfo + audioRangeDigest(start, input.length() - start)
            } else {
                var end = input.length()
                // ID3v1 的歌名等字段也可能随 ID3v2 一起清除。
                if (end - offset >= 128) {
                    input.seek(end - 128)
                    if (input.readInt() ushr 8 == 0x544147) end -= 128
                }
                require(end > offset) { "MP3 音频数据缺失" }
                audioRangeDigest(offset, end - offset)
            }
        }
    }
    ".m4a", ".mp4" -> mp4AudioDigest(this)
    ".ogg", ".opus" -> oggAudioDigest(this)
    ".wav" -> wavAudioDigest(this)
    ".dsf" -> dsfAudioDigest(this)
    ".wma" -> asfAudioDigest(this)
    ".ape" -> apeAudioDigest(this)
    else -> error("此容器没有音频校验实现")
}

internal class TagSpaceException : IllegalStateException("可用空间不足，无法安全创建音频副本")

/** 同时存在工作副本、编码器输出，content URI 还需一份持久原件。 */
internal fun checkTagSpace(available: Long, size: Long, growth: Long, backup: Boolean) {
    val copies = if (backup) 3 else 2
    if (available < growth || size > (available - growth) / copies) throw TagSpaceException()
}
