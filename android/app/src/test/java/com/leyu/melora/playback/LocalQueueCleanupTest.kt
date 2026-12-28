package com.leyu.melora.playback

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalQueueCleanupTest {
    @Test fun onlyTheTwoExternalAudioMediaStoreFormsAreAliases() {
        val external = "content://media/external/audio/media/42"
        val primary = "content://media/external_primary/audio/media/42"
        val unrelated = setOf("content://media/internal/audio/media/42", "content://media/external/video/media/42",
            "content://media/external/audio/media/42/extra", "content://other/external/audio/media/42")
        assertEquals(setOf(external, primary), setOf(external).withMediaStoreAliases())
        assertEquals(setOf(external, primary), setOf(primary).withMediaStoreAliases())
        assertEquals(unrelated, unrelated.withMediaStoreAliases())
    }

    @Test fun deletionUsesLocalIdentityNotTitleOrOnlineSongId() {
        val deleted = DeletedLocalFiles(setOf("a"), setOf("file:///fixture/128.mp3"))
        assertTrue(deleted.matches(local("a")))
        assertTrue(deleted.matches(local("alias", "file:///fixture/128.mp3")))
        assertFalse(deleted.matches(local("hr", "file:///fixture/hr.flac")))
        assertFalse(deleted.matches(UiTrack("kw_a", "same title", "artist", "album", "kw",
            raw = JSONObject().put("localUri", "file:///fixture/128.mp3"))))
        assertTrue(deleted.matches(UiTrack("file:///fixture/128.mp3", "direct", "", "")))
    }

    @Test fun removeAllAliasesAndRepeatedOccurrencesButKeepOnlineCounterpart() {
        val online = UiTrack("kw_a", "same title", "artist", "album", "kw")
        val queue = Queue(listOf(local("a"), online, local("a"), local("other")))
        queue.player.removeDeletedLocalItems(DeletedLocalFiles(setOf("a"), emptySet()), queue.tracks::get)
        assertEquals(listOf("kw_a", "local_other"), queue.items.map { it.mediaId })
        assertEquals(listOf(2 to 3, 0 to 1), queue.removed)
    }

    @Test fun batchRemovalGroupsContiguousRangesInReverseOrderWithoutSeeking() {
        val queue = Queue((0..6).map { local("$it") })
        queue.player.removeDeletedLocalItems(DeletedLocalFiles(setOf("0", "1", "3", "4", "5"), emptySet()), queue.tracks::get)
        assertEquals(listOf(3 to 6, 0 to 2), queue.removed)
        assertEquals(listOf("local_2", "local_6"), queue.items.map { it.mediaId })
        assertEquals(0, queue.pauses)
    }

    @Test fun emptyQueueIsPausedAndRepeatedRemovalIsSafe() {
        val queue = Queue(listOf(local("a")))
        val deleted = DeletedLocalFiles(setOf("a"), emptySet())
        queue.player.removeDeletedLocalItems(deleted, queue.tracks::get)
        queue.player.removeDeletedLocalItems(deleted, queue.tracks::get)
        assertTrue(queue.items.isEmpty())
        assertEquals(listOf(0 to 1), queue.removed)
        assertEquals(2, queue.pauses)
    }

    @Test fun savedQueueKeepsCurrentTrackWhenDeletingEarlierItems() {
        val prefs = saved(listOf(local("a"), local("b"), local("c")), index = 2)
        assertTrue(pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("a"), emptySet())))
        assertEquals(listOf("local_b", "local_c"), prefs.uids())
        assertEquals(1, prefs.values["index"])
        assertEquals("kept-origin", prefs.values["queueId"])
        assertEquals(95_000L, prefs.values["positionMs"])
    }

    @Test fun savedCurrentDeletionSelectsFollowingSurvivorNotAnotherDeletedTrack() {
        val prefs = saved((0..4).map { local("$it") }, index = 1)
        pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("1", "2"), emptySet()))
        assertEquals(listOf("local_0", "local_3", "local_4"), prefs.uids())
        assertEquals(1, prefs.values["index"])
        assertNull("已删除曲目的断点不能传给下一首", prefs.values["positionMs"])
    }

    @Test fun savedNextFollowsTheSameSlotsOrIsClearedWhenEitherSlotDisappears() {
        val key = PlaybackController.KEY_QUEUE_NEXT
        val prefs = saved(listOf(local("before"), local("a"), local("b"), local("c")), 1)
        prefs.values[key] = 2
        val queue = JSONArray(prefs.values["queue"] as String)
        queue.getJSONObject(2).put("addedByHand", true)
        prefs.values["queue"] = queue.toString()
        fun remove(id: String) = pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf(id), emptySet()))
        assertTrue(remove("before"))
        assertEquals(0, prefs.values["index"])
        assertEquals(1, prefs.values[key])
        val remaining = JSONArray(prefs.values["queue"] as String)
        assertTrue(remaining.getJSONObject(1).optBoolean("addedByHand"))
        assertTrue(remove("b"))
        assertFalse(prefs.values.containsKey(key))
        prefs.values[key] = 1
        assertTrue(remove("a"))
        assertFalse(prefs.values.containsKey(key))
    }

    @Test fun savedLastDeletionFallsBackToFirstSurvivor() {
        val prefs = saved((0..2).map { local("$it") }, index = 2)
        pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("2"), emptySet()))
        assertEquals(0, prefs.values["index"])
        assertNull("回到队首时也不能沿用已删除的断点", prefs.values["positionMs"])
    }

    @Test fun savedQueueUsesUriEvenWhenLocalIdChanged() {
        val prefs = saved(listOf(local("old", "file:///fixture/a.mp3"), local("b")), 0)
        pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(emptySet(), setOf("file:///fixture/a.mp3")))
        assertEquals(listOf("local_b"), prefs.uids())
    }

    @Test fun coldDeletionClearsEntireSavedQueueWhenNothingSurvives() {
        val prefs = saved(listOf(local("a")), 0)
        pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("a"), emptySet()))
        assertTrue(prefs.values.isEmpty())
        assertFalse(pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("a"), emptySet())))
    }

    @Test fun unrelatedOrFailedDeletionDoesNotRewriteQueue() {
        val prefs = saved(listOf(local("a")), 0)
        val before = prefs.values.toMap()
        assertFalse(pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(emptySet(), emptySet())))
        assertFalse(pruneSavedLocalQueue(prefs.prefs, DeletedLocalFiles(setOf("other"), emptySet())))
        assertEquals(before, prefs.values)
    }

    @Test fun pendingQueueIsPrunedBeforeServiceConnects() {
        val tracks = listOf(local("a"), local("b"), local("c"))
        val pending = PendingPlaybackSelection(tracks, index = 1, queueId = "fixture", collectionUids = tracks.map(UiTrack::uid))
        val kept = pending.without(DeletedLocalFiles(setOf("b"), emptySet()))
        assertEquals(listOf("local_a", "local_c"), kept.tracks.map { it.uid })
        assertEquals(1, kept.index)
        assertEquals("fixture", kept.queueId)
        assertEquals(kept.tracks.map(UiTrack::uid), kept.collectionUids)
    }

    @Test fun missingIndexKeepsLegacyPositionButCannotOwnANewNextSlot() {
        val saved = saved(listOf(local("a"), local("b"), local("c")), 1)
        saved.values.remove("index")
        saved.values[PlaybackController.KEY_QUEUE_NEXT] = 2
        assertTrue(pruneSavedLocalQueue(saved.prefs, DeletedLocalFiles(setOf("b"), emptySet())))
        assertEquals(0, saved.values["index"])
        assertEquals(95_000L, saved.values["positionMs"])
        assertFalse(saved.values.containsKey(PlaybackController.KEY_QUEUE_NEXT))
    }

    @Test fun savedQueueWithInvalidSelectionDropsTheUnownedPositionWhenPruned() {
        for (invalid in listOf("bad", 0L, -1, 3, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val saved = saved(listOf(local("a"), local("b"), local("c")), 1)
            saved.values["index"] = invalid
            saved.values["checkpointId"] = "old"
            saved.values["nextIndex"] = 2

            assertTrue(pruneSavedLocalQueue(saved.prefs, DeletedLocalFiles(setOf("b"), emptySet())))
            assertEquals(listOf("local_a", "local_c"), saved.uids())
            assertEquals(if (invalid is Int && invalid > 0) 1 else 0, saved.values["index"])
            for (key in listOf("positionMs", "checkpointId", "nextIndex")) {
                assertFalse("invalid index $invalid retained $key", saved.values.containsKey(key))
            }
        }
    }

    @Test fun explicitRestartSurvivesColdSelectionUntilItsTargetIsDeleted() {
        val pending = PendingPlaybackSelection(listOf(local("a"), local("b")), index = 1, startPositionMs = 0L)
        val kept = pending.without(DeletedLocalFiles(setOf("a"), emptySet()))
        assertEquals(0, kept.index)
        assertEquals(0L, kept.startPositionMs)
        val replaced = pending.without(DeletedLocalFiles(setOf("b"), emptySet()))
        assertNull("不能把已删除章节的重播意图套在替代曲目上", replaced.startPositionMs)
    }

    @Test fun deletedPendingSingleBecomesAnExplicitEmptyIntentNotOldQueueAutoplay() {
        val pending = PendingPlaybackSelection(listOf(local("a")), insertSingle = true)
        val kept = pending.without(DeletedLocalFiles(setOf("a"), emptySet()))
        assertTrue(kept.tracks.isEmpty())
        assertTrue(kept.insertSingle)
    }

    @Test fun manualRemovalRespectsTheSelectedSlotAndDoesNotPlayOrChangeRepeatMode() {
        val queue = Queue(listOf(local("a"), local("a"), local("b")), Player.REPEAT_MODE_ONE)
        queue.player.removeQueueItems(1..1)
        assertTrue(queue.seeks.isEmpty())
        queue.player.removeQueueItems(0..0)
        assertEquals(listOf(0), queue.seeks)
        assertEquals("local_b", queue.items.single().mediaId)
        assertEquals(0, queue.pauses)
        queue.player.removeQueueItems(0..0)
        assertEquals(1, queue.pauses)
        assertEquals(listOf(0), queue.seeks)
    }

    @Test fun idleQueueOnlyPreparesASuccessorWhenThePlayingSlotIsRemoved() {
        val queue = Queue(listOf(local("a"), local("b"), local("a"), local("c")))
        queue.wantsPlay = true
        fun delete(id: String) = queue.player.removeDeletedLocalItems(DeletedLocalFiles(setOf(id), emptySet()), queue.tracks::get)
        delete("missing")
        delete("b")
        assertEquals(0, queue.prepares)
        delete("a")
        assertEquals("local_c", queue.items.single().mediaId)
        delete("a")
        delete("c")
        assertEquals(1, queue.prepares)
        assertEquals(1, queue.pauses)
    }

    @Test fun singleRepeatCurrentDeletionExplicitlyPositionsSurvivor() {
        val queue = Queue(listOf(local("a"), local("b")), Player.REPEAT_MODE_ONE)
        queue.player.removeDeletedLocalItems(DeletedLocalFiles(setOf("a"), emptySet()), queue.tracks::get)
        assertEquals(listOf(0), queue.seeks)
        assertEquals(0, queue.pauses)
        assertEquals(0, queue.prepares)
    }

    @Test fun singleRepeatOtherDeletionDoesNotRestartCurrentTrack() {
        val queue = Queue(listOf(local("a"), local("b")), Player.REPEAT_MODE_ONE)
        queue.player.removeDeletedLocalItems(DeletedLocalFiles(setOf("b"), emptySet()), queue.tracks::get)
        assertTrue(queue.seeks.isEmpty())
    }

    private fun local(id: String, uri: String = "file:///fixture/$id.mp3") = UiTrack(
        "local_$id", "same title", "artist", "album", "local", raw = JSONObject().put("source", "local").put("songmid", id).put("localUri", uri),
    )

    private fun saved(tracks: List<UiTrack>, index: Int) = Preferences(mutableMapOf(
        "queue" to JSONArray().apply { tracks.forEach { put(JSONObject().put("uid", it.uid).put("source", it.source).put("raw", it.raw)) } }.toString(),
        "index" to index, "positionMs" to 95_000L, "queueId" to "kept-origin",
    ))

    private class Queue(list: List<UiTrack>, val repeatMode: Int = Player.REPEAT_MODE_ALL) {
        val tracks = list.associateBy { it.uid }
        val items = list.map { MediaItem.Builder().setMediaId(it.uid).build() }.toMutableList()
        val removed = mutableListOf<Pair<Int, Int>>()
        var pauses = 0
        var wantsPlay = false
        var prepares = 0
        val seeks = mutableListOf<Int>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getPlayWhenReady" -> wantsPlay
                "getPlaybackState" -> Player.STATE_IDLE
                "prepare" -> { prepares++; null }
                "getRepeatMode" -> repeatMode
                "getCurrentMediaItem" -> items.firstOrNull()
                "getCurrentMediaItemIndex" -> 0
                "seekToDefaultPosition" -> { seeks += args!![0] as Int; null }
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args!![0] as Int]
                "removeMediaItems" -> { val start = args!![0] as Int; val end = args[1] as Int; removed += start to end; items.subList(start, end).clear(); null }
                "pause" -> { pauses++; null }
                else -> error("Queue cleanup must not call ${method.name}")
            }
        } as Player
    }

    private class Preferences(val values: MutableMap<String, Any>) {
        private val editor: SharedPreferences.Editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args -> when (method.name) {
            "clear" -> { values.clear(); proxy }
            "remove" -> { values.remove(args!![0]); proxy }
            "putString", "putInt" -> { values[args!![0] as String] = args[1]!!; proxy }
            "apply" -> null
            else -> error(method.name)
        } } as SharedPreferences.Editor
        val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args -> when (method.name) {
            "getAll" -> values.toMap()
            "getString" -> values[args!![0]] ?: args[1]
            "getInt" -> values[args!![0]] ?: args[1]
            "edit" -> editor
            else -> error(method.name)
        } } as SharedPreferences
        fun uids(): List<String> = JSONArray(values["queue"] as String).let { array -> (0 until array.length()).map { array.getJSONObject(it).getString("uid") } }
    }
}
