package com.leyu.melora.playback.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import com.leyu.melora.playback.Id3Writer
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.detectAudioExtension
import com.leyu.melora.playback.patchFlacTags
import com.leyu.melora.playback.patchMp3Tags
import com.leyu.melora.playback.readBoundedBytes
import com.leyu.melora.playback.replaceFile
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sharedNetworkClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LocalMetadataSnapshot(
    local: LocalSong,
    val revision: String,
    val fileTags: LocalTagPatch,
    val sidecar: Boolean,
    prefillFromLibrary: Boolean = false,
) {
    // 搜索对照与写后索引都要用原曲标签，避免沿用系统扫描返回的空歌手和专辑。
    val local = local.copy(
        title = fileTags.title?.takeIf { it.isNotBlank() } ?: local.title,
        artist = fileTags.artist?.takeIf { it.isNotBlank() } ?: local.artist,
        album = fileTags.album?.takeIf { it.isNotBlank() } ?: local.album,
        year = fileTags.year?.takeIf { it > 0 } ?: local.year,
    )

    // 编辑器保留曲库预填项，补全写入则只按真实文件标签判断缺失。
    val editorTags = fileTags.copy(
        title = fileTags.title ?: local.title,
        artist = fileTags.artist ?: local.artist.takeIf { prefillFromLibrary },
        album = fileTags.album ?: local.album.takeIf { prefillFromLibrary },
        year = fileTags.year ?: local.year.takeIf { prefillFromLibrary },
    )
}

internal data class LocalMetadataEdit(val revision: String, val patch: LocalTagPatch)

/** 系统提取器对部分容器只能识别音频参数。复用各容器已校验边界的标签解析。 */
private fun InputStream.additionalTags(extension: String): LocalTagPatch? = when (extension) {
    ".mp3" -> Id3Writer.readMp3Tags(this)
    ".ogg" -> checkNotNull(readOggTags(this)) { "无法读取 Ogg 标签" }
    ".ape" -> withTagChannel(::readApeTags)
    ".wma" -> withTagChannel(::readAsfTags)
    ".wav", ".dsf" -> withTagChannel { readContainerTags(it, extension) }
    else -> null
}

private inline fun InputStream.withTagChannel(read: (SeekableByteChannel) -> LocalTagPatch?): LocalTagPatch? =
    read(checkNotNull(lyricChannel()) { "音频标签无法随机读取" })

private inline fun <T> Context.readTagStream(uri: Uri, read: (InputStream) -> T): T =
    checkNotNull(contentResolver.openInputStream(uri)) { "无法打开音频文件" }.use(read)

private inline fun <T> readTagsOrNull(requireReadable: Boolean, read: () -> T): T? =
    try {
        read()
    } catch (error: Exception) {
        if (error is CancellationException || requireReadable) throw error
        null
    }

internal fun Context.additionalTags(uri: Uri, extension: String?, requireReadable: Boolean = false): LocalTagPatch? {
    if (extension == null || extension == ".flac" || extension == ".m4a") return null
    return readTagsOrNull(requireReadable) { readTagStream(uri) { it.additionalTags(extension) } }
}

internal suspend fun readLocalMetadata(
    context: Context, song: LocalSong, requireReadable: Boolean = false,
): LocalMetadataSnapshot = withContext(Dispatchers.IO) {
    require(song.cue == null) { "CUE 分轨共用一个文件，不能单独改写" }
    val extension = requireNotNull(song.tagExtension()) { "暂不支持编辑此格式的标签" }
    val uri = song.uri.toUri()
    val sidecar = readSidecarLyrics(context, LocalPlaybackFile(song.uri, song)) != null
    LocalMediaIoCoordinator.withRead(context, uri) {
        val revision = LocalTagFiller.readRevision(context, song)
        if (extension == ".flac") {
            val flac = LocalTagReader.readFlacUnderLease(context, uri, FlacRead.FULL)
            if (requireReadable) check(flac?.audio != null) { "无法读取 FLAC 标签" }
            if (flac?.audio != null) {
                val duration = flac.audio.durationMs.takeIf { it > 0L } ?: song.durationMs
                val tags = flac.tags
                return@withRead LocalMetadataSnapshot(
                    song.copy(durationMs = duration), revision,
                    tags.copy(artist = tags.artist.orEmpty(), album = tags.album.orEmpty(), year = tags.year ?: 0), sidecar,
                )
            }
        }
        val raw = LocalTagReader.readTagUnderReadLease(context, uri)
        if (requireReadable && extension in listOf(".m4a", ".mp3")) {
            // MP4 文字标签及 MP3 的旧版 ID3 回退值由系统读取。
            check(raw != null) { "无法确认音频文件已有标签" }
        }
        val extra = context.additionalTags(uri, extension, requireReadable)
        val lyrics = readTagsOrNull(requireReadable) { context.readTagStream(uri, LocalTagReader::readEmbeddedLyrics) }
        val tags = LocalTagPatch(
            title = extra?.title ?: raw?.title?.takeIf { it.isNotBlank() },
            artist = extra?.artist ?: raw?.artist,
            album = extra?.album ?: raw?.album,
            year = extra?.year ?: raw?.year,
            lyrics = lyrics?.plain?.ifBlank { lyrics.ttml }.orEmpty(),
            cover = extra?.cover ?: if (raw != null || !requireReadable) {
                readTagsOrNull(requireReadable) { LocalTagReader.readPictureUnderLease(context, uri) }
            } else null,
        )
        LocalMetadataSnapshot(song, revision, tags, sidecar, prefillFromLibrary = raw == null)
    }
}

internal suspend fun loadMetadataCover(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val bytes = when (uri.scheme) {
        "content" -> context.contentResolver.openInputStream(uri)?.use { it.readBoundedBytes(16 * 1024 * 1024) }
        "http", "https" -> CoverLoader.fetchBytes(context, uri.toString(), sharedNetworkClient)
        else -> null
    } ?: error("封面过大或无法读取，请更换图片")
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val side = maxOf(options.outWidth, options.outHeight)
    require(minOf(options.outWidth, options.outHeight) > 0 && side <= 32768) { "无法识别封面尺寸" }
    options.inSampleSize = 1
    options.inJustDecodeBounds = false
    while (side / options.inSampleSize > 2048) options.inSampleSize *= 2
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) { "封面解码失败" }
    try {
        if (options.inSampleSize == 1 && bytes.size <= 4 * 1024 * 1024 &&
            options.outMimeType in listOf("image/png", "image/jpeg")) bytes
        else ByteArrayOutputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream) && stream.size() <= 4 * 1024 * 1024) {
                "压缩后封面仍超过 4 MiB，请选择较小图片"
            }
            stream.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

/** 始终改临时副本；未通过格式和歌词回读校验时，调用方不会接触原件。 */
internal fun patchLocalTags(file: File, extension: String, patch: LocalTagPatch) {
    patch.validate()
    require(detectAudioExtension(file) == extension) { "音频内容与文件格式不符" }
    when (extension) {
        ".mp3" -> patchMp3Tags(file, patch)
        ".flac" -> patchFlacTags(file, patch)
        ".m4a" -> patchMp4Tags(file, patch)
        ".ogg" -> patchOggTags(file, patch)
        ".wav" -> patchWavTags(file, patch)
        ".dsf" -> patchDsfTags(file, patch)
        ".wma" -> patchAsfTags(file, patch)
        ".ape" -> {
            val temp = File.createTempFile(".melora-", ".ape", file.parentFile)
            try {
                writeApeTag(file, temp, patch)
                replaceFile(temp, file, requireAtomicMove = true)
            } finally { temp.delete() }
        }
        else -> error("暂不支持编辑此格式")
    }
    check(detectAudioExtension(file) == extension) { "写入后音频格式校验失败" }
    if (extension == ".flac") {
        val result = file.inputStream().buffered().use { LocalTagReader.readFlac(it, if (patch.cover != null) FlacRead.FULL else FlacRead.TAGS) }
        checkNotNull(result) { "FLAC 标签回读失败" }
        verifyFlacChanges(patch, result)
        return
    }
    patch.lyrics?.let { text ->
        val result = file.inputStream().use(LocalTagReader::readEmbeddedLyrics)
        check(result?.plain.orEmpty().trim() == text.trim() && result?.ttml.isNullOrBlank()) { "歌词回读校验失败" }
    }
}

/** 临时文件的修改项必须从真实标签读回，不能以系统索引或提交草稿作为成功依据。 */
internal fun verifyFlacChanges(patch: LocalTagPatch, result: LocalTagReader.FlacMetadata) {
    val tags = result.tags
    patch.title?.let { check(tags.title == it) { "歌曲名回读校验失败" } }
    patch.artist?.let { check(tags.artist.orEmpty() == it) { "歌手回读校验失败" } }
    patch.album?.let { check(tags.album.orEmpty() == it) { "专辑回读校验失败" } }
    patch.year?.let { check((tags.year ?: 0) == it) { "年份回读校验失败" } }
    patch.lyrics?.let {
        check(tags.lyrics.orEmpty() == it && result.lyrics?.ttml.isNullOrBlank()) { "歌词回读校验失败" }
    }
    patch.cover?.let {
        check(if (it.isEmpty()) tags.cover == null else it.contentEquals(tags.cover)) { "封面回读校验失败" }
    }
}
