package com.trimail.domain.util

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

object HtmlText {
    private val dropBlocks = Regex("<(style|script|head|title)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val breaks = Regex("<(br|/p|/div|/tr|/li|/h[1-6])[^>]*>", RegexOption.IGNORE_CASE)
    private val tags = Regex("<[^>]+>")
    private val entities = mapOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"",
        "&#39;" to "'", "&apos;" to "'", "&zwnj;" to "", "&#8203;" to "", "&rsquo;" to "’", "&lsquo;" to "‘",
        "&rdquo;" to "”", "&ldquo;" to "“", "&mdash;" to "—", "&ndash;" to "–", "&hellip;" to "…", "&copy;" to "©",
    )

    /** Fast, thread-safe HTML → plain text (good enough for search, snippets and classification). */
    fun toPlain(html: String): String {
        var s = dropBlocks.replace(html, " ")
        s = breaks.replace(s, "\n")
        s = tags.replace(s, " ")
        entities.forEach { (k, v) -> s = s.replace(k, v, ignoreCase = true) }
        s = Regex("&#(\\d+);").replace(s) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        return s.lines().joinToString("\n") { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun snippet(text: String, max: Int = 180): String =
        text.replace(Regex("\\s+"), " ").trim().take(max)

    fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun hasRemoteImages(html: String?): Boolean =
        html != null && Regex("<img[^>]+src\\s*=\\s*[\"']?https?://", RegexOption.IGNORE_CASE).containsMatchIn(html)
}

/** Light markdown used by the composer: **bold**, *italic*, "- " bullets, [text](url), bare links. */
object LiteMarkdown {
    fun toHtml(src: String): String {
        val out = StringBuilder()
        var inList = false
        for (raw in src.lines()) {
            val line = raw.trimEnd()
            val bullet = line.trimStart().let { it.startsWith("- ") || it.startsWith("• ") || it.startsWith("* ") }
            if (bullet) {
                if (!inList) { out.append("<ul>"); inList = true }
                out.append("<li>").append(inline(line.trimStart().substring(2))).append("</li>")
                continue
            }
            if (inList) { out.append("</ul>"); inList = false }
            out.append(inline(line)).append("<br>")
        }
        if (inList) out.append("</ul>")
        return "<div style=\"font-family:sans-serif;font-size:14px\">$out</div>"
    }

    fun toPlain(src: String): String =
        src.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
            .replace(Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])"), "$1")
            .replace(Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)"), "$1 ($2)")

    private fun inline(text: String): String {
        var s = HtmlText.escape(text)
        s = s.replace(Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)"), "<a href=\"$2\">$1</a>")
        s = s.replace(Regex("(?<![\"'>])(https?://[^\\s<]+)"), "<a href=\"$1\">$1</a>")
        s = s.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>")
        s = s.replace(Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])"), "<i>$1</i>")
        return s
    }
}

object SnoozeTimes {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private fun LocalDateTime.millis() = atZone(zone).toInstant().toEpochMilli()

    fun laterToday(now: LocalDateTime = LocalDateTime.now()): Long {
        val evening = now.toLocalDate().atTime(18, 0)
        val inThree = now.plusHours(3).withMinute(0).withSecond(0).withNano(0)
        return (if (now.hour < 15) evening else inThree).millis()
    }

    fun tomorrowMorning(now: LocalDateTime = LocalDateTime.now()): Long =
        now.toLocalDate().plusDays(1).atTime(8, 0).millis()

    fun thisWeekend(now: LocalDateTime = LocalDateTime.now()): Long {
        val today = now.toLocalDate()
        val sat = if (today.dayOfWeek == DayOfWeek.SATURDAY && now.hour < 9) today
        else today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
        return sat.atTime(9, 0).millis()
    }

    fun at(date: LocalDate, time: LocalTime): Long = date.atTime(time).millis()
}
