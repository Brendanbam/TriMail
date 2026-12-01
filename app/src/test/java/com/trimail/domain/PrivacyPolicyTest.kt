package com.trimail.domain

import com.trimail.domain.classify.EmailSafety
import com.trimail.domain.classify.ImagePolicy
import com.trimail.domain.classify.UnsubscribeParser
import com.trimail.domain.model.ImageMode
import org.junit.Assert.*
import org.junit.Test

class PrivacyPolicyTest {
    @Test fun suspiciousMailNeedsExplicitPermissionEvenInAlwaysShowMode() {
        ImageMode.entries.forEach { mode ->
            assertEquals(ImagePolicy.BLOCK_ALL, EmailSafety.imagePolicy(mode, suspicious = true, manuallyAllowed = false))
            assertEquals(ImagePolicy.ALLOW_ALL, EmailSafety.imagePolicy(mode, suspicious = true, manuallyAllowed = true))
        }
    }

    @Test fun normalMailRespectsImagePreferenceAndManualPermission() {
        assertEquals(ImagePolicy.BLOCK_TRACKERS, EmailSafety.imagePolicy(ImageMode.SMART, false, false))
        assertEquals(ImagePolicy.ALLOW_ALL, EmailSafety.imagePolicy(ImageMode.ALWAYS, false, false))
        assertEquals(ImagePolicy.BLOCK_ALL, EmailSafety.imagePolicy(ImageMode.BLOCK, false, false))
        assertEquals(ImagePolicy.ALLOW_ALL, EmailSafety.imagePolicy(ImageMode.BLOCK, false, true))
    }

    @Test fun onlySafeHttpsLinksAreAccepted() {
        val unsafe = listOf(
            "http://list.example.com/stop", "https:///stop", "https://evil@example.com/stop",
            "https://example.com:25/stop", "https://localhost/stop", "https://something.local/stop",
            "https://127.0.0.1/stop", "https://[::1]/stop", "https://2130706433/stop",
            "https://0177.0.0.1/stop", "https://example.com/%zz", "https://example.com/\nstop",
            "https://example.com/stop#fragment", "https://example.com\\@evil.com/stop",
        )
        unsafe.forEach { url ->
            assertFalse(url, UnsubscribeParser.isSafeHttpsUrl(url))
            assertNull(url, UnsubscribeParser.parse("<$url>", "List-Unsubscribe=One-Click"))
        }
        assertTrue(UnsubscribeParser.isSafeHttpsUrl("https://unsubscribe.example.com:443/stop?a=b%2Bc"))
    }

    @Test fun parserSkipsInsecureOrMalformedCandidates() {
        val parsed = UnsubscribeParser.parse(
            "<http://bad.example.com/stop>, <https://example.com/%zz>, <https://list.example.com/stop>",
            "List-Unsubscribe=One-Click",
        )
        assertEquals("https://list.example.com/stop", parsed?.url)
        assertTrue(parsed?.oneClick == true)
    }

    @Test fun oneClickRequiresExactPostHeader() {
        val header = "<https://list.example.com/stop>"
        listOf(null, "One-Click", "x=One-Click", "List-Unsubscribe=One-Click; Other=1", "List-Unsubscribe=Not-One-Click").forEach { post ->
            assertFalse(UnsubscribeParser.parse(header, post)!!.oneClick)
        }
        assertTrue(UnsubscribeParser.parse(header, " List-Unsubscribe=One-Click ")!!.oneClick)
    }

    @Test fun mailtoDecodesPercentEscapesWithoutLosingPlus() {
        val parsed = UnsubscribeParser.parse("<mailto:unsub+tag%2Bextra@list.com?subject=stop%20mail+now>", null)
        assertEquals("unsub+tag+extra@list.com", parsed?.mailto)
        assertEquals("stop mail+now", parsed?.mailtoSubject)
    }

    @Test fun malformedOrInjectedMailtoNeverThrowsOrBecomesARecipient() {
        val badMailto = listOf(
            "mailto:bad%zz@list.com", "mailto:bad@list.com?subject=%zz", "mailto:unsub@list.com,other@evil.com",
            "mailto:unsub%0D%0ABcc%3Aevil@list.com", "mailto:unsub@list.com?subject=stop%0D%0ABcc%3Aother%40evil.com",
            "mailto:", "mailto:not-an-email", "mailto:someone@list.com#fragment",
        )
        badMailto.forEach { uri ->
            assertNull(uri, UnsubscribeParser.parse("<$uri>", null))
            val fallback = UnsubscribeParser.parse("<$uri>, <https://list.example.com/stop>", null)
            assertNull(uri, fallback?.mailto)
            assertEquals("https://list.example.com/stop", fallback?.url)
        }
    }

    @Test fun malformedHeaderDoesNotExtractPartialUris() {
        assertNull(UnsubscribeParser.parse("<https://list.example.com/stop", null))
        assertNull(UnsubscribeParser.parse("<<https://list.example.com/stop>>", null))
    }
}
