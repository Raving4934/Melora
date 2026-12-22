package com.leyu.melora.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.leyu.melora.BuildConfig
import com.leyu.melora.R
import com.leyu.melora.playback.ApkUpdater
import com.leyu.melora.playback.CrashLogger
import com.leyu.melora.playback.UpdateChecker
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.theme.MeloraAppearance
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AboutLayout(
    val split: Boolean,
    val gap: Dp,
    val brandHeight: Dp,
    val questionHeight: Dp,
) {
    Phone(false, 14.dp, 162.dp, 54.dp),
    PortraitTablet(false, 16.dp, 210.dp, 62.dp),
    ShortSingle(false, 12.dp, 132.dp, 54.dp),
    Short(true, 12.dp, 132.dp, 56.dp),
    Wide(true, 16.dp, 208.dp, 66.dp),
}

@Composable
internal fun AboutSubPage(onBack: () -> Unit) {
    val updater: ApkUpdater = viewModel(factory = ApkUpdater.factory)
    var modal by remember { mutableStateOf<AboutModal?>(null) }

    ChromeScaffold(expectedTopBarHeight = 64.dp, topBar = { SubPageTopBar(title = "关于乐屿", onBack = onBack) }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 使用扣除常驻侧栏后的内容宽度。高而窄的平板窗口仍按阅读顺序纵排。
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val short = maxHeight < 480.dp
            val layout = when {
                short && maxWidth >= 340.dp + 280.dp * fontScale -> AboutLayout.Short
                short -> AboutLayout.ShortSingle
                maxWidth < 632.dp * fontScale -> AboutLayout.Phone
                maxHeight > maxWidth * 1.2f -> AboutLayout.PortraitTablet
                else -> AboutLayout.Wide
            }
            LazyColumn(
                overscrollEffect = rememberListEdgeEffect(),
                modifier = Modifier.fillMaxSize(),
                contentPadding = chromeContentPadding(PaddingValues(horizontal = 16.dp, vertical = if (short) 4.dp else 10.dp)),
            ) {
                item {
                    AboutPanels(layout, updater::checkForUpdates) { modal = it }
                }
            }
        }
    }
    modal?.let { AboutModalSheet(modal = it, onDismiss = { modal = null }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutPanels(layout: AboutLayout, onUpdate: () -> Unit, onOpen: (AboutModal) -> Unit) {
    val spacing = Arrangement.spacedBy(layout.gap)
    // 保持问题列表在同一组合位置，旋转或拖动分屏时保留每个问题的展开状态。
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = spacing,
        verticalArrangement = spacing,
        maxItemsInEachRow = if (layout.split) 2 else 1,
    ) {
        Column(
            modifier = if (layout.split) Modifier.widthIn(min = 298.dp).fillMaxWidth(0.44f) else Modifier.fillMaxWidth(),
            verticalArrangement = spacing,
        ) {
            AboutBrand(layout, onUpdate)
            if (layout.split) AboutResources(onOpen)
        }
        AboutQuestions(layout, Modifier.weight(1f))
        if (!layout.split) AboutResources(onOpen)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutBrand(layout: AboutLayout, onUpdate: () -> Unit) {
    val context = LocalContext.current
    val ink = MeloraAppearance.isEInk
    val secondary = when {
        ink -> SettingsTextSub
        MeloraAppearance.isDark -> Color(0xFFBACCE8)
        else -> Color(0xFF486286)
    }
    SettingsCard(Modifier.testTag("about-brand"), contentPadding = PaddingValues(0.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val short = layout == AboutLayout.Short || layout == AboutLayout.ShortSingle
            val wide = !short && maxWidth >= 412.dp
            var actionsWidth by remember { mutableIntStateOf(0) }
            AboutLandscape(Modifier.matchParentSize()) { actionsWidth }
            Column(
                modifier = Modifier
                    .heightIn(min = layout.brandHeight)
                    .padding(horizontal = if (wide) 24.dp else 16.dp, vertical = if (short) 10.dp else 20.dp),
                verticalArrangement = Arrangement.spacedBy(
                    when {
                        short -> 6.dp
                        wide -> 20.dp
                        else -> 14.dp
                    },
                    Alignment.CenterVertically,
                ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painterResource(R.drawable.ic_melora_logo),
                        contentDescription = null,
                        modifier = Modifier.size(if (wide) 52.dp else 42.dp),
                        colorFilter = if (ink) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            buildAnnotatedString {
                                append("乐屿 ")
                                withStyle(SpanStyle(fontSize = if (wide) 21.sp else 17.sp, fontWeight = FontWeight.SemiBold)) {
                                    append("Melora")
                                }
                            },
                            fontSize = if (wide) 24.sp else 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = SettingsTextMain,
                        )
                        Text("Android · v${BuildConfig.VERSION_NAME}", color = secondary, fontSize = if (wide) 14.sp else 12.sp)
                    }
                }
                FlowRow(
                    modifier = Modifier.onSizeChanged { actionsWidth = it.width },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(
                        onClick = onUpdate,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (ink) Color.Black else Color(0xFF3567E8),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(SettingsIcons.CheckForUpdates, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("检测更新", fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    TextButton(
                        onClick = { context.openProjectLink(UpdateChecker.RELEASES_PAGE_URL) },
                        colors = ButtonDefaults.textButtonColors(contentColor = secondary),
                    ) {
                        Text("版本记录", fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Spacer(Modifier.width(5.dp))
                        Icon(SettingsIcons.ExternalLink, null, Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutResources(onOpen: (AboutModal) -> Unit) {
    SettingsCard(Modifier.testTag("about-resources"), contentPadding = PaddingValues(vertical = 4.dp)) {
        SettingsEntryItem(SettingsIcons.Diagnostics, "崩溃日志") { onOpen(AboutModal.CrashLog) }
        SettingsDivider(Modifier.padding(start = 60.dp))
        SettingsEntryItem(SettingsIcons.Shield, "用户隐私协议") { onOpen(AboutModal.Privacy) }
        SettingsDivider(Modifier.padding(start = 60.dp))
        SettingsEntryItem(SettingsIcons.Code, "开源许可") { onOpen(AboutModal.Licenses) }
        SettingsDivider(Modifier.padding(start = 60.dp))
        SettingsEntryItem(SettingsIcons.License, "免责声明") { onOpen(AboutModal.Disclaimer) }
    }
}

private enum class AboutQuestion(val title: String, val answer: String) {
    Official(
        "如何获取官方版本？",
        "点击「版本记录」打开乐屿的 GitHub 发布页，选择 Android 版本下载。乐屿只在 GitHub 发布，未开设官方媒体账号。",
    ),
    Playback(
        "为什么能搜到歌曲却无法播放？",
        "搜索结果和播放链接来自不同的接口。请在「设置」里的「自定义源」检查音源是否可用，以及是否支持这首歌所在的平台。",
    ),
    Sync(
        "如何与 Web 版同步？",
        "在两端的「同步与备份」里配置相同的 WebDAV 服务器和子文件夹，保存后开启「同步我的记录」，即可同步收藏、歌单、最近播放和听书断点。",
    ),
    Signature(
        "遇到广告或签名不一致怎么办？",
        "如果出现广告引流、异常权限请求或更新时提示签名不一致，请先核对安装包来源。确认是第三方修改版后，备份个人数据，再卸载并安装官方版本。",
    ),
    Groups(
        "乐屿有官方交流群吗？",
        "乐屿没有建立或授权任何 QQ 群、微信群或 Telegram 群，也不会收取入群费用。请勿轻信以官方名义发出的邀请。",
    ),
    Feedback(
        "遇到问题如何反馈？",
        "请在 GitHub 描述问题和复现步骤。打开反馈页会预填设备信息和最近的崩溃日志，请先在「崩溃日志」中检查是否有隐私信息。",
    ),
}

@Composable
private fun AboutQuestions(layout: AboutLayout, modifier: Modifier) {
    val spacious = layout == AboutLayout.Wide || layout == AboutLayout.PortraitTablet
    val inset = if (spacious) 22.dp else 16.dp
    SettingsCard(modifier.testTag("about-questions"), contentPadding = PaddingValues(vertical = 6.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = inset, vertical = if (spacious) 18.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(SettingsIcons.Help, null, Modifier.size(if (spacious) 22.dp else 19.dp), tint = SettingsBrandBlue)
            Spacer(Modifier.width(7.dp))
            Text("常见问题", color = SettingsTextMain, fontSize = if (spacious) 18.sp else 16.sp, fontWeight = FontWeight.Bold)
        }
        AboutQuestion.entries.forEachIndexed { index, question ->
            if (index > 0) SettingsDivider(Modifier.padding(horizontal = inset))
            Question(question, layout.questionHeight, inset, spacious)
        }
    }
}

@Composable
private fun Question(question: AboutQuestion, rowHeight: Dp, inset: Dp, spacious: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起答案" else "展开答案") { expanded = !expanded }
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .heightIn(min = rowHeight)
            .padding(horizontal = inset, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            question.title,
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
            fontSize = if (spacious) 15.sp else 14.sp,
            color = if (expanded) SettingsBrandBlue else SettingsTextMain,
        )
        Icon(
            if (expanded) MeloraIcons.ChevronUp else MeloraIcons.ChevronDown,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = if (expanded) SettingsBrandBlue else SettingsTextSub,
        )
    }
    if (expanded) {
        Column(
            Modifier.padding(start = inset, end = inset, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(question.answer, fontSize = if (spacious) 14.sp else 13.sp, lineHeight = 21.sp, color = SettingsTextSub)
            if (question == AboutQuestion.Feedback) IssueLink()
        }
    }
}

@Composable
private fun IssueLink() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    TextButton(
        onClick = {
            scope.launch {
                val body = withContext(Dispatchers.IO) {
                    URLEncoder.encode(buildIssueBody(CrashLogger.readLog()), "UTF-8")
                }
                context.openProjectLink("https://github.com/Raving4934/Melora/issues/new?body=$body")
            }
        },
        colors = ButtonDefaults.textButtonColors(contentColor = SettingsBrandBlue),
    ) {
        Text("前往 GitHub 提交 Issue", modifier = Modifier.weight(1f, fill = false), fontSize = 14.sp)
        Spacer(Modifier.width(6.dp))
        Icon(SettingsIcons.ExternalLink, null, Modifier.size(16.dp))
    }
}

private fun buildIssueBody(log: String?): String {
    val logSection = log?.takeIf { it.isNotBlank() }?.take(4000) ?: "（暂无崩溃日志）"
    return """
        ### 问题描述
        <!-- 请补充复现步骤、截图或其他说明 -->

        ### 设备信息
        ${CrashLogger.getDeviceInfo()}

        ### 崩溃日志
        $logSection
    """.trimIndent()
}
