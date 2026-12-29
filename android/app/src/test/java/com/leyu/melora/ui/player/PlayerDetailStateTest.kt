package com.leyu.melora.ui.player

import androidx.compose.runtime.saveable.SaverScope
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerDetailStateTest {
    private val saver = playerDetailSaver("kw_first", collapsed = false)
    private val scope = SaverScope { it is String }

    private fun save(target: FullPlayerDetailTarget): String = with(saver) { checkNotNull(scope.save(target)) }

    @Test fun restoresAlbumAndArtistIdentityAndDisplayMetadata() {
        val album = SongsCollection(
            "专辑", "收录歌曲", "专辑", "wy", albumName = "专辑",
            artistName = "歌手", artwork = "https://example.test/cover.png",
            description = "简介", playCountLabel = "22", albumId = "123",
        )
        val artist = SongsCollection("主播", "听书作品", "主播", "kw", artistName = "主播", preferBook = true)
        for (collection in listOf(album, artist)) {
            val target = FullPlayerDetailTarget.Collection(collection)
            assertEquals(target, saver.restore(save(target)))
        }

        val book = SongsCollection(
            "作品", "听书", "作品", "kw", albumName = "作品", bookAlbumId = "book_album_fixture", preferBook = true,
        )
        val target = playerAlbumDestination(book, emptyList()) as FullPlayerDetailTarget.Playlist
        val restored = saver.restore(save(target)) as FullPlayerDetailTarget.Playlist
        assertEquals(target.value.raw.toString(), restored.value.raw.toString())
    }

    @Test fun savesOnlySimilarSongQueryMetadata() {
        val target = FullPlayerDetailTarget.Similar(OnlineSong(
            JSONObject().put("source", "local").put("songmid", "seed").put("name", "原曲")
                .put("singer", "测试歌手").put("albumName", "原唱片").put("year", 2020).put("interval", "03:12")
                .put("lyrics", "临时歌词").put("localUri", "content://fixture/audio/1"),
        ))
        val state = save(target)
        val restored = saver.restore(state) as FullPlayerDetailTarget.Similar
        assertEquals("local_seed", restored.value.audioUid)
        assertEquals("测试歌手", restored.value.singer)
        assertEquals("原唱片", restored.value.albumName)
        assertEquals(2020, restored.value.year)
        assertEquals("03:12", restored.value.interval)
        assertEquals(false, restored.value.raw.has("lyrics"))
        assertEquals(false, restored.value.raw.has("localUri"))
        assertNull(saver.restore(state.replace("测试歌手", "未知歌手")))
    }

    @Test fun doesNotRestoreAfterSwitchingTrackOrCollapsing() {
        val target = FullPlayerDetailTarget.Collection(SongsCollection("歌手", "全部歌曲", "歌手", "wy"))
        val saved = save(target)

        assertNull(playerDetailSaver("kw_second", collapsed = false).restore(saved))
        val closed = playerDetailSaver("kw_first", collapsed = true)
        assertNull(closed.restore(saved))
        with(closed) { assertNull(scope.save(target)) }
    }

    @Test fun rejectsCorruptStateAndMissingBookIdentity() {
        val invalidBook = FullPlayerDetailTarget.Playlist(OnlinePlaylist(
            JSONObject().put("id", "book_album_").put("source", "kw").put("name", "旧快照"),
        ))
        val invalidCollection = FullPlayerDetailTarget.Collection(SongsCollection("歌手", "", "", "wy"))

        assertNull(saver.restore("{"))
        assertNull(saver.restore(save(invalidBook)))
        assertNull(saver.restore(save(invalidCollection)))
    }
}
