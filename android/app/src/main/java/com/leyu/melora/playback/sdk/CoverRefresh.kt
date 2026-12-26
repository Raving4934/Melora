package com.leyu.melora.playback.sdk

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val HOUR = 60 * 60 * 1000L

enum class CoverKind(internal val ttlMs: Long) {
    Song(90 * 24 * HOUR),
    Book(90 * 24 * HOUR),
    Playlist(7 * 24 * HOUR),
    Board(12 * HOUR),
}

internal val OnlinePlaylist.coverKind: CoverKind
    get() = if (isBookAlbum) CoverKind.Book else CoverKind.Playlist

internal fun supportsCoverRefresh(url: String): Boolean = url.startsWith("https://") || url.startsWith("http://")

/** 命中缓存先绘制，按图片的写入时间复查。访问不会延长有效期，重启后直接沿用磁盘时间。 */
internal class CoverRefresh(private val nowMs: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val flights = SingleFlight<String, Boolean>(CoroutineScope(SupervisorJob() + Dispatchers.IO), lock)
    private val downloads = Semaphore(2)
    private data class Stamp(val written: Long, val retryAfter: Long = 0)
    private val stamps = object : LinkedHashMap<String, Stamp>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Stamp>?) = size > 512
    }

    fun clear() {
        flights.fence()
        synchronized(lock) { stamps.clear() }
    }

    suspend fun refreshIfStale(loader: ImageLoader, result: SuccessResult, kind: CoverKind): Boolean {
        val url = result.request.data as? String ?: return false
        if (!supportsCoverRefresh(url)) return false
        val key = result.diskCacheKey ?: url
        val generation = flights.currentGeneration()
        if (result.dataSource == DataSource.NETWORK) {
            synchronized(lock) { stamps[key] = Stamp(nowMs()) }
            return false
        }
        val cached = synchronized(lock) { stamps[key] }
        if (cached != null && !cached.due(kind)) return false
        val disk = loader.diskCache ?: return false
        return try {
            val stamp = cached ?: withContext(Dispatchers.IO) {
                // 冷启动首屏避免与正在解码的封面争抢磁盘缓存锁。
                kotlinx.coroutines.delay(400L)
                val written = disk.openSnapshot(key)?.use { disk.fileSystem.metadataOrNull(it.data)?.lastModifiedAtMillis }
                    ?: return@withContext null
                synchronized(lock) {
                    if (generation != flights.currentGeneration()) return@withContext null
                    stamps.getOrPut(key) { Stamp(written) }
                }
            } ?: return false
            if (!stamp.due(kind)) return false
            flights.run(key, generation, cacheHit = {
                if (stamps[key] === stamp) null else false
            }) {
                val updated = downloads.withPermit {
                    replace(loader, disk, result.request.context.applicationContext, url, key)
                }
                synchronized(lock) {
                    if (generation == flights.currentGeneration()) {
                        stamps[key] = if (updated) Stamp(nowMs()) else stamp.copy(retryAfter = nowMs() + 5 * 60_000L)
                    }
                }
                updated
            }
        } catch (_: FlightFencedException) {
            false
        } catch (_: java.io.IOException) {
            false
        }
    }

    private fun Stamp.due(kind: CoverKind): Boolean {
        val now = nowMs()
        return now >= retryAfter && (now < written || now - written >= kind.ttlMs)
    }

    // Coil 在解码前写入网络响应。先在临时键解码，防止 200 的错误页或损坏的图片覆盖可用的原图。
    private suspend fun replace(loader: ImageLoader, disk: DiskCache, context: Context, url: String, key: String): Boolean {
        val staging = "cover-refresh:$key"
        val request = ImageRequest.Builder(context).data(url).size(128)
            .diskCacheKey(staging).diskCachePolicy(CachePolicy.WRITE_ONLY)
            .memoryCachePolicy(CachePolicy.DISABLED).build()
        try {
            if (loader.execute(request) !is SuccessResult) return false
            currentCoroutineContext().ensureActive()
            disk.openSnapshot(staging)?.use { fresh ->
                val editor = disk.openSnapshot(key)?.closeAndOpenEditor() ?: return false
                try {
                    disk.fileSystem.copy(fresh.metadata, editor.metadata)
                    disk.fileSystem.copy(fresh.data, editor.data)
                    currentCoroutineContext().ensureActive()
                    editor.commit()
                } catch (error: Throwable) {
                    editor.abort()
                    throw error
                }
            } ?: return false
            loader.memoryCache?.let { memory ->
                memory.keys.filter { it.key == url }.forEach(memory::remove)
            }
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            disk.remove(staging)
        }
    }

    companion object {
        val shared = CoverRefresh()
    }
}
