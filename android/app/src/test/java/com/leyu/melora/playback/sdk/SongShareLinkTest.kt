package com.leyu.melora.playback.sdk

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongShareLinkTest {
    @Test
    fun buildsPublicPagesForAllFiveCatalogSources() {
        val kugou = song("kg", 24680).apply {
            put("hash", "0123456789ABCDEF0123456789ABCDEF")
            put("albumId", 13579)
        }
        val migu = song("mg", 3790007).put("copyrightId", "600547Y0514")
        val pages = listOf(
            song("wy", 1906977652) to "https://music.163.com/song?id=1906977652",
            song("tx", "004F7pSs3dVPoO") to "https://y.qq.com/n/ryqq/songDetail/004F7pSs3dVPoO",
            song("kw", "204664770") to "https://www.kuwo.cn/play_detail/204664770",
            kugou to "https://www.kugou.com/song/#hash=0123456789ABCDEF0123456789ABCDEF&album_id=13579",
            migu to "https://h5.nf.migu.cn/app/v4/p/share/song/index.html?id=3790007",
        )

        pages.forEach { (metadata, expected) ->
            // 播放地址和备用音源不参与分享。
            metadata.put("url", "https://example.com/private").put("otherSource", song("wy", 42))
            assertEquals(expected, OnlineSong(metadata).platformSongUrl())
        }
    }

    @Test
    fun skipsLocalSongsAudiobookChaptersAndUnknownSources() {
        val cases = listOf(
            song("local", 123),
            song("kw", 456).put("isBookChapter", true),
            song("custom", "004F7pSs3dVPoO"),
            song("all", 789),
        )
        cases.forEach { assertNull(OnlineSong(it).platformSongUrl()) }
    }

    @Test
    fun rejectsMissingIdsAndValuesThatCanAlterTheUrl() {
        val cases = listOf(
            song("wy", JSONObject.NULL),
            song("wy", "0"),
            song("wy", "123&key=private"),
            song("tx", "abc"),
            song("tx", "abcdefghijkl/a"),
            song("kw", "../artist/123"),
            song("mg", "").put("copyrightId", "600547Y0514"),
            song("mg", "https://example.com/song"),
        )
        cases.forEach { assertNull(OnlineSong(it).platformSongUrl()) }
    }

    @Test
    fun kugouRequiresBothHashAndAlbumIdFromTheOriginalTrack() {
        val hash = "0123456789abcdef0123456789abcdef"
        val cases = listOf(
            song("kg", 123).put("albumId", 456),
            song("kg", 123).put("hash", hash),
            song("kg", 123).put("hash", hash).put("albumId", 0),
            song("kg", 123).put("hash", hash).put("albumId", "456&key=private"),
            song("kg", 123).put("hash", "$hash&foo=bar").put("albumId", 456),
        )
        cases.forEach { assertNull(OnlineSong(it).platformSongUrl()) }
    }

    private fun song(source: String, songmid: Any) = JSONObject().put("source", source).put("songmid", songmid)
}
