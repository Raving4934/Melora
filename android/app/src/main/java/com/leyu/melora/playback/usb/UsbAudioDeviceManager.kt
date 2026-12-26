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

internal object UsbAudioDeviceManager {
    private const val TAG = "MeloraUsbAudio"
    private const val EBUSY = 16
    const val ACTION_USB_PERMISSION = "com.leyu.melora.action.USB_AUDIO_PERMISSION"

    fun findAudioDevices(context: Context): List<UsbDevice> {
        val manager = context.getSystemService(UsbManager::class.java) ?: return emptyList()
        return manager.deviceList.values.filter(::isAudioDevice)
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

    fun openSession(context: Context, device: UsbDevice): UsbAudioDeviceSession? {
        val manager = context.getSystemService(UsbManager::class.java) ?: return null
        var connection: UsbDeviceConnection? = null
        val claimed = mutableListOf<UsbInterface>()
        var handedOff = false
        try {
            if (!manager.hasPermission(device)) return null
            connection = manager.openDevice(device) ?: return null
            val raw = connection.rawDescriptors ?: return null
            val parsed = NativeUsbAudio.parseDescriptor(raw) ?: return null
            val targets = (listOf(parsed.acIface) + parsed.alts.map { it.ifaceNum })
                .filter { it >= 0 }
                .distinct()
            if (targets.isEmpty()) return null
            for (ifaceId in targets) {
                val usbIf = (0 until device.interfaceCount)
                    .map { device.getInterface(it) }
                    .firstOrNull { it.id == ifaceId } ?: return null
                if (!connection.claimInterface(usbIf, true)) {
                    Log.w(TAG, "无法独占 USB 接口 if=$ifaceId")
                    return null
                }
                claimed.add(usbIf)
            }
            val fd = connection.fileDescriptor
            val descriptor = parsed.resolveClocks(
                readPin = { NativeUsbAudio.nativeClockPin(fd, parsed.acIface, it) },
                readRates = { NativeUsbAudio.nativeQueryClockRates(fd, parsed.acIface, it) },
            )
            if (descriptor.alts.none { it.sampleRates.isNotEmpty() }) return null
            val session = UsbAudioDeviceSession(
                device, connection, claimed, descriptor, NativeUsbAudio.nativeGetBusSpeed(fd),
                NativeUsbAudio.queryVolume(fd, descriptor.uacVersion, descriptor.acIface, descriptor.featureId),
            )
            handedOff = true
            return session
        } catch (error: RuntimeException) {
            Log.w(TAG, "打开 USB 音频会话失败", error)
            return null
        } finally {
            if (!handedOff && connection != null) releaseConnection(connection, claimed)
        }
    }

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

    fun isAudioDevice(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any { idx ->
            device.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_AUDIO
        }
}
