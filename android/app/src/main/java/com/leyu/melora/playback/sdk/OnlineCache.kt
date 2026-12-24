package com.leyu.melora.playback.sdk

import android.content.Context
import com.leyu.melora.playback.CacheBudget
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.writeCacheFile
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 有界进程缓存；过期数据只作即时展示/播放快照，刷新结果供下次读取。 */
internal const val SNAPSHOT_DIRECTORY = "online-cache-v1"

private const val DAILY_RECOMMENDATION_SNAPSHOT_FILE = "daily-recommendation.json"
private const val DAILY_RECOMMENDATION_SNAPSHOT_MAX_BYTES = 512L * 1024L

private fun bookCatalogPagePrefix(detailCacheKey: String) = "$detailCacheKey.window."

internal fun bookCatalogPageCacheKey(detailCacheKey: String, page: Int): String =
    bookCatalogPagePrefix(detailCacheKey) + page.coerceAtLeast(1)

object OnlineCache {
    const val CATALOG_TTL_MS = 15 * 60 * 1000L
    internal const val MAX_ENTRIES = 256

    private data class Entry(val value: Any, val time: Long)
    private data class DiskFile(
        val file: File,
        val metadata: OnlineCacheSnapshotMetadata,
        val size: Long,
    )

    private val lock = Any()
    private val store = LinkedHashMap<String, Entry>(32, 0.75f, true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = SingleFlight<String, Any>(scope, lock)

    /** 只有 PageSnapshotFamily 白名单允许持久化。 */
    private val snapshotGenerations = LongArray(PageSnapshotFamily.entries.size)
    private val diskMutex = Mutex()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String, ttlMs: Long): T? = synchronized(lock) {
        store[key]?.takeIf { System.currentTimeMillis() - it.time <= ttlMs }?.value as? T
    }

    /** 仅取旧快照，不代表仍然新鲜；使用方须通过 get / refresh 检查有效期。 */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> peek(key: String): T? = synchronized(lock) { store[key]?.value as? T }

    /** 同一目录的不同分页快照可比较写入时间，同毫秒优先第一个 key。 */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> newest(
        key: String,
        otherKey: String,
        ttlMs: Long = Long.MAX_VALUE,
        accept: (T) -> Boolean,
    ): T? = synchronized(lock) {
        val now = System.currentTimeMillis()
        listOfNotNull(store[key], store[otherKey])
            .filter { now - it.time <= ttlMs && accept(it.value as T) }
            .maxByOrNull(Entry::time)?.value as? T
    }

    internal fun cachedBookChapterPages(detailCacheKey: String): MutableMap<Int, KwBookApi.BookChapters> = synchronized(lock) {
        val prefix = bookCatalogPagePrefix(detailCacheKey)
        val now = System.currentTimeMillis()
        store.asSequence()
            .filter { (key, entry) -> key.startsWith(prefix) && now - entry.time <= CATALOG_TTL_MS }
            .mapNotNull { (_, entry) -> entry.value as? KwBookApi.BookChapters }
            .associateByTo(linkedMapOf(), KwBookApi.BookChapters::page)
    }

    /** 写入进程缓存并返回本次写入时间，供对应磁盘快照沿用网络结果时间。 */
    fun put(key: String, value: Any): Long = synchronized(lock) {
        val writtenAtMs = System.currentTimeMillis()
        store[key] = Entry(value, writtenAtMs)
        trimMemoryLocked()
        writtenAtMs
    }

    /** 在页面网络请求发起前捕获代次；clear 后旧回包不得重新回填页面缓存。 */
    internal fun capturePageSnapshot(key: String): PageSnapshotToken? = synchronized(lock) {
        pageSnapshotFamily(key)?.let { family ->
            PageSnapshotToken(family, generationLocked(family))
        }
    }

    internal fun isPageSnapshotCurrent(token: PageSnapshotToken, key: String): Boolean =
        synchronized(lock) { isPageSnapshotCurrentLocked(token, key) }

    /** 同锁检查代次。空快照不参与缓存，返回 0 表示页面仍可接收当前结果。 */
    internal fun putPageIfCurrent(token: PageSnapshotToken, key: String, value: Any?): Long? =
        synchronized(lock) {
            if (!isPageSnapshotCurrentLocked(token, key)) return@synchronized null
            if (value == null) 0L else put(key, value)
        }

    /** 仅从磁盘恢复榜单目录；按 key 懒读，不扫描整个快照目录。 */
    internal suspend fun hydrateBoardList(context: Context, key: String): List<BoardItem>? =
        readDiskSnapshot(context, key) { bytes, nowMs ->
            OnlineCacheSnapshotCodec.decodeBoardList(key, bytes, nowMs)
        }

    /** 仅从磁盘恢复歌单广场第一页；恢复值保留落盘时的 page/hasMore 时间语义。 */
    internal suspend fun hydratePlaylistFirstPage(context: Context, key: String): CachedPlaylistPage? =
        readDiskSnapshot(context, key) { bytes, nowMs ->
            OnlineCacheSnapshotCodec.decodePlaylistFirstPage(key, bytes, nowMs)
        }

    internal suspend fun bookRankTabs(
        context: Context,
        load: suspend () -> List<KwBookApi.BookRankTab> = KwBookApi::ranks,
    ) = bookMetadata(context, BOOK_RANK_TABS_KEY, OnlineCacheSnapshotCodec::decodeBookRanks,
        OnlineCacheSnapshotCodec::encodeBookRanks, load)

    internal suspend fun bookLibraryTags(
        context: Context,
        categoryId: String? = null,
        load: suspend () -> List<KwBookApi.BookTag>,
    ) = bookMetadata(context, categoryId?.let { "book.library.sorts.$it" } ?: BOOK_CATEGORIES_KEY,
        OnlineCacheSnapshotCodec::decodeBookTags, OnlineCacheSnapshotCodec::encodeBookTags, load)

    private suspend fun <T> bookMetadata(
        context: Context,
        key: String,
        decode: (String, ByteArray, Long) -> OnlineCacheDecodedSnapshot<List<T>>?,
        encode: (String, List<T>, Long) -> ByteArray,
        load: suspend () -> List<T>,
    ): List<T> {
        val token = checkNotNull(capturePageSnapshot(key))
        if (peek<List<T>>(key) == null) {
            readDiskSnapshot(context, key, token) { bytes, now -> decode(key, bytes, now) }
        }
        if (!isPageSnapshotCurrent(token, key)) return emptyList()
        return refresh(key, BOOK_METADATA_TTL, cancelWhenUnobserved = true,
            acceptCached = { it.isNotEmpty() },
            onStored = { result, written ->
                writeDiskSnapshot(context, key, token, written) { encode(key, result, written) }
            },
            load = load,
        )
    }

    internal suspend fun hydrateBookPage(context: Context, key: String): BookCatalogSnapshot? {
        if (!isBookPage(key)) return null
        return readDiskSnapshot(context, key) { bytes, now ->
            OnlineCacheSnapshotCodec.decodeBookPage(key, bytes, now)
        }
    }

    private fun isBookPage(key: String) =
        (key.startsWith("book.rank.") && key != BOOK_RANK_TABS_KEY) ||
            (key.startsWith("book.library.") && key != BOOK_CATEGORIES_KEY && !key.startsWith("book.library.sorts."))

    /** 仅首屏写磁盘。翻页只延长内存列表，不能重置首页时间或在清理后恢复旧内容。 */
    internal suspend fun storeBookPage(
        context: Context,
        key: String,
        token: PageSnapshotToken?,
        previous: BookCatalogSnapshot,
        page: BookCatalogSnapshot,
    ) {
        if (!isBookPage(key)) {
            put(key, page)
            return
        }
        if (token == null) return
        if (page.page > 1) {
            synchronized(lock) {
                val current = store[key] ?: return@synchronized
                if (current.value === previous && isPageSnapshotCurrentLocked(token, key)) {
                    store[key] = Entry(page, current.time)
                }
            }
            return
        }
        val written = putPageIfCurrent(token, key, page) ?: return
        writeDiskSnapshot(context, key, token, written) {
            OnlineCacheSnapshotCodec.encodeBookPage(key, page, written)
        }
    }

    internal suspend fun hydrateBookSections(context: Context, token: PageSnapshotToken): List<KwBookApi.BookSection>? =
        readDiskSnapshot(context, KwBookApi.HOME_SECTIONS_KEY, token, OnlineCacheSnapshotCodec::decodeBookSections)

    internal suspend fun persistBookSections(
        context: Context,
        value: List<KwBookApi.BookSection>,
        token: PageSnapshotToken,
        writtenAtMs: Long,
    ): Boolean = writeDiskSnapshot(context, KwBookApi.HOME_SECTIONS_KEY, token, writtenAtMs) {
        OnlineCacheSnapshotCodec.encodeBookSections(value, writtenAtMs)
    }

    internal suspend fun hydrateDailyRecommendation(
        context: Context,
        key: String,
        token: PageSnapshotToken,
    ): List<OnlineSong>? {
        if (token.family != PageSnapshotFamily.DAILY_RECOMMENDATION) return null
        return readDiskSnapshot(context, key, token) { bytes, nowMs ->
            OnlineCacheSnapshotCodec.decodeDailyRecommendation(key, bytes, nowMs)
        }
    }

    /** 只允许把榜单目录白名单写入磁盘，失败时不影响内存缓存或页面刷新。 */
    internal suspend fun persistBoardList(
        context: Context,
        key: String,
        value: List<BoardItem>,
        token: PageSnapshotToken,
        writtenAtMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (pageSnapshotFamily(key) != PageSnapshotFamily.BOARDS) return false
        return writeDiskSnapshot(context, key, token, writtenAtMs) {
            OnlineCacheSnapshotCodec.encodeBoardList(key, value, writtenAtMs)
        }
    }

    /** 只允许持久化歌单第一页，page != 1 的聚合结果直接拒绝。 */
    internal suspend fun persistPlaylistFirstPage(
        context: Context,
        key: String,
        value: CachedPlaylistPage,
        token: PageSnapshotToken,
        writtenAtMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (pageSnapshotFamily(key) != PageSnapshotFamily.PLAYLISTS ||
            value.page != 1 || value.list.isEmpty()
        ) return false
        return writeDiskSnapshot(context, key, token, writtenAtMs) {
            OnlineCacheSnapshotCodec.encodePlaylistFirstPage(key, value, writtenAtMs)
        }
    }

    internal suspend fun persistDailyRecommendation(
        context: Context,
        key: String,
        value: List<OnlineSong>,
        token: PageSnapshotToken,
    ): Boolean {
        if (token.family != PageSnapshotFamily.DAILY_RECOMMENDATION || value.isEmpty()) return false
        val writtenAtMs = System.currentTimeMillis()
        return writeDiskSnapshot(context, key, token, writtenAtMs, canReplace = { file ->
            val previous = if (file.isFile && file.length() <= token.family.maxBytes) {
                OnlineCacheSnapshotCodec.decodeDailyRecommendation(key, file.readBytes(), writtenAtMs)?.value
            } else null
            // 同日只允许在原有顺序后补歌，已展示的曲目继续作为列表前缀。
            previous == null ||
                (value.size > previous.size && previous.indices.all { previous[it].uid == value[it].uid })
        }) {
            OnlineCacheSnapshotCodec.encodeDailyRecommendation(key, value, writtenAtMs)
        }
    }

    /** 清理全部磁盘快照与页面内存；删除失败必须向 CacheManager 抛 IOException。 */
    suspend fun clearDisk(context: Context) {
        try {
            withContext(Dispatchers.IO) {
                diskMutex.withLock {
                    clear()
                    deleteSnapshotDirectory(snapshotDirectory(context))
                    CacheBudget.changed()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw failure
        } catch (failure: Throwable) {
            throw IOException("页面缓存清理失败", failure)
        }
    }

    /** 在派生刷新任务调度前捕获在途请求；即使它随后完成，也可复用同一次结果。 */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> pendingRefresh(key: String): Deferred<T>? = refreshing.pending(key) as Deferred<T>?

    /**
     * 同 key 网络请求合并。默认允许无人等待的刷新继续回填缓存；按需可在最后一个等待者离开时取消。
     * 强刷保留旧读取者，但撤销旧flight的回填资格；失败、空结果和clear均不污染缓存。
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> refresh(
        key: String,
        ttlMs: Long,
        force: Boolean = false,
        cancelWhenUnobserved: Boolean = false,
        acceptCached: (T) -> Boolean = { true },
        cacheResult: (T) -> Boolean = { true },
        onStored: (suspend (T, Long) -> Unit)? = null,
        load: suspend () -> T,
    ): T {
        var previous: Entry? = null
        return refreshing.run(
            key = key,
            restart = force,
            cancelReplaced = false,
            cancelWhenUnobserved = cancelWhenUnobserved,
            cacheHit = {
                previous = store[key]
                if (force) null else get<T>(key, ttlMs)?.takeIf(acceptCached)
            },
        ) {
            val value = load()
            val task = currentCoroutineContext()[Job]
            val writtenAt = synchronized(lock) {
                if (refreshing.pending(key) === task && store[key] === previous &&
                    (value !is Collection<*> || value.isNotEmpty()) && cacheResult(value)) {
                    put(key, value)
                } else null
            }
            // 仅由实际回填内存的请求在锁外落盘，命中缓存和合并的等待者不重复续期。
            if (writtenAt != null) onStored?.invoke(value, writtenAt)
            value
        } as T
    }

    /** 可按命名空间失效；解析器清理不会连带清空本切片的页面目录缓存。 */
    fun clear(prefix: String = "") = synchronized(lock) {
        invalidatePageSnapshotsLocked(prefix)
        if (KwBookApi.HOME_SECTIONS_KEY.startsWith(prefix)) KwBookAvailability.clear()
        store.keys.removeAll { it.startsWith(prefix) }
        refreshing.cancelWhere { it.startsWith(prefix) }
    }

    private fun trimMemoryLocked() {
        while (store.size > MAX_ENTRIES) store.remove(store.keys.first())
    }

    private suspend fun <T : Any> readDiskSnapshot(
        context: Context,
        key: String,
        token: PageSnapshotToken? = capturePageSnapshot(key),
        decode: (ByteArray, Long) -> OnlineCacheDecodedSnapshot<T>?,
    ): T? {
        if (token == null) return null
        return try {
            withContext(Dispatchers.IO) {
                diskMutex.withLock {
                    if (!isPageSnapshotCurrent(token, key)) return@withLock null
                    // 多个推荐入口可能同时冷读，避免重复解码并替换正在刷新的内存条目。
                    if (token.family != PageSnapshotFamily.BOARDS && token.family != PageSnapshotFamily.PLAYLISTS &&
                        peek<T>(key) != null) return@withLock null
                    val file = snapshotFile(context, key)
                    if (!file.isFile) return@withLock null
                    if (file.length() > token.family.maxBytes) {
                        if (isPageSnapshotCurrent(token, key) && file.delete()) CacheBudget.changed()
                        return@withLock null
                    }
                    val decoded = runCatching {
                        decode(file.readBytes(), System.currentTimeMillis())
                    }.getOrNull()
                    if (!isPageSnapshotCurrent(token, key)) return@withLock null
                    if (decoded == null) {
                        if (file.delete()) CacheBudget.changed()
                        return@withLock null
                    }
                    if (installStoredValue(token, key, decoded.value, decoded.writtenAtMs)) {
                        decoded.value
                    } else {
                        null
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun writeDiskSnapshot(
        context: Context,
        key: String,
        token: PageSnapshotToken,
        writtenAtMs: Long,
        canReplace: (File) -> Boolean = { file ->
            val previous = metadataOf(file)
            previous == null || previous.key != key || previous.writtenAtMs <= writtenAtMs
        },
        encode: () -> ByteArray,
    ): Boolean {
        if (writtenAtMs <= 0L || isExpired(writtenAtMs, System.currentTimeMillis())) return false
        if (!isPageSnapshotCurrent(token, key)) return false
        return try {
            withContext(Dispatchers.IO) {
                diskMutex.withLock {
                    if (!isPageSnapshotCurrent(token, key)) return@withLock false
                    val bytes = runCatching { encode() }.getOrNull() ?: return@withLock false
                    val limit = CacheBudget.limits.pageBytes
                    if (bytes.isEmpty() || bytes.size.toLong() > minOf(limit, token.family.maxBytes)) {
                        return@withLock false
                    }
                    if (!isPageSnapshotCurrent(token, key)) return@withLock false
                    val directory = snapshotDirectory(context)
                    if ((!directory.exists() && !directory.mkdirs()) || !directory.isDirectory) {
                        return@withLock false
                    }
                    val target = snapshotFile(context, key)
                    if (!canReplace(target) || !isPageSnapshotCurrent(token, key)) return@withLock false
                    writeCacheFile(target, bytes, durable = true)
                    CacheBudget.changed()
                    if (!isPageSnapshotCurrent(token, key)) {
                        deleteIfMatches(target, key, writtenAtMs)
                        return@withLock false
                    }
                    pruneDiskSnapshots(directory, target, limit)
                    target.exists() && isPageSnapshotCurrent(token, key)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }
    }

    private fun snapshotDirectory(context: Context): File =
        (context.applicationContext ?: context).cacheDir.resolve(SNAPSHOT_DIRECTORY)

    private fun deleteSnapshotDirectory(directory: File) {
        if (!directory.exists()) return
        directory.walkBottomUp().forEach { file ->
            if (file.exists() && !file.delete() && file.exists()) {
                throw IOException("无法删除页面缓存文件： ${file.absolutePath}")
            }
        }
        if (directory.exists()) {
            throw IOException("无法删除页面缓存目录： ${directory.absolutePath}")
        }
    }

    private fun snapshotFile(context: Context, key: String): File =
        snapshotDirectory(context).resolve(
            if (pageSnapshotFamily(key) == PageSnapshotFamily.DAILY_RECOMMENDATION) {
                DAILY_RECOMMENDATION_SNAPSHOT_FILE
            } else {
                "${key.sha256Hex()}.json"
            },
        )

    private fun metadataOf(file: File): OnlineCacheSnapshotMetadata? {
        if (!file.isFile || file.length() > ONLINE_CACHE_SNAPSHOT_MAX_BYTES) return null
        return runCatching { OnlineCacheSnapshotCodec.readMetadata(file.readBytes()) }.getOrNull()
    }

    internal suspend fun trimDisk(context: Context, maxBytes: Long): Long = diskMutex.withLock {
        val directory = snapshotDirectory(context)
        fun size() = directory.listFiles()?.sumOf { if (it.extension == "json") it.length() else 0L } ?: 0L
        val used = size()
        if (used <= maxBytes) return@withLock used
        pruneDiskSnapshots(directory, null, maxBytes)
        size()
    }

    private fun pruneDiskSnapshots(directory: File, protectedFile: File?, maxBytes: Long) {
        val nowMs = System.currentTimeMillis()
        val daily = directory.resolve(DAILY_RECOMMENDATION_SNAPSHOT_FILE)
        if (daily.isFile && (isExpired(daily.lastModified(), nowMs) ||
                daily.length() > minOf(maxBytes, DAILY_RECOMMENDATION_SNAPSHOT_MAX_BYTES))) daily.delete()
        val available = (maxBytes - daily.length()).coerceAtLeast(0)
        val valid = mutableListOf<DiskFile>()
        directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.forEach { file ->
                if (file == daily) return@forEach
                if (file.length() > minOf(available, ONLINE_CACHE_SNAPSHOT_MAX_BYTES)) {
                    file.delete()
                    return@forEach
                }
                val metadata = metadataOf(file)
                if (metadata == null || isExpired(metadata.writtenAtMs, nowMs)) {
                    file.delete()
                    return@forEach
                }
                valid += DiskFile(file, metadata, file.length())
            }

        val protected = valid.firstOrNull { it.file == protectedFile }
        val keep = mutableListOf<DiskFile>()
        protected?.let(keep::add)
        valid.asSequence()
            .filterNot { it.file == protectedFile }
            .sortedByDescending { it.metadata.writtenAtMs }
            .take((ONLINE_CACHE_SNAPSHOT_MAX_ENTRIES - keep.size).coerceAtLeast(0))
            .forEach(keep::add)

        val keepPaths = keep.map { it.file }.toSet()
        valid.filterNot { it.file in keepPaths }.forEach { it.file.delete() }

        var totalBytes = keep.sumOf(DiskFile::size)
        if (totalBytes > available) {
            keep.asSequence()
                .filterNot { it.file == protectedFile }
                .sortedBy { it.metadata.writtenAtMs }
                .forEach { entry ->
                    if (totalBytes > available) {
                        if (entry.file.delete()) totalBytes -= entry.size
                    }
                }
        }
    }

    private fun deleteIfMatches(file: File, key: String, writtenAtMs: Long) {
        val metadata = metadataOf(file)
        if (metadata?.key == key && metadata.writtenAtMs == writtenAtMs) file.delete()
    }

    private fun isExpired(writtenAtMs: Long, nowMs: Long): Boolean =
        nowMs >= writtenAtMs && nowMs - writtenAtMs > ONLINE_CACHE_SNAPSHOT_MAX_AGE_MS

    private fun <T : Any> installStoredValue(
        token: PageSnapshotToken,
        key: String,
        value: T,
        writtenAtMs: Long,
    ): Boolean = synchronized(lock) {
        // 代次校验与 put 必须在同一把锁内，避免 clear 恰好夹在两者之间又回填旧磁盘值。
        if (!isPageSnapshotCurrentLocked(token, key)) return@synchronized false
        val current = store[key]
        if (current != null && current.time > writtenAtMs) return@synchronized false
        store[key] = Entry(value, writtenAtMs)
        trimMemoryLocked()
        true
    }

    private fun pageSnapshotFamily(key: String): PageSnapshotFamily? =
        PageSnapshotFamily.entries.firstOrNull { key.startsWith("${it.namespace}.") }

    private fun generationLocked(family: PageSnapshotFamily): Long = snapshotGenerations[family.ordinal]

    private fun isPageSnapshotCurrentLocked(token: PageSnapshotToken, key: String): Boolean =
        pageSnapshotFamily(key) == token.family && generationLocked(token.family) == token.generation &&
            (token.family != PageSnapshotFamily.DAILY_RECOMMENDATION ||
                key == dailyRecommendationCacheKey(LocalDate.now().toEpochDay()))

    private fun invalidatePageSnapshotsLocked(prefix: String) {
        for (family in PageSnapshotFamily.entries) {
            if (family.namespace.startsWith(prefix) || prefix.startsWith("${family.namespace}.")) {
                snapshotGenerations[family.ordinal]++
            }
        }
    }
}

internal enum class PageSnapshotFamily(
    val namespace: String,
    val maxBytes: Long = ONLINE_CACHE_SNAPSHOT_MAX_BYTES,
) {
    BOARDS("boards"),
    PLAYLISTS("playlists"),
    BOOK_HOME("book.home"),
    BOOK_RANK("book.rank"),
    BOOK_LIBRARY("book.library"),
    DAILY_RECOMMENDATION(DAILY_RECOMMENDATION_NAMESPACE, DAILY_RECOMMENDATION_SNAPSHOT_MAX_BYTES),
}

internal data class PageSnapshotToken(
    val family: PageSnapshotFamily,
    val generation: Long,
)
