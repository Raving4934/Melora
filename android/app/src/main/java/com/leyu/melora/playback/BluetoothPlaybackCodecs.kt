package com.leyu.melora.playback

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 只记录系统报告的当前 A2DP 编码，以实际音轨路由匹配设备。 */
internal object BluetoothPlaybackCodecs {
    // AOSP 保护的系统广播。SDK 33 起公开其 BluetoothCodecStatus 数据类型。
    private const val CODEC_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
    private val codecs = MutableStateFlow<Map<String, String>>(emptyMap())
    val state = codecs.asStateFlow()

    fun keyForRoute(device: AudioDeviceInfo?): String? =
        if (Build.VERSION.SDK_INT >= 33 && device?.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
            device.address.codecKey()
        } else null

    fun watch(context: Context): Closeable? {
        if (Build.VERSION.SDK_INT < 33) return null
        val receiver = A2dpCodecReceiver()
        val filter = IntentFilter(CODEC_CHANGED).apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(
                context, receiver, filter, Manifest.permission.BLUETOOTH_PRIVILEGED,
                null, ContextCompat.RECEIVER_EXPORTED,
            )
        } catch (_: SecurityException) {
            return null
        }
        return Closeable {
            context.unregisterReceiver(receiver)
            codecs.value = emptyMap()
        }
    }

    @RequiresApi(33)
    private class A2dpCodecReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                    codecs.value = emptyMap()
                }
                return
            }
            val key = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                ?.address?.codecKey() ?: return
            when (intent.action) {
                CODEC_CHANGED -> {
                    val label = intent.getParcelableExtra(BluetoothCodecStatus.EXTRA_CODEC_STATUS, BluetoothCodecStatus::class.java)
                        ?.codecConfig?.label()
                    codecs.update { previous -> if (label == null) previous - key else previous + (key to label) }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    if (state == BluetoothProfile.STATE_DISCONNECTED) codecs.update { it - key }
                }
            }
        }
    }

    private fun String.codecKey(): String? = uppercase().takeIf {
        it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" && BluetoothAdapter.checkBluetoothAddress(it)
    }?.sha256Hex(16)

    @RequiresApi(33)
    @Suppress("DEPRECATION")
    private fun BluetoothCodecConfig.label() = label(
        codecType, if (Build.VERSION.SDK_INT >= 35) extendedCodecType?.codecName else null,
    )

    @RequiresApi(33)
    @Suppress("DEPRECATION")
    internal fun label(codecType: Int, vendorName: String?): String? = when (codecType) {
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX -> "aptX"
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> "LDAC"
        BluetoothCodecConfig.SOURCE_CODEC_TYPE_LC3 -> "LC3"
        else -> vendorName?.trim()?.takeUnless {
            it.isBlank() || it.equals("unknown", true) || it.equals("invalid", true)
        }
    }
}
