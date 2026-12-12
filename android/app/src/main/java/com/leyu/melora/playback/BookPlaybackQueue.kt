package com.leyu.melora.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.bookCatalogPageCacheKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 专辑 ID 只在各平台内唯一。保留酷我已有的队列 ID 和缓存键。 */
internal data class BookAlbumRef(val source: String, val id: String) {
    val playlistId: String get() = if (source == "kw") "book_album_$id" else id
    val queueId: String get() = "playlist.$source.$playlistId"
    val detailCacheKey: String
        get() = if (source == "kw") "playlistDetail.book.$playlistId" else "playlistDetail.book.$source.$playlistId"
}

internal fun bookAlbumRef(source: String, albumId: String): BookAlbumRef? {
    if (source != "kw" && source != "tx") return null
    val id = canonicalBookId(source, albumId)?.takeUnless { it.equals("null", ignoreCase = true) } ?: return null
    return BookAlbumRef(source, id)
}

/** 章节坐标随曲目保存，裁剪持久化队列后仍从窗口尾章继续。 */
internal fun OnlineSong.bookAlbumRef(): BookAlbumRef? =
    if (isBookChapter) bookAlbumRef(source, albumId) else null

/** 旧记录逐页定位；持久化尾页终态只是提示，必须新鲜读取原尾页再决定是否结束。 */
internal suspend fun followingBookChapters(
    tail: OnlineSong,
    load: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters,
): List<OnlineSong> {
    val album = checkNotNull(tail.bookAlbumRef())
    val knownPage = tail.raw.optInt("bookPage", 0)
    val lastInPage = tail.raw.optBoolean("bookPageEnd")
    val refreshTail = knownPage > 0 && lastInPage && !tail.raw.optBoolean("bookHasMore")
    var page = if (knownPage > 0) knownPage + if (lastInPage && !refreshTail) 1 else 0 else 1
    var located = knownPage > 0 && lastInPage && !refreshTail
    val visited = mutableSetOf<String>()
    while (true) {
        currentCoroutineContext().ensureActive()
        val fetch: suspend () -> KwBookApi.BookChapters = {
            load(album, page).also { result ->
                check(result.items.isNotEmpty()) { "后续章节加载失败，请点击播放或下一集重试" }
                check(result.items.all { it.bookAlbumRef() == album }) { "章节目录不匹配，请重试" }
                check(!refreshTail || page != knownPage || result.items.any { it.uid == tail.uid }) {
                    "未找到当前章节，请重新打开目录选择章节"
                }
            }.copy(page = page)
        }
        val result = if (refreshTail && page == knownPage) {
            val key = album.detailCacheKey
            OnlineCache.refresh(bookCatalogPageCacheKey(key, page), OnlineCache.CATALOG_TTL_MS,
                force = true, cancelWhenUnobserved = true) {
                // 第一页有两个既有缓存入口；同时强刷，不能让任一旧终态充当网络结果。
                if (page == 1) OnlineCache.refresh(key, OnlineCache.CATALOG_TTL_MS,
                    force = true, cancelWhenUnobserved = true, load = fetch)
                else fetch()
            }
        } else fetch()
        check(visited.add(result.items.last().uid)) { "章节目录重复，请重新打开目录后重试" }
        val index = if (located) -1 else result.items.indexOfFirst { it.uid == tail.uid }
        if (located || index >= 0) {
            val following = result.items.drop(index + 1)
            if (following.isNotEmpty()) return following
            if (!result.hasMore) return emptyList()
            located = true
        } else {
            check(knownPage <= 0 && result.hasMore) { "未找到当前章节，请重新打开目录选择章节" }
        }
        page++
    }
}

/** 仅完整属于同一专辑的章节队列才采用听书规则；缺少登记信息或混合曲目不能猜测。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Player.bookAlbumRef(queueId: String?, trackFor: (String) -> UiTrack?): BookAlbumRef? {
    val album = currentMediaItem?.mediaId?.let(trackFor)?.raw?.let(OnlineSong::from)?.bookAlbumRef() ?: return null
    if (queueId != album.queueId) return null
    return album.takeIf { expected -> (0 until mediaItemCount).all { index ->
        trackFor(getMediaItemAt(index).mediaId)?.raw?.let(OnlineSong::from)?.bookAlbumRef() == expected
    } }
}

/** 仅管理明确选择的整书队列；目录请求不阻塞当前章节开播，也不依赖详情页面存活。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class BookPlaybackQueue(
    private val player: Player,
    private val scope: CoroutineScope,
    private val trackFor: (String) -> UiTrack?,
    private val itemFor: (UiTrack) -> MediaItem,
    private val loadPage: suspend (BookAlbumRef, Int) -> KwBookApi.BookChapters,
    private val changed: () -> Unit,
    private val reportError: (String) -> Unit,
) {
    var album: BookAlbumRef? = null
        private set
    private var tail: OnlineSong? = null
    private var job: Job? = null
    private var canAppend = true
    private data class Advance(val from: String, val onUnavailable: (() -> Unit)?)
    private var advance: Advance? = null
    private var musicRepeat = Player.REPEAT_MODE_ALL
    private var musicShuffle = false

    fun applyMusicMode(mode: PlayMode) {
        if (album == null) {
            player.applyPlayMode(mode)
        } else {
            musicRepeat = mode.repeat
            musicShuffle = mode.shuffled
        }
    }

    fun start(ref: BookAlbumRef, player: Player = this.player) {
        stop(player)
        album = ref
        musicRepeat = player.repeatMode
        musicShuffle = player.shuffleModeEnabled
        tail = player.takeIf { it.mediaItemCount > 0 }
            ?.getMediaItemAt(player.mediaItemCount - 1)?.mediaId
            ?.let(trackFor)?.raw?.let(OnlineSong::from)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = false
        // 服务端同步恢复时，控制器仍可能是旧时间线；后续onEvents再启动预取。
        if (player === this.player) check()
    }

    fun stop(player: Player = this.player) {
        job?.cancel()
        job = null
        val wasActive = album != null
        album = null
        tail = null
        canAppend = true
        advance = null
        if (wasActive) {
            player.repeatMode = musicRepeat
            player.shuffleModeEnabled = musicShuffle
        }
    }

    fun retry() {
        canAppend = true
        check()
    }

    /** 已无队列后继时等待目录；只有用户主动请求才重查已知末页或此前失败的目录。 */
    fun requestContinuation(onUnavailable: (() -> Unit)? = null): Boolean {
        val current = player.currentMediaItem ?: return false
        if (tail == null || (onUnavailable != null && !canAppend)) return false
        advance = Advance(current.mediaId, onUnavailable)
        retry()
        return true
    }

    fun cancelErrorAdvance() {
        advance = advance?.takeIf { it.onUnavailable == null }
    }

    fun cancelAdvance() {
        advance = null
    }

    fun check() {
        if (album == null) return
        if (player.mediaItemCount == 0) return stop()
        advance = advance?.takeIf { it.from == player.currentMediaItem?.mediaId }
        if (!player.playWhenReady) cancelErrorAdvance()
        if (player.playWhenReady && player.hasNextMediaItem() &&
            (player.playbackState == Player.STATE_ENDED || advance != null)
        ) {
            // MediaController追加目录后，“下一集”命令可用性会晚于本地时间线同步；
            // 已知是顺序队列，直接定位真实下标，避免请求被静默忽略。
            player.seekToDefaultPosition(player.currentMediaItemIndex + 1)
            advance = null
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
        if (!canAppend) {
            val unavailable = advance?.onUnavailable ?: return
            cancelErrorAdvance()
            return unavailable()
        }
        if (job != null || player.mediaItemCount - player.currentMediaItemIndex > 4) return
        val from = tail ?: return
        job = scope.launch(start = CoroutineStart.LAZY) {
            val thisRequest = coroutineContext[Job]
            try {
                val following = withContext(Dispatchers.IO) { followingBookChapters(from, loadPage) }
                if (job !== thisRequest) return@launch
                if (following.isEmpty()) {
                    canAppend = false
                    advance = advance?.takeIf { it.onUnavailable != null }
                    return@launch
                }
                val existing = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                val additions = following.distinctBy(OnlineSong::audioUid).filterNot { it.audioUid in existing }
                check(additions.isNotEmpty()) { "章节目录重复，请重新打开目录后重试" }
                tail = following.last()
                val tracks = additions.map(UiTrack::fromOnline)
                TrackRegistry.registerAll(tracks)
                player.addMediaItems(tracks.map(itemFor))
                changed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (job === thisRequest) {
                    canAppend = false
                    if (advance?.onUnavailable == null) reportError(error.message ?: "后续章节加载失败，请重试")
                }
            } finally {
                if (job === thisRequest) {
                    job = null
                    // 若这一页只有少量章节，继续补到安全余量；失败不自动循环请求。
                    check()
                }
            }
        }
        job?.start()
    }
}
