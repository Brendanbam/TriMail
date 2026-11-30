package com.trimail.domain.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** A meeting invite read from an email's text/calendar (iCalendar) part. */
data class CalendarInvite(
    val method: String,
    val uid: String,
    val sequence: Int,
    val summary: String,
    val location: String?,
    val description: String?,
    val organizerEmail: String?,
    val organizerName: String?,
    val start: Long,
    val end: Long?,
    val allDay: Boolean,
    /** Raw DTSTART / DTEND lines, copied verbatim into RSVP replies. */
    val dtStartLine: String,
    val dtEndLine: String?,
) {
    val isCancelled get() = method.equals("CANCEL", true)
    val canRsvp get() = method.equals("REQUEST", true) && organizerEmail != null

    companion object {
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        fun parse(ics: String?): CalendarInvite? {
            if (ics.isNullOrBlank() || !ics.contains("BEGIN:VEVENT")) return null
            // Unfold continuation lines (RFC 5545 §3.1).
            val lines = ics.replace("\r\n", "\n").replace(Regex("\n[ \t]"), "").lines()
            val method = lines.firstOrNull { it.startsWith("METHOD:", true) }?.substringAfter(':')?.trim() ?: "PUBLISH"
            val ev = lines.dropWhile { !it.startsWith("BEGIN:VEVENT") }.takeWhile { !it.startsWith("END:VEVENT") }
            fun prop(name: String) = ev.firstOrNull { it.startsWith("$name:", true) || it.startsWith("$name;", true) }
            fun value(name: String) = prop(name)?.substringAfter(':')?.let(::unescape)
            val startLine = prop("DTSTART") ?: return null
            val (start, allDay) = time(startLine) ?: return null
            val endLine = prop("DTEND")
            val end = endLine?.let { time(it)?.first }
            val org = prop("ORGANIZER")
            return CalendarInvite(
                method = method.uppercase(),
                uid = value("UID") ?: return null,
                sequence = value("SEQUENCE")?.trim()?.toIntOrNull() ?: 0,
                summary = value("SUMMARY")?.ifBlank { null } ?: "(No title)",
                location = value("LOCATION")?.ifBlank { null },
                description = value("DESCRIPTION")?.ifBlank { null },
                organizerEmail = org?.substringAfter(':')?.removePrefix("mailto:")?.removePrefix("MAILTO:")?.trim()?.ifBlank { null },
                organizerName = org?.let { Regex("CN=\"?([^\";:]+)").find(it)?.groupValues?.get(1)?.trim() },
                start = start, end = end, allDay = allDay,
                dtStartLine = startLine, dtEndLine = endLine,
            )
        }

        private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

        /** "DTSTART;TZID=America/Denver:20261204T090000", "DTSTART:20261204T160000Z", "DTSTART;VALUE=DATE:20261204". */
        private fun time(line: String): Pair<Long, Boolean>? = runCatching {
            val params = line.substringBefore(':')
            val v = line.substringAfter(':').trim()
            if (v.length == 8) {
                val d = LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE)
                return d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() to true
            }
            val local = LocalDateTime.parse(v.removeSuffix("Z"), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            val zone = when {
                v.endsWith("Z") -> ZoneOffset.UTC
                else -> Regex("TZID=\"?([^\";:]+)").find(params)?.groupValues?.get(1)
                    ?.let { runCatching { ZoneId.of(it) }.getOrNull() ?: WINDOWS_ZONES[it] } ?: ZoneId.systemDefault()
            }
            local.atZone(zone).toInstant().toEpochMilli() to false
        }.getOrNull()

        /** Outlook invites use Windows zone names. The common US ones. */
        private val WINDOWS_ZONES = mapOf(
            "Eastern Standard Time" to ZoneId.of("America/New_York"),
            "Central Standard Time" to ZoneId.of("America/Chicago"),
            "Mountain Standard Time" to ZoneId.of("America/Denver"),
            "US Mountain Standard Time" to ZoneId.of("America/Phoenix"),
            "Pacific Standard Time" to ZoneId.of("America/Los_Angeles"),
            "Alaskan Standard Time" to ZoneId.of("America/Anchorage"),
            "Hawaiian Standard Time" to ZoneId.of("Pacific/Honolulu"),
            "UTC" to ZoneOffset.UTC,
        )

        enum class Rsvp(val partstat: String, val verb: String) { ACCEPT("ACCEPTED", "Accepted"), TENTATIVE("TENTATIVE", "Tentative"), DECLINE("DECLINED", "Declined") }

        /** iMIP REPLY (RFC 6047) the organizer's calendar applies automatically. */
        fun reply(invite: CalendarInvite, me: String, myName: String, answer: Rsvp, now: Long = System.currentTimeMillis()): String = buildString {
            fun line(s: String) = append(s).append("\r\n")
            line("BEGIN:VCALENDAR")
            line("PRODID:-//TriMail//Android//EN")
            line("VERSION:2.0")
            line("METHOD:REPLY")
            line("BEGIN:VEVENT")
            line("UID:${invite.uid}")
            line("SEQUENCE:${invite.sequence}")
            line("DTSTAMP:${STAMP.format(Instant.ofEpochMilli(now))}")
            line(invite.dtStartLine)
            invite.dtEndLine?.let { line(it) }
            line("SUMMARY:${invite.summary.replace(",", "\\,").replace(";", "\\;").replace("\n", "\\n")}")
            invite.organizerEmail?.let { line("ORGANIZER:mailto:$it") }
            line("ATTENDEE;PARTSTAT=${answer.partstat};CN=\"${myName.replace("\"", "")}\":mailto:$me")
            line("END:VEVENT")
            line("END:VCALENDAR")
        }
    }
}
