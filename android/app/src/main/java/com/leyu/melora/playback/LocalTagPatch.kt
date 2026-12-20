package com.leyu.melora.playback

/** null 保留原标签；空字符串、0 年和空字节数组表示明确移除。 */
internal data class LocalTagPatch(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val lyrics: String? = null,
    val cover: ByteArray? = null,
) {
    val fields: List<String> get() = listOfNotNull(
        title?.let { "歌曲名" }, artist?.let { "歌手" }, album?.let { "专辑" },
        year?.let { "年份" }, lyrics?.let { "歌词" }, cover?.let { "封面" },
    )

    fun validate() {
        require(fields.isNotEmpty()) { "尚未修改歌曲信息" }
        require(title == null || title.isNotBlank()) { "歌曲名不能为空" }
        for (value in listOfNotNull(title, artist, album)) {
            require(value.toByteArray().size <= 512) { "歌曲名、歌手、专辑各不能超过 512 字节" }
            require('\u0000' !in value) { "歌曲信息包含无效字符" }
        }
        require(year == null || year == 0 || year in 1000..9999) { "请填写四位年份或留空" }
        if (lyrics != null) {
            require(lyrics.toByteArray().size <= 256 * 1024) { "歌词不能超过 256 KiB" }
            require('\u0000' !in lyrics) { "歌词包含无效字符" }
        }
        if (cover != null && cover.isNotEmpty()) {
            require(cover.size <= 4 * 1024 * 1024) { "封面不能超过 4 MiB" }
            require(cover.size >= 8 && (cover[0] == 0xff.toByte() && cover[1] == 0xd8.toByte() ||
                cover[0] == 0x89.toByte() && String(cover, 1, 3, Charsets.US_ASCII) == "PNG")) {
                "封面格式无效"
            }
        }
    }
}
