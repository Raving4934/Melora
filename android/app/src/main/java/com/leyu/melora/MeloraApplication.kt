package com.leyu.melora

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import coil3.ImageLoader
import com.leyu.melora.playback.BudgetImageCache
import com.leyu.melora.playback.CacheBudget
import com.leyu.melora.playback.CacheManager
import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.transitionFactory
import coil3.transition.CrossfadeTransition
import coil3.transition.Transition
import coil3.transition.TransitionTarget
import com.leyu.melora.playback.sharedNetworkClient
import com.leyu.melora.playback.BackupManager
import com.leyu.melora.playback.BackupSchedule
import com.leyu.melora.playback.BackupRestoreTransaction
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.CrashLogger
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.LocalScanSettings
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaylistAutoUpdate
import com.leyu.melora.playback.StartupLogger
import com.leyu.melora.playback.WebDavSync
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.local.LocalTagFiller
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.sdk.LxScriptPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MeloraApplication : Application(), SingletonImageLoader.Factory {
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startupReady = CompletableDeferred<Unit>()
    private val recoveryOperations = Mutex()
    @Volatile private var startupRecoveryPending = false
    internal val restoreFailure: Exception? get() = BackupRestoreTransaction.failure.value
    internal val playbackStartupBlocked: Boolean get() = startupRecoveryPending || restoreFailure != null

    override fun onCreate() {
        super.onCreate()
        // 尽早安装崩溃捕获，连设置初始化阶段的异常也能留下现场。
        CrashLogger.init(this)
        StartupLogger.init(this)
        startupRecoveryPending = BackupRestoreTransaction.hasJournal(this)
        // 无中断日志时立即读设置，允许系统在桌面界面启动前绑定媒体服务。
        if (!startupRecoveryPending) initializeSettings()
        startupScope.launch { recoveryOperations.withLock { continueStartup() } }
    }

    internal suspend fun retryStartup(keepCurrent: Boolean) {
        startupScope.async {
            recoveryOperations.withLock {
                if (restoreFailure != null) continueStartup(keepCurrent)
            }
        }.await()
    }

    /** 恢复失败只开放恢复入口；不让界面或后台服务使用半回滚的数据。 */
    private suspend fun continueStartup(keepCurrent: Boolean = false) {
        val scanBefore = if (startupReady.isCompleted) LocalScanSettings() else null
        try {
            StartupLogger.step(this@MeloraApplication, "启动恢复")
            BackupManager.recoverInterruptedRestore(this, keepCurrent)
            StartupLogger.stepDone(this@MeloraApplication, "启动恢复")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            StartupLogger.stepFailed(this@MeloraApplication, "启动恢复", error)
            Log.e(TAG, "启动恢复未完成，已保留现场", error)
            return
        }
        if (startupReady.isCompleted) {
            val warning = BackupManager.syncRestoredRuntime(
                this, emptySet(), rescanLocalMedia = keepCurrent || scanBefore != LocalScanSettings(),
            )
            if (warning.isNotEmpty()) Log.w(TAG, warning)
            return
        }
        if (startupRecoveryPending) initializeSettings()
        val _ = CacheBudget.start(this, initialDelayMs = 2_500L)
        startupRecoveryPending = false

        // 用户库、下载记录和一次性音源迁移互不依赖，并行放到 IO 线程；
        // Activity 等待统一屏障后再首次组合，避免先渲染空列表再整体闪变。
        try {
            runStartupStep("标签写入恢复") { LocalTagFiller.recoverInterruptedWrites(this) }
            coroutineScope {
                listOf(
                    async { runStartupStep("用户库") { UserLibrary.init(this@MeloraApplication) } },
                    async { runStartupStep("下载记录") { DownloadCenter.init(filesDir) } },
                    async { runStartupStep("本地媒体") { LocalMediaStore.init(this@MeloraApplication) } },
                    async {
                        runStartupStep("音源状态") {
                            removeLegacyPresetSources()
                            LxScriptStore(this@MeloraApplication).hasEnabledScripts()
                        }
                    },
                ).forEach { it.await() }
            }
            runStartupStep("听书断点迁移") {
                val migration = getSharedPreferences("melora-migration", MODE_PRIVATE)
                // 同版回装前可能运行过旧 APK，并新增了没有归属的章节。
                @Suppress("DEPRECATION")
                val updatedAt = packageManager.getPackageInfo(packageName, 0).lastUpdateTime
                if (migration.getLong(KEY_CHAPTER_OWNERS, -1L) != updatedAt) {
                    BookListeningProgress.migrateLegacyChapters(this, UserLibrary.chapterMigrationHistory())
                    migration.edit {
                        putLong(KEY_CHAPTER_OWNERS, updatedAt)
                        remove("chapter-progress-owners")
                    }
                }
            }
            runStartupStep("歌单更新") { PlaylistAutoUpdate.init(this) }
            runStartupStep("自动备份") { BackupSchedule.load(this) }
            runStartupStep("记录同步") { WebDavSync.init(this) }
            withContext(Dispatchers.Main.immediate) {
                runStartupStep("音源预热") { LxScriptPool.warmEnabled(this@MeloraApplication) }
            }
        } finally {
            // 任一可选模块失败都不能让 Activity 永久等待空白首屏。
            startupReady.complete(Unit)
            // 屏障之后记录各持久化数据的状态，用来比对两次启动之间写入了什么。
            StartupLogger.stepDone(this, "启动屏障", "全部模块已执行")
            StartupLogger.snapshotData(this)
        }
    }

    private fun initializeSettings() = runStartupStep("设置加载") {
        MeloraSettings.init(this)
        StartupLogger.setEnabled(this, MeloraSettings.diagnosticLog.value)
    }

    /** 已收到前台启动请求时，先履行系统通知契约再停止，避免恢复入口被FGS超时杀死。 */
    internal fun finishBlockedServiceStart(service: Service, startId: Int): Boolean {
        if (!playbackStartupBlocked) return false
        val failed = restoreFailure != null
        val channel = "melora-startup-recovery"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "启动恢复", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        service.startForeground(0x4D52, Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (failed) "上次恢复未完成" else "正在恢复应用数据")
            .setContentText(if (failed) "请打开乐屿处理恢复记录，无需清除应用数据" else "请稍后重试")
            .setContentIntent(open).build())
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        service.stopSelf(startId)
        return true
    }

    suspend fun awaitStartup() = startupReady.await()

    private inline fun runStartupStep(name: String, block: () -> Unit) {
        StartupLogger.step(this@MeloraApplication, name)
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            StartupLogger.stepFailed(this@MeloraApplication, name, error)
            Log.e(TAG, "$name 初始化失败", error)
            return
        }
        StartupLogger.stepDone(this@MeloraApplication, name)
    }

    // 应用完全使用用户自行导入的音源脚本；一次性清理历史版本随包自动安装的副本。
    private fun removeLegacyPresetSources() {
        val migration = getSharedPreferences("melora-migration", MODE_PRIVATE)
        if (migration.getBoolean(KEY_LEGACY_PRESETS_REMOVED, false)) return
        val store = LxScriptStore(this)
        LEGACY_PRESET_IDS.forEach { id ->
            if (store.code(id) != null) store.remove(id)
        }
        migration.edit { putBoolean(KEY_LEGACY_PRESETS_REMOVED, true) }
    }

    private companion object {
        const val TAG = "MeloraStartup"
        const val KEY_CHAPTER_OWNERS = "chapter-owners-updated-at"
        const val KEY_LEGACY_PRESETS_REMOVED = "legacy-preset-sources-removed"
        val LEGACY_PRESET_IDS = listOf("xinghai.js", "yuxi.js")
    }

    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .diskCache { BudgetImageCache(context.cacheDir.resolve(CacheManager.IMAGE_DIR)) }
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { sharedNetworkClient },
                        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                    ),
                )
            }
            .transitionFactory(NetworkCrossfadeFactory)
            .build()

    // 仅对真实网络返回执行短淡入；内存与磁盘命中首帧直接绘制，消除冷启淡入延迟。
    private object NetworkCrossfadeFactory : Transition.Factory {
        private val network = CrossfadeTransition.Factory(durationMillis = 160)
        override fun create(target: TransitionTarget, result: ImageResult): Transition =
            if (result is SuccessResult && result.dataSource == DataSource.NETWORK) {
                network.create(target, result)
            } else {
                Transition.Factory.NONE.create(target, result)
            }
    }
}
