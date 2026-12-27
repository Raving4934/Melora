package com.leyu.melora.playback

import java.util.zip.GZIPOutputStream
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordReplicaTest {
    private val phone = "00000000-0000-0000-0000-000000000001"
    private val tablet = "00000000-0000-0000-0000-000000000002"
    private val car = "00000000-0000-0000-0000-000000000003"

    @Test
    fun historyCompactsBothRollingWindowsAfterHundredsOfPlays() {
        var replica = RecordReplica(phone)
        var previous = recordDocument()
        for (played in 1..450) {
            val current = historyWindow(played)
            replica = RecordHeads(listOf(replica)).edit(replica, previous, current)
            previous = current
        }

        val decoded = roundTrip(replica)
        assertEquals(UserLibrary.MAX_RECENTS + UserLibrary.MAX_RECENT_CONTAINERS, decoded.edits.size)
        assertEquals(451L - UserLibrary.MAX_RECENTS, decoded.historyFloor.getValue("recents"))
        assertEquals(451L - UserLibrary.MAX_RECENT_CONTAINERS, decoded.historyFloor.getValue("recentContainers"))
        val stale = RecordHeads(emptyList()).edit(RecordReplica(tablet), recordDocument(), historyWindow(50))
        val view = RecordHeads(listOf(decoded, stale)).view(decoded, emptyMap())
        assertTrue(RecordSyncMerge.contentEquals(previous, view.records))
    }

    @Test
    fun compactionRetainsAllEntriesAtTheBoundaryTimestamp() {
        val limit = UserLibrary.MAX_RECENTS
        val first = recent(1, 4)
        val tied = recent(2, 4)
        val newer = (3..limit).map { recent(it, it.toLong() + 2) }
        val baseline = libraryWithRecents(listOf(first, tied) + newer)
        val initial = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), baseline)
        val current = libraryWithRecents(listOf(tied) + newer + recent(limit + 1, limit.toLong() + 3))
        val rolled = roundTrip(RecordHeads(listOf(initial)).edit(initial, baseline, current))

        val removed = RecordKey("recents", RecordSyncMerge.rowKey("recents", first))
        val surviving = RecordKey("recents", RecordSyncMerge.rowKey("recents", tied))
        assertEquals(4L, rolled.historyFloor.getValue("recents"))
        assertEquals(4L, rolled.edits.getValue(removed).deletedPlaybackTime)
        assertNotNull(rolled.edits.getValue(surviving).value)

        val advanced = libraryWithRecents(newer + recent(limit + 1, limit.toLong() + 3) + recent(limit + 2, limit.toLong() + 4))
        val compacted = RecordHeads(listOf(rolled)).edit(rolled, current, advanced)
        assertFalse(removed in compacted.edits || surviving in compacted.edits)
    }

    @Test
    fun explicitRecentDeletionDoesNotResurrectAndConcurrentReplaySurvives() {
        val baseline = libraryWithRecents(listOf(recent(1, 100)))
        val first = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), baseline)
        val deleted = roundTrip(RecordHeads(listOf(first)).edit(RecordReplica(tablet), baseline, recordDocument()))
        assertEquals(100L, deleted.edits.values.single().deletedPlaybackTime)
        val beforeReplay = RecordHeads(listOf(first, deleted)).view(first, emptyMap()).records
        assertEquals(0, beforeReplay.getJSONObject("library").getJSONArray("recents").length())

        val replay = libraryWithRecents(listOf(recent(1, 120)))
        val replayed = RecordHeads(listOf(first)).edit(first, baseline, replay)
        val merged = RecordHeads(listOf(replayed, deleted)).view(replayed, emptyMap())
        assertTrue(merged.conflicts.isEmpty())
        assertTrue(RecordSyncMerge.contentEquals(replay, merged.records))

        val cleared = RecordHeads(listOf(first, deleted)).edit(deleted, recordDocument(), recordDocument(cleared = 110))
        assertTrue(cleared.edits.isEmpty())
        val kept = RecordHeads(listOf(cleared, replayed)).view(cleared, emptyMap()).records
        assertEquals(110L, kept.getJSONObject("library").getLong("historyClearedAt"))
        assertEquals(1, kept.getJSONObject("library").getJSONArray("recents").length())
    }

    @Test
    fun aliasDeduplicationLeavesWireKeysAndTombstonesIntactWhileDifferentBooksNeedAChoice() {
        fun favorite(mid: String, book: String) = RecordSyncMerge.project(
            JSONObject().put("favorites", JSONArray().put(JSONObject().put("name", "同名章节").put("source", "kw")
                .put("songmid", mid).put("albumId", book).put("isBookChapter", true))), JSONArray())
        val empty = RecordHeads(emptyList())
        val first = empty.edit(RecordReplica(phone), recordDocument(), favorite("123", "11"))
        val second = empty.edit(RecordReplica(tablet), recordDocument(), favorite("123", "22"))
        val concurrent = RecordHeads(listOf(first, second))
        val choice = concurrent.view(first, emptyMap()).conflicts.single()
        assertTrue(choice.localLabel.contains("11"))
        assertTrue(choice.remoteLabel.contains("22"))
        val settled = roundTrip(concurrent.view(first, mapOf(choice.key to false)).decided)
        assertTrue(RecordSyncMerge.contentEquals(favorite("123", "22"),
            RecordHeads(listOf(settled, second)).view(settled, emptyMap()).records))

        val alias = empty.edit(RecordReplica(tablet), recordDocument(), favorite("MUSIC_123", "11"))
        val linked = RecordHeads(listOf(first, alias))
        val previous = linked.view(first, emptyMap()).records
        val current = RecordSyncMerge.project(previous.getJSONObject("library"), JSONArray())
        assertEquals(1, current.getJSONObject("library").getJSONArray("favorites").length())
        val cleaned = roundTrip(linked.edit(first, previous, current))
        val reconciled = RecordHeads(listOf(cleaned, alias))
        assertTrue(RecordSyncMerge.contentEquals(current, reconciled.view(cleaned, emptyMap()).records))
        val removed = roundTrip(reconciled.edit(cleaned, current, recordDocument()))
        assertEquals(setOf("kw_123", "kw_MUSIC_123"), removed.edits.keys.map { it.id }.toSet())
        assertTrue(removed.edits.values.all { it.value == null })
        assertTrue(RecordSyncMerge.contentEquals(recordDocument(),
            RecordHeads(listOf(removed, alias)).view(removed, emptyMap()).records))
    }

    @Test
    fun sameDeviceRewindSurvivesLaterProgressUntilEveryCandidateHasSeenIt() {
        val baseline = bookAt(100_000, 1)
        val started = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), baseline)
        val advanced = bookAt(200_000, 2)
        val beforeRewind = RecordHeads(listOf(started)).edit(started, baseline, advanced)
        val rewind = bookAt(150_000, 3)
        val rewound = RecordHeads(listOf(beforeRewind)).edit(beforeRewind, advanced, rewind)
        val continued = bookAt(160_000, 4)
        val afterRewind = roundTrip(RecordHeads(listOf(rewound)).edit(rewound, rewind, continued))
        assertEquals(RecordStamp(phone, rewound.sequence), afterRewind.edits.values.single().rewind)

        val remote = bookAt(190_000, 5)
        val offline = RecordHeads(listOf(started)).edit(RecordReplica(tablet), baseline, remote)
        val unresolved = RecordHeads(listOf(afterRewind, offline)).view(afterRewind, emptyMap())
        assertEquals(1, unresolved.conflicts.size)

        val aware = RecordHeads(listOf(rewound)).edit(RecordReplica(tablet), rewind, remote)
        val safe = RecordHeads(listOf(afterRewind, aware)).view(afterRewind, emptyMap())
        assertTrue(safe.conflicts.isEmpty())
        assertTrue(RecordSyncMerge.contentEquals(remote, safe.records))
    }

    @Test
    fun inconsistentAncestorsDoNotMakeOneOfTwoConcurrentRenamesLookUnchanged() {
        val base = mapOf(car to 1L)
        val first = playlist("周末")
        val second = playlist("运动")
        val key = RecordKey("playlists", "same")
        val a = RecordReplica(phone, 1, edits = mapOf(key to RecordEdit(base + (phone to 1L), base, second, first)))
        val b = RecordReplica(tablet, 1, edits = mapOf(key to RecordEdit(base + (tablet to 1L), base, first, second)))

        val conflict = RecordHeads(listOf(a, b)).view(a, emptyMap()).conflicts.single()
        assertTrue(conflict.localLabel.contains("周末"))
        assertTrue(conflict.remoteLabel.contains("运动"))
    }

    @Test
    fun identicalConcurrentRenamesFromTwoDevicesPresentOneChoice() {
        val baseline = recordDocument(mapOf(RecordKey("playlists", "same") to playlist("原名")))
        val initial = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), baseline)
        val shared = RecordHeads(listOf(initial))
        fun renamed(name: String) = recordDocument(mapOf(RecordKey("playlists", "same") to playlist(name)))
        val a = shared.edit(initial, baseline, renamed("通勤"))
        val b = shared.edit(RecordReplica(tablet), baseline, renamed("轻音乐"))
        val c = shared.edit(RecordReplica(car), baseline, renamed("轻音乐"))

        val heads = RecordHeads(listOf(c, a, b))
        val conflict = heads.view(a, emptyMap()).conflicts.single()
        val agreed = heads.view(a, mapOf(conflict.key to (conflict.localLabel == "轻音乐")))
        assertTrue(agreed.conflicts.isEmpty())
        assertTrue(RecordSyncMerge.contentEquals(renamed("轻音乐"), agreed.records))
    }

    @Test
    fun byteLimitAlsoSelectsTheCompactFormatForAnUnchangedSongList() {
        val key = RecordKey("playlists", "large-posters")
        val songs = largePlaylistSongs(count = 3_000, cover = "https://example.test/covers/album.jpg?variant=" + "tag".repeat(770))
        val original = recordDocument(mapOf(key to playlist(key, "原名", songs)))
        val added = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), original)
        val originalText = added.encode()
        assertEquals(2, JSONObject(originalText).getInt("version"))
        assertTrue(originalText.toByteArray().size in (MAX_BACKUP_BYTES / 2 + 1)..MAX_BACKUP_BYTES)

        val desired = recordDocument(mapOf(key to playlist(key, "改名", songs)))
        val renamed = RecordHeads(listOf(added)).edit(RecordReplica(tablet), original, desired)
        val encoded = renamed.encode()
        assertEquals(3, JSONObject(encoded).getInt("version"))
        assertTrue(encoded.toByteArray().size <= MAX_BACKUP_BYTES)
        val edit = decode(renamed, encoded).edits.getValue(key)
        assertEquals("改名", edit.value?.getString("name"))
        assertTrue(RecordSyncMerge.contentEquals(original, recordDocument(mapOf(key to requireNotNull(edit.before)))))
        assertTrue(RecordSyncMerge.contentEquals(desired, recordDocument(mapOf(key to requireNotNull(edit.value)))))
    }

    @Test
    fun compressedRecordsPreserveTheUncompressedSizeAndStructureLimits() {
        val key = RecordKey("playlists", "limit")
        val original = recordDocument(mapOf(key to playlist(key, "备份", largePlaylistSongs(count = 10))))
        val replica = RecordHeads(emptyList()).edit(RecordReplica(phone), recordDocument(), original)
        val envelope = backupObject(replica.encode()).put("version", 4)
        fun payload(write: (GZIPOutputStream) -> Unit): String {
            val buffer = Buffer()
            GZIPOutputStream(buffer.outputStream()).use(write)
            return buffer.readByteString().base64()
        }
        val edits = envelope.getJSONArray("edits").toString()
        val valid = envelope.put("edits", payload { it.write(edits.toByteArray()) }).toString()
        assertEquals(replica.edits.keys, decode(replica, valid).edits.keys)

        val spaces = ByteArray(1024) { ' '.code.toByte() }
        val tooManyBytes = payload {
            repeat(MAX_BACKUP_BYTES / spaces.size) { _ -> it.write(spaces) }
            it.write(edits.toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            decode(replica, envelope.put("edits", tooManyBytes).toString())
        }
        val numbers = ("0,".repeat(1024)).toByteArray()
        val tooMuchStructure = payload {
            it.write('['.code)
            repeat(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS / 1024 + 1) { _ -> it.write(numbers) }
            it.write('0'.code)
            it.write(']'.code)
        }
        assertThrows(BackupJsonStructureLimit::class.java) {
            decode(replica, envelope.put("edits", tooMuchStructure).toString())
        }
    }

    @Test
    fun largePlaylistRenameKeepsFullSongsAndMergesWithAnUnpackedV2Edit() {
        val key = RecordKey("playlists", "same")
        val songs = largePlaylistSongs()
        fun document(name: String, tracks: List<JSONObject>) =
            recordDocument(mapOf(key to playlist(key, name, tracks)))
        val old = document("原名", songs)
        val initial = roundTrip(RecordHeads(emptyList()).edit(RecordReplica(car), recordDocument(), old))
        val heads = RecordHeads(listOf(initial))
        val edited = heads.edit(RecordReplica(phone), old, document("新名称", songs))
        val renamed = roundTrip(edited)
        assertTrue(RecordSyncMerge.contentEquals(edited.edits.getValue(key).before, renamed.edits.getValue(key).before))
        assertTrue(RecordSyncMerge.contentEquals(edited.edits.getValue(key).value, renamed.edits.getValue(key).value))

        val revisedSong = JSONObject(songs.last().toString()).put("img", "https://example.test/new.jpg")
        val fewerSongs = document("原名", songs.takeLast(1_000).dropLast(1) + revisedSong)
        val otherEdit = heads.edit(RecordReplica(tablet), old, fewerSongs)
        val wireBefore = backupObject(otherEdit.encode()).getJSONArray("edits").getJSONArray(0)
            .getJSONObject(4).getJSONArray("songs").getJSONObject(0)
        assertTrue(wireBefore.has("types")) // 旧形态的小编辑仍能与大歌单改名共用祖先。
        val result = RecordHeads(listOf(initial, renamed, roundTrip(otherEdit))).view(renamed, emptyMap())
        val merged = recordRows(result.records).getValue(key)
        val mergedSongs = merged.getJSONArray("songs")
        assertTrue(result.conflicts.isEmpty())
        assertEquals("新名称", merged.getString("name"))
        assertEquals(1_000, mergedSongs.length())
        assertTrue(RecordSyncMerge.contentEquals(revisedSong, mergedSongs.getJSONObject(999)))
    }

    @Test
    fun concurrentLargePlaylistRenameAndMetadataEditRetainBothChanges() {
        val key = RecordKey("playlists", "same")
        val songs = largePlaylistSongs()
        val original = recordDocument(mapOf(key to playlist(key, "原名", songs)))
        val initial = roundTrip(RecordHeads(emptyList()).edit(RecordReplica(car), recordDocument(), original))
        val heads = RecordHeads(listOf(initial))
        val revisedSong = JSONObject(songs.last().toString())
            .put("hash", "b".repeat(32)).put("img", "https://example.test/new.jpg")
        val metadata = heads.edit(RecordReplica(phone), original,
            recordDocument(mapOf(key to playlist(key, "原名", songs.dropLast(1) + revisedSong))))
        val rename = heads.edit(RecordReplica(tablet), original,
            recordDocument(mapOf(key to playlist(key, "新名称", songs))))

        for (edit in listOf(metadata, rename)) {
            val encoded = edit.encode()
            val wire = backupObject(encoded)
            assertEquals(3, wire.getInt("version"))
            val oldSongs = backupArray(wire.getJSONArray("edits").getJSONArray(0).getJSONObject(4).getString("songs"))
            assertEquals(0, oldSongs.getInt(0))
            val live = wire.getJSONArray("edits").getJSONArray(0).getJSONObject(5)
            assertTrue(encoded.length - live.toString().length < 30_000)
        }
        val recovered = RecordHeads(listOf(initial, roundTrip(metadata), roundTrip(rename))).view(rename, emptyMap())
        val merged = recordRows(recovered.records).getValue(key)
        assertTrue(recovered.conflicts.isEmpty())
        assertEquals("新名称", merged.getString("name"))
        assertTrue(RecordSyncMerge.contentEquals(revisedSong, merged.getJSONArray("songs").getJSONObject(3_999)))

        val malformed = backupObject(rename.encode())
        val before = malformed.getJSONArray("edits").getJSONArray(0).getJSONObject(4)
        before.put("songs", "[4000]")
        assertThrows(IllegalArgumentException::class.java) {
            decode(rename, malformed.toString())
        }
    }

    @Test
    fun twoLargePlaylistReductionsRetainIndependentAncestors() {
        val first = RecordKey("playlists", "first")
        val second = RecordKey("playlists", "second")
        val songs = largePlaylistSongs()
        val otherSongs = largePlaylistSongs("second-")
        val bookOne = playlist(first, "第一份", songs)
        val reducedOne = playlist(first, "第一份", songs.take(100))
        val bookTwo = playlist(second, "第二份", otherSongs)
        val reducedTwo = playlist(second, "第二份", otherSongs.take(100))
        val original = recordDocument(mapOf(first to bookOne))
        val reducedOneDocument = recordDocument(mapOf(first to reducedOne))
        val source = roundTrip(RecordHeads(emptyList()).edit(RecordReplica(car), recordDocument(), original))
        val firstEdit = roundTrip(RecordHeads(listOf(source)).edit(RecordReplica(phone), original, reducedOneDocument))
        val before = recordDocument(mapOf(first to reducedOne, second to bookTwo))
        val another = roundTrip(RecordHeads(listOf(source, firstEdit)).edit(RecordReplica(tablet), reducedOneDocument, before))
        val heads = RecordHeads(listOf(source, firstEdit, another))
        val reducedBoth = recordDocument(mapOf(first to reducedOne, second to reducedTwo))
        val bothEdits = roundTrip(heads.edit(firstEdit, before, reducedBoth))
        assertTrue(RecordSyncMerge.contentEquals(bookOne, bothEdits.edits.getValue(first).before))
        assertTrue(RecordSyncMerge.contentEquals(bookTwo, bothEdits.edits.getValue(second).before))
        val merged = RecordHeads(listOf(source, bothEdits, another)).view(bothEdits, emptyMap())
        assertTrue(merged.conflicts.isEmpty())
        assertTrue(RecordSyncMerge.contentEquals(reducedBoth, merged.records))
    }

    @Test
    fun thirdDeviceCanAddTracksWithoutSettlingAnotherDevicesPendingRename() {
        val key = RecordKey("playlists", "same")
        val baseline = recordDocument(mapOf(key to playlist("原名", "原有")))
        for (previousOnCar in listOf(false, true)) {
            val founder = if (previousOnCar) car else phone
            val initial = RecordHeads(emptyList()).edit(RecordReplica(founder), recordDocument(), baseline)
            val prior = RecordHeads(listOf(initial))
            val phoneVersion = prior.edit(if (founder == phone) initial else RecordReplica(phone), baseline,
                recordDocument(mapOf(key to playlist("通勤", "原有", "手机新曲"))))
            val tabletVersion = prior.edit(RecordReplica(tablet), baseline,
                recordDocument(mapOf(key to playlist("轻音乐", "原有", "平板新曲"))))
            val carVersion = if (previousOnCar) initial else RecordReplica(car)
            val heads = RecordHeads(listOf(phoneVersion, tabletVersion, carVersion))
            val preview = heads.view(carVersion, emptyMap()).records
            val carEdit = JSONObject(preview.toString())
            carEdit.getJSONObject("library").getJSONArray("playlists").getJSONObject(0)
                .getJSONArray("songs").put(song("车机新曲"))
            val edited = roundTrip(heads.edit(carVersion, preview, carEdit))

            val updated = RecordHeads(listOf(phoneVersion, tabletVersion, edited))
            val choice = updated.view(edited, emptyMap()).conflicts.single()
            assertEquals(setOf("通勤", "轻音乐"), setOf(choice.localLabel, choice.remoteLabel))
            val agreed = updated.view(edited, mapOf(choice.key to (choice.localLabel == "轻音乐")))
            val saved = agreed.records.getJSONObject("library").getJSONArray("playlists").getJSONObject(0)
            assertEquals("轻音乐", saved.getString("name"))
            val songs = saved.getJSONArray("songs")
            assertEquals(setOf("原有", "手机新曲", "平板新曲", "车机新曲"),
                (0 until songs.length()).map { songs.getJSONObject(it).getString("songmid") }.toSet())
        }
    }

    private fun historyWindow(last: Int): JSONObject {
        val recents = (last downTo maxOf(1, last - UserLibrary.MAX_RECENTS + 1)).map { recent(it, it.toLong()) }
        val containers = (last downTo maxOf(1, last - UserLibrary.MAX_RECENT_CONTAINERS + 1)).map {
            JSONObject().put("source", "wy").put("kind", "playlist").put("id", "list-$it").put("name", "列表 $it")
                .put("updatedAt", it.toLong())
        }
        return libraryWithRecents(recents, containers)
    }

    private fun libraryWithRecents(recents: List<JSONObject>, containers: List<JSONObject> = emptyList()): JSONObject {
        val library = JSONObject().put("recents", JSONArray(recents)).put("recentContainers", JSONArray(containers))
        return RecordSyncMerge.project(library, JSONArray())
    }

    private fun recent(id: Int, time: Long) = JSONObject().put("source", "wy").put("songmid", "track-$id")
        .put("name", "歌曲 $id").put("playedAt", time)

    private fun song(id: String) = JSONObject().put("source", "wy").put("songmid", id).put("name", id)

    private fun playlist(name: String, vararg songs: String) =
        JSONObject().put("id", "same").put("name", name).put("songs", JSONArray(songs.map(::song)))

    private fun playlist(key: RecordKey, name: String, songs: List<JSONObject>) =
        JSONObject().put("id", key.id).put("name", name).put("songs", JSONArray(songs))

    private fun bookAt(position: Long, time: Long): JSONObject {
        val chapter = JSONObject().put("source", "kw").put("songmid", "chapter").put("name", "一章")
            .put("albumId", "book_album_42").put("isBookChapter", true)
        val point = JSONObject().put("song", chapter).put("positionMs", position).put("durationMs", 600_000L)
            .put("completed", false).put("updatedAt", time)
        return RecordSyncMerge.project(JSONObject(), JSONArray(listOf(point)))
    }

    private fun roundTrip(replica: RecordReplica) = decode(replica, replica.encode())

    private fun decode(replica: RecordReplica, text: String): RecordReplica {
        val name = "melora-records-v2-${replica.device}-${replica.sequence}-${text.sha256Hex()}.json"
        return RecordReplica.decode(name, text)
    }
}

internal fun largePlaylistSongs(
    prefix: String = "",
    count: Int = 4_000,
    cover: String = "https://example.test/covers/album.jpg",
) = List(count) { index ->
    val types = JSONArray()
    val quality = JSONObject()
    val hash = "a".repeat(32)
    for (format in listOf("128k", "320k", "flac")) {
        types.put(JSONObject().put("type", format).put("size", "3.32MB").put("hash", hash))
        quality.put(format, JSONObject().put("size", "3.32MB").put("hash", hash))
    }
    JSONObject().put("source", "kg").put("songmid", "$prefix$index").put("name", "曲目 $index")
        .put("singer", "歌手").put("albumName", "专辑").put("albumId", 19).put("interval", "04:20")
        .put("img", cover).put("lrc", JSONObject.NULL)
        .put("hash", hash).put("otherSource", JSONObject.NULL).put("types", types).put("_types", quality)
        .put("typeUrl", JSONObject())
}
