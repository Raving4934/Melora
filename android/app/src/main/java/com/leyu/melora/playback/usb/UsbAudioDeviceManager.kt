package com.leyu.melora.playback.usb

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.io.Closeable

internal object UsbAudioDeviceManager {
    private const val TAG = "MeloraUsbAudio"
    private const val EBUSY = 16
    private const val AUDIO_STREAMING = 2
    const val ACTION_USB_PERMISSION = "com.leyu.melora.action.USB_AUDIO_PERMISSION"

    fun findPlaybackDevices(context: Context): List<UsbDevice> {
        val manager = context.getSystemService(UsbManager::class.java) ?: return emptyList()
        return manager.deviceList.values.filter(::isPlaybackDevice)
    }

    fun hasPermission(context: Context, device: UsbDevice): Boolean = try {
        context.getSystemService(UsbManager::class.java)?.hasPermission(device) == true
    } catch (_: SecurityException) {
        false
    }

    fun requestPermission(context: Context, device: UsbDevice): Boolean {
        val manager = context.getSystemService(UsbManager::class.java) ?: return false
        return try {
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            manager.requestPermission(device, PendingIntent.getBroadcast(context, device.deviceId, intent, flags))
            true
        } catch (error: RuntimeException) {
            Log.w(TAG, "无法请求 USB 授权", error)
            false
        }
    }

    fun prepareDevice(context: Context, device: UsbDevice): PreparedDevice? {
        val manager = context.getSystemService(UsbManager::class.java) ?: return null
        var connection: UsbDeviceConnection? = null
        try {
            if (!manager.hasPermission(device)) return null
            val opened = manager.openDevice(device) ?: return null
            connection = opened
            val parsed = opened.rawDescriptors?.let(NativeUsbAudio::parseDescriptor) ?: return null
            val playable = parsed.alts.filter { it.isPlayable() }
            if (playable.isEmpty()) return null
            val interfaces = (0 until device.interfaceCount).map(device::getInterface)
            val targets = (listOf(parsed.acIface) + playable.map { it.ifaceNum })
                .filter { it >= 0 }.distinct().map { id -> interfaces.firstOrNull { it.id == id } ?: return null }
            val prepared = PreparedDevice(device, opened, parsed.copy(alts = playable), targets)
            connection = null
            return prepared
        } catch (error: RuntimeException) {
            Log.w(TAG, "读取 USB 音频描述符失败", error)
            return null
        } finally {
            connection?.close()
        }
    }

    /** 先读取描述符，再在系统音轨停止后接管同一条连接。 */
    internal class PreparedDevice(
        val device: UsbDevice,
        private var connection: UsbDeviceConnection?,
        private val parsed: UsbAudioDescriptor,
        private val targets: List<UsbInterface>,
    ) : Closeable {
        fun claim(): UsbAudioDeviceSession? {
            val opened = connection ?: return null
            connection = null
            val claimed = mutableListOf<UsbInterface>()
            var handedOff = false
            try {
                for (usbIf in targets) {
                    if (!opened.claimInterface(usbIf, true)) {
                        Log.w(TAG, "无法独占 USB 接口 if=${usbIf.id}")
                        return null
                    }
                    claimed.add(usbIf)
                }
                val fd = opened.fileDescriptor
                val descriptor = parsed.resolveClocks(
                    readPin = { NativeUsbAudio.nativeClockPin(fd, parsed.acIface, it) },
                    readRates = { NativeUsbAudio.nativeQueryClockRates(fd, parsed.acIface, it) },
                )
                if (descriptor.alts.none { it.sampleRates.isNotEmpty() }) return null
                return UsbAudioDeviceSession(
                    device, opened, claimed, descriptor, NativeUsbAudio.nativeGetBusSpeed(fd),
                    NativeUsbAudio.queryVolume(fd, descriptor.uacVersion, descriptor.acIface, descriptor.featureId),
                ).also { handedOff = true }
            } catch (error: RuntimeException) {
                Log.w(TAG, "打开 USB 音频会话失败", error)
                return null
            } finally {
                if (!handedOff) releaseConnection(opened, claimed)
            }
        }

        override fun close() {
            val opened = connection
            connection = null
            opened?.close()
        }
    }

    private fun UsbAudioAltSetting.isPlayable(): Boolean =
        (uacVersion == 2 || sampleRates.isNotEmpty()) &&
            (isIntegerPcm || formatFlags == UsbFormatFlags.RAW_DATA && channels == 2 && subslotSize == 4 && bitResolution == 32)

    // 接管中断与正常退出按相同顺序释放已接管的接口，再请求内核重绑。
    fun releaseConnection(connection: UsbDeviceConnection, claimed: List<UsbInterface>) {
        try {
            val fd = connection.fileDescriptor
            for (usbIf in claimed.asReversed()) {
                try {
                    connection.releaseInterface(usbIf)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "释放 USB 接口失败 if=${usbIf.id}", error)
                }
            }
            for (usbIf in claimed) {
                val rc = NativeUsbAudio.nativeRebindKernelDriver(fd, usbIf.id)
                if (rc != 0 && rc != -EBUSY) Log.w(TAG, "重绑内核驱动失败 if=${usbIf.id} rc=$rc")
            }
        } finally {
            connection.close()
        }
    }

    fun usbDeviceExtra(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    fun isPlaybackDevice(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any { idx ->
            val usbIf = device.getInterface(idx)
            usbIf.interfaceClass == UsbConstants.USB_CLASS_AUDIO && usbIf.interfaceSubclass == AUDIO_STREAMING &&
                (0 until usbIf.endpointCount).any { index ->
                    val endpoint = usbIf.getEndpoint(index)
                    endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && endpoint.direction == UsbConstants.USB_DIR_OUT
                }
        }
}
