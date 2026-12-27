package com.leyu.melora.ui.common

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/** Android 15 分享面板查询 flags 会导致媒体库连文件名也不返回。只转发单个音频的只读描述符和标准列。 */
class SongFileProvider : FileProvider() {
    companion object {
        private val mediaPath = Regex("/external(?:_primary)?/audio/media/[0-9]+")
        private val metadata = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)

        internal fun shareUri(context: Context, original: Uri): Uri? {
            val authority = "${context.packageName}.shared-audio"
            return when (original.scheme) {
                "content" -> when {
                    original.authority != MediaStore.AUTHORITY -> original // 自选目录直接授予单个文档的读取权限。
                    mediaPath.matches(original.encodedPath.orEmpty()) -> original.buildUpon().authority(authority).build()
                    else -> null
                }
                "file" -> try {
                    getUriForFile(context, authority, File(original.path ?: return null))
                } catch (_: IllegalArgumentException) {
                    null // 超出旧版下载目录。
                }
                else -> null
            }
        }
    }

    private fun mediaUri(uri: Uri): Uri? = uri.encodedPath?.takeIf(mediaPath::matches)?.let {
        Uri.Builder().scheme("content").authority(MediaStore.AUTHORITY).encodedPath(it).build()
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val audio = mediaUri(uri) ?: return super.query(uri, projection, selection, selectionArgs, sortOrder)
        val columns = projection?.filter { it in metadata }?.toTypedArray()?.takeIf { it.isNotEmpty() } ?: metadata
        return requireNotNull(context).contentResolver.query(audio, columns, null, null, null) ?: MatrixCursor(columns)
    }

    override fun getType(uri: Uri): String? {
        val audio = mediaUri(uri) ?: return super.getType(uri)
        return requireNotNull(context).contentResolver.getType(audio)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val audio = mediaUri(uri) ?: return super.openFile(uri, mode) ?: throw FileNotFoundException()
        return requireNotNull(context).contentResolver.openFileDescriptor(audio, mode) ?: throw FileNotFoundException()
    }
}
