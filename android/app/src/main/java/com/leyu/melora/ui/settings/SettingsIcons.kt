package com.leyu.melora.ui.settings

import com.leyu.melora.ui.common.lineIcon

/** 设置入口和操作图标沿用侧栏的圆头描边。 */
internal object SettingsIcons {
    val Tune by lazy {
        lineIcon("Tune", "M4 6h4m4 0h8M4 12h10m4 0h2M4 18h2m4 0h10M12 6a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm6 6a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm-8 6a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z")
    }
    val Code by lazy {
        lineIcon("Code", "m8 7-5 5 5 5m8-10 5 5-5 5M14 5l-4 14")
    }
    val Playback by lazy {
        lineIcon("Playback", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM10 8.5l5.5 3.5-5.5 3.5Z")
    }
    val Lyrics by lazy {
        lineIcon("Lyrics", "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2ZM7 11h5m3 0h2M7 15h10")
    }
    val Sync by lazy {
        lineIcon("Sync", "M20 9a8 8 0 0 0-13.7-3.3L4 8m0-4v4h4m-4 7a8 8 0 0 0 13.7 3.3L20 16m0 4v-4h-4")
    }
    val MoreSettings by lazy {
        lineIcon("MoreSettings", "M7 4h10a3 3 0 0 1 3 3v10a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3Zm1 8h.02M12 12h.02m3.98 0h.02")
    }
    val Info by lazy {
        lineIcon("Info", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM12 11v5m0-8h.02")
    }
    val Image by lazy {
        lineIcon("Image", "M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Zm-2 13 5-5 3 3 3-2.5 5 4.5m-3-8a1 1 0 1 1-2 0 1 1 0 0 1 2 0Z")
    }
    val Update by lazy {
        lineIcon("Update", "M8 4h8a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Zm4 4v7m-2.5-2.5L12 15l2.5-2.5")
    }
    val Diagnostics by lazy {
        lineIcon("Diagnostics", "M8 4h6l4 4v10a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Zm6 0v4h4M8 14h2l1.5-2.5 1.5 5 1.5-2.5H16")
    }
    val Help by lazy {
        lineIcon("Help", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM9.5 9.3a2.5 2.5 0 0 1 5 .2c0 1.9-2.5 2-2.5 3.5m0 3.4h.02")
    }
    val Shield by lazy {
        lineIcon("Shield", "M12 3.5 19.5 7v5.2c0 4.3-3 6.8-7.5 8.3-4.5-1.5-7.5-4-7.5-8.3V7L12 3.5Zm-3 8.5 2 2 4-4")
    }
    val License by lazy {
        lineIcon("License", "M5 20h14m-7 0V5m-8 2h16M6.5 7 3.5 14h6L6.5 7Zm11 0-3 7h6l-3-7Z")
    }
    val Folder by lazy {
        lineIcon("Folder", "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z")
    }
    val AddFolder by lazy {
        lineIcon("AddFolder", "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Zm9 3v6m-3-3h6")
    }
    val Cloud by lazy {
        lineIcon("Cloud", "M6.5 18a3.5 3.5 0 0 1-.2-7 5 5 0 0 1 9.6-1.3A4.2 4.2 0 1 1 18 18Z")
    }
    val Phone by lazy {
        lineIcon("Phone", "M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm3 14.5h2")
    }
    val Devices by lazy {
        lineIcon("Devices", "M3.5 6.5h11v9h-11Zm3.5 13h4m-2-4v4M17 10h4v9.5h-4Z")
    }
    val Backup by lazy {
        lineIcon("Backup", "M12 3V15 M7 8L12 3L17 8 M3.5 15.5V18Q3.5 20.5 6 20.5H18Q20.5 20.5 20.5 18V15.5")
    }
    val Restore by lazy {
        lineIcon("Restore", "M3 4.5H21V9H3Z M5 9V18Q5 20 7 20H17Q19 20 19 18V9 M10 13H14")
    }
    val AudioSource by lazy {
        lineIcon(
            "AudioSource",
            "M3 7.5L12 3l9 4.5-9 4.5Z M3 12l9 4.5 9-4.5 M3 16.5l9 4.5 9-4.5",
        )
    }
    val SourceScript by lazy {
        lineIcon(
            "SourceScript",
            "M5.25 8.5L2 12l3.25 3.5 M18.75 8.5L22 12l-3.25 3.5 " +
                "M13.5 16.5V6L16.5 5 M13.5 16.5a2.5 2.25 0 1 1-5 0 2.5 2.25 0 1 1 5 0Z",
        )
    }
    val Pulse by lazy {
        lineIcon("Pulse", "M2.5 12H7L10 4L14 20L17 12H21.5")
    }
    val Lock by lazy {
        lineIcon("Lock", "M9 11V8a3 3 0 0 1 6 0v3M8 11h8a2 2 0 0 1 2 2v5H6v-5a2 2 0 0 1 2-2Zm4 3.5v1")
    }
    val Eye by lazy {
        lineIcon("Eye", "M3 12s3.4-5.5 9-5.5 9 5.5 9 5.5-3.4 5.5-9 5.5S3 12 3 12Zm11.5 0a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0Z")
    }
    val EyeOff by lazy {
        lineIcon("EyeOff", "m4 4 16 16M6.8 7.7C4.4 9.3 3 12 3 12s3.4 5.5 9 5.5c1.3 0 2.6-.3 3.8-.9M10 6.7c.6-.1 1.3-.2 2-.2 5.6 0 9 5.5 9 5.5s-.9 1.4-2.4 2.7")
    }
    val SystemTheme by lazy {
        // 内侧半圆反向绕行，让未填充的一半透出卡片底色。
        lineIcon("SystemTheme", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3Z M12 3A9 9 0 0 0 12 21Z", filled = true)
    }
    val Sun by lazy {
        lineIcon(
            "Sun",
            "M16.3 12A4.3 4.3 0 1 1 7.7 12A4.3 4.3 0 1 1 16.3 12Z " +
                "M12 2V4.5 M12 19.5V22 M2 12H4.5 M19.5 12H22 " +
                "M4.93 4.93L6.7 6.7 M17.3 17.3L19.07 19.07 M4.93 19.07L6.7 17.3 M17.3 6.7L19.07 4.93",
        )
    }
    val Moon by lazy {
        lineIcon(
            "Moon",
            "M20.8 13.85A9 9 0 1 1 10.15 3.2A7.65 7.65 0 0 0 20.8 13.85Z " +
                "M17 3.5Q17.2 6.8 20.5 7Q17.2 7.2 17 10.5Q16.8 7.2 13.5 7Q16.8 6.8 17 3.5Z",
        )
    }
    val Vinyl by lazy {
        lineIcon("Vinyl", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-7 0a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm-8.2-1.5a6.5 6.5 0 0 1 4.7-4.7m7.7 7.7a6.5 6.5 0 0 1-4.7 4.7")
    }
    val Success by lazy { lineIcon("Success", "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z M8 12l2.7 2.8L16 9") }
    val Error by lazy { lineIcon("Error", "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z M12 7.5v5.4 M12 16.5h.01") }
    val Hourglass by lazy {
        lineIcon("Hourglass", "M5 3h14M5 21h14 M6.5 3v2c0 4 3 4.5 5.5 7 2.5-2.5 5.5-3 5.5-7V3 M6.5 21v-2c0-4 3-4.5 5.5-7 2.5 2.5 5.5 3 5.5 7v2")
    }
    val Close by lazy { lineIcon("Close", "m6 6 12 12M18 6 6 18") }
    val Expand by lazy { lineIcon("Expand", "m8 9 4-4 4 4m-8 6 4 4 4-4") }
    val More by lazy {
        val dot = "a.5 .5 0 1 1 1 0a.5 .5 0 1 1-1 0Z"
        lineIcon("More", "M11.5 5.5$dot M11.5 12$dot M11.5 18.5$dot")
    }
    val Copy by lazy {
        lineIcon("Copy", "M5 15H4V4h11v1m-6 3h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1Z")
    }
    val ExternalLink by lazy {
        lineIcon("ExternalLink", "M13 4h7v7m0-7-9 9m8 0v6a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h6", autoMirror = true)
    }
}
