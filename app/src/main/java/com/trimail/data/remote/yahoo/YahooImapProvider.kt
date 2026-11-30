package com.trimail.data.remote.yahoo

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.AttachmentEntity
import com.trimail.data.local.MessageEntity
import com.trimail.data.prefs.SecureStore
import com.trimail.data.remote.Addresses
import com.trimail.data.remote.Keys
import com.trimail.data.remote.MailProvider
import com.trimail.data.remote.MimeComposer
import com.trimail.data.remote.RawAttachment
import com.trimail.data.remote.RawMail
import com.trimail.data.remote.SyncResult
import com.trimail.domain.model.Draft
import com.trimail.domain.model.Folder
import com.trimail.domain.model.ReauthRequiredException
import com.trimail.domain.util.HtmlText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Properties
import javax.inject.Inject
import javax.inject.Singleton
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Store
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.MimeUtility
import kotlin.math.max
import javax.mail.Folder as JFolder

/**
 * Yahoo Mail over IMAP (imap.mail.yahoo.com:993, SSL) and SMTP (smtp.mail.yahoo.com:465, SSL)
 * authenticated with a Yahoo App Password.
 */
@Singleton
class YahooImapProvider @Inject constructor(private val secure: SecureStore) : MailProvider {

    companion object {
        const val IMAP_HOST = "imap.mail.yahoo.com"
        const val SMTP_HOST = "smtp.mail.yahoo.com"
        const val INBOX = "Inbox"
        const val SENT = "Sent"
        const val ARCHIVE = "Archive"
        const val TRASH = "Trash"
        private const val INITIAL_INBOX = 120
        private const val INITIAL_SENT = 60
        private const val RECONCILE_WINDOW = 300
        /** IDLE connections sit silent for minutes, so they get a long read timeout and re-IDLE every ~9 minutes. */
        private const val IDLE_TIMEOUT_MS = 9 * 60_000
        private const val BACKFILL_PAGE = 100
        private const val BACKFILL_SCAN = 600L
        private const val BACKFILL_LIMIT = 1500
        private val EXTRA_HEADERS = arrayOf(
            "Message-ID", "In-Reply-To", "References", "List-Unsubscribe", "List-Unsubscribe-Post",
            "Precedence", "List-Id",
        )
    }

    private fun imapProps(readTimeoutMs: Int = 60_000) = Properties().apply {
        setProperty("mail.store.protocol", "imaps")
        setProperty("mail.imaps.host", IMAP_HOST)
        setProperty("mail.imaps.port", "993")
        setProperty("mail.imaps.ssl.enable", "true")
        setProperty("mail.imaps.ssl.checkserveridentity", "true")
        setProperty("mail.imaps.connectiontimeout", "20000")
        setProperty("mail.imaps.timeout", readTimeoutMs.toString())
        setProperty("mail.imaps.writetimeout", "60000")
        setProperty("mail.imaps.fetchsize", "1048576")
    }

    fun connect(email: String, password: String, readTimeoutMs: Int = 60_000): Store {
        val store = Session.getInstance(imapProps(readTimeoutMs)).getStore("imaps")
        try {
            store.connect(IMAP_HOST, 993, email, password)
        } catch (e: AuthenticationFailedException) {
            throw ReauthRequiredException(email, e)
        }
        return store
    }

    private fun password(account: AccountEntity) =
        secure.password(account.id) ?: throw ReauthRequiredException(account.email)

    private inline fun <T> withStore(account: AccountEntity, block: (Store) -> T): T {
        val store = connect(account.email, password(account))
        try {
            return block(store)
        } finally {
            runCatching { store.close() }
        }
    }

    suspend fun test(email: String, password: String) = withContext(Dispatchers.IO) {
        val store = connect(email, password)
        try {
            store.getFolder(INBOX).exists()
        } finally {
            runCatching { store.close() }
        }
    }

    // ------------------------------------------------------------------ sync

    override suspend fun sync(account: AccountEntity, known: com.trimail.data.remote.KnownIds): SyncResult = withContext(Dispatchers.IO) {
        withStore(account) { store ->
            val initial = account.yahooInboxLastUid == 0L
            val inbox = store.getFolder(INBOX) as IMAPFolder
            inbox.open(JFolder.READ_ONLY)
            val (inMsgs, inLast, inValidity) = fetchNew(account, inbox, Folder.INBOX, account.yahooInboxLastUid, account.yahooInboxValidity, INITIAL_INBOX)

            // Reconcile read state + detect archives/deletes done on other devices.
            val count = inbox.messageCount
            val window: Array<Message> = if (count > 0) inbox.getMessages(max(1, count - RECONCILE_WINDOW + 1), count) else emptyArray()
            val fp = FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.ENVELOPE) }
            if (window.isNotEmpty()) inbox.fetch(window, fp)
            val readStates = HashMap<String, Boolean>()
            val present = HashSet<String>()
            var windowSince = Long.MAX_VALUE
            for (m in window) {
                val rid = "$INBOX|${inbox.getUID(m)}"
                present += rid
                readStates[rid] = m.isSet(Flags.Flag.SEEN)
                val d = (m.receivedDate ?: m.sentDate)?.time
                if (d != null && d < windowSince) windowSince = d
            }

            // Older-mail progress restarts if Yahoo reset the inbox's UIDs (or on first sync).
            val validityChanged = inValidity != account.yahooInboxValidity
            val resetBackfill = initial || validityChanged
            val low = if (resetBackfill && count > 0) inbox.getUID(inbox.getMessage(max(1, count - INITIAL_INBOX + 1))) else account.yahooInboxLowUid
            inbox.close(false)

            val sent = store.getFolder(SENT) as IMAPFolder
            var sentMsgs = emptyList<RawMail>()
            var sentLast = account.yahooSentLastUid
            var sentValidity = account.yahooSentValidity
            if (sent.exists()) {
                sent.open(JFolder.READ_ONLY)
                val r = fetchNew(account, sent, Folder.SENT, account.yahooSentLastUid, account.yahooSentValidity, INITIAL_SENT)
                sentMsgs = r.first; sentLast = r.second; sentValidity = r.third
                sent.close(false)
            }

            SyncResult(
                messages = inMsgs + sentMsgs,
                updatedAccount = account.copy(
                    yahooInboxLastUid = inLast, yahooInboxValidity = inValidity,
                    yahooSentLastUid = sentLast, yahooSentValidity = sentValidity,
                    yahooInboxLowUid = low,
                    backfillCount = if (resetBackfill) 0 else account.backfillCount,
                    backfillDone = if (resetBackfill) false else account.backfillDone,
                ),
                resetBackfill = resetBackfill,
                initial = initial,
                readStates = readStates,
                inboxPresent = if (window.isNotEmpty()) present else null,
                inboxWindowSince = windowSince.takeIf { it != Long.MAX_VALUE },
            )
        }
    }

    private fun fetchNew(
        account: AccountEntity,
        folder: IMAPFolder,
        kind: Folder,
        lastUid: Long,
        savedValidity: Long,
        initialCount: Int,
    ): Triple<List<RawMail>, Long, Long> {
        val validity = folder.uidValidity
        val resume = lastUid > 0 && validity == savedValidity
        val msgs: Array<Message> = if (resume) {
            folder.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID)
        } else {
            val c = folder.messageCount
            if (c == 0) emptyArray() else folder.getMessages(max(1, c - initialCount + 1), c)
        }
        if (msgs.isEmpty()) return Triple(emptyList(), if (resume) lastUid else 0L, validity)
        val fp = FetchProfile().apply {
            add(UIDFolder.FetchProfileItem.UID)
            add(FetchProfile.Item.ENVELOPE)
            add(FetchProfile.Item.FLAGS)
            add(FetchProfile.Item.CONTENT_INFO)
            EXTRA_HEADERS.forEach { add(it) }
        }
        folder.fetch(msgs, fp)
        val fresh = msgs.filter { !resume || folder.getUID(it) > lastUid }
        val parsed = fresh.mapNotNull { m -> runCatching { parse(account, folder, m, kind) }.getOrNull() }
        val newLast = fresh.maxOfOrNull { folder.getUID(it) } ?: if (resume) lastUid else 0L
        return Triple(parsed, max(newLast, if (resume) lastUid else 0L), validity)
    }

    private fun header(m: Message, name: String): String? =
        m.getHeader(name)?.firstOrNull()?.let { runCatching { MimeUtility.unfold(it) }.getOrDefault(it) }

    private fun parse(account: AccountEntity, folder: IMAPFolder, m: Message, kind: Folder): RawMail {
        (m as? IMAPMessage)?.peek = true // never set \Seen as a side-effect of syncing
        val uid = folder.getUID(m)
        val remoteId = "${folder.fullName}|$uid"
        val from = (m.from?.firstOrNull() as? javax.mail.internet.InternetAddress)
        val fromEmail = from?.address.orEmpty()
        val fromName = from?.personal.orEmpty()

        var text: String? = null
        var html: String? = null
        var calendar: String? = null
        val attachments = mutableListOf<RawAttachment>()
        fun walk(p: Part, path: String) {
            val filename = runCatching { p.fileName?.let { MimeUtility.decodeText(it) } }.getOrNull()
            val disposition = runCatching { p.disposition }.getOrNull()
            when {
                p.isMimeType("multipart/*") -> {
                    val mp = p.content as Multipart
                    for (i in 0 until mp.count) walk(mp.getBodyPart(i), if (path.isEmpty()) "$i" else "$path.$i")
                }
                p.isMimeType("text/calendar") && calendar == null && filename == null -> calendar = readText(p)
                filename != null || Part.ATTACHMENT.equals(disposition, ignoreCase = true) -> attachments += RawAttachment(
                    filename ?: "attachment",
                    p.contentType.substringBefore(';').trim().lowercase(),
                    p.size.toLong().coerceAtLeast(0),
                    path,
                )
                p.isMimeType("text/plain") && text == null -> text = readText(p)
                p.isMimeType("text/html") && html == null -> html = readText(p)
            }
        }
        walk(m, "")

        val messageId = header(m, "Message-ID")
        val inReplyTo = header(m, "In-Reply-To")
        val references = header(m, "References")
        val subject = m.subject.orEmpty()
        val precedence = header(m, "Precedence")?.lowercase()
        return RawMail(
            key = Keys.imapMessage(account.id, messageId, remoteId),
            accountId = account.id,
            remoteId = remoteId,
            remoteThreadId = null,
            threadKey = Keys.imapThread(account.id, messageId, inReplyTo, references, subject),
            folder = kind,
            fromName = fromName,
            fromEmail = fromEmail,
            to = m.getRecipients(Message.RecipientType.TO)?.map { it.toString() }.orEmpty(),
            cc = m.getRecipients(Message.RecipientType.CC)?.map { it.toString() }.orEmpty(),
            subject = subject,
            bodyText = text ?: html?.let { HtmlText.toPlain(it) }.orEmpty(),
            bodyHtml = html,
            dateMillis = (m.receivedDate ?: m.sentDate)?.time ?: System.currentTimeMillis(),
            isRead = m.isSet(Flags.Flag.SEEN),
            isStarred = m.isSet(Flags.Flag.FLAGGED),
            isOutgoing = kind == Folder.SENT || fromEmail.equals(account.email, ignoreCase = true),
            attachments = attachments,
            listUnsubscribe = header(m, "List-Unsubscribe"),
            listUnsubscribePost = header(m, "List-Unsubscribe-Post"),
            messageId = messageId,
            inReplyTo = inReplyTo,
            references = references,
            isBulk = precedence == "bulk" || precedence == "list" || header(m, "List-Id") != null,
            providerHint = null,
            calendar = calendar,
        )
    }

    private fun readText(p: Part): String = when (val c = runCatching { p.content }.getOrNull()) {
        is String -> c
        // Unknown/unsupported charset label: decode with the part's declared charset if Java knows it.
        is InputStream -> c.use { String(it.readBytes(), com.trimail.data.remote.Charsets2.of(runCatching { p.contentType }.getOrNull())) }
        else -> ""
    }

    // ------------------------------------------------------------------ actions

    private fun splitRemote(remoteId: String): Pair<String, Long> {
        val folder = remoteId.substringBeforeLast('|')
        val uid = remoteId.substringAfterLast('|').toLongOrNull() ?: error("Bad remote id $remoteId")
        return folder to uid
    }

    override suspend fun setRead(account: AccountEntity, msg: MessageEntity, read: Boolean) {
        withContext(Dispatchers.IO) { withStore(account) { store ->
            val (name, uid) = splitRemote(msg.remoteId)
            val f = store.getFolder(name) as IMAPFolder
            f.open(JFolder.READ_WRITE)
            try {
                f.getMessageByUID(uid)?.setFlag(Flags.Flag.SEEN, read)
            } finally {
                f.close(false)
            }
        } }
    }

    private suspend fun moveTo(account: AccountEntity, msg: MessageEntity, destName: String): String? = withContext(Dispatchers.IO) {
        withStore(account) { store ->
            val (name, uid) = splitRemote(msg.remoteId)
            if (name.equals(destName, ignoreCase = true)) return@withStore null
            val src = store.getFolder(name) as IMAPFolder
            val dest = store.getFolder(destName)
            if (!dest.exists()) dest.create(JFolder.HOLDS_MESSAGES)
            src.open(JFolder.READ_WRITE)
            try {
                val m = src.getMessageByUID(uid) ?: return@withStore null
                val result = runCatching { src.moveUIDMessages(arrayOf(m), dest) }.getOrElse {
                    // Fallback for servers without MOVE: copy then expunge.
                    val r = src.copyUIDMessages(arrayOf(m), dest)
                    m.setFlag(Flags.Flag.DELETED, true)
                    src.expunge()
                    r
                }
                result?.firstOrNull()?.let { "$destName|${it.uid}" }
            } finally {
                runCatching { if (src.isOpen) src.close(false) }
            }
        }
    }

    /** One batch of older inbox mail (newest first), on its own connection, from the background worker. */
    override suspend fun backfill(account: AccountEntity): SyncResult? {
        if (account.yahooInboxLastUid == 0L || account.backfillDone) return null
        return withContext(Dispatchers.IO) {
            withStore(account) { store ->
                val inbox = store.getFolder(INBOX) as IMAPFolder
                inbox.open(JFolder.READ_ONLY)
                try {
                    // UIDs were reset since the last sync; the next regular sync restarts progress.
                    if (inbox.uidValidity != account.yahooInboxValidity) return@withStore null
                    var low = account.yahooInboxLowUid
                    if (low == 0L) {
                        val c = inbox.messageCount
                        if (c == 0) return@withStore SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
                        low = inbox.getUID(inbox.getMessage(max(1, c - INITIAL_INBOX + 1)))
                    }
                    if (low <= 1 || account.backfillCount >= BACKFILL_LIMIT) {
                        return@withStore SyncResult(emptyList(), account.copy(yahooInboxLowUid = low, backfillDone = true), initial = false)
                    }
                    val start = max(1L, low - BACKFILL_SCAN)
                    val range = inbox.getMessagesByUID(start, low - 1)
                    val fp = FetchProfile().apply {
                        add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS)
                        add(FetchProfile.Item.CONTENT_INFO); EXTRA_HEADERS.forEach { add(it) }
                    }
                    if (range.isNotEmpty()) inbox.fetch(range, fp)
                    val take = range.sortedByDescending { inbox.getUID(it) }.take(BACKFILL_PAGE)
                    val older = take.mapNotNull { m -> runCatching { parse(account, inbox, m, Folder.INBOX) }.getOrNull() }
                    val newLow = take.minOfOrNull { inbox.getUID(it) } ?: start
                    val count = account.backfillCount + take.size
                    SyncResult(
                        messages = emptyList(),
                        backfill = older,
                        initial = false,
                        updatedAccount = account.copy(
                            yahooInboxLowUid = newLow,
                            backfillCount = count,
                            backfillDone = (start == 1L && take.size == range.size) || count >= BACKFILL_LIMIT,
                        ),
                    )
                } finally {
                    runCatching { inbox.close(false) }
                }
            }
        }
    }

    override suspend fun cleanMany(account: AccountEntity, msgs: List<MessageEntity>, trash: Boolean): Map<String, String?> =
        withContext(Dispatchers.IO) {
            val destName = if (trash) TRASH else ARCHIVE
            val result = HashMap<String, String?>()
            withStore(account) { store ->
                val dest = store.getFolder(destName)
                if (!dest.exists()) dest.create(JFolder.HOLDS_MESSAGES)
                msgs.groupBy { splitRemote(it.remoteId).first }.forEach { (folderName, group) ->
                    if (folderName.equals(destName, ignoreCase = true)) return@forEach
                    val src = store.getFolder(folderName) as IMAPFolder
                    src.open(JFolder.READ_WRITE)
                    try {
                        group.chunked(200).forEach { chunk ->
                            val uids = chunk.map { splitRemote(it.remoteId).second }.toLongArray()
                            val found = src.getMessagesByUID(uids)
                            val pairs = chunk.zip(found.toList()).filter { it.second != null }
                            if (pairs.isEmpty()) return@forEach
                            val arr = pairs.map { it.second!! }.toTypedArray()
                            val moved = runCatching { src.moveUIDMessages(arr, dest) }.getOrElse {
                                val r = src.copyUIDMessages(arr, dest)
                                src.setFlags(arr, javax.mail.Flags(Flags.Flag.DELETED), true)
                                src.expunge()
                                r
                            }
                            pairs.forEachIndexed { i, (m, _) ->
                                result[m.msgKey] = moved?.getOrNull(i)?.let { "$destName|${it.uid}" }
                            }
                        }
                    } finally {
                        runCatching { if (src.isOpen) src.close(false) }
                    }
                }
            }
            result
        }

    override suspend fun archive(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, ARCHIVE)

    @Volatile private var junkName: String? = null

    /** Yahoo's spam folder is "Bulk"; prefer whatever the server marks as \\Junk. */
    private fun findJunk(store: Store): String =
        runCatching {
            store.defaultFolder.list("*").firstOrNull { f ->
                (f as? IMAPFolder)?.attributes?.any { it.equals("\\Junk", ignoreCase = true) } == true
            }?.fullName
        }.getOrNull()
            ?: listOf("Bulk", "Bulk Mail", "Spam", "Junk").firstOrNull { runCatching { store.getFolder(it).exists() }.getOrDefault(false) }
            ?: "Bulk"

    override suspend fun notSpam(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, INBOX)

    override suspend fun spam(account: AccountEntity, msg: MessageEntity): String? {
        val name = junkName ?: withContext(Dispatchers.IO) { withStore(account) { findJunk(it) } }.also { junkName = it }
        return moveTo(account, msg, name)
    }
    override suspend fun trash(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, TRASH)

    override suspend fun send(account: AccountEntity, draft: Draft, original: MessageEntity?): RawMail = withContext(Dispatchers.IO) {
        val pw = password(account)
        val props = Properties().apply {
            setProperty("mail.smtp.host", SMTP_HOST)
            setProperty("mail.smtp.port", "465")
            setProperty("mail.smtp.auth", "true")
            setProperty("mail.smtp.ssl.enable", "true")
            setProperty("mail.smtp.ssl.checkserveridentity", "true")
            setProperty("mail.smtp.connectiontimeout", "20000")
            setProperty("mail.smtp.timeout", "60000")
        }
        val session = Session.getInstance(props, object : javax.mail.Authenticator() {
            override fun getPasswordAuthentication() = PasswordAuthentication(account.email, pw)
        })
        val built = MimeComposer.build(session, account.email, account.displayName, draft, original)
        try {
            Transport.send(built.message)
        } catch (e: AuthenticationFailedException) {
            throw ReauthRequiredException(account.email, e)
        }
        // Yahoo doesn't store SMTP-submitted mail in Sent, so append a copy ourselves.
        var sentRemote = "local|0"
        runCatching {
            withStore(account) { store ->
                val sent = store.getFolder(SENT) as IMAPFolder
                if (!sent.exists()) sent.create(JFolder.HOLDS_MESSAGES)
                built.message.setFlag(Flags.Flag.SEEN, true)
                val uids = sent.appendUIDMessages(arrayOf<Message>(built.message))
                uids?.firstOrNull()?.let { sentRemote = "$SENT|${it.uid}" }
            }
        }
        RawMail(
            key = Keys.imapMessage(account.id, built.messageId, sentRemote), accountId = account.id,
            remoteId = sentRemote, remoteThreadId = null,
            threadKey = Keys.imapThread(account.id, built.messageId, built.inReplyTo, built.references, draft.subject),
            folder = Folder.SENT, fromName = account.displayName, fromEmail = account.email,
            to = draft.to, cc = draft.cc, subject = draft.subject, bodyText = draft.bodyText, bodyHtml = draft.bodyHtml,
            dateMillis = System.currentTimeMillis(), isRead = true, isStarred = false, isOutgoing = true,
            attachments = emptyList(), listUnsubscribe = null, listUnsubscribePost = null,
            messageId = built.messageId, inReplyTo = built.inReplyTo, references = built.references,
            isBulk = false, providerHint = null,
        )
    }

    override suspend fun downloadAttachment(account: AccountEntity, msg: MessageEntity, att: AttachmentEntity): ByteArray =
        withContext(Dispatchers.IO) {
            withStore(account) { store ->
                val (name, uid) = splitRemote(msg.remoteId)
                val f = store.getFolder(name) as IMAPFolder
                f.open(JFolder.READ_ONLY)
                try {
                    var part: Part = f.getMessageByUID(uid) ?: error("Message no longer on server")
                    for (idx in att.remotePartId.split('.').filter { it.isNotEmpty() }) {
                        part = (part.content as Multipart).getBodyPart(idx.toInt())
                    }
                    part.inputStream.use { it.readBytes() }
                } finally {
                    f.close(false)
                }
            }
        }

    /** Blocks in IMAP IDLE on the inbox; returns when the server reports a change or the connection drops. */
    fun idleOnce(account: AccountEntity, onStore: (Store) -> Unit, onDone: (Store) -> Unit = {}, onChange: () -> Unit) {
        val store = connect(account.email, password(account), IDLE_TIMEOUT_MS)
        onStore(store)
        try {
            val inbox = store.getFolder(INBOX) as IMAPFolder
            inbox.open(JFolder.READ_ONLY)
            val start = inbox.messageCount
            inbox.addMessageCountListener(object : javax.mail.event.MessageCountAdapter() {
                override fun messagesAdded(e: javax.mail.event.MessageCountEvent?) = onChange()
            })
            try {
                inbox.idle(true)
            } catch (e: javax.mail.MessagingException) {
                // A quiet connection timing out is the normal way to refresh IDLE, not a failure.
                if (!isTimeout(e)) throw e
            }
            if (inbox.isOpen && inbox.messageCount != start) onChange()
        } finally {
            runCatching { store.close() }
            onDone(store)
        }
    }

    private fun isTimeout(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            if (t is java.net.SocketTimeoutException) return true
            t = t.cause ?: (t as? javax.mail.MessagingException)?.nextException
        }
        return false
    }
}
