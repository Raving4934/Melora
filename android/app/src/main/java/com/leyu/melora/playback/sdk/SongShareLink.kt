package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.PlatformSource

private val numericId = Regex("[1-9][0-9]{0,18}")
private val tencentMid = Regex("[A-Za-z0-9]{14}")
private val kugouHash = Regex("[A-Fa-f0-9]{32}")

/** 仅生成原平台公开的歌曲详情页地址。 */
internal fun OnlineSong.platformSongUrl(): String? {
    if (isBookChapter) return null
    return when (PlatformSource.fromId(source)) {
        PlatformSource.Netease -> songmid.takeIf(numericId::matches)?.let { "https://music.163.com/song?id=$it" }
        PlatformSource.Tencent -> songmid.takeIf(tencentMid::matches)?.let { "https://y.qq.com/n/ryqq/songDetail/$it" }
        PlatformSource.Kuwo -> songmid.takeIf(numericId::matches)?.let { "https://www.kuwo.cn/play_detail/$it" }
        PlatformSource.Kugou -> {
            val hash = raw.optString("hash").takeIf(kugouHash::matches) ?: return null
            val album = albumId.takeIf(numericId::matches) ?: return null
            "https://www.kugou.com/song/#hash=$hash&album_id=$album"
        }
        // 官方移动分享页接受目录 songId，旧桌面歌曲页已重定向到首页。
        PlatformSource.Migu -> songmid.takeIf(numericId::matches)?.let {
            "https://h5.nf.migu.cn/app/v4/p/share/song/index.html?id=$it"
        }
        PlatformSource.All, null -> null
    }
}
