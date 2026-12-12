package com.leyu.melora.playback

import android.net.Uri
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID
import okio.ByteString

internal enum class BackupDestination(val local: Boolean, val network: Boolean) {
    OFF(false, false),
    LOCAL(true, false),
    NETWORK(false, true),
    BOTH(true, true),
}

internal enum class BackupSection(
    val label: String,
    val fileName: String,
    val rootKey: String,
    val libraryKeys: Set<String> = emptySet(),
) {
    SETTINGS("应用设置", "settings.json", "settings"),
    FAVORITES("收藏", "favorites.json", "library", setOf("favorites", "favoritePlaylists", "favoriteAlbums", "favoriteArtists")),
    PLAYLISTS("歌单", "playlists.json", "library", setOf("playlists")),
    RECENT_PLAYS("最近播放", "recent-plays.json", "library", setOf("recents", "recentContainers", "historyClearedAt")),
    SEARCH_HISTORY("搜索历史", "search-history.json", "library", setOf("searchHistory")),
    PLAYBACK_PROGRESS("听书断点", "playback-progress.json", "playbackProgress"),
    SOURCES("音源", "sources.json", "scripts"),
}

internal data class BackupPreferences(
    val directory: Uri? = null,
    val directoryName: String? = null,
    val automatic: BackupDestination = BackupDestination.OFF,
    val keepLatest: Boolean = false,
    // null 只表示这一项已损坏。空集合表示用户明确选择全部包含。
    val backupIgnored: Set<BackupSection>? = emptySet(),
    val restoreIgnored: Set<BackupSection>? = emptySet(),
)

internal data class BackupFileId(
    val createdAt: Long,
    val device: String,
    val uuid: UUID,
    val legacy: Boolean = false,
) {
    val networkName get() = "melora-backup-${fileSuffix()}"
    val localName get() = "melora-local-backup-${fileSuffix()}"

    private fun fileSuffix() = if (legacy) "$createdAt-$device-$uuid.json" else {
        val time = timestamp.format(Instant.ofEpochMilli(createdAt).atOffset(ZoneOffset.UTC))
        "$time-$device-$uuid.zip"
    }

    companion object {
        private val timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss.SSS'Z'", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        private const val DEVICE_AND_ID = """([0-9a-f]{8})-([0-9a-f-]{36})"""
        private val legacyPattern = Regex("""(\d{1,19})-$DEVICE_AND_ID\.json""")
        private val archivePattern = Regex("""(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}\.\d{3}Z)-$DEVICE_AND_ID\.zip""")

        fun parseLocalName(name: String) = parse(name, "melora-local-backup-")
        fun parseNetworkName(name: String) = parse(name, "melora-backup-")

        private fun parse(name: String, prefix: String): BackupFileId? {
            if (!name.startsWith(prefix)) return null
            val suffix = name.removePrefix(prefix)
            val legacy = suffix.endsWith(".json")
            val match = (if (legacy) legacyPattern else archivePattern).matchEntire(suffix) ?: return null
            val (time, device, rawId) = match.destructured
            val createdAt = if (legacy) time.toLongOrNull() else runCatching {
                LocalDateTime.parse(time, timestamp).toInstant(ZoneOffset.UTC).toEpochMilli()
            }.getOrNull()
            val id = runCatching { UUID.fromString(rawId) }.getOrNull()?.takeIf { it.toString() == rawId } ?: return null
            return BackupFileId(createdAt ?: return null, device, id, legacy)
        }
    }
}

internal class BackupSnapshot(val id: BackupFileId, val bytes: ByteString)
