package com.trimail.domain.classify

import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.util.OtpExtractor

/** Decides which new emails are worth interrupting you for ("Important only" notifications). */
object NotifyFilter {

    enum class Reason(val label: String) {
        CODE("Sign-in code"),
        SECURITY("Security alert"),
        PERSON("From a person"),
        PACKAGE("Package update"),
        BILL("Bill due"),
        PINNED("Pinned sender"),
    }

    private val SECURITY = Regex(
        "(?i)(security alert|security notice|new sign[- ]?in|signed in to|sign[- ]in attempt|log[- ]?in attempt|new (?:device|login)|" +
            "password (?:was |has been )?(?:changed|reset)|reset your password|unusual (?:activity|sign|login)|suspicious|" +
            "account (?:was |has been )?(?:locked|suspended|compromised|disabled)|verify (?:it'?s|it is) you|" +
            "(?:two|2)[- ]step|(?:two|2)[- ]factor|recovery (?:email|phone)|someone (?:tried|has)|access to your account)",
    )
    private val AUTOMATED_SENDER = Regex(
        "(?i)(no-?reply|do-?not-?reply|donotreply|notifications?@|notify@|alerts?@|mailer|news(?:letter)?@|info@|marketing@|" +
            "hello@|support@|team@|updates?@|bounce|automated)",
    )

    fun reason(m: EmailMessage): Reason? {
        if (m.isOutgoing || m.muted) return null
        if (OtpExtractor.find(m.subject, m.bodyText.ifBlank { m.snippet }) != null) return Reason.CODE
        if (m.category != Category.NEWSLETTERS && SECURITY.containsMatchIn(m.subject)) return Reason.SECURITY
        if (m.pinned) return Reason.PINNED
        val parcel = m.tracking.mapNotNull { it.status }
        if (parcel.any { it == PackageStatus.OUT_FOR_DELIVERY || it == PackageStatus.DELIVERED || it == PackageStatus.EXCEPTION }) return Reason.PACKAGE
        if (m.category == Category.BILLS && m.billDueDate != null) return Reason.BILL
        val person = m.listUnsubscribe == null && !AUTOMATED_SENDER.containsMatchIn(m.fromEmail)
        if (m.needsReply || (m.category == Category.PRIMARY && person)) return Reason.PERSON
        return null
    }
}
