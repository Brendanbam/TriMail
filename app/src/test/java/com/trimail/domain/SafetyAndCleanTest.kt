package com.trimail.domain

import com.trimail.domain.classify.AutoCleaner
import com.trimail.domain.classify.EmailSafety
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.TrackingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailSafetyTest {
    @Test fun recognisesTrackerUrls() {
        assertTrue(EmailSafety.isTrackerUrl("https://u123.ct.sendgrid.net/wf/open?upn=abc"))
        assertTrue(EmailSafety.isTrackerUrl("https://us12.list-manage.com/track/open.php?u=1"))
        assertFalse(EmailSafety.isTrackerUrl("https://images.ctfassets.net/hero.jpg"))
        assertFalse(EmailSafety.isTrackerUrl("https://cdn.shopify.com/s/files/open-box.png"))
    }

    @Test fun stripsOnlyTinyOrTrackerImages() {
        val html = """<p>Hi</p><img src="https://x.com/logo.png" width="200"><img src="https://t.example.com/p.gif" width="1" height="1">"""
        val (out, removed) = EmailSafety.stripTrackers(html)
        assertEquals(1, removed)
        assertTrue(out.contains("logo.png"))
        assertFalse(out.contains("p.gif"))
    }

    @Test fun flagsBrandImpersonation() {
        assertNotNull(EmailSafety.suspiciousReason("PayPal Support", "security@paypa1-alerts.com", "Action needed", "", null, false))
        assertNull(EmailSafety.suspiciousReason("PayPal", "service@paypal.com", "Receipt", "Thanks", null, false))
    }

    @Test fun flagsDisguisedLinksButNotNewsletterTrackers() {
        val scam = """<a href="https://evil.example.net/login">www.chase.com</a>"""
        assertNotNull(EmailSafety.suspiciousReason("Friend", "friend@outlook.com", "hey", "", scam, false))
        val newsletter = """<a href="https://u1.ct.sendgrid.net/ls/click?x">www.shop.com</a>"""
        assertNull(EmailSafety.suspiciousReason("Shop", "news@shop.com", "Sale", "", newsletter, true))
    }

    @Test fun flagsRawIpLinks() {
        assertNotNull(EmailSafety.suspiciousReason("IT", "it@company.com", "Login", "", """<a href="http://192.168.4.20/login">Sign in</a>""", false))
    }
}

class AutoCleanerTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun msg(category: Category, ageDays: Int, read: Boolean = true, pinned: Boolean = false, tracking: Boolean = false) = EmailMessage(
        key = "k$ageDays$category", accountId = "a", threadKey = "t", folder = Folder.INBOX, fromName = "", fromEmail = "x@y.com",
        to = emptyList(), cc = emptyList(), subject = "s", snippet = "", bodyText = "", bodyHtml = null,
        dateMillis = now - ageDays * day, isRead = read, isStarred = false, isOutgoing = false, hasAttachments = false,
        category = category, needsReply = false, listUnsubscribe = null, listUnsubscribePost = null, messageIdHeader = null,
        references = null, snoozedUntil = null, pinned = pinned, muted = false, labels = emptyList(),
        tracking = if (tracking) listOf(TrackingInfo("UPS", "1Z", "u")) else emptyList(), billDueDate = null, billAmount = null,
    )

    private val s = AutoCleanSettings(enabled = true, promoDays = 7, receiptDays = 7, billDays = 0, onlyRead = true)

    @Test fun disabledAutomaticCleanupDoesNotReplayButManualCleanupWorks() {
        val candidate = msg(Category.NEWSLETTERS, 10)
        val disabled = s.copy(enabled = false)
        assertFalse(AutoCleaner.shouldExecute(candidate, disabled, now, CleanAction.ARCHIVE, automatic = true))
        assertTrue(AutoCleaner.shouldExecute(candidate, disabled, now, CleanAction.ARCHIVE, automatic = false))
    }
    @Test fun changedCleanupActionCannotSilentlyUpgradeArchiveToTrash() {
        assertFalse(AutoCleaner.shouldExecute(msg(Category.NEWSLETTERS, 10), s.copy(promoAction = CleanAction.TRASH),
            now, CleanAction.ARCHIVE, automatic = false))
    }
    @Test fun cleansOldReadPromos() = assertTrue(AutoCleaner.shouldClean(msg(Category.NEWSLETTERS, 10), s, now))
    @Test fun keepsRecentPromos() = assertFalse(AutoCleaner.shouldClean(msg(Category.NEWSLETTERS, 3), s, now))
    @Test fun neverTouchesPrimary() = assertFalse(AutoCleaner.shouldClean(msg(Category.PRIMARY, 100), s, now))
    @Test fun protectsManuallyImportantMailEvenFromPreviouslyPlannedCleaning() {
        val marked = msg(Category.NEWSLETTERS, 10).copy(important = true)
        assertFalse(AutoCleaner.shouldClean(marked, s, now))
        assertFalse(AutoCleaner.shouldExecute(marked, s, now, CleanAction.ARCHIVE, automatic = true))
        assertFalse(AutoCleaner.shouldExecute(marked, s, now, CleanAction.ARCHIVE, automatic = false))
        assertTrue(AutoCleaner.shouldClean(marked.copy(important = false), s, now))
    }
    @Test fun keepsPinned() = assertFalse(AutoCleaner.shouldClean(msg(Category.NEWSLETTERS, 10, pinned = true), s, now))
    @Test fun keepsUnreadWhenOnlyRead() = assertFalse(AutoCleaner.shouldClean(msg(Category.NEWSLETTERS, 10, read = false), s, now))
    @Test fun keepsBillsWhenNever() = assertFalse(AutoCleaner.shouldClean(msg(Category.BILLS, 400), s, now))
    @Test fun keepsInTransitPackages() = assertFalse(AutoCleaner.shouldClean(msg(Category.RECEIPTS, 10, tracking = true), s, now))
    @Test fun cleansOldDeliveredPackages() = assertTrue(AutoCleaner.shouldClean(msg(Category.RECEIPTS, 20, tracking = true), s, now))
}
