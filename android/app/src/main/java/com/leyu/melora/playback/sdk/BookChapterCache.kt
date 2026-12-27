package com.leyu.melora.playback.sdk

import android.content.Context
import com.leyu.melora.playback.BookAlbumRef
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.sdk.KwBookApi.BookChapters
import com.leyu.melora.playback.sdk.KwBookApi.BookMetadata
import org.json.JSONArray
import org.json.JSONObject

/** 详情、目录内查找与播放续页共用上游原始章节页。 */
internal object BookChapterCache {
    private const val HOUR = 60 * 60 * 1000L
    private const val WEEK = 7 * 24 * HOUR
    private val completionMark = Regex("""(?:【已完结】|（已完结）|\(已完结\)|\[已完结\])""")

    // 目前目录没有稳定的独立连载字段。只识别上游专辑标题首尾的明确完结标签。
    fun explicitCompletion(title: String): Boolean {
        val trimmed = title.trim()
        return completionMark.findAll(trimmed).any {
            it.range.first == 0 || it.range.last == trimmed.lastIndex
        }
    }

    fun ttlMs(snapshot: BookChapters): Long {
        val pageEnd = snapshot.page.toLong() * BOOK_CATALOG_PAGE_SIZE
        val fullHistoricalPage = snapshot.page > 1 && snapshot.hasMore && snapshot.items.size == BOOK_CATALOG_PAGE_SIZE &&
            snapshot.total > pageEnd
        val completed = snapshot.metadata.completed && snapshot.total > 0
        return if (completed || fullHistoricalPage) WEEK else HOUR
    }

    fun key(album: BookAlbumRef, page: Int): String = bookCatalogPageCacheKey(album.detailCacheKey, page)

    private fun denied(album: BookAlbumRef): KwBookAvailability.Block? =
        if (album.source == "kw") KwBookAvailability.exclusions.value[album.id]?.takeIf {
            it.until > System.currentTimeMillis()
        } else null

    fun checkAvailable(album: BookAlbumRef) {
        denied(album)?.let { throw KwBookUnavailableException(it.restricted) }
    }

    fun accepts(album: BookAlbumRef, page: Int, result: BookChapters): Boolean =
        result.page == page && result.items.size in 1..BOOK_CATALOG_PAGE_SIZE && result.total >= 0 &&
            result.items.all { song -> song.name.isNotBlank() && song.bookAlbumRef() == album } &&
            result.items.distinctBy(OnlineSong::audioUid).size == result.items.size

    fun peek(album: BookAlbumRef, page: Int): BookChapters? =
        if (denied(album) != null) null
        else OnlineCache.peek<BookChapters>(key(album, page))?.takeIf { accepts(album, page, it) }

    suspend fun load(
        context: Context,
        album: BookAlbumRef,
        page: Int,
        force: Boolean = false,
        acceptCached: (BookChapters) -> Boolean = { true },
        validate: (BookChapters) -> Unit = {},
        onCached: (BookChapters) -> Unit = {},
        fetch: suspend () -> BookChapters,
    ): BookChapters {
        checkAvailable(album)
        val key = key(album, page)
        fun canUse(snapshot: BookChapters): Boolean = accepts(album, page, snapshot) && acceptCached(snapshot) &&
            runCatching { validate(snapshot) }.isSuccess
        return OnlineCache.refreshPage(
            context, key, Long.MAX_VALUE, codec(album, page),
            force = force,
            cancelWhenUnobserved = true,
            acceptCached = {
                OnlineCache.get<BookChapters>(key, ttlMs(it)) === it && canUse(it)
            },
            onCached = {
                checkAvailable(album)
                if (canUse(it)) onCached(it)
            },
        ) {
            fetch().also {
                checkAvailable(album)
                // 只有明确总数能证明空页越界。total=0 也可能只是接口省略了章节总数。
                if (page > 1 && it.page == page && it.items.isEmpty() && !it.hasMore &&
                    it.total in 1..((page - 1L) * BOOK_CATALOG_PAGE_SIZE)
                ) throw KwBookPageUnavailableException()
                check(it.items.isNotEmpty()) { "目录读取不完整，请重试" }
                check(accepts(album, page, it)) { "章节目录不匹配，请重试" }
                validate(it)
            }
        }.also {
            // 合并请求的发起者可能是另一个页面，仍需满足当前读取者的检查。
            checkAvailable(album)
            validate(it)
        }
    }

    fun codec(album: BookAlbumRef, page: Int): PageCodec<BookChapters> = PageCodec(
        kind = "book_chapter_page",
        encode = { result ->
            JSONObject().put("page", result.page).put("hasMore", result.hasMore)
                .put("metadata", JSONObject().apply {
                    put("description", result.metadata.description)
                    put("playCount", result.metadata.playCount)
                    put("total", result.metadata.total)
                    put("author", result.metadata.author)
                    put("artwork", result.metadata.artwork ?: JSONObject.NULL)
                    put("releaseDate", result.metadata.releaseDate)
                    put("language", result.metadata.language)
                    put("completed", result.metadata.completed)
                })
                .put("items", JSONArray().apply { result.items.forEach { put(it.raw) } })
        },
        decode = { root ->
            val sourcePage = root.opt("page") as? Int ?: return@PageCodec null
            val hasMore = root.opt("hasMore") as? Boolean ?: return@PageCodec null
            val meta = root.optJSONObject("metadata") ?: return@PageCodec null
            val rows = root.optJSONArray("items") ?: return@PageCodec null
            if (sourcePage != page || rows.length() !in 1..BOOK_CATALOG_PAGE_SIZE) return@PageCodec null
            val items = List(rows.length()) { index ->
                OnlineSong.from(rows.optJSONObject(index)) ?: return@PageCodec null
            }
            val snapshot = BookChapters(
                items, hasMore, BookMetadata(
                    description = meta.optString("description"),
                    playCount = meta.optLong("playCount").coerceAtLeast(0L),
                    total = meta.optInt("total", -1),
                    author = meta.optString("author"),
                    artwork = meta.opt("artwork") as? String,
                    releaseDate = meta.optString("releaseDate"),
                    language = meta.optString("language"),
                    completed = meta.optBoolean("completed"),
                ), sourcePage,
            )
            snapshot.takeIf { accepts(album, page, it) }
        },
    )
}
