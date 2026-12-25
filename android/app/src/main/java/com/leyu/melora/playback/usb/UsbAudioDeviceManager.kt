package com.leyu.melora.playback.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.Closeable

internal object UsbAudioDeviceManager {
    private const val TAG = "MeloraUsbAudio"
    const val ACTION_USB_PERMISSION = "com.leyu.melora.action.USB_AUDIO_PERMISSION"

    fun findAudioDevices(context: Context): List<UsbDevice> {
        val manager = context.getSystemService(UsbManager::class.java) ?: return emptyList()
        return manager.deviceList.values.filter { device ->
            (0 until device.interfaceCount).any { idx ->
                device.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_AUDIO
            }
        }
    }

    fun hasPermission(context: Context, device: UsbDevice): Boolean =
        context.getSystemService(UsbManager::class.java)?.hasPermission(device) == true

    fun requestPermission(context: Context, device: UsbDevice) {
        val manager = context.getSystemService(UsbManager::class.java) ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
        manager.requestPermission(device, pending)
    }

    fun openSession(context: Context, device: UsbDevice): UsbAudioDeviceSession? {
        val manager = context.getSystemService(UsbManager::class.java) ?: return null
        if (!manager.hasPermission(device)) return null
        val connection = manager.openDevice(device) ?: return null
        val claimed = mutableListOf<UsbInterface>()
        var handedOff = false
        try {
            val raw = connection.rawDescriptors ?: return null
            val descriptor = NativeUsbAudio.parseDescriptor(raw) ?: return null
            val targets = listOf(descriptor.acIface, descriptor.asOutIface).filter { it >= 0 }.distinct()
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
            val busSpeed = NativeUsbAudio.nativeGetBusSpeed(fd)
            val clockRates = if (descriptor.uacVersion == 2 && descriptor.clockId >= 0) {
                NativeUsbAudio.nativeQueryClockRates(fd, descriptor.acIface, descriptor.clockId)
            } else {
                IntArray(0)
            }
            val volume = NativeUsbAudio.queryVolume(
                fd = fd,
                uacVersion = descriptor.uacVersion,
                acIface = descriptor.acIface,
                featureId = descriptor.featureId,
            )
            val session = UsbAudioDeviceSession(
                device = device,
                connection = connection,
                claimedInterfaces = claimed.toList(),
                descriptor = descriptor,
                busSpeed = busSpeed,
                clockRates = clockRates,
                initialVolume = volume,
            )
            handedOff = true
            return session
        } catch (error: RuntimeException) {
            Log.w(TAG, "打开 USB 音频会话失败", error)
            return null
        } finally {
            if (!handedOff) {
                for (usbIf in claimed.asReversed()) {
                    runCatching { connection.releaseInterface(usbIf) }.onFailure {
                        Log.w(TAG, "回滚释放接口失败 if=${usbIf.id}", it)
                    }
                }
                for (usbIf in claimed) {
                    val rc = NativeUsbAudio.nativeRebindKernelDriver(connection.fileDescriptor, usbIf.id)
                    if (rc != 0 && rc != -16) Log.w(TAG, "回滚重绑内核驱动失败 if=${usbIf.id} rc=$rc")
                }
                connection.close()
            }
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

    fun registerDetachedListener(context: Context, onDetached: (UsbDevice) -> Unit): Closeable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
                val device = usbDeviceExtra(intent) ?: return
                onDetached(device)
            }
        }
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        return Closeable {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
