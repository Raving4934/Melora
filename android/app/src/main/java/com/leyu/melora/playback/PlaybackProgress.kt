package com.leyu.melora.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.kuwoChapterNumber
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

// 正常读路径保持 O(1)，仅旧类型走偏好快照，避免高频回调复制整本听书断点。
private fun SharedPreferences.progressLong(key: String, fallback: Long = 0L): Long = try {
    getLong(key, fallback).takeIf { it >= 0L } ?: fallback
} catch (_: ClassCastException) {
    storedProgressLong(all[key]) ?: fallback
}

private fun storedProgressLong(value: Any?): Long? = when (value) {
    is Long -> value
    is Int -> value.toLong()
    is String -> value.toLongOrNull()
    else -> null
}?.takeIf { it >= 0L }

private fun SharedPreferences.progressCompleted(key: String): Boolean = try {
    getBoolean(key, false)
} catch (_: ClassCastException) {
    false
}

private fun SharedPreferences.progressString(key: String): String? = try {
    getString(key, null)
} catch (_: ClassCastException) {
    null
}

// 升级前同号的歌曲可能占用目录 UID。保留旧分槽和归属标记，避免读到歌曲断点。
private const val LEGACY_MUSIC_PROGRESS = 1L
private const val CHAPTER_PROGRESS = 2L

private fun SharedPreferences.chapterProgressKey(uid: String): String =
    if (progressLong("kind:$uid") == LEGACY_MUSIC_PROGRESS) "chapter:$uid" else uid

private const val OWNER = "chapterOwner:"
private const val PRIVATE_SLOT = "chapter:private:"
private const val ARCHIVED_OWNER = "chapter:owner:"

/** 旧版位置、时长、完成标志沿用同一槽。先查归属，再分配，不能因改选章节覆盖别的书。 */
private fun SharedPreferences.chapterSlot(song: OnlineSong, pending: Map<String, String> = emptyMap()): String {
    val uid = song.uid
    val identity = song.audioUid
    fun owner(slot: String) = pending[slot] ?: progressString("$OWNER$slot")
    val original = owner(uid)
    if (original == identity) return uid
    val alternate = if (BookListeningProgress.bookIdentity(song) != null) alternateChapterUid(uid) else null
    if (alternate != null && owner(alternate) == identity) return alternate
    val privateSlot = "$PRIVATE_SLOT$identity"
    if (owner(privateSlot) == identity) return privateSlot
    fun available(slot: String): Boolean {
        if (owner(slot) != null) return false
        // 旧酷我数字编号若只剩孤立数值，无法从章节号判断属于哪本书。
        if (alternate == null) return true
        val key = chapterProgressKey(slot)
        return !contains(key) && !contains("duration:$key") && !contains("completed:$slot")
    }
    return when {
        available(uid) -> uid
        alternate != null && available(alternate) -> alternate
        else -> privateSlot
    }
}

private fun SharedPreferences.Editor.markChapter(song: OnlineSong, slot: String, key: String) {
    putString("$OWNER$slot", song.audioUid)
    if (key == slot) putLong("kind:$slot", CHAPTER_PROGRESS)
}

/**
 * 听书章节断点由服务内播放器维护，歌曲的当前位置由队列快照保存。
 * 章节仍用原有 UID 槽位保存位置和实际时长。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackProgress(
    private val player: Player,
    private val prefs: SharedPreferences,
    private val trackFor: (String) -> UiTrack? = TrackRegistry::get,
    private val isEnabled: () -> Boolean = { MeloraSettings.rememberProgress.value },
) : Player.Listener {
    private var pendingUid: String? = null
    private var postponedRestore = false
    private var explicitStartUid: String? = null
    private var durationUid: String? = null
    private var durationMs = 0L
    private var selectedBookUid: String? = null
    private var lastBookCheckpoint: BookCheckpoint? = null
    private var pausedAtEnd = false
    private var backupRevision = BookListeningProgress.backupRevision
    private var syncRevision = BookListeningProgress.syncRevision
    private var restoredActiveUid: String? = null
    private data class BookCheckpoint(val uid: String, val position: Long, val duration: Long, val finished: Boolean)

    init { player.addListener(this) }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        // 定时器停在非末章时播放器仍为 READY。后续暂停、退出、离场都应保留已听完。
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) pausedAtEnd = true
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val changedWindow = oldPosition.windowUid != newPosition.windowUid
        val automatic = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        val repeated = automatic && newPosition.positionMs < oldPosition.positionMs
        if (changedWindow || repeated) {
            // 回调保留的旧曲身份/位置才是离场值；此时player.currentPosition已经属于新曲。
            oldPosition.mediaItem?.let { item ->
                val finished = pausedAtEnd || automatic
                if (oldPosition.positionMs > 0 || finished) {
                    persist(item, oldPosition.positionMs, finished, checkpoint = true, deferIfRestoring = true)
                }
            }
            // 旧窗口离场时仍保护备份；即便新窗口播放同一 UID，也应独立记录进度。
            restoredActiveUid = null
            syncRevision = BookListeningProgress.syncRevision
            explicitStartUid = newPosition.mediaItem?.mediaId?.takeIf {
                !automatic && newPosition.positionMs > 0
            }
        } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            pausedAtEnd = false
            // 包括拖动到0秒；显式seek优先于尚未获得时长的历史恢复。
            pendingUid = null
            newPosition.mediaItem?.let { persist(it, newPosition.positionMs, deferIfRestoring = true) }
        }
        if (changedWindow && automatic && MeloraSettings.autoClearPlayed.value) removePlayedWindow(oldPosition)
    }

    private fun removePlayedWindow(previous: Player.PositionInfo) {
        // 同一首歌可在队列中出现多次，使用实际播放器的窗口身份核对离场项。
        val index = previous.mediaItemIndex
        val timeline = player.currentTimeline
        if (index in 0 until timeline.windowCount &&
            timeline.getWindow(index, Timeline.Window()).uid == previous.windowUid
        ) player.removeMediaItem(index)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        pausedAtEnd = false
        selectedBookUid = null
        lastBookCheckpoint = null
        if (mediaItem?.mediaId != restoredActiveUid || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            restoredActiveUid = null
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) syncRevision = BookListeningProgress.syncRevision
        backupRevision = BookListeningProgress.backupRevision
        mediaItem?.let(::selectBook)
        pendingUid = mediaItem?.mediaId?.takeIf {
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && it != explicitStartUid
        }
        postponedRestore = false
        explicitStartUid = null
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val item = player.currentMediaItem ?: return
        selectBook(item)
        sampleDuration(item)
        restore(item)
        if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
            events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
            events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
        ) checkpoint()
        explicitStartUid = null
    }

    private fun restore(item: MediaItem) {
        if (pendingUid != item.mediaId) return
        val chapter = chapterFor(item)
        if (chapter == null) {
            pendingUid = null
            postponedRestore = false
            return
        }
        postponedRestore = BackupStateLock.playback {
            pendingUid = null
            if (!isEnabled() || player.playbackState == Player.STATE_ENDED) return@playback
            val saved = prefs.progressLong(prefs.chapterProgressKey(prefs.chapterSlot(chapter)))
            if (hasBookBookmark(saved, knownDuration(chapter)) &&
                (player.playbackState != Player.STATE_READY || player.isCurrentMediaItemSeekable)
            ) player.seekTo(saved)
        } == null
    }

    /** 服务每5秒与暂停/结束等关键事件调用；相同记录不重复写盘，不叠加第二层节流。 */
    fun checkpoint(deferIfRestoring: Boolean = false) {
        if (!isEnabled()) return
        val item = player.currentMediaItem ?: return
        if (pendingUid == item.mediaId) {
            // 恢复旧断点可能触发 seek，等后续事件再采样真正的位置。
            if (postponedRestore) restore(item)
            return
        }
        val position = player.currentPosition.coerceAtLeast(0L)
        val finished = pausedAtEnd || player.playbackState == Player.STATE_ENDED
        // 仅装载到0秒并不代表重新收听；明确从头播放/seek由对应入口清除完成标记。
        if (position == 0L && !finished) return
        sampleDuration(item)
        persist(item, position, finished, checkpoint = true, deferIfRestoring = deferIfRestoring || finished)
    }

    private fun selectBook(item: MediaItem) {
        if (!isEnabled() || selectedBookUid == item.mediaId) return
        val song = chapterFor(item) ?: return
        BackupStateLock.playback {
            observeProgressRestore(item.mediaId, song)
            if (restoredActiveUid != item.mediaId && BookListeningProgress.select(prefs, song)) selectedBookUid = item.mediaId
        }
    }

    /** 目录时长和听书信息都只适用于与真实播放项同一 UID 的曲目。 */
    private fun chapterFor(item: MediaItem): OnlineSong? =
        OnlineSong.from(trackFor(item.mediaId)?.raw)?.takeIf { it.isBookChapter && it.audioUid == item.mediaId }

    private fun sampleDuration(item: MediaItem) {
        val measured = player.duration
        if (measured <= 0L) return
        durationUid = item.mediaId
        durationMs = measured
    }

    private fun knownDuration(chapter: OnlineSong): Long =
        prefs.chapterDuration(chapter, durationMs.takeIf { durationUid == chapter.audioUid })

    private fun persist(
        item: MediaItem,
        position: Long,
        finished: Boolean = false,
        checkpoint: Boolean = false,
        deferIfRestoring: Boolean = false,
    ) {
        val chapter = chapterFor(item) ?: return
        val uid = item.mediaId
        val written = BackupStateLock.playback {
            if (!isEnabled()) return
            observeProgressRestore(uid, chapter)
            if (checkpoint && restoredActiveUid == uid) return
            if (!checkpoint) restoredActiveUid = null
            val duration = knownDuration(chapter)
            val bookCheckpoint = BookCheckpoint(uid, position, duration, finished)
            // 暂停时仍有服务定时器；相同的本机采样不能盖过另一设备刚同步的断点。
            if (checkpoint && bookCheckpoint == lastBookCheckpoint) return
            BookListeningProgress.persist(prefs, chapter, position, duration, finished)
            lastBookCheckpoint = bookCheckpoint
        }
        if (written == null && deferIfRestoring && isEnabled() && (!checkpoint || restoredActiveUid != uid)) {
            if (!checkpoint) restoredActiveUid = null
            val savedPrefs = prefs
            val enabled = isEnabled
            val measured = durationMs.takeIf { durationUid == uid }
            val previousBackup = backupRevision
            val previousSync = syncRevision
            // 保留事件发生时的曲目和位置。恢复写入新的断点版本时，旧回调不能覆盖它。
            BackupStateLock.deferPlayback(savedPrefs, uid) {
                if (enabled() && BookListeningProgress.canApplyDeferred(chapter, previousBackup, previousSync)) {
                    BookListeningProgress.persist(savedPrefs, chapter, position, savedPrefs.chapterDuration(chapter, measured), finished)
                }
            }
        }
    }

    private fun observeProgressRestore(activeUid: String, song: OnlineSong) {
        val revision = BookListeningProgress.backupRevision
        val synced = BookListeningProgress.syncRevision
        if (revision != backupRevision || (synced != syncRevision &&
                BookListeningProgress.wasSyncedAfter(song, syncRevision))) {
            // 当前播放仍保持连续，用户显式拖动或切换曲目后再接受新的本机断点。
            restoredActiveUid = activeUid
        }
        backupRevision = revision
        syncRevision = synced
    }

    fun close() {
        checkpoint(deferIfRestoring = true)
        player.removeListener(this)
    }
}

private fun SharedPreferences.chapterDuration(chapter: OnlineSong, measured: Long?): Long =
    measured?.takeIf { it > 0L }
        ?: progressLong("duration:${chapterProgressKey(chapterSlot(chapter))}").takeIf { it > 0L }
        ?: chapter.intervalSeconds * 1_000L

internal fun hasBookBookmark(positionMs: Long, durationMs: Long): Boolean =
    positionMs > 0L && (durationMs <= 0L || positionMs < durationMs)

internal data class BookResumePoint(
    val song: OnlineSong,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
)

/** 以章节序号和本章断点计算整书进度；目录或断点信息不足时不显示百分比。 */
internal fun bookAlbumProgressPercent(point: BookResumePoint, total: Int = 0): Int? {
    val ordinal = point.song.raw.optInt("bookOrdinal", 0)
    val storedTotal = point.song.raw.optInt("bookTotal", 0)
    val bookTotal = storedTotal.takeIf { it > 0 } ?: total.takeIf { it > 0 } ?: return null
    if (ordinal !in 1..bookTotal) return null

    val chapterProgress = when {
        point.completed -> 1.0
        point.durationMs > 0L -> point.positionMs.coerceIn(0L, point.durationMs).toDouble() / point.durationMs
        else -> 0.0
    }
    return (((ordinal - 1 + chapterProgress) * 100.0) / bookTotal).toInt().coerceIn(0, 100)
}

/** 统一听书专辑 ID 归一化，调用方仍须将 source 与结果一起作为身份。 */
internal fun canonicalBookId(source: String, id: String): String? {
    val rawId = id.trim().takeIf(String::isNotBlank) ?: return null
    val canonical = if (source == "kw") {
        rawId.removePrefix("kw:").removePrefix("book_album_")
    } else {
        rawId
    }
    return canonical.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }
}

/** 按书保存最后章节元数据指针；每章位置由带归属的独立槽保存。 */
internal object BookListeningProgress {
    internal const val PREFS = "melora-progress"
    private const val BOOK_PREFIX = "book:"
    private const val COMPLETED_PREFIX = "completed:"
    private val lock = BackupStateLock.monitor
    private val mutableUpdates = MutableStateFlow(0L)
    private val mutableLocalUpdates = MutableStateFlow(0L)
    private data class ParsedPointer(val value: String, val song: OnlineSong?)
    private val pointers = object : LinkedHashMap<String, ParsedPointer>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ParsedPointer>?) = size > 128
    }
    @Volatile var backupRevision = 0L
        private set
    @Volatile var syncRevision = 0L
        private set
    private val syncedBooks = mutableMapOf<String, Long>()

    val updates: StateFlow<Long> = mutableUpdates
    val localUpdates: StateFlow<Long> = mutableLocalUpdates

    internal fun wasSyncedAfter(song: OnlineSong, revision: Long): Boolean = synchronized(lock) {
        val (source, id) = bookIdentity(song) ?: return@synchronized false
        (syncedBooks[bookKey(source, id)] ?: 0L) > revision
    }

    internal fun canApplyDeferred(song: OnlineSong, previousBackup: Long, previousSync: Long): Boolean =
        previousBackup == backupRevision && !wasSyncedAfter(song, previousSync)

    // UI 和续听入口在 IO 线程取断点，等待提交结束后读取同一个一致状态。
    private inline fun <T> readProgress(fallback: () -> T, read: () -> T): T = synchronized(lock) {
        if (!MeloraSettings.rememberProgress.value || BackupRestoreTransaction.failure.value != null) fallback() else read()
    }

    fun read(context: android.content.Context, fallback: OnlineSong): BookResumePoint =
        read(context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE), fallback)

    /** 按章节 UID 读取断点，不使用整书记录的最后章节。 */
    fun readChapter(context: Context, song: OnlineSong): BookResumePoint = readProgress({ emptyPoint(song) }) {
        point(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE), song)
    }

    /** 仅读取已有的同平台、同专辑有效断点；无记录时不构造替代章节。 */
    fun readAlbum(context: android.content.Context, source: String, albumId: String): BookResumePoint? =
        readAlbum(context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE), source, albumId)

    internal fun readAlbum(prefs: SharedPreferences, source: String, albumId: String): BookResumePoint? = readProgress({ null }) {
        if (source.isBlank()) return@readProgress null
        val id = canonicalBookId(source, albumId) ?: return@readProgress null
        albumPoint(prefs, bookKey(source, id), includeStart = false)
    }

    /** 同步可以明确写入 0 秒。仅有旧章节指针、没有位置时，仍沿用队列检查点。 */
    internal fun readQueuePoint(context: Context, book: BookAlbumRef): BookResumePoint? = BackupStateLock.playback {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        albumPoint(prefs, bookKey(book.source, book.id), includeStart = true)
    }

    private fun albumPoint(prefs: SharedPreferences, key: String, includeStart: Boolean): BookResumePoint? {
        val song = readPointer(prefs, key) ?: return null
        val saved = point(prefs, song)
        return saved.takeIf {
            it.completed || hasBookBookmark(it.positionMs, it.durationMs) ||
                (includeStart && prefs.progressLong(prefs.chapterProgressKey(prefs.chapterSlot(song)), -1L) == 0L)
        }
    }

    internal fun read(prefs: SharedPreferences, fallback: OnlineSong): BookResumePoint = readProgress({ emptyPoint(fallback) }) {
        val identity = bookIdentity(fallback)
        val saved = identity?.let { (source, id) ->
            readPointer(prefs, bookKey(source, id))
        }
        point(prefs, saved ?: fallback)
    }

    fun restart(context: android.content.Context, song: OnlineSong) =
        restart(context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE), song)

    internal fun restart(prefs: SharedPreferences, song: OnlineSong) {
        val previousBackup = backupRevision
        val previousSync = syncRevision
        val restart = {
            write(prefs, song, positionMs = 0L, durationMs = 0L, completed = false, restart = true)
        }
        if (BackupStateLock.playback(restart) == null) {
            BackupStateLock.deferPlayback(prefs, song.audioUid) {
                if (canApplyDeferred(song, previousBackup, previousSync)) restart()
            }
        }
    }

    /** 切换章节时只移动每书元数据指针；UID断点和完成标记留给恢复/有效播放事件处理。 */
    internal fun select(prefs: SharedPreferences, song: OnlineSong): Boolean = synchronized(lock) {
        if (BackupRestoreTransaction.failure.value != null) return@synchronized false
        val identity = bookIdentity(song) ?: return@synchronized true
        val key = bookKey(identity.first, identity.second)
        val pointer = pointerJson(song)
        val slot = prefs.chapterSlot(song)
        if (prefs.progressString(key) == pointer && prefs.progressString("$OWNER$slot") == song.audioUid) return@synchronized true
        prefs.edit {
            putString("$OWNER$slot", song.audioUid)
            putString(key, pointer)
            putLong("updated:$key", nextBookTimestamp(prefs, key))
        }
        mutableUpdates.value += 1L
        mutableLocalUpdates.value += 1L
        true
    }

    /** PlaybackProgress 的既有 checkpoint/seek/切轨/结束入口复用此单次 prefs 事务。 */
    internal fun persist(
        prefs: SharedPreferences,
        song: OnlineSong,
        positionMs: Long,
        durationMs: Long,
        completed: Boolean,
    ) = synchronized(lock) {
        if (BackupRestoreTransaction.failure.value != null) return@synchronized
        write(prefs, song, positionMs, durationMs, completed, restart = false)
    }

    internal fun backupSnapshot(context: Context, ids: PortableChapterIds = PortableChapterIds()): JSONObject {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val values = prefs.all
        val pointers = mutableMapOf<String, OnlineSong>()
        val owners = mutableMapOf<String, String>()
        for ((key, value) in values) {
            when {
                key.startsWith(BOOK_PREFIX) && value is String ->
                    parseBookPointer(key, value)?.let { pointers[key] = it }
                key.startsWith(OWNER) && value is String -> owners[key.removePrefix(OWNER)] = value
            }
        }
        // 旧数据的孤立断点不能在导出时被新章节抢占。歌曲只占用 kind=1 的裸位。
        val active = pointers.values.associateBy(OnlineSong::audioUid)
        val bound = owners.values.toHashSet()
        for (song in pointers.values) {
            if (song.audioUid !in bound && owners.putIfAbsent(song.uid, song.audioUid) != null) {
                require(owners[song.uid] == song.audioUid) { CHAPTER_CONFLICT }
            }
        }
        for (key in values.keys) {
            val slot = key.removePrefix("duration:").removePrefix(COMPLETED_PREFIX).removePrefix("chapter:")
            if (slot !in owners && alternateChapterUid(slot) != null &&
                (key != slot && key != "duration:$slot" || prefs.chapterProgressKey(slot) == slot)
            ) ids.reserve(slot)
        }
        for ((slot, owner) in owners) if (owner.isEmpty()) ids.reserve(slot)
        val snapshot = JSONObject()
        val moved = mutableSetOf<String>()
        for ((slot, owner) in owners) {
            if (owner.isEmpty()) continue
            val key = prefs.chapterProgressKey(slot)
            if (owner !in active && key !in values && "duration:$key" !in values && "completed:$slot" !in values) continue
            // 曾经占用三槽不代表这次仍冲突。仅选中过、没有实际进度的旧章节不会占用导出空间。
            val original = if (slot.startsWith(PRIVATE_SLOT)) active[owner]?.uid ?: originalUid(owner) else slot
            val uid = ids.assign(original, owner)
            val target = prefs.chapterProgressKey(uid)
            fun copy(from: String, to: String) {
                moved += from
                backupValue(from, values[from])?.let { snapshot.put(to, it) }
            }
            copy(key, target)
            copy("duration:$key", "duration:$target")
            copy("$COMPLETED_PREFIX$slot", "$COMPLETED_PREFIX$uid")
            if (key == slot) moved += "kind:$slot"
            if (target == uid) snapshot.put("kind:$uid", CHAPTER_PROGRESS)
            // 旧版允许额外数值项。只有已离开本书指针的章节才需要额外携带归属。
            if (owner !in active && owner.count { it == ':' } == 3) {
                val album = owner.removePrefix("book:").substringBeforeLast(':')
                snapshot.put("$ARCHIVED_OWNER$album:$uid", 1L)
            }
        }
        for ((key, song) in pointers) {
            val uid = ids.assign(song.uid, song.audioUid)
            snapshot.put(key, pointerJson(song.withChapterUid(uid)))
        }
        for ((key, value) in values) {
            if (key !in moved && key !in pointers && !key.startsWith(OWNER)) {
                backupValue(key, value)?.let { snapshot.put(key, it) }
            }
        }
        return snapshot
    }

    // 只认能与书籍键互证的旧指针。两本书抢一个旧槽则保留其数值，不替任何一本认领。
    private fun legacyChapterMetadata(values: Map<String, *>): Map<String, Any> = buildMap {
        val bound = values.entries.filter { it.key.startsWith(OWNER) }.associate { it.value to it.key.removePrefix(OWNER) }
        for ((key, value) in values) {
            if (!key.startsWith(BOOK_PREFIX) || value !is String) continue
            val song = parseBookPointer(key, value) ?: continue
            val uid = bound[song.audioUid] ?: song.uid
            val owner = "$OWNER$uid"
            if (owner !in values) put(owner, if (owner in this) "" else song.audioUid)
            if ("kind:$uid" !in values && (uid in values || "duration:$uid" in values)) {
                put("kind:$uid", CHAPTER_PROGRESS)
            }
        }
    }

    // 0.3.3 每本书只记一个当前章节。其余数字槽先按收听历史核对，只有唯一一本书时才可补全缺失的书号。
    private fun earlierChapterOwners(values: Map<String, *>, recents: Sequence<OnlineSong>): Map<String, String> {
        val slots = mutableSetOf<String>()
        val bound = mutableSetOf<String>()
        var conflict = false
        for ((key, value) in values) {
            if (key.startsWith(OWNER)) {
                if (value == "") conflict = true
                if (value is String && value.startsWith("book:kw:") && value.count { it == ':' } == 3) bound += value
                continue
            }
            val uid = when {
                key.startsWith(COMPLETED_PREFIX) && value == true -> key.removePrefix(COMPLETED_PREFIX)
                key.startsWith("kind:") -> {
                    val id = key.removePrefix("kind:")
                    val slot = when (storedProgressLong(value)) {
                        CHAPTER_PROGRESS -> id
                        LEGACY_MUSIC_PROGRESS -> "chapter:$id"
                        else -> continue
                    }
                    if (slot !in values && "duration:$slot" !in values) continue
                    id
                }
                else -> continue
            }
            if ("$OWNER$uid" !in values && alternateChapterUid(uid) != null) slots += uid
        }
        if (slots.isEmpty()) return emptyMap()
        // 孤立的历史归属或损坏的书籍指针不能作为其他章节的归属依据。
        val prefix = bookKey("kw", "")
        val singleBook = values.entries.singleOrNull { it.key.startsWith(prefix) }?.let { (key, raw) ->
            if (raw is String) parseBookPointer(key, raw)?.audioUid?.substringBeforeLast(':') else null
        }
        if (bound.any { it.substringBeforeLast(':') != singleBook }) conflict = true
        val byNumber = mutableMapOf<String, String>()
        for (song in recents) {
            if (song.source != "kw" || bookIdentity(song) == null) continue
            val owner = song.audioUid
            if (owner.substringBeforeLast(':') != singleBook) conflict = true
            val number = kuwoChapterNumber(song.songmid) ?: continue
            val previous = byNumber.putIfAbsent(number, owner)
            if (previous != null && previous != owner) byNumber[number] = ""
        }
        return buildMap {
            for (uid in slots) {
                val alias = alternateChapterUid(uid) ?: continue
                if (alias in slots || "$OWNER$alias" in values) continue
                val number = kuwoChapterNumber(uid.removePrefix("kw_")) ?: continue
                val owner = byNumber[number] ?: if (!conflict && singleBook != null) "$singleBook:$number" else continue
                if (owner.isNotEmpty() && bound.add(owner)) put("$OWNER$uid", owner)
            }
        }
    }

    internal fun migrateLegacyChapters(context: Context, recents: Sequence<OnlineSong> = emptySequence()) = BackupStateLock.write {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val values = prefs.all
        val pointers = legacyChapterMetadata(values)
        val metadata = pointers + earlierChapterOwners(values + pointers, recents)
        if (metadata.isNotEmpty()) prefs.replaceValues(metadata)
    }

    internal fun parseBackup(progress: JSONObject, recents: Sequence<OnlineSong> = emptySequence()): Map<String, Any> = buildMap {
        for (key in progress.keys()) put(key, validatedBackupValue(key, progress.get(key)))
        putAll(legacyChapterMetadata(this))
        // 当前可信指针优先，避免旧版重新导出后残留的历史标记覆盖当前进度。
        val bound = filterKeys { it.startsWith(OWNER) }.values.toHashSet()
        for (key in progress.keys()) {
            if (!key.startsWith(ARCHIVED_OWNER) || get(key) != 1L) continue
            val parts = key.removePrefix(ARCHIVED_OWNER).split(':', limit = 3)
            if (parts.size != 3) continue
            val source = decodeComponent(parts[0]) ?: continue
            val album = decodeComponent(parts[1]) ?: continue
            val uid = parts[2]
            if (!uid.startsWith("${source}_")) continue
            val song = OnlineSong.from(JSONObject().put("source", source).put("albumId", album)
                .put("songmid", uid.removePrefix("${source}_")).put("isBookChapter", true)) ?: continue
            if (bookIdentity(song) == null) continue
            remove(key)
            if ("$OWNER$uid" !in this && bound.add(song.audioUid)) put("$OWNER$uid", song.audioUid)
        }
        putAll(earlierChapterOwners(this, recents))
    }

    private fun originalUid(owner: String): String {
        val fields = owner.split(':')
        require(fields.size == 4 && fields.first() == "book") { CHAPTER_CONFLICT }
        val source = requireNotNull(decodeComponent(fields[1])) { CHAPTER_CONFLICT }
        val mid = requireNotNull(decodeComponent(fields[3])) { CHAPTER_CONFLICT }
        return "${source}_$mid"
    }

    private fun decodeComponent(text: String): String? =
        runCatching { java.net.URLDecoder.decode(text, Charsets.UTF_8.name()) }.getOrNull()

    internal fun validateBackup(progress: JSONObject) {
        for (key in progress.keys()) validatedBackupValue(key, progress.get(key))
    }

    private fun validatedBackupValue(key: String, value: Any): Any =
        requireNotNull(backupValue(key, value, allowLegacyNumbers = false)) {
            when {
                key.isBlank() -> "播放断点缺少曲目"
                key.startsWith(BOOK_PREFIX) -> "听书断点章节无效"
                key.startsWith(COMPLETED_PREFIX) -> "听书完成标记无效"
                else -> "播放断点数值无效"
            }
        }

    private fun backupValue(key: String, value: Any?, allowLegacyNumbers: Boolean = true): Any? = when {
        key.isBlank() -> null
        key.startsWith(BOOK_PREFIX) -> (value as? String)?.takeIf { parseBookPointer(key, it) != null }
        key.startsWith(COMPLETED_PREFIX) -> value as? Boolean
        allowLegacyNumbers || value !is String -> storedProgressLong(value)
        else -> null
    }

    internal fun restoreBackup(context: Context, values: Map<String, Any>) {
        BackupStateLock.write {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).replaceValues(values, clear = true)
        }
    }

    internal fun onRestore() = synchronized(lock) { mutableUpdates.value += 1L }

    internal fun onBackupCommitted() = synchronized(lock) {
        backupRevision++
        onRestore()
        mutableLocalUpdates.value += 1L
    }

    private fun write(
        prefs: SharedPreferences,
        song: OnlineSong,
        positionMs: Long,
        durationMs: Long,
        completed: Boolean,
        restart: Boolean,
    ) {
        val position = if (completed || restart) 0L else positionMs.coerceAtLeast(0L)
        val slot = prefs.chapterSlot(song)
        val key = prefs.chapterProgressKey(slot)
        val durationKey = "duration:$key"
        val completedKey = "$COMPLETED_PREFIX$slot"
        val identity = bookIdentity(song)
        val bookKey = identity?.let { (source, id) -> bookKey(source, id) }
        val pointer = identity?.let { pointerJson(song) }
        val changed = prefs.progressLong(key) != position ||
            (durationMs > 0L && prefs.progressLong(durationKey) != durationMs) ||
            prefs.progressCompleted(completedKey) != completed ||
            (bookKey != null && prefs.progressString(bookKey) != pointer)
        if (!changed) return
        prefs.edit {
            markChapter(song, slot, key)
            if (position > 0L) putLong(key, position) else remove(key)
            if (durationMs > 0L) putLong(durationKey, durationMs)
            if (completed) putBoolean(completedKey, true) else remove(completedKey)
            if (bookKey != null && pointer != null) {
                putString(bookKey, pointer)
                putLong("updated:$bookKey", nextBookTimestamp(prefs, bookKey))
            }
        }
        mutableUpdates.value += 1L
        mutableLocalUpdates.value += 1L
    }

    private fun point(prefs: SharedPreferences, song: OnlineSong): BookResumePoint {
        if (!song.isBookChapter) return emptyPoint(song)
        val slot = prefs.chapterSlot(song)
        val completed = prefs.progressCompleted("$COMPLETED_PREFIX$slot")
        val key = prefs.chapterProgressKey(slot)
        val duration = prefs.progressLong("duration:$key")
            .takeIf { it > 0L } ?: song.intervalSeconds * 1_000L
        return BookResumePoint(
            song = song,
            positionMs = if (completed) 0L else prefs.progressLong(key),
            durationMs = duration,
            completed = completed,
        )
    }

    private fun emptyPoint(song: OnlineSong) = BookResumePoint(
        song = song,
        positionMs = 0L,
        durationMs = song.intervalSeconds * 1_000L,
        completed = false,
    )

    internal fun syncSnapshot(context: Context): JSONArray = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        JSONArray().apply {
            for ((key, value) in prefs.all.toSortedMap()) {
                if (!key.startsWith(BOOK_PREFIX) || value !is String) continue
                val song = parseBookPointer(key, value) ?: continue
                if (song.source == "local") continue
                val progress = point(prefs, song)
                put(JSONObject().put("song", song.raw).put("positionMs", progress.positionMs)
                    .put("durationMs", progress.durationMs).put("completed", progress.completed)
                    .put("updatedAt", prefs.progressLong("updated:$key")))
            }
        }
    }

    /** 合并后的每书指针与章节断点一次落盘，沿用播放器已有的读取入口。 */
    internal fun applySync(context: Context, previous: JSONArray, merged: JSONArray) = BackupStateLock.write {
        fun byBook(points: JSONArray) = (0 until points.length()).associate { index ->
            val record = points.getJSONObject(index)
            val song = requireNotNull(OnlineSong.from(record.getJSONObject("song")))
            val (source, id) = requireNotNull(bookIdentity(song))
            bookKey(source, id) to record
        }
        val old = byBook(previous)
        val new = byBook(merged)
        val changes = (old.keys + new.keys).filter { key -> !RecordSyncMerge.contentEquals(new[key], old[key]) }
        if (changes.isEmpty()) return@write
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val changedProgress = mutableListOf<String>()
        // Editor 在 commit 前不可见。同一轮的两本书也必须各自占位。
        val reserved = mutableMapOf<String, String>()
        prefs.commitOrRestore("无法保存听书进度") {
            for (key in changes) {
                val record = new[key]
                val previousRecord = old[key]
                if (record == null || previousRecord == null || !RecordSyncMerge.sameBookPoint(record, previousRecord)) {
                    changedProgress += key
                }
                if (record == null) {
                    remove(key).remove("updated:$key")
                    continue
                }
                val song = requireNotNull(OnlineSong.from(record.getJSONObject("song")))
                putString(key, pointerJson(song)).putLong("updated:$key", record.getLong("updatedAt"))
                val slot = prefs.chapterSlot(song, reserved)
                reserved[slot] = song.audioUid
                val progressKey = prefs.chapterProgressKey(slot)
                markChapter(song, slot, progressKey)
                putLong(progressKey, record.getLong("positionMs"))
                    .putBoolean("$COMPLETED_PREFIX$slot", record.getBoolean("completed"))
                val duration = record.getLong("durationMs")
                if (duration > 0L) putLong("duration:$progressKey", duration)
            }
        }
        if (changedProgress.isNotEmpty()) {
            val revision = syncRevision + 1L
            changedProgress.forEach { syncedBooks[it] = revision }
            syncRevision = revision
        }
        mutableUpdates.value += 1L
    }

    private fun pointerJson(song: OnlineSong): String = JSONObject()
        .put("uid", song.uid)
        .put("raw", song.raw)
        .toString()

    private fun readPointer(prefs: SharedPreferences, key: String): OnlineSong? {
        val value = prefs.progressString(key) ?: return null
        val cached = pointers[key]
        if (cached?.value == value) return cached.song
        return parseBookPointer(key, value).also { pointers[key] = ParsedPointer(value, it) }
    }

    private fun parseBookPointer(key: String, value: String): OnlineSong? = runCatching {
        val record = backupObject(value)
        OnlineSong.from(record.optJSONObject("raw"))?.takeIf { song ->
            song.uid == record.optString("uid") && bookIdentity(song)?.let { (source, id) -> bookKey(source, id) } == key
        }
    }.getOrNull()

    internal fun bookIdentity(song: OnlineSong): Pair<String, String>? {
        if (!song.isBookChapter) return null
        val id = canonicalBookId(song.source, song.albumId) ?: return null
        return song.source to id
    }

    private fun bookKey(source: String, bookId: String): String =
        "$BOOK_PREFIX${source.length}:$source:$bookId"

    private fun nextBookTimestamp(prefs: SharedPreferences, key: String): Long =
        maxOf(System.currentTimeMillis(), prefs.progressLong("updated:$key").coerceAtMost(MAX_LIBRARY_TIMESTAMP - 1) + 1)
            .coerceAtMost(MAX_LIBRARY_TIMESTAMP)
}
