package com.leyu.melora.playback

import coil3.disk.DiskCache
import java.io.File
import okio.Path.Companion.toOkioPath

/** Coil 的目录同一时刻只能有一个实例。等最后一次读取或编辑结束，再按新上限重开原目录。 */
internal class BudgetImageCache(root: File) : DiskCache {
    override val directory = root.toOkioPath()
    private val ceiling = (root.absoluteFile.parentFile!!.usableSpace / 50).coerceIn(10 * CACHE_MIB, 1024 * CACHE_MIB)
    private var cache = build(minOf(CacheBudget.limits.imageBytes, ceiling))
    override val fileSystem = cache.fileSystem
    private var active = 0
    private var pending = false

    private fun build(limit: Long) = DiskCache.Builder().directory(directory).maxSizeBytes(limit).build()

    override val size: Long get() = synchronized(this) { cache.size }
    override val maxSize: Long get() = synchronized(this) { cache.maxSize }

    @Synchronized fun trimTo(maxBytes: Long): Long {
        val target = minOf(maxBytes, ceiling)
        pending = cache.maxSize != target || cache.size > target
        if (!pending || active != 0) return cache.size
        pending = false
        if (cache.maxSize != target) {
            cache.shutdown()
            cache = build(target)
        }
        if (cache.size > target) {
            // 关闭已初始化的日志时由 Coil 按原访问顺序清理，避免直接删除其管理的文件。
            cache.shutdown()
            cache = build(target)
        }
        return cache.size
    }

    @Synchronized override fun openSnapshot(key: String) = cache.openSnapshot(key)?.tracked()
    @Synchronized override fun openEditor(key: String) = cache.openEditor(key)?.tracked()
    @Synchronized override fun remove(key: String) = cache.remove(key).also { if (it) CacheBudget.changed() }
    @Synchronized override fun clear() {
        cache.clear()
        CacheBudget.changed()
    }
    @Synchronized override fun shutdown() = cache.shutdown()

    private inner class Lease {
        private var done = false
        fun <T> finish(written: Boolean = false, action: () -> T): T = synchronized(this@BudgetImageCache) {
            try {
                action()
            } finally {
                if (!done) {
                    done = true
                    active--
                    if (written || (pending && active == 0)) CacheBudget.changed()
                }
            }
        }
    }

    private fun DiskCache.Snapshot.tracked(): DiskCache.Snapshot {
        active++
        val lease = Lease()
        return object : DiskCache.Snapshot by this {
            override fun close() = lease.finish { this@tracked.close() }
            override fun closeAndOpenEditor() = lease.finish { this@tracked.closeAndOpenEditor()?.tracked() }
        }
    }

    private fun DiskCache.Editor.tracked(): DiskCache.Editor {
        active++
        val lease = Lease()
        return object : DiskCache.Editor by this {
            override fun abort() = lease.finish { this@tracked.abort() }
            override fun commit() = lease.finish(written = true) { this@tracked.commit() }
            override fun commitAndOpenSnapshot() = lease.finish(written = true) {
                this@tracked.commitAndOpenSnapshot()?.tracked()
            }
        }
    }
}
