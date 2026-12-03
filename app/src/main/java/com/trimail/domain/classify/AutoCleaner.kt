package com.trimail.domain.classify

import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.CleanupCategory
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanItem
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.util.OtpExtractor

/** Cleanup classification uses cached metadata only, identically at preview and execution. */
object AutoCleaner {
    private const val DAY = 24L * 60 * 60 * 1000
    private val security = Regex("(?i)security (alert|notice|warning)|new (sign[- ]?in|login|device)|sign[- ]?in attempt|login attempt|unusual activity|suspicious|password (?:was |has been )?(reset|changed|change)|reset your password|account (?:was |has been )?(locked|suspended|compromised|disabled)|recovery (email|phone)|unauthorized|fraud|verify (it.?s|it is) you|access to your account|security breach|signed in to|two[- ]factor|two[- ]step")
    private val code = Regex("(?i)verification code|one[- ]time (code|password|passcode)|sign[- ]?in code|login code|security code|authentication code|passcode|\\botp\\b")
    private val social = Regex("(?i)(liked|commented on|reacted to|shared) your|new follower|followed you|mentioned you|tagged you|friend request|connection request")
    private val newsletter = Regex("(?i)\\bnewsletter\\b|\\bdigest\\b|weekly roundup|daily briefing|weekly update")
    private val promotion = Regex("(?i)\\b(sale|coupon|discount|promo|promotion|offer|deals?)\\b|% off|shop now|save up to|black friday")
    private val account = Regex("(?i)account (update|notification|confirmation|created)|profile (updated|changed)|welcome to|settings (updated|changed)|notification preferences|service update|terms of service|privacy policy")
    private val shipping = Regex("(?i)shipping confirmation|(?:has|have) shipped|out for delivery|your package|tracking number|shipment|delivery (update|confirmation|attempt)|estimated delivery|expected delivery|on (?:its|the) way|in transit|\\bshipped\\b|\\bparcel\\b|\\barriv(?:ing|es)\\b|ready to ship|shipping label|available for pickup|ready for pickup|was delivered|has been delivered|delivery exception|will be delivered")
    private val delivered = Regex("(?i)(was|has been|successfully) delivered|delivered to (your|the)|package delivered|delivery completed")
    private val uncertainDelivery = Regex("(?i)not (?:yet )?delivered|will be delivered|expected (to be )?delivered|estimated delivery|out for delivery|in transit|delivery (attempt|exception|failed)|could not (be )?deliver|unable to deliver|pending delivery|partially delivered")
    // Shared help/support/info/team addresses are often genuine people, not safe automation signals.
    private val automatedSender = Regex("(?i)^(no-?reply|do-?not-?reply|donotreply|notifications?|notify|alerts?|mailer(?:-daemon)?|news(?:letter)?|marketing|deals|offers|promo(?:tions)?|billing|orders?|receipts?|shipping|auto-?confirm)([+._-].*)?@")
    private val reply = Regex("(?i)^(re|fwd?|aw|sv):")

    fun categoryFor(m: EmailMessage): CleanupCategory {
        val subject = m.subject
        val text = subject + "\n" + m.snippet
        val automated = automatedSender.containsMatchIn(m.fromEmail.trim())
        val bulk = m.listUnsubscribe != null || m.bulkMail
        // Security beats all buckets, including misclassified marketing mail.
        if (security.containsMatchIn(text)) return CleanupCategory.SECURITY
        if (reply.containsMatchIn(subject) || (!automated && !bulk)) return CleanupCategory.PERSONAL
        if ((automated || bulk) && code.containsMatchIn(subject) &&
            OtpExtractor.find(subject, m.snippet) != null) return CleanupCategory.VERIFICATION
        if (m.tracking.isNotEmpty() || shipping.containsMatchIn(text)) return CleanupCategory.SHIPPING
        if (m.category == Category.BILLS) return CleanupCategory.BILL
        if (m.category == Category.RECEIPTS) return CleanupCategory.RECEIPT
        if ((automated || bulk) && social.containsMatchIn(subject)) return CleanupCategory.SOCIAL
        if ((automated || bulk) && newsletter.containsMatchIn(subject)) return CleanupCategory.NEWSLETTER
        if (automated && account.containsMatchIn(subject) && !promotion.containsMatchIn(subject)) return CleanupCategory.ACCOUNT
        // Only clear promotional mail already in the original promo bucket inherits the old policy.
        if (m.category == Category.NEWSLETTERS) {
            return if (promotion.containsMatchIn(subject) || promotion.containsMatchIn(m.snippet))
                CleanupCategory.PROMOTION else CleanupCategory.NEWSLETTER
        }
        return CleanupCategory.OTHER
    }

    /** Only the existing promotions policy may request Trash; all other rules archive. */
    fun actionFor(category: CleanupCategory, s: AutoCleanSettings): CleanAction =
        if (category == CleanupCategory.PROMOTION) s.promoAction else CleanAction.ARCHIVE

    fun minDays(s: AutoCleanSettings): Int? =
        (listOf<String?>(null) + s.accountDays.keys).flatMap { accountId ->
            CleanupCategory.entries.map { s.days(it, accountId) }
        }.filter { it > 0 }.minOrNull()

    fun shouldClean(m: EmailMessage, s: AutoCleanSettings, now: Long): Boolean {
        if (m.folder != Folder.INBOX || m.isOutgoing) return false
        if (m.important || m.pinned || m.isStarred || m.snoozedUntil != null || m.needsReply) return false
        if (m.labels.isNotEmpty()) return false
        if (s.onlyRead && !m.isRead) return false
        val category = categoryFor(m)
        val days = s.days(category, m.accountId)
        if (days <= 0) return false
        // Do not infer delivery merely from age or a tracking number.
        if (category == CleanupCategory.SHIPPING) {
            val text = m.subject + "\n" + m.snippet
            // A single parsed status can be shared across several tracking numbers; that does not establish every delivery.
            if (m.tracking.size != 1 || m.tracking.single().status != PackageStatus.DELIVERED ||
                !delivered.containsMatchIn(text) || uncertainDelivery.containsMatchIn(text)) return false
        }
        return now - m.dateMillis > days * DAY
    }

    /** Re-evaluate queued cleanups; disabling automatic cleaning cancels scheduled intents. */
    fun shouldExecute(m: EmailMessage, s: AutoCleanSettings, now: Long, action: CleanAction, automatic: Boolean): Boolean =
        (!automatic || s.enabled) && shouldClean(m, s, now) && actionFor(categoryFor(m), s) == action

    fun plan(candidates: List<EmailMessage>, s: AutoCleanSettings, now: Long): CleanPlan =
        CleanPlan(candidates.filter { shouldClean(it, s, now) }.map {
            val category = categoryFor(it)
            CleanItem(it.key, it.accountId, category, actionFor(category, s), it.subject, it.displayFrom)
        })
}
