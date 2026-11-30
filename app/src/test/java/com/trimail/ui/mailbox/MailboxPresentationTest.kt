package com.trimail.ui.mailbox

import com.trimail.domain.model.AccountType
import com.trimail.domain.model.MailAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailboxPresentationTest {
    private fun account(id: String, lastSync: Long = 10, reauth: Boolean = false, error: String? = null) =
        MailAccount(id, AccountType.GMAIL, "$id@example.com", id, id, 0, reauth, lastSync, error)

    @Test fun pendingChangesDoNotImplyCompletedSync() {
        val status = mailboxSyncStatus(listOf(account("a")), false, 5, 2) { "yesterday" }
        assertEquals("2 paused changes · 3 pending changes", status.text)
        assertTrue(status.warning)
        assertTrue(status.canRetry)
        assertFalse(status.text.contains("Last sync"))
    }

    @Test fun signInAndOtherAccountErrorsAreVisibleDuringSync() {
        val status = mailboxSyncStatus(
            listOf(account("a", reauth = true, error = "login"), account("b", error = "network")),
            true, 0, 0,
        ) { "recently" }
        assertEquals("Syncing… · 1 account needs sign-in · 1 account has a sync error", status.text)
        assertTrue(status.warning)
        assertFalse(status.canRetry)
    }

    @Test fun lastSyncUsesOldestAccountUpdateAndDoesNotHideUnsyncedAccount() {
        assertEquals("Waiting for first sync", mailboxSyncStatus(
            listOf(account("a", 0), account("b", 20)), false, 0, 0,
        ) { "$it" }.text)
        assertEquals("Oldest account update: 10", mailboxSyncStatus(
            listOf(account("a", 10), account("b", 20)), false, 0, 0,
        ) { "$it" }.text)
    }

    @Test fun searchLabelsCachedScopeAndCap() {
        assertEquals("Showing latest 300 matches for “invoice” · all cached accounts · more may exist",
            cachedSearchSummary("invoice", null, 300))
        assertEquals("1 match for “invoice” · Work's cached mail", cachedSearchSummary("invoice", "Work", 1))
    }
}
