package com.trimail.data.remote

import com.trimail.data.local.AccountEntity
import com.trimail.data.local.AttachmentEntity
import com.trimail.data.local.MessageEntity
import com.trimail.domain.model.Draft
import com.trimail.domain.model.Folder
import java.util.Date
import java.util.UUID
import javax.mail.Message
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility
import javax.mail.util.ByteArrayDataSource
import javax.activation.DataHandler

/** A message as fetched from a server, before classification. */
data class RawMail(
    val key: String,
    val accountId: String,
    val remoteId: String,
    val remoteThreadId: String?,
    val threadKey: String,
    val folder: Folder,
    val fromName: String,
    val fromEmail: String,
    val to: List<String>,
    val cc: List<String>,
    val subject: String,
    val bodyText: String,
    val bodyHtml: String?,
    val dateMillis: Long,
    val isRead: Boolean,
    val isStarred: Boolean,
    val isOutgoing: Boolean,
    val attachments: List<RawAttachment>,
    val listUnsubscribe: String?,
    val listUnsubscribePost: String?,
    val messageId: String?,
    val inReplyTo: String?,
    val references: String?,
    val isBulk: Boolean,
    val providerHint: String?,
    /** text/calendar part (meeting invite), if any. */
    val calendar: String? = null,
    val replyTo: String? = null,
)

data class RawAttachment(val filename: String, val mimeType: String, val size: Long, val remotePartId: String)

data class SyncResult(
    val messages: List<RawMail>,
    val updatedAccount: AccountEntity,
    /** True on a first/full sync — new messages shouldn't trigger notifications. */
    val initial: Boolean,
    val deletedRemoteIds: List<String> = emptyList(),
    val readStates: Map<String, Boolean> = emptyMap(),
    /** IMAP only: remote ids currently in the server inbox window, used to detect archives made elsewhere. */
    val inboxPresent: Set<String>? = null,
    val inboxWindowSince: Long? = null,
    /** Older inbox mail downloaded a little at a time after the first sync; never notifies. */
    val backfill: List<RawMail> = emptyList(),
    /** True when this result (re)starts older-mail download progress, e.g. first sync or a Yahoo UID reset. */
    val resetBackfill: Boolean = false,
    /** Folder changes made elsewhere to messages we already have (applied locally, no re-download). */
    val folderMoves: Map<String, FolderMove> = emptyMap(),
    /** Set when the server cut the sync short; what was downloaded is kept and the rest follows next sync. */
    val incomplete: String? = null,
    val starStates: Map<String, Boolean> = emptyMap(),
    val yahooInboxWindowMinUid: Long? = null,
)

class CleanupProtectedException : Exception("Message no longer eligible for cleanup")

enum class FolderMove { TO_INBOX, ARCHIVE_IF_INBOX, TO_TRASH, TO_SPAM, TO_SENT, TO_ARCHIVE }

/** Answers "which of these remote ids do we already have?" so providers skip re-downloading them. */
fun interface KnownIds {
    suspend fun of(remoteIds: List<String>): Set<String>
    suspend fun all(): List<String> = emptyList()
    suspend fun messageKeys(keys: List<String>): Set<String> = emptySet()
    suspend fun remoteIdsForKeys(keys: List<String>): Map<String, String> = emptyMap()
    suspend fun keysForRemoteIds(ids: List<String>): Map<String, String> = emptyMap()
}

interface MailProvider {
    suspend fun sync(account: AccountEntity, known: KnownIds = KnownIds { emptySet() }): SyncResult
    suspend fun setRead(account: AccountEntity, msg: MessageEntity, read: Boolean)
    /** Returns the message's new remote id if the server assigned one (IMAP MOVE). */
    suspend fun archive(account: AccountEntity, msg: MessageEntity): String?
    suspend fun trash(account: AccountEntity, msg: MessageEntity): String?
    /** Reports spam on the server (Gmail SPAM label / Yahoo Bulk folder). Returns a new remote id if one was assigned. */
    suspend fun spam(account: AccountEntity, msg: MessageEntity): String?
    /** Moves a message back from spam to the inbox. Returns a new remote id if one was assigned. */
    suspend fun notSpam(account: AccountEntity, msg: MessageEntity): String?
    suspend fun restore(account: AccountEntity, msg: MessageEntity): String? = error("Restore is not supported by this provider")
    /** Sends and returns the sent message so it can be stored locally (for threading + Waiting On). */
    suspend fun send(account: AccountEntity, draft: Draft, original: MessageEntity?): RawMail
    suspend fun downloadAttachment(account: AccountEntity, msg: MessageEntity, att: AttachmentEntity): ByteArray

    /**
     * Downloads one batch of older inbox mail (runs in the background, never on pull-to-refresh).
     * Returns null when there is nothing left to do.
     */
    suspend fun backfill(account: AccountEntity, known: KnownIds = KnownIds { emptySet() }): SyncResult? = null

    /** Verify current server protection flags immediately before automatic cleanup. */
    suspend fun canClean(account: AccountEntity, msg: MessageEntity, requireRead: Boolean): Boolean = false
    suspend fun cleanOne(account: AccountEntity, msg: MessageEntity, trash: Boolean, requireRead: Boolean): String? {
        if (!canClean(account, msg, requireRead)) throw CleanupProtectedException()
        return if (trash) trash(account, msg) else archive(account, msg)
    }

    /**
     * Archives (or trashes) many messages in one go. Returns msgKey -> new remote id
     * for providers that re-number moved messages (IMAP); missing/null means unchanged.
     */
    suspend fun cleanMany(account: AccountEntity, msgs: List<MessageEntity>, trash: Boolean): Map<String, String?> =
        msgs.associate { m -> m.msgKey to runCatching { if (trash) trash(account, m) else archive(account, m) }.getOrNull() }
}

object Keys {
    fun gmailMessage(accountId: String, gmailId: String) = "$accountId:$gmailId"
    fun gmailThread(accountId: String, threadId: String) = "$accountId:t:$threadId"
    fun imapMessage(accountId: String, messageId: String?, remoteId: String) = "$accountId:${messageId ?: remoteId}"

    /** IMAP threads are keyed on the root Message-ID from References / In-Reply-To. */
    fun imapThread(accountId: String, messageId: String?, inReplyTo: String?, references: String?, subject: String): String {
        val root = references?.let { Regex("<[^>]+>").find(it)?.value }
            ?: inReplyTo?.let { Regex("<[^>]+>").find(it)?.value }
            ?: messageId
            ?: normalizeSubject(subject)
        return "$accountId:t:$root"
    }

    fun normalizeSubject(s: String) =
        s.lowercase().replace(Regex("^((re|fwd?|aw|sv)\\s*:\\s*)+"), "").trim()
}

object Addresses {
    data class Addr(val name: String, val email: String)

    fun parse(header: String?): List<Addr> {
        if (header.isNullOrBlank()) return emptyList()
        return runCatching {
            InternetAddress.parseHeader(header, false).map { Addr(it.personal.orEmpty(), it.address.orEmpty()) }
        }.getOrElse {
            Regex("[\\w.+-]+@[\\w.-]+").findAll(header).map { Addr("", it.value) }.toList()
        }
    }

    fun format(a: Addr) = if (a.name.isBlank()) a.email else "${a.name} <${a.email}>"

    fun emailsOnly(list: List<String>): List<String> = list.flatMap { parse(it) }.map { it.email }.filter { it.isNotBlank() }
}

object MimeComposer {
    class Built(val message: MimeMessage, val messageId: String, val inReplyTo: String?, val references: String?)

    fun build(session: Session, fromEmail: String, fromName: String, draft: Draft, original: MessageEntity?): Built {
        val domain = fromEmail.substringAfter('@', "trimail.app")
        val msgId = "<${UUID.randomUUID()}@$domain>"
        val inReplyTo = if (draft.isForward) null else original?.messageIdHeader
        val references = if (draft.isForward) null else
            listOfNotNull(original?.referencesHeader, original?.messageIdHeader).joinToString(" ").ifBlank { null }

        val msg = object : MimeMessage(session) {
            override fun updateMessageID() { setHeader("Message-ID", msgId) }
        }
        msg.setFrom(InternetAddress(fromEmail, fromName.ifBlank { null }, "UTF-8"))
        msg.setRecipients(Message.RecipientType.TO, InternetAddress.parse(draft.to.joinToString(",")))
        if (draft.cc.isNotEmpty()) msg.setRecipients(Message.RecipientType.CC, InternetAddress.parse(draft.cc.joinToString(",")))
        if (draft.bcc.isNotEmpty()) msg.setRecipients(Message.RecipientType.BCC, InternetAddress.parse(draft.bcc.joinToString(",")))
        msg.setSubject(draft.subject, "UTF-8")
        msg.sentDate = Date()
        inReplyTo?.let { msg.setHeader("In-Reply-To", it) }
        references?.let { msg.setHeader("References", it) }
        msg.setHeader("X-Mailer", "TriMail for Android")

        val alternative = MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText(draft.bodyText, "UTF-8") })
            addBodyPart(MimeBodyPart().apply { setContent(draft.bodyHtml, "text/html; charset=UTF-8") })
            // Meeting RSVP: calendars read this part and update the organizer's event automatically.
            draft.calendarReply?.let { ics ->
                addBodyPart(MimeBodyPart().apply { setContent(ics, "text/calendar; method=REPLY; charset=UTF-8") })
            }
        }
        if (draft.attachments.isEmpty()) {
            msg.setContent(alternative)
        } else {
            val mixed = MimeMultipart("mixed")
            mixed.addBodyPart(MimeBodyPart().apply { setContent(alternative) })
            for (a in draft.attachments) {
                mixed.addBodyPart(MimeBodyPart().apply {
                    dataHandler = DataHandler(ByteArrayDataSource(a.bytes, a.mimeType))
                    fileName = MimeUtility.encodeText(a.name, "UTF-8", null)
                    disposition = MimeBodyPart.ATTACHMENT
                })
            }
            msg.setContent(mixed)
        }
        msg.saveChanges()
        return Built(msg, msgId, inReplyTo, references)
    }
}
