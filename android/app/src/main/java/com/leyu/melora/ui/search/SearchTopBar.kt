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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.TextTabItem
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.titleScrollToTop

private val SearchInputBottomSpacing = 14.dp

private fun searchInputInset(titleHeight: Dp) = (titleHeight - SearchInputSectionHeight) / 2

internal fun searchExpectedTopBarHeight(titleHeight: Dp, suggestionsVisible: Boolean, inlineHeader: Boolean): Dp? = when {
    suggestionsVisible -> null
    inlineHeader -> titleHeight
    else -> titleHeight + SearchInputSectionHeight + searchInputInset(titleHeight) + SearchInputBottomSpacing
}

@Composable
internal fun SearchTopBar(
    navigationIcon: @Composable () -> Unit,
    selectedCategory: SearchCategory,
    onCategoryChange: (SearchCategory) -> Unit,
    onTitleClick: () -> Unit,
    inlineHeader: Boolean,
    titleHeight: Dp,
    panel: Boolean = false,
    isDetail: Boolean = false,
    input: @Composable () -> Unit,
) {
    val header = Modifier.fillMaxWidth().background(if (panel) CardWhite else chromeHeaderColor())
    val inputInset = searchInputInset(titleHeight)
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
            ChromeTitle("搜索", primary = !isDetail, fontSize = if (panel) 20.sp else 19.sp)
        }
    }
    if (inlineHeader) {
        Row(
            header.padding(
                start = if (panel) SearchPanelContentInset else 4.dp,
                end = if (panel) SearchPanelContentInset else 16.dp,
            ),
        ) {
            Row(Modifier.height(titleHeight), verticalAlignment = Alignment.CenterVertically) {
                navigationIcon()
                if (!panel) Spacer(Modifier.width(4.dp))
                title()
                Spacer(Modifier.width(16.dp))
                tabs(10.dp)
            }
            // 同排时让留白落在分类与搜索框之间，联想列表沿用输入框宽度。
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.padding(
                    start = 20.dp,
                    top = inputInset,
                    bottom = if (panel) SearchInputBottomSpacing else 0.dp,
                ).widthIn(max = if (panel) 400.dp else 360.dp),
            ) { input() }
        }
    } else {
        Column(header) {
            Row(
                modifier = Modifier.fillMaxWidth().height(titleHeight)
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
                    .padding(bottom = inputInset + SearchInputBottomSpacing),
            ) {
                input()
            }
        }
    }
}
