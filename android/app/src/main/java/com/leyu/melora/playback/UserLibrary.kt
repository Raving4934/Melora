package com.leyu.melora.playback

import android.content.Context
import com.leyu.melora.playback.local.LocalMediaReference
import com.leyu.melora.playback.local.CueTrack
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistImportLink
import com.leyu.melora.playback.sdk.PlaylistImportResult
import com.leyu.melora.playback.sdk.PlaylistImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal enum class RecentCategory {
    ALL, SONGS, COLLECTIONS, BOOKS, PROGRAMS;

    val clearsMusicSignals get() = this == ALL || this == SONGS

    companion object {
        fun of(song: OnlineSong) = if (song.isBookChapter) PROGRAMS else SONGS
        fun of(container: UserLibrary.RecentContainer) = if (container.kind == "book") BOOKS else COLLECTIONS
    }
}

/** 用户库（收藏 / 最近播放 / 自建歌单）：所有状态变更与数据库提交共用同一临界区。 */
object UserLibrary {
    data class UserPlaylist(
        val id: String,
        val name: String,
        val songs: List<OnlineSong>,
        val importSource: PlaylistImportLink? = null,
        /** null means no known remote baseline, not an empty remote playlist. */
        val lastSyncedUids: Set<String>? = null,
        val excludedImportedUids: Set<String> = emptySet(),
        val locallyAddedUids: Set<String> = emptySet(),
    )

    /** 专辑 ID 仅用于重开曲目目录，收藏键沿用平台、名称与歌手，兼容旧记录。 */
    data class FavoriteAlbum(
        val name: String,
        val artist: String,
        val source: String,
        val img: String?,
        val albumId: String? = null,
    ) {
        val key: String get() = "${source}_${name}_${artist}"
    }

    /** 收藏的歌手（聚合页实体）：按平台+姓名作为唯一键。 */
    data class FavoriteArtist(
        val name: String,
        val source: String,
        val img: String?,
    ) {
        val key: String get() = "${source}_$name"
    }

    /** 最近收听的容器（歌单/专辑/榜单/听书专辑/推荐页），用于「我的 → 最近播放」容器视图。 */
    data class RecentContainer(
        val kind: String,
        val id: String,
        val name: String,
        val img: String?,
        val source: String,
        val queueId: String,
        val updatedAt: Long,
        val artist: String = "",
        val albumId: String? = null,
    ) {
        /** 容器 ID 按来源命名空间隔离；长度前缀避免分隔符出现在字段值时产生碰撞。 */
        val key: String get() = "${kind.length}:$kind:${source.length}:$source:$id"
    }

    /** 播放容器时登记的信息（与 RecentContainer 相同，但不含时间戳）。 */
    data class PlayContainer(
        val kind: String,
        val id: String,
        val name: String,
        val img: String?,
        val source: String,
        val queueId: String,
        val artist: String = "",
        val albumId: String? = null,
    )

    internal const val MAX_RECENTS = 100
    internal const val MAX_RECENT_CONTAINERS = 30
    private lateinit var file: File
    private var repairPending = false
    // 与另一个槽对应的已提交列表，未改变的对象和当前版本共享。重新开库时失效。
    private var prior: Snapshot? = null
    // 只随本机库落盘。离线编辑及重启后，各同步目录仍须独立核对这次回退。
    internal const val RECOVERY_ID = "_libraryRecoveryId"
    @Volatile internal var recoveryId: String? = null
        private set
    private val lock = BackupStateLock.monitor
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mutableRevisions = MutableStateFlow(0L)
    private val mutableSyncChanges = MutableStateFlow(0L)
    private val mutableMusicSignals = MutableStateFlow<List<MusicSignal>>(emptyList())
    private var historyClearedAt = 0L
    internal val musicSignals get() = mutableMusicSignals.value
    internal val hasMusicSignals = mutableMusicSignals.map { it.isNotEmpty() }.distinctUntilChanged()
    private var musicResetAt = 0L
    // 显示窗口和入库窗口分开。设备本地播放不挤出云端最近记录。
    private var recordedRecents = emptyList<OnlineSong>()
    private var recordedContainers = emptyList<RecentContainer>()
    internal val revisions = mutableRevisions.asStateFlow()
    internal val syncChanges = mutableSyncChanges.asStateFlow()

    val favorites = MutableStateFlow<List<OnlineSong>>(emptyList())
    val recents = MutableStateFlow<List<OnlineSong>>(emptyList())
    val playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val favoriteUids = MutableStateFlow<Set<String>>(emptySet())
    val favoritePlaylists = MutableStateFlow<List<OnlinePlaylist>>(emptyList())
    val favoriteAlbums = MutableStateFlow<List<FavoriteAlbum>>(emptyList())
    val favoriteArtists = MutableStateFlow<List<FavoriteArtist>>(emptyList())
    val recentContainers = MutableStateFlow<List<RecentContainer>>(emptyList())
    val searchHistory = MutableStateFlow<List<String>>(emptyList())

    /** 点击触发的写入按提交顺序执行，关闭界面不会取消已提交的操作。 */
    internal fun <T> enqueueWrite(block: () -> T): Deferred<T> = writes.async { block() }

    /** 事务内的候选值：变换只改这个快照，写盘成功后才向观察者发布。 */
    internal class Snapshot {
        var favorites: List<OnlineSong> = UserLibrary.favorites.value
        var recents: List<OnlineSong> = recordedRecents
        var playlists: List<UserPlaylist> = UserLibrary.playlists.value
        var favoritePlaylists: List<OnlinePlaylist> = UserLibrary.favoritePlaylists.value
        var favoriteAlbums: List<FavoriteAlbum> = UserLibrary.favoriteAlbums.value
        var favoriteArtists: List<FavoriteArtist> = UserLibrary.favoriteArtists.value
        var recentContainers: List<RecentContainer> = recordedContainers
        var searchHistory: List<String> = UserLibrary.searchHistory.value
        var historyClearedAt: Long = UserLibrary.historyClearedAt
        var signals = musicSignals
        var resetAt = musicResetAt
        fun resetMusic() {
            signals = emptyList()
            resetAt = System.currentTimeMillis()
        }

        fun removedTracks(next: Snapshot): Int {
            val lists = if (playlists === next.playlists) 0
                else playlists.sumOf { it.songs.size } - next.playlists.sumOf { it.songs.size }
            return favorites.size - next.favorites.size + lists
        }

        fun playbackTimestamp(): Long = maxOf(System.currentTimeMillis(), historyClearedAt + 1)
            .coerceAtMost(MAX_LIBRARY_TIMESTAMP)
    }

    private fun publish(snapshot: Snapshot, sync: Boolean = true) {
        val ids = if (favorites.value === snapshot.favorites) favoriteUids.value
            else snapshot.favorites.mapTo(linkedSetOf()) { it.audioUid }
        historyClearedAt = snapshot.historyClearedAt
        publishMusic(snapshot)
        favorites.value = snapshot.favorites
        recordedRecents = snapshot.recents
        recents.value = snapshot.recents.take(MAX_RECENTS)
        favoriteUids.value = ids
        favoritePlaylists.value = snapshot.favoritePlaylists
        favoriteAlbums.value = snapshot.favoriteAlbums
        favoriteArtists.value = snapshot.favoriteArtists
        recordedContainers = snapshot.recentContainers
        recentContainers.value = snapshot.recentContainers.take(MAX_RECENT_CONTAINERS)
        searchHistory.value = snapshot.searchHistory
        playlists.value = snapshot.playlists
        mutableRevisions.value++
        if (sync) mutableSyncChanges.value++
    }

    private fun publishMusic(snapshot: Snapshot) {
        musicResetAt = snapshot.resetAt
        mutableMusicSignals.value = snapshot.signals
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (::file.isInitialized) return
            val target = File(context.applicationContext.filesDir, LibraryDatabase.NAME)
            load(target)
        }
        // 本地索引可能先于用户库初始化，也可能反过来；两端就绪后由本地索引协调一次刷新。
        LocalMediaStore.refreshLibrary()
    }

    fun exportSnapshot(): String = synchronized(lock) { buildRoot().toString() }

    // 迁移需要完整历史，不能使用界面裁剪过的 recents。条目发布后只会整批替换。
    internal fun chapterMigrationHistory(): Sequence<OnlineSong> = synchronized(lock) {
        check(::file.isInitialized) { "用户库尚未加载，无法迁移听书断点" }
        recordedRecents.asSequence()
    }

    internal fun localMediaReferences(): List<LocalMediaReference> = synchronized(lock) {
        sequenceOf(favorites.value, recordedRecents).plus(playlists.value.asSequence().map(UserPlaylist::songs))
            .flatten().filter { it.source == LocalSong.SOURCE }
            .mapNotNull { song ->
                song.raw.optString("localUri").takeIf(String::isNotBlank)?.let {
                    LocalMediaReference(song.songmid, it, song.raw.optString("localFolder"))
                }
            }
            .distinct().toList()
    }

    /** 已发布条目以替换副本的方式更新，抓取后的快照可在锁外编码。 */
    internal fun backupSnapshot(fields: Set<String>? = null): JSONObject {
        check(Thread.holdsLock(lock))
        check(::file.isInitialized) { "用户库尚未加载，无法备份或同步" }
        return buildRoot(fields = fields)
    }

    // 先重新核实磁盘上的健康版本，再基于它计算本次变更，避免拿旧的内存快照覆盖重试合并结果。
    internal fun ensureStorageReady() {
        check(Thread.holdsLock(lock))
        if (repairPending) load(file, requireWritable = true)
    }

    internal fun prepareRestore(directory: File) {
        ensureStorageReady()
        check(::file.isInitialized && file.parentFile == directory && file.isFile) { "用户库尚未就绪，无法恢复备份" }
    }

    private inline fun <T> write(block: () -> T): T = BackupStateLock.write {
        ensureStorageReady()
        block()
    }

    fun replaceFromBackup(json: String) = write { commit(null, decode(JSONObject(json)).apply { resetMusic() }) }

    internal fun replaceFromSync(root: JSONObject) = write {
        val next = decode(root)
        if (next.historyClearedAt > historyClearedAt) next.resetMusic() else next.signals = musicSignals
        commit(Snapshot(), next, sync = false)
    }

    /** 返回这次恢复是否写入了可参与记录同步的最近播放。 */
    internal fun restoreBackupSections(json: String, fields: Set<String>): Boolean = write {
        val incoming = JSONObject(json)
        // 只覆盖备份中确实存在的类别；缺失的类别保留本机现状，不能静默清空。
        val present = fields.filterTo(hashSetOf(), incoming::has)
        if (present.isEmpty()) return@write false
        val merged = buildRoot()
        for (field in present) {
            merged.put(field, incoming.get(field))
        }
        // 清空时间点与 recents 同属“最近播放”，备份未写时应显式归零而不是继承本机旧值。
        if ("recents" in present && !incoming.has("historyClearedAt")) merged.remove("historyClearedAt")
        commit(Snapshot(), decode(merged).apply { if ("recents" in present) resetMusic() else signals = musicSignals })
        ("recents" in present && recordedRecents.any { it.source != LocalSong.SOURCE }) ||
            ("recentContainers" in present && recordedContainers.any { it.source != LocalSong.SOURCE })
    }

    private fun commit(previous: Snapshot?, next: Snapshot, sync: Boolean = true, musicOnly: Boolean = false) {
        val saved = LibraryDatabase.save(file, prior, previous, next, recoveryId)
        // 大批删除后只在磁盘保留回退点，下一次从较小的当前库复制基线。
        prior = previous?.takeIf { saved != file && it.removedTracks(next) < 1024 }
        file = saved
        if (musicOnly) publishMusic(next) else publish(next, sync)
    }

    internal fun reloadAfterRestore() = synchronized(lock) {
        if (::file.isInitialized) load(file)
    }

    private fun load(target: File, requireWritable: Boolean = false) {
        val (current, snapshot, recovery, pending) = LibraryDatabase.load(target)
        if (requireWritable && pending != null) throw IOException("用户库暂时无法写入，请检查存储空间后重试", pending)
        repairPending = pending != null
        file = current
        prior = null
        recoveryId = recovery
        publish(snapshot)
    }

    internal fun decode(root: JSONObject): Snapshot {
        val snapshot = Snapshot()
        // 只信任本机数据库的行为聚合，备份与同步文档均不携带这一节。
        snapshot.signals = emptyList()
        snapshot.historyClearedAt = root.optLong("historyClearedAt").coerceIn(0L, MAX_LIBRARY_TIMESTAMP)
        snapshot.favorites = parseSongs(root.optJSONArray("favorites")).distinctBy(OnlineSong::audioUid)
        val recentChapters = hashSetOf<String>()
        snapshot.recents = parseSongs(root.optJSONArray("recents")).filter {
            !it.isBookChapter || recentChapters.add(it.audioUid)
        }
        snapshot.favoritePlaylists = root.optJSONArray("favoritePlaylists")?.let { array ->
            (0 until array.length()).mapNotNull { OnlinePlaylist.from(array.optJSONObject(it)) }
        }.orEmpty().distinctBy { "${it.source}_${it.id}" }
        snapshot.favoriteAlbums = root.optJSONArray("favoriteAlbums")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val node = array.optJSONObject(index) ?: return@mapNotNull null
                val name = node.optString("name")
                if (name.isBlank()) null else FavoriteAlbum(
                    name = name,
                    artist = node.optString("artist"),
                    source = node.optString("source"),
                    img = node.optString("img").takeIf { it.isNotBlank() && it != "null" },
                    albumId = node.optString("albumId").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }.orEmpty().distinctBy(FavoriteAlbum::key)
        snapshot.favoriteArtists = root.optJSONArray("favoriteArtists")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val node = array.optJSONObject(index) ?: return@mapNotNull null
                val name = node.optString("name")
                if (name.isBlank()) null else FavoriteArtist(
                    name = name,
                    source = node.optString("source"),
                    img = node.optString("img").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }.orEmpty().distinctBy { it.key }
        snapshot.recentContainers = root.optJSONArray("recentContainers")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val node = array.optJSONObject(index) ?: return@mapNotNull null
                val id = node.optString("id")
                val name = node.optString("name")
                if (id.isBlank() || name.isBlank()) null else RecentContainer(
                    kind = node.optString("kind"),
                    id = id,
                    name = name,
                    img = node.optString("img").takeIf { it.isNotBlank() && it != "null" },
                    source = node.optString("source"),
                    queueId = node.optString("queueId"),
                    updatedAt = node.optLong("updatedAt"),
                    artist = node.optString("artist"),
                    albumId = node.optString("albumId").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }.orEmpty().distinctBy { it.key }
        snapshot.searchHistory = root.optJSONArray("searchHistory")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()
        snapshot.playlists = root.optJSONArray("playlists")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val node = array.optJSONObject(index) ?: return@mapNotNull null
                playlistFromJson(node)
            }
        }.orEmpty().distinctBy(UserPlaylist::id)
        return snapshot
    }

    internal fun buildRoot(snapshot: Snapshot = Snapshot(), fields: Set<String>? = null): JSONObject {
        val root = JSONObject()
        fun include(key: String, value: () -> Any) {
            if (fields == null || key in fields) root.put(key, value())
        }
        include("favorites") { songsToJson(snapshot.favorites) }
        include("recents") { songsToJson(snapshot.recents) }
        if (snapshot.historyClearedAt > 0) include("historyClearedAt") { snapshot.historyClearedAt }
        include("searchHistory") { JSONArray(snapshot.searchHistory) }
        include("favoritePlaylists") { JSONArray(snapshot.favoritePlaylists.map { it.raw }) }
        include("favoriteAlbums") { JSONArray(snapshot.favoriteAlbums.map { it.toJson() }) }
        include("favoriteArtists") { JSONArray(snapshot.favoriteArtists.map { it.toJson() }) }
        include("recentContainers") { JSONArray(snapshot.recentContainers.map { it.toJson() }) }
        include("playlists") { JSONArray(snapshot.playlists.map(UserPlaylist::toJson)) }
        return root
    }

    private fun parseSongs(array: JSONArray?): List<OnlineSong> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { OnlineSong.from(array.optJSONObject(it)) }

    private fun songsToJson(songs: List<OnlineSong>) = JSONArray().apply { songs.forEach { put(it.raw) } }

    private inline fun <T> mutate(
        shouldPersist: (T) -> Boolean = { true },
        sync: Boolean = true,
        change: Snapshot.() -> T,
    ): T = write {
        val snapshot = Snapshot()
        val result = snapshot.change()
        if (shouldPersist(result)) commit(Snapshot(), snapshot, sync)
        result
    }

    /** 后台播放记录不抢占恢复入口，也不能把半恢复内存重新写回磁盘。 */
    private inline fun record(change: Snapshot.() -> Boolean) {
        synchronized(lock) {
            if (BackupRestoreTransaction.failure.value == null) mutate(shouldPersist = { it }, change = change)
        }
    }

    // 使用同一个写队列和双槽事务。反馈不改变公开资料库版本，也不触发 WebDAV。
    internal fun recordMusic(started: Long, update: (List<MusicSignal>) -> List<MusicSignal>) {
        enqueueWrite {
            synchronized(lock) {
                if (!::file.isInitialized || BackupRestoreTransaction.failure.value != null) return@synchronized
                write {
                    if (started <= musicResetAt) return@write
                    val next = update(musicSignals)
                    if (next !== musicSignals) commit(Snapshot(), Snapshot().apply { signals = next }, musicOnly = true)
                }
            }
        }
    }

    fun isFavorite(uid: String): Boolean = uid in favoriteUids.value

    fun toggleFavorite(song: OnlineSong) {
        write { setFavorites(listOf(song), favorite = !isFavorite(song.audioUid)) }
    }

    /** 批量设置而非逐首反转，一次持久化；重复取消不会意外重新收藏。 */
    fun setFavorites(songs: List<OnlineSong>, favorite: Boolean): Int = mutate(shouldPersist = { it > 0 }) {
        val before = favorites
        val after = updatedFavoriteSongs(before, songs, favorite)
        favorites = after
        kotlin.math.abs(after.size - before.size)
    }

    fun markPlayed(song: OnlineSong, bookListened: Boolean = false) = record {
        val identity = song.audioUid
        // 目录可能返回裸编号，仍沿用已同步的本章槽位，避免重播变成「删除旧行并新增同号行」。
        val previous = if (song.isBookChapter) recents.firstOrNull { it.audioUid == identity } else null
        val recent = OnlineSong(JSONObject(song.raw.toString()).apply {
            put("playedAt", playbackTimestamp())
            if (previous != null && previous.uid != song.uid) put("songmid", previous.songmid)
            // 来源曲目可能来自已删除的历史记录，只沿用当前库中仍存在的实听标记。
            if (song.isBookChapter && (bookListened || previous?.bookChapterListened == true)) {
                put(BOOK_LISTENED, true)
            } else {
                remove(BOOK_LISTENED)
            }
        })
        recents = (listOf(recent) + recents.filterNot { it.audioUid == identity }).retainHistory(MAX_RECENTS, OnlineSong::source)
        true
    }

    /** 给已存在的章节补记实听，保持其排序和播放时间。 */
    internal fun markBookListened(song: OnlineSong) = record {
        if (!song.isBookChapter) return@record false
        val identity = song.audioUid
        val index = recents.indexOfFirst { it.isBookChapter && it.audioUid == identity }
        if (index < 0 || recents[index].bookChapterListened) return@record false
        recents = recents.toMutableList().apply {
            this[index] = OnlineSong(JSONObject(this[index].raw.toString()).put(BOOK_LISTENED, true))
        }
        true
    }

    /** 移除“最近播放”中指定的章节记录。 */
    fun removeRecentProgram(song: OnlineSong) {
        if (!song.isBookChapter) return
        mutate(shouldPersist = { it }) {
            val nextRecents = recents.filterNot { it.isBookChapter && it.audioUid == song.audioUid }
            if (nextRecents.size == recents.size) return@mutate false
            recents = nextRecents
            true
        }
    }

    /**
     * 刷新本地曲目快照，只在扫描或物理删除确认文件缺失后删除引用。
     * 索引快照在 LocalMediaStore 锁内读取，避免调用方把旧 map 写回来。
     */
    internal fun refreshLocalSongs(
        current: Map<String, LocalSong>,
        previous: Map<String, LocalSong> = emptyMap(),
        deleted: DeletedLocalFiles? = null,
    ) {
        if (!::file.isInitialized) return
        record {
            fun refreshed(list: List<OnlineSong>) = list.mapNotNull { song ->
                if (song.source != LocalSong.SOURCE) return@mapNotNull song
                val id = song.songmid
                val address = song.raw.optString("localUri")
                val local = (current[id] ?: previous[id])?.takeIf { address.isEmpty() || address == it.uri }
                if (deleted != null && (if (address.isEmpty()) id in deleted.ids else address in deleted.uris)) {
                    return@mapNotNull null
                }
                local?.let { song.withLocalSong(it) } ?: song
            }
            val updatedFavorites = refreshed(favorites)
            val updatedRecents = refreshed(recents)
            val updatedPlaylists = playlists.map { it.copy(songs = refreshed(it.songs)) }
            if (updatedFavorites == favorites && updatedRecents == recents && updatedPlaylists == playlists) {
                return@record false
            }
            favorites = updatedFavorites
            recents = updatedRecents
            playlists = updatedPlaylists
            true
        }
    }

    private fun OnlineSong.withLocalSong(local: LocalSong): OnlineSong {
        val name = local.title
        val singer = local.artist
        val albumName = local.album
        val interval = LocalSong.formatDuration(local.durationMs / 1000)
        val image = local.coverUri?.takeIf { it.isNotBlank() }
        val imageUnchanged = img == image && (image != null || !raw.has("img"))
        if (this.name == name && singer == this.singer && albumName == this.albumName && interval == this.interval &&
            imageUnchanged && raw.optString("localUri") == local.uri && raw.optString("localFolder") == local.folder &&
            CueTrack.fromJson(raw) == local.cue
        ) {
            return this
        }
        return OnlineSong(JSONObject(raw.toString()).apply {
            put("localUri", local.uri)
            put("localFolder", local.folder)
            put("cue", local.cue?.toJson())
            put("name", name)
            put("singer", singer)
            put("albumName", albumName)
            put("interval", interval)
            if (image == null) remove("img") else put("img", image)
        })
    }

    internal fun clearRecents(category: RecentCategory = RecentCategory.ALL): Boolean = write {
        val previous = Snapshot()
        val next = Snapshot().apply {
            when (category) {
                RecentCategory.SONGS, RecentCategory.PROGRAMS ->
                    recents = recents.filterNot { RecentCategory.of(it) == category }
                RecentCategory.COLLECTIONS, RecentCategory.BOOKS ->
                    recentContainers = recentContainers.filterNot { RecentCategory.of(it) == category }
                RecentCategory.ALL -> {
                    recents = emptyList()
                    recentContainers = emptyList()
                }
            }
            if (category.clearsMusicSignals) resetMusic()
        }
        val clearedHistory = next.recents.size != previous.recents.size ||
            next.recentContainers.size != previous.recentContainers.size
        val clearedMusic = category.clearsMusicSignals && previous.signals.isNotEmpty()
        if (!clearedHistory && !clearedMusic && category != RecentCategory.ALL) return@write false
        val musicOnly = clearedMusic && !clearedHistory
        // 分类清空只同步已知条目。只清偏好时也无需推进远端历史的清空时间。
        if (category == RecentCategory.ALL && !musicOnly) {
            next.historyClearedAt = maxOf(
                previous.historyClearedAt,
                System.currentTimeMillis(),
                previous.recents.maxOfOrNull { it.raw.optLong("playedAt") } ?: 0L,
                previous.recentContainers.maxOfOrNull { it.updatedAt } ?: 0L,
            ).coerceAtMost(MAX_LIBRARY_TIMESTAMP)
        }
        commit(previous, next, musicOnly = musicOnly)
        true
    }

    /** 记录最近播放的容器（歌单/专辑/榜单/听书专辑/推荐），按容器去重后置顶。 */
    fun markContainerPlayed(container: PlayContainer) = record {
        if (container.id.isBlank() || container.name.isBlank()) return@record false
        val entry = RecentContainer(
            kind = container.kind,
            id = container.id,
            name = container.name,
            img = container.img,
            source = container.source,
            queueId = container.queueId,
            updatedAt = playbackTimestamp(),
            artist = container.artist,
            albumId = container.albumId,
        )
        recentContainers = (listOf(entry) + recentContainers.filterNot { it.key == entry.key })
            .retainHistory(MAX_RECENT_CONTAINERS, RecentContainer::source)
        true
    }

    /** 容器封面缺失/不满意时补齐（不改变排序）。 */
    fun updateContainerCover(key: String, img: String) = record {
        if (img.isBlank()) return@record false
        val index = recentContainers.indexOfFirst { it.key == key && it.img != img }
        if (index < 0) return@record false
        recentContainers = recentContainers.toMutableList().apply { this[index] = this[index].copy(img = img) }
        true
    }

    fun isFavoritePlaylist(id: String): Boolean = favoritePlaylists.value.any { "${it.source}_${it.id}" == id }

    fun isFavoriteAlbum(key: String): Boolean = favoriteAlbums.value.any { it.key == key }

    fun toggleFavoriteAlbum(album: FavoriteAlbum) = mutate {
        favoriteAlbums = if (isFavoriteAlbum(album.key)) {
            favoriteAlbums.filterNot { it.key == album.key }
        } else {
            listOf(album) + favoriteAlbums.filterNot { it.key == album.key }
        }
    }

    fun isFavoriteArtist(key: String): Boolean = favoriteArtists.value.any { it.key == key }

    fun toggleFavoriteArtist(artist: FavoriteArtist) = mutate {
        favoriteArtists = if (isFavoriteArtist(artist.key)) {
            favoriteArtists.filterNot { it.key == artist.key }
        } else {
            listOf(artist) + favoriteArtists.filterNot { it.key == artist.key }
        }
    }

    fun toggleFavoritePlaylist(playlist: OnlinePlaylist) = mutate {
        val key = "${playlist.source}_${playlist.id}"
        favoritePlaylists = if (isFavoritePlaylist(key)) {
            favoritePlaylists.filterNot { "${it.source}_${it.id}" == key }
        } else {
            listOf(playlist) + favoritePlaylists
        }
    }

    fun addSearchKeyword(word: String) {
        val trimmed = word.trim()
        if (trimmed.isNotEmpty()) mutate(shouldPersist = { it }, sync = false) {
            val next = (listOf(trimmed) + searchHistory.filterNot { it == trimmed }).take(12)
            if (next == searchHistory) return@mutate false
            searchHistory = next
            true
        }
    }

    fun clearSearchHistory() {
        mutate(shouldPersist = { it }, sync = false) {
            if (searchHistory.isEmpty()) return@mutate false
            searchHistory = emptyList()
            true
        }
    }

    fun createPlaylist(name: String, songs: List<OnlineSong> = emptyList()): UserPlaylist =
        createPlaylistSnapshot(UserPlaylist("", name, songs))

    /** Default import is atomic check-and-create; only an explicit UI copy action may opt out. */
    internal fun createImportedPlaylist(
        name: String,
        result: PlaylistImportResult,
        allowCopy: Boolean = false,
    ): UserPlaylist = write {
        val source = requireNotNull(result.importSource) { "缺少可信歌单来源，请重新读取" }
        require(PlaylistImportLink.parse(source.value) == source) { "歌单来源无效" }
        require(result.songs.isNotEmpty()) { "未获取到歌曲" }
        val matches = matchingImportedPlaylists(playlists.value, source)
        if (!allowCopy && matches.isNotEmpty()) throw PlaylistAlreadyImportedException(matches)
        val members = result.memberUids.filter(String::isNotBlank).toCollection(linkedSetOf())
            .apply { result.songs.forEach { add(it.uid) } }
        require(members.size <= PlaylistImporter.MAX_SONGS) { "来源成员超过 ${PlaylistImporter.MAX_SONGS} 首，未创建歌单。" }
        createPlaylistSnapshot(UserPlaylist("", name, result.songs, source, members))
    }

    /** Cancel before entering the commit boundary, never misreport a persisted creation as cancelled. */
    internal suspend fun saveImportedPlaylist(
        name: String,
        result: PlaylistImportResult,
        allowCopy: Boolean = false,
    ): UserPlaylist {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        return withContext(NonCancellable) {
            enqueueWrite {
                write {
                    caller.ensureActive()
                    createImportedPlaylist(name, result, allowCopy)
                }
            }.await()
        }
    }

    private fun createPlaylistSnapshot(draft: UserPlaylist): UserPlaylist = mutate {
        val playlist = draft.copy(
            id = "pl_${UUID.randomUUID()}",
            name = draft.name.ifBlank { "新建歌单" },
            songs = draft.songs.distinctBy { it.audioUid },
        )
        playlists = playlists + playlist
        playlist
    }

    /** 检查取消/并发修改后，提交阶段不可取消：不会已落盘却向调用者报告取消或失败。 */
    internal suspend fun commitPlaylistSync(preview: PlaylistSyncPreview): UserPlaylist {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        return withContext(NonCancellable) {
            enqueueWrite {
                mutate {
                    caller.ensureActive()
                    val current = playlists.firstOrNull { it.id == preview.expected.id }
                    check(current === preview.expected && current.toJson().toString() == preview.expectedSnapshot) {
                        "歌单已被修改或删除，请重新读取后确认。"
                    }
                    val updated = preview.snapshotForCommit()
                    playlists = playlists.map { if (it.id == current.id) updated else it }
                    updated
                }
            }.await()
        }
    }

    fun deletePlaylist(id: String) {
        mutate(shouldPersist = { it }) {
            val next = playlists.filterNot { it.id == id }
            if (next.size == playlists.size) return@mutate false
            playlists = next
            true
        }
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        mutate(shouldPersist = { it }) {
            val next = playlists.map { if (it.id == id && it.name != name) it.copy(name = name) else it }
            if (next == playlists) return@mutate false
            playlists = next
            true
        }
    }

    /** 返回实际新增数量；歌单已删除时返回null，无变化不写盘。 */
    fun addToPlaylist(id: String, songs: List<OnlineSong>): Int? = mutate(
        shouldPersist = { it != null && it > 0 },
    ) {
        val playlist = playlists.firstOrNull { it.id == id } ?: return@mutate null
        val knownUids = playlist.songs.mapTo(hashSetOf()) { it.audioUid }
        val selected = songs.filter { knownUids.add(it.audioUid) }
        if (selected.isEmpty()) return@mutate 0

        val updated = playlist.withAddedSongs(selected)
        playlists = playlists.map { if (it.id == id) updated else it }
        selected.size
    }

    fun removeFromPlaylist(id: String, uid: String) {
        mutate(shouldPersist = { it }) {
            val playlist = playlists.firstOrNull { it.id == id } ?: return@mutate false
            val stored = playlist.songs.firstOrNull { it.audioUid == uid } ?: return@mutate false
            val songs = playlist.songs.filterNot { it.audioUid == uid }
            val exclusions = if (stored.uid in playlist.lastSyncedUids.orEmpty()) {
                playlist.excludedImportedUids + stored.uid
            } else playlist.excludedImportedUids
            val updated = playlist.copy(songs = songs, excludedImportedUids = exclusions,
                locallyAddedUids = playlist.locallyAddedUids - stored.uid)
            playlists = playlists.map { if (it.id == id) updated else it }
            true
        }
    }
}

private const val BOOK_LISTENED = "bookListened"

internal val OnlineSong.bookChapterListened: Boolean
    get() = isBookChapter && raw.optBoolean(BOOK_LISTENED)

internal fun UserLibrary.FavoriteAlbum.toJson(): JSONObject = JSONObject()
    .put("name", name).put("artist", artist).put("source", source).put("img", img.orEmpty()).put("albumId", albumId)

internal fun UserLibrary.FavoriteArtist.toJson(): JSONObject = JSONObject()
    .put("name", name).put("source", source).put("img", img.orEmpty())

internal fun UserLibrary.RecentContainer.toJson(): JSONObject = JSONObject()
    .put("kind", kind).put("id", id).put("name", name).put("img", img.orEmpty()).put("source", source)
    .put("queueId", queueId).put("updatedAt", updatedAt).put("artist", artist).put("albumId", albumId)

internal fun <T> List<T>.retainHistory(limit: Int, source: (T) -> String): List<T> {
    var localLeft = limit
    var sharedLeft = limit
    return filter { if (source(it) == LocalSong.SOURCE) localLeft-- > 0 else sharedLeft-- > 0 }
}

/** 保留原有逐首收藏的置顶顺序；已有收藏不移动，取消收藏保持剩余顺序。 */
internal fun updatedFavoriteSongs(
    current: List<OnlineSong>,
    selected: List<OnlineSong>,
    favorite: Boolean,
): List<OnlineSong> {
    if (!favorite) {
        val removed = selected.mapTo(hashSetOf()) { it.audioUid }
        return current.filterNot { it.audioUid in removed }
    }
    val existing = current.mapTo(hashSetOf()) { it.audioUid }
    return selected.filter { existing.add(it.audioUid) }.asReversed() + current
}
