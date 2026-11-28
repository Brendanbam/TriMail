package com.trimail.data.local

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

data class SenderStatRow(
    val fromEmail: String,
    val fromName: String?,
    val total: Int,
    val unread: Int,
    val unsubKey: String?,
)
