package com.leyu.melora.ui.common

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.leyu.melora.R
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.local.LocalMediaIoCoordinator
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.canReadLocalAudio
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.platformSongUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface SongShare {
    data class Link(val text: String) : SongShare
    data class Audio(val file: LocalSong) : SongShare
}

/** 按条目原始来源决定分享内容。在线条目即便命中本地文件也只分享原平台网页。 */
internal fun OnlineSong.shareTarget(local: LocalSong?): SongShare? {
    if (isBookChapter) return null
    if (source == LocalSong.SOURCE) {
        // 只允许来自本机曲库的确切文件，不能信任导入记录中的 URI，也不能把分轨发成整碟。
        if (local == null || local.id != songmid || local.cue != null || raw.optJSONObject("cue") != null) return null
        val address = raw.optString("localUri")
        if (address.isNotEmpty() && address != local.uri) return null
        return SongShare.Audio(local)
    }
    val link = platformSongUrl() ?: return null
    val title = name.trim().takeIf { it.isNotEmpty() }?.let { "《$it》" }
    val artist = singer.trim().takeIf { it.isNotEmpty() }
    val credit = listOfNotNull(title, artist).joinToString(" - ")
    return SongShare.Link(if (credit.isBlank()) link else "$credit\n$link")
}

internal suspend fun SongShare.sendIntent(context: Context): Intent? = when (this) {
    is SongShare.Link -> Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    is SongShare.Audio -> withContext(Dispatchers.IO) {
        val original = file.uri.toUri()
        val uri = SongFileProvider.shareUri(context, original) ?: return@withContext null
        if (!LocalMediaIoCoordinator.withRead(context, original) { canReadLocalAudio(context, uri) }) {
            return@withContext null
        }
        // 实测规格可能是解码格式，接收应用需要原文件的容器类型。
        val container = runCatchingCancellable { context.contentResolver.getType(uri) }.getOrNull()
        Intent(Intent.ACTION_SEND).apply {
            type = container?.takeIf { it.startsWith("audio/") }
                ?: file.mimeType.takeIf { it.startsWith("audio/") } ?: "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/** 抽屉退场后才打开选择器，读文件期间若页面退到后台则不再弹出。 */
internal fun SongShare.open(context: Context, owner: LifecycleOwner) {
    owner.lifecycleScope.launch {
        val send = runCatchingCancellable { sendIntent(context) }.getOrNull()
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
        if (send == null) {
            PlaybackController.postMessage(context, context.getString(R.string.share_audio_unavailable))
            return@launch
        }
        runCatchingCancellable { context.startActivity(Intent.createChooser(send, null)) }
            .onFailure { PlaybackController.postMessage(context, context.getString(R.string.share_song_failed)) }
    }
}
