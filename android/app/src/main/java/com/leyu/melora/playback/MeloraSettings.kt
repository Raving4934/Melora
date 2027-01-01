package com.leyu.melora.playback

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.startup.StartupPage
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal object LocalFillFields {
    const val ARTIST = 1
    const val ALBUM = 1 shl 1
    const val YEAR = 1 shl 2
    const val COVER = 1 shl 3
    const val LYRICS = 1 shl 4
    const val ALL = ARTIST or ALBUM or YEAR or COVER or LYRICS
}

/**
 * 全局设置中心：所有设置项持久化于 SharedPreferences 并以 StateFlow 暴露给 UI 与播放层。
 * 替代各页面零散的 remember 状态，保证设置真正生效且重启保留。
 */
object MeloraSettings {
    internal const val PREFS = "melora-settings"
    private const val DEFAULT_WIFI_QUALITY = "320k"
    private const val DEFAULT_MOBILE_QUALITY = "128k"
    internal val DOWNLOAD_TASKS = 1..4
    internal val DESKTOP_LYRIC_FONT_SIZE = 12f..36f
    internal val DESKTOP_LYRIC_LINES = 1f..8f
    internal val DESKTOP_LYRIC_ALPHA = 20f..100f
    internal val DESKTOP_LYRIC_COLORS = 0..4

    private lateinit var prefs: SharedPreferences
    private var initialized = false

    private const val KEY_PLAYBACK_REVISION = "playbackConfigRevision"
    internal val playbackRevision: Long get() = if (initialized) prefs.getLong(KEY_PLAYBACK_REVISION, 0L) else 0L

    internal fun sourcesChanged() = persist { putLong(KEY_PLAYBACK_REVISION, playbackRevision + 1) }

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        migratePlaylistAutoUpdate(context)
        prefs.edit {
            remove(LEGACY_BUILTIN_KUWO_UNLOCKED)
            remove(LEGACY_BUILTIN_KUWO_ENABLED)
        }
        load(migrate = true)
        initialized = true
    }

    private fun migratePlaylistAutoUpdate(context: Context) {
        fun boolean(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is String -> value.trim().toBooleanStrictOrNull()
            else -> null
        }

        val current = prefs.all[KEY_PLAYLIST_AUTO_UPDATE]
        if (current is Boolean) return
        val legacy = context.getSharedPreferences(PlaylistAutoUpdate.PREFS, Context.MODE_PRIVATE)
        val oldValue = legacy.all[PlaylistAutoUpdate.LEGACY_ENABLED]
        if (current == null && oldValue == null) return
        val enabled = boolean(current) ?: boolean(oldValue) ?: false
        @SuppressLint("UseKtx") // 只有确认新值写盘成功后，才能删除旧设置。
        val migrated = prefs.edit().putBoolean(KEY_PLAYLIST_AUTO_UPDATE, enabled).commit()
        if (migrated && oldValue != null) legacy.edit { remove(PlaylistAutoUpdate.LEGACY_ENABLED) }
    }

    internal fun commitBackupValues(values: Map<String, Any>) {
        if (initialized) prefs.replaceValues(values)
    }

    internal fun reloadAfterRestore() { if (initialized) load(migrate = false) }

    private inline fun update(block: () -> Unit) = synchronized(BackupStateLock.monitor) {
        // 恢复对话框处理失败事务期间，不接受来自后台或旧界面的设置变更。
        if (BackupRestoreTransaction.failure.value == null) block()
    }

    private fun persist(block: SharedPreferences.Editor.() -> Unit) {
        if (!initialized) return
        prefs.edit { block() }
    }

    // --- 基本设置 ---
    val autoPlayOnStart = MutableStateFlow(false)
    // 仅控制新启动的默认页；关闭不影响页面重建或当前导航。
    val restoreLastPage = MutableStateFlow(true)
    internal val startupPage = MutableStateFlow(StartupPage.LocalSongs)
    // 上次停留的主页 Tab：开启恢复时用于新启动（0 搜索 / 1 排行榜 / 2 发现 / 3 歌单 / 4 听书 / 5 本地歌曲 / 6 我的 / 7 设置）
    val lastTab = MutableStateFlow(5)
    val showExitButton = MutableStateFlow(true)
    internal val useBottomNavigation = MutableStateFlow(false)
    val themeMode = MutableStateFlow(ThemeMode.Auto)
    val eInkMode = MutableStateFlow(false)
    val hideStatusBar = MutableStateFlow(false)
    val componentBlurMode = MutableStateFlow(ComponentBlurMode.Off)
    val showSongCovers = MutableStateFlow(false)
    val qualityBadgeMode = MutableStateFlow(QualityBadgeMode.Compact)
    val pullToRefresh = MutableStateFlow(true)
    val downloadPath = MutableStateFlow(DEFAULT_DOWNLOAD_PATH)
    val downloadQuality = MutableStateFlow("320k")
    // 下载设置：同名跳过 / 自动换源 / 并发数 / 命名格式 / 嵌入内容
    val downloadSkipSameName = MutableStateFlow(true)
    val downloadAutoSwitchSource = MutableStateFlow(true)
    val downloadConcurrentTasks = MutableStateFlow(2)
    val downloadFileNameFormat = MutableStateFlow("song-artist")
    val downloadEmbedCover = MutableStateFlow(false)
    val downloadEmbedLyric = MutableStateFlow(false)

    // --- 音源设置 ---
    val autoSwitchSource = MutableStateFlow(true)

    // --- 页面平台选择（持久化） ---
    val searchPlatform = MutableStateFlow("all")
    val leaderboardPlatform = MutableStateFlow("kw")
    val playlistPlatform = MutableStateFlow("kw")
    // 歌单页筛选：分类与排序（排序仅酷我"最热/最新"有效）
    val playlistTagId = MutableStateFlow("")
    val playlistTagName = MutableStateFlow("全部歌单")
    val playlistSort = MutableStateFlow(0)
    internal val playlistAutoUpdate = MutableStateFlow(false)

    // --- 播放设置 ---
    val rememberProgress = MutableStateFlow(true)
    val autoClearPlayed = MutableStateFlow(false)
    val pauseOnOtherAudio = MutableStateFlow(true)
    internal val simulateWordLyrics = MutableStateFlow(false)
    val playerThemeMode = MutableStateFlow(ThemeMode.Auto)
    val keepScreenAwake = MutableStateFlow(false)
    internal val screenProtection = MutableStateFlow(true)
    val miniLyricsEnabled = MutableStateFlow(true)
    val playerCoverStyle = MutableStateFlow(PlayerCoverStyle.Default)
    internal val playerCoverDiffusion = MutableStateFlow(false)
    internal val musicPlayMode = MutableStateFlow(PlayMode.List)
    internal val musicPlaybackSpeed = MutableStateFlow(1f)
    internal val bookPlaybackSpeed = MutableStateFlow(1f)
    val playerLyrics = MutableStateFlow(LyricsUiConfig())
    internal val soundTuning = MutableStateFlow(SoundTuning())
    private class TuningEdit(val value: SoundTuning, var previous: SoundTuning)
    private val tuningLock = Any()
    private var pendingTuning: TuningEdit? = null
    val showNotificationCover = MutableStateFlow(true)
    val playQualityWifi = MutableStateFlow(DEFAULT_WIFI_QUALITY)
    val playQualityMobile = MutableStateFlow(DEFAULT_MOBILE_QUALITY)
    val maxCacheMb = MutableStateFlow(1024)

    // --- 桌面歌词 ---
    val showDesktopLyrics = MutableStateFlow(false)
    val lockLyrics = MutableStateFlow(false)
    val singleLineLyric = MutableStateFlow(false)
    val lyricFontSize = MutableStateFlow(20f)
    val lyricMaxLines = MutableStateFlow(2f)
    val lyricAlpha = MutableStateFlow(90f)
    val lyricHAlign = MutableStateFlow(1)
    val lyricVAlign = MutableStateFlow(1)
    internal val desktopLyricPosition = MutableStateFlow(DesktopLyricPosition())
    val lyricColorIndex = MutableStateFlow(1)
    // 仅排查问题时开启：把启动与崩溃日志写到公共目录，不参与备份。
    val diagnosticLog = MutableStateFlow(false)
    // 桌面歌词底板：默认关闭为纯文字，开启为圆角浅色半透明底板
    val lyricBackground = MutableStateFlow(false)
    // 通知栏歌词：开启后系统通知栏（控制中心/锁屏）实时显示当前歌词行
    val notificationLyrics = MutableStateFlow(false)
    val bluetoothLyrics = MutableStateFlow(false)
    // 歌曲来源显示名称：默认显示别名（盒子音乐等），关闭后显示原名
    val sourceAliasEnabled = MutableStateFlow(true)
    internal val autoCheckAppUpdates = MutableStateFlow(false)

    // --- 本地歌曲 ---
    val localUseMediaStore = MutableStateFlow(true)
    val localFolders = MutableStateFlow<List<String>>(emptyList())
    val localExcludeShort = MutableStateFlow(true)
    val localExcludeSmall = MutableStateFlow(true)
    val localAutoFillInfo = MutableStateFlow(false)
    internal val localFillFields = MutableStateFlow(LocalFillFields.ALL)
    internal val localFillWriteFile = MutableStateFlow(false)
    internal val localFillWordLyrics = MutableStateFlow(true)
    internal val localFillWifiOnly = MutableStateFlow(false)
    internal val localSortField = MutableStateFlow(LocalSortField.FileName)
    internal val localSortAscending = MutableStateFlow(true)

    private fun load(migrate: Boolean) {
        val values = prefs.all
        // 单个损坏字段只影响自己的默认值，不能中断应用启动。
        fun boolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
        fun int(key: String, default: Int) = values[key] as? Int ?: default
        fun float(key: String, default: Float) = (values[key] as? Float)?.takeIf(Float::isFinite) ?: default
        fun string(key: String, default: String? = null) = values[key] as? String ?: default

        autoPlayOnStart.value = boolean(KEY_AUTO_PLAY, false)
        autoCheckAppUpdates.value = boolean(KEY_AUTO_CHECK_APP_UPDATES, false)
        restoreLastPage.value = boolean(KEY_RESTORE_LAST_PAGE, true)
        startupPage.value = StartupPage.fromTab(int(KEY_STARTUP_TAB, StartupPage.LocalSongs.tab))
            ?: StartupPage.LocalSongs
        lastTab.value = int(KEY_LAST_TAB, 5)
        showExitButton.value = boolean(KEY_SHOW_EXIT, true)
        useBottomNavigation.value = boolean(KEY_BOTTOM_NAVIGATION, false)
        themeMode.value = loadThemeMode(prefs, migrate)
        eInkMode.value = boolean(KEY_EINK_MODE, false)
        hideStatusBar.value = boolean(KEY_HIDE_STATUS_BAR, false)
        componentBlurMode.value = loadComponentBlurMode(prefs, migrate)
        showSongCovers.value = boolean(KEY_SHOW_SONG_COVERS, false)
        qualityBadgeMode.value = QualityBadgeMode.restore(string(KEY_QUALITY_BADGE_MODE, null))
        pullToRefresh.value = boolean(KEY_PULL_REFRESH, true)
        downloadPath.value = string(KEY_DOWNLOAD_PATH, DEFAULT_DOWNLOAD_PATH) ?: DEFAULT_DOWNLOAD_PATH
        downloadQuality.value = string(KEY_DOWNLOAD_QUALITY, "320k") ?: "320k"
        downloadSkipSameName.value = boolean(KEY_DL_SKIP_SAME, true)
        downloadAutoSwitchSource.value = boolean(KEY_DL_AUTO_SWITCH, true)
        downloadConcurrentTasks.value = int(KEY_DL_CONCURRENT, 2).coerceIn(DOWNLOAD_TASKS)
        downloadFileNameFormat.value = string(KEY_DL_NAME_FORMAT, "song-artist") ?: "song-artist"
        downloadEmbedCover.value = boolean(KEY_DL_EMBED_COVER, false)
        downloadEmbedLyric.value = boolean(KEY_DL_EMBED_LYRIC, false)
        autoSwitchSource.value = boolean(KEY_AUTO_SWITCH_SOURCE, true)
        searchPlatform.value = string(KEY_SEARCH_PLATFORM, "all") ?: "all"
        leaderboardPlatform.value = string(KEY_LEADERBOARD_PLATFORM, "kw") ?: "kw"
        playlistPlatform.value = string(KEY_PLAYLIST_PLATFORM, "kw") ?: "kw"
        playlistTagId.value = string(KEY_PLAYLIST_TAG_ID, "") ?: ""
        playlistTagName.value = string(KEY_PLAYLIST_TAG_NAME, "全部歌单") ?: "全部歌单"
        playlistSort.value = int(KEY_PLAYLIST_SORT, 0)
        playlistAutoUpdate.value = boolean(KEY_PLAYLIST_AUTO_UPDATE, false)
        rememberProgress.value = boolean(KEY_REMEMBER_PROGRESS, true)
        autoClearPlayed.value = boolean(KEY_AUTO_CLEAR_PLAYED, false)
        pauseOnOtherAudio.value = boolean(KEY_PAUSE_OTHER_AUDIO, true)
        simulateWordLyrics.value = boolean(KEY_SIMULATE_WORD_LYRICS, false)
        playerThemeMode.value = ThemeMode.restore(
            string(KEY_PLAYER_THEME_MODE, null),
            legacyFollowSystem = null,
            fallback = ThemeMode.Auto,
        )
        keepScreenAwake.value = boolean(KEY_KEEP_SCREEN_AWAKE, false)
        screenProtection.value = boolean(KEY_SCREEN_PROTECTION, true)
        miniLyricsEnabled.value = boolean(KEY_MINI_LYRICS_ENABLED, true)
        playerCoverStyle.value = PlayerCoverStyle.restore(
            string(KEY_PLAYER_COVER_STYLE, null),
        )
        playerCoverDiffusion.value = boolean(KEY_PLAYER_COVER_DIFFUSION, false)
        musicPlayMode.value = PlayMode.restore(string(KEY_MUSIC_PLAY_MODE, null))
        fun speed(key: String): Float {
            val stored = float(key, 1f)
            val normalized = normalizePlaybackSpeed(stored)
            if (migrate && stored != normalized) prefs.edit { putFloat(key, normalized) }
            return normalized
        }
        musicPlaybackSpeed.value = speed(KEY_MUSIC_PLAYBACK_SPEED)
        bookPlaybackSpeed.value = speed(KEY_BOOK_PLAYBACK_SPEED)
        playerLyrics.value = runCatching {
            LyricsUiConfig.fromJson(org.json.JSONObject(string(KEY_PLAYER_LYRICS, null) ?: "{}"))
        }.getOrDefault(LyricsUiConfig())
        val restoredTuning = if (KEY_SOUND_TUNING in values) {
            string(KEY_SOUND_TUNING)?.let { raw ->
                runCatching { SoundTuning.decode(JSONObject(raw)) }.getOrNull()
            } ?: SoundTuning()
        } else string(LEGACY_AUDIO_EFFECT)?.let(SoundTuning::fromLegacyPreset) ?: SoundTuning()
        if (migrate && LEGACY_AUDIO_EFFECT in values) prefs.edit {
            if (KEY_SOUND_TUNING !in values) putString(KEY_SOUND_TUNING, restoredTuning.encode().toString())
            remove(LEGACY_AUDIO_EFFECT)
        }
        publishCommittedTuning(restoredTuning)
        showNotificationCover.value = boolean(KEY_NOTIFICATION_COVER, true)
        // 旧版单一音质键迁移到 WiFi，保留引擎能识别的历史档位。
        fun quality(key: String, default: String, legacy: String? = null): String {
            val stored = string(key) ?: legacy
            val normalized = SourceResolver.normalizedQuality(stored.orEmpty(), default)
            if (migrate && (key in values || legacy != null) && values[key] != normalized) {
                prefs.edit { putString(key, normalized) }
            }
            return normalized
        }
        playQualityWifi.value = quality(KEY_QUALITY_WIFI, DEFAULT_WIFI_QUALITY, string(KEY_QUALITY))
        playQualityMobile.value = quality(KEY_QUALITY_MOBILE, DEFAULT_MOBILE_QUALITY)
        maxCacheMb.value = int(KEY_MAX_CACHE_MB, 1024).takeIf { it >= 0 } ?: 1024
        showDesktopLyrics.value = boolean(KEY_DESKTOP_LYRICS, false)
        lockLyrics.value = boolean(KEY_LYRICS_LOCK, false)
        singleLineLyric.value = boolean(KEY_LYRICS_SINGLE_LINE, false)
        lyricFontSize.value = float(KEY_LYRICS_FONT_SIZE, 20f).coerceIn(DESKTOP_LYRIC_FONT_SIZE)
        lyricMaxLines.value = float(KEY_LYRICS_MAX_LINES, 2f).coerceIn(DESKTOP_LYRIC_LINES)
        lyricAlpha.value = float(KEY_LYRICS_ALPHA, 90f).coerceIn(DESKTOP_LYRIC_ALPHA)
        lyricHAlign.value = int(KEY_LYRICS_H_ALIGN, 1)
        lyricVAlign.value = int(KEY_LYRICS_V_ALIGN, 1)
        desktopLyricPosition.value = runCatching {
            DesktopLyricPosition.fromJson(JSONObject(string(KEY_DESKTOP_LYRIC_POSITION, null) ?: "{}"))
        }.getOrDefault(DesktopLyricPosition())
        lyricColorIndex.value = int(KEY_LYRICS_COLOR_INDEX, 1).coerceIn(DESKTOP_LYRIC_COLORS)
        diagnosticLog.value = boolean(KEY_DIAGNOSTIC_LOG, false)
        lyricBackground.value = boolean(KEY_LYRICS_BACKGROUND, false)
        notificationLyrics.value = boolean(KEY_NOTIFICATION_LYRICS, false)
        bluetoothLyrics.value = boolean(KEY_BLUETOOTH_LYRICS, false)
        sourceAliasEnabled.value = boolean(KEY_SOURCE_ALIAS, true)
        localUseMediaStore.value = boolean(KEY_LOCAL_MEDIA_STORE, true)
        localFolders.value = runCatching {
            org.json.JSONArray(string(KEY_LOCAL_FOLDERS, "[]") ?: "[]").let { array ->
                List(array.length()) { array.optString(it) }.filter { it.isNotBlank() }
            }
        }.getOrElse { emptyList() }
        localExcludeShort.value = boolean(KEY_LOCAL_EXCLUDE_SHORT, true)
        localExcludeSmall.value = boolean(KEY_LOCAL_EXCLUDE_SMALL, true)
        localFillFields.value = int(KEY_LOCAL_FILL_FIELDS, LocalFillFields.ALL).and(LocalFillFields.ALL)
        // 旧版本的补全开关不代表用户已允许新版本自动修改文件。
        localFillWriteFile.value = boolean(KEY_LOCAL_FILL_WRITE_FILE, false)
        localFillWordLyrics.value = boolean(KEY_LOCAL_FILL_WORD_LYRICS, true)
        localFillWifiOnly.value = boolean(KEY_LOCAL_FILL_WIFI_ONLY, false)
        localAutoFillInfo.value = boolean(KEY_LOCAL_AUTO_FILL, false)
        localSortField.value = LocalSortField.restore(string(KEY_LOCAL_SORT_FIELD, null))
        localSortAscending.value = boolean(KEY_LOCAL_SORT_ASCENDING, true)
    }

    fun updateAutoPlay(value: Boolean) = update { autoPlayOnStart.value = value; persist { putBoolean(KEY_AUTO_PLAY, value) } }
    fun updateRestoreLastPage(value: Boolean) = update { restoreLastPage.value = value; persist { putBoolean(KEY_RESTORE_LAST_PAGE, value) } }
    internal fun updateStartupPage(value: StartupPage) = update {
        startupPage.value = value
        persist { putInt(KEY_STARTUP_TAB, value.tab) }
    }
    fun updateLastTab(value: Int) = update { lastTab.value = value; persist { putInt(KEY_LAST_TAB, value) } }
    fun updateShowExit(value: Boolean) = update { showExitButton.value = value; persist { putBoolean(KEY_SHOW_EXIT, value) } }
    internal fun updateUseBottomNavigation(value: Boolean) = update {
        useBottomNavigation.value = value
        persist { putBoolean(KEY_BOTTOM_NAVIGATION, value) }
    }
    fun updateThemeMode(value: ThemeMode) = update { themeMode.value = value; persist { putString(THEME_MODE_PREFERENCE, value.storageValue) } }
    fun updateEInkMode(value: Boolean) = update { eInkMode.value = value; persist { putBoolean(KEY_EINK_MODE, value) } }
    fun updateHideStatusBar(value: Boolean) = update { hideStatusBar.value = value; persist { putBoolean(KEY_HIDE_STATUS_BAR, value) } }
    fun updateComponentBlurMode(value: ComponentBlurMode) = update {
        componentBlurMode.value = value
        persist { putString(KEY_COMPONENT_BLUR_MODE, value.storageValue) }
    }
    fun updateShowSongCovers(value: Boolean) = update { showSongCovers.value = value; persist { putBoolean(KEY_SHOW_SONG_COVERS, value) } }
    fun updateQualityBadgeMode(value: QualityBadgeMode) = update {
        qualityBadgeMode.value = value
        persist { putString(KEY_QUALITY_BADGE_MODE, value.storageValue) }
    }
    fun updatePullToRefresh(value: Boolean) = update { pullToRefresh.value = value; persist { putBoolean(KEY_PULL_REFRESH, value) } }
    fun updateSearchPlatform(value: String) = update { searchPlatform.value = value; persist { putString(KEY_SEARCH_PLATFORM, value) } }
    fun updateLeaderboardPlatform(value: String) = update { leaderboardPlatform.value = value; persist { putString(KEY_LEADERBOARD_PLATFORM, value) } }
    fun updatePlaylistPlatform(value: String) = update { playlistPlatform.value = value; persist { putString(KEY_PLAYLIST_PLATFORM, value) } }
    fun updatePlaylistTag(id: String, name: String) = update {
        playlistTagId.value = id
        playlistTagName.value = name
        persist { putString(KEY_PLAYLIST_TAG_ID, id); putString(KEY_PLAYLIST_TAG_NAME, name) }
    }
    fun updatePlaylistSort(value: Int) = update { playlistSort.value = value; persist { putInt(KEY_PLAYLIST_SORT, value) } }
    internal fun updatePlaylistAutoUpdate(value: Boolean) = update {
        playlistAutoUpdate.value = value
        persist { putBoolean(KEY_PLAYLIST_AUTO_UPDATE, value) }
    }
    fun updateDownloadPath(value: String) = update { downloadPath.value = value; persist { putString(KEY_DOWNLOAD_PATH, value) } }
    fun updateDownloadQuality(value: String) = update { downloadQuality.value = value; persist { putString(KEY_DOWNLOAD_QUALITY, value) } }
    fun updateDownloadSkipSameName(value: Boolean) = update { downloadSkipSameName.value = value; persist { putBoolean(KEY_DL_SKIP_SAME, value) } }
    fun updateDownloadAutoSwitchSource(value: Boolean) = update { downloadAutoSwitchSource.value = value; persist { putBoolean(KEY_DL_AUTO_SWITCH, value) } }
    fun updateDownloadConcurrentTasks(value: Int) = update {
        val count = value.coerceIn(DOWNLOAD_TASKS)
        downloadConcurrentTasks.value = count
        persist { putInt(KEY_DL_CONCURRENT, count) }
    }
    fun updateDownloadFileNameFormat(value: String) = update { downloadFileNameFormat.value = value; persist { putString(KEY_DL_NAME_FORMAT, value) } }
    fun updateDownloadEmbedCover(value: Boolean) = update { downloadEmbedCover.value = value; persist { putBoolean(KEY_DL_EMBED_COVER, value) } }
    fun updateDownloadEmbedLyric(value: Boolean) = update { downloadEmbedLyric.value = value; persist { putBoolean(KEY_DL_EMBED_LYRIC, value) } }
    fun updateAutoSwitchSource(value: Boolean) = update {
        if (autoSwitchSource.value == value) return@update
        autoSwitchSource.value = value
        persist {
            putBoolean(KEY_AUTO_SWITCH_SOURCE, value)
            putLong(KEY_PLAYBACK_REVISION, playbackRevision + 1)
        }
    }
    fun updateRememberProgress(value: Boolean) = update { rememberProgress.value = value; persist { putBoolean(KEY_REMEMBER_PROGRESS, value) } }
    fun updateAutoClearPlayed(value: Boolean) = update { autoClearPlayed.value = value; persist { putBoolean(KEY_AUTO_CLEAR_PLAYED, value) } }
    fun updatePauseOnOtherAudio(value: Boolean) = update { pauseOnOtherAudio.value = value; persist { putBoolean(KEY_PAUSE_OTHER_AUDIO, value) } }
    internal fun updateSimulateWordLyrics(value: Boolean) = update {
        simulateWordLyrics.value = value
        persist { putBoolean(KEY_SIMULATE_WORD_LYRICS, value) }
    }
    fun updatePlayerThemeMode(value: ThemeMode) = update { playerThemeMode.value = value; persist { putString(KEY_PLAYER_THEME_MODE, value.storageValue) } }
    fun updateKeepScreenAwake(value: Boolean) = update { keepScreenAwake.value = value; persist { putBoolean(KEY_KEEP_SCREEN_AWAKE, value) } }
    internal fun updateScreenProtection(value: Boolean) = update {
        screenProtection.value = value
        persist { putBoolean(KEY_SCREEN_PROTECTION, value) }
    }
    fun updateMiniLyricsEnabled(value: Boolean) = update { miniLyricsEnabled.value = value; persist { putBoolean(KEY_MINI_LYRICS_ENABLED, value) } }
    fun updatePlayerCoverStyle(value: PlayerCoverStyle) = updatePlayerCoverStyle(value, diffusion = false)

    internal fun updatePlayerCoverStyle(value: PlayerCoverStyle, diffusion: Boolean) = update {
        playerCoverStyle.value = value
        playerCoverDiffusion.value = diffusion
        persist {
            putString(KEY_PLAYER_COVER_STYLE, value.storageValue)
            putBoolean(KEY_PLAYER_COVER_DIFFUSION, diffusion)
        }
    }
    internal fun updateMusicPlayMode(value: PlayMode) = update { musicPlayMode.value = value; persist { putString(KEY_MUSIC_PLAY_MODE, value.storageValue) } }
    internal fun updatePlaybackSpeed(isBook: Boolean, speed: Float) = update {
        val state = if (isBook) bookPlaybackSpeed else musicPlaybackSpeed
        val key = if (isBook) KEY_BOOK_PLAYBACK_SPEED else KEY_MUSIC_PLAYBACK_SPEED
        val normalized = normalizePlaybackSpeed(speed)
        state.value = normalized
        persist { putFloat(key, normalized) }
    }
    internal fun committedSoundTuning(): SoundTuning = synchronized(tuningLock) {
        pendingTuning?.previous ?: soundTuning.value
    }

    internal fun publishCommittedTuning(value: SoundTuning) = synchronized(tuningLock) {
        val pending = pendingTuning
        if (pending == null) soundTuning.value = value else pending.previous = value
    }

    internal fun updateSoundTuning(value: SoundTuning) {
        synchronized(tuningLock) {
            if (BackupRestoreTransaction.failure.value != null || value == soundTuning.value) return
            val edit = TuningEdit(value, committedSoundTuning())
            pendingTuning = edit
            soundTuning.value = value
            UserLibrary.enqueueWrite { persistTuning(edit) }
        }
    }

    private fun persistTuning(edit: TuningEdit) = synchronized(BackupStateLock.monitor) write@{
        if (synchronized(tuningLock) { pendingTuning !== edit }) return@write
        val saved = try {
            if (BackupRestoreTransaction.failure.value != null) false else {
                persist { putString(KEY_SOUND_TUNING, edit.value.encode().toString()) }
                true
            }
        } catch (error: Exception) {
            reportPlaybackFailure("保存音效设置", error)
            false
        }
        synchronized(tuningLock) {
            val pending = pendingTuning
            if (pending === edit) {
                pendingTuning = null
                if (!saved) soundTuning.value = edit.previous
            } else if (saved) {
                // 写盘期间还能拖动，保留更新的试听值，同时推进可用于备份和回滚的断点。
                pending?.previous = edit.value
            }
        }
    }

    fun updateNotificationCover(value: Boolean) = update { showNotificationCover.value = value; persist { putBoolean(KEY_NOTIFICATION_COVER, value) } }
    fun updatePlayQualityWifi(value: String) = updatePlayQuality(value, playQualityWifi, KEY_QUALITY_WIFI)

    fun updatePlayQualityMobile(value: String) = updatePlayQuality(value, playQualityMobile, KEY_QUALITY_MOBILE)

    private fun updatePlayQuality(value: String, state: MutableStateFlow<String>, key: String) = update {
        val normalized = SourceResolver.normalizedQuality(value, state.value)
        if (normalized == state.value) return@update
        state.value = normalized
        persist {
            putString(key, normalized)
            putLong(KEY_PLAYBACK_REVISION, playbackRevision + 1)
        }
    }
    fun updateMaxCacheMb(value: Int) = update {
        require(value >= 0)
        maxCacheMb.value = value
        persist { putInt(KEY_MAX_CACHE_MB, value) }
    }

    fun updateLocalUseMediaStore(value: Boolean) = update { localUseMediaStore.value = value; persist { putBoolean(KEY_LOCAL_MEDIA_STORE, value) } }
    fun updateLocalFolders(value: List<String>) = update {
        localFolders.value = value
        persist { putString(KEY_LOCAL_FOLDERS, org.json.JSONArray(value).toString()) }
    }
    internal fun addLocalFolder(uri: String): Boolean = synchronized(BackupStateLock.monitor) {
        check(BackupRestoreTransaction.failure.value == null) { "请先完成上一次备份恢复" }
        if (uri in localFolders.value) return@synchronized false
        val updated = localFolders.value + uri
        persist {
            putString(KEY_LOCAL_FOLDERS, org.json.JSONArray(updated).toString())
            putBoolean(KEY_LOCAL_MEDIA_STORE, false)
        }
        localFolders.value = updated
        localUseMediaStore.value = false
        true
    }
    fun updateLocalExcludeShort(value: Boolean) = update { localExcludeShort.value = value; persist { putBoolean(KEY_LOCAL_EXCLUDE_SHORT, value) } }
    fun updateLocalExcludeSmall(value: Boolean) = update { localExcludeSmall.value = value; persist { putBoolean(KEY_LOCAL_EXCLUDE_SMALL, value) } }
    fun updateLocalAutoFillInfo(value: Boolean) = update { localAutoFillInfo.value = value; persist { putBoolean(KEY_LOCAL_AUTO_FILL, value) } }
    internal fun updateLocalFillFields(value: Int) = update {
        val fields = value and LocalFillFields.ALL
        localFillFields.value = fields
        persist { putInt(KEY_LOCAL_FILL_FIELDS, fields) }
    }
    internal fun updateLocalFillWriteFile(value: Boolean) = update {
        localFillWriteFile.value = value
        persist { putBoolean(KEY_LOCAL_FILL_WRITE_FILE, value) }
    }
    internal fun updateLocalFillWordLyrics(value: Boolean) = update {
        localFillWordLyrics.value = value
        persist { putBoolean(KEY_LOCAL_FILL_WORD_LYRICS, value) }
    }
    internal fun updateLocalFillWifiOnly(value: Boolean) = update {
        localFillWifiOnly.value = value
        persist { putBoolean(KEY_LOCAL_FILL_WIFI_ONLY, value) }
    }
    internal fun updateLocalSortField(value: LocalSortField) = update { localSortField.value = value; persist { putString(KEY_LOCAL_SORT_FIELD, value.storageValue) } }
    internal fun updateLocalSortAscending(value: Boolean) = update { localSortAscending.value = value; persist { putBoolean(KEY_LOCAL_SORT_ASCENDING, value) } }

    fun updatePlayerLyrics(value: LyricsUiConfig) = update {
        val normalized = value.normalized()
        playerLyrics.value = normalized
        persist { putString(KEY_PLAYER_LYRICS, normalized.toJson().toString()) }
    }

    fun updateShowDesktopLyrics(value: Boolean) = update { showDesktopLyrics.value = value; persist { putBoolean(KEY_DESKTOP_LYRICS, value) } }
    fun updateLockLyrics(value: Boolean) = update { lockLyrics.value = value; persist { putBoolean(KEY_LYRICS_LOCK, value) } }
    fun updateSingleLine(value: Boolean) = update { singleLineLyric.value = value; persist { putBoolean(KEY_LYRICS_SINGLE_LINE, value) } }
    fun updateLyricFontSize(value: Float, persistValue: Boolean = true) =
        updateLyricSlider(lyricFontSize, KEY_LYRICS_FONT_SIZE, value.coerceIn(DESKTOP_LYRIC_FONT_SIZE), persistValue)
    fun updateLyricMaxLines(value: Float, persistValue: Boolean = true) =
        updateLyricSlider(lyricMaxLines, KEY_LYRICS_MAX_LINES, value.coerceIn(DESKTOP_LYRIC_LINES), persistValue)
    fun updateLyricAlpha(value: Float, persistValue: Boolean = true) =
        updateLyricSlider(lyricAlpha, KEY_LYRICS_ALPHA, value.coerceIn(DESKTOP_LYRIC_ALPHA), persistValue)

    private fun updateLyricSlider(state: MutableStateFlow<Float>, key: String, value: Float, persistValue: Boolean) = update {
        state.value = value
        if (persistValue) persist { putFloat(key, value) }
    }
    fun updateLyricHAlign(value: Int) = update {
        if (lyricHAlign.value == value) return@update
        val position = desktopLyricPosition.value.copy(xFraction = null).normalized()
        lyricHAlign.value = value
        desktopLyricPosition.value = position
        persist {
            putInt(KEY_LYRICS_H_ALIGN, value)
            putString(KEY_DESKTOP_LYRIC_POSITION, position.toJson().toString())
        }
    }
    fun updateLyricVAlign(value: Int) = update {
        if (lyricVAlign.value == value) return@update
        val position = desktopLyricPosition.value.copy(yFraction = null).normalized()
        lyricVAlign.value = value
        desktopLyricPosition.value = position
        persist {
            putInt(KEY_LYRICS_V_ALIGN, value)
            putString(KEY_DESKTOP_LYRIC_POSITION, position.toJson().toString())
        }
    }
    internal fun updateDesktopLyricPosition(value: DesktopLyricPosition) = update {
        val normalized = value.normalized()
        desktopLyricPosition.value = normalized
        persist { putString(KEY_DESKTOP_LYRIC_POSITION, normalized.toJson().toString()) }
    }
    fun updateDiagnosticLog(context: Context, value: Boolean) = update {
        diagnosticLog.value = value
        persist { putBoolean(KEY_DIAGNOSTIC_LOG, value) }
        StartupLogger.setEnabled(context, value)
    }

    fun updateLyricColorIndex(value: Int) = update {
        val index = value.coerceIn(DESKTOP_LYRIC_COLORS)
        lyricColorIndex.value = index
        persist { putInt(KEY_LYRICS_COLOR_INDEX, index) }
    }
    fun updateLyricBackground(value: Boolean) = update { lyricBackground.value = value; persist { putBoolean(KEY_LYRICS_BACKGROUND, value) } }
    fun updateNotificationLyrics(value: Boolean) = update { notificationLyrics.value = value; persist { putBoolean(KEY_NOTIFICATION_LYRICS, value) } }
    fun updateBluetoothLyrics(value: Boolean) = update { bluetoothLyrics.value = value; persist { putBoolean(KEY_BLUETOOTH_LYRICS, value) } }
    fun updateSourceAlias(value: Boolean) = update { sourceAliasEnabled.value = value; persist { putBoolean(KEY_SOURCE_ALIAS, value) } }
    internal fun updateAutoCheckAppUpdates(enabled: Boolean) = update {
        autoCheckAppUpdates.value = enabled
        persist { putBoolean(KEY_AUTO_CHECK_APP_UPDATES, enabled) }
    }

    const val DEFAULT_DOWNLOAD_PATH = "/storage/emulated/0/Music/Melora"
    internal const val KEY_AUTO_PLAY = "basic.autoPlayOnStart"
    internal const val KEY_AUTO_CHECK_APP_UPDATES = "update.autoCheckAppUpdates"
    internal const val KEY_RESTORE_LAST_PAGE = "basic.restoreLastPage"
    internal const val KEY_STARTUP_TAB = "basic.startupTab"
    internal const val KEY_LAST_TAB = "basic.lastTab"
    internal const val KEY_SHOW_EXIT = "basic.showExitButton"
    internal const val KEY_BOTTOM_NAVIGATION = "basic.useBottomNavigation"
    internal const val KEY_EINK_MODE = "basic.einkMode"
    internal const val KEY_HIDE_STATUS_BAR = "basic.hideStatusBar"
    internal const val KEY_COMPONENT_BLUR_MODE = "basic.componentBlurMode"
    internal const val KEY_SHOW_SONG_COVERS = "basic.showSongCovers"
    internal const val KEY_QUALITY_BADGE_MODE = "basic.qualityBadgeMode"
    internal const val KEY_PULL_REFRESH = "basic.pullToRefresh"
    internal const val KEY_DOWNLOAD_PATH = "basic.downloadPath"
    internal const val KEY_DOWNLOAD_QUALITY = "basic.downloadQuality"
    internal const val KEY_DL_SKIP_SAME = "download.skipSameName"
    internal const val KEY_DL_AUTO_SWITCH = "download.autoSwitchSource"
    internal const val KEY_DL_CONCURRENT = "download.concurrentTasks"
    internal const val KEY_DL_NAME_FORMAT = "download.fileNameFormat"
    internal const val KEY_DL_EMBED_COVER = "download.embedCover"
    internal const val KEY_DL_EMBED_LYRIC = "download.embedLyric"
    internal const val KEY_AUTO_SWITCH_SOURCE = "source.autoSwitch"
    internal const val KEY_SEARCH_PLATFORM = "ui.searchPlatform"
    internal const val KEY_LEADERBOARD_PLATFORM = "ui.leaderboardPlatform"
    internal const val KEY_PLAYLIST_PLATFORM = "ui.playlistPlatform"
    internal const val KEY_PLAYLIST_TAG_ID = "ui.playlistTagId"
    internal const val KEY_PLAYLIST_TAG_NAME = "ui.playlistTagName"
    internal const val KEY_PLAYLIST_SORT = "ui.playlistSort"
    internal const val KEY_PLAYLIST_AUTO_UPDATE = "playlist.autoUpdate"
    internal const val KEY_REMEMBER_PROGRESS = "playback.rememberProgress"
    internal const val KEY_AUTO_CLEAR_PLAYED = "playback.autoClearPlayed"
    internal const val KEY_PAUSE_OTHER_AUDIO = "playback.pauseOnOtherAudio"
    internal const val KEY_SIMULATE_WORD_LYRICS = "playback.simulateWordLyrics"
    internal const val KEY_PLAYER_LYRICS = "player.lyrics"
    internal const val KEY_PLAYER_THEME_MODE = "player.themeMode"
    internal const val KEY_KEEP_SCREEN_AWAKE = "player.keepScreenAwake"
    internal const val KEY_SCREEN_PROTECTION = "player.screenProtection"
    internal const val KEY_MINI_LYRICS_ENABLED = "player.miniLyricsEnabled"
    internal const val KEY_PLAYER_COVER_STYLE = "player.coverStyle"
    internal const val KEY_PLAYER_COVER_DIFFUSION = "player.coverDiffusion"
    internal const val KEY_MUSIC_PLAY_MODE = "playback.musicPlayMode"
    internal const val KEY_MUSIC_PLAYBACK_SPEED = "playback.musicSpeed"
    internal const val KEY_BOOK_PLAYBACK_SPEED = "playback.bookSpeed"
    internal const val KEY_SOUND_TUNING = "playback.soundTuning"
    private const val LEGACY_AUDIO_EFFECT = "playback.audioEffect"
    internal const val KEY_NOTIFICATION_COVER = "playback.notificationCover"
    private const val KEY_QUALITY = "playback.quality"
    internal const val KEY_QUALITY_WIFI = "playback.qualityWifi"
    internal const val KEY_QUALITY_MOBILE = "playback.qualityMobile"
    internal const val KEY_MAX_CACHE_MB = "playback.maxCacheMb"
    internal const val KEY_DESKTOP_LYRICS = "lyrics.show"
    internal const val KEY_LYRICS_LOCK = "lyrics.lock"
    internal const val KEY_LYRICS_BACKGROUND = "lyrics.background"
    internal const val KEY_NOTIFICATION_LYRICS = "lyrics.notification"
    internal const val KEY_BLUETOOTH_LYRICS = "lyrics.bluetooth"
    private const val LEGACY_BUILTIN_KUWO_UNLOCKED = "source.builtinKuwoUnlocked"
    private const val LEGACY_BUILTIN_KUWO_ENABLED = "source.builtinKuwoEnabled"
    internal const val KEY_SOURCE_ALIAS = "source.alias"
    internal const val KEY_LYRICS_SINGLE_LINE = "lyrics.singleLine"
    internal const val KEY_LYRICS_FONT_SIZE = "lyrics.fontSize"
    internal const val KEY_LYRICS_MAX_LINES = "lyrics.maxLines"
    internal const val KEY_LYRICS_ALPHA = "lyrics.alpha"
    internal const val KEY_LYRICS_H_ALIGN = "lyrics.hAlign"
    internal const val KEY_LYRICS_V_ALIGN = "lyrics.vAlign"
    internal const val KEY_DESKTOP_LYRIC_POSITION = "lyrics.position"
    internal const val KEY_LYRICS_COLOR_INDEX = "lyrics.colorIndex"
    internal const val KEY_DIAGNOSTIC_LOG = "diagnostic.log"
    internal const val KEY_LOCAL_MEDIA_STORE = "local.useMediaStore"
    internal const val KEY_LOCAL_FOLDERS = "local.folders"
    internal const val KEY_LOCAL_EXCLUDE_SHORT = "local.excludeShort"
    internal const val KEY_LOCAL_EXCLUDE_SMALL = "local.excludeSmall"
    internal const val KEY_LOCAL_AUTO_FILL = "local.autoFillInfo"
    internal const val KEY_LOCAL_FILL_FIELDS = "local.fillFields"
    internal const val KEY_LOCAL_FILL_WRITE_FILE = "local.fillWriteFile"
    internal const val KEY_LOCAL_FILL_WORD_LYRICS = "local.fillWordLyrics"
    internal const val KEY_LOCAL_FILL_WIFI_ONLY = "local.fillWifiOnly"
    internal const val KEY_LOCAL_SORT_FIELD = "local.sortField"
    internal const val KEY_LOCAL_SORT_ASCENDING = "local.sortAscending"
}
