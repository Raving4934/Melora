package com.leyu.melora.playback.sdk

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class PlaylistImportProgress(val page: Int, val loaded: Int, val total: Int?)

internal data class PlaylistImportResult(
    val platform: String,
    val name: String,
    val cover: String?,
    val songs: List<OnlineSong>,
    val reportedTotal: Int?,
    val duplicates: Int,
    val membershipComplete: Boolean,
    val importSource: PlaylistImportLink? = null,
    val memberUids: List<String> = songs.map { it.uid },
    val unavailableCount: Int = 0,
    val readWarnings: List<String> = emptyList(),
    /** 原始分页已读全，已识别成员的顺序可用；允许存在身份未知的占位项。 */
    val memberOrderComplete: Boolean = false,
) {
    /** 仅供展示；能否推断源删除由 membershipComplete 决定。 */
    val warning: String? get() = (readWarnings + listOfNotNull(
        "有 $unavailableCount 条歌曲信息不可用，未包含在读取结果中。".takeIf { unavailableCount > 0 },
    )).distinct().takeIf { it.isNotEmpty() }?.joinToString("\n")
}

/** 只读取元数据，确认保存前不创建歌单，不解析播放地址。 */
internal object PlaylistImporter {
    internal const val MAX_SONGS = 10_000
    private const val MAX_PAGES = 500

    suspend fun load(
        context: Context,
        text: String,
        onProgress: (PlaylistImportProgress) -> Unit,
    ): PlaylistImportResult = withContext(Dispatchers.IO) {
        val link = PlaylistImportLink.parse(text)
        read(link, onProgress) { page ->
            OnlineRepository.playlistSongs(context, link.source, link.value, page, background = true)
        }
    }

    internal suspend fun read(
        link: PlaylistImportLink,
        onProgress: (PlaylistImportProgress) -> Unit = {},
        fetch: suspend (Int) -> SongPage,
    ): PlaylistImportResult {
        val songs = linkedMapOf<String, OnlineSong>()
        val members = linkedSetOf<String>()
        var name: String? = null
        var cover: String? = null
        var total = 0
        var received = 0
        var unavailable = 0
        var duplicates = 0
        var membershipComplete = true
        var memberOrderComplete = true
        val readWarnings = linkedSetOf<String>()
        fun incomplete(reason: String, preserveMemberOrder: Boolean = false) {
            membershipComplete = false
            if (!preserveMemberOrder) memberOrderComplete = false
            readWarnings += reason
        }
        var pagination: Triple<Int, Int, Int>? = null
        for (page in 1..MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            onProgress(PlaylistImportProgress(page, songs.size, total.takeIf { it > 0 }))
            val result = try {
                fetch(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (members.isEmpty()) throw error
                incomplete("第 ${page} 页读取失败，尚未获取完整歌单。${error.message.orEmpty().take(120)}")
                break
            }
            currentCoroutineContext().ensureActive()
            val metadata = Triple(result.total, result.allPage, result.pageSize)
            if (pagination != null && pagination != metadata) {
                incomplete("平台分页的 total/allPage/pageSize 在读取期间发生变化，尚未确认完整歌单。")
            }
            pagination = pagination ?: metadata
            if (result.page != page || result.total < 0 || result.allPage < 0 || result.pageSize <= 0 ||
                result.rawCount < 0 || result.rawCount > result.pageSize ||
                (result.allPage > 0 && result.allPage < page)) {
                incomplete("平台返回的分页元数据矛盾，尚未确认完整歌单。")
            }
            name = name ?: result.playlistName?.takeIf(String::isNotBlank)
            cover = cover ?: result.playlistCover
            total = maxOf(total, result.total)
            val pageMembers = result.memberUids ?: result.entries.map { it.uid }
            val knownMembers = pageMembers.filterNotNull().filter(String::isNotBlank)
            val memberCounts = knownMembers.groupingBy { it }.eachCount()
            val detailCounts = result.entries.groupingBy { it.uid }.eachCount()
            if (pageMembers.size != result.rawCount || knownMembers.size != pageMembers.size) {
                // 未知槽位不影响已知成员的相对顺序；条目丢失或其他分页异常仍不能重排。
                incomplete("部分原歌单成员无法识别，尚未确认完整歌单。",
                    preserveMemberOrder = pageMembers.size == result.rawCount)
            }
            if (knownMembers.any { !it.startsWith("${link.source}_") || it.length <= link.source.length + 1 } ||
                detailCounts.any { (uid, count) -> count > (memberCounts[uid] ?: 0) }) {
                incomplete("歌曲详情与原歌单成员身份不一致，尚未确认完整歌单。")
            }
            val previousSize = members.size
            // 页内重复可以是合法的重复曲目；跨页重叠则无法区分它与分页漂移造成的漏项。
            // 仍读取可确定的新增和详情，但绝不据此执行源删除。
            if (knownMembers.any { it in members }) {
                incomplete("平台分页存在跨页重复歌曲，尚未确认完整歌单。")
            }
            var limitReached = false
            for (uid in knownMembers) {
                if (uid in members) duplicates++
                else if (members.size < MAX_SONGS) members += uid
                else limitReached = true
            }
            for (song in result.entries) {
                if (song.uid !in members && members.size < MAX_SONGS) members += song.uid
                if (song.uid in members) songs.putIfAbsent(song.uid, song)
                else limitReached = true
            }
            received += result.rawCount.coerceAtLeast(0)
            unavailable += pageMembers.count { it !in detailCounts } +
                (result.rawCount - pageMembers.size).coerceAtLeast(0)
            onProgress(PlaylistImportProgress(page, songs.size, total.takeIf { it > 0 }))
            if (limitReached) {
                incomplete("单次最多读取 $MAX_SONGS 首，尚未获取完整歌单。")
                break
            }
            if (result.rawCount <= 0) {
                if (total > received || result.allPage > page) incomplete("平台提前返回空页，尚未获取完整歌单。")
                break
            }
            if (page > 1 && (knownMembers.isNotEmpty() || result.entries.isNotEmpty()) && members.size == previousSize) {
                incomplete("平台返回了重复页面，已停止继续读取，尚未确认完整歌单。")
                break
            }
            val hasMore = when {
                result.allPage > 0 -> page < result.allPage
                total > 0 -> received < total
                else -> result.rawCount >= result.pageSize
            }
            if (!hasMore) {
                if (total > received) incomplete("平台声明 $total 首，但只返回了 $received 条歌曲信息。")
                break
            }
            if (members.size >= MAX_SONGS || page == MAX_PAGES) {
                incomplete("已达到单次读取上限，尚未获取完整歌单。")
                break
            }
        }
        currentCoroutineContext().ensureActive()
        check(members.isNotEmpty()) { "未获取到歌曲。歌单可能为空、私密，或当前无法访问。" }
        // total 对应原始条目（允许页内重复），不能与去重后的歌曲数直接比较。
        if (total > 0 && received > total) {
            incomplete("平台声明 $total 首，但返回了 $received 条歌曲信息，数量矛盾，尚未确认完整歌单。")
        }
        return PlaylistImportResult(
            link.platformName, name ?: "${link.platformName}导入歌单", cover,
            songs.values.toList(), total.takeIf { it > 0 }, duplicates, membershipComplete, link,
            members.toList(), unavailable, readWarnings.toList(), memberOrderComplete,
        )
    }
}
