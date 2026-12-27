package com.leyu.melora.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistImportStorageTest {
    @Test
    fun createsLargeOrderedBatchAndKeepsSameNameImportsIndependentAfterReload() = withLibraryDatabase { libraryFile ->
        val firstPlatformSong = song("qq", "shared", "首次保留")
        val otherPlatformSong = song("kw", "shared", "跨平台歌曲")
        val batch = listOf(firstPlatformSong, otherPlatformSong) +
            (0 until 249).map { song("qq", "batch-$it") } +
            listOf(song("qq", "shared", "重复项"), song("kw", "shared", "重复项"))
        assertTrue(batch.size > 200)

        val first = UserLibrary.createPlaylist("跨平台同名", batch)
        val secondPlatformSongCopy = song("kw", "shared", "另一次导入")
        val second = UserLibrary.createPlaylist("跨平台同名", listOf(secondPlatformSongCopy))
        val third = UserLibrary.createPlaylist("连续创建")

        assertNotEquals(first.id, second.id)
        assertNotEquals(second.id, third.id)
        assertEquals("跨平台同名", first.name)
        assertEquals("跨平台同名", second.name)
        val expectedUids = (listOf(firstPlatformSong, otherPlatformSong) +
            (0 until 249).map { song("qq", "batch-$it") }).map { it.uid }
        assertEquals(expectedUids, first.songs.map { it.uid })
        assertEquals("首次保留", first.songs.first().name)
        assertEquals("跨平台歌曲", first.songs[1].name)
        assertEquals(listOf(secondPlatformSongCopy.uid), second.songs.map { it.uid })

        val storedPlaylists = readLibraryFixture(libraryFile).getJSONArray("playlists")
        assertEquals(3, storedPlaylists.length())
        assertEquals(expectedUids.size, storedPlaylists.getJSONObject(0).getJSONArray("songs").length())

        UserLibrary.reloadAfterRestore()
        assertEquals(listOf(first.id, second.id, third.id), UserLibrary.playlists.value.map { it.id })
        assertEquals(expectedUids, UserLibrary.playlists.value.first().songs.map { it.uid })
        assertEquals(listOf(secondPlatformSongCopy.uid), UserLibrary.playlists.value[1].songs.map { it.uid })
    }

    @Test
    fun failedCreateDoesNotPublishOrChangePrimaryOrBackupStorage() = withLibraryDatabase { libraryFile ->
        val existing = UserLibrary.createPlaylist("已有歌单", listOf(song("qq", "existing")))
        val beforeSnapshot = UserLibrary.exportSnapshot()
        val beforePlaylists = UserLibrary.playlists.value.map { playlist ->
            playlist.id to playlist.songs.map { it.uid }
        }
        val beforePrimary = readLibraryFixture(libraryFile).toString()
        val backupFile = libraryBackup(libraryFile)
        val beforeBackup = readLibraryFixture(backupFile).toString()

        withFailedLibraryWrite(libraryFile) {
            assertLibraryWriteFailed {
                UserLibrary.createPlaylist("写入失败", listOf(song("kw", "not-persisted")))
            }
        }

        assertEquals(beforeSnapshot, UserLibrary.exportSnapshot())
        assertEquals(beforePlaylists, UserLibrary.playlists.value.map { playlist ->
            playlist.id to playlist.songs.map { it.uid }
        })
        assertEquals(beforePrimary, readLibraryFixture(libraryFile).toString())
        assertEquals(beforeBackup, readLibraryFixture(backupFile).toString())

        UserLibrary.reloadAfterRestore()
        assertEquals(listOf(existing.id), UserLibrary.playlists.value.map { it.id })
        assertEquals(listOf("qq_existing"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    private fun song(source: String, id: String, name: String = id) = OnlineSong(
        JSONObject()
            .put("source", source)
            .put("songmid", id)
            .put("name", name)
            .put("singer", "合成测试歌手"),
    )
}
