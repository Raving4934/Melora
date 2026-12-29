package com.leyu.melora.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import java.net.URI
import java.net.URISyntaxException

internal enum class NoteKind { Heading, Bullet, Paragraph }

internal data class ReleaseNote(val kind: NoteKind, val text: AnnotatedString)

private val groupHeading = Regex("""^【([^【】]+)】$""")
private val headingMarker = Regex("""^#{1,6}\s+""")
private val bulletMarker = Regex("""^[-*+]\s+""")
private val inlineMarkup = Regex("""(?<!\*)\*\*([^*]+)\*\*(?!\*)|(?<!!)\[([^\[\]]+)]\(([^()\s]+)\)""")

/** 发布日志只渲染常用的文本标记，HTML 和图片保留为文字。 */
internal fun parseReleaseNotes(
    source: String,
    linkColor: Color,
    openLink: (String) -> Unit,
): List<ReleaseNote> {
    val linkStyles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    return source.lineSequence().map(String::trim).filter(String::isNotEmpty).map { line ->
        val group = groupHeading.matchEntire(line)?.groupValues?.get(1)?.trim()
        val heading = headingMarker.find(line)
        val bullet = bulletMarker.find(line)
        val (kind, body) = when {
            !group.isNullOrEmpty() -> NoteKind.Heading to group
            heading != null -> NoteKind.Heading to line.substring(heading.range.last + 1).withoutClosingHashes()
            bullet != null -> NoteKind.Bullet to line.substring(bullet.range.last + 1)
            else -> NoteKind.Paragraph to line
        }
        ReleaseNote(kind, buildAnnotatedString { appendNoteText(body, linkStyles, openLink) })
    }.toList()
}

private fun String.withoutClosingHashes(): String {
    val content = trimEnd('#')
    return if (content.lastOrNull()?.isWhitespace() == true) content.trimEnd() else this
}

private fun AnnotatedString.Builder.appendNoteText(
    text: String,
    linkStyles: TextLinkStyles,
    openLink: (String) -> Unit,
) {
    var offset = 0
    for (match in inlineMarkup.findAll(text)) {
        append(text.substring(offset, match.range.first))
        val bold = match.groups[1]?.value
        val url = match.groups[3]?.value
        when {
            bold != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendNoteText(bold, linkStyles, openLink)
            }
            url != null && isWebUrl(url) -> withLink(LinkAnnotation.Url(url, linkStyles) { openLink(url) }) {
                appendNoteText(match.groupValues[2], linkStyles, openLink)
            }
            else -> append(match.value)
        }
        offset = match.range.last + 1
    }
    append(text.substring(offset))
}

private fun isWebUrl(value: String): Boolean {
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return false
    }
    return (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) &&
        !uri.host.isNullOrEmpty() && uri.userInfo == null && (uri.port == -1 || uri.port in 1..65535)
}
