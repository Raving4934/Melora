package com.leyu.melora.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private val paint = SolidColor(Color.Black)

/** 用透明度区分层次，实际色调由调用处的 Icon.tint 决定。 */
internal fun duotoneIcon(name: String, autoMirror: Boolean = false, draw: ImageVector.Builder.() -> Unit) = lazy {
    ImageVector.Builder("Duotone.$name", 24.dp, 24.dp, 24f, 24f, autoMirror = autoMirror).apply(draw).build()
}

internal fun ImageVector.Builder.shape(path: String, alpha: Float = 1f) {
    addPath(pathData = addPathNodes(path), fill = paint, fillAlpha = alpha, pathFillType = PathFillType.EvenOdd)
}

internal fun ImageVector.Builder.roundedLine(path: String, width: Float, alpha: Float = 1f) {
    addPath(
        pathData = addPathNodes(path),
        stroke = paint,
        strokeAlpha = alpha,
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    )
}

internal object DuotoneIcons {
    val Flame by duotoneIcon("Flame") {
        shape("M12 1c6 4 9 8 9 13a9 9 0 0 1-18 0c0-2.2 1-5 3-7 .4 1.8 1.4 3.2 2.4 3.5C11 8 12 5 12 1Z", 0.43f)
        shape("M13.5 10c1 3.5 4 4.8 4 7.4a5.5 5.5 0 0 1-11-.3c0-1.4.6-2.8 1.3-3.7q.6 2.2 2.3 2.4c2-1.9 2.6-3.4 3.4-5.8Z")
    }
    private const val Disc = "M1.5 12a10.5 10.5 0 1 0 21 0a10.5 10.5 0 1 0-21 0Z"

    val Search by duotoneIcon("Search") {
        shape("M1.4 10.1a8.7 8.7 0 1 0 17.4 0a8.7 8.7 0 1 0-17.4 0Z", 0.36f)
        roundedLine("M15.9 15.7l3.9 3.9", 4.1f)
        roundedLine("M5.6 10a4.6 4.6 0 0 1 4.6-4.5", 2.6f)
    }
    val Share by duotoneIcon("Share") {
        roundedLine("M18 5.2 5.8 12 18 18.8", 2.5f, 0.52f)
        val dot = "a3.3 3.3 0 1 0 6.6 0a3.3 3.3 0 1 0-6.6 0Z"
        shape("M14.7 5.2$dot M2.5 12$dot M14.7 18.8$dot")
    }
    val Chart by duotoneIcon("Chart") {
        roundedLine("M4.6 12.7v5.6M19.4 9.1v9.2", 5.4f, 0.42f)
        roundedLine("M12 4.7v13.6", 5.4f)
    }
    val Compass by duotoneIcon("Compass") {
        shape("M1.55 12a10.45 10.45 0 1 0 20.9 0a10.45 10.45 0 1 0-20.9 0Z", 0.34f)
        shape(
            "M18 5.65Q19.1 5.1 18.6 6.3L15.1 14.6q-.15.4-.6.6L6.2 18.6Q5 19 5.5 17.8L9 9.6q.2-.4.6-.6Z " +
                "M10.5 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0Z",
        )
    }
    val Playlist by duotoneIcon("Playlist", autoMirror = true) {
        roundedLine("M3.2 5.6h8.7M3.2 11.95h6.9M3.2 18.3h3.4", 3.2f, 0.42f)
        shape("M16.3 13.6V6q0-1.6 1.5-2l2.7-.7q2.3-.55 2.3 1.6v1.8q0 .8-.9 1l-2.5.7v8.4c0 5.1-8.7 6.2-9.2 1.6-.35-3.4 3-5.2 6.1-4.8Z")
    }
    val Headphones by duotoneIcon("Headphones") {
        shape("M1.4 14.9v-2.5a10.6 10.6 0 0 1 21.2 0v2.5H20v-2.5a8 8 0 0 0-16 0v2.5Z", 0.42f)
        val ear = "h.6a3.5 3.5 0 0 1 3.5 3.5v3.8a3.5 3.5 0 0 1-3.5 3.5h-.6a3.5 3.5 0 0 1-3.5-3.5v-3.8a3.5 3.5 0 0 1 3.5-3.5Z"
        shape("M4.9 11$ear M18.5 11$ear")
    }
    val Local by duotoneIcon("Local") {
        shape("M2.1 10.7l2.6-5.3q.95-1.95 3.1-1.95h8.4q2.15 0 3.1 1.95l2.6 5.3q-1.4-.8-3.6-.8H5.7q-2.2 0-3.6.8Z", 0.42f)
        shape(
            "M5.4 11.45h13.2a4.4 4.4 0 0 1 4.4 4.4v.5a4.4 4.4 0 0 1-4.4 4.4H5.4A4.4 4.4 0 0 1 1 16.35v-.5a4.4 4.4 0 0 1 4.4-4.4Z " +
                "M4.75 16.1a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0-2.5 0Z M9.15 16.1a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0-2.5 0Z",
        )
    }
    val Heart by duotoneIcon("Heart") {
        shape("M12 6.45C8.6 2.2 2.45 4.1 2.45 9.15c0 4.34 4.88 8.32 8.38 10.64a2.1 2.1 0 0 0 2.34 0c3.5-2.32 8.38-6.3 8.38-10.64C21.55 4.1 15.4 2.2 12 6.45Z", 0.46f)
        shape("M6.2 16.3C9.2 13.8 9.8 9.3 12 6.45C15.4 2.2 21.55 4.1 21.55 9.15c0 4.34-4.88 8.32-8.38 10.64a2.1 2.1 0 0 1-2.34 0Q8.05 18.05 6.2 16.3Z")
    }
    val Settings by duotoneIcon("Settings") {
        shape(
            "M12 2C14.27 2.16 14.1 4.18 16.05 4.99S19.39 5.11 20.66 7C21.66 9.05 19.82 9.9 20.1 12S21.66 14.95 20.66 17" +
                "C19.39 18.89 17.73 17.73 16.05 19.01S14.27 21.84 12 22C9.73 21.84 9.9 19.82 7.95 19.01S4.61 18.89 3.34 17" +
                "C2.34 14.95 4.18 14.1 3.9 12S2.34 9.05 3.34 7C4.61 5.11 6.27 6.27 7.95 4.99S9.73 2.16 12 2Z",
            0.38f,
        )
        shape("M7.7 12a4.3 4.3 0 1 0 8.6 0a4.3 4.3 0 1 0-8.6 0Z")
    }

    val Exit by duotoneIcon("Exit") {
        roundedLine("M6.3 5.9a8.7 8.7 0 1 0 11.4 0", 3.25f, 0.68f)
        roundedLine("M12 3v8.4", 3.6f)
    }

    val Tune by duotoneIcon("Tune") {
        roundedLine("M3.35 5h17.3M3.35 12h17.3M3.35 19h17.3", 2.7f, 0.42f)
        val knob = "a3.15 3.15 0 1 0 6.3 0a3.15 3.15 0 1 0-6.3 0Z"
        shape("M4.85 5$knob M12.85 12$knob M4.85 19$knob")
    }
    val AudioSource by duotoneIcon("AudioSource") {
        val layer = "l7.6 3.5q1.7.8 3.4 0l7.6-3.5q2.4 1.35.2 2.6l-7.8 3.8q-1.7.8-3.4 0l-7.8-3.8q-2.2-1.25.2-2.6Z"
        shape("M2.7 15.2$layer", 0.42f)
        shape("M2.7 10.6$layer", 0.68f)
        shape("M2.15 6.2L10.3 2.3q1.7-.8 3.4 0l8.15 3.9q2.1 1.1 0 2.2l-8.15 3.9q-1.7.8-3.4 0L2.15 8.4q-2.1-1.1 0-2.2Z")
    }
    val Playback by duotoneIcon("Playback") {
        shape(Disc, 0.34f)
        shape("M10 7.6Q9 7 9 8.4v7.2q0 1.4 1.1.8l6.4-3.5q1.5-.9 0-1.8Z")
    }
    val Pause by duotoneIcon("Pause") {
        shape(Disc, 0.34f)
        roundedLine("M9.6 8.6v6.8M14.4 8.6v6.8", 2.8f)
    }
    val Replay by duotoneIcon("Replay") {
        roundedLine("M10 3.7a9 9 0 1 1-6.9 8.7", 2.8f, 0.52f)
        roundedLine("M12.2 1.9 8.6 4.2l3 3.1", 2.45f)
        shape("M11 9.3q-1.2-.7-1.2.7v5.7q0 1.4 1.2.7l4.8-2.8q1.2-.75 0-1.5Z")
    }
    val Remove by duotoneIcon("Remove") {
        shape(Disc, 0.35f)
        roundedLine("M7.4 12h9.2", 2.8f)
    }
    val Undo by duotoneIcon("Undo", autoMirror = true) {
        roundedLine("M5 8h9a6 6 0 0 1 0 12H9", 3.2f, 0.48f)
        roundedLine("M9 3 3.8 8 9 13", 3.2f)
    }
    val MetadataFill by duotoneIcon("MetadataFill") {
        shape("M8.7 4.6q.8-2.5 1.6 0c1.2 4.4 2.6 6 6.9 7.2q2.6.8 0 1.6c-4.3 1.2-5.7 2.8-6.9 7.2q-.8 2.5-1.6 0C7.5 16.2 6.1 14.6 2 13.4q-2.6-.8 0-1.6C6.1 10.6 7.5 9 8.7 4.6Z")
        roundedLine("M18.7 2.8v5.5M16 5.55h5.4", 2.4f, 0.58f)
    }
    val Picture by duotoneIcon("Picture") {
        shape("M6 2.5h12a4 4 0 0 1 4 4v11a4 4 0 0 1-4 4H6a4 4 0 0 1-4-4v-11a4 4 0 0 1 4-4Z", 0.36f)
        shape("M6.15 8.35a1.85 1.85 0 1 0 3.7 0a1.85 1.85 0 1 0-3.7 0Z")
        shape("M5.35 16.85l3.5-3.9q.95-1.05 1.9 0l1.25 1.4 2.75-3.3q.95-1.15 1.9 0l3.15 4q1 1.25-.15 2.4-.65.65-1.65.65H6.1q-1.85 0-.75-1.25Z")
    }
    val Download by duotoneIcon("Download") {
        shape("M1.5 15.7q0-1.6 1.6-1.6t1.6 1.6v1.1q0 2.1 2.1 2.1h10.4q2.1 0 2.1-2.1v-1.1q0-1.6 1.6-1.6t1.6 1.6v1.1q0 5.3-5.3 5.3H6.8q-5.3 0-5.3-5.3Z", 0.42f)
        shape("M9.7 4q0-2.3 2.3-2.3T14.3 4v6h2.6q2.2 0 .8 1.7l-4.5 4.6q-1.2 1.2-2.4 0l-4.5-4.6Q4.9 10 7.1 10h2.6Z")
    }
    val Lyrics by duotoneIcon("Lyrics") {
        shape("M6.55 3.35h10.9a5.3 5.3 0 0 1 5.3 5.3v6.7a5.3 5.3 0 0 1-5.3 5.3H6.55a5.3 5.3 0 0 1-5.3-5.3v-6.7a5.3 5.3 0 0 1 5.3-5.3Z", 0.34f)
        roundedLine("M6.15 10.15h5.7M16.15 10.15h1.7M6.15 14.95h11.7", 2.3f)
    }
    val LyricsBlur by duotoneIcon("LyricsBlur") {
        roundedLine("M12 12h.01", 4.36f)
        roundedLine("M12 7.5h.01M7.5 12h.01M16.5 12h.01M12 16.5h.01", 3.48f, 0.8f)
        roundedLine(
            "M12 3h.01M7.5 7.5h.01M16.5 7.5h.01M3 12h.01M21 12h.01M7.5 16.5h.01M16.5 16.5h.01M12 21h.01",
            2.58f, 0.47f,
        )
    }
    val WordLift by duotoneIcon("WordLift") {
        roundedLine("M3.9 13.2v5.6M20.1 13.2v5.6", 4.55f, 0.47f)
        roundedLine("M12 10.5v5.6", 4.8f)
        roundedLine("M8.3 5.8L12 2.6l3.7 3.2", 2.35f)
    }
    val Sync by duotoneIcon("Sync") {
        shape("M2.3 4.8q0-2.2 1.6-.6L5 5.3A10.1 10.1 0 0 1 21.8 9q.6 2-1.3 2.3-1.4.2-2-1.4A6.7 6.7 0 0 0 7.45 7.7L9 9.2Q10.6 11 8.4 11H4.3Q2.3 11 2.3 9Z")
        shape("M21.7 19.2q0 2.2-1.6.6L19 18.7A10.1 10.1 0 0 1 2.2 15q-.6-2 1.3-2.3 1.4-.2 2 1.4A6.7 6.7 0 0 0 16.55 16.3L15 14.8Q13.4 13 15.6 13h4.1q2 0 2 2Z", 0.42f)
    }
    val MoreSettings by duotoneIcon("MoreSettings") {
        shape("M8.4 1.8h7.2a6.6 6.6 0 0 1 6.6 6.6v7.2a6.6 6.6 0 0 1-6.6 6.6H8.4a6.6 6.6 0 0 1-6.6-6.6V8.4a6.6 6.6 0 0 1 6.6-6.6Z", 0.34f)
        val dot = "a1.48 1.48 0 1 0 2.96 0a1.48 1.48 0 1 0-2.96 0Z"
        shape("M5.22 12$dot M10.52 12$dot M15.82 12$dot")
    }
    val Info by duotoneIcon("Info") {
        shape("M1.6 12a10.4 10.4 0 1 0 20.8 0a10.4 10.4 0 1 0-20.8 0Z", 0.34f)
        shape("M10.35 7.45a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0-3.3 0Z")
        roundedLine("M12 12.1v4.8", 2.8f)
    }
    val Success by duotoneIcon("Success") {
        shape(Disc, 0.34f)
        roundedLine("M6.9 12.3l3.4 3.4 6.9-7.1", 2.8f)
    }
    val Error by duotoneIcon("Error") {
        shape(Disc, 0.34f)
        roundedLine("M8.35 8.35l7.3 7.3M15.65 8.35l-7.3 7.3", 2.8f)
    }
    val Warning by duotoneIcon("Warning") {
        shape("M9.5 3.8q2.5-4.2 5 0l7.8 13.5q2.1 3.9-2.5 3.9H4.2q-4.6 0-2.5-3.9Z", 0.38f)
        roundedLine("M12 8.7v4.1M12 16.95h.01", 2.75f)
    }
    val History by duotoneIcon("History") {
        shape("M3.1 12a8.9 8.9 0 1 0 17.8 0a8.9 8.9 0 1 0-17.8 0Z", 0.32f)
        roundedLine("M3.5 8.6A9.1 9.1 0 1 1 4.3 17M3 4.5v4.6h4.6", 2.3f)
        roundedLine("M12 7.7v4.8l3.15 1.95", 2.4f)
    }
    val Vinyl by duotoneIcon("Vinyl") {
        shape("M2 12a10 10 0 1 0 20 0a10 10 0 1 0-20 0Z", 0.38f)
        shape("M7.2 12a4.8 4.8 0 1 0 9.6 0a4.8 4.8 0 1 0-9.6 0ZM10.45 12a1.55 1.55 0 1 0 3.1 0a1.55 1.55 0 1 0-3.1 0Z")
        roundedLine("M5 10a7 7 0 0 1 5-5M19 14a7 7 0 0 1-5 5", 1.65f)
    }

    val Song by duotoneIcon("Song") {
        shape("M6 7q0-2 2-2.4l11-2.2q2.5-.5 2.5 1.9v3L6 10.4Z", 0.48f)
        roundedLine("M7.25 8.3V18M20.25 5.7v9.7", 2.5f)
        shape("M1 18.7a3.75 3.1 0 1 0 7.5 0a3.75 3.1 0 1 0-7.5 0ZM14 16.1a3.75 3.1 0 1 0 7.5 0a3.75 3.1 0 1 0-7.5 0Z")
    }
    val Book by duotoneIcon("Book") {
        shape("M2 6Q2 4 4 4q4.2-.3 7 1.7v14q-3-1.7-7-1.5-2 .1-2-2ZM22 6q0-2-2-2-4.2-.3-7 1.7v14q3-1.7 7-1.5 2 .1 2-2Z", 0.42f)
        roundedLine("M5.4 8.6l2.45.35M5.4 12.5l2.45.35M16.15 8.95l2.45-.35M16.15 12.85l2.45-.35", 2f)
    }
    val Vocal by duotoneIcon("Vocal") {
        shape("M8 6a4 4 0 1 1 8 0v5a4 4 0 1 1-8 0Z")
        roundedLine("M4.5 10.5v.5a7.5 7.5 0 1 0 15 0v-.5", 2.6f, 0.54f)
        roundedLine("M12 19.2v2.1M9 21.5h6", 2.5f)
    }
    val Rock by duotoneIcon("Rock") {
        roundedLine("M2.6 10v4M21.4 9v6", 3.1f, 0.48f)
        roundedLine("M7.3 6v12M16.7 7.5v9", 3.2f, 0.75f)
        roundedLine("M12 3v18", 3.2f)
    }
    val Concert by duotoneIcon("Concert") {
        roundedLine("M3.5 5.8q-4.2 6.2 0 12.4M20.5 5.8q4.2 6.2 0 12.4", 2.55f, 0.45f)
        roundedLine("M7.4 8q-2.75 4 0 8M16.6 8q2.75 4 0 8", 2.55f)
        shape("M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0Z")
    }
    val Bass by duotoneIcon("Bass") {
        shape("M7.5 1.7h9q4 0 4 4v12.6q0 4-4 4h-9q-4 0-4-4V5.7q0-4 4-4Z", 0.4f)
        shape("M10.5 6.3a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0ZM6.8 14.6a5.2 5.2 0 1 0 10.4 0a5.2 5.2 0 1 0-10.4 0ZM9.9 14.6a2.1 2.1 0 1 0 4.2 0a2.1 2.1 0 1 0-4.2 0Z")
    }
    val Trash by duotoneIcon("Trash") {
        shape("M4.1 8.7h15.8l-.9 10q-.3 3.3-3.7 3.3H8.7Q5.3 22 5 18.7Z", 0.4f)
        roundedLine("M3.4 6.3h17.2M8.5 6.3V5q0-2 2-2h3q2 0 2 2v1.3", 2.5f)
        roundedLine("M9.4 12.2l.3 5.6M14.6 12.2l-.3 5.6", 2.1f)
    }
    private const val ListBars = "M3.25 5.5H16M3.25 11.6H11M3.25 17.6H8"
    val NextInQueue by duotoneIcon("NextInQueue", autoMirror = true) {
        roundedLine(ListBars, 2.95f, 0.54f)
        shape("M14 11.8q0-1.9 1.7-.98l6 4.05q1.55 1.07 0 2.1l-6 4.05q-1.7 1-1.7-.98Z")
    }
    val PlaylistAdd by duotoneIcon("PlaylistAdd", autoMirror = true) {
        roundedLine(ListBars, 2.95f, 0.54f)
        roundedLine("M17.2 11.9v8.4M13 16.1h8.4", 2.9f)
    }
    val Rename by duotoneIcon("Rename") {
        shape("M3 20l.9-5.2L14 4.7l5.2 5.2L9.1 20l-5 1Q2.8 21.3 3 20Z", 0.46f)
        shape("M15.1 3.6l.9-.9q1.9-1.9 3.6-.2l1.7 1.7q1.8 1.8-.1 3.7l-.9.9Z")
        roundedLine("M13.8 20.1h7", 2.35f)
    }
    val FileName by duotoneIcon("FileName") {
        shape("M7 2h7l6.5 6.5V18q0 4-4 4H7q-3.5 0-3.5-3.5v-13Q3.5 2 7 2Z", 0.4f)
        shape("M14 2v4q0 2.5 2.5 2.5h4Z")
        roundedLine("M8 12.8h8M8 16.8h5", 2.25f)
    }
    val Calendar by duotoneIcon("Calendar") {
        shape("M2 9h20v8q0 4-4 4H6q-4 0-4-4Z", 0.39f)
        shape("M2 8.6Q2 4 6 4h12q4 0 4 4.6Z")
        roundedLine("M7 2.7v3M17 2.7v3M7 13h.2M12 13h.2M17 13h.2M7 17h.2M12 17h.2", 2.4f)
    }
    val Timer by duotoneIcon("Timer") {
        shape("M2.85 13.45a9.15 9.15 0 1 0 18.3 0a9.15 9.15 0 1 0-18.3 0Z", 0.38f)
        roundedLine("M9.85 2.05h4.3M18.75 6.5l1.25-1.3M12 13.45l3.4-3.7", 2.65f)
        shape("M10.2 13.45a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0Z")
    }
    val Clock by duotoneIcon("Clock") {
        shape("M2 12a10 10 0 1 0 20 0a10 10 0 1 0-20 0Z", 0.38f)
        roundedLine("M12 6.4V12l3.9 2.4", 2.5f)
    }
    val Link by duotoneIcon("Link") {
        roundedLine("M9.3 7.7l2.8-2.8a4.95 4.95 0 1 1 7 7l-2.8 2.8", 3.5f, 0.47f)
        roundedLine("M14.7 16.3l-2.8 2.8a4.95 4.95 0 1 1-7-7l2.8-2.8", 3.5f)
        roundedLine("M9.5 14.5l5-5", 2.5f)
    }
    val Account by duotoneIcon("Account") {
        shape("M7.3 7.2a4.7 4.7 0 1 0 9.4 0a4.7 4.7 0 1 0-9.4 0Z")
        shape("M3.5 19.4c0-3.7 3.9-6 8.5-6s8.5 2.3 8.5 6c0 1.6-1.1 2.1-3 2.1h-11c-1.9 0-3-.5-3-2.1Z", 0.48f)
    }
    val Reload by duotoneIcon("Reload") {
        roundedLine("M3.5 12a8.5 8.5 0 0 0 16.65 2.4", 3.4f, 0.42f)
        roundedLine("M3.5 12a8.5 8.5 0 0 1 15-5.5", 3.4f)
        shape("M21.6 3.6v5q0 1.8-1.8 1.8h-5q-2 0-.6-1.6L20 3q1.6-1.6 1.6.6Z")
    }
    val Hourglass by duotoneIcon("Hourglass") {
        shape("M5.3 4h13.4c0 4.6-2 5.8-4.7 8 2.7 2.2 4.7 3.4 4.7 8H5.3c0-4.6 2-5.8 4.7-8C7.3 9.8 5.3 8.6 5.3 4Z", 0.44f)
        roundedLine("M5 3.5h14M5 20.5h14", 2.7f)
    }
    val Copy by duotoneIcon("Copy") {
        shape("M6 2h7q4 0 4 4v7q0 4-4 4H6q-4 0-4-4V6q0-4 4-4Z", 0.39f)
        shape("M11 7h7q4 0 4 4v7q0 4-4 4h-7q-4 0-4-4v-7q0-4 4-4Z")
    }
}
