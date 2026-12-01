package com.trimail.domain.repository

import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.SenderStat
import com.trimail.domain.model.Attachment
import com.trimail.domain.model.Category
import com.trimail.domain.model.Draft
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.Mailbox
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.SenderRule
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.SyncSummary
import com.trimail.domain.model.ThemeMode
import com.trimail.domain.model.UnsubscribeOutcome
import kotlinx.coroutines.flow.Flow
import java.io.File

interface MailRepository {
    fun observeMailbox(box: Mailbox, accountId: String?, category: Category?): Flow<List<EmailMessage>>
    fun search(query: String, accountId: String?): Flow<List<EmailMessage>>
    fun observeThread(threadKey: String): Flow<List<EmailMessage>>
    fun observeMessage(key: String): Flow<EmailMessage?>
    fun observeThreadAttachments(threadKey: String): Flow<List<Attachment>>
    fun observeUnreadCounts(): Flow<Map<String, Int>>
    fun observeMailboxCounts(): Flow<Map<Mailbox, Int>>
    fun observePackages(): Flow<List<EmailMessage>>
    fun observeBills(): Flow<List<EmailMessage>>

    suspend fun getMessage(key: String): EmailMessage?
    suspend fun syncAll(): SyncSummary
    /** Downloads one batch of older mail per account; background only. Returns messages added. */
    suspend fun backfillAll(): Int
    suspend fun setRead(key: String, read: Boolean)
    /** Marks every unread message in the conversation as read (opening or swiping a conversation). */
    suspend fun markThreadRead(key: String)
    /** Re-reads package emails saved before delivery status existed (one time, quick). Returns rows updated. */
    suspend fun refreshPackageStatuses(): Int
    suspend fun archive(key: String)
    suspend fun trash(key: String)
    suspend fun restore(key: String)
    /** Reports the conversation as spam (Gmail Report spam / Yahoo Bulk folder). */
    suspend fun reportSpam(key: String)
    /** Blocks the sender (future mail goes to spam) and reports this conversation. Returns the blocked address. */
    suspend fun blockSender(key: String): String?
    /** Moves a conversation out of spam back to the inbox (and unblocks the sender). */
    suspend fun notSpam(key: String)
    /** Addresses you've written to or heard from, best matches first, for To/Cc autocomplete. */
    suspend fun suggestContacts(query: String): List<com.trimail.domain.model.Contact>
    /** Sends an RSVP for the meeting invite in [key]. */
    suspend fun rsvp(key: String, answer: com.trimail.domain.util.CalendarInvite.Companion.Rsvp)
    suspend fun move(key: String, target: MoveTarget)
    suspend fun snooze(key: String, until: Long)
    suspend fun unsnooze(key: String)
    suspend fun setPinned(key: String, pinned: Boolean)
    suspend fun setImportant(key: String, important: Boolean)
    suspend fun dismissFollowUp(key: String)
    suspend fun restoreFollowUp(key: String)
    suspend fun unsubscribe(key: String): UnsubscribeOutcome
    suspend fun send(draft: Draft)
    suspend fun quickReply(key: String, text: String)
    suspend fun downloadAttachment(attachmentId: Long): File
    suspend fun applyRulesToExisting(): Int
    /** Retries server changes that failed earlier (offline etc.). Returns how many went through. */
    suspend fun replayPending(): Int
    fun observePendingActions(): Flow<Int>
    fun observeFailedActions(): Flow<Int>
    suspend fun retryFailedActions()
    suspend fun discardFailedActions()

    // Auto-Clean
    suspend fun planAutoClean(settings: AutoCleanSettings): CleanPlan
    suspend fun executeAutoClean(plan: CleanPlan): Int
    fun observeCleanHistory(): Flow<List<com.trimail.domain.model.CleanHistoryItem>>
    suspend fun undoClean(key: String)
    fun observeNeverOpenedSenders(): Flow<List<SenderStat>>
    /** Adds an auto-archive rule for the sender and archives what's already in the inbox. */
    suspend fun autoArchiveSender(email: String): Int
}

interface AccountRepository {
    fun observeAccounts(): Flow<List<MailAccount>>
    suspend fun getAccounts(): List<MailAccount>
    suspend fun addGmail(email: String, displayName: String): MailAccount
    suspend fun addYahoo(email: String, appPassword: String, displayName: String): MailAccount
    suspend fun testYahoo(email: String, appPassword: String)
    suspend fun remove(accountId: String)
    suspend fun rename(accountId: String, label: String)
    suspend fun setColor(accountId: String, colorIndex: Int)
}

interface RulesRepository {
    fun observeRules(): Flow<List<SenderRule>>
    suspend fun save(rule: SenderRule)
    suspend fun delete(id: Long)
}

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setWaitingOnDays(days: Int)
    suspend fun setSwipeLeft(action: SwipeAction)
    suspend fun setSwipeRight(action: SwipeAction)
    suspend fun setImageMode(mode: com.trimail.domain.model.ImageMode)
    suspend fun setImapIdle(enabled: Boolean)
    suspend fun setNotifyMode(mode: com.trimail.domain.model.NotifyMode)
    suspend fun setAutoClean(settings: AutoCleanSettings)
    suspend fun setLastAutoClean(millis: Long)
}
