package com.leyu.melora.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider

/** 同一 USB 连接只询问一次。授权不持久化，不会随备份转移到别的设备。 */
internal object UsbDirectOutput {
    class Request(val deviceId: Int, val granted: Boolean? = null)
    val request = kotlinx.coroutines.flow.MutableStateFlow<Request?>(null)

    fun allowed(id: Int): Boolean {
        val current = request.value
        if (current?.deviceId == id) return current.granted == true
        request.value = Request(id)
        return false
    }

    fun answer(current: Request, granted: Boolean) {
        request.compareAndSet(current, Request(current.deviceId, granted))
    }

    fun reset() { request.value = null }
}

/** 系统偏好按媒体路由和 UID 生效。播放器只为即将建立的 USB 输出请求匹配的配置。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbPcmMixer(context: Context) {
    class Selection(
        val deviceId: Int,
        val format: AudioFormat,
        val bitPerfect: Boolean,
    )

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
            val attributes: AudioAttributes,
            val mixer: AudioMixerAttributes,
        )

        private var active: Preference? = null
        val selection get() = active?.selection

        private var directDevice: Int? = null
        private var directEncoding = AudioFormat.ENCODING_INVALID
        private var requestedDirect = false

        fun needsReopen(clean: Boolean, encoding: Int): Boolean {
            val id = directDevice ?: return false
            val wanted = clean && encoding == directEncoding && UsbDirectOutput.allowed(id)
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
            clear()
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
                    clear()
                    if (error !is AudioOutputProvider.InitializationException && error !is IllegalStateException) throw error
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
            if (device.type != AudioDeviceInfo.TYPE_USB_DEVICE && device.type != AudioDeviceInfo.TYPE_USB_HEADSET) {
                return emptyList()
            }
            val format = AudioFormat.Builder()
                .setEncoding(config.encoding)
                .setSampleRate(config.sampleRate)
                .setChannelMask(config.channelMask)
                .build()
            val supported = manager.getSupportedMixerAttributes(device)
            val direct = if (exact) matchingUsbMixer(supported, format, true) else null
            directDevice = direct?.let { device.id }
            directEncoding = config.encoding
            requestedDirect = direct != null && clean && UsbDirectOutput.allowed(device.id)
            val preferred = direct.takeIf { requestedDirect }
            val ordinary = matchingUsbMixer(supported, format, false)
            return listOfNotNull(preferred, ordinary).map { mixer ->
                Preference(Selection(device.id, mixer.format, mixer === preferred), device, attributes, mixer)
            }
        }

        @Synchronized
        fun isActive(track: AudioTrack, selection: Selection): Boolean {
            val current = active?.takeIf { it.selection === selection } ?: return false
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING || !track.format.matchesPcm(selection.format)) return false
            return try {
                val routedDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    track.routedDevices.singleOrNull()
                } else {
                    track.routedDevice
                }
                routedDevice?.id == selection.deviceId &&
                    manager.getAudioDevicesForAttributes(current.attributes).singleOrNull()?.id == selection.deviceId &&
                    manager.getPreferredMixerAttributes(current.attributes, current.device)?.let {
                        it.mixerBehavior == current.mixer.mixerBehavior && it.format.matchesPcm(selection.format)
                    } == true
            } catch (error: RuntimeException) {
                Log.w(TAG, "验证 USB 音频路由失败", error)
                false
            }
        }

        @Synchronized
        fun clear(selection: Selection? = null) {
            val current = active ?: return
            if (selection != null && selection !== current.selection) return
            active = null
            try {
                manager.clearPreferredMixerAttributes(current.attributes, current.device)
            } catch (error: RuntimeException) {
                Log.w(TAG, "清除 USB 音频配置失败", error)
            }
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

private fun AudioFormat.matchesPcm(other: AudioFormat): Boolean =
    encoding == other.encoding && sampleRate == other.sampleRate &&
        channelMask == other.channelMask && channelIndexMask == other.channelIndexMask

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun isPcmEncoding(encoding: Int): Boolean = when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED,
    AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_8BIT -> true
    else -> false
}
