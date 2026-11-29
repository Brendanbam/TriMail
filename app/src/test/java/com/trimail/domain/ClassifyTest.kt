package com.trimail.domain

import com.trimail.domain.classify.ActionDetector
import com.trimail.domain.classify.ClassifierInput
import com.trimail.domain.classify.PackageBillExtractor
import com.trimail.domain.classify.RulesEngine
import com.trimail.domain.classify.SmartCategorizer
import com.trimail.domain.classify.UnsubscribeParser
import com.trimail.domain.model.Category
import com.trimail.domain.model.RuleAction
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderRule
import com.trimail.domain.util.LiteMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCategorizerTest {
    private fun input(from: String, subject: String, body: String, unsub: Boolean = false, bulk: Boolean = false, tracking: Boolean = false, name: String = "") =
        ClassifierInput(from, name, subject, body, unsub, bulk, null, tracking)

    @Test fun shippingConfirmationIsReceipt() {
        val c = SmartCategorizer.classify(input(
            "auto-confirm@amazon.com", "Your Amazon.com order has shipped",
            "Your package is on the way. Tracking number 1Z999AA10123456784. Track package.", tracking = true,
        ))
        assertEquals(Category.RECEIPTS, c)
    }

    @Test fun statementIsBill() {
        val c = SmartCategorizer.classify(input(
            "billing@verizon.com", "Your bill is ready",
            "Amount due: \$85.20. Payment due date Dec 3, 2026. Autopay is scheduled.",
        ))
        assertEquals(Category.BILLS, c)
    }

    @Test fun bulkSaleIsNewsletter() {
        val c = SmartCategorizer.classify(input(
            "news@shop.com", "Black Friday: 40% off everything",
            "Shop now before it's gone. Unsubscribe | Manage preferences", unsub = true, bulk = true,
        ))
        assertEquals(Category.NEWSLETTERS, c)
    }

    @Test fun personalReplyIsPrimary() {
        val c = SmartCategorizer.classify(input(
            "mom@gmail.com", "Re: dinner sunday?", "Hey, can you bring the salad? Love, Mom", name = "Mom",
        ))
        assertEquals(Category.PRIMARY, c)
    }
}

class ActionDetectorTest {
    @Test fun directQuestionNeedsReply() {
        assertTrue(ActionDetector.needsReply("Re: dinner", "Can you bring the salad on Sunday?", "mom@gmail.com", Category.PRIMARY, false))
    }

    @Test fun questionOnlyInQuotedHistoryDoesNot() {
        val body = "Sounds good, thanks!\n\nOn Mon, Nov 24, 2026 at 5:00 PM Bob <bob@x.com> wrote:\n> Can you come?"
        assertFalse(ActionDetector.needsReply("Re: plans", body, "bob@x.com", Category.PRIMARY, false))
    }

    @Test fun automatedSendersNeverNeedReply() {
        assertFalse(ActionDetector.needsReply("Can we help?", "Can you rate us?", "no-reply@store.com", Category.PRIMARY, false))
    }
}

class ExtractorTest {
    @Test fun findsUpsTrackingWithShippingContext() {
        val t = PackageBillExtractor.tracking("Your package has shipped", "UPS tracking 1Z999AA10123456784")
        assertEquals(1, t.size)
        assertEquals("UPS", t[0].carrier)
        assertTrue(t[0].url.contains("1Z999AA10123456784"))
    }

    @Test fun ignoresNumbersWithoutShippingContext() {
        assertTrue(PackageBillExtractor.tracking("Hello", "Your code is 1Z999AA10123456784").isEmpty())
    }

    @Test fun trackingRoundTripsThroughStorage() {
        val t = PackageBillExtractor.tracking("Shipped", "Track your package: TBA123456789012")
        assertEquals(t, PackageBillExtractor.decodeTracking(PackageBillExtractor.encodeTracking(t)))
    }

    @Test fun billDueDateAndAmount() {
        assertEquals("Dec 3, 2026", PackageBillExtractor.dueDate("Your bill", "Payment due date: Dec 3, 2026"))
        assertEquals("\$85.20", PackageBillExtractor.amount("Your bill", "Amount due: \$85.20"))
    }
}

class RulesAndUnsubscribeTest {
    @Test fun domainRuleMatchesSubdomainsOnly() {
        val r = SenderRule(match = RuleMatch.DOMAIN, pattern = "amazon.com", action = RuleAction.ARCHIVE)
        assertTrue(RulesEngine.matches(r, "ship@marketplace.amazon.com"))
        assertTrue(RulesEngine.matches(r, "a@amazon.com"))
        assertFalse(RulesEngine.matches(r, "x@notamazon.com"))
        assertFalse(RulesEngine.matches(r.copy(enabled = false), "a@amazon.com"))
    }

    @Test fun senderRuleIsCaseInsensitive() {
        val r = SenderRule(match = RuleMatch.SENDER, pattern = "News@Shop.com", action = RuleAction.MUTE)
        assertTrue(RulesEngine.matches(r, "news@shop.com"))
    }

    @Test fun parsesListUnsubscribeHeaders() {
        val o = UnsubscribeParser.parse("<mailto:unsub@list.com?subject=stop>, <https://list.com/u/1>", "List-Unsubscribe=One-Click")
        assertNotNull(o)
        assertEquals("unsub@list.com", o!!.mailto)
        assertEquals("stop", o.mailtoSubject)
        assertEquals("https://list.com/u/1", o.url)
        assertTrue(o.oneClick)
        assertNull(UnsubscribeParser.parse(null, null))
    }

    @Test fun markdownToHtmlAndPlain() {
        assertTrue(LiteMarkdown.toHtml("**hi**").contains("<b>hi</b>"))
        assertEquals("hi there", LiteMarkdown.toPlain("**hi** *there*"))
    }
}
