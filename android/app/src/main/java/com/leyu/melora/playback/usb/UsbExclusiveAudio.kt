package com.leyu.melora.playback.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.PlaybackSignalKey
import com.leyu.melora.playback.PlaybackSlotKey
import com.leyu.melora.playback.playbackSlotKey
import com.leyu.melora.playback.signalKey
import java.io.Closeable
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Manages opt-in exclusive USB DAC ownership, hardware/software volume sync, and kernel driver handback. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object UsbExclusiveAudio {
    private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    private const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
    private const val ACTION_STREAM_DEVICES_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"
    private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    private const val EXTRA_VOLUME_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
    private const val EXTRA_VOLUME_STREAM_PREV_VALUE = "android.media.EXTRA_VOLUME_STREAM_PREV_VALUE"
    private const val DETACH_SETTLE_MS = 600L

    enum class Phase { SYSTEM, PERMISSION, CLAIMING, EXCLUSIVE, RELEASING }

    data class Snapshot(
        val connectedDevice: UsbDevice? = null,
        val phase: Phase = Phase.SYSTEM,
        val activeSession: UsbAudioDeviceSession? = null,
        val volume: UsbAppliedVolume = UsbAppliedVolume(),
        val userVolumeFraction: Float = 0.5f,
        val userMuted: Boolean = false,
        val generation: Long = 0L,
    ) {
        val enabled get() = phase == Phase.EXCLUSIVE
        val switching get() = phase == Phase.CLAIMING || phase == Phase.RELEASING
        val canChange get() = phase == Phase.SYSTEM || enabled
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MeloraUsbExclusive").apply { isDaemon = true }
    }
    private val mutableState = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = mutableState.asStateFlow()

    private var currentPlayerGain: Float = 1f
    private var detachSettleUntilMs: Long = 0L
    private var lastSystemVolume: SystemVolume? = null
    private var pendingVolume: UsbAudioDeviceSession? = null
    private var pendingFailure: UsbAudioDeviceSession? = null
    private class Preflight(val snapshot: Snapshot)
    @Volatile private var pendingPreflight: Preflight? = null
    // 仅在 USB 执行器访问，后续准备前先关闭旧的未接管连接。
    private var unclaimedConnection: UsbAudioDeviceManager.PreparedDevice? = null
    private var player: ExoPlayer? = null
    private var claimPlayback: UsbClaimPlayback? = null
    private var onOutputStopped: ((Boolean) -> Unit)? = null

    fun attach(context: Context, player: ExoPlayer, onOutputStopped: (interrupted: Boolean) -> Unit): Closeable {
        this.player = player
        this.onOutputStopped = onOutputStopped
        val appContext = context.applicationContext
        val current = UsbAudioDeviceManager.findPlaybackDevices(appContext).firstOrNull()
        synchronized(lock) {
            currentPlayerGain = 1f
            mutableState.value = mutableState.value.copy(connectedDevice = current)
        }
        val usbReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val device = UsbAudioDeviceManager.usbDeviceExtra(intent) ?: return
                val current = state.value
                if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                    if (current.phase != Phase.SYSTEM && current.phase != Phase.RELEASING) return
                    if (UsbAudioDeviceManager.isPlaybackDevice(device)) updateConnectedDevice(device)
                    return
                }
                if (current.connectedDevice?.deviceId != device.deviceId) return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        disable(interrupted = true)
                        updateConnectedDevice(UsbAudioDeviceManager.findPlaybackDevices(appContext)
                            .firstOrNull { it.deviceId != device.deviceId })
                    }
                    UsbAudioDeviceManager.ACTION_USB_PERMISSION -> {
                        if (current.phase != Phase.PERMISSION) return
                        if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                            startClaim(appContext, device)
                        } else disable()
                    }
                }
            }
        }
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbAudioDeviceManager.ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(appContext, usbReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)

        val volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val streamType = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
                if (streamType != AudioManager.STREAM_MUSIC) return
                onSystemMusicVolumeChanged(
                    appContext,
                    intent.getIntExtra(EXTRA_VOLUME_STREAM_PREV_VALUE, -1),
                    intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1),
                    routeChanged = intent.action == ACTION_STREAM_DEVICES_CHANGED,
                )
            }
        }
        val volumeFilter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(ACTION_STREAM_MUTE_CHANGED)
            addAction(ACTION_STREAM_DEVICES_CHANGED)
        }
        ContextCompat.registerReceiver(appContext, volumeReceiver, volumeFilter, ContextCompat.RECEIVER_EXPORTED)

        val volumeObserver = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                onSystemMusicVolumeChanged(appContext)
            }
        }
        try {
            appContext.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver)
        } catch (_: SecurityException) {
        }

        return Closeable {
            this.player = null
            this.onOutputStopped = null
            try {
                appContext.unregisterReceiver(usbReceiver)
            } catch (_: IllegalArgumentException) {
            }
            try {
                appContext.unregisterReceiver(volumeReceiver)
            } catch (_: IllegalArgumentException) {
            }
            try {
                appContext.contentResolver.unregisterContentObserver(volumeObserver)
            } catch (_: RuntimeException) {
            }
            disable()
        }
    }

    private fun updateConnectedDevice(device: UsbDevice?) = synchronized(lock) {
        mutableState.value = mutableState.value.copy(connectedDevice = device)
    }

    fun requestEnable(context: Context) {
        val current = state.value
        val device = current.connectedDevice ?: return
        if (current.phase != Phase.SYSTEM || player == null) return
        val appContext = context.applicationContext
        if (UsbAudioDeviceManager.hasPermission(appContext, device)) {
            startClaim(appContext, device)
        } else {
            mutableState.value = current.copy(phase = Phase.PERMISSION)
            if (!UsbAudioDeviceManager.requestPermission(appContext, device)) disable()
        }
    }

    private fun startClaim(context: Context, device: UsbDevice) {
        val player = player ?: return
        val current = state.value
        if (pendingPreflight?.snapshot === current) return
        val request = Preflight(current)
        pendingPreflight = request
        ioExecutor.execute {
            if (pendingPreflight !== request) return@execute
            unclaimedConnection?.close()
            val prepared = UsbAudioDeviceManager.prepareDevice(context, device)
            unclaimedConnection = prepared
            main.post ready@{
                val accepted = pendingPreflight === request
                if (accepted) pendingPreflight = null
                if (!accepted || state.value !== current || this.player !== player) {
                    if (prepared != null) ioExecutor.execute { releasePrepared(prepared) }
                    return@ready
                }
                if (prepared == null) disable() else claimPrepared(context, player, prepared)
            }
        }
    }

    private fun claimPrepared(context: Context, player: ExoPlayer, prepared: UsbAudioDeviceManager.PreparedDevice) {
        val current = state.value
        val generation = current.generation + 1
        mutableState.value = current.copy(phase = Phase.CLAIMING, generation = generation)
        // 预检期间可能自然切歌或用户开始播放。按实际停轨时的播放意图恢复。
        val rendering = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING
        val resume = if (rendering && player.playWhenReady) UsbClaimPlayback(player) else null
        claimPlayback = resume
        transferAfterStop(player.takeIf { rendering }) {
            if (unclaimedConnection === prepared) unclaimedConnection = null
            val session = prepared.use {
                if (state.value.generation != generation) return@transferAfterStop
                activateSession(context, it, generation)
            }
            main.post {
                if (claimPlayback === resume) claimPlayback = null
                if (state.value.generation != generation) return@post
                if (session == null) disable(interrupted = true)
                else if (!session.isClosing) resume?.resume()
            }
        }
    }

    fun onSessionSelection(player: Player) {
        claimPlayback?.select(player)
    }

    private fun releasePrepared(prepared: UsbAudioDeviceManager.PreparedDevice) {
        if (unclaimedConnection === prepared) unclaimedConnection = null
        prepared.close()
    }

    // 接管和交还都排在播放线程的停轨操作之后。服务销毁时由 release() 停轨。
    private fun transferAfterStop(player: ExoPlayer?, transfer: Runnable) {
        if (player == null) return ioExecutor.execute(transfer)
        player.stop()
        Handler(player.playbackLooper).post { ioExecutor.execute(transfer) }
    }

    private fun readSystemMusicVolume(context: Context): SystemVolume {
        val am = context.getSystemService(AudioManager::class.java)
            ?: return SystemVolume(step = 1, min = 0, max = 2, muted = false)
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(min, max)
        val muted = am.isStreamMute(AudioManager.STREAM_MUSIC) || cur <= min
        return SystemVolume(cur, min, max, muted)
    }

    private fun activateSession(
        context: Context, prepared: UsbAudioDeviceManager.PreparedDevice, generation: Long,
    ): UsbAudioDeviceSession? {
        // 接口被接管后系统音量会切换到其他设备，保留接管前的 USB 音量。
        val initial = readSystemMusicVolume(context)
        val session = prepared.claim() ?: return null
        if (state.value.generation == generation) {
            val gain = synchronized(lock) { currentPlayerGain }
            session.requestVolume(UsbVolumeRequest(initial.fraction, initial.muted, gain))
            session.applyRequestedVolume()
        }
        val postClaim = readSystemMusicVolume(context)
        synchronized(lock) {
            if (state.value.generation == generation) {
                detachSettleUntilMs = SystemClock.elapsedRealtime() + DETACH_SETTLE_MS
                lastSystemVolume = postClaim
                if (postClaim.muted && !initial.muted) {
                    session.requestVolume(UsbVolumeRequest(initial.fraction, true, currentPlayerGain))
                }
                mutableState.value = Snapshot(
                    connectedDevice = prepared.device,
                    phase = Phase.EXCLUSIVE,
                    activeSession = session,
                    volume = session.volume,
                    userVolumeFraction = initial.fraction,
                    userMuted = initial.muted || postClaim.muted,
                    generation = generation,
                )
                return session
            }
        }
        session.close()
        return null
    }

    private fun onSystemMusicVolumeChanged(
        context: Context,
        prevHint: Int = -1,
        curHint: Int = -1,
        routeChanged: Boolean = false,
    ) {
        val session = state.value.activeSession ?: return
        val current = readSystemMusicVolume(context)
        val step = if (routeChanged || curHint < 0) current.step else curHint.coerceIn(current.min, current.max)
        val observed = current.copy(step = step, muted = current.muted || step == current.min)
        synchronized(lock) {
            val snapshot = mutableState.value
            val previous = lastSystemVolume
            if (snapshot.activeSession !== session || observed == previous) return
            val next = observed.usbFraction(
                snapshot.userVolumeFraction,
                if (prevHint >= 0) prevHint else previous?.step,
                rebase = routeChanged || SystemClock.elapsedRealtime() < detachSettleUntilMs,
            ) ?: snapshot.userVolumeFraction.takeIf { !routeChanged && previous?.muted == true }
            // 路由通知只更新档位参照。保留待处理的取消静音边缘供下一次音量通知消费。
            lastSystemVolume = if (next == null && previous != null) observed.copy(muted = previous.muted) else observed
            if (next != null) setUserVolume(next, observed.muted)
        }
    }

    fun selectDsd(session: UsbAudioDeviceSession, key: PlaybackSignalKey, bitRate: Int, mode: DsdOutputMode) {
        val player = player ?: return
        if (state.value.activeSession !== session || player.currentMediaItem?.signalKey() != key) return
        session.confirmDsd(bitRate, mode)
    }

    fun setUserVolume(fraction: Float, muted: Boolean = fraction <= 0f) {
        val clamped = fraction.coerceIn(0f, 1f)
        synchronized(lock) {
            val prev = mutableState.value
            val session = prev.activeSession ?: return
            val next = prev.copy(userVolumeFraction = clamped, userMuted = muted || clamped <= 0f)
            if (prev == next) return
            scheduleVolume(session, next)
        }
    }

    fun setPlayerGain(session: UsbAudioDeviceSession, gain: Float) {
        synchronized(lock) {
            val snapshot = mutableState.value
            if (snapshot.activeSession !== session) return
            val clamped = gain.coerceIn(0f, 1f)
            if (clamped == currentPlayerGain) return
            currentPlayerGain = clamped
            scheduleVolume(session, snapshot)
        }
    }

    // 每个会话至多排队一个任务。读出后清空，控制传输期间的新请求会排到后面。
    private fun scheduleVolume(session: UsbAudioDeviceSession, snapshot: Snapshot) {
        session.requestVolume(UsbVolumeRequest(snapshot.userVolumeFraction, snapshot.userMuted, currentPlayerGain))
        mutableState.value = snapshot.copy(volume = session.volume)
        if (pendingVolume === session) return
        pendingVolume = session
        ioExecutor.execute {
            synchronized(lock) {
                if (pendingVolume !== session) return@execute
                pendingVolume = null
            }
            val volume = session.applyRequestedVolume()
            synchronized(lock) {
                val current = mutableState.value
                if (current.activeSession !== session || pendingVolume === session) return@execute
                mutableState.value = current.copy(volume = volume)
            }
            AudioOutputSignal.requestRefresh()
        }
    }

    fun disable(interrupted: Boolean = false) {
        pendingPreflight = null
        claimPlayback = null
        val toClose = synchronized(lock) {
            val prev = mutableState.value
            when (prev.phase) {
                Phase.SYSTEM, Phase.RELEASING -> return
                Phase.PERMISSION -> {
                    mutableState.value = prev.copy(phase = Phase.SYSTEM)
                    return
                }
                Phase.CLAIMING, Phase.EXCLUSIVE -> Unit
            }
            pendingVolume = null
            pendingFailure = null
            prev.activeSession?.beginClose()
            mutableState.value = Snapshot(prev.connectedDevice, Phase.RELEASING, generation = prev.generation + 1)
            prev.activeSession
        }
        // 不假定内核恢复后仍路由到耳机。退出或故障时保留曲目和位置，等待用户继续。
        player?.pause()
        transferAfterStop(player) {
            try {
                toClose?.close()
            } finally {
                synchronized(lock) { mutableState.value = mutableState.value.copy(phase = Phase.SYSTEM) }
            }
        }
        onOutputStopped?.invoke(interrupted)
    }

    fun onStreamFailure(session: UsbAudioDeviceSession) {
        synchronized(lock) {
            if (state.value.activeSession !== session || pendingFailure === session) return
            pendingFailure = session
            session.beginClose()
        }
        main.post {
            if (state.value.activeSession === session) disable(interrupted = true)
        }
    }
}

/** 接管停止解码期间，会话的显式切歌更新待恢复槽位。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbClaimPlayback(private val player: Player) {
    private data class Selection(val index: Int, val slot: PlaybackSlotKey)
    private var selection = currentSelection()

    fun select(player: Player) {
        if (this.player === player) selection = currentSelection()
    }

    fun resume() {
        if (selection != null && player.playWhenReady && player.playbackState == Player.STATE_IDLE &&
            player.playerError == null && selection == currentSelection()
        ) player.prepare()
    }

    private fun currentSelection() = player.currentMediaItem?.let { Selection(player.currentMediaItemIndex, it.playbackSlotKey()) }
}
