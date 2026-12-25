package com.leyu.melora.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider

@androidx.annotation.OptIn(UnstableApi::class)
internal fun selectUsbAltForFormat(
    descriptor: UsbAudioDescriptor,
    clockRates: IntArray,
    isHighSpeed: Boolean,
    format: Format,
): UsbAudioAltSetting? {
    if (format.sampleMimeType != MimeTypes.AUDIO_RAW || !Util.isEncodingLinearPcm(format.pcmEncoding)) {
        return null
    }
    val preferredBits = when (format.pcmEncoding) {
        C.ENCODING_PCM_16BIT -> 16
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
        else -> return null
    }
    return descriptor.selectBestPcmAlt(
        clockRates = clockRates,
        sampleRate = format.sampleRate,
        preferredBits = preferredBits,
        channels = format.channelCount,
        isHighSpeed = isHighSpeed,
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbDirectAudioOutputProvider(
    private val sessionProvider: () -> UsbAudioDeviceSession?,
    private val onDisconnected: () -> Unit,
) : AudioOutputProvider {
    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        val alt = matchAlt(formatConfig) ?: return AudioOutputProvider.FormatSupport.UNSUPPORTED
        val wireEncoding = subslotToEncoding(alt.subslotSize)
        val level = if (wireEncoding == formatConfig.format.pcmEncoding) {
            AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY
        } else {
            AudioOutputProvider.FORMAT_SUPPORTED_WITH_TRANSCODING
        }
        return AudioOutputProvider.FormatSupport.Builder()
            .setFormatSupportLevel(level)
            .build()
    }

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        val alt = matchAlt(formatConfig)
            ?: throw AudioOutputProvider.ConfigurationException("No matching exclusive USB PCM format")
        val encoding = subslotToEncoding(alt.subslotSize)
        val rate = formatConfig.format.sampleRate
        val channelMask = Util.getAudioTrackChannelConfig(alt.channels)
        val bufferSize = (rate / 3) * alt.channels * alt.subslotSize
        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(rate)
            .setChannelMask(channelMask)
            .setBufferSize(bufferSize)
            .setAudioAttributes(formatConfig.audioAttributes)
            .setAudioSessionId(formatConfig.audioSessionId)
            .setIsTunneling(false)
            .setIsOffload(false)
            .build()
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val session = sessionProvider() ?: throw AudioOutputProvider.InitializationException()
        val channels = Integer.bitCount(config.channelMask).coerceAtLeast(1)
        val preferredBits = when (config.encoding) {
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT -> 32
            else -> throw AudioOutputProvider.InitializationException()
        }
        val stream = session.openStream(config.sampleRate, preferredBits, channels)
            ?: throw AudioOutputProvider.InitializationException()
        return UsbDirectAudioOutput(
            bridge = RealUsbStreamBridge(session, stream),
            sessionId = config.audioSessionId,
            onDisconnected = onDisconnected,
        )
    }

    fun openDsdOutput(decision: DsdModeDecision, sessionId: Int): Pair<AudioOutputProvider.OutputConfig, UsbDirectAudioOutput>? {
        if (!decision.mode.isDirect) return null
        val session = sessionProvider() ?: return null
        val alt = session.descriptor.alts.getOrNull(decision.altIndex) ?: return null
        val stream = session.openDsdStream(decision) ?: return null
        val dsdByteRate = if (decision.mode.isNative) decision.usbSampleRate * 4 else decision.usbSampleRate * 2
        val encoding = subslotToEncoding(alt.subslotSize)
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(decision.usbSampleRate)
            .setChannelMask(Util.getAudioTrackChannelConfig(alt.channels))
            .setBufferSize((dsdByteRate / 5) * 2)
            .setAudioSessionId(sessionId)
            .setIsTunneling(false)
            .setIsOffload(false)
            .build()
        val output = UsbDirectAudioOutput(
            bridge = RealUsbStreamBridge(session, stream),
            sessionId = sessionId,
            onDisconnected = onDisconnected,
        )
        return config to output
    }

    override fun addListener(listener: AudioOutputProvider.Listener) = Unit
    override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
    override fun release() = Unit

    private fun matchAlt(formatConfig: AudioOutputProvider.FormatConfig): UsbAudioAltSetting? {
        if (formatConfig.enableTunneling || formatConfig.enableOffload) return null
        val session = sessionProvider() ?: return null
        return selectUsbAltForFormat(session.descriptor, session.clockRates, session.isHighSpeed, formatConfig.format)
    }

    private fun subslotToEncoding(subslot: Int): Int = when (subslot) {
        2 -> C.ENCODING_PCM_16BIT
        3 -> C.ENCODING_PCM_24BIT
        else -> C.ENCODING_PCM_32BIT
    }
}
