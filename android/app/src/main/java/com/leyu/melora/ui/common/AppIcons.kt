package com.leyu.melora.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 应用自绘图标（原 res/drawable 矢量 1:1 转为 ImageVector，Compose 专用）。
 * 悬浮歌词窗、通知栏与启动图标仍保留 drawable 资源（View API / 系统要求）。
 */

private val MeloraMarkBlue = Color(0xFF5B89FA)

private const val MeloraMarkWave =
    "m1.335 16.48c4.49-8.13 7.9-13.79 11.52-13.79 3.14 0 4.86 3.15 6.45 6.5 0.58 1.23 1.58 1.11 2.06 0.18 2.63-5.04 4.87-8.37 7.74-8.37 3.88 0 7.84 6.77 11.75 14.35 0.84 1.69-0.31 2.96-1.29 2.49-1.37-0.9-6.95-11.49-11.01-11.49-3.02 0-5.79 6.93-7.43 9.89-0.66 1.15-1.75 1.05-2.41-0.25-1.81-3.77-3.26-6.52-4.94-6.52-1.8 0-3.49 4.21-5.83 8.19-1.05 1.83-2.84 2.87-4.29 2.87-2.26 0-3.22-2.19-2.32-4.05z"

private const val MeloraMarkPlay =
    "m26.795 20.15v-8.87c0-1.03 1.09-1.49 1.94-0.9l5.99 4.37c0.7 0.5 0.64 1.6-0.11 2.11l-6.01 4.22c-0.92 0.63-1.81 0.12-1.81-0.93z"

/**
 * 关于页品牌标识：声波与播放按钮（蓝色固定）。
 * 视口按内容包围盒裁剪（原稿顶部含约 1/4 透明留白）；字标由界面文本承担。
 * 注意：Image 按 ImageVector 固有尺寸渲染，展示尺寸由 defaultWidth/Height 决定。
 */
internal val MeloraAboutMark: ImageVector by lazy {
    ImageVector.Builder(
        name = "MeloraAboutMark",
        defaultWidth = 150.dp,
        defaultHeight = 79.6.dp,
        viewportWidth = 42.146f,
        viewportHeight = 22.355f,
    ).apply {
        addPath(pathData = addPathNodes(MeloraMarkWave), fill = SolidColor(MeloraMarkBlue))
        addPath(pathData = addPathNodes(MeloraMarkPlay), fill = SolidColor(MeloraMarkBlue))
    }.build()
}

/** 章节顺序使用长短条，和本地歌曲的字母排序区分。 */
internal val ChapterAscendingIcon by lazy {
    lineIcon("ChapterAscending", "M5.5 20V4M2.3 7.3 5.5 4l3.2 3.3M12 5h9M12 12h6M12 19h3", width = 2.3f)
}

internal val ChapterDescendingIcon by lazy {
    lineIcon("ChapterDescending", "M5.5 4v16M2.3 16.7 5.5 20l3.2-3.3M12 5h3M12 12h6M12 19h9", width = 2.3f)
}
