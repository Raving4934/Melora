package com.leyu.melora.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextTabItem
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.titleScrollToTop

internal val SearchTopBarHeight = 64.dp
private val SearchInputInset = (SearchTopBarHeight - SearchInputSectionHeight) / 2
private val SearchInputBottomSpacing = 14.dp
internal val SearchChromeHeaderHeight =
    SearchTopBarHeight + SearchInputSectionHeight + SearchInputInset + SearchInputBottomSpacing

internal fun searchExpectedTopBarHeight(suggestionsVisible: Boolean, inlineHeader: Boolean): Dp? = when {
    suggestionsVisible -> null
    inlineHeader -> SearchTopBarHeight
    else -> SearchChromeHeaderHeight
}

@Composable
internal fun SearchTopBar(
    navigationIcon: @Composable () -> Unit,
    selectedCategory: SearchCategory,
    onCategoryChange: (SearchCategory) -> Unit,
    onTitleClick: () -> Unit,
    inlineHeader: Boolean,
    panel: Boolean = false,
    input: @Composable () -> Unit,
) {
    val header = Modifier.fillMaxWidth().background(if (panel) CardWhite else chromeHeaderColor())
    val tabs: @Composable (Dp) -> Unit = { gap ->
        Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            SearchCategory.entries.forEachIndexed { index, category ->
                TextTabItem(
                    label = category.label,
                    selected = selectedCategory == category,
                    onClick = {
                        if (panel && inlineHeader && selectedCategory == category) onTitleClick() else onCategoryChange(category)
                    },
                    modifier = Modifier.padding(start = if (index == 0) 0.dp else gap),
                )
            }
        }
    }
    val title: @Composable () -> Unit = {
        Box(
            modifier = Modifier.fillMaxHeight().titleScrollToTop(onTitleClick),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text("搜索", fontSize = if (panel) 20.sp else 19.sp, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1)
        }
    }
    if (inlineHeader) {
        Row(
            header.padding(
                start = if (panel) SearchPanelContentInset else 4.dp,
                end = if (panel) SearchPanelContentInset else 16.dp,
            ),
        ) {
            Row(Modifier.height(SearchTopBarHeight), verticalAlignment = Alignment.CenterVertically) {
                navigationIcon()
                if (!panel) Spacer(Modifier.width(4.dp))
                title()
                Spacer(Modifier.width(16.dp))
                tabs(10.dp)
            }
            // 联想沿输入框向下展开，标题与输入框保持同一中线。
            Box(
                Modifier.weight(1f).padding(
                    start = 20.dp,
                    top = SearchInputInset,
                    bottom = if (panel) SearchInputBottomSpacing else 0.dp,
                ),
            ) { input() }
        }
    } else {
        Column(header) {
            Row(
                modifier = Modifier.fillMaxWidth().height(SearchTopBarHeight)
                    .padding(start = if (panel) SearchPanelContentInset else 4.dp, end = if (panel) SearchPanelContentInset else 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                navigationIcon()
                if (!panel) Spacer(Modifier.width(4.dp))
                title()
                BoxWithConstraints(Modifier.weight(1f).padding(start = 6.dp), contentAlignment = Alignment.CenterEnd) {
                    // 优先收紧分类间距，极窄窗口允许横滑，始终为标题保留完整宽度。
                    val tabWidth = with(LocalDensity.current) { 13.sp.toDp() } * 2 + 13.dp
                    val gap = ((maxWidth - tabWidth * SearchCategory.entries.size) / 2).coerceIn(0.dp, 12.dp)
                    Box(Modifier.horizontalScroll(rememberScrollState())) { tabs(gap) }
                }
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = if (panel) SearchPanelContentInset else 16.dp)
                    .padding(bottom = SearchInputInset + SearchInputBottomSpacing),
            ) {
                input()
            }
        }
    }
}
