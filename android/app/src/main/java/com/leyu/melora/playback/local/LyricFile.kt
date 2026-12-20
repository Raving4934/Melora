package com.leyu.melora.playback.local

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

/** 尾置标签只访问索引和标签区，不把整首歌读入内存。 */
internal fun SeekableByteChannel.readAt(offset: Long, size: Int): ByteArray {
    if (offset < 0 || size < 0 || offset > size() - size) throw EOFException()
    position(offset)
    val buffer = ByteBuffer.allocate(size)
    while (buffer.hasRemaining()) if (read(buffer) <= 0) throw EOFException()
    return buffer.array()
}

/** 仅处理从文件头开始的流。不可寻址的管道仍由原来的流式标签读取器处理。 */
internal fun InputStream.lyricChannel(): SeekableByteChannel? = when (this) {
    is FileInputStream -> runCatching { channel.takeIf { it.position() == 0L && it.size() > 0L } }.getOrNull()
    is ByteArrayInputStream -> ByteArrayChannel(this)
    else -> null
}

private class ByteArrayChannel(private val input: ByteArrayInputStream) : SeekableByteChannel {
    private val length = input.available().toLong()
    init { input.mark(0) }
    override fun size() = length
    override fun position() = length - input.available()
    override fun position(newPosition: Long): SeekableByteChannel {
        input.reset()
        if (input.skip(newPosition) != newPosition) throw EOFException()
        return this
    }
    override fun read(dst: ByteBuffer): Int {
        val count = input.read(dst.array(), dst.arrayOffset() + dst.position(), dst.remaining())
        if (count > 0) dst.position(dst.position() + count)
        return count
    }
    override fun isOpen() = true
    override fun close() = Unit
    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()
}
