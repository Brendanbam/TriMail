package com.trimail.ui.mailbox

import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage

/** Mirrors the bound in MessageDao.search; hitting the limit is never presented as a total. */
private const val SEARCH_LIMIT = 300

internal fun cachedSearchSummary(query: String, accountLabel: String?, count: Int): String {
    val scope = if (accountLabel == null) "all cached accounts" else "$accountLabel's cached mail"
    return if (count >= SEARCH_LIMIT) {
        "Showing latest $count matches for “$query” · $scope · more may exist"
    } else {
        "$count match${if (count == 1) "" else "es"} for “$query” · $scope"
    }
}

internal data class MailboxSyncStatus(val text: String, val warning: Boolean, val canRetry: Boolean)

/** A download succeeding does not mean queued server mutations have succeeded. */
internal fun mailboxSyncStatus(
    accounts: List<MailAccount>,
    refreshing: Boolean,
    pending: Int,
    failed: Int,
    formatLastSync: (Long) -> String,
): MailboxSyncStatus {
    val signin = accounts.count { it.needsReauth }
    val syncErrors = accounts.count { !it.needsReauth && it.lastError != null }
    val queued = (pending - failed).coerceAtLeast(0)
    val parts = mutableListOf<String>()
    if (refreshing) parts += "Syncing…"
    if (signin > 0) parts += if (signin == 1) "1 account needs sign-in" else "$signin accounts need sign-in"
    if (syncErrors > 0) parts += if (syncErrors == 1) "1 account has a sync error" else "$syncErrors accounts have sync errors"
    if (failed > 0) parts += "$failed paused change${if (failed == 1) "" else "s"}"
    if (queued > 0) parts += "$queued pending change${if (queued == 1) "" else "s"}"
    if (parts.isEmpty()) {
        val oldest = accounts.minOfOrNull { it.lastSyncMillis } ?: 0L
        parts += when {
            oldest <= 0L -> "Waiting for first sync"
            accounts.size == 1 -> "Last update: ${formatLastSync(oldest)}"
            else -> "Oldest account update: ${formatLastSync(oldest)}"
        }
    }
    return MailboxSyncStatus(parts.joinToString(" · "), signin > 0 || syncErrors > 0 || failed > 0, failed > 0 && !refreshing)
}

/** Select only conversations in the visible stream/bucket, never another account or hidden category. */
internal fun visibleSelectionKeys(messages: List<EmailMessage>, streamAccount: String?, bucket: Category?): List<String> =
    messages.filter { (streamAccount == null || it.accountId == streamAccount) && (bucket == null || it.category == bucket) }.map { it.key }
