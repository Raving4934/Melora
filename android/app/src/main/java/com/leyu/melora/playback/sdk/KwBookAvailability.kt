package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.canonicalBookId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 只缓存明确失效的酷我专辑。保留原始推荐快照，过期后可再次发现同一版本。 */
internal object KwBookAvailability {
    private const val TTL_MS = 30 * 60 * 1000L
    private const val LIMIT = 128
    internal data class Block(val restricted: Boolean, val until: Long)

    private val blocked = MutableStateFlow<Map<String, Block>>(emptyMap())
    val exclusions = blocked.asStateFlow()

    fun clear() { blocked.value = emptyMap() }

    fun prune() {
        val now = System.currentTimeMillis()
        blocked.update { entries -> entries.filterValues { it.until > now } }
    }

    fun visible(
        books: List<OnlinePlaylist>,
        exclusions: Map<String, Block> = blocked.value,
        excludeId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): List<OnlinePlaylist> {
        if (exclusions.isEmpty() && excludeId == null) return books
        return books.filterNot { book ->
            if (book.source != "kw") return@filterNot false
            val id = canonicalBookId(book.source, book.id) ?: return@filterNot false
            id == excludeId || (exclusions[id]?.until ?: 0L) > now
        }
    }

    suspend fun load(
        rid: String,
        request: suspend () -> KwBookApi.BookChapters,
    ): KwBookApi.BookChapters {
        blocked.value[rid]?.let {
            if (it.until > System.currentTimeMillis()) throw KwBookUnavailableException(it.restricted)
        }
        return try {
            request()
        } catch (error: KwBookUnavailableException) {
            val now = System.currentTimeMillis()
            blocked.update { entries ->
                val next = entries.filterValues { it.until > now }.toMutableMap()
                next[rid] = Block(error.restricted, now + TTL_MS)
                if (next.size > LIMIT) next.remove(next.keys.first())
                next
            }
            throw error
        }
    }
}
