package com.leyu.melora.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 同一 USB 连接只询问一次。授权不持久化，不会随备份转移到别的设备。 */
internal object UsbDirectOutput {
    data class Endpoint(val id: Int, val type: Int, val address: String)

    class Request(val deviceId: Int, val granted: Boolean? = null)
    private class Connected(val endpoint: Endpoint, var request: Request? = null)

    private val connected = mutableMapOf<Int, Connected>()
    private val mutableRequest = MutableStateFlow<Request?>(null)
    val request = mutableRequest.asStateFlow()

    @Synchronized
    fun added(endpoint: Endpoint) {
        if (connected[endpoint.id]?.endpoint == endpoint) return
        removed(endpoint.id)
        connected[endpoint.id] = Connected(endpoint)
    }

    @Synchronized
    fun removed(id: Int) {
        connected.remove(id)
        if (request.value?.deviceId == id) mutableRequest.value = null
    }

    @Synchronized
    fun allowed(endpoint: Endpoint): Boolean {
        val device = connected[endpoint.id]?.takeIf { it.endpoint == endpoint }
        if (device == null) {
            // 当前策略已识别为不同端点时，不能继续依赖旧 ID 的授权。
            removed(endpoint.id)
            return false
        }
        val current = device.request ?: Request(endpoint.id).also { device.request = it }
        mutableRequest.value = current
        return current.granted == true
    }

    /** 返回本次连接的对象，供在途的 mixer 操作核对端口是否重连。 */
    @Synchronized
    fun connection(endpoint: Endpoint): Endpoint? =
        connected[endpoint.id]?.endpoint?.takeIf { it == endpoint }

    @Synchronized
    fun granted(endpoint: Endpoint): Boolean =
        connected[endpoint.id]?.takeIf { it.endpoint == endpoint }?.request?.granted == true

    @Synchronized
    fun answer(current: Request, granted: Boolean) {
        val device = connected[current.deviceId] ?: return
        if (request.value !== current || device.request !== current) return
        val answered = Request(current.deviceId, granted)
        device.request = answered
        mutableRequest.value = answered
    }

    @Synchronized
    fun reset() {
        connected.clear()
        mutableRequest.value = null
    }
}

/** 系统偏好按媒体路由和 UID 生效。播放器只为即将建立的 USB 输出请求匹配的配置。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbPcmMixer(context: Context) {
    class Selection(
        val deviceId: Int,
        val format: AudioFormat,
        val bitPerfect: Boolean,
    )

    internal class ClearAttempts {
        private var remaining = 2

        fun take(retry: Boolean = false): Boolean {
            if (remaining == 0) return retry
            remaining--
            return true
        }
    }

    private val platform = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        context.getSystemService(AudioManager::class.java)?.let(::Platform)
    } else null

    val selection: Selection?
        get() = if (Build.VERSION.SDK_INT >= 34) platform?.selection else null

    fun <T : Any> open(config: AudioOutputProvider.OutputConfig, exact: Boolean, clean: Boolean, create: () -> T): T {
        if (Build.VERSION.SDK_INT < 34 || platform == null) return create()
        return platform.open(config, exact, clean, create)
    }

    fun needsReopen(clean: Boolean, encoding: Int) = Build.VERSION.SDK_INT >= 34 && platform?.needsReopen(clean, encoding) == true

    fun observedConnection(device: AudioDeviceInfo): UsbDirectOutput.Endpoint? =
        if (Build.VERSION.SDK_INT >= 34) device.usbEndpoint()?.let(UsbDirectOutput::connection) else null

    fun watchOutput(handler: Handler, onOutputChanged: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 34) platform?.watchOutput(handler, onOutputChanged)
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= 34) platform?.release()
    }

    /** 播放中的 AudioTrack 必须命中系统接受的格式和当前 USB 路由。 */
    fun isActive(track: AudioTrack, selection: Selection): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && platform?.isActive(track, selection) == true

    /** 旧 AudioTrack 可能异步释放，只能清除同一次申请。 */
    fun clear(selection: Selection? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) platform?.clear(selection)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private class Platform(private val manager: AudioManager) {
        private class Preference(
            val selection: Selection,
            val device: AudioDeviceInfo,
            val endpoint: UsbDirectOutput.Endpoint,
            val attributes: AudioAttributes,
            val mixer: AudioMixerAttributes,
        ) {
            val clearAttempts = ClearAttempts()
        }

        private var active: Preference? = null
        private var pendingClear: Preference? = null
        val selection get() = active?.selection

        private var deviceCallback: AudioDeviceCallback? = null
        private var mixerListener: AudioManager.OnPreferredMixerAttributesChangedListener? = null
        private var directDevice: UsbDirectOutput.Endpoint? = null
        private var directEncoding = AudioFormat.ENCODING_INVALID
        private var requestedDirect = false

        fun watchOutput(handler: Handler, onOutputChanged: () -> Unit) {
            if (deviceCallback != null) return
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (deviceCallback !== this) return
                    addedDevices.forEach { it.usbEndpoint()?.let(UsbDirectOutput::added) }
                    onOutputChanged()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (deviceCallback !== this) return
                    removedDevices.forEach { device ->
                        val endpoint = device.usbEndpoint() ?: return@forEach
                        UsbDirectOutput.removed(endpoint.id)
                        if (pendingClear?.endpoint?.id == endpoint.id) pendingClear = null
                    }
                    onOutputChanged()
                }
            }
            deviceCallback = callback
            try {
                manager.registerAudioDeviceCallback(callback, handler)
            } catch (error: RuntimeException) {
                deviceCallback = null
                Log.w(TAG, "监听 USB 音频设备失败", error)
                return
            }
            // 回调首批设备上报可能排在首次建轨之后，先基于同一监听期间的设备快照建档。
            try {
                callback.onAudioDevicesAdded(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            } catch (error: RuntimeException) {
                Log.w(TAG, "读取 USB 音频设备失败", error)
            }
            val listener = object : AudioManager.OnPreferredMixerAttributesChangedListener {
                override fun onPreferredMixerAttributesChanged(
                    attributes: AudioAttributes,
                    device: AudioDeviceInfo,
                    mixerAttributes: AudioMixerAttributes?,
                ) {
                    val current = active ?: pendingClear ?: return
                    if (mixerListener !== this || current.attributes.usage != attributes.usage ||
                        current.endpoint != device.usbEndpoint()
                    ) return
                    if (pendingClear === current) forgetIfReplaced(current)
                    onOutputChanged()
                }
            }
            try {
                manager.addOnPreferredMixerAttributesChangedListener({ handler.post(it) }, listener)
                mixerListener = listener
            } catch (error: RuntimeException) {
                Log.w(TAG, "监听 USB 混音配置失败", error)
            }
        }

        fun release() {
            clear(retry = true)
            val callback = deviceCallback ?: return
            val listener = mixerListener
            deviceCallback = null
            mixerListener = null
            try {
                listener?.let(manager::removeOnPreferredMixerAttributesChangedListener)
            } finally {
                try {
                    manager.unregisterAudioDeviceCallback(callback)
                } finally {
                    UsbDirectOutput.reset()
                }
            }
        }

        private fun allowed(endpoint: UsbDirectOutput.Endpoint) =
            mixerListener != null && UsbDirectOutput.allowed(endpoint)

        fun needsReopen(clean: Boolean, encoding: Int): Boolean {
            if (active?.let { UsbDirectOutput.connection(it.endpoint) !== it.endpoint } == true) return true
            val endpoint = directDevice ?: return false
            val connected = UsbDirectOutput.connection(endpoint)
            if (connected != null && connected !== endpoint) return true
            val wanted = clean && encoding == directEncoding && allowed(endpoint)
            return if (selection?.bitPerfect == true) !wanted else wanted && !requestedDirect
        }

        @Synchronized
        fun <T : Any> open(config: AudioOutputProvider.OutputConfig, exact: Boolean, clean: Boolean, create: () -> T): T {
            directDevice = null
            requestedDirect = false
            val candidates = try {
                candidates(config, exact, clean)
            } catch (error: RuntimeException) {
                Log.w(TAG, "查询 USB 音频配置失败", error)
                emptyList()
            }
            if (!clear(retry = true)) return create()
            for (preference in candidates) {
                val accepted = try {
                    manager.setPreferredMixerAttributes(preference.attributes, preference.device, preference.mixer)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "设置 USB 音频配置失败", error)
                    false
                }
                if (!accepted) continue
                active = preference
                try {
                    return create()
                } catch (error: Exception) {
                    val cleared = clear()
                    if (error !is AudioOutputProvider.InitializationException && error !is IllegalStateException) throw error
                    if (!cleared) break
                }
            }
            return create()
        }

        private fun candidates(config: AudioOutputProvider.OutputConfig, exact: Boolean, clean: Boolean): List<Preference> {
            if (config.isTunneling || config.isOffload ||
                config.sampleRate <= 0 || config.channelMask == AudioFormat.CHANNEL_INVALID ||
                !isPcmEncoding(config.encoding)
            ) {
                return emptyList()
            }
            val attributes = config.audioAttributes.platformAudioAttributes
            if (attributes.usage != AudioAttributes.USAGE_MEDIA) return emptyList()
            val device = manager.getAudioDevicesForAttributes(attributes).singleOrNull() ?: return emptyList()
            val endpoint = device.usbEndpoint()?.let(UsbDirectOutput::connection) ?: return emptyList()
            val format = AudioFormat.Builder()
                .setEncoding(config.encoding)
                .setSampleRate(config.sampleRate)
                .setChannelMask(config.channelMask)
                .build()
            val supported = manager.getSupportedMixerAttributes(device)
            val direct = if (exact) matchingUsbMixer(supported, format, true) else null
            directDevice = endpoint.takeIf { direct != null }
            directEncoding = config.encoding
            requestedDirect = direct != null && clean && allowed(endpoint)
            val preferred = direct.takeIf { requestedDirect }
            val ordinary = matchingUsbMixer(supported, format, false)
            return listOfNotNull(preferred, ordinary).map { mixer ->
                Preference(Selection(device.id, mixer.format, mixer === preferred), device, endpoint, attributes, mixer)
            }
        }

        @Synchronized
        fun isActive(track: AudioTrack, selection: Selection): Boolean {
            val current = active?.takeIf { it.selection === selection } ?: return false
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING || !track.format.matchesPcm(selection.format) ||
                UsbDirectOutput.connection(current.endpoint) !== current.endpoint ||
                (selection.bitPerfect && !UsbDirectOutput.granted(current.endpoint))
            ) return false
            return try {
                val routedDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    track.routedDevices.singleOrNull()
                } else {
                    track.routedDevice
                }
                routedDevice?.usbEndpoint() == current.endpoint &&
                    manager.getAudioDevicesForAttributes(current.attributes).singleOrNull()?.usbEndpoint() == current.endpoint &&
                    matchesPreferred(current)
            } catch (error: RuntimeException) {
                Log.w(TAG, "验证 USB 音频路由失败", error)
                false
            }
        }

        private fun matchesPreferred(current: Preference): Boolean =
            manager.getPreferredMixerAttributes(current.attributes, current.device)?.let {
                it.mixerBehavior == current.mixer.mixerBehavior && it.format.matchesPcm(current.selection.format)
            } == true

        private fun forgetIfReplaced(current: Preference) {
            try {
                if (!matchesPreferred(current)) pendingClear = null
            } catch (error: RuntimeException) {
                Log.w(TAG, "检查待清除的 USB 音频配置失败", error)
            }
        }

        @Synchronized
        fun clear(selection: Selection? = null, retry: Boolean = false): Boolean {
            val current = active ?: pendingClear ?: return true
            if (selection != null && selection !== current.selection) return true

            active = null
            pendingClear = current
            if (UsbDirectOutput.connection(current.endpoint) !== current.endpoint) {
                pendingClear = null
                return true
            }
            // 曲末轮询最多尝试两次。新建输出或释放播放器时再检查一次。
            if (!current.clearAttempts.take(retry)) return false
            val cleared = try {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.usbEndpoint() == current.endpoint } ||
                    !matchesPreferred(current) ||
                    manager.clearPreferredMixerAttributes(current.attributes, current.device) ||
                    !matchesPreferred(current)
            } catch (error: RuntimeException) {
                Log.w(TAG, "清除 USB 音频配置失败", error)
                false
            }
            if (cleared) pendingClear = null
            return cleared
        }
    }

    private companion object {
        const val TAG = "MeloraUsbPcm"
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal fun matchingUsbMixer(
    supported: List<AudioMixerAttributes>,
    format: AudioFormat,
    bitPerfect: Boolean,
): AudioMixerAttributes? {
    val behavior = if (bitPerfect) AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
    else AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT
    return supported.firstOrNull { it.mixerBehavior == behavior && it.format.matchesPcm(format) }
}

@RequiresApi(28)
private fun AudioDeviceInfo.usbEndpoint(): UsbDirectOutput.Endpoint? =
    if (isSink && isUsbOutput()) UsbDirectOutput.Endpoint(id, type, address) else null

private fun AudioFormat.matchesPcm(other: AudioFormat): Boolean =
    encoding == other.encoding && sampleRate == other.sampleRate &&
        channelMask == other.channelMask && channelIndexMask == other.channelIndexMask

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun isPcmEncoding(encoding: Int): Boolean = when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED,
    AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_8BIT -> true
    else -> false
}
