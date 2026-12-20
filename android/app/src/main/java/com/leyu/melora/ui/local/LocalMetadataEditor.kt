package com.leyu.melora.ui.local

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import coil3.compose.AsyncImage
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.local.LocalInfoGaps
import com.leyu.melora.playback.local.LocalMetadataSnapshot
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalTagFiller
import com.leyu.melora.playback.local.loadMetadataCover
import com.leyu.melora.playback.local.readLocalMetadata
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.MeloraSheetForm
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import com.leyu.melora.ui.common.lineIcon
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.delay

private val MetadataFillIcon = lineIcon(
    "MetadataFill",
    "M10 3 Q10 11 2 12 Q10 13 10 21 Q11 13 18 12 Q11 11 10 3Z M19 2V8 M16 5H22",
)

/** 不把封面和整份歌词放进系统 Bundle。转屏和系统选图时保留同一个文件快照。 */
internal class MetadataEditorModel : ViewModel() {
    var song by mutableStateOf<LocalSong?>(null)
        private set
    var draft by mutableStateOf<MetadataDraft?>(null)
    fun open(target: LocalSong?) {
        draft = null
        song = target
    }
}

internal class MetadataDraft(val snapshot: LocalMetadataSnapshot) {
    private val tags = snapshot.tags
    val title = TextFieldState(tags.title.orEmpty())
    val artist = TextFieldState(tags.artist.orEmpty())
    val album = TextFieldState(tags.album.orEmpty())
    private val originalYear = tags.year?.takeIf { it > 0 }?.toString().orEmpty()
    val year = TextFieldState(originalYear)
    val lyrics = TextFieldState(tags.lyrics.orEmpty())
    var cover by mutableStateOf<ByteArray?>(null)
    var manualCover by mutableStateOf(false)
    data class CoverRequest(val uri: Uri, val manual: Boolean)
    var coverRequest by mutableStateOf<CoverRequest?>(null)
    private var filledFields by mutableIntStateOf(0)

    fun finishCover(request: CoverRequest, bytes: ByteArray?) {
        if (coverRequest !== request) return
        if (bytes != null) {
            cover = bytes
            manualCover = request.manual
            retainDraftFields(LocalFillFields.COVER)
        }
        coverRequest = null
    }

    fun apply(result: LocalSearchMetadata, coverOnly: Boolean) {
        if (!coverOnly) {
            if (result.title.isNotBlank()) title.setTextAndPlaceCursorAtEnd(result.title)
            if (result.artist.isNotBlank()) artist.setTextAndPlaceCursorAtEnd(result.artist)
            if (result.album.isNotBlank()) album.setTextAndPlaceCursorAtEnd(result.album)
            if (result.year in 1000..9999) year.setTextAndPlaceCursorAtEnd(result.year.toString())
            if (result.lyrics.isNotBlank()) lyrics.setTextAndPlaceCursorAtEnd(result.lyrics)
        }
        if (result.coverUrl.isNotBlank() && (coverOnly || !manualCover)) {
            coverRequest = CoverRequest(result.coverUrl.toUri(), manual = coverOnly)
        }
        retainDraftFields(draftFieldMask)
    }

    val draftFieldMask: Int
        get() = (if (artist.text.isNotBlank()) LocalFillFields.ARTIST else 0) or
            (if (album.text.isNotBlank()) LocalFillFields.ALBUM else 0) or
            (if (year.text.isNotBlank()) LocalFillFields.YEAR else 0) or
            (if (lyrics.text.isNotBlank()) LocalFillFields.LYRICS else 0) or
            (if (cover?.isNotEmpty() == true) LocalFillFields.COVER else 0)

    // 草稿里已经填过、后来清空的字段由用户决定是否恢复。
    fun retainDraftFields(mask: Int) {
        filledFields = filledFields or mask
    }

    fun missingFields(): LocalInfoGaps {
        val present = filledFields or draftFieldMask
        return LocalInfoGaps(
            artist = tags.artist.isNullOrBlank() && present and LocalFillFields.ARTIST == 0,
            album = tags.album.isNullOrBlank() && present and LocalFillFields.ALBUM == 0,
            year = originalYear.isEmpty() && present and LocalFillFields.YEAR == 0,
            cover = tags.cover == null && !manualCover && coverRequest == null && present and LocalFillFields.COVER == 0,
            lyric = tags.lyrics.isNullOrBlank() && !snapshot.sidecar && present and LocalFillFields.LYRICS == 0,
        )
    }

    fun songForFill(): LocalSong = snapshot.local.copy(
        title = title.text.toString().trim(),
        artist = artist.text.toString().trim(),
        album = album.text.toString().trim(),
    )

    fun applySuggestion(suggestion: LocalTagPatch): List<String> {
        val gaps = missingFields()
        val patch = LocalTagPatch(
            artist = suggestion.artist?.takeIf { gaps.artist && it.isNotBlank() },
            album = suggestion.album?.takeIf { gaps.album && it.isNotBlank() },
            year = suggestion.year?.takeIf { gaps.year && it in 1000..9999 },
            cover = suggestion.cover?.takeIf { gaps.cover && it.isNotEmpty() },
            lyrics = suggestion.lyrics?.takeIf { gaps.lyric && it.isNotBlank() },
        )
        patch.artist?.let(artist::setTextAndPlaceCursorAtEnd)
        patch.album?.let(album::setTextAndPlaceCursorAtEnd)
        patch.year?.let { year.setTextAndPlaceCursorAtEnd(it.toString()) }
        patch.cover?.let { cover = it }
        patch.lyrics?.let(lyrics::setTextAndPlaceCursorAtEnd)
        retainDraftFields(draftFieldMask)
        return patch.fields
    }

    fun patch(): LocalTagPatch {
        fun changed(state: TextFieldState, original: String?) =
            state.text.toString().trim().takeIf { it != original.orEmpty().trim() }
        val date = year.text.toString().trim()
        val patch = LocalTagPatch(
            title = changed(title, tags.title),
            artist = changed(artist, tags.artist),
            album = changed(album, tags.album),
            year = when {
                date == originalYear -> null
                date.isEmpty() -> 0
                date.matches(Regex("[1-9][0-9]{3}")) -> date.toInt()
                else -> error("请填写四位年份或留空")
            },
            lyrics = lyrics.text.toString().takeIf { it != tags.lyrics.orEmpty() }?.ifBlank { "" },
            cover = cover?.takeUnless { it.contentEquals(tags.cover) || it.isEmpty() && tags.cover == null },
        )
        patch.validate()
        return patch
    }

    val changed: Boolean get() = title.text.toString() != tags.title.orEmpty() || artist.text.toString() != tags.artist.orEmpty() ||
        album.text.toString() != tags.album.orEmpty() || year.text.toString() != originalYear ||
        lyrics.text.toString() != tags.lyrics.orEmpty() || cover != null
}

private data class MetadataFillRequest(val song: LocalSong, val gaps: LocalInfoGaps)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LocalMetadataEditor(
    song: LocalSong,
    model: MetadataEditorModel,
    suggest: suspend (Context, LocalSong, LocalInfoGaps) -> LocalTagPatch? = LocalTagFiller::suggest,
) {
    val context = LocalContext.current
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetDismiss(sheet)
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var searchCover by remember { mutableStateOf<Boolean?>(null) }
    var confirm by remember { mutableStateOf<LocalTagPatch?>(null) }
    var submitted by remember { mutableStateOf(false) }
    val draft = model.draft
    var fillRequest by remember(draft) { mutableStateOf<MetadataFillRequest?>(null) }
    var fillStatus by remember(draft) { mutableStateOf<String?>(null) }
    var fillProgress by remember(fillRequest) { mutableStateOf(false) }
    val canFill by remember(draft) { derivedStateOf { draft != null && draft.title.text.isNotBlank() && draft.missingFields().any } }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.draft?.coverRequest = MetadataDraft.CoverRequest(uri, manual = true)
    }
    LaunchedEffect(song, attempt) {
        if (model.draft != null) return@LaunchedEffect
        error = null
        runCatchingCancellable { readLocalMetadata(context, song) }
            .onSuccess { model.draft = MetadataDraft(it) }
            .onFailure { error = if (it is IllegalStateException || it is IllegalArgumentException) it.message
                else "无法读取歌曲，请检查文件和目录权限" }
    }
    val coverRequest = draft?.coverRequest
    LaunchedEffect(coverRequest) {
        if (draft == null || coverRequest == null) return@LaunchedEffect
        error = null
        val bytes = runCatchingCancellable { loadMetadataCover(context, coverRequest.uri) }
            .onFailure { error = "无法读取这张封面，已保留原选择" }.getOrNull()
        draft.finishCover(coverRequest, bytes)
    }
    LaunchedEffect(draft) {
        if (draft != null) snapshotFlow { draft.draftFieldMask }.collect(draft::retainDraftFields)
    }
    LaunchedEffect(fillRequest) {
        if (fillRequest == null) return@LaunchedEffect
        delay(300)
        fillProgress = true
    }
    LaunchedEffect(draft, fillRequest) {
        val request = fillRequest ?: return@LaunchedEffect
        if (draft == null) return@LaunchedEffect
        try {
            val result = runCatchingCancellable { suggest(context, request.song, request.gaps) }
            if (draft !== model.draft || fillRequest !== request) return@LaunchedEffect
            fillStatus = when {
                result.isFailure -> "暂时无法补全，可稍后重试"
                draft.songForFill() != request.song -> "歌曲信息有改动，请重新补全"
                else -> {
                    val fields = result.getOrNull()?.let(draft::applySuggestion).orEmpty()
                    if (fields.isEmpty()) "未找到可补全的信息，可试试联网搜索"
                    else "已填入${fields.joinToString("、")}，可检查后写入"
                }
            }
        } finally {
            if (fillRequest === request) fillRequest = null
        }
    }
    fun stopFill() {
        fillRequest = null
        fillStatus = null
    }
    fun dismiss() = close {
        stopFill()
        model.open(null)
    }
    MeloraBottomSheet(onDismissRequest = { model.open(null) }, sheetState = sheet) {
        val palette = currentMeloraSheetPalette()
        val focus = LocalFocusManager.current
        val mode = searchCover
        val pending = confirm
        BackHandler(enabled = mode != null || pending != null) {
            searchCover = null
            confirm = null
        }
        if (mode != null && draft != null) {
            val query = draft.album.text.toString().trim().takeIf { mode && it.isNotBlank() }
                ?: listOf(draft.title.text, draft.artist.text).joinToString(" ").trim()
            LocalMetadataSearch(query, mode, draft.snapshot.local, onBack = { searchCover = null }) {
                draft.apply(it, mode)
                searchCover = null
            }
            return@MeloraBottomSheet
        }
        fun submit() {
            if (submitted || draft == null || coverRequest != null) return
            focus.clearFocus()
            stopFill()
            try {
                if (pending == null) {
                    confirm = draft.patch()
                    error = null
                } else {
                    val message = LocalTagFiller.requestMetadataWrite(context, draft.snapshot, pending)
                    submitted = true
                    PlaybackController.postMessage(context, message)
                    dismiss()
                }
            } catch (e: RuntimeException) { error = e.message ?: "请检查输入内容" }
        }
        MeloraSheetForm(
            modifier = Modifier.fillMaxWidth().imePadding().heightIn(max = 610.dp).fillMaxHeight()
                .testTag("metadata-editor").padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            fillBody = true,
            header = {
                FlowRow(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (pending == null) "编辑歌曲信息" else "确认写入原文件", Modifier.semantics { heading() },
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = palette.textMain)
                    if (pending == null) {
                        FlowRow(horizontalArrangement = Arrangement.End) {
                            MetadataLookupButton("联网搜索", MeloraIcons.Search, enabled = draft != null && coverRequest == null) {
                                focus.clearFocus()
                                stopFill()
                                searchCover = false
                            }
                            MetadataLookupButton("智能补全", MetadataFillIcon,
                                enabled = canFill && coverRequest == null && fillRequest == null,
                                working = fillProgress,
                            ) {
                                if (draft != null && fillRequest == null) {
                                    val gaps = draft.missingFields()
                                    if (gaps.any && draft.title.text.isNotBlank()) {
                                        focus.clearFocus()
                                        error = null
                                        fillStatus = null
                                        fillRequest = MetadataFillRequest(draft.songForFill(), gaps)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            body = { body ->
                Column(body.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (draft == null) {
                        if (error != null) TextButton(onClick = { attempt++ }) { Text("重新读取", color = palette.brand) }
                    } else if (pending != null) {
                        Text(song.title, fontWeight = FontWeight.Medium, fontSize = 16.sp, color = palette.textMain)
                        Text("仅写入以下标签。自动补全会保留这次手动修改的字段。", fontSize = 13.sp, color = palette.textSub)
                        val entries = listOf("歌曲名" to pending.title, "歌手" to pending.artist, "专辑" to pending.album,
                            "年份" to pending.year?.let { if (it == 0) "" else it.toString() },
                            "歌词" to pending.lyrics, "封面" to pending.cover?.let { if (it.isEmpty()) "" else "替换封面" })
                        for ((label, value) in entries) if (value != null) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(label, Modifier.width(68.dp), color = palette.textSub, fontSize = 14.sp)
                                Text(value.ifBlank { "移除" }, Modifier.weight(1f), fontSize = 14.sp,
                                    color = palette.textMain, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (pending.lyrics != null) Text("写入歌词会替换内嵌歌词和逐字版本，歌词来源恢复自动选择。外挂文件保持不变。",
                            fontSize = 12.sp, color = palette.textSub)
                    } else {
                        CoverEditor(draft, enabled = coverRequest == null,
                            onChoose = { stopFill(); choose.launch(arrayOf("image/*")) },
                            onSearch = { focus.clearFocus(); stopFill(); searchCover = true })
                        TagField("歌曲名", draft.title)
                        TagField("歌手", draft.artist)
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val scale = LocalDensity.current.fontScale
                            val yearWidth = (36 + 60 * scale).dp
                            if (maxWidth >= yearWidth + (40 + 80 * scale).dp) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TagField("专辑", draft.album, Modifier.weight(1f))
                                    TagField("年份", draft.year, Modifier.width(yearWidth), numeric = true)
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TagField("专辑", draft.album)
                                    TagField("年份", draft.year, numeric = true)
                                }
                            }
                        }
                        TagField("歌词", draft.lyrics, multiline = true)
                        if (draft.snapshot.sidecar) Text("检测到同名外挂歌词，自动模式会优先读取外挂文件。",
                            fontSize = 12.sp, color = palette.textSub)
                    }
                }
            },
            actions = {
                val hint = when {
                    error != null -> error.orEmpty()
                    draft == null -> "正在读取文件标签…"
                    coverRequest != null -> "正在读取封面…"
                    pending != null -> "若正在播放此文件，将在切歌后写入"
                    fillProgress -> "正在匹配歌曲信息…"
                    fillStatus != null -> fillStatus.orEmpty()
                    else -> "仅写入修改过的标签，不重命名文件"
                }
                Text(hint, Modifier.padding(vertical = 9.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error != null) palette.accent else palette.textSub,
                    fontSize = 12.sp, lineHeight = 17.sp, minLines = 2)
                MeloraSheetActionBar(
                    secondaryText = if (pending == null) "取消" else "返回编辑",
                    onSecondary = { if (pending == null) dismiss() else { confirm = null; error = null } },
                    primaryText = if (pending == null) "写入歌曲" else "确认写入",
                    primaryEnabled = draft?.changed == true && coverRequest == null && !submitted,
                    onPrimary = ::submit, stackWhenLabelsOverflow = true,
                )
            },
        )
    }
}

@Composable
private fun MetadataLookupButton(
    label: String, icon: ImageVector, enabled: Boolean, working: Boolean = false, onClick: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val color = if (enabled || working) palette.brand else palette.textMuted
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        if (working) MeloraWaitingIndicator(Modifier.size(16.dp), color, 1.8.dp)
        else Icon(icon, null, Modifier.size(16.dp), tint = color)
        Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 13.sp, color = color)
    }
}

@Composable
private fun CoverEditor(draft: MetadataDraft, enabled: Boolean, onChoose: () -> Unit, onSearch: () -> Unit) {
    val palette = currentMeloraSheetPalette()
    val bytes = draft.cover ?: draft.snapshot.tags.cover
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(82.dp).clip(RoundedCornerShape(13.dp)).background(palette.softFill)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "选择封面", onClick = onChoose),
            contentAlignment = Alignment.Center) {
            if (bytes != null && bytes.isNotEmpty()) {
                AsyncImage(bytes, "歌曲封面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else Icon(MeloraIcons.Vinyl, "暂无封面", Modifier.size(32.dp), tint = palette.textSub)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            TextButton(onClick = onChoose, enabled = enabled) { Text("本地选图", color = palette.brand) }
            TextButton(onClick = onSearch, enabled = enabled) { Text("搜索封面", color = palette.brand) }
        }
        if (draft.cover != null) IconButton(enabled = enabled, onClick = { draft.manualCover = false; draft.cover = null }) {
            Icon(MeloraIcons.Replay, "恢复原封面", tint = palette.textSub)
        }
        if (bytes != null && bytes.isNotEmpty()) IconButton(enabled = enabled, onClick = {
            draft.manualCover = true
            draft.cover = if (draft.snapshot.tags.cover == null) null else byteArrayOf()
        }) { Icon(MeloraIcons.Trash, "移除封面", tint = palette.textSub) }
    }
}

@Composable
private fun TagField(
    label: String,
    field: TextFieldState,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    multiline: Boolean = false,
) {
    val palette = currentMeloraSheetPalette()
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(palette.softFill)
        .padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(label, fontSize = 12.sp, color = palette.textSub)
        BasicTextField(
            state = field,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (multiline) 90.dp else 30.dp)
                .semantics { contentDescription = label },
            textStyle = LocalTextStyle.current.copy(fontSize = 15.sp, lineHeight = 22.sp, color = palette.textMain),
            cursorBrush = SolidColor(palette.brand),
            lineLimits = if (multiline) TextFieldLineLimits.MultiLine(maxHeightInLines = 7) else TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                imeAction = if (multiline) ImeAction.Default else ImeAction.Next,
            ),
        )
    }
}
