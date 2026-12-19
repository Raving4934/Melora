package com.leyu.melora.playback

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val WEB_DAV_PERMISSION_HINT =
    "访问局域网 WebDAV 需要「附近的设备」权限，请在系统设置中为乐屿开启后重试"

// .local 的解析本身受限。普通域名只有全部解析到内网地址时才请求权限，
// 解析失败或有公网候选时仍由正常的 HTTP 链路处理。
internal fun isLocalDavHost(host: String, resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName): Boolean {
    if (host.trimEnd('.').endsWith(".local", ignoreCase = true)) return true
    val addresses = try {
        resolve(host)
    } catch (_: UnknownHostException) {
        return false
    }
    return addresses.isNotEmpty() && addresses.all {
        it.isSiteLocalAddress || it.isLinkLocalAddress ||
            (it is Inet6Address && (it.address[0].toInt() and 0xfe) == 0xfc)
    }
}

internal suspend fun WebDavConfig.needsLocalPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    ) return false
    return withContext(Dispatchers.IO) { isLocalDavHost(validated().folderUrl().host) }
}

internal suspend fun WebDavConfig.requireNetworkAccess(context: Context) {
    if (needsLocalPermission(context)) throw WebDavException(WEB_DAV_PERMISSION_HINT)
}
