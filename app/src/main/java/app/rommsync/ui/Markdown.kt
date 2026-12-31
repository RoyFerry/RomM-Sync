package app.rommsync.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

private val HEADING = Regex("#{1,6} +(.*?)( +#+)?")
private val TASK = Regex("(\\s*)[-*+] \\[([ xX])] (.*)")
private val BULLET = Regex("(\\s*)[-*+] (.*)")
/** Code first, so what's in it is left alone. Underscores aren't markers: file names are full of them. */
private val INLINE = Regex("`([^`]+)`|\\*\\*(\\S(?:.*?\\S)?)\\*\\*|\\*([^*\\s](?:[^*]*[^*\\s])?)\\*")

/** RomM's notes are Markdown: the common marks (headings, lists, bold, italic, code) are shown as what they mean, the rest as typed. */
fun markdown(text: String): AnnotatedString = buildAnnotatedString {
    var code = false
    var first = true
    for (line in text.replace("\r\n", "\n").split('\n')) {
        if (line.trimStart().startsWith("```")) { code = !code; continue }
        if (!first) append('\n')
        first = false
        if (code) { withStyle(CODE) { append(line) }; continue }
        val heading = HEADING.matchEntire(line)
        val task = TASK.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        when {
            heading != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.2.em)) { inline(heading.groupValues[1]) }
            task != null -> { append(task.groupValues[1] + if (task.groupValues[2] == " ") "☐ " else "☑ "); inline(task.groupValues[3]) }
            bullet != null -> { append(bullet.groupValues[1] + "•  "); inline(bullet.groupValues[2]) }
            else -> inline(line)
        }
    }
}

private val CODE = SpanStyle(fontFamily = FontFamily.Monospace)

private fun AnnotatedString.Builder.inline(s: String) {
    var at = 0
    for (m in INLINE.findAll(s)) {
        append(s.substring(at, m.range.first))
        val (code, bold, italic) = m.destructured
        when {
            code.isNotEmpty() -> withStyle(CODE) { append(code) }
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
            else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
        }
        at = m.range.last + 1
    }
    append(s.substring(at))
}
