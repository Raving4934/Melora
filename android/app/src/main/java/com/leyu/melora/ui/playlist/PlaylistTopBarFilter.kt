package com.leyu.melora.ui.playlist

import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.Tag
import com.leyu.melora.playback.sdk.TagInfo
import com.leyu.melora.ui.common.ChromeActionSurface
import com.leyu.melora.ui.common.SheetTagChip
import com.leyu.melora.ui.common.dotColor
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay

private val AllPlaylists = Tag("", "全部歌单")

/**
 * 歌单页顶栏右侧三件套（互相独立）：
 * 1. 当前平台与分类支持的排序段选
 * 2. 分类筛选胶囊 → 底部面板
 * 3. 平台胶囊 → 顶栏平台选择态（由宿主切换，五个平台）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistTopBarFilter(wide: Boolean = false, onOpenPlatformPicker: () -> Unit) {
    val labelSize = if (wide) 14.sp else 11.sp
    val platformId by MeloraSettings.playlistPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val tagName by MeloraSettings.playlistTagName.collectAsStateWithLifecycle()
    val tagId by MeloraSettings.playlistTagId.collectAsStateWithLifecycle()
    val sortOrder by MeloraSettings.playlistSort.collectAsStateWithLifecycle()
    var showCategorySheet by remember { mutableStateOf(false) }
    val sorting = playlistSorting(platform.id, tagId, sortOrder)

    Row(
        modifier = Modifier
            .height(48.dp)
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 1. 排序
        if (sorting.options.size > 1) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Transparent,
                modifier = Modifier.height(48.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(2.dp)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    sorting.options.forEachIndexed { index, option ->
                        val isSelected = sorting.selected == option
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = Color.Transparent,
                            modifier = Modifier
                                .height(44.dp)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    indication = null,
                                    interactionSource = remember(index) { MutableInteractionSource() },
                                ) { MeloraSettings.updatePlaylistSort(index) },
                        ) {
                            Box(
                                modifier = Modifier.fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = option.label,
                                    fontSize = labelSize,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) MeloraAppearance.brand else MeloraAppearance.textSub,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
        }

        // 2. 分类筛选
        ChromeActionSurface(
            onClick = { showCategorySheet = true },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = 9.dp, end = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = tagName,
                    fontSize = labelSize,
                    fontWeight = FontWeight.SemiBold,
                    color = MeloraAppearance.textMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = if (wide) 142.dp else 86.dp),
                )
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "选择歌单分类",
                    tint = MeloraAppearance.textSub,
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { rotationZ = if (showCategorySheet) 180f else 0f },
                )
            }
        }

        Spacer(Modifier.width(6.dp))

        // 3. 平台入口：点击进入顶栏平台选择态（五个平台）
        ChromeActionSurface(
            onClick = onOpenPlatformPicker,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = 9.dp, end = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (MeloraAppearance.isEInk) MeloraAppearance.textSub else platform.dotColor.copy(alpha = 0.55f)),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = sourceAliasDisplay(platform.id, platform.label),
                    fontSize = labelSize,
                    fontWeight = FontWeight.SemiBold,
                    color = MeloraAppearance.textMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = if (wide) 130.dp else 90.dp),
                )
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "切换平台",
                    tint = MeloraAppearance.textSub,
                    modifier = Modifier.size(if (wide) 18.dp else 14.dp),
                )
            }
        }
    }

    if (showCategorySheet) {
        PlaylistCategorySheet(onDismiss = { showCategorySheet = false })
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
        val cached = OnlineCache.get<TagInfo>(cacheKey, OnlineCache.CATALOG_TTL_MS)
        if (cached != null) {
            tagInfo = cached
            return@LaunchedEffect
        }
        val fresh = runCatchingCancellable { OnlineRepository.playlistTags(context, platformId) }.getOrNull()
        if (fresh != null && (fresh.hotTag.isNotEmpty() || fresh.tags.any { it.list.isNotEmpty() })) {
            OnlineCache.put(cacheKey, fresh)
            tagInfo = fresh
        } else if (tagInfo == null) {
            tagInfo = TagInfo(emptyList(), emptyList())
        }
    }

    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        tonalElevation = 0.dp,
        lightFrostTint = LightSheetFrost.categoryTint,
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
    val alpha = animateFloatAsState(if (loading) 0f else 1f, tween(160), label = "playlistTags")
    val reveal = Modifier.graphicsLayer { this.alpha = alpha.value }
    Column(
        modifier = Modifier.fillMaxWidth().height(440.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CategoryGroupSection("热门推荐", headingEnd = {
            AnimatedVisibility(slowLoad, enter = fadeIn(), exit = fadeOut(tween(120))) {
                CircularProgressIndicator(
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
