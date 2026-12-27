package com.leyu.melora.playback.sdk

import android.content.Context
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.sharedNetworkClient
import com.leyu.melora.playback.readResponse
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val BOOK_CATALOG_PAGE_SIZE = 100
internal val BookShelfTitles = listOf("小编推荐", "新书推荐", "男频热门推荐", "女频热门推荐")

private const val RESTRICTED_MESSAGE = "应版权方要求，该资源仅限新版酷我APP内收听哦"

internal class KwBookUnavailableException(val restricted: Boolean) : IllegalStateException(
    if (restricted) RESTRICTED_MESSAGE else "酷我已无法提供此专辑",
)

internal class KwBookPageUnavailableException : IllegalStateException("该页目录不可用，请返回第一页刷新")

/**
 * 酷我听书目录，统一映射为有声专辑及章节：
 * - 专区橱窗 mobileinterfaces.kuwo.cn/er.s (digest=13 即有声专辑)
 * - 榜单 wapi.kuwo.cn/openapi/v1/album/bang（tagList / dataList）
 * - 小说书库 tingshu.kuwo.cn/v2/api/search/filter/kw（categoryId=2）
 * - 有声专辑章节 wapi.kuwo.cn/api/www/album/albumInfo（每页 100 章）
 * - 听书搜索 search.kuwo.cn/r.s + show_series_listen=1（只出长音频/有声专辑）
 * 章节归一化成 OnlineSong（source=kw）；播放由 SourceResolver 统一交给用户音源。
 */
object KwBookApi {
    private const val TAG = "KwBookApi"
    private const val PAGE_SIZE_RANK = 50
    private const val PAGE_SIZE_SEARCH = 20
    private const val PAGE_SIZE_LIBRARY = 20
    private const val LIBRARY_API = "https://tingshu.kuwo.cn/v2/api/search/filter/kw"
    private const val CHANNEL_SECTIONS_ID = "18"
    internal const val HOME_SECTIONS_KEY = "book.home.sections"
    internal const val HOME_SECTIONS_TTL_MS = 12L * 60 * 60 * 1000
    internal const val HOME_SECTION_LIMIT = 30
    internal const val HOME_SECTION_ITEM_LIMIT = 30
    private val RANK_WHITELIST = listOf("13", "20", "1", "14", "15")

    private val client: OkHttpClient by lazy {
        sharedNetworkClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    data class BookTag(val id: String, val name: String)
    data class BookRankTab(val id: String, val name: String, val tags: List<BookTag>)
    data class BookSection(val id: String, val title: String, val items: List<OnlinePlaylist>)
    data class BookPage(val items: List<OnlinePlaylist>, val hasMore: Boolean, val total: Int? = null)
    data class BookMetadata(
        val description: String = "",
        val playCount: Long = 0,
        val total: Int = 0,
        val author: String = "",
        val artwork: String? = null,
        val releaseDate: String = "",
        val language: String = "",
        val completed: Boolean = false,
    )
    data class BookChapters(
        val items: List<OnlineSong>,
        val hasMore: Boolean,
        val metadata: BookMetadata = BookMetadata(),
        /** items 所属的原始目录页。 */
        val page: Int = 1,
    ) {
        val total: Int get() = metadata.total

    }

    /** 已知总数时按请求页判断，避免总数恰好为整页时把尾页误判为可继续。 */
    internal fun bookPageHasMore(page: Int, total: Int, itemCount: Int): Boolean = itemCount > 0 && when {
        total > 0 -> page.coerceAtLeast(1) * BOOK_CATALOG_PAGE_SIZE < total
        else -> itemCount >= BOOK_CATALOG_PAGE_SIZE
    }

    // ---------- 网络 ----------

    /** JSON 对象与数组走同一请求链路；停止查找时连响应体读取一起取消。 */
    internal suspend fun <T> get(url: String, decode: (String) -> T): T? = try {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Referer", "https://www.kuwo.cn/")
            .build()
        client.newCall(request).readResponse { response ->
            if (response.isSuccessful) decode(response.body.string()) else null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun urlencode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    // ---------- 字段清洗 ----------

    private val tagRegex = Regex("<[^>]*>")

    private fun clean(raw: String): String {
        if (raw.isEmpty() || raw == "null") return ""
        return raw.replace("<br>", "\n", ignoreCase = true)
            .replace(tagRegex, "")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
            .trim()
    }

    private val imageHosts = listOf(
        "img1.kuwo.cn", "img2.kuwo.cn", "img3.kuwo.cn", "img4.kuwo.cn",
        "kwimg1.kuwo.cn", "kwimg2.kuwo.cn", "kwimg3.kuwo.cn", "kwimg4.kuwo.cn",
        "kwcdn.kuwo.cn", "sycdn.kuwo.cn", "h5s.kuwo.cn",
    )

    private fun normalizeImage(raw: String, base: String = "https://img1.kuwo.cn/star/albumcover/"): String {
        var value = raw.trim()
        if (value.isEmpty() || value == "null") return ""
        if (value.startsWith("//")) value = "https:$value"
        if (!value.startsWith("http")) {
            if (value.startsWith("/") || value.contains('?') || value.contains('#') || value.contains('\\')) return ""
            value = base + value
        }
        if (value.startsWith("http://")) {
            val address = value.removePrefix("http://")
            val host = address.substringBefore('/')
            val path = address.removePrefix(host)
            // 旧 CDN 的 81 端口专辑封面在 HTTPS 图床保留同一路径。
            if (host == "img1.kwcdn.kuwo.cn:81" && path.startsWith("/star/albumcover/")) {
                return "https://img1.kuwo.cn$path"
            }
            if (imageHosts.any { host == it || host.endsWith(".$it") }) {
                value = "https://$address"
            }
        }
        return value
    }

    private fun formatCount(count: Long): String = when {
        count <= 0 -> ""
        count >= 100_000_000 -> "%.1f亿".format(count / 100_000_000.0)
        count >= 10_000 -> "%.1f万".format(count / 10_000.0)
        else -> count.toString()
    }

    private fun optText(json: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val value = json.optString(key)
            if (value.isNotBlank() && value != "null") return value
        }
        return ""
    }

    private fun optLong(json: JSONObject, vararg keys: String): Long {
        for (key in keys) {
            val value = json.opt(key) ?: continue
            val parsed = when (value) {
                is Number -> value.toLong()
                else -> value.toString().replace(",", "").toDoubleOrNull()?.toLong()
            }
            if (parsed != null && parsed > 0) return parsed
        }
        return 0
    }

    private fun catalogInt(data: JSONObject, name: String, failure: String): Int {
        val raw = data.opt(name)
        check(raw is Int || raw is Long) { failure }
        val value = (raw as Number).toLong()
        check(value in 0L..Int.MAX_VALUE.toLong()) { failure }
        return value.toInt()
    }

    private fun albumRaw(
        rid: String,
        name: String,
        cover: String,
        author: String,
        total: Int,
        playCount: Long,
        description: String = "",
    ): JSONObject = JSONObject()
        .put("source", "kw")
        .put("kind", "book")
        .put("id", "book_album_$rid")
        .put("name", name)
        .put("img", cover)
        .put("author", author)
        .put("total", total)
        .put("play_count", if (playCount > 0) formatCount(playCount) else "")
        .put("description", description)

    // ---------- 榜单 ----------

    suspend fun ranks(): List<BookRankTab> {
        val response = get("https://wapi.kuwo.cn/openapi/v1/album/bang/tagList", ::JSONObject) ?: return emptyList()
        if (response.optInt("code", -1) != 200) return emptyList()
        val data = response.optJSONObject("data") ?: return emptyList()
        val rows = data.optJSONArray("list") ?: return emptyList()
        val index = mutableMapOf<String, JSONObject>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("id")
            if (id.isNotBlank()) index[id] = row
        }
        val out = mutableListOf<BookRankTab>()
        for (id in RANK_WHITELIST) {
            val row = index[id] ?: continue
            val name = clean(row.optString("name"))
            if (name.isBlank()) continue
            val tags = mutableListOf<BookTag>()
            val seen = mutableSetOf<String>()
            val tagRows = row.optJSONArray("tagList") ?: continue
            for (j in 0 until tagRows.length()) {
                val tag = tagRows.optJSONObject(j) ?: continue
                val tagId = tag.optString("id")
                val tagName = clean(tag.optString("name"))
                if (tagId.isBlank() || tagName.isBlank() || tagId in seen) continue
                if (tag.has("isShow") && tag.optInt("isShow") == 0) continue
                seen += tagId
                tags += BookTag(tagId, tagName)
            }
            if (tags.isEmpty()) continue
            out += BookRankTab(id, name, tags)
        }
        return out
    }

    suspend fun rank(tabId: String, tagId: String, page: Int): BookPage {
        val url = "https://wapi.kuwo.cn/openapi/v1/album/bang/dataList" +
            "?tabId=${urlencode(tabId)}&tagId=${urlencode(tagId)}&pn=$page&rn=$PAGE_SIZE_RANK"
        return rankPageFromResponse(get(url, ::JSONObject), requestedPage = page)
    }

    internal fun rankPageFromResponse(response: JSONObject?, requestedPage: Int): BookPage {
        require(requestedPage > 0) { "听书榜单页码无效" }
        checkNotNull(response) { "听书榜单读取失败，请重试" }
        check(response.optInt("code", -1) == 200) { "听书榜单响应失败，请重试" }
        val data = checkNotNull(response.optJSONObject("data")) { "听书榜单响应不完整，请重试" }
        val rows = checkNotNull(data.optJSONArray("list")) {
            "听书榜单响应不完整，请重试"
        }
        // 榜单接口明确返回 total/pn/rn；缺失或自相矛盾时失败，不能当成空榜覆盖缓存。
        val failure = "听书榜单分页信息无效，请重试"
        val total = catalogInt(data, "total", failure)
        check(catalogInt(data, "pn", failure) == requestedPage) { "听书榜单返回页码不一致，请重试" }
        val pageSize = catalogInt(data, "rn", failure)
        check(pageSize in 1..PAGE_SIZE_RANK) { failure }
        val offset = (requestedPage.toLong() - 1) * pageSize
        val expectedCount = (total.toLong() - offset).coerceIn(0L, pageSize.toLong()).toInt()
        check(rows.length() == expectedCount) { "听书榜单内容数量不一致，请重试" }

        val items = mutableListOf<OnlinePlaylist>()
        val seen = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val item = rankItem(rows.optJSONObject(i) ?: continue) ?: continue
            if (!seen.add(item.id)) continue
            items += item
        }
        return BookPage(items, hasMore = offset + rows.length() < total, total = total)
    }

    private fun rankItem(row: JSONObject): OnlinePlaylist? {
        val rid = row.optString("id").ifBlank { row.optString("albumid") }
        val title = clean(row.optString("name"))
        if (rid.isBlank() || title.isBlank()) return null
        val total = row.optInt("musicnum", 0)
        val playCount = row.optLong("listencnt", 0)
        return OnlinePlaylist.from(
            albumRaw(
                rid = rid,
                name = title,
                cover = normalizeImage(row.optString("pic")),
                author = clean(row.optString("artist")),
                total = total,
                playCount = playCount,
                description = clean(optText(row, "desc", "description", "subtitle"))
                    .ifBlank { clean(row.optJSONObject("data")?.let { optText(it, "desc", "description") }.orEmpty()) },
            ),
        )
    }

    // ---------- 小说书库（独立分类目录，不以榜单或搜索结果拼接） ----------

    suspend fun libraryCategories(): List<BookTag> = libraryCategoriesFromResponse(get(
        "$LIBRARY_API/classify?categoryId=2&appType=1&loginUid=0&loginSid=0", ::JSONObject,
    ))

    suspend fun librarySorts(classifyId: String): List<BookTag> = librarySortsFromResponse(get(
        "$LIBRARY_API/list?categoryId=2&classifyId=${urlencode(classifyId)}&appType=1&loginUid=0&loginSid=0", ::JSONObject,
    ))

    suspend fun libraryBooks(classifyId: String, sortId: String, page: Int): BookPage =
        libraryPageFromResponse(get(libraryBooksUrl(classifyId, sortId, page), ::JSONObject), requestedPage = page)

    internal fun libraryBooksUrl(classifyId: String, sortId: String, page: Int): String {
        require(page > 0) { "小说书库页码无效" }
        return "$LIBRARY_API/albums?categoryId=2&classifyId=${urlencode(classifyId)}&filterType=" +
            "&sortType=${urlencode(sortId)}&rn=$PAGE_SIZE_LIBRARY&pn=$page&appType=1&loginUid=0&loginSid=0"
    }

    private fun libraryResponse(response: JSONObject?): JSONObject {
        checkNotNull(response) { "小说书库读取失败，请重试" }
        check(response.optInt("code", -1) == 200) { "小说书库响应失败，请重试" }
        return response
    }

    internal fun libraryCategoriesFromResponse(response: JSONObject?): List<BookTag> {
        val failure = "小说书库题材数据无效，请重试"
        val rows = checkNotNull(libraryResponse(response).optJSONArray("data")) { failure }
        val tags = mutableListOf(BookTag("0", "全部")) // 官方分类页使用 0 请求完整小说目录。
        val seen = mutableSetOf("0")
        for (i in 0 until rows.length()) {
            val row = checkNotNull(rows.optJSONObject(i)) { failure }
            val id = catalogInt(row, "id", failure).toString()
            val name = clean(row.opt("name") as? String ?: "")
            check(name.isNotBlank()) { failure }
            if (seen.add(id)) tags += BookTag(id, name)
        }
        check(tags.size > 1) { failure }
        return tags
    }

    internal fun librarySortsFromResponse(response: JSONObject?): List<BookTag> {
        val failure = "小说书库排序数据无效，请重试"
        val rows = checkNotNull(libraryResponse(response).optJSONObject("data")?.optJSONArray("sortFilter")) { failure }
        val tags = mutableListOf<BookTag>()
        val seen = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = checkNotNull(rows.optJSONObject(i)) { failure }
            val id = (row.opt("tag") as? String)?.trim().orEmpty()
            val name = clean(row.opt("name") as? String ?: "")
            check(id.isNotBlank() && name.isNotBlank()) { failure }
            if (seen.add(id)) tags += BookTag(id, name)
        }
        check(tags.isNotEmpty()) { failure }
        return tags
    }

    internal fun libraryPageFromResponse(response: JSONObject?, requestedPage: Int): BookPage {
        require(requestedPage > 0) { "小说书库页码无效" }
        val failure = "小说书库分页信息无效，请重试"
        val data = checkNotNull(libraryResponse(response).optJSONObject("data")) { failure }
        val rows = checkNotNull(data.optJSONArray("data")) { failure }
        val total = catalogInt(data, "total", failure)
        // 书库不回显 pn/rn，使用实际请求页和官方规定的每页 20 条校验完整性。
        val offset = (requestedPage.toLong() - 1) * PAGE_SIZE_LIBRARY
        val expectedCount = (total.toLong() - offset).coerceIn(0L, PAGE_SIZE_LIBRARY.toLong()).toInt()
        check(rows.length() == expectedCount) { "小说书库内容数量不一致，请重试" }
        val items = mutableListOf<OnlinePlaylist>()
        val seen = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val rid = optText(row, "albumId").toLongOrNull()?.takeIf { it > 0L }?.toString() ?: continue
            val name = clean(row.opt("albumName") as? String ?: "")
            if (name.isBlank() || !seen.add(rid)) continue
            OnlinePlaylist.from(albumRaw(
                rid = rid,
                name = name,
                cover = normalizeImage(optText(row, "coverImg")),
                author = clean(optText(row, "artistName")),
                total = optLong(row, "songTotal").coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                playCount = optLong(row, "playCnt"),
                description = clean(optText(row, "title")),
            ))?.let(items::add)
        }
        return BookPage(items, hasMore = offset + rows.length() < total, total = total)
    }

    // ---------- 专区橱窗 ----------

    internal fun completeHomeSections(sections: List<BookSection>): Boolean =
        BookShelfTitles.all { title -> sections.any { it.title == title && it.items.isNotEmpty() } }

    internal suspend fun homeSections(
        context: Context,
        refresh: Boolean = false,
        onCached: suspend (List<BookSection>) -> Unit = {},
        fetch: suspend () -> List<BookSection> = ::fetchHomeSections,
    ): List<BookSection> {
        val token = checkNotNull(OnlineCache.capturePageSnapshot(HOME_SECTIONS_KEY))
        if (OnlineCache.peek<List<BookSection>>(HOME_SECTIONS_KEY) == null) {
            OnlineCache.hydrateBookSections(context, token)
        }
        OnlineCache.peek<List<BookSection>>(HOME_SECTIONS_KEY)?.let { onCached(it) }
        if (!OnlineCache.isPageSnapshotCurrent(token, HOME_SECTIONS_KEY)) return emptyList()
        return OnlineCache.refresh(
            HOME_SECTIONS_KEY,
            HOME_SECTIONS_TTL_MS,
            acceptCached = { !refresh },
            cancelWhenUnobserved = true,
            // 缺栏时只让页面局部更新，避免残缺响应覆盖完整目录并续期 12 小时。
            cacheResult = ::completeHomeSections,
            onStored = { sections, writtenAt -> OnlineCache.persistBookSections(context, sections, token, writtenAt) },
            load = fetch,
        )
    }

    private suspend fun fetchHomeSections(): List<BookSection> {
        val url = "https://mobileinterfaces.kuwo.cn/er.s?type=get_pc_qz_data&f=web" +
            "&id=$CHANNEL_SECTIONS_ID&prod=pc&ver=1"
        return homeSectionsFromResponse(get(url, ::JSONArray))
    }

    internal fun homeSectionsFromResponse(rows: JSONArray?): List<BookSection> {
        if (rows == null) return emptyList()
        val sections = linkedMapOf<String, LinkedHashMap<String, OnlinePlaylist>>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val title = clean(row.opt("label") as? String ?: continue)
            val items = row.optJSONArray("list") ?: continue
            if (title.isBlank() || (title !in sections && sections.size >= HOME_SECTION_LIMIT)) continue
            // 同一作品可以属于多个栏目。重复栏目按原顺序合并，去重仅在栏目内部进行。
            val sectionItems = sections[title] ?: linkedMapOf()
            for (j in 0 until items.length()) {
                if (sectionItems.size >= HOME_SECTION_ITEM_LIMIT) break
                val item = sectionItem(items.optJSONObject(j) ?: continue) ?: continue
                sectionItems.putIfAbsent(item.id, item)
            }
            if (sectionItems.isNotEmpty()) sections[title] = sectionItems
        }
        return sections.entries.mapIndexed { index, (title, items) ->
            BookSection("book_${CHANNEL_SECTIONS_ID}_${index + 1}", title, items.values.toList())
        }
    }

    private fun sectionItem(row: JSONObject): OnlinePlaylist? {
        // digest=13 才是有声专辑，其它类型没有稳定详情接口，直接跳过
        if (row.optString("digest") != "13") return null
        val rid = optText(row, "id", "albumid").trim().toLongOrNull()?.takeIf { it > 0L }?.toString() ?: return null
        val title = clean(row.opt("name") as? String ?: return null)
        if (title.isBlank()) return null
        return OnlinePlaylist.from(
            albumRaw(
                rid = rid,
                name = title,
                cover = normalizeImage(row.optString("img")),
                author = clean(row.optString("artist")),
                total = row.optInt("musicnum", 0),
                playCount = row.optLong("listencnt", 0),
                description = clean(optText(row, "desc", "description")),
            ),
        )
    }

    // ---------- 听书搜索 ----------

    suspend fun search(keyword: String, page: Int): BookPage {
        val url = "https://search.kuwo.cn/r.s?all=${urlencode(keyword)}&ft=album" +
            "&pn=${page - 1}&rn=$PAGE_SIZE_SEARCH&rformat=json&encoding=utf8&client=kt&mobi=1&newver=1" +
            "&show_series_listen=1"
        return searchPageFromResponse(checkNotNull(get(url, ::JSONObject)) { "听书作品加载失败，请检查网络后重试" })
    }

    /** 解析公开专辑搜索响应；空 albumlist 是合法零结果，缺失/错误结构则显式失败。 */
    internal fun searchPageFromResponse(response: JSONObject): BookPage {
        val rows = response.optJSONArray("albumlist")
            ?: throw IllegalStateException("酷我听书搜索响应缺少 albumlist 数组")
        val items = mutableListOf<OnlinePlaylist>()
        val seen = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val rid = optText(row, "albumid", "id")
            val title = clean(optText(row, "name", "title"))
            if (rid.isBlank() || title.isBlank() || !seen.add(rid)) continue
            val cover = normalizeImage(
                optText(row, "hts_img", "img", "pic"),
                base = "https://img1.kuwo.cn/star/albumcover/",
            )
            items += OnlinePlaylist.from(
                albumRaw(
                    rid = rid,
                    name = title,
                    cover = cover,
                    author = clean(optText(row, "artist")),
                    total = optText(row, "musiccnt", "songnum").toIntOrNull() ?: 0,
                    playCount = optLong(row, "listencnt", "playCnt", "play_count"),
                    description = clean(optText(row, "albuminfo", "info", "desc", "description")),
                ),
            )!!
        }
        return BookPage(items, rows.length() >= PAGE_SIZE_SEARCH)
    }

    /**
     * 按作者/主播入口查听书专辑：只复用专辑搜索，不把单曲或章节搜索结果混入专辑卡片。
     * 搜索页是本方法的游标；过滤后即使当前页为空，也必须保留原搜索页的 hasMore。
     */
    suspend fun authorAlbums(author: String, page: Int): BookPage {
        val requestedAuthor = author.trim()
        if (requestedAuthor.isBlank() || page < 1) return BookPage(emptyList(), false)
        return filterAuthorAlbums(requestedAuthor, search(requestedAuthor, page))
    }

    /** 仅过滤当前搜索页，不为凑满一页继续扫描，保持 search 的分页游标语义。 */
    internal fun filterAuthorAlbums(author: String, page: BookPage): BookPage {
        if (author.isBlank()) return BookPage(emptyList(), false)
        return page.copy(items = page.items.filter { authorMatches(author, it.author) })
    }

    /**
     * 作者字段是多人列表时按完整姓名段匹配，避免 contains 把“张三”误匹配到“张三丰”。
     * 分隔规则与公开目录元数据链路保持一致。
     */
    internal fun authorMatches(requested: String, listed: String): Boolean {
        val requestedNames = splitAuthorNames(requested)
            .map(::authorNameKey)
            .filter(String::isNotBlank)
        if (requestedNames.isEmpty()) return false
        return splitAuthorNames(listed)
            .map(::authorNameKey)
            .any { it in requestedNames }
    }

    private fun splitAuthorNames(value: String): List<String> =
        value.split('、', '/', ',', '，', '&').map(String::trim)

    private fun authorNameKey(value: String): String = value.trim().lowercase(Locale.ROOT)

    // ---------- 有声专辑章节 ----------

    suspend fun album(albumRef: String, page: Int): BookChapters {
        val rid = canonicalBookId("kw", albumRef).orEmpty()
        require(rid.isNotBlank() && page > 0) { "听书目录请求无效" }
        val url = "https://wapi.kuwo.cn/api/www/album/albumInfo" +
            "?albumId=${urlencode(rid)}&pn=$page&rn=$BOOK_CATALOG_PAGE_SIZE&httpsStatus=1"
        return KwBookAvailability.load(rid) { albumPageFromResponse(rid, page, get(url, ::JSONObject)) }
    }

    internal fun albumPageFromResponse(albumId: String, page: Int, response: JSONObject?): BookChapters {
        checkNotNull(response) { "听书目录读取失败，请重试" }
        // 不能用缺省 -1 作下架依据。版权受限的响应仍可能带有完整的 musicList。
        val code = response.optString("code")
        val message = (response.opt("msg") as? String)?.trim()
        val missing = code == "-1" && message == "没有此专辑"
        val restricted = code == "2001" && message != null && "版权" in message && "仅限" in message && "酷我" in message
        if (missing || restricted) {
            val returnedId = response.optJSONObject("data")?.let { optText(it, "albumid", "albumId") }.orEmpty()
            check(returnedId.isBlank() || returnedId == albumId) { "听书目录与所选专辑不一致，请重试" }
            // 越过末页也会返回“没有此专辑”，需先由第一页确认整本是否仍可用。
            if (missing && page > 1) throw KwBookPageUnavailableException()
            throw KwBookUnavailableException(restricted)
        }
        check(response.optInt("code", -1) == 200) {
            clean(response.opt("msg") as? String ?: "")
                .replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), " ").trim().take(160)
                .ifBlank { "听书目录响应失败，请重试" }
        }
        val data = checkNotNull(response.optJSONObject("data")) { "听书目录响应不完整，请重试" }
        val actualId = optText(data, "albumid", "albumId").substringBefore(".")
        check(actualId.isBlank() || actualId == albumId) { "听书目录与所选专辑不一致，请重试" }
        val albumTitle = clean(optText(data, "album"))
        val metadata = bookMetadataFromDetail(data)
        val rows = checkNotNull(data.optJSONArray("musicList")) { "听书目录响应不完整，请重试" }
        check(rows.length() <= BOOK_CATALOG_PAGE_SIZE) { "听书目录分页信息无效，请重试" }
        check(rows.length() > 0 || metadata.total <= 0 || (page.toLong() - 1) * BOOK_CATALOG_PAGE_SIZE >= metadata.total) {
            "听书目录当前页缺少章节，请重试"
        }
        // 章节接口的行有时不带 albumid：用已校验的专辑 id 兜底，保证播放页“出自专辑”能复用章节顺序
        val resolvedAlbumId = actualId.ifBlank { albumId }
        val items = mutableListOf<OnlineSong>()
        val seen = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val song = chapter(rows.optJSONObject(i) ?: continue, albumTitle, resolvedAlbumId, metadata) ?: continue
            if (!seen.add(song.audioUid)) continue
            song.raw.put("bookOrdinal", (page - 1) * BOOK_CATALOG_PAGE_SIZE + i + 1)
            items += song
        }
        check(rows.length() == 0 || items.isNotEmpty()) { "听书目录章节数据无效，请重试" }
        val hasMore = bookPageHasMore(page, metadata.total, rows.length())
        items.forEachIndexed { index, song ->
            song.raw.put("bookPage", page)
                .put("bookPageEnd", index == items.lastIndex)
                .put("bookHasMore", hasMore)
        }
        return BookChapters(items, hasMore, metadata, page)
    }

    internal fun bookMetadataFromDetail(data: JSONObject): BookMetadata = BookMetadata(
        description = clean(optText(data, "albuminfo", "info", "desc", "description")),
        playCount = optLong(data, "playCnt", "listencnt", "play_count", "playCount"),
        total = optLong(data, "total", "musicnum", "songnum")
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        author = clean(optText(data, "artist", "author", "singer")),
        artwork = normalizeImage(optText(data, "pic", "img", "albumpic")).takeIf { it.isNotBlank() },
        releaseDate = clean(optText(data, "releaseDate", "publish", "publishTime")),
        language = clean(optText(data, "lang", "language")),
        completed = BookChapterCache.explicitCompletion(clean(optText(data, "album"))),
    )

    internal fun chapter(row: JSONObject, albumTitle: String, albumId: String, metadata: BookMetadata): OnlineSong? {
        var rid = row.optString("rid")
        if (rid.isBlank()) {
            rid = optText(row, "musicrid", "musicrId", "MUSICRID").removePrefix("MUSIC_")
        }
        if (rid.isBlank()) return null
        val name = clean(optText(row, "name", "songName"))
        if (name.isBlank()) return null
        val duration = row.optInt("duration", 0).coerceIn(0, 24 * 60 * 60)
        val interval = "%02d:%02d".format(duration / 60, duration % 60)
        val raw = JSONObject()
            .put("source", "kw")
            .put("songmid", rid)
            .put("rid", rid)
            .put("musicId", rid)
            .put("MUSICRID", "MUSIC_$rid")
            .put("musicrid", "MUSIC_$rid")
            .put("name", name)
            .put("singer", clean(optText(row, "artist")).ifBlank { metadata.author })
            .put("albumName", albumTitle.ifBlank { clean(optText(row, "album")) })
            .put("albumId", optText(row, "albumid", "albumId").ifBlank { albumId })
            .put("duration", duration)
            .put("interval", interval)
            .put("isBookChapter", true)
            .put("description", metadata.description)
            .put("play_count", if (metadata.playCount > 0) formatCount(metadata.playCount) else "")
            // 目录未提供可靠音质清单；音源脚本回传实际格式与档位
            .put("types", org.json.JSONArray().put(JSONObject().put("type", "128k")))
            .put("_types", JSONObject().put("128k", JSONObject()))
            .put("img", normalizeImage(optText(row, "pic", "albumpic")))
        if (metadata.total > 0) raw.put("bookTotal", metadata.total)
        return OnlineSong.from(raw)
    }
}
