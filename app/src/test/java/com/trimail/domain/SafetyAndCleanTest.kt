package com.trimail.domain

import com.trimail.domain.classify.AutoCleaner
import com.trimail.domain.classify.EmailSafety
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanupCategory
import com.trimail.domain.model.PackageStatus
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
        key = "k$ageDays$category", accountId = "a", threadKey = "t", folder = Folder.INBOX, fromName = "", fromEmail = if (category == Category.RECEIPTS || category == Category.BILLS) "orders@example.com" else "x@y.com",
        to = emptyList(), cc = emptyList(), subject = if (category == Category.NEWSLETTERS) "Big sale" else "s", snippet = "", bodyText = "", bodyHtml = null,
        dateMillis = now - ageDays * day, isRead = read, isStarred = false, isOutgoing = false, hasAttachments = false,
        category = category, needsReply = false, listUnsubscribe = null, listUnsubscribePost = null, messageIdHeader = null,
        references = null, snoozedUntil = null, pinned = pinned, muted = false, labels = emptyList(),
        tracking = if (tracking) listOf(TrackingInfo("UPS", "1Z", "u")) else emptyList(), billDueDate = null, billAmount = null,
        bulkMail = category == Category.NEWSLETTERS,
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
    @Test fun unknownDeliveryNeverCleansEvenAfterMonths() = assertFalse(AutoCleaner.shouldClean(msg(Category.RECEIPTS, 200, tracking = true), s, now))
    @Test fun cleansOldDeliveredPackages() {
        val delivered = msg(Category.RECEIPTS, 20, tracking = true).copy(subject = "Your package was delivered")
        assertTrue(AutoCleaner.shouldClean(delivered.copy(tracking = delivered.tracking.map { it.copy(status = PackageStatus.DELIVERED) }), s, now))
    }
    @Test fun newslettersHaveIndependentArchiveOnlyRetention() {
        val newsletter = msg(Category.NEWSLETTERS, 10).copy(subject = "Weekly newsletter")
        assertFalse(AutoCleaner.shouldClean(newsletter, s, now))
        val enabled = s.withDays(CleanupCategory.NEWSLETTER, 3)
        assertTrue(AutoCleaner.shouldClean(newsletter, enabled, now))
        assertEquals(CleanAction.ARCHIVE, AutoCleaner.plan(listOf(newsletter), enabled.copy(promoAction = CleanAction.TRASH), now).items.single().action)
    }
    @Test fun verificationCodesAndSocialMailCanCleanSeparateFromPromos() {
        val code = msg(Category.PRIMARY, 2).copy(fromEmail = "no-reply@example.com", subject = "Your verification code: 735821")
        val social = msg(Category.PRIMARY, 20).copy(fromEmail = "notifications@example.com", subject = "Alice liked your post")
        assertEquals(CleanupCategory.VERIFICATION, AutoCleaner.categoryFor(code))
        assertEquals(CleanupCategory.SOCIAL, AutoCleaner.categoryFor(social))
        assertTrue(AutoCleaner.shouldClean(code, s, now))
        assertTrue(AutoCleaner.shouldClean(social, s, now))
    }
    @Test fun securityAndPersonalAlwaysProtectedEvenWhenOtherEnabled() {
        val security = msg(Category.NEWSLETTERS, 100).copy(subject = "Security alert: new sign-in")
        val personal = msg(Category.PRIMARY, 100).copy(subject = "Family dinner")
        val policy = s.withDays(CleanupCategory.OTHER, 1)
        assertFalse(AutoCleaner.shouldClean(security, policy, now))
        assertFalse(AutoCleaner.shouldClean(personal, policy, now))
    }
    @Test fun otherRequiresExplicitOptInAndAccountOverrideIsIsolated() {
        val other = msg(Category.PRIMARY, 100).copy(fromEmail = "no-reply@example.com")
        assertFalse(AutoCleaner.shouldClean(other, s, now))
        val override = s.withDays(CleanupCategory.OTHER, 5, "a")
        assertTrue(AutoCleaner.shouldClean(other, override, now))
        assertFalse(AutoCleaner.shouldClean(other.copy(accountId = "b"), override, now))
        assertFalse(AutoCleaner.shouldClean(other.copy(important = true), override, now))
        assertFalse(AutoCleaner.shouldExecute(other, override.withDays(CleanupCategory.OTHER, 0, "a"), now, CleanAction.ARCHIVE, automatic = true))
    }
    @Test fun accountOverrideCanDisableAndInheritDefaultAndPreviewMatchesAction() {
        val promo = msg(Category.NEWSLETTERS, 12).copy(subject = "Big sale", fromName = "Shop")
        val policy = s.withDays(CleanupCategory.PROMOTION, 0, "a")
        assertFalse(AutoCleaner.shouldClean(promo, policy, now))
        assertTrue(AutoCleaner.shouldClean(promo.copy(accountId = "b"), policy, now))
        val inherited = policy.withDays(CleanupCategory.PROMOTION, null, "a")
        val item = AutoCleaner.plan(listOf(promo), inherited, now).items.single()
        assertEquals("Big sale", item.subject)
        assertEquals("Shop", item.sender)
        assertEquals("a", item.accountId)
        assertEquals(CleanupCategory.PROMOTION, item.category)
        assertEquals(CleanAction.ARCHIVE, item.action)
    }
    @Test fun accountRetentionCanMakeCandidateWindowShorterThanGlobalPolicy() {
        val policy = s.copy(extraDays = CleanupCategory.extraDefaults.mapValues { 0 })
            .withDays(CleanupCategory.OTHER, 2, "a")
        assertEquals(2, AutoCleaner.minDays(policy) ?: -1)
    }
    @Test fun unclassifiedPrimaryAndAmbiguousBulkDoNotInheritLegacyTrashPolicy() {
        val unknownBulk = msg(Category.NEWSLETTERS, 100).copy(subject = "Monthly update")
        val previousPrimary = msg(Category.PRIMARY, 100).copy(fromEmail = "offers@example.com", subject = "Big sale")
        val upgraded = s.copy(promoAction = CleanAction.TRASH, extraDays = CleanupCategory.extraDefaults.mapValues { 0 })
        assertFalse(AutoCleaner.shouldClean(unknownBulk, upgraded, now))
        assertFalse(AutoCleaner.shouldClean(previousPrimary, upgraded, now))
        assertEquals(CleanupCategory.NEWSLETTER, AutoCleaner.categoryFor(unknownBulk))
    }
    @Test fun misclassifiedHumanInvoiceAndSecuritySnippetAreProtected() {
        val invoice = msg(Category.RECEIPTS, 100).copy(fromEmail = "jane@example.com", subject = "Invoice")
        val security = msg(Category.PRIMARY, 100).copy(fromEmail = "notifications@example.com", subject = "Account update", snippet = "Your password was changed.")
        assertFalse(AutoCleaner.shouldClean(invoice, s, now))
        assertFalse(AutoCleaner.shouldClean(security, s, now))
        assertEquals(CleanupCategory.SECURITY, AutoCleaner.categoryFor(security))
    }
    @Test fun uncertainDeliveryIsProtectedEvenIfExtractorMisreadStatus() {
        val shipping = msg(Category.RECEIPTS, 100, tracking = true)
        val tracking = shipping.tracking.map { it.copy(status = PackageStatus.DELIVERED) }
        assertFalse(AutoCleaner.shouldClean(shipping.copy(subject = "Your package will be delivered today", tracking = tracking), s, now))
        assertFalse(AutoCleaner.shouldClean(shipping.copy(subject = "Estimated delivery", tracking = emptyList()), s, now))
        assertFalse(AutoCleaner.shouldClean(shipping.copy(subject = "Your package was delivered", tracking = tracking + tracking.single().copy(number = "2Z")), s, now))
    }
    @Test fun noTrackingShipmentNoticesStayOutOfReceiptCleanup() {
        for (subject in listOf("Expected delivery tomorrow", "Order shipped", "Your parcel is on the way", "Arriving tomorrow", "Ready to ship")) {
            val notice = msg(Category.RECEIPTS, 100).copy(subject = subject)
            assertEquals(subject, CleanupCategory.SHIPPING, AutoCleaner.categoryFor(notice))
            assertFalse(subject, AutoCleaner.shouldClean(notice, s, now))
        }
    }
    @Test fun newCategoryDefaultsOffForExistingConfiguredInstallation() {
        val old = s.copy(extraDays = CleanupCategory.extraDefaults.mapValues { 0 })
        val code = msg(Category.PRIMARY, 10).copy(fromEmail = "no-reply@example.com", subject = "Verification code: 735821")
        assertFalse(AutoCleaner.shouldClean(code, old, now))
        assertTrue(AutoCleaner.shouldClean(msg(Category.NEWSLETTERS, 10), old, now))
    }
}
