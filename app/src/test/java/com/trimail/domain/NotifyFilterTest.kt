package com.trimail.domain

import com.trimail.domain.classify.NotifyFilter
import com.trimail.domain.classify.NotifyFilter.Reason
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.model.TrackingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotifyFilterTest {
    private fun m(
        subject: String, body: String = "", category: Category = Category.PRIMARY, from: String = "friend@gmail.com",
        unsub: String? = null, status: PackageStatus? = null, due: String? = null, needsReply: Boolean = false,
    ) = EmailMessage(
        key = "k", accountId = "a", threadKey = "t", folder = Folder.INBOX, fromName = "", fromEmail = from,
        to = emptyList(), cc = emptyList(), subject = subject, snippet = body.take(180), bodyText = body, bodyHtml = null,
        dateMillis = 0, isRead = false, isStarred = false, isOutgoing = false, hasAttachments = false,
        category = category, needsReply = needsReply, listUnsubscribe = unsub, listUnsubscribePost = null, messageIdHeader = null,
        references = null, snoozedUntil = null, pinned = false, muted = false, labels = emptyList(),
        tracking = status?.let { listOf(TrackingInfo("USPS", "9400", "u", it)) }.orEmpty(), billDueDate = due, billAmount = null,
    )

    @Test fun code() = assertEquals(Reason.CODE, NotifyFilter.reason(m("Your verification code", "Your code is 482913", from = "no-reply@x.com")))
    @Test fun security() = assertEquals(Reason.SECURITY, NotifyFilter.reason(m("Security alert: new sign-in on Windows", from = "no-reply@accounts.google.com", category = Category.RECEIPTS)))
    @Test fun person() = assertEquals(Reason.PERSON, NotifyFilter.reason(m("Dinner Saturday?", "Are you free?")))
    @Test fun delivered() = assertEquals(Reason.PACKAGE, NotifyFilter.reason(m("Delivered", category = Category.RECEIPTS, from = "auto@usps.com", status = PackageStatus.DELIVERED)))
    @Test fun billDue() = assertEquals(Reason.BILL, NotifyFilter.reason(m("Your statement is ready", category = Category.BILLS, from = "alerts@bank.com", due = "Dec 5")))
    @Test fun promoSilent() = assertNull(NotifyFilter.reason(m("50% off everything", category = Category.NEWSLETTERS, from = "deals@shop.com", unsub = "<mailto:u@x>")))
    @Test fun shippedSilent() = assertNull(NotifyFilter.reason(m("Your order shipped", category = Category.RECEIPTS, from = "orders@shop.com", status = PackageStatus.IN_TRANSIT)))
    @Test fun automatedPrimarySilent() = assertNull(NotifyFilter.reason(m("Your weekly summary", from = "no-reply@service.com")))
}
