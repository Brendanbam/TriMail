package com.trimail.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val type: String,
    val email: String,
    val displayName: String,
    val label: String,
    val colorIndex: Int,
    val sortOrder: Int,
    val gmailHistoryId: String? = null,
    val yahooInboxLastUid: Long = 0,
    val yahooInboxValidity: Long = 0,
    val yahooSentLastUid: Long = 0,
    val yahooSentValidity: Long = 0,
    val needsReauth: Boolean = false,
    val lastSyncMillis: Long = 0,
    val lastError: String? = null,
    // --- v2: gradual download of older inbox mail ("backfill") ---
    /** Gmail: next page token for older INBOX messages; null when not started or finished. */
    val gmailBackfillToken: String? = null,
    /** Yahoo: lowest inbox UID downloaded so far (0 = unknown). */
    @ColumnInfo(defaultValue = "0") val yahooInboxLowUid: Long = 0,
    @ColumnInfo(defaultValue = "0") val backfillCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val backfillDone: Boolean = false,
)

/** A server-side change (read/archive/trash) that failed and will be retried on the next sync. */
@Entity(tableName = "pending_actions", indices = [Index("msgKey")])
data class PendingActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val msgKey: String,
    val action: String,
    val createdAt: Long,
    val attempts: Int = 0,
    val expectedRemoteId: String? = null,
    val cleanup: String? = null,
)

@Entity(tableName = "clean_history", indices = [Index("accountId")])
data class CleanHistoryEntity(
    @PrimaryKey val msgKey: String,
    val accountId: String,
    val action: String,
    val cleanedAt: Long,
)

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["msgKey"], unique = true),
        Index(value = ["threadKey"]),
        Index(value = ["accountId", "remoteId"]),
        Index(value = ["folder", "dateMillis"]),
    ],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val msgKey: String,
    val accountId: String,
    /** Gmail message id, or "Folder|uid" for IMAP. */
    val remoteId: String,
    val remoteThreadId: String?,
    val threadKey: String,
    val folder: String,
    val fromName: String,
    val fromEmail: String,
    val toList: String,
    val ccList: String,
    val subject: String,
    val snippet: String,
    val bodyText: String,
    val bodyHtml: String?,
    val dateMillis: Long,
    val isRead: Boolean,
    val isStarred: Boolean,
    val isOutgoing: Boolean,
    val hasAttachments: Boolean,
    val attachmentNames: String,
    val category: String,
    val categoryLocked: Boolean = false,
    val needsReply: Boolean,
    val isBulk: Boolean,
    val listUnsubscribe: String?,
    val listUnsubscribePost: String?,
    val messageIdHeader: String?,
    val inReplyTo: String?,
    val referencesHeader: String?,
    val snoozedUntil: Long? = null,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val labels: String = "",
    val tracking: String? = null,
    val billDueDate: String? = null,
    val billAmount: String? = null,
    val followUpDismissed: Boolean = false,
    val notified: Boolean = false,
    /** iCalendar text of a meeting invite (text/calendar part), if the email carried one. */
    val calendar: String? = null,
    val replyTo: String? = null,
    @ColumnInfo(defaultValue = "0") val important: Boolean = false,
)

/** External-content FTS4 index kept in sync with [MessageEntity] by Room-generated triggers. */
@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_fts")
data class MessageFts(
    val subject: String,
    val fromName: String,
    val fromEmail: String,
    val bodyText: String,
    val attachmentNames: String,
)

@Entity(tableName = "attachments", indices = [Index("messageKey")])
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageKey: String,
    val filename: String,
    val mimeType: String,
    val size: Long,
    /** Gmail attachmentId, or MIME part path ("0.1") for IMAP. */
    val remotePartId: String,
    val localPath: String? = null,
)

@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val match: String,
    val pattern: String,
    val action: String,
    val label: String?,
    val enabled: Boolean,
)

data class AccountCount(val accountId: String, val count: Int)

/**
 * Columns for list screens: everything except the (potentially huge) bodies, which are replaced
 * with empty values. Keeps list memory small and avoids SQLite "row too big for CursorWindow".
 */
const val LIGHT_COLUMNS = "id, msgKey, accountId, remoteId, remoteThreadId, threadKey, folder, fromName, fromEmail, " +
    "toList, ccList, subject, snippet, '' AS bodyText, NULL AS bodyHtml, dateMillis, isRead, isStarred, isOutgoing, " +
    "hasAttachments, attachmentNames, category, categoryLocked, needsReply, isBulk, listUnsubscribe, listUnsubscribePost, " +
    "messageIdHeader, inReplyTo, referencesHeader, snoozedUntil, pinned, muted, labels, tracking, billDueDate, billAmount, " +
    "followUpDismissed, notified, NULL AS calendar, replyTo, important"

/** Same as [LIGHT_COLUMNS] but qualified with the `messages.` table name, for joins. */
const val LIGHT_COLUMNS_Q = "messages.id, messages.msgKey, messages.accountId, messages.remoteId, messages.remoteThreadId, " +
    "messages.threadKey, messages.folder, messages.fromName, messages.fromEmail, messages.toList, messages.ccList, " +
    "messages.subject, messages.snippet, '' AS bodyText, NULL AS bodyHtml, messages.dateMillis, messages.isRead, " +
    "messages.isStarred, messages.isOutgoing, messages.hasAttachments, messages.attachmentNames, messages.category, " +
    "messages.categoryLocked, messages.needsReply, messages.isBulk, messages.listUnsubscribe, messages.listUnsubscribePost, " +
    "messages.messageIdHeader, messages.inReplyTo, messages.referencesHeader, messages.snoozedUntil, messages.pinned, " +
    "messages.muted, messages.labels, messages.tracking, messages.billDueDate, messages.billAmount, " +
    "messages.followUpDismissed, messages.notified, NULL AS calendar, messages.replyTo, messages.important"

data class SenderStatRow(
    val fromEmail: String,
    val fromName: String?,
    val total: Int,
    val unread: Int,
    val unsubKey: String?,
)
