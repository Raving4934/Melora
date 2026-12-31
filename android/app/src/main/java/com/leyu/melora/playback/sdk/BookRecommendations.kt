package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.BookAlbumRef
import com.leyu.melora.playback.BookResumePoint
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bookAlbumProgressPercent
import com.leyu.melora.playback.bookAlbumRef

/** 发现页只按可确认的听书行为和平台栏目排序。 */
internal class BookRecommendations(
    recents: List<OnlineSong> = UserLibrary.recents.value,
    shelves: List<OnlinePlaylist> = UserLibrary.favoritePlaylists.value,
    favorites: List<OnlineSong> = UserLibrary.favorites.value,
    recentBooks: List<UserLibrary.RecentContainer> = UserLibrary.recentContainers.value,
    readProgress: (String, String) -> BookResumePoint? = { _, _ -> null },
) {
    private data class Book(val album: BookAlbumRef?, val title: String) {
        val work = bookWorkKey(title)
        val key = album ?: work
    }

    private data class Interest(val book: Book, val credit: String, val weight: Int)
    private data class Candidate(val item: OnlinePlaylist, val album: BookAlbumRef, val work: String)

    private val knownAlbums: Set<BookAlbumRef>
    private val knownWorks: Set<String>
    private val preferredAlbums: Set<BookAlbumRef>
    private val preferredWorks: Set<String>
    private val creditScores: Map<String, Int>
    val seeds: List<String>

    init {
        val collected = shelves.asSequence().filter(OnlinePlaylist::isBookAlbum)
            .map { Interest(Book(bookAlbumRef(it.source, it.id), it.name), it.author, 5) }.toList() +
            favorites.asSequence().filter(OnlineSong::isBookChapter)
                .map { Interest(Book(it.bookAlbumRef(), it.albumName), it.singer, 3) }.toList()
        val byBook = recents.asSequence().filter(OnlineSong::isBookChapter).distinctBy(OnlineSong::uid)
            .groupBy { Book(it.bookAlbumRef(), it.albumName).key }
        val history = (byBook.values.map { chapters ->
            val chapter = chapters.first()
            Interest(Book(chapter.bookAlbumRef(), chapter.albumName), chapter.singer, 0)
        } + recentBooks.asSequence().filter { it.kind == "book" }.map {
            Interest(Book(bookAlbumRef(it.source, it.id), it.name), it.artist, 0)
        }).distinctBy { it.book.key }
        val interests = collected + history.mapIndexed { index, item ->
            val resume = if (index < PROGRESS_LIMIT) item.book.album?.let { readProgress(it.source, it.id) } else null
            val weight = when {
                // 直接点开靠后章节不能视为听完此前章节。
                resume != null && (resume.completed || resume.positionMs >= TWO_MINUTES_MS) ->
                    if ((bookAlbumProgressPercent(resume) ?: 0) >= 30) 4 else 2
                (byBook[item.book.key]?.size ?: 0) >= 2 -> 1
                else -> 0
            }
            item.copy(credit = item.credit.ifBlank { resume?.song?.singer.orEmpty() }, weight = weight)
        }
        knownAlbums = interests.mapNotNullTo(hashSetOf()) { it.book.album }
        knownWorks = interests.mapNotNullTo(hashSetOf()) { it.book.work.takeIf(String::isNotEmpty) }
        val preferred = interests.filter { it.weight > 0 }
            .sortedByDescending(Interest::weight).distinctBy { it.book.work.ifBlank { it.book.album?.queueId.orEmpty() } }
        preferredAlbums = preferred.mapNotNullTo(hashSetOf()) { it.book.album }
        preferredWorks = preferred.mapNotNullTo(hashSetOf()) { it.book.work.takeIf(String::isNotEmpty) }

        val names = linkedMapOf<String, String>()
        val scores = linkedMapOf<String, Int>()
        for ((_, credit, weight) in preferred) {
            for (name in bookCredits(credit).distinctBy(SourceResolver::recordingTextKey)) {
                val key = SourceResolver.recordingTextKey(name)
                names.putIfAbsent(key, name)
                scores[key] = (scores[key] ?: 0) + weight
            }
        }
        creditScores = scores
        seeds = scores.keys.sortedByDescending { scores.getValue(it) }.map(names::getValue)
            .ifEmpty { preferred.map { it.book.title.trim() }.filter(String::isNotEmpty).distinct() }
            .take(2)
    }

    fun select(
        searches: List<List<OnlinePlaylist>>,
        ranked: List<OnlinePlaylist>,
        sections: List<List<OnlinePlaylist>>,
        seen: Set<String>,
        limit: Int,
    ): List<OnlinePlaylist> {
        if (limit <= 0) return emptyList()

        fun identify(item: OnlinePlaylist): Book = Book(bookAlbumRef(item.source, item.id), item.name)
        fun available(items: List<OnlinePlaylist>) = items.mapNotNull { item ->
            if (!item.isBookAlbum) return@mapNotNull null
            val book = identify(item)
            val album = book.album ?: return@mapNotNull null
            if (album in knownAlbums || book.work in knownWorks) null else Candidate(item, album, book.work)
        }
        fun roundRobin(groups: List<List<Candidate>>) =
            roundRobinDistinct(groups, groups.sumOf { it.size }) { it.work.ifBlank { it.album.queueId } }

        // 只根据用户确实喜欢的作品所在栏目推荐同栏作品。
        val (related, exploration) = sections.partition { items ->
            items.any { item ->
                val book = identify(item)
                item.isBookAlbum && (book.album in preferredAlbums || book.work in preferredWorks)
            }
        }
        val searchGroups = searches.map { items ->
            val candidates = available(items)
            if (creditScores.isEmpty()) candidates else candidates.mapNotNull { candidate ->
                val score = bookCredits(candidate.item.author).maxOfOrNull {
                    creditScores[SourceResolver.recordingTextKey(it)] ?: 0
                } ?: 0
                if (score == 0) null else candidate to score
            }.sortedByDescending { it.second }.map { it.first }
        }
        val pools = listOf(related.map(::available), listOf(available(ranked)), searchGroups, exploration.map(::available))
        val exposed = pools.asSequence().flatten().flatten().filter { it.item.id in seen }.toList()
        val exposedAlbums = exposed.mapTo(hashSetOf(), Candidate::album)
        val exposedWorks = exposed.mapNotNullTo(hashSetOf()) { it.work.takeIf(String::isNotEmpty) }

        val albums = hashSetOf<BookAlbumRef>()
        val works = hashSetOf<String>()
        return buildList {
            for (previouslySeen in listOf(false, true)) {
                val (sameSection, hot, search, discover) = pools.map { groups ->
                    roundRobin(groups.map { group ->
                        group.filter { (it.album in exposedAlbums || it.work in exposedWorks) == previouslySeen }
                    }).iterator()
                }
                // 同栏两位，搜索两位，热榜与探索各一位。缺项继续从现有候选补齐。
                val order = listOf(sameSection, hot, search, sameSection, discover, search)
                do {
                    val count = size
                    for (candidates in order) {
                        while (candidates.hasNext()) {
                            val (item, album, work) = candidates.next()
                            if (album in albums || work.isNotEmpty() && work in works) continue
                            albums += album
                            works += work
                            add(item)
                            if (size == limit) return@buildList
                            break
                        }
                    }
                } while (size > count)
            }
        }
    }

    private companion object {
        const val PROGRESS_LIMIT = 10
        const val TWO_MINUTES_MS = 120_000L
        val version = """(?:多人有声剧|有声小说|有声剧|广播剧|多人版|完整版|精品版|演播版|典藏版|完结版|已完结|全本)"""
        val suffix = Regex("""(?:\s*[·|｜:：—-]\s*$version|\s*[(（【\[]\s*$version\s*[)）】\]])+$""")
        val role = Regex("""\s*[(（【\[]\s*(?:作者|主播|演播)\s*[)）】\]]$""")

        fun bookWorkKey(title: String): String = SourceResolver.recordingTextKey(title.trim().replace(suffix, ""))

        fun bookCredits(credit: String): List<String> = SourceResolver.splitArtists(credit)
            .map { it.trim().replace(role, "") }
            .filter {
                val key = SourceResolver.recordingTextKey(it)
                key.isNotEmpty() && key !in SourceResolver.unknownArtists && key !in setOf("未知作者", "未知主播")
            }
    }
}
