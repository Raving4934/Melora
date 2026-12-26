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
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Manages opt-in exclusive USB DAC ownership, hardware/software volume sync, and kernel driver handback. */
internal object UsbExclusiveAudio {
    private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    private const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
    private const val ACTION_STREAM_DEVICES_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"
    private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    private const val EXTRA_VOLUME_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
    private const val EXTRA_VOLUME_STREAM_PREV_VALUE = "android.media.EXTRA_VOLUME_STREAM_PREV_VALUE"
    private const val DETACH_SETTLE_MS = 600L

    data class Snapshot(
        val connectedDevice: UsbDevice? = null,
        val enabled: Boolean = false,
        val activeSession: UsbAudioDeviceSession? = null,
        val hardwareVolume: UsbHardwareVolume = UsbHardwareVolume.UNSUPPORTED,
        val userVolumeFraction: Float = 0.5f,
        val userMuted: Boolean = false,
        val generation: Long = 0L,
    )

    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MeloraUsbExclusive").apply { isDaemon = true }
    }
    private val mutableState = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = mutableState.asStateFlow()
    private val volumeListeners = CopyOnWriteArrayList<() -> Unit>()

    private var opSeq: Long = 0L
    private var currentPlayerGain: Float = 1f
    private var detachSettleUntilMs: Long = 0L
    private var lastSystemStep: Int = -1
    private var lastSystemMuted: Boolean = false
    private var volumeDirty = false
    private var volumeDispatchPending = false
    private var pendingPermission: Int? = null
    private var pendingFailure: UsbAudioDeviceSession? = null
    private var stopPlayback: (() -> Unit)? = null
    @Volatile private var returning: UsbAudioDeviceSession? = null
    val isHandingBackToKernel: Boolean get() = returning != null

    fun addVolumeListener(listener: () -> Unit) {
        volumeListeners.add(listener)
    }

    fun removeVolumeListener(listener: () -> Unit) {
        volumeListeners.remove(listener)
    }

    fun attach(context: Context, onOutputLost: () -> Unit): Closeable {
        stopPlayback = onOutputLost
        val appContext = context.applicationContext
        val current = UsbAudioDeviceManager.findAudioDevices(appContext).firstOrNull()
        synchronized(lock) {
            currentPlayerGain = 1f
            mutableState.value = mutableState.value.copy(connectedDevice = current)
        }
        val usbReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        val device = UsbAudioDeviceManager.usbDeviceExtra(intent) ?: return
                        if (!UsbAudioDeviceManager.isAudioDevice(device)) return
                        synchronized(lock) {
                            val prev = mutableState.value
                            if (prev.activeSession != null || prev.connectedDevice?.deviceId == device.deviceId) return
                            opSeq++
                            pendingPermission = null
                            mutableState.value = prev.copy(connectedDevice = device)
                        }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val device = UsbAudioDeviceManager.usbDeviceExtra(intent) ?: return
                        val prev = state.value
                        if (prev.connectedDevice?.deviceId != device.deviceId) return
                        if (prev.activeSession != null) onOutputLost()
                        disable()
                        val next = UsbAudioDeviceManager.findAudioDevices(appContext)
                            .firstOrNull { it.deviceId != device.deviceId }
                        synchronized(lock) {
                            mutableState.value = Snapshot(
                                connectedDevice = next,
                                generation = mutableState.value.generation,
                            )
                        }
                    }
                    UsbAudioDeviceManager.ACTION_USB_PERMISSION -> {
                        val device = UsbAudioDeviceManager.usbDeviceExtra(intent) ?: return
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        val seq = synchronized(lock) {
                            val prev = mutableState.value
                            if (pendingPermission != device.deviceId || prev.connectedDevice?.deviceId != device.deviceId) return
                            pendingPermission = null
                            if (!granted) return
                            ++opSeq
                        }
                        ioExecutor.execute { activateSession(appContext, device, seq) }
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
                when (intent.action) {
                    ACTION_STREAM_DEVICES_CHANGED -> {
                        val current = readSystemMusicVolume(appContext)
                        synchronized(lock) {
                            lastSystemStep = current.step
                            lastSystemMuted = current.muted
                        }
                    }
                    ACTION_VOLUME_CHANGED -> {
                        val prevHint = intent.getIntExtra(EXTRA_VOLUME_STREAM_PREV_VALUE, -1)
                        val curHint = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1)
                        onSystemMusicVolumeChanged(appContext, prevHint, curHint)
                    }
                    ACTION_STREAM_MUTE_CHANGED -> {
                        onSystemMusicVolumeChanged(appContext, -1, -1)
                    }
                }
            }
        }
        val volumeFilter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(ACTION_STREAM_MUTE_CHANGED)
            addAction(ACTION_STREAM_DEVICES_CHANGED)
        }
        ContextCompat.registerReceiver(appContext, volumeReceiver, volumeFilter, ContextCompat.RECEIVER_EXPORTED)

        val volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onSystemMusicVolumeChanged(appContext, -1, -1)
            }
        }
        try {
            appContext.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver)
        } catch (_: SecurityException) {
        }

        return Closeable {
            stopPlayback = null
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

    fun requestEnable(context: Context) {
        val appContext = context.applicationContext
        val device = state.value.connectedDevice ?: UsbAudioDeviceManager.findAudioDevices(appContext).firstOrNull() ?: return
        val granted = UsbAudioDeviceManager.hasPermission(appContext, device)
        val seq = synchronized(lock) {
            val prev = mutableState.value
            if (prev.activeSession != null || pendingPermission == device.deviceId) return
            mutableState.value = prev.copy(connectedDevice = device)
            if (!granted) pendingPermission = device.deviceId
            ++opSeq
        }
        if (granted) ioExecutor.execute { activateSession(appContext, device, seq) }
        else UsbAudioDeviceManager.requestPermission(appContext, device)
    }

    private fun readSystemMusicVolume(context: Context): SystemVolume {
        val am = context.getSystemService(AudioManager::class.java)
            ?: return SystemVolume(step = 7, min = 0, max = 15, muted = false, fraction = 0.5f)
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(min, max)
        val muted = am.isStreamMute(AudioManager.STREAM_MUSIC) || cur <= min
        val fraction = ((cur - min).toFloat() / (max - min).toFloat()).coerceIn(0f, 1f)
        return SystemVolume(step = cur, min = min, max = max, muted = muted, fraction = fraction)
    }

    private fun activateSession(context: Context, device: UsbDevice, seq: Long) {
        if (synchronized(lock) { seq != opSeq || mutableState.value.activeSession != null }) return
        // Capture current STREAM_MUSIC volume BEFORE claimInterface detaches snd-usb-audio.
        val initial = readSystemMusicVolume(context)
        val session = UsbAudioDeviceManager.openSession(context, device)
        if (session != null) {
            val cancelled = synchronized(lock) { seq != opSeq }
            if (cancelled) {
                session.beginClose()
                session.close()
                return
            }
            val gain = synchronized(lock) { currentPlayerGain }
            session.applyVolume(initial.fraction, initial.muted, gain)
        }
        val postClaim = readSystemMusicVolume(context)
        val stale = synchronized(lock) {
            if (seq != opSeq) return@synchronized true
            val prev = mutableState.value
            detachSettleUntilMs = SystemClock.elapsedRealtime() + DETACH_SETTLE_MS
            lastSystemStep = postClaim.step
            lastSystemMuted = postClaim.muted
            mutableState.value = Snapshot(
                connectedDevice = device,
                enabled = session != null,
                activeSession = session,
                hardwareVolume = session?.hardwareVolume ?: UsbHardwareVolume.UNSUPPORTED,
                userVolumeFraction = initial.fraction,
                userMuted = initial.muted,
                generation = prev.generation + 1L,
            )
            false
        }
        if (stale) {
            session?.beginClose()
            session?.close()
            return
        }
        if (session == null) stopOnFailure(seq) else notifyVolumeListeners()
    }

    private fun onSystemMusicVolumeChanged(context: Context, prevHint: Int, curHint: Int) {
        val current = readSystemMusicVolume(context)
        val now = SystemClock.elapsedRealtime()
        val next: Pair<Float, Boolean>? = synchronized(lock) {
            val prev = mutableState.value
            if (!prev.enabled || prev.activeSession == null || now < detachSettleUntilMs) {
                lastSystemStep = current.step
                lastSystemMuted = current.muted
                return@synchronized null
            }
            val effectiveStep = if (curHint >= 0) curHint.coerceIn(current.min, current.max) else current.step
            val effectivePrev = if (prevHint >= 0) prevHint else lastSystemStep
            if (effectiveStep == lastSystemStep && current.muted == lastSystemMuted) {
                return@synchronized null
            }
            lastSystemStep = effectiveStep
            lastSystemMuted = current.muted
            val span = (current.max - current.min).coerceAtLeast(1).toFloat()
            val stepDelta = 1f / span
            var targetFraction = ((effectiveStep - current.min).toFloat() / span).coerceIn(0f, 1f)
            if (effectivePrev >= 0) {
                if (effectiveStep < effectivePrev && targetFraction > prev.userVolumeFraction) {
                    targetFraction = (prev.userVolumeFraction - stepDelta).coerceAtLeast(0f)
                } else if (effectiveStep > effectivePrev && targetFraction < prev.userVolumeFraction) {
                    targetFraction = (prev.userVolumeFraction + stepDelta).coerceAtMost(1f)
                }
            }
            val targetMuted = current.muted || effectiveStep <= current.min || targetFraction <= 0f
            targetFraction to targetMuted
        }
        if (next != null) {
            setUserVolume(next.first, next.second)
        }
    }

    fun setUserVolume(fraction: Float, muted: Boolean = fraction <= 0f) {
        val clamped = fraction.coerceIn(0f, 1f)
        val effectiveMuted = muted || clamped <= 0f
        synchronized(lock) {
            val prev = mutableState.value
            mutableState.value = prev.copy(userVolumeFraction = clamped, userMuted = effectiveMuted)
        }
        scheduleVolumeApply()
        notifyVolumeListeners()
    }

    fun setPlayerGain(gain: Float) {
        val clamped = gain.coerceIn(0f, 1f)
        val hasSession = synchronized(lock) {
            currentPlayerGain = clamped
            mutableState.value.activeSession != null
        }
        if (hasSession) {
            scheduleVolumeApply()
            notifyVolumeListeners()
        }
    }

    private fun scheduleVolumeApply() {
        var dispatch = false
        var swApply: Triple<UsbAudioDeviceSession, Float, Boolean>? = null
        var swGain = 1f
        synchronized(lock) {
            val prev = mutableState.value
            val session = prev.activeSession ?: return
            val hw = session.hardwareVolume
            if (!hw.supported) {
                swApply = Triple(session, prev.userVolumeFraction, prev.userMuted)
                swGain = currentPlayerGain
            } else {
                val targetMuted = prev.userMuted || prev.userVolumeFraction <= 0f || currentPlayerGain <= 0f
                val targetDbQ8 = hw.fractionToDbQ8(prev.userVolumeFraction, currentPlayerGain)
                mutableState.value = prev.copy(
                    hardwareVolume = hw.copy(currentDbQ8 = targetDbQ8, muted = targetMuted),
                )
                volumeDirty = true
                if (!volumeDispatchPending) {
                    volumeDispatchPending = true
                    dispatch = true
                }
            }
        }
        swApply?.let { (session, frac, muted) ->
            // Software gain path is a lock-free atomic store; never blocks the main thread.
            session.applyVolume(frac, muted, swGain)
        }
        if (dispatch) {
            ioExecutor.execute(::drainPendingVolume)
        }
    }

    private fun drainPendingVolume() {
        try {
            while (true) {
                val request = synchronized(lock) {
                    if (!volumeDirty) {
                        volumeDispatchPending = false
                        return
                    }
                    volumeDirty = false
                    val prev = mutableState.value
                    val session = prev.activeSession ?: run {
                        volumeDispatchPending = false
                        return
                    }
                    arrayOf<Any>(session, prev.userVolumeFraction, prev.userMuted, currentPlayerGain)
                }
                val session = request[0] as UsbAudioDeviceSession
                val frac = request[1] as Float
                val muted = request[2] as Boolean
                val gain = request[3] as Float
                val updated = session.applyVolume(frac, muted, gain)
                synchronized(lock) {
                    val prev = mutableState.value
                    if (prev.activeSession === session) {
                        mutableState.value = prev.copy(hardwareVolume = updated)
                    }
                }
                notifyVolumeListeners()
            }
        } finally {
            var reschedule = false
            synchronized(lock) {
                if (volumeDirty && mutableState.value.activeSession != null) {
                    reschedule = true
                } else {
                    volumeDispatchPending = false
                }
            }
            if (reschedule) ioExecutor.execute(::drainPendingVolume)
        }
    }

    fun disable() {
        val toClose = synchronized(lock) {
            opSeq++
            pendingPermission = null
            pendingFailure = null
            volumeDirty = false
            val prev = mutableState.value
            val session = prev.activeSession ?: return
            returning = session
            session.beginClose()
            mutableState.value = prev.copy(
                enabled = false,
                activeSession = null,
                hardwareVolume = UsbHardwareVolume.UNSUPPORTED,
                generation = prev.generation + 1L,
            )
            session
        }
        ioExecutor.execute {
            try {
                toClose.close()
            } finally {
                if (returning === toClose) returning = null
            }
        }
    }

    // 在播放线程立即封住失效会话。主线程先停播，再解除独占，避免系统自动外放。
    fun onStreamFailure(session: UsbAudioDeviceSession) {
        val seq = synchronized(lock) {
            if (mutableState.value.activeSession !== session || pendingFailure === session) return
            pendingFailure = session
            session.beginClose()
            opSeq
        }
        stopOnFailure(seq)
    }

    private fun stopOnFailure(seq: Long) {
        val generation = state.value.generation
        Handler(Looper.getMainLooper()).post {
            if (synchronized(lock) { seq != opSeq || state.value.generation != generation }) return@post
            stopPlayback?.invoke()
            disable()
        }
    }

    private fun notifyVolumeListeners() {
        volumeListeners.forEach { it() }
    }

    private data class SystemVolume(
        val step: Int,
        val min: Int,
        val max: Int,
        val muted: Boolean,
        val fraction: Float,
    )
}
