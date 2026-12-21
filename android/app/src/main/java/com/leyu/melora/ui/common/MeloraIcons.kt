package com.leyu.melora.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** 侧栏、设置和操作抽屉共享 24 格画板，颜色随控件状态变化。 */
internal fun lineIcon(
    name: String,
    path: String,
    autoMirror: Boolean = false,
    width: Float = 1.8f,
): ImageVector =
    ImageVector.Builder(
        name = "Melora.$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply {
        addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

internal object MeloraIcons {
    val Menu = lineIcon("Menu", "M4 5.6h16M4 12h16M4 18.4h16", width = 2.35f)
    val Search = lineIcon("Search", "M18 10.6a7.4 7.4 0 1 1 -14.8 0a7.4 7.4 0 1 1 14.8 0 M16 16l4.8 4.8", width = 2.22f)
    val SettingsOutline by lazy {
        lineIcon(
            "SettingsOutline",
            "M10 3Q10.2 2.5 11 2.5H13Q13.8 2.5 14 3L14.7 5L16.5 6L18.5 5.7Q19.2 5.5 19.6 6.3L20.8 8.4" +
                "Q21.2 9.1 20.7 9.7L19.4 11.1V12.9L20.7 14.3Q21.2 14.9 20.8 15.6L19.6 17.7Q19.2 18.5 18.5 18.3" +
                "L16.5 18L14.7 19L14 21Q13.8 21.5 13 21.5H11Q10.2 21.5 10 21L9.3 19L7.5 18L5.5 18.3Q4.8 18.5 4.4 17.7" +
                "L3.2 15.6Q2.8 14.9 3.3 14.3L4.6 12.9V11.1L3.3 9.7Q2.8 9.1 3.2 8.4L4.4 6.3Q4.8 5.5 5.5 5.7L7.5 6L9.3 5Z " +
                "M15.1 12a3.1 3.1 0 1 1 -6.2 0a3.1 3.1 0 1 1 6.2 0Z",
            width = 2f,
        )
    }
    val Hot = lineIcon(
        "Hot",
        "M13 2 Q14 8 9 11 Q7 12 6 8 Q2 13 4.5 18 A8 8 0 0 0 19 10 Q19 13 16 14 Q17 7 13 2Z",
    )
    val Playlist = lineIcon(
        "Playlist",
        "M3 5H15 M3 11H12 M3 17H8 M18.5 17.2a3.1 2.8 0 1 1 -6.2 0a3.1 2.8 0 1 1 6.2 0V8L21 7",
    )
    val Headphones = lineIcon(
        "Headphones",
        "M3 15V12a9 9 0 0 1 18 0V15 M3 13H6.5Q8 13 8 14.5V19Q8 20.5 6.5 20.5H6Q3 20.5 3 17.5Z " +
            "M21 13H17.5Q16 13 16 14.5V19Q16 20.5 17.5 20.5H18Q21 20.5 21 17.5Z",
    )
    val Local = lineIcon(
        "Local",
        "M2.5 13L6 5.8Q6.5 4.8 8 4.8H16Q17.5 4.8 18 5.8L21.5 13 " +
            "M2.5 13Q2.5 12 4.2 12H19.8Q21.5 12 21.5 13V17.5Q21.5 19.5 19.5 19.5H4.5Q2.5 19.5 2.5 17.5Z M6.5 15.7h.2 M10 15.7h.2",
    )
    val FavoritesShortcut by lazy {
        lineIcon(
            "FavoritesShortcut",
            "M12 20.7C10.2 19.2 2.5 13.8 2.5 8.9C2.5 3.7 8.6 1.7 12 6.3C15.4 1.7 21.5 3.7 21.5 8.9C21.5 13.8 13.8 19.2 12 20.7Z",
        )
    }
    // 两种状态共享外轮廓，空心用奇偶填充挖空，切换时保持边缘不动。
    private const val HeartFront =
        "M12 5C15.7 0.8 22.7 2.9 22.7 9.1c0 4.9-4.8 9.1-9.3 12a2.6 2.6 0 0 1-2.8 0Q7.9 19.35 5.8 17.5"
    private const val HeartContour = HeartFront + "C3 15 1.3 12.2 1.3 9.1C1.3 2.9 8.3 0.8 12 5Z"
    val FavoriteOutline by duotoneIcon("FavoriteOutline") {
        shape(
            HeartContour +
                "M11 7.6C8.4 3.7 3.8 5 3.8 9.1c0 3.4 3.8 7.1 8.2 9.9 4.4-2.8 8.2-6.5 8.2-9.9C20.2 5 15.6 3.7 13 7.6q-1 1.4-2 0Z",
        )
    }
    val HeartFilled by duotoneIcon("HeartFilled") {
        shape(HeartContour, 0.78f)
        shape(HeartFront + "C9.4 14.1 9.5 8.4 12 5Z")
    }
    fun favorite(selected: Boolean) = if (selected) HeartFilled else FavoriteOutline
    val Download = lineIcon("Download", "M12 3V15 M7 10l5 5 5-5 M3.5 15.5V18Q3.5 20.5 6 20.5H18Q20.5 20.5 20.5 18V15.5")
    val ChevronUp by lazy { lineIcon("ChevronUp", "M5 15l7-7 7 7") }
    val ChevronDown = lineIcon("ChevronDown", "M5 9l7 7 7-7")
    val ChevronRight = lineIcon("ChevronRight", "M9 5.5l6.5 6.5L9 18.5", autoMirror = true)
    val Back = lineIcon("Back", "M20 12H4 M11 5l-7 7 7 7", autoMirror = true, width = 2.22f)

    val Add by lazy { lineIcon("Add", "M12 5v14M5 12h14", width = 2.22f) }
    val History by lazy {
        lineIcon("History", "M3.5 5v5h5m-4.8 0A8.5 8.5 0 1 1 5 17.5m7-10V12l3 2")
    }
    val Locate by duotoneIcon("Locate") {
        roundedLine("M12 2v2.6M22 12h-2.6M12 22v-2.6M2 12h2.6M4.6 12a7.4 7.4 0 1 0 14.8 0a7.4 7.4 0 1 0-14.8 0Z", 2.1f)
        shape("M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0Z")
    }
    val Close by lazy { lineIcon("Close", "M5.8 5.8l12.4 12.4M18.2 5.8 5.8 18.2", width = 2.22f) }
    val Check by lazy { lineIcon("Check", "M4.5 12.5l5 5 10-11", width = 2.22f) }
    val Minus by lazy { lineIcon("Minus", "M5 12H19", width = 2.22f) }
    val LyricsBold by lazy {
        // 字形高 18.15 格，对齐相邻的排版图标，保持相同的图标尺寸。
        lineIcon(
            "LyricsBold",
            "M7.5 4.45v15.1H13c5.7 0 5.7-7.95 0-7.95H8M7.5 4.45h5.2c4.6 0 4.6 7.15 0 7.15",
            width = 3.05f,
        )
    }
    val Timer by lazy {
        lineIcon("Timer", "M9.8 2.4h4.4M18 7l1.8-1.8M20 13.5a8 8 0 1 1-16 0 8 8 0 1 1 16 0ZM12 13.5l3.1-3.3", width = 2.15f)
    }
    val Shuffle by lazy {
        lineIcon(
            "Shuffle",
            "M2.6 6c3.3 0 4.6 1.6 6.4 3.6M2.6 18C10.8 18 11 6 18.2 6h2.9M17.4 2.6 21 6l-3.6 3.5" +
                "M13.6 14.5C15.5 17 16.2 18 19 18h2M17.4 14.5 21 18l-3.6 3.4",
            width = 2.28f,
        )
    }
    private const val RepeatPath = "M3.7 10V8.9q0-3.1 3.4-3.1h12.6M16.6 2.7l3.2 3.1-3.2 3.1" +
        "M20.3 14v1.1q0 3.1-3.4 3.1H4.3M7.4 21.3l-3.2-3.1 3.2-3.1"
    val Repeat by lazy { lineIcon("Repeat", RepeatPath, width = 2.2f) }
    val RepeatOne by lazy { lineIcon("RepeatOne", RepeatPath + "M10.5 10.7l2-1.6v5.8", width = 2.2f) }
    val PlaybackDevice by duotoneIcon("PlaybackDevice") {
        shape("M9.7 12a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0-4.6 0Z")
        roundedLine("M7.3 8.5a5.85 5.85 0 0 0 0 7M16.7 8.5a5.85 5.85 0 0 1 0 7", 2.2f)
        roundedLine("M4.4 5.7a9.9 9.9 0 0 0 0 12.6M19.6 5.7a9.9 9.9 0 0 1 0 12.6", 2.2f, 0.72f)
    }
    val Queue by duotoneIcon("Queue", autoMirror = true) {
        roundedLine("M2.9 5.6h11.6M2.9 11h8.4M2.9 16.4H8M18 16.6V7.5l3-1", 2.35f)
        shape("M19.15 17.3a3.75 3.35 0 1 1-7.5 0 3.75 3.35 0 1 1 7.5 0Z")
    }
    val Effects by duotoneIcon("Effects") {
        roundedLine("M3.1 15.6v-4a8.9 8.9 0 0 1 17.8 0v4M9.1 12v3.1M12 9.4v8.3M14.9 12v3.1", 1.95f)
        roundedLine("M4 14v4.4M20 14v4.4", 4f)
    }
    val MoreVertical by lazy { lineIcon("MoreVertical", "M12 5.1h.01M12 12h.01M12 18.9h.01", width = 3.64f) }
    val More by lazy { lineIcon("More", "M5.1 12h.01M12 12h.01M18.9 12h.01", width = 3.64f) }

    private const val SortLetters = "M15 10V6.5a2.75 2.75 0 0 1 5.5 0V10M15 8h5.5 M15 14h5.5L15 20h5.5"
    private val SortDownAZ by lazy { lineIcon("SortDownAZ", "M6.5 4V20 M2.5 16l4 4 4-4 $SortLetters", width = 2.04f) }
    private val SortUpAZ by lazy { lineIcon("SortUpAZ", "M6.5 20V4 M2.5 8l4-4 4 4 $SortLetters", width = 2.04f) }

    fun sortAZ(ascending: Boolean) = if (ascending) SortUpAZ else SortDownAZ

    val MultiSelect by lazy {
        lineIcon(
            "MultiSelect",
            "M3 7l2 2 4-4 M3 17l2 2 4-4 M13 5H21 M13 12H21 M13 19H21",
            autoMirror = true,
            width = 2.22f,
        )
    }
    val Ascending by lazy { lineIcon("Ascending", "M12 20V4 M5.5 10.5L12 4L18.5 10.5") }
    val Descending by lazy { lineIcon("Descending", "M12 4V20 M5.5 13.5L12 20L18.5 13.5") }
    val Book by lazy {
        lineIcon("Book", "M12 7c-2.2-1.7-4.7-2.1-8-1.5v12c3.3-.6 5.8-.2 8 1.5 2.2-1.7 4.7-2.1 8-1.5v-12c-3.3-.6-5.8-.2-8 1.5v12")
    }
}
