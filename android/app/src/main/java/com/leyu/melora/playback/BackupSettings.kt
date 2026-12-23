package com.leyu.melora.playback

import android.annotation.SuppressLint
import android.content.SharedPreferences
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.startup.StartupPage
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** 同一字段表负责v1导出、预校验、批量持久化与内存发布，避免收集/恢复两份字段清单漂移。 */
internal object BackupSettings {
    private class Field<T : Any>(
        val name: String, val key: String, val state: MutableStateFlow<T>,
        val decode: (Any) -> T, val encode: (T) -> Any,
    ) {
        fun current(): Any = encode(state.value)
        fun normalize(value: Any): Any = encode(decode(value))
        fun stage(raw: Any, values: MutableMap<String, Any>): () -> Unit {
            val decoded = decode(raw)
            val value = encode(decoded)
            values[key] = if (value is JSONArray || value is JSONObject) value.toString() else value
            return { state.value = decoded }
        }
    }
    private fun <T : Any> field(
        name: String, key: String, state: MutableStateFlow<T>,
        decode: (Any) -> T, encode: (T) -> Any = { it },
    ) = Field(name, key, state, decode, encode)

    private val fields = listOf(
        field("autoPlayOnStart", MeloraSettings.KEY_AUTO_PLAY, MeloraSettings.autoPlayOnStart, ::backupBoolean),
        field("autoCheckAppUpdates", MeloraSettings.KEY_AUTO_CHECK_APP_UPDATES, MeloraSettings.autoCheckAppUpdates, ::backupBoolean),
        field("restoreLastPage", MeloraSettings.KEY_RESTORE_LAST_PAGE, MeloraSettings.restoreLastPage, ::backupBoolean),
        field("startupTab", MeloraSettings.KEY_STARTUP_TAB, MeloraSettings.startupPage, { value ->
            StartupPage.fromTab(backupNumber("startupTab", value).toInt()) ?: error("启动页面无效")
        }, StartupPage::tab),
        field("lastTab", MeloraSettings.KEY_LAST_TAB, MeloraSettings.lastTab, { backupNumber("lastTab", it).toInt() }),
        field("showExitButton", MeloraSettings.KEY_SHOW_EXIT, MeloraSettings.showExitButton, ::backupBoolean),
        field("useBottomNavigation", MeloraSettings.KEY_BOTTOM_NAVIGATION, MeloraSettings.useBottomNavigation, ::backupBoolean),
        field("themeMode", THEME_MODE_PREFERENCE, MeloraSettings.themeMode, { ThemeMode.restore(backupEnumText(it), null, MeloraSettings.themeMode.value) }, ThemeMode::storageValue),
        field("eInkMode", MeloraSettings.KEY_EINK_MODE, MeloraSettings.eInkMode, ::backupBoolean),
        field("hideStatusBar", MeloraSettings.KEY_HIDE_STATUS_BAR, MeloraSettings.hideStatusBar, ::backupBoolean),
        field("componentBlurMode", MeloraSettings.KEY_COMPONENT_BLUR_MODE, MeloraSettings.componentBlurMode,
            { ComponentBlurMode.restore(backupString(it), MeloraSettings.componentBlurMode.value) }, ComponentBlurMode::storageValue),
        field("showSongCovers", MeloraSettings.KEY_SHOW_SONG_COVERS, MeloraSettings.showSongCovers, ::backupBoolean),
        field("qualityBadgeMode", MeloraSettings.KEY_QUALITY_BADGE_MODE, MeloraSettings.qualityBadgeMode,
            { QualityBadgeMode.restore(backupEnumText(it), MeloraSettings.qualityBadgeMode.value) }, QualityBadgeMode::storageValue),
        field("pullToRefresh", MeloraSettings.KEY_PULL_REFRESH, MeloraSettings.pullToRefresh, ::backupBoolean),
        field("sourceAliasEnabled", MeloraSettings.KEY_SOURCE_ALIAS, MeloraSettings.sourceAliasEnabled, ::backupBoolean),
        field("searchPlatform", MeloraSettings.KEY_SEARCH_PLATFORM, MeloraSettings.searchPlatform, ::backupString),
        field("leaderboardPlatform", MeloraSettings.KEY_LEADERBOARD_PLATFORM, MeloraSettings.leaderboardPlatform, ::backupString),
        field("playlistPlatform", MeloraSettings.KEY_PLAYLIST_PLATFORM, MeloraSettings.playlistPlatform, ::backupString),
        field("downloadPath", MeloraSettings.KEY_DOWNLOAD_PATH, MeloraSettings.downloadPath, ::backupString),
        field("rememberProgress", MeloraSettings.KEY_REMEMBER_PROGRESS, MeloraSettings.rememberProgress, ::backupBoolean),
        field("autoClearPlayed", MeloraSettings.KEY_AUTO_CLEAR_PLAYED, MeloraSettings.autoClearPlayed, ::backupBoolean),
        field("pauseOnOtherAudio", MeloraSettings.KEY_PAUSE_OTHER_AUDIO, MeloraSettings.pauseOnOtherAudio, ::backupBoolean),
        field("simulateWordLyrics", MeloraSettings.KEY_SIMULATE_WORD_LYRICS, MeloraSettings.simulateWordLyrics, ::backupBoolean),
        field("audioOutputMode", MeloraSettings.KEY_AUDIO_OUTPUT_MODE, MeloraSettings.audioOutputMode,
            { AudioOutputMode.restore(backupEnumText(it), MeloraSettings.audioOutputMode.value) }, AudioOutputMode::storageValue),
        field("pcmSampleRate", MeloraSettings.KEY_PCM_SAMPLE_RATE, MeloraSettings.pcmSampleRate, {
            val rate = finiteBackupNumber("PCM 采样率", it)
            require(rate == rate.toInt().toDouble() && rate.toInt() in MeloraSettings.PCM_SAMPLE_RATES) {
                "PCM 采样率无效"
            }
            rate.toInt()
        }),
        field("replayGainMode", MeloraSettings.KEY_REPLAY_GAIN_MODE, MeloraSettings.replayGainMode,
            { ReplayGainMode.restore(backupEnumText(it), MeloraSettings.replayGainMode.value) }, ReplayGainMode::storageValue),
        field("parametricEq", MeloraSettings.KEY_PARAMETRIC_EQ, MeloraSettings.eqProfiles, {
            EqProfiles.decode(it as? JSONObject ?: error("参数均衡器设置无效"))
        }, EqProfiles::encode),
        field("playerThemeMode", MeloraSettings.KEY_PLAYER_THEME_MODE, MeloraSettings.playerThemeMode, { ThemeMode.restore(backupEnumText(it), null, MeloraSettings.playerThemeMode.value) }, ThemeMode::storageValue),
        field("keepScreenAwake", MeloraSettings.KEY_KEEP_SCREEN_AWAKE, MeloraSettings.keepScreenAwake, ::backupBoolean),
        field("screenProtection", MeloraSettings.KEY_SCREEN_PROTECTION, MeloraSettings.screenProtection, ::backupBoolean),
        field("miniLyricsEnabled", MeloraSettings.KEY_MINI_LYRICS_ENABLED, MeloraSettings.miniLyricsEnabled, ::backupBoolean),
        field("playerCoverStyle", MeloraSettings.KEY_PLAYER_COVER_STYLE, MeloraSettings.playerCoverStyle, { PlayerCoverStyle.restore(backupEnumText(it), MeloraSettings.playerCoverStyle.value) }, PlayerCoverStyle::storageValue),
        field("musicPlayMode", MeloraSettings.KEY_MUSIC_PLAY_MODE, MeloraSettings.musicPlayMode, { PlayMode.restore(backupEnumText(it), MeloraSettings.musicPlayMode.value) }, PlayMode::storageValue),
        field("musicPlaybackSpeed", MeloraSettings.KEY_MUSIC_PLAYBACK_SPEED, MeloraSettings.musicPlaybackSpeed, ::backupPlaybackSpeed),
        field("bookPlaybackSpeed", MeloraSettings.KEY_BOOK_PLAYBACK_SPEED, MeloraSettings.bookPlaybackSpeed, ::backupPlaybackSpeed),
        field("playerLyrics", MeloraSettings.KEY_PLAYER_LYRICS, MeloraSettings.playerLyrics,
            { LyricsUiConfig.fromJson(it as? JSONObject ?: error("全屏歌词设置无效")) }, LyricsUiConfig::toJson),
        field("notificationCover", MeloraSettings.KEY_NOTIFICATION_COVER, MeloraSettings.showNotificationCover, ::backupBoolean),
        field("autoSwitchSource", MeloraSettings.KEY_AUTO_SWITCH_SOURCE, MeloraSettings.autoSwitchSource, ::backupBoolean),
        field("playQualityWifi", MeloraSettings.KEY_QUALITY_WIFI, MeloraSettings.playQualityWifi, ::backupString),
        field("playQualityMobile", MeloraSettings.KEY_QUALITY_MOBILE, MeloraSettings.playQualityMobile, ::backupString),
        field("downloadQuality", MeloraSettings.KEY_DOWNLOAD_QUALITY, MeloraSettings.downloadQuality, ::backupString),
        field("downloadSkipSameName", MeloraSettings.KEY_DL_SKIP_SAME, MeloraSettings.downloadSkipSameName, ::backupBoolean),
        field("downloadAutoSwitchSource", MeloraSettings.KEY_DL_AUTO_SWITCH, MeloraSettings.downloadAutoSwitchSource, ::backupBoolean),
        field("downloadConcurrentTasks", MeloraSettings.KEY_DL_CONCURRENT, MeloraSettings.downloadConcurrentTasks, {
            backupNumber("downloadConcurrentTasks", it).toInt().coerceIn(MeloraSettings.DOWNLOAD_TASKS)
        }),
        field("downloadFileNameFormat", MeloraSettings.KEY_DL_NAME_FORMAT, MeloraSettings.downloadFileNameFormat, ::backupString),
        field("downloadEmbedCover", MeloraSettings.KEY_DL_EMBED_COVER, MeloraSettings.downloadEmbedCover, ::backupBoolean),
        field("downloadEmbedLyric", MeloraSettings.KEY_DL_EMBED_LYRIC, MeloraSettings.downloadEmbedLyric, ::backupBoolean),
        field("maxCacheMb", MeloraSettings.KEY_MAX_CACHE_MB, MeloraSettings.maxCacheMb, { backupNumber("maxCacheMb", it).toInt() }),
        field("localUseMediaStore", MeloraSettings.KEY_LOCAL_MEDIA_STORE, MeloraSettings.localUseMediaStore, ::backupBoolean),
        field("localFolders", MeloraSettings.KEY_LOCAL_FOLDERS, MeloraSettings.localFolders, ::backupFolders, { JSONArray(it) }),
        field("localExcludeShort", MeloraSettings.KEY_LOCAL_EXCLUDE_SHORT, MeloraSettings.localExcludeShort, ::backupBoolean),
        field("localExcludeSmall", MeloraSettings.KEY_LOCAL_EXCLUDE_SMALL, MeloraSettings.localExcludeSmall, ::backupBoolean),
        field("localFillFields", MeloraSettings.KEY_LOCAL_FILL_FIELDS, MeloraSettings.localFillFields, {
            backupNumber("localFillFields", it).toInt()
        }),
        field("localFillWriteFile", MeloraSettings.KEY_LOCAL_FILL_WRITE_FILE, MeloraSettings.localFillWriteFile, ::backupBoolean),
        field("localFillWordLyrics", MeloraSettings.KEY_LOCAL_FILL_WORD_LYRICS, MeloraSettings.localFillWordLyrics, ::backupBoolean),
        field("localFillWifiOnly", MeloraSettings.KEY_LOCAL_FILL_WIFI_ONLY, MeloraSettings.localFillWifiOnly, ::backupBoolean),
        field("localAutoFillInfo", MeloraSettings.KEY_LOCAL_AUTO_FILL, MeloraSettings.localAutoFillInfo, ::backupBoolean),
        field("localSortField", MeloraSettings.KEY_LOCAL_SORT_FIELD, MeloraSettings.localSortField, { LocalSortField.restore(backupEnumText(it)) }, LocalSortField::storageValue),
        field("localSortAscending", MeloraSettings.KEY_LOCAL_SORT_ASCENDING, MeloraSettings.localSortAscending, ::backupBoolean),
        field("showDesktopLyrics", MeloraSettings.KEY_DESKTOP_LYRICS, MeloraSettings.showDesktopLyrics, ::backupBoolean),
        field("lockLyrics", MeloraSettings.KEY_LYRICS_LOCK, MeloraSettings.lockLyrics, ::backupBoolean),
        field("singleLineLyric", MeloraSettings.KEY_LYRICS_SINGLE_LINE, MeloraSettings.singleLineLyric, ::backupBoolean),
        field("lyricFontSize", MeloraSettings.KEY_LYRICS_FONT_SIZE, MeloraSettings.lyricFontSize, {
            backupNumber("lyricFontSize", it).toFloat().coerceIn(MeloraSettings.DESKTOP_LYRIC_FONT_SIZE)
        }),
        field("lyricMaxLines", MeloraSettings.KEY_LYRICS_MAX_LINES, MeloraSettings.lyricMaxLines, {
            backupNumber("lyricMaxLines", it).toFloat().coerceIn(MeloraSettings.DESKTOP_LYRIC_LINES)
        }),
        field("lyricAlpha", MeloraSettings.KEY_LYRICS_ALPHA, MeloraSettings.lyricAlpha, {
            backupNumber("lyricAlpha", it).toFloat().coerceIn(MeloraSettings.DESKTOP_LYRIC_ALPHA)
        }),
        field("lyricHAlign", MeloraSettings.KEY_LYRICS_H_ALIGN, MeloraSettings.lyricHAlign, { backupNumber("lyricHAlign", it).toInt() }),
        field("lyricVAlign", MeloraSettings.KEY_LYRICS_V_ALIGN, MeloraSettings.lyricVAlign, { backupNumber("lyricVAlign", it).toInt() }),
        field("desktopLyricPosition", MeloraSettings.KEY_DESKTOP_LYRIC_POSITION, MeloraSettings.desktopLyricPosition,
            { DesktopLyricPosition.fromJson(it as? JSONObject ?: error("桌面歌词位置无效")) }, DesktopLyricPosition::toJson),
        field("lyricColorIndex", MeloraSettings.KEY_LYRICS_COLOR_INDEX, MeloraSettings.lyricColorIndex, {
            backupNumber("lyricColorIndex", it).toInt().coerceIn(MeloraSettings.DESKTOP_LYRIC_COLORS)
        }),
        field("playlistTagId", MeloraSettings.KEY_PLAYLIST_TAG_ID, MeloraSettings.playlistTagId, ::backupString),
        field("playlistTagName", MeloraSettings.KEY_PLAYLIST_TAG_NAME, MeloraSettings.playlistTagName, ::backupString),
        field("playlistSort", MeloraSettings.KEY_PLAYLIST_SORT, MeloraSettings.playlistSort, { backupNumber("playlistSort", it).toInt() }),
        field("playlistAutoUpdate", MeloraSettings.KEY_PLAYLIST_AUTO_UPDATE, MeloraSettings.playlistAutoUpdate, ::backupBoolean),
        field("lyricBackground", MeloraSettings.KEY_LYRICS_BACKGROUND, MeloraSettings.lyricBackground, ::backupBoolean),
        field("notificationLyrics", MeloraSettings.KEY_NOTIFICATION_LYRICS, MeloraSettings.notificationLyrics, ::backupBoolean),
        field("bluetoothLyrics", MeloraSettings.KEY_BLUETOOTH_LYRICS, MeloraSettings.bluetoothLyrics, ::backupBoolean),
    )

    fun collect(): JSONObject = JSONObject().apply { fields.forEach { put(it.name, it.current()) } }

    /** 旧备份可只含部分字段；未知枚举沿用旧兼容策略，损坏类型/数值拒绝整份导入。 */
    fun prepare(node: JSONObject, readable: Set<String>, writable: Set<String>): Pair<JSONObject, String> {
        val prepared = normalize(node)
        var notice = ""
        if (prepared.has("downloadPath")) {
            val saved = prepared.getString("downloadPath")
            val restored = restoredDownloadPath(saved, writable)
            prepared.put("downloadPath", restored)
            if (saved != restored) notice += "下载目录需要重新授权，已恢复默认目录。"
        }
        if (prepared.has("localFolders")) {
            val folders = backupFolders(prepared.get("localFolders"))
            val allowed = folders.filter { it in readable }
            prepared.put("localFolders", JSONArray(allowed))
            if (allowed.size != folders.size) notice += "部分本地音乐目录需要重新授权。"
        }
        return prepared to notice
    }

    /** 只遍历已知字段。先投影历史别名，再按同一张字段表处理，不修改调用方的 JSON。 */
    fun normalize(node: JSONObject): JSONObject = JSONObject().apply {
        if (node.has("followSystemTheme")) {
            val value = node.opt("followSystemTheme")
            val legacy = value as? Boolean ?: (value as? String)?.lowercase()?.toBooleanStrictOrNull()
            put("themeMode", ThemeMode.restore(backupEnumText(node.opt("themeMode")), legacy, MeloraSettings.themeMode.value).storageValue)
        }
        if (!node.has("componentBlurMode")) node.opt("blurTopBar")?.let {
            put("componentBlurMode", ComponentBlurMode.fromLegacy(backupBoolean(it)).storageValue)
        }
        if (!node.has("playQualityWifi")) put("playQualityWifi", node.opt("playQuality"))
        val old = node.opt("audioEffectPreset") as? String
        if (old != null) {
            val migrated = if (node.has("parametricEq")) EqProfiles.decode(node.getJSONObject("parametricEq"), old)
                else EqProfiles.migrate(MeloraSettings.eqProfiles.value, old, presetOnly = true)
            put("parametricEq", migrated.encode())
        }
        fields.forEach { field ->
            (opt(field.name) ?: node.opt(field.name))?.let { put(field.name, field.normalize(it)) }
        }
    }

    fun apply(prepared: JSONObject) {
        val values = mutableMapOf<String, Any>()
        val publish = fields.mapNotNull { field -> prepared.opt(field.name)?.let { field.stage(it, values) } }
        MeloraSettings.commitBackupValues(values)
        publish.forEach { it() }
    }
}

internal fun backupBoolean(value: Any): Boolean = when (value) {
    is Boolean -> value
    is String -> value.lowercase().toBooleanStrictOrNull() ?: error("备份布尔值无效")
    else -> error("备份布尔值无效")
}
private fun backupString(value: Any): String = (value as? String)?.also {
    require(it.length <= 16_384) { "备份设置文字过长" }
} ?: error("备份文字字段无效")
// 旧备份可能用显式 null 表示缺省。非空的枚举字段只接受文本，未知名称由各枚举兼容处理。
private fun backupEnumText(value: Any?): String? =
    if (value == null || value === JSONObject.NULL) null else backupString(value)

private fun backupPlaybackSpeed(value: Any): Float =
    normalizePlaybackSpeed(finiteBackupNumber("播放倍速", value)
        .coerceIn(MIN_PLAYBACK_SPEED.toDouble(), MAX_PLAYBACK_SPEED.toDouble()).toFloat())

internal fun backupFolders(value: Any): List<String> {
    require(value is JSONArray && value.length() <= 256) { "本地目录列表无效或过大" }
    return List(value.length()) { backupString(value.get(it)).also { path ->
        require(path.isNotBlank()) { "本地目录不能为空" }
    } }.distinct()
}
private fun finiteBackupNumber(name: String, value: Any): Double {
    val number = (value as? Number)?.toDouble() ?: (value as? String)?.toDoubleOrNull()
        ?: error("$name 数值无效")
    require(number.isFinite()) { "$name 数值超出范围" }
    return number
}

private fun backupNumber(name: String, value: Any): Number {
    val number = finiteBackupNumber(name, value)
    val range = when (name) {
        "lastTab", "startupTab" -> 0.0..7.0
        "playlistSort" -> 0.0..1.0
        "downloadConcurrentTasks" -> 1.0..5.0
        "maxCacheMb" -> 0.0..Int.MAX_VALUE.toDouble()
        "localFillFields" -> 0.0..LocalFillFields.ALL.toDouble()
        "lyricFontSize" -> 8.0..100.0
        "lyricAlpha" -> 0.0..100.0
        "lyricMaxLines" -> 1.0..20.0
        "lyricHAlign", "lyricVAlign" -> 0.0..2.0
        "lyricColorIndex" -> 0.0..32.0
        else -> error("未知数值设置$name")
    }
    require(number in range) { "$name 数值超出范围" }
    if (name !in setOf("lyricFontSize", "lyricMaxLines", "lyricAlpha")) {
        require(number == number.toInt().toDouble()) { "$name 必须为整数" }
    }
    return number
}

/** 调用方串行持有该配置文件。提交失败可能已改内存，返回前同步还原旧快照。 */
@SuppressLint("UseKtx")
internal inline fun SharedPreferences.commitOrRestore(message: String, change: SharedPreferences.Editor.() -> Unit) {
    val previous = all
    if (edit().apply(change).commit()) return
    try {
        replaceValues(previous, clear = true)
    } catch (rollback: Exception) {
        throw IllegalStateException(message, rollback)
    }
    error(message)
}

/** SharedPreferences只在一个commit中写入；同样用于事务回滚，失败必须显式上报。 */
@SuppressLint("UseKtx") // KTX.edit返回Unit，会丢失commit=false；恢复事务必须检测真实写入失败。
internal fun SharedPreferences.replaceValues(values: Map<String, *>, clear: Boolean = false) {
    val editor = edit()
    if (clear) editor.clear()
    values.forEach { (key, value) ->
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
            else -> error("不支持的设置类型: $key")
        }
    }
    check(editor.commit()) { "无法保存设置，恢复操作已中止" }
}
