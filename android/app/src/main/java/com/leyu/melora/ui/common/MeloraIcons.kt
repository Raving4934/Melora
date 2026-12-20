package com.leyu.melora.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** 侧栏、设置和操作抽屉共享 24 格画板，颜色随控件状态变化。 */
internal fun lineIcon(name: String, path: String, autoMirror: Boolean = false, filled: Boolean = false): ImageVector =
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
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

internal object MeloraIcons {
    val Menu = lineIcon("Menu", "M4 5.5H20 M4 12H20 M4 18.5H20")
    val Search = lineIcon("Search", "M18 10.6a7.4 7.4 0 1 1 -14.8 0a7.4 7.4 0 1 1 14.8 0 M16 16l4.8 4.8")
    val Charts = lineIcon("Charts", "M5 20V13.5 M12 20V3.5 M19 20V8.5")
    val Discover = lineIcon(
        "Discover",
        "M21.3 12a9.3 9.3 0 1 1 -18.6 0a9.3 9.3 0 1 1 18.6 0Z M16.2 7.8l-2.4 6-6 2.4 2.4-6Z",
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
    private const val HeartPath = "M12 20.7C10.2 19.2 2.5 13.8 2.5 8.9C2.5 3.7 8.6 1.7 12 6.3C15.4 1.7 21.5 3.7 21.5 8.9C21.5 13.8 13.8 19.2 12 20.7Z"
    val Heart = lineIcon("Heart", HeartPath)
    val HeartFilled = lineIcon("HeartFilled", HeartPath, filled = true)
    val Settings = lineIcon(
        "Settings",
        "M10 3Q10.2 2.5 11 2.5H13Q13.8 2.5 14 3L14.7 5L16.5 6L18.5 5.7Q19.2 5.5 19.6 6.3L20.8 8.4" +
            "Q21.2 9.1 20.7 9.7L19.4 11.1V12.9L20.7 14.3Q21.2 14.9 20.8 15.6L19.6 17.7Q19.2 18.5 18.5 18.3" +
            "L16.5 18L14.7 19L14 21Q13.8 21.5 13 21.5H11Q10.2 21.5 10 21L9.3 19L7.5 18L5.5 18.3Q4.8 18.5 4.4 17.7" +
            "L3.2 15.6Q2.8 14.9 3.3 14.3L4.6 12.9V11.1L3.3 9.7Q2.8 9.1 3.2 8.4L4.4 6.3Q4.8 5.5 5.5 5.7L7.5 6L9.3 5Z " +
            "M15.1 12a3.1 3.1 0 1 1 -6.2 0a3.1 3.1 0 1 1 6.2 0Z",
    )
    val Exit = lineIcon("Exit", "M12 2.7V11.6 M6.7 5.6a8.7 8.7 0 1 0 10.6 0")
    val Download = lineIcon("Download", "M12 3V15 M7 10l5 5 5-5 M3.5 15.5V18Q3.5 20.5 6 20.5H18Q20.5 20.5 20.5 18V15.5")
    val ChevronDown = lineIcon("ChevronDown", "M5 9l7 7 7-7")
    val ChevronRight = lineIcon("ChevronRight", "M9 5.5l6.5 6.5L9 18.5", autoMirror = true)
    val Back = lineIcon("Back", "M20 12H4 M11 5l-7 7 7 7", autoMirror = true)

    val Vinyl by lazy {
        lineIcon("Vinyl", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-7 0a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm-8.2-1.5a6.5 6.5 0 0 1 4.7-4.7m7.7 7.7a6.5 6.5 0 0 1-4.7 4.7")
    }
    val Song by lazy {
        lineIcon("Song", "M10 17V5l8-2v4l-8 2m0 8c0 1.7-1.6 3-3.4 3S3.5 19 3.5 17.5 5 15 6.9 15c1.6 0 3.1.8 3.1 2Z")
    }
    val Add by lazy { lineIcon("Add", "M12 5v14M5 12h14") }
    val Account by lazy {
        lineIcon("Account", "M15.5 8a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0ZM5.5 19a6.5 6.5 0 0 1 13 0")
    }
    val History by lazy {
        lineIcon("History", "M3.5 5v5h5m-4.8 0A8.5 8.5 0 1 1 5 17.5m7-10V12l3 2")
    }
    val Check by lazy { lineIcon("Check", "M4.5 12.5l5 5 10-11") }
    val Minus by lazy { lineIcon("Minus", "M5 12H19") }
    val Timer by lazy {
        lineIcon("Timer", "M9.5 2H14.5 M20 5.5L18 7.5 M20.2 13.5A8.2 8.2 0 1 1 3.8 13.5A8.2 8.2 0 1 1 20.2 13.5Z M12 13.5L15.2 10.3")
    }
    private const val SortLetters = "M15 10V6.5a2.75 2.75 0 0 1 5.5 0V10M15 8h5.5 M15 14h5.5L15 20h5.5"
    private val SortDownAZ by lazy { lineIcon("SortDownAZ", "M6.5 4V20 M2.5 16l4 4 4-4 $SortLetters") }
    private val SortUpAZ by lazy { lineIcon("SortUpAZ", "M6.5 20V4 M2.5 8l4-4 4 4 $SortLetters") }

    fun sortAZ(ascending: Boolean) = if (ascending) SortUpAZ else SortDownAZ

    val MultiSelect by lazy {
        lineIcon(
            "MultiSelect",
            "M3 7l2 2 4-4 M3 17l2 2 4-4 M13 5H21 M13 12H21 M13 19H21",
            autoMirror = true,
        )
    }
    val Ascending by lazy { lineIcon("Ascending", "M12 20V4 M5.5 10.5L12 4L18.5 10.5") }
    val Descending by lazy { lineIcon("Descending", "M12 4V20 M5.5 13.5L12 20L18.5 13.5") }
    val FileName by lazy {
        lineIcon("FileName", "M6.5 3H14L19.5 8.5V19Q19.5 21 17.5 21H6.5Q4.5 21 4.5 19V5Q4.5 3 6.5 3Z M14 3V8.5H19.5 M8.5 12.5H15.5 M8.5 16.5H13")
    }
    val Calendar by lazy {
        lineIcon("Calendar", "M5.5 5H18.5Q21 5 21 7.5V18Q21 20.5 18.5 20.5H5.5Q3 20.5 3 18V7.5Q3 5 5.5 5Z M7.5 3V7 M16.5 3V7 M3 10.5H21")
    }
    val Clock by lazy {
        lineIcon("Clock", "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 7V12L15.5 14")
    }
    val NextInQueue by lazy {
        lineIcon("NextInQueue", "M3 5.5H16 M3 11.5H11 M3 17.5H8 M14.2 11.5L21 16l-6.8 4.5Z", autoMirror = true)
    }
    val PlaylistAdd by lazy {
        lineIcon("PlaylistAdd", "M3 5.5H16 M3 11.5H11 M3 17.5H8 M16.8 11.9V20.1 M12.7 16H20.9", autoMirror = true)
    }
    val Remove by lazy { lineIcon("Remove", "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z M8 12H16") }
    val Play by lazy { lineIcon("Play", "M6.5 4.5Q6.5 3 8 4L20 11Q21.5 12 20 13L8 20Q6.5 21 6.5 19.5Z") }
    val Pause by lazy { lineIcon("Pause", "M6 4.5H9V19.5H6Z M15 4.5H18V19.5H15Z") }
    val Replay by lazy { lineIcon("Replay", "M13 2l-3.5 3.5L13 9 M10 5.5h2a7.8 7.8 0 1 1-7.8 7.8") }
    val Rename by lazy {
        lineIcon("Rename", "M4 15.5L15.6 3.9Q17 2.5 18.4 3.9L20.1 5.6Q21.5 7 20.1 8.4L8.5 20 3 21Z M14 5.5l4.5 4.5 M13 20.5H21")
    }
    val Trash by lazy {
        lineIcon("Trash", "M4 7h16M9 7V4h6v3m3 0-1 12H7L6 7m4 4v4m4-4v4")
    }
    val Refresh by lazy {
        lineIcon("Refresh", "M20 9A8.5 8.5 0 1 0 19.5 16 M20 3.8V9H14.8")
    }
    val Book by lazy {
        lineIcon("Book", "M12 7c-2.2-1.7-4.7-2.1-8-1.5v12c3.3-.6 5.8-.2 8 1.5 2.2-1.7 4.7-2.1 8-1.5v-12c-3.3-.6-5.8-.2-8 1.5v12")
    }
    val Link by lazy {
        lineIcon(
            "Link",
            "M10 13.8A4 4 0 0 0 15.7 13.9L19.8 9.8A4 4 0 0 0 14.15 4.15L12 6.3 " +
                "M14 10.2A4 4 0 0 0 8.3 10.1L4.2 14.2A4 4 0 0 0 9.85 19.85L12 17.7",
        )
    }
}
