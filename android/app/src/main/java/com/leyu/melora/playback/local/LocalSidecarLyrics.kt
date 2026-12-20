package com.leyu.melora.playback.local

import android.content.Context
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricParser
import com.leyu.melora.playback.readBoundedBytes
import com.leyu.melora.playback.recoverableOrNull
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val LYRIC_EXTENSIONS = listOf("ttml", "yrc", "qrc", "krc", "lrc")
private const val MAX_LYRIC_BYTES = 2 * 1024 * 1024

/** 仅尝试同目录同文件名，不能用歌曲标题或显示目录名推断绝对路径。 */
internal suspend fun readSidecarLyrics(context: Context, file: LocalPlaybackFile): List<LyricLine>? = recoverableOrNull {
    val uri = file.uri.toUri()
    val resolver = context.contentResolver
    if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
        val song = file.song?.let { LocalMediaStore.find(it.id)?.takeIf { current -> current.uri == file.uri } }
            ?: LocalMediaStore.findByUri(file.uri) ?: file.song
        return@recoverableOrNull firstReadableLyrics(song?.lyricDocumentIds.orEmpty()) { id ->
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(uri, id))
        }
    }
    // 媒体库的音频授权不保证能读旁边的文本文件。无法打开时沿用内嵌/在线歌词。
    val path = when {
        uri.scheme == "file" -> uri.path
        uri.authority == MediaStore.AUTHORITY -> resolver.query(
            uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null,
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
        else -> null
    } ?: return@recoverableOrNull null
    val audio = File(path)
    if (!audio.isAbsolute || audio.extension.isEmpty()) return@recoverableOrNull null
    firstReadableLyrics(LYRIC_EXTENSIONS) { extension ->
        val base = audio.nameWithoutExtension
        val sibling = File(audio.parentFile, "$base.$extension")
        val readable = if (sibling.isFile) sibling else File(audio.parentFile, "$base.${extension.uppercase()}")
        readable.takeIf { it.isFile }?.inputStream()
    }
}

internal suspend fun firstReadableLyrics(ids: List<String>, open: (String) -> InputStream?): List<LyricLine>? {
    for (id in ids) {
        currentCoroutineContext().ensureActive()
        val lines = recoverableOrNull {
            val bytes = open(id)?.use { it.readBoundedBytes(MAX_LYRIC_BYTES) } ?: return@recoverableOrNull null
            currentCoroutineContext().ensureActive()
            if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "krc1") return@recoverableOrNull null
            LyricParser.parse(decodeLocalText(bytes) ?: return@recoverableOrNull null)
        }
        if (!lines.isNullOrEmpty()) return lines
    }
    return null
}

internal fun decodeLocalText(bytes: ByteArray): String? {
    return when (if (bytes.size >= 2) ByteBuffer.wrap(bytes).char.code else 0) {
        0xFEFF, 0xFFFE -> String(bytes, Charsets.UTF_16)
        else -> try {
            if (0.toByte() in bytes) return null
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            charset("GB18030").newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        }
    }
}
