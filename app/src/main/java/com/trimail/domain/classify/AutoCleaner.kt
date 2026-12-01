package com.trimail.domain.classify

import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanItem
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder

/**
 * Decides which inbox messages Auto-Clean may tidy. Conservative by design:
 * Primary mail, important, pinned, starred, snoozed, labelled and Needs-Reply messages are never touched,
 * and by default only mail you've already read is cleaned.
 */
object AutoCleaner {
    private const val DAY = 24L * 60 * 60 * 1000

    fun daysFor(category: Category, s: AutoCleanSettings): Int? = when (category) {
        Category.NEWSLETTERS -> s.promoDays
        Category.RECEIPTS -> s.receiptDays
        Category.BILLS -> s.billDays
        Category.PRIMARY -> null
    }?.takeIf { it > 0 }

    /** Receipts and bills are only ever archived; promos follow the user's choice. */
    fun actionFor(category: Category, s: AutoCleanSettings): CleanAction =
        if (category == Category.NEWSLETTERS) s.promoAction else CleanAction.ARCHIVE

    /** Smallest age threshold in use — lets the database pre-filter candidates. */
    fun minDays(s: AutoCleanSettings): Int? =
        Category.entries.mapNotNull { daysFor(it, s) }.minOrNull()

    fun shouldClean(m: EmailMessage, s: AutoCleanSettings, now: Long): Boolean {
        if (m.folder != Folder.INBOX || m.isOutgoing) return false
        if (m.important || m.pinned || m.isStarred || m.snoozedUntil != null || m.needsReply) return false
        if (m.labels.isNotEmpty()) return false
        if (s.onlyRead && !m.isRead) return false
        val days = daysFor(m.category, s) ?: return false
        val age = now - m.dateMillis
        // Keep shipping emails around while the package may still be in transit.
        if (m.category == Category.RECEIPTS && m.tracking.isNotEmpty() && age < 14 * DAY) return false
        return age > days * DAY
    }

    /** Re-evaluate queued cleanups; disabling automatic cleaning cancels scheduled intents. */
    fun shouldExecute(m: EmailMessage, s: AutoCleanSettings, now: Long, action: CleanAction, automatic: Boolean): Boolean =
        (!automatic || s.enabled) && shouldClean(m, s, now) && actionFor(m.category, s) == action

    fun plan(candidates: List<EmailMessage>, s: AutoCleanSettings, now: Long): CleanPlan =
        CleanPlan(
            candidates.filter { shouldClean(it, s, now) }
                .map { CleanItem(it.key, it.accountId, it.category, actionFor(it.category, s)) }
        )
}
