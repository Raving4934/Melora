package com.leyu.melora.ui.settings

import com.leyu.melora.ui.common.duotoneIcon
import com.leyu.melora.ui.common.lineIcon
import com.leyu.melora.ui.common.roundedLine
import com.leyu.melora.ui.common.shape

/** 设置子页图标由调用方统一着色。 */
internal object SettingsIcons {
    private const val Disc = "M2 12a10 10 0 1 0 20 0a10 10 0 1 0-20 0Z"
    private const val Panel = "M7 3h10q5 0 5 5v8q0 5-5 5H7q-5 0-5-5V8q0-5 5-5Z"
    private const val FolderBody = "M1.7 11Q1.7 8 5 8h14q3.3 0 3.3 3v5.8q0 3.7-3.7 3.7H5.4q-3.7 0-3.7-3.7Z"
    private const val FolderTab = "M1.7 11V7Q1.7 3.5 5 3.5h3.2q1.2 0 2.3 1.2L12 6h6.4q3.9 0 3.9 4v1Q22.3 8 19 8H5q-3.3 0-3.3 3Z"

    val Image by duotoneIcon("Image") {
        shape(Panel, 0.35f)
        shape("M6 8.5a2 2 0 1 0 4 0a2 2 0 1 0-4 0Z")
        shape("M2 16.6l4.3-4q1.5-1.3 3 0l2 1.8 4.3-4.3q1.5-1.5 3 .1l3.4 3.5V16q0 5-5 5H7q-5 0-5-4.4Z")
    }
    val CheckForUpdates by lazy {
        lineIcon("CheckForUpdates", "$Disc M12 16V8M8 12l4-4 4 4", width = 2.1f)
    }
    val Update by duotoneIcon("Update") {
        shape("M1.3 12a10.7 10.7 0 1 0 21.4 0a10.7 10.7 0 1 0-21.4 0Z", 0.46f)
        roundedLine("M12 5.6v8.7M7.7 10.4l4.3 4.3 4.3-4.3M8 18.3h8", 2.35f)
    }
    val Diagnostics by duotoneIcon("Diagnostics") {
        shape("M7.4 1.5H14l7 7v9.4q0 4.6-4.6 4.6H7.4q-4.6 0-4.6-4.6V6.1q0-4.6 4.6-4.6Z", 0.46f)
        shape("M14 1.5V6q0 2.5 2.5 2.5H21Z", 0.82f)
        roundedLine("M5.8 14h2.8l2.1-4.6 2.7 8.5 2.1-4.6h2.7", 2.15f)
    }
    val Help by duotoneIcon("Help") {
        shape("M12 1.8c6.2 0 10.7 4.2 10.7 9.8S18.2 21.4 12 21.4q-2.3 0-4.3-.8L3.6 22q-1.7.5-1.2-1.3l1.1-3.6Q1.3 14.7 1.3 11.6C1.3 6 5.8 1.8 12 1.8Z", 0.46f)
        roundedLine("M8.7 8.9C9 5 15.6 5 15.4 9c-.1 2.5-3.4 2.4-3.4 4.6", 2.5f)
        roundedLine("M12 17.4h.01", 2.9f)
    }
    val Shield by duotoneIcon("Shield") {
        shape("M10.5 1.9q1.5-.6 3 0l7 3q1.3.6 1.3 2v4q0 7.3-8.7 11.3-1.1.5-2.2 0-8.7-4-8.7-11.3v-4q0-1.4 1.3-2Z", 0.48f)
        roundedLine("M7.4 11.7l3.1 3.1 6.1-6.2", 2.65f)
    }
    val Code by duotoneIcon("Code") {
        roundedLine("M14.3 4l-4.6 16", 3.1f, 0.55f)
        roundedLine("M6.5 7.4 2.1 12l4.4 4.6M17.5 7.4l4.4 4.6-4.4 4.6", 2.65f)
    }
    val License by duotoneIcon("License") {
        roundedLine("M2 13.6l3-7 3 7m8 0 3-7 3 7", 1.85f, 0.55f)
        roundedLine("M4.3 6.3h15.4M12 3v17.5M7.7 20.5h8.6", 2.4f)
        shape("M1 13.6h8a4 3.7 0 0 1-8 0ZM15 13.6h8a4 3.7 0 0 1-8 0Z")
    }

    val Folder by duotoneIcon("Folder") {
        shape(FolderTab, 0.42f)
        shape(FolderBody)
    }
    val AddFolder by duotoneIcon("AddFolder") {
        shape(FolderTab)
        shape(FolderBody, 0.42f)
        roundedLine("M12 11.3v6M9 14.3h6", 2.35f)
    }
    val Cloud by duotoneIcon("Cloud") {
        shape("M6 19a5.2 5.2 0 0 1-.7-10.35A6.7 6.7 0 0 1 18 9.4 4.8 4.8 0 1 1 18 19Z", 0.42f)
        roundedLine("M8.5 10a3.5 3.5 0 0 1 6.7-.9", 2.1f)
    }
    val Phone by duotoneIcon("Phone") {
        shape("M9 1.8h6q4.6 0 4.6 4.6v11.2q0 4.6-4.6 4.6H9q-4.6 0-4.6-4.6V6.4q0-4.6 4.6-4.6Z", 0.4f)
        roundedLine("M10 5h4M10 18.9h4", 2.1f)
    }
    val Devices by duotoneIcon("Devices") {
        shape("M4 4h11q3 0 3 3v1.3H16Q13 8.3 13 12v4.7H4q-3 0-3-3V7q0-3 3-3Z", 0.4f)
        roundedLine("M5.3 19.5h6.3M8.45 16v3.5", 2.25f)
        shape("M17 9.7h3.5q2.3 0 2.3 2.3v7q0 2.3-2.3 2.3H17q-2.3 0-2.3-2.3v-7q0-2.3 2.3-2.3Z M17.2 18h3.1v1.3h-3.1Z")
    }
    val Backup by duotoneIcon("Backup") {
        shape("M2 13q0-1.8 1.8-1.8H7v4.4h10v-4.4h3.2Q22 11.2 22 13v4q0 4-4 4H6q-4 0-4-4Z", 0.42f)
        roundedLine("M12 13V3.4M7.6 7.8 12 3.4l4.4 4.4", 3f)
    }
    val Restore by duotoneIcon("Restore") {
        shape("M3.6 8.2h16.8V17q0 4-4 4H7.6q-4 0-4-4Z", 0.38f)
        roundedLine("M4.1 5.8h15.8", 5.2f)
        roundedLine("M9.4 12.6h5.2", 2.4f)
    }
    val SourceScript by duotoneIcon("SourceScript") {
        roundedLine("M5.5 8.3 2 12l3.5 3.7M18.5 8.3 22 12l-3.5 3.7", 2.5f, 0.6f)
        shape("M12 14V6q0-1.7 1.6-2l3.4-.8v3.6l-2.2.6V17c0 4.6-7.6 5.4-7.6.8 0-2.5 2.2-4 4.8-3.8Z")
    }
    val Pulse by duotoneIcon("Pulse") {
        shape(Disc, 0.3f)
        roundedLine("M2 12h5.7l2.5-6 3.7 12 2.6-6H22", 2.45f)
    }
    val Lock by duotoneIcon("Lock") {
        roundedLine("M7.2 11V8a4.8 4.8 0 0 1 9.6 0v3", 2.6f)
        shape("M7.2 9.5h9.6q4 0 4 4v4q0 4-4 4H7.2q-4 0-4-4v-4q0-4 4-4Z", 0.45f)
        roundedLine("M12 14v3", 2.6f)
    }
    val Eye by duotoneIcon("Eye") {
        shape("M1 12Q12-3.8 23 12 12 27.8 1 12Z", 0.38f)
        shape("M8.2 12a3.8 3.8 0 1 0 7.6 0a3.8 3.8 0 1 0-7.6 0Z")
    }
    val EyeOff by duotoneIcon("EyeOff") {
        shape("M1 12Q12-3.8 23 12 12 27.8 1 12Z", 0.38f)
        roundedLine("M4 4l16 16", 2.6f)
    }

    val SystemTheme by duotoneIcon("SystemTheme") {
        shape(Disc, 0.36f)
        shape("M12 2a10 10 0 0 1 0 20Z")
    }
    val Sun by duotoneIcon("Sun") {
        roundedLine("M12 2v2M12 20v2M2 12h2M20 12h2M4.9 4.9l1.45 1.45M17.65 17.65l1.45 1.45M4.9 19.1l1.45-1.45M17.65 6.35l1.45-1.45", 2.35f, 0.7f)
        shape("M6.7 12a5.3 5.3 0 1 0 10.6 0a5.3 5.3 0 1 0-10.6 0Z")
    }
    val Moon by duotoneIcon("Moon") {
        shape("M10.65 2.2A9.9 9.9 0 1 0 21.8 13.35 8.4 8.4 0 0 1 10.65 2.2Z")
        shape("M17.65 1.9Q18.5 5.8 22 6.5q-3.5.8-4.35 4.6Q16.8 7.3 13.3 6.5q3.5-.7 4.35-4.6Z", 0.55f)
    }
    private const val CoverNote = "M11.5 12.7V8.5q0-1.3 1.3-1.6l3.1-.7q1.1-.2 1.1.9v1.2q0 .8-.9 1l-2.2.5v5.1c0 3.7-6.5 4-6.5.5 0-1.9 1.9-3.1 4.1-2.7Z"
    val SquareCover by duotoneIcon("SquareCover") {
        shape("M7 2h10q5 0 5 5v10q0 5-5 5H7q-5 0-5-5V7q0-5 5-5Z", 0.38f)
        shape(CoverNote)
    }
    val CircleCover by duotoneIcon("CircleCover") {
        shape(Disc, 0.38f)
        shape(CoverNote)
    }

    // 小尺寸操作和指示符保持轻量轮廓。
    val Expand by lazy { lineIcon("Expand", "M8 9l4-4 4 4M8 15l4 4 4-4") }
    val ExternalLink by lazy {
        lineIcon("ExternalLink", "M13 4h7v7M20 4l-9 9M19 13v4q0 3-3 3H7q-3 0-3-3V8q0-3 3-3h4", autoMirror = true)
    }
}
