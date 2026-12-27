package com.leyu.melora.ui.playlist

import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.glassPanel
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.PageCodec
import com.leyu.melora.playback.sdk.Tag
import com.leyu.melora.playback.sdk.TagGroup
import com.leyu.melora.playback.sdk.TagInfo
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.ChromeActionSurface
import com.leyu.melora.ui.common.SheetTagChip
import com.leyu.melora.ui.common.dotColor
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private val AllPlaylists = Tag("", "全部歌单")
private const val PLAYLIST_TAGS_TTL_MS = 7L * 24 * 60 * 60 * 1_000

private fun TagInfo.hasTags() = hotTag.isNotEmpty() || tags.any { it.list.isNotEmpty() }

private fun List<Tag>.encodeTags() = JSONArray().apply {
    forEach { tag -> put(JSONObject().put("id", tag.id).put("name", tag.name)) }
}

private fun JSONArray.decodeTags(): List<Tag> = List(length()) { index ->
    val tag = getJSONObject(index)
    Tag(tag.getString("id"), tag.getString("name"))
}

internal val playlistTagsCodec = PageCodec<TagInfo>(
    "playlist_tags",
    { value ->
        val groups = JSONArray().apply {
            value.tags.forEach { group -> put(JSONObject().put("name", group.name).put("tags", group.list.encodeTags())) }
        }
        JSONObject().put("hot", value.hotTag.encodeTags()).put("groups", groups)
    },
    { data ->
        val groups = data.getJSONArray("groups")
        TagInfo(data.getJSONArray("hot").decodeTags(), List(groups.length()) { index ->
            val group = groups.getJSONObject(index)
            TagGroup(group.getString("name"), group.getJSONArray("tags").decodeTags())
        }).takeIf(TagInfo::hasTags)
    },
)

/**
 * 歌单页顶栏筛选项（互相独立）：
 * 1. 当前平台与分类支持的排序段选
 * 2. 分类筛选胶囊 → 底部面板
 * 3. 平台仅在空间不足以常驻时显示折叠入口
 */
@Composable
fun PlaylistTopBarFilter(onOpenPlatformPicker: (() -> Unit)?) {
    val wide = onOpenPlatformPicker == null
    val labelSize = if (wide) 14.sp else 11.sp
    val platformId by MeloraSettings.playlistPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val tagName by MeloraSettings.playlistTagName.collectAsStateWithLifecycle()
    val tagId by MeloraSettings.playlistTagId.collectAsStateWithLifecycle()
    val sortOrder by MeloraSettings.playlistSort.collectAsStateWithLifecycle()
    var showCategorySheet by remember { mutableStateOf(false) }
    val sorting = playlistSorting(platform.id, tagId, sortOrder)

    val platformName = sourceAliasDisplay(platform.id, platform.label)
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = labelSize, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun textWidth(label: String) = with(density) {
        measurer.measure(label, style, maxLines = 1).size.width.toDp()
    }

    BoxWithConstraints(
        Modifier.fillMaxWidth().height(48.dp).padding(start = if (wide) 16.dp else 4.dp, end = 4.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        // 按默认分类预留固定位置，切换长标签和排序时不改变档位或按钮位置。
        val sortable = sorting.options.size > 1
        val sortLabel = sorting.options.maxOf { textWidth(it.label) }
        val tabWidth = maxOf(44.dp, sortLabel + 16.dp)
        val tabs = if (sortable) tabWidth * sorting.options.size else 0.dp
        val arrow = if (wide) 18.dp else 14.dp
        val fullCategory = textWidth(AllPlaylists.name) + 30.dp
        val fullSource = textWidth(platformName) + arrow + 28.dp
        val compact = !wide && maxWidth < tabs + fullCategory + fullSource + (if (sortable) 12.dp else 6.dp)
        val sourceLabel = if (compact) platformName.removeSuffix("音乐") else platformName
        val sourceWidth = if (wide) 0.dp else if (compact) textWidth(sourceLabel) + arrow + 20.dp else fullSource
        val categoryMin = maxOf(48.dp, textWidth("全部") + 22.dp)
        val collapsed = sortable && maxWidth < tabs + categoryMin + sourceWidth
        val sortWidth = if (collapsed) maxOf(48.dp, sortLabel + 22.dp) else tabs
        val gap = if (compact) 0.dp else 6.dp
        val available = maxWidth - sortWidth - sourceWidth - (if (sortable) gap else 0.dp) - (if (wide) 0.dp else gap)
        val tight = available < categoryMin
        // 极窄分屏叠加大字号时，用图标保留两个下拉入口和完整的平台名称。
        val cell = maxOf(48.dp, maxWidth / (if (sortable) 3 else 2))
        val categoryWidth = if (tight) cell else minOf(available, if (compact) fullCategory else fullCategory + 8.dp)

        Row(
            modifier = if (tight) Modifier.horizontalScroll(rememberScrollState()) else Modifier,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (collapsed) {
                PlaylistSortMenu(sorting, style, if (tight) cell else sortWidth, tight)
            } else if (sortable) {
                Row(Modifier.selectableGroup()) {
                    sorting.options.forEachIndexed { index, option ->
                        val selected = sorting.selected == option
                        Box(
                            Modifier.size(tabWidth, 44.dp).selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                            ) { MeloraSettings.updatePlaylistSort(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected && !wide) {
                                Box(
                                    Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)
                                        .size(17.dp, 3.dp).background(MeloraAppearance.brand, CircleShape),
                                )
                            }
                            Text(
                                option.label, style = style, maxLines = 1,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = when {
                                    !selected -> MeloraAppearance.textSub
                                    wide -> MeloraAppearance.textMain
                                    else -> MeloraAppearance.brand
                                },
                            )
                        }
                    }
                }
            }
            PlaylistFilterButton(
                label = if (compact && tagId.isEmpty()) "全部" else tagName,
                description = "选择歌单分类", style = style, width = categoryWidth,
                icon = if (tight) MeloraIcons.Playlist else null, expanded = showCategorySheet,
                onClick = { showCategorySheet = true },
            )
            if (onOpenPlatformPicker != null) PlaylistFilterButton(
                label = sourceLabel, description = "切换平台", style = style,
                width = if (tight) cell else sourceWidth, arrow = if (tight) 0.dp else arrow,
                platform = if (tight) null else platform, onClick = onOpenPlatformPicker,
            )
        }
    }

    if (showCategorySheet) {
        PlaylistCategorySheet(onDismiss = { showCategorySheet = false })
    }
}

@Composable
private fun PlaylistFilterButton(
    label: String,
    description: String,
    style: TextStyle,
    width: Dp,
    arrow: Dp = 14.dp,
    icon: ImageVector? = null,
    expanded: Boolean = false,
    platform: PlatformSource? = null,
    onClick: () -> Unit,
) {
    ChromeActionSurface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.size(width, 48.dp).semantics {
            contentDescription = description
            stateDescription = label
        },
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (platform != null) {
                val color = if (MeloraAppearance.isEInk) MeloraAppearance.textSub else platform.dotColor.copy(alpha = 0.55f)
                Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(5.dp))
            }
            if (icon != null) {
                Icon(icon, null, tint = MeloraAppearance.textMain, modifier = Modifier.size(20.dp))
            } else Text(
                label, style = style, color = MeloraAppearance.textMain,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            if (arrow > 0.dp) Icon(
                MeloraIcons.ChevronDown, contentDescription = null, tint = MeloraAppearance.textSub,
                modifier = Modifier.size(arrow).graphicsLayer { rotationZ = if (expanded) 180f else 0f },
            )
        }
    }
}

@Composable
private fun PlaylistSortMenu(sorting: PlaylistSorting, style: TextStyle, width: Dp, tight: Boolean) {
    var open by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val shape = RoundedCornerShape(16.dp)
    Box {
        PlaylistFilterButton(
            sorting.selected.label, "歌单排序", style, width,
            icon = if (!tight) null else if (sorting.selected == PlaylistSort.Hot) MeloraIcons.Hot else MeloraIcons.History,
            expanded = open,
        ) { open = true }
        val eInk = MeloraAppearance.isEInk
        val light = !MeloraAppearance.isDark && !eInk
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            shape = shape,
            containerColor = if (eInk) CardWhite else Color.Transparent,
            tonalElevation = 0.dp,
            modifier = Modifier
                .glassPanel(
                    baseColor = if (light) LightSheetFrost.base else CardWhite,
                    shape = shape,
                    frostTint = if (light) LightSheetFrost.tint else Color.Unspecified,
                )
                .then(if (eInk) Modifier.border(MeloraAppearance.cardBorder, shape) else Modifier),
        ) {
            CompositionLocalProvider(LocalDensity provides density) {
                sorting.options.forEachIndexed { index, option ->
                    val isSelected = option == sorting.selected
                    DropdownMenuItem(
                        modifier = Modifier.semantics { selected = isSelected },
                        text = { Text(option.label, color = if (isSelected) MeloraAppearance.brand else MeloraAppearance.textMain) },
                        trailingIcon = {
                            if (isSelected) Icon(MeloraIcons.Check, null, tint = MeloraAppearance.brand, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            open = false
                            MeloraSettings.updatePlaylistSort(index)
                        },
                    )
                }
            }
        }
    }
}

/** 歌单分类面板：分维度 Section 呈现（热门/语种/风格/场景/主题），置顶全部歌单。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistCategorySheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val platformId by MeloraSettings.playlistPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val selectedTagId by MeloraSettings.playlistTagId.collectAsStateWithLifecycle()
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val cacheKey = "playlistTags.$platformId"
    var tagInfo by remember(cacheKey) { mutableStateOf(OnlineCache.peek<TagInfo>(cacheKey)) }
    LaunchedEffect(cacheKey) {
        val fresh = runCatchingCancellable {
            OnlineCache.refreshPage(
                context, cacheKey, PLAYLIST_TAGS_TTL_MS, playlistTagsCodec,
                cancelWhenUnobserved = true,
                acceptCached = TagInfo::hasTags,
                cacheResult = TagInfo::hasTags,
                onCached = { tagInfo = it },
            ) { OnlineRepository.playlistTags(context, platformId) }
        }.getOrNull()
        if (fresh?.hasTags() == true) {
            tagInfo = fresh
        } else if (tagInfo == null) {
            tagInfo = TagInfo(emptyList(), emptyList())
        }
    }

    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        tonalElevation = 0.dp,
        frost = SheetFrost.Category,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = "${sourceAliasDisplay(platform.id, platform.label)}歌单分类",
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MeloraAppearance.textMain,
                modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
            )

            PlaylistCategoryList(tagInfo, selectedTagId) { tag ->
                closeSheet {
                    MeloraSettings.updatePlaylistTag(tag.id, tag.name)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
internal fun PlaylistCategoryList(tagInfo: TagInfo?, selectedTagId: String, onSelectTag: (Tag) -> Unit) {
    val loading = tagInfo == null
    var slowLoad by remember(loading) { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if (loading) {
            delay(400)
            slowLoad = true
        }
    }
    val eInk = MeloraAppearance.isEInk
    val alpha = animateFloatAsState(if (loading) 0f else 1f, if (eInk) snap() else tween(160), label = "playlistTags")
    val reveal = Modifier.graphicsLayer { this.alpha = alpha.value }
    Column(
        modifier = Modifier.fillMaxWidth().height(440.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CategoryGroupSection("热门推荐", headingEnd = {
            AnimatedVisibility(
                slowLoad,
                enter = if (eInk) EnterTransition.None else fadeIn(),
                exit = if (eInk) ExitTransition.None else fadeOut(tween(120)),
            ) {
                MeloraWaitingIndicator(
                    modifier = Modifier.padding(start = 8.dp).size(12.dp)
                        .semantics { contentDescription = "正在加载分类" },
                    color = MeloraAppearance.textSub, strokeWidth = 1.5.dp,
                )
            }
        }) {
            SheetTagChip(AllPlaylists.name, selectedTagId == AllPlaylists.id, onClick = { onSelectTag(AllPlaylists) })
            tagInfo?.hotTag?.forEach { tag ->
                SheetTagChip(tag.name, selectedTagId == tag.id, modifier = reveal, onClick = { onSelectTag(tag) })
            }
        }
        tagInfo?.tags?.forEach { group ->
            if (group.list.isNotEmpty()) {
                CategoryGroupSection(group.name, modifier = reveal) {
                    group.list.forEach { tag ->
                        SheetTagChip(tag.name, selectedTagId == tag.id, onClick = { onSelectTag(tag) })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryGroupSection(
    title: String,
    modifier: Modifier = Modifier,
    headingEnd: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MeloraAppearance.textSub)
            headingEnd()
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}
