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
    private val security = Regex("(?i)security (alert|notice|warning)|new (sign[- ]?in|login|device)|sign[- ]?in attempt|login attempt|unusual activity|suspicious|password (reset|changed|change)|reset your password|account (locked|suspended|compromised)|recovery (email|phone)|unauthorized|fraud")
    private val code = Regex("(?i)verification code|one[- ]time (code|password|passcode)|sign[- ]?in code|login code|security code|authentication code|passcode|\\botp\\b")
    private val social = Regex("(?i)(liked|commented on|reacted to|shared) your|new follower|followed you|mentioned you|tagged you|friend request|connection request")
    private val newsletter = Regex("(?i)\\bnewsletter\\b|\\bdigest\\b|weekly roundup|daily briefing|weekly update")
    private val promotion = Regex("(?i)\\b(sale|coupon|discount|promo|promotion|offer|deals?)\\b|% off|shop now|save up to|black friday")
    private val account = Regex("(?i)account (update|notification|confirmation|created)|profile (updated|changed)|welcome to|settings (updated|changed)|notification preferences|service update|terms of service|privacy policy")
    private val shipping = Regex("(?i)shipping confirmation|has shipped|out for delivery|your package|tracking number|shipment|delivery (update|confirmation|attempt)")

    fun categoryFor(m: EmailMessage): CleanupCategory {
        val subject = m.subject
        val automated = SmartCategorizer.isAutomatedSender(m.fromEmail)
        val bulk = m.listUnsubscribe != null || m.category == Category.NEWSLETTERS
        // Security beats all buckets, including misclassified marketing mail.
        if (security.containsMatchIn(subject)) return CleanupCategory.SECURITY
        if ((automated || bulk) && code.containsMatchIn(subject) &&
            OtpExtractor.find(subject, m.snippet) != null) return CleanupCategory.VERIFICATION
        if (m.category == Category.PRIMARY && !automated) return CleanupCategory.PERSONAL
        if (m.tracking.isNotEmpty() || shipping.containsMatchIn(subject)) return CleanupCategory.SHIPPING
        if (m.category == Category.BILLS) return CleanupCategory.BILL
        if (m.category == Category.RECEIPTS) return CleanupCategory.RECEIPT
        if ((automated || bulk) && social.containsMatchIn(subject)) return CleanupCategory.SOCIAL
        if ((automated || bulk) && newsletter.containsMatchIn(subject)) return CleanupCategory.NEWSLETTER
        if (automated && account.containsMatchIn(subject) && !promotion.containsMatchIn(subject)) return CleanupCategory.ACCOUNT
        if (m.category == Category.NEWSLETTERS || (automated && promotion.containsMatchIn(subject))) return CleanupCategory.PROMOTION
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
        if (category == CleanupCategory.SHIPPING &&
            (m.tracking.isEmpty() || m.tracking.any { it.status != PackageStatus.DELIVERED })) return false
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
