package com.leyu.melora.playback

import androidx.annotation.StringRes
import com.leyu.melora.R

internal enum class AudioOutputMode(val storageValue: String, @StringRes val title: Int, @StringRes val hint: Int) {
    Auto("auto", R.string.audio_output_mode_auto, R.string.audio_output_auto_hint),
    HiRes("hi-res", R.string.audio_output_mode_hi_res, R.string.audio_output_hi_res_hint),
    BitPerfect("bit-perfect", R.string.audio_output_mode_bit_perfect, R.string.audio_output_usb_volume_hint);

    companion object {
        fun restore(value: String?, fallback: AudioOutputMode = Auto): AudioOutputMode =
            entries.firstOrNull { it.storageValue == value } ?: fallback
    }
}
