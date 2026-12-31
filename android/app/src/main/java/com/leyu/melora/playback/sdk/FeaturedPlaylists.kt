package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.PlatformSource
import java.time.LocalDate
import kotlin.math.ln
import org.json.JSONArray

private const val BATCH = Recommender.CARD_LIMIT * 4
internal val OnlinePlaylist.featuredId get() = "$source:$id"

internal data class FeaturedQuery(
    val source: String,
    val keyword: String = "",
    val page: Int = 1,
    val total: Int = 0,
) {
    // 目录与搜索都以服务端原始页推进。咪咕推荐流没有可靠总数，重复整页时停止。
    fun advance(result: PlaylistPage, newIds: Int): FeaturedQuery? {
        if (result.page != page || result.rawCount <= 0 || result.hasMore == false) return null
        if (newIds == 0 && result.list.isNotEmpty()) return null
        val known = result.total.takeIf { it > 0 } ?: total
        val size = result.pageSize.takeIf { it > 0 } ?: PLAYLIST_SEARCH_PAGE_SIZE
        // 有的平台将整批推荐当作一页重复下发，只轮换其中少数内容。
        if (page > 1 && result.list.size > size && newIds < size) return null
        if (result.hasMore == null && (if (known > 0) page.toLong() * size >= known else result.rawCount < size)) return null
        return copy(page = page + 1, total = known)
    }
}

internal data class FeaturedPlaylistsSnapshot(
    val items: List<OnlinePlaylist>,
    val page: Int,
    val hasMore: Boolean,
    val reserve: List<OnlinePlaylist> = emptyList(),
    val queries: List<FeaturedQuery> = emptyList(),
    val day: Long = LocalDate.now().toEpochDay(),
) {
    fun without(hidden: Set<String>): FeaturedPlaylistsSnapshot {
        if (hidden.isEmpty()) return this
        val pool = (items + reserve).filterNot { it.featuredId in hidden }
        if (pool.size == items.size + reserve.size) return this
        return window(pool, items.size, page)
    }

    private fun window(pool: List<OnlinePlaylist>, count: Int = BATCH, number: Int = 1) =
        copy(items = pool.take(count), reserve = pool.drop(count), page = number,
            hasMore = pool.size > count || queries.isNotEmpty())

    fun nextWindow() = window(items + reserve, items.size + BATCH, page + 1)

    fun rotate(): FeaturedPlaylistsSnapshot {
        val pool = items + reserve
        val split = minOf(BATCH, (pool.size - Recommender.CARD_LIMIT).coerceAtLeast(1))
        return window(pool.drop(split) + pool.take(split))
    }
}

// 磁盘只存首批，续页的候选和各平台游标随首批一起恢复。
internal val featuredPlaylistsCodec = PageCodec<FeaturedPlaylistsSnapshot>(
    "featured_playlists",
    { snapshot ->
        require(snapshot.page == 1 && snapshot.items.isNotEmpty())
        playlistListCodec.encode(snapshot.items + snapshot.reserve)
            .put("size", snapshot.items.size).put("day", snapshot.day)
            .put("queries", JSONArray().apply {
                for (q in snapshot.queries) put(JSONArray(listOf(q.source, q.keyword, q.page, q.total)))
            })
    },
    decode@{ json ->
        val pool = playlistListCodec.decode(json) ?: return@decode null
        val size = json.optInt("size")
        if (size !in 1..minOf(BATCH, pool.size) || pool.any { it.isBookAlbum || it.source !in PlatformSource.musicIds }) return@decode null
        val rows = json.optJSONArray("queries") ?: return@decode null
        if (rows.length() > 6) return@decode null
        val queries = List(rows.length()) { i ->
            val row = rows.optJSONArray(i) ?: return@decode null
            val source = row.optString(0)
            val page = row.optInt(2)
            // 部分平台首页暂时失败时，保留第 1 页供下一次加载重试。
            if (source !in PlatformSource.musicIds || page !in 1 until Int.MAX_VALUE) return@decode null
            FeaturedQuery(source, row.optString(1), page, row.optInt(3))
        }
        FeaturedPlaylistsSnapshot(pool.take(size), 1, size < pool.size || queries.isNotEmpty(),
            pool.drop(size), queries, json.optLong("day"))
    },
)

/** 只外发已知歌手和公开主题词；自建歌单原名、历史搜索和收听分数只在本机使用。 */
internal class PlaylistInterests(
    val artists: List<String>,
    val recent: List<String>,
    titles: List<String>,
    searches: List<String>,
) {
    private val themes = titles.flatMap { theme.findAll(it).map { hit -> hit.value.lowercase() }.distinct() }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    private val themeKeys = themes.associateWith(SourceResolver::recordingTextKey)
    private val localSearch = searches.take(3).map(SourceResolver::recordingTextKey).filter { it.length > 1 }
    private val artistNames = (artists + recent).distinct().associateWith(SourceResolver::recordingTextKey)

    fun queries(day: Long): List<FeaturedQuery> {
        val sources = PlatformSource.musicIds
        fun source(index: Int) = sources[Math.floorMod(day + index, sources.size.toLong()).toInt()]
        val keywords = listOfNotNull(artists.firstOrNull(), recent.firstOrNull { it !in artists.take(1) },
            themes.firstOrNull(), artists.getOrNull(1), themes.getOrNull(1)).distinct().take(3)
        return keywords.mapIndexed { i, term -> FeaturedQuery(source(i), term) } +
            List(3) { FeaturedQuery(source(keywords.size + it)) }
    }

    private data class Pool(val source: String, val topic: String, val group: Int)
    private data class Choice(val item: OnlinePlaylist, val score: Double)

    fun rank(
        groups: List<Pair<FeaturedQuery, List<OnlinePlaylist>>>,
        excluded: Set<String>,
        previous: List<OnlinePlaylist>,
        seen: Set<String>,
    ): List<OnlinePlaylist> {
        val keys = previous.mapTo(hashSetOf()) { it.featuredId }
        val titles = previous.mapTo(hashSetOf()) { titleKey(it.name) }
        val choices = linkedMapOf<Pool, MutableList<Choice>>()
        for ((query, items) in groups) {
            for ((index, item) in items.withIndex()) {
                if (item.isBookAlbum || item.source != query.source || item.featuredId in excluded) continue
                val title = titleKey(item.name)
                if (title.isBlank() || !keys.add(item.featuredId) || !titles.add(title)) continue
                val artist = artistNames.entries.firstOrNull { it.value.isNotBlank() && it.value in title }?.key
                val topic = artist ?: query.keyword.ifBlank { themeKeys.entries.firstOrNull { it.value in title }?.key.orEmpty() }
                val group = when {
                    topic in recent && topic != artists.firstOrNull() -> 1
                    topic in artists -> 0
                    topic.isNotBlank() -> 2
                    else -> 3
                }
                val score = 5.0 / (index + 1) + ln(1.0 + item.playNum.coerceIn(0, 10_000_000)) / 8 +
                    (if (item.img != null) 1 else 0) + (if (localSearch.any { it in title }) 2 else 0) -
                    (if (item.featuredId in seen) 15 else 0)
                choices.getOrPut(Pool(query.source, topic, group)) { mutableListOf() } += Choice(item, score)
            }
        }
        // 每六张重置配额，优先轮换兴趣、主题和平台，候选不足时放宽而非留白。
        // 同组的多样性扣分相同，每轮只需比较组内最高分。
        val queues = choices.mapValues { ArrayDeque(it.value.sortedByDescending(Choice::score)) }.toMutableMap()
        val result = mutableListOf<OnlinePlaylist>()
        val sources = mutableMapOf<String, Int>()
        val topics = mutableSetOf<String>()
        val slots = intArrayOf(0, 1, 2, 3, 0, 3)
        while (queues.isNotEmpty()) {
            val slot = (previous.size + result.size) % slots.size
            if (slot == 0) { sources.clear(); topics.clear() }
            val (best, queue) = queues.maxBy { (pool, candidates) ->
                val count = sources[pool.source] ?: 0
                candidates.first().score + (if (slots[slot] == pool.group) 8 else 0) -
                    (if (pool.topic in topics) 30 else 0) - (if (count >= 2) 20 else count * 2)
            }
            result += queue.removeFirst().item
            if (queue.isEmpty()) queues.remove(best)
            if (best.topic.isNotBlank()) topics += best.topic
            sources[best.source] = (sources[best.source] ?: 0) + 1
        }
        return result
    }

    private companion object {
        val theme = Regex("华语|粤语|国语|欧美|日语|韩语|摇滚|流行|民谣|古典|爵士|说唱|电音|轻音乐|纯音乐|乡村|古风|国风|独立音乐|R&B|嘻哈|蓝调|怀旧|经典老歌|[7890]0年代|深夜|睡前|通勤|开车|运动|学习|治愈|放松", RegexOption.IGNORE_CASE)
        val edition = Regex("""(?:(?:(?:第\s*)?\d+\s*[期辑集]|vol\.?\s*\d+|完整版|精选集|合集|歌单)\s*)+$""", RegexOption.IGNORE_CASE)
        fun titleKey(name: String) = SourceResolver.recordingTextKey(name.trim().replace(edition, ""))
            .ifBlank { SourceResolver.recordingTextKey(name) }
    }
}
