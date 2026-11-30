package com.trimail.domain

import com.trimail.domain.util.CalendarInvite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarInviteTest {
    private val ics = """
        BEGIN:VCALENDAR
        METHOD:REQUEST
        BEGIN:VEVENT
        DTSTART;TZID=America/Denver:20261204T090000
        DTEND;TZID=America/Denver:20261204T100000
        UID:abc123@google.com
        SEQUENCE:0
        ORGANIZER;CN=Sam Lee:mailto:sam@example.com
        SUMMARY:Squadron brief\, room 2
        LOCATION:Bldg 340
        END:VEVENT
        END:VCALENDAR
    """.trimIndent()

    @Test fun parses() {
        val i = CalendarInvite.parse(ics)!!
        assertEquals("Squadron brief, room 2", i.summary)
        assertEquals("sam@example.com", i.organizerEmail)
        assertEquals("Sam Lee", i.organizerName)
        assertEquals("Bldg 340", i.location)
        assertTrue(i.canRsvp)
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 4, 9, 0, 0, 0, java.time.ZoneId.of("America/Denver")).toInstant().toEpochMilli(), i.start)
        assertEquals(60 * 60 * 1000L, i.end!! - i.start)
    }

    @Test fun reply() {
        val r = CalendarInvite.reply(CalendarInvite.parse(ics)!!, "me@gmail.com", "Me", CalendarInvite.Companion.Rsvp.ACCEPT)
        assertTrue(r.contains("METHOD:REPLY"))
        assertTrue(r.contains("ATTENDEE;PARTSTAT=ACCEPTED;CN=\"Me\":mailto:me@gmail.com"))
        assertTrue(r.contains("UID:abc123@google.com"))
    }

    @Test fun allDay() = assertTrue(CalendarInvite.parse("BEGIN:VEVENT\nUID:x\nDTSTART;VALUE=DATE:20261225\nSUMMARY:Holiday\nEND:VEVENT")!!.allDay)
    @Test fun utc() = assertNotNull(CalendarInvite.parse("BEGIN:VEVENT\nUID:x\nDTSTART:20261204T160000Z\nEND:VEVENT"))
}
