package com.leyu.melora.playback.sdk

import android.content.Context
import android.util.Log
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.SourceAlias
import com.leyu.melora.playback.lx.LxScriptEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeoutException
import java.util.concurrent.Executors

/**
 * 内置在线目录引擎：在 3 个 QuickJS 实例上运行 musicSdk 移植包。
 * 交互请求走高优队列，后台预取走低优队列；Provider 自己负责业务重试。
 */
object MusicSdkEngine {
    private const val POOL_SIZE = 3
    private const val LOAD_RETRY_DELAY_NANOS = 2_000_000_000L
    private const val TAG = "MusicSdkEngine"

    private class LoadFailure(cause: Throwable) :
        IllegalStateException("目录引擎加载失败：${cause.message}", cause) {
        private val retryAtNanos = System.nanoTime() + LOAD_RETRY_DELAY_NANOS

        fun isCooling(nowNanos: Long): Boolean = retryAtNanos - nowNanos > 0
    }

    private class Slot(val index: Int) {
        val dispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "melora-sdk-$index")
        }.asCoroutineDispatcher()
        val high = Channel<SdkSlotTask<JSONObject>>(Channel.UNLIMITED)
        val low = Channel<SdkSlotTask<JSONObject>>(Channel.UNLIMITED)

        @Volatile var engine: LxScriptEngine? = null
        @Volatile var loadFailure: LoadFailure? = null
        @Volatile var worker: Job? = null
    }

    private val slots = List(POOL_SIZE) { Slot(it) }
    private val loadBalancer = SlotLoadBalancer(POOL_SIZE)
    private val startMutex = Mutex()

    @Volatile private var appContext: Context? = null
    @Volatile private var sdkCode: String? = null

    suspend fun call(
        context: Context,
        action: String,
        source: String,
        params: JSONObject = JSONObject(),
        timeoutMs: Long = 25_000,
        background: Boolean = false,
    ): JSONObject = try {
        dispatch(context.applicationContext, action, source, params, timeoutMs, background)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        val message = userFacingMusicSdkError(action, source, error)
        Log.w(TAG, "$action/$source 请求失败：${error.message}", error)
        if (message == error.message) throw error
        throw IllegalStateException(message, error)
    }

    private suspend fun dispatch(
        context: Context,
        action: String,
        source: String,
        params: JSONObject,
        timeoutMs: Long,
        background: Boolean,
    ): JSONObject {
        if (sdkCode == null) {
            withContext(Dispatchers.IO) { ensureStarted(context) }
        } else {
            ensureStarted(context)
        }
        val app = checkNotNull(appContext)
        val snapshot = JSONObject(params.toString())
        return withTimeoutOrNull(timeoutMs + 10_000) {
            val attempted = BooleanArray(slots.size)
            var lastFailure: LoadFailure? = null
            repeat(slots.size) {
                val now = System.nanoTime()
                val index = loadBalancer.reserve(background) { index ->
                    !attempted[index] && slots[index].loadFailure?.isCooling(now) != true
                }
                if (index < 0) {
                    throw (lastFailure ?: slots.firstNotNullOfOrNull { it.loadFailure }
                        ?: IllegalStateException("目录引擎暂不可用，请稍后重试"))
                }
                attempted[index] = true
                val slot = slots[index]
                val task = SdkSlotTask(background) {
                    val startedAt = System.nanoTime()
                    try {
                        ensureEngine(app, slot).sdkCall(action, source, snapshot, timeoutMs)
                    } finally {
                        val cost = (System.nanoTime() - startedAt) / 1_000_000L
                        if (cost > 1_500) Log.d(TAG, "$action/$source 耗时 ${cost}ms")
                    }
                }
                // 成功入队后只由 worker 归还计数，调用方取消时只取消结果。
                if (!(if (background) slot.low else slot.high).trySend(task).isSuccess) {
                    loadBalancer.release(index, background)
                    error("目录队列已关闭")
                }
                try {
                    return@withTimeoutOrNull task.result.await()
                } catch (failure: LoadFailure) {
                    // 只有加载失败能换槽，业务请求已经发出时交给上层决定是否重试。
                    lastFailure = failure
                } finally {
                    if (!task.result.isCompleted) task.result.cancel()
                }
            }
            throw checkNotNull(lastFailure)
        } ?: throw IllegalStateException("目录请求超时")
    }

    private suspend fun ensureStarted(context: Context) = startMutex.withLock {
        if (sdkCode == null) {
            val loadedCode = context.assets.open("sdk/music-sdk.js").use { it.readBytes().decodeToString() }
            appContext = context.applicationContext
            sdkCode = loadedCode
        }
        slots.forEach { slot ->
            if (slot.worker != null) return@forEach
            slot.worker = CoroutineScope(slot.dispatcher).launch {
                runSdkSlot(slot.high, slot.low, { loadBalancer.setBackgroundBlockingForeground(slot.index, it) }) { background ->
                    loadBalancer.release(slot.index, background)
                }
            }
        }
    }

    private fun ensureEngine(context: Context, slot: Slot): LxScriptEngine {
        slot.engine?.let { return it }
        slot.loadFailure?.takeIf { it.isCooling(System.nanoTime()) }?.let { throw it }
        var created: LxScriptEngine? = null
        return try {
            val engine = LxScriptEngine(context)
            created = engine
            engine.load(checkNotNull(sdkCode), "music-sdk.js")
            slot.engine = engine
            slot.loadFailure = null
            engine
        } catch (error: Throwable) {
            created?.close()
            if (error is CancellationException) throw error
            val failure = LoadFailure(error)
            slot.loadFailure = failure
            throw failure
        }
    }
}

private const val SDK_FOREGROUND_BURST = 4

internal class SdkSlotTask<T>(val background: Boolean, val invoke: suspend () -> T) {
    val result = CompletableDeferred<T>()
    var canYield = background
}

internal suspend fun <T> receivePriority(high: Channel<T>, low: Channel<T>): T = select {
    high.onReceive { it }
    low.onReceive { it }
}

internal suspend fun <T> runSdkSlot(
    high: Channel<SdkSlotTask<T>>,
    low: Channel<SdkSlotTask<T>>,
    setBackgroundBlockingForeground: (Boolean) -> Unit,
    onFinished: (background: Boolean) -> Unit,
) {
    var foregroundBurst = 0
    var yielded: SdkSlotTask<T>? = null
    var nextForeground: SdkSlotTask<T>? = null
    val discardCancelledForeground = { onFinished(false) }
    try {
        while (currentCoroutineContext().isActive) {
            val ready = nextForeground ?: if (foregroundBurst >= SDK_FOREGROUND_BURST) {
                yielded ?: low.tryReceive().getOrNull() ?: high.tryReceive().getOrNull()
            } else {
                high.tryReceive().getOrNull() ?: yielded ?: low.tryReceive().getOrNull()
            }
            val task = ready ?: run {
                // 一轮突发结束后，下一条新到的后台请求仍可为交互让路。
                foregroundBurst = 0
                setBackgroundBlockingForeground(false)
                receivePriority(high, low)
            }
            nextForeground = null
            if (task === yielded) yielded = null
            try {
                if (!task.result.isActive) continue
                val interruptible = high.takeIf { task.canYield && foregroundBurst < SDK_FOREGROUND_BURST }
                setBackgroundBlockingForeground(task.background && interruptible == null)
                nextForeground = runSdkTask(task, interruptible, discardCancelledForeground)
                if (nextForeground != null && task.result.isActive) {
                    // 内置目录只读。让路一次，重试时保持原排队位置并完成同一个调用结果。
                    task.canYield = false
                    yielded = task
                } else {
                    foregroundBurst = if (task.background) 0 else (foregroundBurst + 1).coerceAtMost(SDK_FOREGROUND_BURST)
                }
            } finally {
                if (task !== yielded) onFinished(task.background)
            }
        }
    } finally {
        for (task in listOfNotNull(yielded, nextForeground)) {
            task.result.cancel()
            onFinished(task.background)
        }
    }
}

private suspend fun <T> runSdkTask(
    task: SdkSlotTask<T>,
    foreground: Channel<SdkSlotTask<T>>?,
    discardCancelled: () -> Unit,
): SdkSlotTask<T>? = supervisorScope {
    val invocation = async(start = CoroutineStart.LAZY) { task.invoke() }
    val cancellation = task.result.invokeOnCompletion { if (task.result.isCancelled) invocation.cancel() }
    try {
        if (foreground != null) {
            val _ = invocation.start()
            while (!invocation.isCompleted) {
                val next = select<SdkSlotTask<T>?> {
                    invocation.onJoin { null }
                    foreground.onReceive { it }
                } ?: break
                if (!next.result.isActive) {
                    discardCancelled()
                    continue
                }
                try {
                    invocation.cancelAndJoin()
                } catch (cancelled: CancellationException) {
                    next.result.cancel(cancelled)
                    discardCancelled()
                    throw cancelled
                }
                return@supervisorScope next
            }
        }
        task.result.complete(invocation.await())
        null
    } catch (error: Throwable) {
        task.result.completeExceptionally(error)
        null
    } finally {
        cancellation.dispose()
    }
}

internal class SlotLoadBalancer(size: Int) {
    private val pending = IntArray(size.also { require(it > 0) { "size must be positive" } })
    private val foreground = IntArray(size)
    private val backgroundBlockingForeground = BooleanArray(size)

    @Synchronized
    fun reserve(background: Boolean = true, isAvailable: (Int) -> Boolean = { true }): Int {
        var index = -1
        var bestCost = Int.MAX_VALUE
        for (candidate in pending.indices) {
            if (!isAvailable(candidate)) continue
            // 前台只排在已有前台任务与正在运行且不能让路的后台任务之后。
            val cost = if (background) pending[candidate] else foreground[candidate] +
                (if (backgroundBlockingForeground[candidate]) 1 else 0)
            if (index < 0 || cost < bestCost || (cost == bestCost && pending[candidate] < pending[index])) {
                index = candidate
                bestCost = cost
            }
        }
        if (index >= 0) {
            pending[index]++
            if (!background) foreground[index]++
        }
        return index
    }

    @Synchronized
    fun setBackgroundBlockingForeground(index: Int, blocked: Boolean) {
        backgroundBlockingForeground[index] = blocked
    }

    @Synchronized
    fun release(index: Int, background: Boolean = true) {
        require(index in pending.indices) { "slot index out of range" }
        if (background) check(pending[index] > foreground[index]) { "slot has no pending background task" }
        else {
            check(foreground[index] > 0) { "slot has no pending foreground task" }
            foreground[index]--
        }
        pending[index]--
    }

    @Synchronized
    fun snapshot(): List<Int> = pending.toList()
}

private val sdkActionNames = mapOf(
    "search" to "搜索",
    "collectionSongs" to "曲目目录",
    "songlistSearch" to "歌单搜索",
    "hotSearch" to "热搜",
    "boards" to "排行榜",
    "boardSongs" to "榜单",
    "boardBooks" to "有声榜",
    "bookChapters" to "听书目录",
    "playlistTags" to "歌单分类",
    "playlists" to "歌单列表",
    "playlistSongs" to "歌单",
    "lyric" to "歌词",
    "pic" to "封面",
)

internal fun userFacingMusicSdkError(action: String, source: String, error: Throwable): String {
    val raw = error.message?.trim().orEmpty()
    val normalized = raw.lowercase(Locale.ROOT)
    val isRetryExhausted = normalized.contains("try max num") ||
        normalized.contains("link get failed") ||
        normalized == "failed" ||
        normalized == "filed" ||
        normalized.startsWith("invalid ")
    if (!isRetryExhausted) {
        return raw.ifEmpty { "在线内容请求失败，请稍后重试" }
    }
    val sourceName = SourceAlias.display(source, PlatformSource.musicPlatform(source)?.sdkLabel.orEmpty())
    val actionName = sdkActionNames[action] ?: "在线内容"
    return "${sourceName}${actionName}暂时无法加载，请稍后重试"
}

// 目录脚本有时只传回异常文本。让底层保留原始诊断，页面只展示可读的业务提示。
private val catalogNotice = Regex("""(?=.*[\u4e00-\u9fff])[\u4e00-\u9fffA-Za-z0-9 ，、。：！…（）「」《》·]{1,120}""")

internal fun Throwable.catalogMessage(fallback: String): String {
    for (failure in generateSequence(this) { it.cause }.take(8)) {
        val detail = failure.message.orEmpty().lowercase(Locale.ROOT)
        when {
            failure is SocketTimeoutException || failure is TimeoutException ||
                "timed out" in detail || "timeout" in detail -> return "请求超时，请稍后重试"
            failure is UnknownHostException || failure is NoRouteToHostException ||
                "unknownhostexception" in detail || "unable to resolve host" in detail ||
                "network is unreachable" in detail -> return "网络连接失败，请检查网络后重试"
            failure is ConnectException || "failed to connect to" in detail -> return "暂时无法连接平台，请稍后重试"
        }
    }
    return message?.trim()?.takeIf(catalogNotice::matches) ?: fallback
}
