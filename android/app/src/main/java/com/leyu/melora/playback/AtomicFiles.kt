package com.leyu.melora.playback

import java.io.File
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun writeTextAtomically(
    target: File,
    text: String,
    keepBackup: Boolean = false,
    requireAtomicMove: Boolean = false,
) = writeFileAtomically(target, keepBackup, requireAtomicMove) { it.write(text.toByteArray(Charsets.UTF_8)) }

internal fun writeFileAtomically(
    target: File,
    keepBackup: Boolean = false,
    requireAtomicMove: Boolean = false,
    write: (OutputStream) -> Unit,
) {
    val temp = File(target.parentFile, "${target.name}.tmp")
    val backup = File(target.parentFile, "${target.name}.bak")
    var backupCreated = false
    try {
        temp.outputStream().use {
            write(it)
            it.fd.sync()
        }
        if (keepBackup && target.isFile) {
            target.copyTo(backup, overwrite = true)
            backupCreated = true
        }
        try {
            replaceFile(temp, target, requireAtomicMove)
        } catch (failure: Exception) {
            if (!requireAtomicMove && backupCreated) {
                runCatching { backup.copyTo(target, overwrite = true) }.exceptionOrNull()?.let(failure::addSuppressed)
            }
            throw failure
        }
    } finally {
        temp.delete()
    }
}

internal fun replaceFile(source: File, target: File, requireAtomicMove: Boolean = false) {
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (failure: AtomicMoveNotSupportedException) {
        if (requireAtomicMove) throw failure
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** 并发缓存写入各用独立暂存文件，完整写入后才公布。 */
internal fun writeCacheFile(target: File, bytes: ByteArray, durable: Boolean = false): File {
    val temp = File.createTempFile(".melora-", ".tmp", target.parentFile)
    try {
        temp.outputStream().use { output ->
            output.write(bytes)
            if (durable) output.fd.sync()
        }
        replaceFile(temp, target)
    } finally { temp.delete() }
    return target
}
