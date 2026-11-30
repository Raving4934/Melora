package com.leyu.melora.playback.local

import android.content.Context
import android.util.Log
import com.leyu.melora.playback.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class LocalMediaScanPhase { Idle, Scanning, Enriching }

internal data class LocalMediaScanState(
    val phase: LocalMediaScanPhase = LocalMediaScanPhase.Idle,
    val completed: Int = 0,
    val total: Int = 0,
    val rescanPending: Boolean = false,
) {
    val running: Boolean get() = phase != LocalMediaScanPhase.Idle
}

internal data class LocalMediaScanOutcome(
    val scanResult: LocalMediaScanner.ScanResult?,
    val failure: Exception? = null,
) {
    val message: String get() = when {
        failure == null -> checkNotNull(scanResult).message
        scanResult != null -> "${scanResult.message}；音频信息补全失败：${failure.message ?: "未知错误"}，可刷新重试"
        else -> "扫描失败：${failure.message ?: "未知错误"}"
    }
}

/** 扫描和规格识别由应用持有，切换页面不会取消；请求只保留 applicationContext。 */
internal object LocalMediaScanTasks {
    private val owner = LocalMediaScanTaskOwner(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val state: StateFlow<LocalMediaScanState> = owner.state

    fun request(context: Context, rescanIfRunning: Boolean = false): Boolean {
        val app = context.applicationContext
        return owner.request(
            rescanIfRunning = rescanIfRunning,
            scan = { LocalMediaScanner.scan(app) },
            enrich = { progress -> LocalMediaScanner.enrich(app, progress) },
            onFinished = { outcome ->
                outcome.failure?.let {
                    Log.e("LocalMediaScanTasks", if (outcome.scanResult == null) "本地扫描失败" else "本地信息补全失败", it)
                }
                PlaybackController.postMessage(app, outcome.message)
            },
        )
    }
}

/** 普通重复刷新直接合并；目录或过滤规则变更最多预约一次后续扫描，使用最后一次请求。 */
internal class LocalMediaScanTaskOwner(private val scope: CoroutineScope) {
    private class Request(
        val scan: suspend () -> LocalMediaScanner.ScanResult,
        val enrich: suspend ((Int, Int) -> Unit) -> Unit,
        val onFinished: (LocalMediaScanOutcome) -> Unit,
    )

    private val lock = Any()
    private val _state = MutableStateFlow(LocalMediaScanState())
    val state: StateFlow<LocalMediaScanState> = _state.asStateFlow()
    private var active: Any? = null
    private var pending: Request? = null

    fun request(
        rescanIfRunning: Boolean = false,
        scan: suspend () -> LocalMediaScanner.ScanResult,
        enrich: suspend ((Int, Int) -> Unit) -> Unit,
        onFinished: (LocalMediaScanOutcome) -> Unit,
    ): Boolean {
        val request = Request(scan, enrich, onFinished)
        val job = synchronized(lock) {
            if (!scope.isActive) return false
            if (active != null) {
                if (!rescanIfRunning) return false
                pending = request
                _state.value = _state.value.copy(rescanPending = true)
                return true
            }
            val token = Any()
            active = token
            _state.value = LocalMediaScanState(LocalMediaScanPhase.Scanning)
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    var current = request
                    while (true) {
                        val outcome = runOne(token, current)
                        currentCoroutineContext().ensureActive()
                        val next = synchronized(lock) {
                            pending.also {
                                pending = null
                                if (it == null) finish(token)
                                else _state.value = LocalMediaScanState(LocalMediaScanPhase.Scanning)
                            }
                        }
                        if (next == null) {
                            current.onFinished(outcome)
                            break
                        }
                        current = next
                    }
                } finally {
                    finish(token)
                }
            }.also {
                // scope 在协程真正开始前取消时，协程体的 finally 不会执行。
                it.invokeOnCompletion { finish(token) }
            }
        }
        job.start()
        return true
    }

    private suspend fun runOne(token: Any, request: Request): LocalMediaScanOutcome {
        var result: LocalMediaScanner.ScanResult? = null
        return try {
            result = request.scan()
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                _state.value = LocalMediaScanState(
                    phase = LocalMediaScanPhase.Enriching,
                    rescanPending = pending != null,
                )
            }
            request.enrich { completed, total ->
                synchronized(lock) {
                    if (active === token && _state.value.phase == LocalMediaScanPhase.Enriching) {
                        val count = total.coerceAtLeast(0)
                        _state.value = _state.value.copy(completed = completed.coerceIn(0, count), total = count)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            LocalMediaScanOutcome(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LocalMediaScanOutcome(result, error)
        }
    }

    private fun finish(token: Any) = synchronized(lock) {
        if (active !== token) return@synchronized
        active = null
        pending = null
        _state.value = LocalMediaScanState()
    }
}
