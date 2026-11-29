package com.trimail.domain

import com.trimail.data.remote.Charsets2
import org.junit.Assert.assertEquals
import org.junit.Test

class CharsetsTest {
    @Test fun readsDeclaredCharset() = assertEquals("windows-1252", Charsets2.of("text/html; charset=\"windows-1252\"").name())
    @Test fun latin1() = assertEquals("£5 café", String("£5 café".toByteArray(Charsets.ISO_8859_1), Charsets2.of("text/plain; charset=ISO-8859-1")))
    @Test fun defaultsToUtf8() = assertEquals("UTF-8", Charsets2.of("text/plain").name())
    @Test fun unknownFallsBack() = assertEquals("UTF-8", Charsets2.of("text/plain; charset=x-made-up").name())
}
