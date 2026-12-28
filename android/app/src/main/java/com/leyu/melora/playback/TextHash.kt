package com.leyu.melora.playback

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal fun String.sha256Hex(byteCount: Int = 32): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray(Charsets.UTF_8)).toHexString(endIndex = byteCount)

internal fun InputStream.sha256Hex(copy: OutputStream? = null): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        copy?.write(buffer, 0, count)
        digest.update(buffer, 0, count)
    }
    return digest.digest().toHexString()
}
