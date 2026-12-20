package com.leyu.melora.ui.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.chromeHeaderColor
import androidx.compose.foundation.background
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextTabItem
import com.leyu.melora.ui.common.titleScrollToTop

internal val SearchTopBarHeight = 64.dp

// 同一套分类和搜索输入；常驻侧栏已标明搜索页，宽屏省去重复标题。
@Composable
internal fun SearchTopBar(
    navigationIcon: @Composable () -> Unit,
    selectedCategory: SearchCategory,
    onCategoryChange: (SearchCategory) -> Unit,
    onTitleClick: () -> Unit,
    wide: Boolean,
    input: @Composable () -> Unit,
) {
    val header = Modifier.fillMaxWidth().background(chromeHeaderColor())
    val tabs: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchCategory.entries.forEachIndexed { index, category ->
                TextTabItem(
                    label = category.label,
                    selected = selectedCategory == category,
                    onClick = {
                        if (wide && selectedCategory == category) onTitleClick() else onCategoryChange(category)
                    },
                    modifier = Modifier.padding(start = if (wide && index == 0) 0.dp else 12.dp),
                )
            }
        }
    }
    if (wide) {
        Row(header.padding(horizontal = 16.dp)) {
            Box(Modifier.height(SearchTopBarHeight), contentAlignment = Alignment.CenterStart) { tabs() }
            // 联想列表只向下展开，分类与输入框始终共用同一中线。
            Box(Modifier.weight(1f).padding(start = 24.dp, top = SearchInputContainerBottomPadding)) { input() }
        }
    } else {
        Column(header) {
            Row(
                modifier = Modifier.fillMaxWidth().height(SearchTopBarHeight).padding(start = 4.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                navigationIcon()
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 4.dp).titleScrollToTop(onTitleClick),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text("搜索", fontSize = 19.sp, fontWeight = FontWeight.Medium, color = TextMain)
                }
                tabs()
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = SearchInputContainerBottomPadding)) {
                input()
            }
        }
    }
}
