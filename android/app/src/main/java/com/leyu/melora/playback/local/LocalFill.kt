package com.leyu.melora.playback.local

import android.content.Context
import android.net.Uri
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.NetworkState
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.writeCacheFile
import java.io.File
import java.io.IOException

/** 配置变化后只重新检查缺口；保存方式改变时也必须重新核对真实标签。 */
internal data class LocalFillOptions(
    val fields: Int = MeloraSettings.localFillFields.value,
    val writeFile: Boolean = MeloraSettings.localFillWriteFile.value,
    val wifiOnly: Boolean = MeloraSettings.localFillWifiOnly.value,
) {
    val profile = fields or (if (writeFile) 32 else 0)
    fun permitsNetwork(context: Context) = !wifiOnly || NetworkState.isWifi(context)
    fun enabledFor(song: LocalSong) = fields and song.manualFields.inv()
}

/** 选中自动补全的字段由统一匹配处理，播放页不再抢跑一次单平台查询。 */
internal fun LocalSong?.deferLocalLookup(context: Context, field: Int, missing: Boolean = true): Boolean {
    if (this == null || cue != null || !MeloraSettings.localAutoFillInfo.value) return false
    val options = LocalFillOptions()
    return (missing && options.fields and field != 0) || !options.permitsNetwork(context)
}

internal fun shouldFillLocalInfo(song: LocalSong, options: LocalFillOptions = LocalFillOptions()): Boolean {
    val enabled = options.enabledFor(song)
    if (song.cue != null || enabled == 0) return false
    if (!song.infoFilled || song.fillProfile != 0 && song.fillProfile != options.profile) return true
    if (song.fillProfile == 0 && options.writeFile) return true
    return enabled and LocalFillFields.COVER != 0 && song.coverUri.isNullOrBlank()
}

internal data class LocalInfoGaps(
    val artist: Boolean,
    val album: Boolean,
    val cover: Boolean,
    val lyric: Boolean,
    val year: Boolean,
) {
    val any: Boolean get() = unresolvedRequired || year
    val unresolvedRequired: Boolean get() = artist || album || cover || lyric
    fun remaining(patch: LocalTagPatch) = LocalInfoGaps(
        artist && patch.artist == null, album && patch.album == null, cover && patch.cover == null,
        lyric && patch.lyrics == null, year && patch.year == null,
    )
}

internal fun localInfoGaps(
    song: LocalSong, hasCover: Boolean, hasLyric: Boolean, fields: Int = LocalFillFields.ALL,
) = LocalInfoGaps(
    artist = fields and LocalFillFields.ARTIST != 0 && song.artist.isBlank(),
    album = fields and LocalFillFields.ALBUM != 0 && song.album.isBlank(),
    cover = fields and LocalFillFields.COVER != 0 && !hasCover,
    lyric = fields and LocalFillFields.LYRICS != 0 && !hasLyric,
    year = fields and LocalFillFields.YEAR != 0 && song.year <= 0,
)

internal fun LocalMetadataSnapshot.fileGaps(fields: Int): LocalInfoGaps = localInfoGaps(
    song = local.copy(artist = fileTags.artist.orEmpty(), album = fileTags.album.orEmpty(), year = fileTags.year ?: 0),
    hasCover = fileTags.cover?.isNotEmpty() == true,
    hasLyric = sidecar || !fileTags.lyrics.isNullOrBlank(),
    fields = fields,
)

internal fun LocalTagPatch.fieldMask(): Int =
    (if (artist != null) LocalFillFields.ARTIST else 0) or
        (if (album != null) LocalFillFields.ALBUM else 0) or
        (if (year != null) LocalFillFields.YEAR else 0) or
        (if (cover != null) LocalFillFields.COVER else 0) or
        (if (lyrics != null) LocalFillFields.LYRICS else 0)

internal fun mergeLocalInfo(local: LocalSong, patch: LocalTagPatch, coverUri: String?): LocalSong = local.copy(
    artist = local.artist.ifBlank { patch.artist.orEmpty() },
    album = local.album.ifBlank { patch.album.orEmpty() },
    year = local.year.takeIf { it > 0 } ?: patch.year ?: 0,
    coverUri = local.coverUri ?: coverUri,
)

// 曲库附件不进入易清理的网络缓存，也不把整段歌词、图片塞进每次重写的歌曲索引。
private fun fillDirectory(context: Context) = File(context.filesDir, "local_fill")

internal fun LocalSong.libraryLyricText(context: Context): String? {
    val key = libraryLyrics ?: return null
    return try {
        File(fillDirectory(context), "$key.lrc").readText().takeIf { it.isNotBlank() }
    } catch (_: IOException) { null }
}

internal fun saveLibraryPatch(context: Context, local: LocalSong, patch: LocalTagPatch): LocalSong {
    val directory = fillDirectory(context)
    if (patch.cover != null || patch.lyrics != null) directory.mkdirs()
    val cover = patch.cover?.let {
        val key = "${local.id}:${local.uri}:${local.modifiedAt}:${local.sizeBytes}:${local.tagEditId}".sha256Hex()
        Uri.fromFile(writeCacheFile(File(directory, "$key.img"), it, durable = true)).toString()
    }
    val lyrics = patch.lyrics?.let {
        val key = it.sha256Hex()
        writeCacheFile(File(directory, "$key.lrc"), it.toByteArray(), durable = true)
        key
    }
    return mergeLocalInfo(local, patch, cover).copy(libraryLyrics = lyrics ?: local.libraryLyrics)
}

/** 全量扫描完成后再清理已无引用的附件，避开正在提交的临时文件和新附件。 */
internal fun pruneLocalFillFiles(context: Context, songs: List<LocalSong>) {
    val files = fillDirectory(context).listFiles() ?: return
    val keep = hashSetOf<String>()
    for (song in songs) {
        song.libraryLyrics?.let { keep += "$it.lrc" }
        song.coverUri?.let { keep += it.substringAfterLast('/') }
    }
    val cutoff = System.currentTimeMillis() - 86_400_000L
    for (file in files) {
        if (file.name !in keep && file.lastModified() < cutoff && file.extension in setOf("img", "lrc")) file.delete()
    }
}
