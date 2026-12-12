package com.leyu.melora.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.leyu.melora.playback.sdk.OnlineSong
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

// 旧版位置和时长按目录 UID 保存。第一次写入时记录归属，同号的另一类音频使用独立槽。
// 旧书籍指针在升级和导入时补记归属。其余旧断点仍可凭完成标记识别听书。
private const val MUSIC_PROGRESS = 1L
private const val CHAPTER_PROGRESS = 2L

private fun SharedPreferences.progressKey(song: OnlineSong): String {
    val uid = song.uid
    return when (progressLong("kind:$uid")) {
        MUSIC_PROGRESS -> if (song.isBookChapter) "chapter:$uid" else uid
        CHAPTER_PROGRESS -> if (song.isBookChapter) uid else "music:$uid"
        else -> if (!song.isBookChapter && contains("completed:$uid")) "music:$uid" else uid
    }
}

private fun SharedPreferences.Editor.markProgressKind(song: OnlineSong, key: String) {
    if (key == song.uid) putLong("kind:$key", if (song.isBookChapter) CHAPTER_PROGRESS else MUSIC_PROGRESS)
}

/**
 * 进度只由服务内的实际播放器读写。所有控制入口共享Media3事件，不使用UI轮询快照。
 * UID键沿用原有Long记录；额外保存实际时长，目录缺少时长时也能在冷启动前判断长音频。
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
    private var backupRevision = BookListeningProgress.backupRevision
    private var syncRevision = BookListeningProgress.syncRevision
    private var restoredActiveUid: String? = null
    private data class BookCheckpoint(val uid: String, val position: Long, val duration: Long, val finished: Boolean)

    init { player.addListener(this) }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val changedWindow = oldPosition.windowUid != newPosition.windowUid
        val repeated = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
            newPosition.positionMs < oldPosition.positionMs
        if (changedWindow || repeated) {
            // 回调保留的旧曲身份/位置才是离场值；此时player.currentPosition已经属于新曲。
            oldPosition.mediaItem?.let { item ->
                if (oldPosition.positionMs > 0 || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    persist(item, oldPosition.positionMs,
                        finished = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                        checkpoint = true, deferIfRestoring = true)
                }
            }
            // 旧窗口离场时仍保护备份；即便新窗口播放同一 UID，也应独立记录进度。
            restoredActiveUid = null
            syncRevision = BookListeningProgress.syncRevision
            explicitStartUid = newPosition.mediaItem?.mediaId?.takeIf {
                reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION && newPosition.positionMs > 0
            }
        } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            // 包括拖动到0秒；显式seek优先于尚未获得时长的历史恢复。
            pendingUid = null
            newPosition.mediaItem?.let { persist(it, newPosition.positionMs, deferIfRestoring = true) }
        }
        if (changedWindow && reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && MeloraSettings.autoClearPlayed.value) {
            // 同一首歌可在队列中出现多次，使用实际播放器的窗口身份核对离场项。
            val previousIndex = oldPosition.mediaItemIndex
            val timeline = player.currentTimeline
            if (previousIndex in 0 until timeline.windowCount &&
                timeline.getWindow(previousIndex, Timeline.Window()).uid == oldPosition.windowUid
            ) player.removeMediaItem(previousIndex)
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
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
        postponedRestore = BackupStateLock.playback {
            if (!isEnabled()) {
                pendingUid = null
                return@playback
            }
            val song = songFor(item)
            val saved = prefs.progressLong(song?.let(prefs::progressKey) ?: item.mediaId)
            val duration = knownDuration(item, song)
            val book = song?.isBookChapter == true
            // 未知目录时长先等实际时间线，不先覆盖断点，也不对每次READY/缓冲重复seek。
            if (saved > 5_000L && !book && duration <= 0 && player.playbackState != Player.STATE_ENDED) {
                return@playback
            }
            pendingUid = null
            if (player.playbackState != Player.STATE_ENDED &&
                shouldRestoreProgress(book, duration, saved) &&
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
        val finished = player.playbackState == Player.STATE_ENDED
        // 仅装载到0秒并不代表重新收听；明确从头播放/seek由对应入口清除完成标记。
        if (position == 0L && !finished) return
        sampleDuration(item)
        persist(item, position, finished, checkpoint = true, deferIfRestoring = deferIfRestoring || finished)
    }

    private fun selectBook(item: MediaItem) {
        if (!isEnabled()) return
        val song = songFor(item)?.takeIf { it.isBookChapter } ?: return
        if (selectedBookUid == item.mediaId) return
        BackupStateLock.playback {
            observeProgressRestore(item.mediaId, song)
            if (restoredActiveUid != item.mediaId && BookListeningProgress.select(prefs, song)) selectedBookUid = item.mediaId
        }
    }

    /** 目录时长和听书信息都只适用于与真实播放项同一 UID 的曲目。 */
    private fun songFor(item: MediaItem): OnlineSong? =
        OnlineSong.from(trackFor(item.mediaId)?.raw)?.takeIf { it.audioUid == item.mediaId }

    private fun sampleDuration(item: MediaItem) {
        val measured = player.duration
        if (measured <= 0L) return
        durationUid = item.mediaId
        durationMs = measured
    }

    private fun knownDuration(item: MediaItem, song: OnlineSong?): Long =
        prefs.playbackDuration(item.mediaId, durationMs.takeIf { durationUid == item.mediaId }, song)

    private fun persist(
        item: MediaItem,
        position: Long,
        finished: Boolean = false,
        checkpoint: Boolean = false,
        deferIfRestoring: Boolean = false,
    ) {
        val uid = item.mediaId
        if (uid.isBlank()) return
        val song = songFor(item)
        val written = BackupStateLock.playback {
            if (!isEnabled()) return
            observeProgressRestore(uid, song)
            if (checkpoint && restoredActiveUid == uid) return
            if (!checkpoint) restoredActiveUid = null
            val duration = knownDuration(item, song)
            val bookCheckpoint = if (song?.isBookChapter == true) BookCheckpoint(uid, position, duration, finished) else null
            // 暂停时仍有服务定时器；相同的本机采样不能盖过另一设备刚同步的断点。
            if (checkpoint && bookCheckpoint != null && bookCheckpoint == lastBookCheckpoint) return
            prefs.writePlaybackProgress(uid, song, position, duration, finished)
            if (bookCheckpoint != null) lastBookCheckpoint = bookCheckpoint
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
                if (enabled() && BookListeningProgress.canApplyDeferred(song, previousBackup, previousSync)) {
                    val duration = savedPrefs.playbackDuration(uid, measured, song)
                    savedPrefs.writePlaybackProgress(uid, song, position, duration, finished)
                }
            }
        }
    }

    private fun observeProgressRestore(activeUid: String, song: OnlineSong?) {
        val revision = BookListeningProgress.backupRevision
        val synced = BookListeningProgress.syncRevision
        if (revision != backupRevision || (synced != syncRevision && song != null &&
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

private fun SharedPreferences.playbackDuration(uid: String, measured: Long?, song: OnlineSong?): Long =
    measured?.takeIf { it > 0 } ?: progressLong("duration:${song?.let(::progressKey) ?: uid}").takeIf { it > 0 }
        ?: ((song?.intervalSeconds ?: 0) * 1000L)

private fun SharedPreferences.writePlaybackProgress(
    uid: String, song: OnlineSong?, position: Long, duration: Long, finished: Boolean,
) {
    if (song?.isBookChapter == true) {
        BookListeningProgress.persist(this, song, position, duration, finished)
        return
    }
    val value = if (finished) 0L else persistedProgressMs(position.coerceAtLeast(0L), duration)
    val key = song?.let(::progressKey) ?: uid
    val durationKey = "duration:$key"
    if (progressLong(key) == value && (duration <= 0 || progressLong(durationKey) == duration)) return
    edit {
        if (song != null) markProgressKind(song, key)
        if (value > 0) putLong(key, value) else remove(key)
        if (duration > 0) putLong(durationKey, duration)
    }
}

internal fun shouldRestoreProgress(
    isBookChapter: Boolean,
    durationMs: Long,
    savedMs: Long,
    nearEndMs: Long = 10_000L,
    longTrackMs: Long = 10 * 60 * 1000L,
): Boolean {
    if (isBookChapter) return savedMs > 0L && (durationMs <= 0L || savedMs < durationMs)
    if (savedMs <= 5_000L) return false
    if (durationMs > 0 && savedMs >= durationMs - nearEndMs) return false
    return durationMs >= longTrackMs
}

internal fun persistedProgressMs(positionMs: Long, durationMs: Long, nearEndMs: Long = 2_000L): Long =
    if (durationMs > 0 && positionMs >= durationMs - nearEndMs) 0L else positionMs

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
    return canonical.takeIf(String::isNotBlank)
}

/** 按书保存最后章节元数据指针；每章位置仍只存放在原有 UID Long 键中。 */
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

    internal fun canApplyDeferred(song: OnlineSong?, previousBackup: Long, previousSync: Long): Boolean =
        previousBackup == backupRevision && (song == null || !wasSyncedAfter(song, previousSync))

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
            it.completed || shouldRestoreProgress(true, it.durationMs, it.positionMs) ||
                (includeStart && prefs.progressLong(prefs.progressKey(song), -1L) == 0L)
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
        if (prefs.progressString(key) == pointer) return@synchronized true
        prefs.edit {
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

    internal fun backupSnapshot(context: Context): JSONObject = JSONObject().apply {
        for ((key, value) in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all) {
            backupValue(key, value)?.let { put(key, it) }
        }
    }

    // 旧版未听完的章节没有完成标记。只认能与书籍键互证的指针，不覆盖已分槽的歌曲。
    private fun legacyChapterKinds(values: Map<String, *>): Map<String, Long> = buildMap {
        for ((key, value) in values) {
            if (!key.startsWith(BOOK_PREFIX) || value !is String) continue
            val uid = parseBookPointer(key, value)?.uid ?: continue
            if ("kind:$uid" !in values && (uid in values || "duration:$uid" in values)) {
                put("kind:$uid", CHAPTER_PROGRESS)
            }
        }
    }

    internal fun migrateLegacyChapters(context: Context) = BackupStateLock.write {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val kinds = legacyChapterKinds(prefs.all)
        if (kinds.isNotEmpty()) prefs.replaceValues(kinds)
    }

    internal fun parseBackup(progress: JSONObject): Map<String, Any> = buildMap {
        for (key in progress.keys()) put(key, validatedBackupValue(key, progress.get(key)))
        putAll(legacyChapterKinds(this))
    }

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
        val key = prefs.progressKey(song)
        val durationKey = "duration:$key"
        val completedKey = "$COMPLETED_PREFIX${song.uid}"
        val identity = bookIdentity(song)
        val bookKey = identity?.let { (source, id) -> bookKey(source, id) }
        val pointer = identity?.let { pointerJson(song) }
        val changed = prefs.progressLong(key) != position ||
            (durationMs > 0L && prefs.progressLong(durationKey) != durationMs) ||
            prefs.progressCompleted(completedKey) != completed ||
            (bookKey != null && prefs.progressString(bookKey) != pointer)
        if (!changed) return
        prefs.edit {
            markProgressKind(song, key)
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
        val completed = prefs.progressCompleted("$COMPLETED_PREFIX${song.uid}")
        val key = prefs.progressKey(song)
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
                val progressKey = prefs.progressKey(song)
                markProgressKind(song, progressKey)
                putLong(progressKey, record.getLong("positionMs"))
                    .putBoolean("$COMPLETED_PREFIX${song.uid}", record.getBoolean("completed"))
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
