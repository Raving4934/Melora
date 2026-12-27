package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.PlatformSource
import org.json.JSONArray
import org.json.JSONObject

internal const val ONLINE_CACHE_SNAPSHOT_VERSION = 1
internal const val ONLINE_CACHE_SNAPSHOT_MAX_ENTRIES = 128
internal const val ONLINE_CACHE_SNAPSHOT_MAX_BYTES = 8L * 1024L * 1024L
internal const val ONLINE_CACHE_SNAPSHOT_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

internal const val ONLINE_CACHE_BOARD_LIST_KIND = "board_list"
internal const val ONLINE_CACHE_PLAYLIST_FIRST_PAGE_KIND = "playlist_first_page"
private const val BOOK_SECTIONS_KIND = "book_home_sections"
private const val BOOK_PAGE_KIND = "book_first_page"
private const val BOOK_TAGS_KIND = "book_tags"
private const val BOOK_RANKS_KIND = "book_rank_tabs"
internal const val BOOK_RANK_TABS_KEY = "book.rank.tabs"
internal const val BOOK_CATEGORIES_KEY = "book.library.categories"
internal const val BOOK_METADATA_TTL = 7L * 24 * 60 * 60 * 1000
internal const val DAILY_RECOMMENDATION_NAMESPACE = "recommend.daily"
private const val DAILY_RECOMMENDATION_KIND = "daily_recommendation"
private const val DAILY_RECOMMENDATION_POLICY_VERSION = 1
private const val DAILY_RECOMMENDATION_MAX_SONGS = 30

internal fun dailyRecommendationCacheKey(epochDay: Long): String =
    "$DAILY_RECOMMENDATION_NAMESPACE.v$DAILY_RECOMMENDATION_POLICY_VERSION.$epochDay"

internal fun bookCatalogTtlMs(key: String): Long = when {
    key.startsWith("book.author.") -> 12L * 60 * 60 * 1000
    key.startsWith("book.rank.") || key.startsWith("boardBooksPage.") -> 6L * 60 * 60 * 1000
    key.startsWith("book.library.") -> 12L * 60 * 60 * 1000
    else -> OnlineCache.CATALOG_TTL_MS
}

/** 缓存数据与分页游标一起恢复，不能把已翻页的列表当成第一页。 */
internal data class BookCatalogSnapshot(
    val items: List<OnlinePlaylist> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val total: Int? = null,
) {
    fun withPage(result: KwBookApi.BookPage, number: Int) = BookCatalogSnapshot(
        items = (if (number == 1) result.items else items + result.items).distinctBy(OnlinePlaylist::id),
        page = number,
        hasMore = result.hasMore,
        total = result.total,
    )
}

/** 歌单广场的内存页快照；磁盘只接受 page=1，后续页仅存在于进程内。 */
data class CachedPlaylistPage(
    val list: List<OnlinePlaylist>,
    val page: Int,
    val hasMore: Boolean,
    val total: Int = 0,
)

internal fun PlaylistPage.toCatalogSnapshot(requestedPage: Int, previous: CachedPlaylistPage?): CachedPlaylistPage {
    val old = previous?.list.orEmpty()
    val merged = (old + list).distinctBy { it.source to it.id }
    val more = hasMore ?: when {
        pageSize <= 0 -> rawCount > 0
        total > 0 -> requestedPage.toLong() * pageSize < total
        else -> rawCount >= pageSize
    }
    // 只有上游明确翻到了目标页且仍有后续时，整页无效条目才可以推进游标。
    // 空响应、重复有效卡片或反复返回上一页仍需止损。
    val filteredPage = hasMore == true && page == requestedPage && rawCount > 0 && list.isEmpty()
    return CachedPlaylistPage(merged, requestedPage, more && (merged.size > old.size || filteredPage), total)
}

internal data class OnlineCacheSnapshotMetadata(
    val key: String,
    val kind: String,
    val writtenAtMs: Long,
)

internal data class OnlineCacheDecodedSnapshot<T>(
    val value: T,
    val writtenAtMs: Long,
)

/**
 * 磁盘快照的显式 JSON 白名单编解码器。
 * 版本或字段不完整时整条快照作废，回退到网络加载。
 */
internal object OnlineCacheSnapshotCodec {
    fun <T : Any> encodePage(key: String, codec: PageCodec<T>, value: T, writtenAtMs: Long): ByteArray =
        snapshotRoot(key, codec.kind, writtenAtMs).put("data", codec.encode(value)).toString().toByteArray()

    fun <T : Any> decodePage(key: String, codec: PageCodec<T>, bytes: ByteArray, nowMs: Long): OnlineCacheDecodedSnapshot<T>? {
        val root = parseAndValidate(key, codec.kind, bytes, nowMs) ?: return null
        val value = codec.decode(root.optJSONObject("data") ?: return null) ?: return null
        return OnlineCacheDecodedSnapshot(value, root.writtenAtMs)
    }

    fun encodeBoardList(key: String, value: List<BoardItem>, writtenAtMs: Long): ByteArray =
        snapshotRoot(key, ONLINE_CACHE_BOARD_LIST_KIND, writtenAtMs)
            .put("items", JSONArray().apply {
                value.forEach { board ->
                    put(
                        JSONObject()
                            .put("id", board.id)
                            .put("name", board.name)
                            .put("bangid", board.bangid)
                            .put("img", board.img ?: JSONObject.NULL),
                    )
                }
            })
            .toString()
            .toByteArray(Charsets.UTF_8)

    fun encodePlaylistFirstPage(
        key: String,
        value: CachedPlaylistPage,
        writtenAtMs: Long,
    ): ByteArray = snapshotRoot(key, ONLINE_CACHE_PLAYLIST_FIRST_PAGE_KIND, writtenAtMs)
        .put("page", value.page)
        .put("hasMore", value.hasMore)
        .put("total", value.total)
        .put("items", JSONArray().apply {
            value.list.forEach { playlist -> put(playlistToJson(playlist)) }
        })
        .toString()
        .toByteArray(Charsets.UTF_8)

    fun encodeBookSections(sections: List<KwBookApi.BookSection>, writtenAtMs: Long): ByteArray =
        snapshotRoot(KwBookApi.HOME_SECTIONS_KEY, BOOK_SECTIONS_KIND, writtenAtMs)
            .put("sections", JSONArray().apply {
                sections.forEach { section ->
                    val items = JSONArray()
                    section.items.forEach { items.put(playlistToJson(it)) }
                    put(JSONObject().put("id", section.id).put("title", section.title).put("items", items))
                }
            }).toString().toByteArray(Charsets.UTF_8)

    fun decodeBookSections(
        bytes: ByteArray,
        nowMs: Long,
    ): OnlineCacheDecodedSnapshot<List<KwBookApi.BookSection>>? {
        val root = parseAndValidate(KwBookApi.HOME_SECTIONS_KEY, BOOK_SECTIONS_KIND, bytes, nowMs) ?: return null
        val rows = root.optJSONArray("sections") ?: return null
        if (rows.length() !in BookShelfTitles.size..KwBookApi.HOME_SECTION_LIMIT) return null
        val titles = mutableSetOf<String>()
        val sections = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: return null
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return null
            val title = row.optString("title").takeIf { it.isNotBlank() && titles.add(it) } ?: return null
            val items = row.optJSONArray("items") ?: return null
            if (items.length() !in 1..KwBookApi.HOME_SECTION_ITEM_LIMIT) return null
            val books = decodeBooks(items) ?: return null
            KwBookApi.BookSection(id, title, books)
        }
        if (!KwBookApi.completeHomeSections(sections)) return null
        return OnlineCacheDecodedSnapshot(sections, root.writtenAtMs)
    }

    fun encodeBookPage(key: String, page: BookCatalogSnapshot, writtenAtMs: Long): ByteArray {
        require(page.page == 1)
        return snapshotRoot(key, BOOK_PAGE_KIND, writtenAtMs)
            .put("page", page.page).put("hasMore", page.hasMore).put("total", page.total ?: JSONObject.NULL)
            .put("items", JSONArray().apply { page.items.forEach { put(playlistToJson(it)) } })
            .toString().toByteArray()
    }

    fun decodeBookPage(key: String, bytes: ByteArray, nowMs: Long): OnlineCacheDecodedSnapshot<BookCatalogSnapshot>? {
        val root = parseAndValidate(key, BOOK_PAGE_KIND, bytes, nowMs) ?: return null
        if (root.opt("page") != 1) return null
        val hasMore = root.opt("hasMore") as? Boolean ?: return null
        val total = when (val count = root.opt("total") ?: return null) {
            is Int -> count.takeIf { it >= 0 } ?: return null
            JSONObject.NULL -> null
            else -> return null
        }
        // 上游按原始记录分页，过滤后即使本页为空也可能还有下一页。
        val items = root.optJSONArray("items") ?: return null
        if (total != null && (items.length() > total || (hasMore && items.length() >= total))) return null
        val books = decodeBooks(items, if (key.startsWith("boardBooksPage.tx.")) "tx" else "kw") ?: return null
        return OnlineCacheDecodedSnapshot(BookCatalogSnapshot(books, 1, hasMore, total), root.writtenAtMs)
    }

    private fun decodeBooks(items: JSONArray, source: String = "kw"): List<OnlinePlaylist>? {
        val seen = mutableSetOf<String>()
        return List(items.length()) { index ->
            val book = OnlinePlaylist.from(items.optJSONObject(index)) ?: return null
            if (book.source != source || !book.isBookAlbum ||
                (source == "kw" && !book.id.startsWith("book_album_")) || !seen.add(book.id)) return null
            book
        }
    }

    private fun tagsJson(tags: List<KwBookApi.BookTag>) = JSONArray().apply {
        tags.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
    }

    private fun readTags(array: JSONArray): List<KwBookApi.BookTag>? {
        if (array.length() == 0) return null
        val seen = mutableSetOf<String>()
        return List(array.length()) { i ->
            val item = array.optJSONObject(i) ?: return null
            val id = item.opt("id") as? String ?: return null
            val name = item.opt("name") as? String ?: return null
            if (id.isBlank() || name.isBlank() || !seen.add(id)) return null
            KwBookApi.BookTag(id, name)
        }
    }

    fun encodeBookTags(key: String, tags: List<KwBookApi.BookTag>, writtenAtMs: Long): ByteArray =
        snapshotRoot(key, BOOK_TAGS_KIND, writtenAtMs).put("items", tagsJson(tags)).toString().toByteArray()

    fun decodeBookTags(key: String, bytes: ByteArray, nowMs: Long): OnlineCacheDecodedSnapshot<List<KwBookApi.BookTag>>? {
        val root = parseAndValidate(key, BOOK_TAGS_KIND, bytes, nowMs) ?: return null
        val tags = readTags(root.optJSONArray("items") ?: return null) ?: return null
        return OnlineCacheDecodedSnapshot(tags, root.writtenAtMs)
    }

    fun encodeBookRanks(key: String, tabs: List<KwBookApi.BookRankTab>, writtenAtMs: Long): ByteArray =
        snapshotRoot(key, BOOK_RANKS_KIND, writtenAtMs).put("items", JSONArray().apply {
            tabs.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("tags", tagsJson(it.tags))) }
        }).toString().toByteArray()

    fun decodeBookRanks(key: String, bytes: ByteArray, nowMs: Long): OnlineCacheDecodedSnapshot<List<KwBookApi.BookRankTab>>? {
        val root = parseAndValidate(key, BOOK_RANKS_KIND, bytes, nowMs) ?: return null
        val rows = root.optJSONArray("items") ?: return null
        val tabs = readTags(rows)?.mapIndexed { index, tab ->
            val tags = readTags(rows.getJSONObject(index).optJSONArray("tags") ?: return null) ?: return null
            KwBookApi.BookRankTab(tab.id, tab.name, tags)
        } ?: return null
        return OnlineCacheDecodedSnapshot(tabs, root.writtenAtMs)
    }

    fun encodeDailyRecommendation(
        key: String,
        songs: List<OnlineSong>,
        writtenAtMs: Long,
    ): ByteArray {
        // 音源脚本接收完整的目录条目，保留播放与音质解析所需的平台字段。
        require(songs.size in 1..DAILY_RECOMMENDATION_MAX_SONGS)
        return snapshotRoot(key, DAILY_RECOMMENDATION_KIND, writtenAtMs)
            .put("items", JSONArray().apply { songs.forEach { put(it.raw) } })
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    private fun snapshotRoot(key: String, kind: String, writtenAtMs: Long): JSONObject = JSONObject()
        .put("version", ONLINE_CACHE_SNAPSHOT_VERSION)
        .put("kind", kind)
        .put("key", key)
        .put("writtenAt", writtenAtMs)

    fun decodeDailyRecommendation(
        expectedKey: String,
        bytes: ByteArray,
        nowMs: Long,
    ): OnlineCacheDecodedSnapshot<List<OnlineSong>>? {
        val root = parseAndValidate(expectedKey, DAILY_RECOMMENDATION_KIND, bytes, nowMs) ?: return null
        val array = root.optJSONArray("items") ?: return null
        if (array.length() !in 1..DAILY_RECOMMENDATION_MAX_SONGS) return null

        val songs = ArrayList<OnlineSong>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val song = OnlineSong.from(array.optJSONObject(index)) ?: return null
            if (song.source !in PlatformSource.musicIds || song.isBookChapter || !seen.add(song.uid)) {
                return null
            }
            songs += song
        }
        return OnlineCacheDecodedSnapshot(songs, root.writtenAtMs)
    }

    fun readMetadata(bytes: ByteArray): OnlineCacheSnapshotMetadata? = parseRoot(bytes)?.let(::readMetadata)

    private fun readMetadata(root: JSONObject): OnlineCacheSnapshotMetadata? {
        val version = root.opt("version") as? Number ?: return null
        if (version.toInt() != ONLINE_CACHE_SNAPSHOT_VERSION) return null
        val key = root.optString("key").takeIf { it.isNotBlank() } ?: return null
        val kind = root.optString("kind").takeIf { it.isNotBlank() } ?: return null
        val writtenAtMs = (root.opt("writtenAt") as? Number)?.toLong() ?: return null
        if (writtenAtMs <= 0L) return null
        return OnlineCacheSnapshotMetadata(key, kind, writtenAtMs)
    }

    fun decodeBoardList(
        expectedKey: String,
        bytes: ByteArray,
        nowMs: Long,
    ): OnlineCacheDecodedSnapshot<List<BoardItem>>? {
        val root = parseAndValidate(
            expectedKey = expectedKey,
            expectedKind = ONLINE_CACHE_BOARD_LIST_KIND,
            bytes = bytes,
            nowMs = nowMs,
        ) ?: return null
        val array = root.optJSONArray("items") ?: return null
        if (array.length() == 0) return null

        val boards = ArrayList<BoardItem>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: return null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return null
            val bangid = item.optString("bangid").takeIf { it.isNotBlank() } ?: return null
            boards += BoardItem(
                id = item.optString("id"),
                name = name,
                bangid = bangid,
                img = item.optString("img").takeIf { it.isNotBlank() && it != "null" },
            )
        }
        return OnlineCacheDecodedSnapshot(boards, root.writtenAtMs)
    }

    fun decodePlaylistFirstPage(
        expectedKey: String,
        bytes: ByteArray,
        nowMs: Long,
    ): OnlineCacheDecodedSnapshot<CachedPlaylistPage>? {
        val root = parseAndValidate(
            expectedKey = expectedKey,
            expectedKind = ONLINE_CACHE_PLAYLIST_FIRST_PAGE_KIND,
            bytes = bytes,
            nowMs = nowMs,
        ) ?: return null
        val page = root.opt("page") as? Number ?: return null
        if (page.toInt() != 1) return null
        val hasMore = root.opt("hasMore") as? Boolean ?: return null
        val total = (root.opt("total") as? Number)?.toInt() ?: return null
        val array = root.optJSONArray("items") ?: return null
        if (array.length() == 0) return null

        val playlists = ArrayList<OnlinePlaylist>(array.length())
        for (index in 0 until array.length()) {
            val raw = array.optJSONObject(index) ?: return null
            playlists += OnlinePlaylist.from(raw) ?: return null
        }
        return OnlineCacheDecodedSnapshot(
            CachedPlaylistPage(
                list = playlists,
                page = 1,
                hasMore = hasMore,
                total = total,
            ),
            root.writtenAtMs,
        )
    }

    internal fun playlistToJson(playlist: OnlinePlaylist): JSONObject = JSONObject()
        .put("id", playlist.id)
        .put("name", playlist.name)
        .put("img", playlist.img ?: JSONObject.NULL)
        .put("author", playlist.author)
        .put("description", playlist.description)
        .put("play_count", playlist.playCount)
        .put("play_num", playlist.playNum)
        .put("total", playlist.total)
        .put("source", playlist.source)
        .apply {
            if (playlist.isBookAlbum) put("kind", "book")
        }

    private fun parseAndValidate(
        expectedKey: String,
        expectedKind: String,
        bytes: ByteArray,
        nowMs: Long,
    ): JSONObjectWithTimestamp? {
        val root = parseRoot(bytes) ?: return null
        val metadata = readMetadata(root) ?: return null
        if (metadata.key != expectedKey || metadata.kind != expectedKind) return null
        if (nowMs < metadata.writtenAtMs ||
            nowMs - metadata.writtenAtMs > ONLINE_CACHE_SNAPSHOT_MAX_AGE_MS
        ) return null
        return JSONObjectWithTimestamp(root, metadata.writtenAtMs)
    }

    private fun parseRoot(bytes: ByteArray): JSONObject? =
        runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()

    private data class JSONObjectWithTimestamp(
        val root: JSONObject,
        val writtenAtMs: Long,
    ) {
        fun optJSONArray(name: String): JSONArray? = root.optJSONArray(name)
        fun opt(name: String): Any? = root.opt(name)
        fun optString(name: String): String = root.optString(name)
        fun optJSONObject(name: String): JSONObject? = root.optJSONObject(name)
    }
}

/** 类型只负责内容，版本、时间、来源键及清理代次由 OnlineCache 统一处理。 */
internal class PageCodec<T : Any>(
    val kind: String,
    val encode: (T) -> JSONObject,
    val decode: (JSONObject) -> T?,
)

private fun <T : Any> listCodec(
    kind: String,
    encodeItem: (T) -> Any,
    decodeItem: (Any) -> T?,
) = PageCodec<List<T>>(kind, { list ->
    require(list.isNotEmpty())
    JSONObject().put("items", JSONArray().apply { list.forEach { put(encodeItem(it)) } })
}, decode@{ json ->
    val items = json.optJSONArray("items") ?: return@decode null
    if (items.length() == 0) return@decode null
    List(items.length()) { i -> decodeItem(items.get(i)) ?: return@decode null }
})

internal val wordListCodec = listCodec<String>("hot_words", { it }) {
    (it as? String)?.takeIf(String::isNotBlank)
}
internal val playlistListCodec = listCodec<OnlinePlaylist>("playlist_list", OnlineCacheSnapshotCodec::playlistToJson) {
    OnlinePlaylist.from(it as? JSONObject)
}
internal val songListCodec = listCodec<OnlineSong>("song_list", OnlineSong::raw) {
    OnlineSong.from(it as? JSONObject)?.takeIf { song -> song.source in PlatformSource.musicIds && !song.isBookChapter }
}

internal const val PLAYLIST_DETAIL_TTL_MS = 2L * 60 * 60 * 1000

/** 保存首个有可播曲目的窗口。过滤后页码可能大于 1，不能按展示条目数推算下一页。 */
internal val songPageCodec = PageCodec<SongPage>("song_page", { page ->
    songListCodec.encode(page.entries)
        .put("page", page.page).put("total", page.total).put("allPage", page.allPage)
        .put("pageSize", page.pageSize).put("rawCount", page.rawCount).put("received", page.receivedCount)
        .put("more", page.hasMore()).put("title", page.playlistName).put("cover", page.playlistCover)
        .apply { page.memberUids?.let { put("members", JSONArray(it)) } }
}, decode@{ json ->
    val songs = songListCodec.decode(json) ?: return@decode null
    fun count(name: String) = (json.opt(name) as? Int)?.takeIf { it >= 0 }
    val received = count("received") ?: return@decode null
    val raw = count("rawCount") ?: return@decode null
    if (received < raw || received < songs.size) return@decode null
    val members = json.optJSONArray("members")
    SongPage(
        entries = songs,
        total = count("total") ?: return@decode null,
        page = count("page")?.takeIf { it > 0 } ?: return@decode null,
        allPage = count("allPage") ?: return@decode null,
        snapshotHasMore = json.opt("more") as? Boolean ?: return@decode null,
        playlistName = json.opt("title") as? String,
        playlistCover = json.opt("cover") as? String,
        pageSize = count("pageSize") ?: return@decode null,
        rawCount = raw, receivedCount = received,
        memberUids = members?.let { List(it.length()) { index -> it.opt(index) as? String } },
    )
})
