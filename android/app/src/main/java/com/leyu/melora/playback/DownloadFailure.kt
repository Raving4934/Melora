package com.leyu.melora.playback

import android.content.Context
import com.leyu.melora.R
import java.io.IOException
import java.math.BigDecimal
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal class InvalidDownloadedAudio(message: String, val diagnostic: String? = null) : IOException(message)

// 仅识别本机生成的数字字段，不展示旧记录里可能包含的签名地址。
private val durationFailure = Regex("""duration ([0-9]{1,10}) ([0-9]{1,19}) ([1-9])""")
private val dnsHost = Regex("""(?:Unable to resolve host ["']|UnknownHostException: |DNS · )([a-zA-Z0-9.-]{1,253})(?=["']|$)""")
private val responseCode = Regex("""(?:Response code: |HTTP )([45]\d\d)\b""", RegexOption.IGNORE_CASE)
private val userMessage = Regex("""[\u4e00-\u9fff ，、。：！…（）→]{1,120}""")

private fun dnsDiagnostic(message: String): String {
    val host = dnsHost.find(message)?.groupValues?.get(1)?.takeIf { '.' in it }
    return if (host == null) "UnknownHostException" else "UnknownHostException · DNS · $host"
}

/** 历史记录可能包含完整异常和带签名的地址。只取可展示的类型、域名或响应码。 */
internal fun downloadFailureDiagnostic(detail: String, context: Context? = null): String? {
    durationFailure.matchEntire(detail)?.let { match ->
        if (context == null) return detail
        val (seconds, millis, attempt) = match.destructured
        val unknown = context.getString(R.string.download_duration_unknown)
        fun duration(value: String) = if (value == "0") unknown else context.getString(R.string.download_duration_seconds, value)
        return context.getString(R.string.download_duration_details, duration(seconds),
            duration(BigDecimal(millis).movePointLeft(3).stripTrailingZeros().toPlainString()), attempt)
    }
    if ("UnknownHostException" in detail || "Unable to resolve host" in detail) {
        return dnsDiagnostic(detail)
    }
    responseCode.find(detail)?.let { return "HTTP ${it.groupValues[1]}" }
    return when {
        "SocketTimeoutException" in detail || detail.equals("timeout", ignoreCase = true) -> "SocketTimeoutException"
        "ConnectException" in detail || "Failed to connect" in detail -> "ConnectException"
        "ENOSPC" in detail -> "ENOSPC"
        "EACCES" in detail || "SecurityException" in detail -> "EACCES"
        "IOException" in detail -> "IOException"
        else -> null
    }
}

internal fun downloadFailureDetail(failure: Throwable): String {
    if (failure is InvalidDownloadedAudio && failure.diagnostic != null) return failure.diagnostic
    val seen = mutableSetOf<Throwable>()
    var cause: Throwable? = failure
    while (cause != null && seen.add(cause)) {
        when (cause) {
            is UnknownHostException -> return dnsDiagnostic("UnknownHostException: ${cause.message}")
            is SocketTimeoutException -> return "SocketTimeoutException"
            is ConnectException -> return "ConnectException"
            is SecurityException -> return "EACCES"
        }
        cause = cause.cause
    }
    val detail = failure.message.orEmpty()
    return downloadFailureDiagnostic(detail) ?: detail.takeIf(userMessage::matches)
        ?: if (failure is IOException) "IOException" else "下载失败"
}

internal fun downloadFailureMessage(context: Context, failure: Throwable): String =
    downloadFailureMessage(context, downloadFailureDetail(failure))

internal fun downloadFailureMessage(context: Context, detail: String): String {
    durationFailure.matchEntire(detail)?.let { match ->
        return context.getString(if (match.groupValues[2] == "0") R.string.download_error_duration_unknown else R.string.download_error_preview)
    }
    val diagnostic = downloadFailureDiagnostic(detail)
    val message = when {
        diagnostic == null && detail.isNotBlank() && userMessage.matches(detail) -> return detail
        diagnostic == "ENOSPC" -> R.string.download_error_space
        diagnostic == "EACCES" -> R.string.download_error_permission
        diagnostic == "SocketTimeoutException" -> R.string.download_error_timeout
        diagnostic == "ConnectException" || diagnostic?.startsWith("UnknownHostException") == true -> R.string.download_error_connect
        diagnostic?.startsWith("HTTP ") == true -> R.string.download_error_source
        else -> R.string.download_error_generic
    }
    return context.getString(message)
}
