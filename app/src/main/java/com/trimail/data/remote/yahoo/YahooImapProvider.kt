package com.trimail.data.remote.yahoo

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import com.sun.mail.imap.IMAPStore
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.AttachmentEntity
import com.trimail.data.local.MessageEntity
import com.trimail.data.prefs.SecureStore
import com.trimail.data.remote.CleanupProtectedException
import com.trimail.data.remote.FolderMove
import com.trimail.data.remote.KnownIds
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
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
            "Precedence", "List-Id", "Reply-To",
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

    private data class NewMail(
        val messages: List<RawMail>,
        val last: Long,
        val validity: Long,
        val firstUid: Long,
        val complete: Boolean,
    )

    private data class Reconciliation(
        val messages: MutableList<RawMail> = mutableListOf(),
        val reads: MutableMap<String, Boolean> = HashMap(),
        val stars: MutableMap<String, Boolean> = HashMap(),
        val moves: MutableMap<String, FolderMove> = HashMap(),
        var complete: Boolean = true,
    )

    private data class InboxWindow(val present: Set<String>, val minUid: Long)

    override suspend fun sync(account: AccountEntity, known: KnownIds): SyncResult = withContext(Dispatchers.IO) {
        withStore(account) { store ->
            val reconcile = Reconciliation()
            val inbox = store.getFolder(INBOX) as IMAPFolder
            inbox.open(JFolder.READ_ONLY)
            val incoming: NewMail
            var window: InboxWindow? = null
            val resetBackfill: Boolean
            val low: Long
            try {
                incoming = fetchNew(account, inbox, Folder.INBOX, account.yahooInboxLastUid, account.yahooInboxValidity, INITIAL_INBOX, known)
                resetBackfill = incoming.validity != account.yahooInboxValidity
                low = if (resetBackfill) incoming.firstUid else account.yahooInboxLowUid
                try {
                    window = reconcileWindow(account, inbox, Folder.INBOX, known, reconcile, incoming, low)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    reconcile.complete = false
                }
            } finally {
                inbox.close(false)
            }

            var sentMail = NewMail(emptyList(), account.yahooSentLastUid, account.yahooSentValidity, 0, true)
            try {
                val sent = store.getFolder(SENT) as IMAPFolder
                if (sent.exists()) {
                    sent.open(JFolder.READ_ONLY)
                    try {
                        sentMail = fetchNew(account, sent, Folder.SENT, account.yahooSentLastUid, account.yahooSentValidity, INITIAL_SENT, known)
                        reconcileWindow(account, sent, Folder.SENT, known, reconcile, sentMail)
                    } finally {
                        sent.close(false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                reconcile.complete = false
            }

            // Yahoo allocates a new UID when mail moves. Scan the recent windows of the
            // destination folders and resolve previously cached Message-IDs to their actual
            // new folder/UID instead of importing unrelated archive/trash/spam history.
            val destinations = try {
                listOfNotNull(ARCHIVE to Folder.ARCHIVE, TRASH to Folder.TRASH, findJunk(store)?.let { it to Folder.SPAM })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                reconcile.complete = false
                listOf(ARCHIVE to Folder.ARCHIVE, TRASH to Folder.TRASH)
            }
            for ((name, kind) in destinations) {
                try {
                    val f = store.getFolder(name) as IMAPFolder
                    if (!f.exists()) continue
                    f.open(JFolder.READ_ONLY)
                    try {
                        reconcileWindow(account, f, kind, known, reconcile)
                    } finally {
                        f.close(false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    reconcile.complete = false
                }
            }

            val complete = incoming.complete && sentMail.complete && reconcile.complete
            SyncResult(
                messages = (incoming.messages + sentMail.messages + reconcile.messages).distinctBy { it.key },
                updatedAccount = account.copy(
                    yahooInboxLastUid = incoming.last, yahooInboxValidity = incoming.validity,
                    yahooSentLastUid = sentMail.last, yahooSentValidity = sentMail.validity,
                    yahooInboxLowUid = low,
                    backfillCount = if (resetBackfill) 0 else account.backfillCount,
                    backfillDone = if (resetBackfill) false else account.backfillDone,
                ),
                resetBackfill = resetBackfill,
                initial = resetBackfill,
                readStates = reconcile.reads,
                starStates = reconcile.stars,
                folderMoves = reconcile.moves,
                // If a destination scan failed, don't infer an archive from absence in the inbox.
                inboxPresent = window?.present?.takeIf { reconcile.complete },
                yahooInboxWindowMinUid = window?.minUid?.takeIf { reconcile.complete },
                incomplete = if (complete) null else "Yahoo sync could not finish downloading some messages; they will be retried",
            )
        }
    }

    private suspend fun fetchNew(
        account: AccountEntity,
        folder: IMAPFolder,
        kind: Folder,
        lastUid: Long,
        savedValidity: Long,
        initialCount: Int,
        known: KnownIds,
    ): NewMail {
        val validity = YahooUid.checkedUid(folder.uidValidity)
        val resume = validity == savedValidity
        val msgs: Array<Message> = if (resume) {
            // UID n:* includes the final existing UID even when n exceeds the mailbox's
            // maximum. Filter it below; also avoid overflowing the IMAP 32-bit UID range.
            if (lastUid == 0xffff_ffffL) emptyArray() else folder.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID)
        } else {
            val c = folder.messageCount
            if (c == 0) emptyArray() else folder.getMessages(max(1, c - initialCount + 1), c)
        }
        if (msgs.isNotEmpty()) folder.fetch(msgs, fullFetchProfile())
        val byUid = messagesByUid(folder, msgs)
        val fresh = byUid.keys.filter { !resume || it > lastUid }.sorted()
        val first = fresh.firstOrNull() ?: 0L
        // Even on a first-sync parse failure, remember the original starting UID.
        // A newly arriving message must not shift the initial window past that failure.
        val cursor = if (resume) lastUid else (first - 1).coerceAtLeast(0)
        val cache = cachedKeys(account, folder, validity, fresh, known)
        val progress = YahooUid.consumePrefix(cursor, fresh, true) { uid ->
            parse(account, folder, byUid.getValue(uid), kind, validity, uid, cache)
        }
        return NewMail(progress.values, progress.cursor, validity, first, progress.complete)
    }

    private fun messagesByUid(folder: IMAPFolder, messages: Array<Message>): Map<Long, Message> =
        messages.associateBy { YahooUid.checkedUid(folder.getUID(it)) }.also {
            check(it.size == messages.size) { "Yahoo returned duplicate IMAP UIDs" }
        }

    private fun fullFetchProfile() = FetchProfile().apply {
        add(UIDFolder.FetchProfileItem.UID)
        add(FetchProfile.Item.ENVELOPE)
        add(FetchProfile.Item.FLAGS)
        add(FetchProfile.Item.CONTENT_INFO)
        EXTRA_HEADERS.forEach { add(it) }
    }

    private fun remoteId(folder: IMAPFolder, validity: Long, uid: Long): String =
        YahooUid.encode(if (folder.fullName.equals(INBOX, ignoreCase = true)) INBOX else folder.fullName, validity, uid)

    private fun legacyRemoteId(folder: IMAPFolder, uid: Long): String = "${folder.fullName}|$uid"

    /** Look up exact id/key pairs; key existence alone cannot identify a moved or legacy message. */
    private suspend fun cachedKeys(
        account: AccountEntity,
        folder: IMAPFolder,
        validity: Long,
        uids: Collection<Long>,
        known: KnownIds,
    ): Map<String, String> {
        if (uids.isEmpty()) return emptyMap()
        val candidates = uids.map { remoteId(folder, validity, it) } +
            if (validity == savedValidity(account, folder.fullName)) uids.map { legacyRemoteId(folder, it) } else emptyList()
        return known.keysForRemoteIds(candidates)
    }

    private suspend fun reconcileWindow(
        account: AccountEntity,
        folder: IMAPFolder,
        kind: Folder,
        known: KnownIds,
        out: Reconciliation,
        fetched: NewMail? = null,
        backfillLow: Long = 0,
    ): InboxWindow {
        val validity = YahooUid.checkedUid(folder.uidValidity)
        val count = folder.messageCount
        val window = if (count == 0) emptyArray() else folder.getMessages(max(1, count - RECONCILE_WINDOW + 1), count)
        if (window.isEmpty()) return InboxWindow(emptySet(), 1)
        folder.fetch(window, FetchProfile().apply {
            add(UIDFolder.FetchProfileItem.UID)
            add(FetchProfile.Item.FLAGS)
            add("Message-ID")
        })
        val entries = messagesByUid(folder, window)
        val ids = entries.keys.associateWith { remoteId(folder, validity, it) }
        val have = known.of(ids.values.toList())
        val downloaded = fetched?.messages?.mapTo(HashSet()) { it.remoteId }.orEmpty()
        val missing = entries.filter { (uid, _) ->
            ids.getValue(uid) !in have && ids.getValue(uid) !in downloaded &&
                (fetched == null || uid <= fetched.last)
        }
        val cache = cachedKeys(account, folder, validity, missing.keys, known)
        val keys = missing.mapValues { (uid, message) ->
            header(message, "Message-ID")?.let { Keys.imapMessage(account.id, it, ids.getValue(uid)) }
        }
        val knownKeys = known.messageKeys(keys.values.filterNotNull())
        val reparses = missing.filter { (uid, _) ->
            (fetched != null && validity == savedValidity(account, folder.fullName) &&
                cache[legacyRemoteId(folder, uid)] == Keys.imapMessage(account.id, null, legacyRemoteId(folder, uid))) ||
                keys[uid]?.let { it in knownKeys } == true ||
                // Recover a missed parse inside the previously downloaded inbox range.
                (kind == Folder.INBOX && backfillLow > 0 && uid >= backfillLow)
        }
        if (reparses.isNotEmpty()) folder.fetch(reparses.values.toTypedArray(), fullFetchProfile())
        for ((uid, m) in entries) {
            val id = ids.getValue(uid)
            if (id in have && id !in downloaded) {
                out.reads[id] = m.isSet(Flags.Flag.SEEN)
                out.stars[id] = m.isSet(Flags.Flag.FLAGGED)
                val move = when (kind) {
                    Folder.INBOX -> FolderMove.TO_INBOX
                    Folder.ARCHIVE -> FolderMove.TO_ARCHIVE
                    Folder.TRASH -> FolderMove.TO_TRASH
                    Folder.SPAM -> FolderMove.TO_SPAM
                    Folder.SENT -> FolderMove.TO_SENT
                }
                out.moves[id] = move
            } else if (uid in reparses) {
                try {
                    out.messages += parse(account, folder, m, kind, validity, uid, cache)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    out.complete = false
                }
            }
        }
        // A UID range, not a message-date range: internal dates are not ordered by UID.
        return InboxWindow(ids.values.toSet(), if (count <= RECONCILE_WINDOW) 1 else entries.keys.min())
    }

    private fun header(m: Message, name: String): String? =
        m.getHeader(name)?.firstOrNull()?.let { runCatching { MimeUtility.unfold(it) }.getOrDefault(it) }

    private fun parse(
        account: AccountEntity, folder: IMAPFolder, m: Message, kind: Folder, validity: Long, uid: Long,
        cache: Map<String, String> = emptyMap(),
    ): RawMail {
        (m as? IMAPMessage)?.peek = true // never set \Seen as a side-effect of syncing
        check(folder.getUID(m) == uid && folder.uidValidity == validity) { "Yahoo mailbox changed while downloading" }
        val remoteId = remoteId(folder, validity, uid)
        val from = (m.from?.firstOrNull() as? javax.mail.internet.InternetAddress)
        val fromEmail = from?.address.orEmpty()
        val fromName = from?.personal.orEmpty()

        var text: String? = null
        var html: String? = null
        var calendar: String? = null
        val attachments = mutableListOf<RawAttachment>()
        fun walk(p: Part, path: String) {
            val filename = p.fileName?.let { name -> runCatching { MimeUtility.decodeText(name) }.getOrDefault(name) }
            val disposition = p.disposition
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
            key = YahooUid.cacheKey(account.id, messageId, remoteId, legacyRemoteId(folder, uid),
                savedValidity(account, folder.fullName), cache),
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
            replyTo = header(m, "Reply-To"),
        )
    }

    private fun readText(p: Part): String = when (val c = p.content) {
        is String -> c
        // Unknown/unsupported charset label: decode with the part's declared charset if Java knows it.
        is InputStream -> c.use { String(it.readBytes(), com.trimail.data.remote.Charsets2.of(p.contentType)) }
        else -> throw IOException("Yahoo message text could not be decoded")
    }

    // ------------------------------------------------------------------ actions

    private fun savedValidity(account: AccountEntity, name: String): Long = when {
        name.equals(INBOX, ignoreCase = true) -> account.yahooInboxValidity
        name == SENT -> account.yahooSentValidity
        else -> 0L // Legacy archive/trash/junk rows never stored their folder's UIDVALIDITY.
    }

    /** Never act on a UID until both the mailbox generation and message identity are verified. */
    private fun requireMessage(account: AccountEntity, folder: IMAPFolder, msg: MessageEntity, id: YahooUid.RemoteId): Message {
        check(msg.accountId == account.id) { "Yahoo message belongs to a different account" }
        YahooUid.verifyGeneration(id, folder.uidValidity, savedValidity(account, id.folder))
        val m = folder.getMessageByUID(id.uid) ?: error("Yahoo message no longer on server")
        val liveHeader = msg.messageIdHeader?.takeIf { it.isNotBlank() }?.let { header(m, "Message-ID") }
        YahooUid.verifyMessage(id, folder.getUID(m), msg.messageIdHeader, liveHeader)
        YahooUid.verifyGeneration(id, folder.uidValidity, savedValidity(account, id.folder))
        return m
    }

    private fun requireSafeMove(store: Store) {
        val imap = store as IMAPStore
        YahooUid.requireSafeMove(imap.hasCapability("MOVE"), imap.hasCapability("UIDPLUS"))
    }

    private fun sameFolder(a: String, b: String) =
        a == b || (a.equals(INBOX, ignoreCase = true) && b.equals(INBOX, ignoreCase = true))

    override suspend fun setRead(account: AccountEntity, msg: MessageEntity, read: Boolean) {
        withContext(Dispatchers.IO) { withStore(account) { store ->
            val id = YahooUid.parse(msg.remoteId)
            val f = store.getFolder(id.folder) as IMAPFolder
            f.open(JFolder.READ_WRITE)
            try {
                requireMessage(account, f, msg, id).setFlag(Flags.Flag.SEEN, read)
            } finally {
                f.close(false)
            }
        } }
    }

    private suspend fun moveTo(
        account: AccountEntity, msg: MessageEntity, destination: String?, cleanupRequireRead: Boolean? = null,
    ): String = withContext(Dispatchers.IO) {
        withStore(account) { store ->
            val id = YahooUid.parse(msg.remoteId)
            if (cleanupRequireRead != null && !sameFolder(id.folder, INBOX)) throw CleanupProtectedException()
            val destName = destination ?: findJunk(store) ?: error("Yahoo spam folder could not be located")
            val src = store.getFolder(id.folder) as IMAPFolder
            src.open(JFolder.READ_WRITE)
            try {
                val m = requireMessage(account, src, msg, id)
                if (sameFolder(id.folder, destName)) return@withStore remoteId(src, src.uidValidity, id.uid)
                requireSafeMove(store)
                val dest = store.getFolder(destName) as IMAPFolder
                if (!dest.exists()) check(dest.create(JFolder.HOLDS_MESSAGES)) { "Could not create Yahoo destination folder" }
                // Cleanup must read protection flags from the same selected folder, after
                // identity verification and just before its MOVE, not from a previous session.
                if (cleanupRequireRead != null && !canCleanMessage(m, cleanupRequireRead)) throw CleanupProtectedException()
                // No COPY/DELETE/EXPUNGE fallback: even a failed MOVE response may have
                // moved the message. Folder-wide expunge could delete unrelated mail.
                val result = src.moveUIDMessages(arrayOf(m), dest)
                val assigned = result?.singleOrNull() ?: error("Yahoo did not return a moved message UID; refresh to locate it")
                remoteId(dest, assigned.uidvalidity, assigned.uid)
            } finally {
                runCatching { if (src.isOpen) src.close(false) }
            }
        }
    }

    /** One batch of older inbox mail (newest first), on its own connection, from the background worker. */
    override suspend fun backfill(account: AccountEntity, known: KnownIds): SyncResult? {
        if (account.yahooInboxValidity == 0L || account.backfillDone) return null
        return withContext(Dispatchers.IO) {
            withStore(account) { store ->
                val inbox = store.getFolder(INBOX) as IMAPFolder
                inbox.open(JFolder.READ_ONLY)
                try {
                    // UIDs were reset since the last sync; the next regular sync restarts progress.
                    val validity = inbox.uidValidity
                    if (validity != account.yahooInboxValidity) return@withStore null
                    var low = account.yahooInboxLowUid
                    if (low == 0L) {
                        val c = inbox.messageCount
                        if (c == 0) return@withStore SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
                        low = YahooUid.checkedUid(inbox.getUID(inbox.getMessage(max(1, c - INITIAL_INBOX + 1))))
                    }
                    if (low <= 1 || account.backfillCount >= BACKFILL_LIMIT) {
                        return@withStore SyncResult(emptyList(), account.copy(yahooInboxLowUid = low, backfillDone = true), initial = false)
                    }
                    val start = max(1L, low - BACKFILL_SCAN)
                    val range = inbox.getMessagesByUID(start, low - 1)
                    if (range.isNotEmpty()) inbox.fetch(range, fullFetchProfile())
                    val byUid = messagesByUid(inbox, range)
                    val take = byUid.keys.sortedDescending().take(minOf(BACKFILL_PAGE, BACKFILL_LIMIT - account.backfillCount))
                    val cache = cachedKeys(account, inbox, validity, take, known)
                    val progress = YahooUid.consumePrefix(low, take, false) { uid ->
                        parse(account, inbox, byUid.getValue(uid), Folder.INBOX, validity, uid, cache)
                    }
                    // A fully scanned empty UID range can be skipped; a failed parse cannot.
                    val newLow = if (take.isEmpty()) start else progress.cursor
                    val count = account.backfillCount + progress.values.size
                    SyncResult(
                        messages = emptyList(),
                        backfill = progress.values,
                        initial = false,
                        updatedAccount = account.copy(
                            yahooInboxLowUid = newLow,
                            backfillCount = count,
                            backfillDone = progress.complete && ((start == 1L && take.size == byUid.size) || count >= BACKFILL_LIMIT),
                        ),
                        incomplete = if (progress.complete) null else "Yahoo older mail download will retry an unreadable message",
                    )
                } finally {
                    runCatching { inbox.close(false) }
                }
            }
        }
    }

    override suspend fun canClean(account: AccountEntity, msg: MessageEntity, requireRead: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            withStore(account) { store ->
                val id = YahooUid.parse(msg.remoteId)
                if (!sameFolder(id.folder, INBOX)) return@withStore false
                val inbox = store.getFolder(id.folder) as IMAPFolder
                inbox.open(JFolder.READ_ONLY)
                try {
                    val m = requireMessage(account, inbox, msg, id)
                    canCleanMessage(m, requireRead)
                } finally {
                    inbox.close(false)
                }
            }
        }

    private fun canCleanMessage(message: Message, requireRead: Boolean): Boolean =
        YahooUid.canClean(message.isSet(Flags.Flag.FLAGGED), message.isSet(Flags.Flag.SEEN),
            message.isSet(Flags.Flag.DELETED), requireRead)

    override suspend fun cleanOne(account: AccountEntity, msg: MessageEntity, trash: Boolean, requireRead: Boolean): String? =
        moveTo(account, msg, if (trash) TRASH else ARCHIVE, cleanupRequireRead = requireRead)

    override suspend fun cleanMany(account: AccountEntity, msgs: List<MessageEntity>, trash: Boolean): Map<String, String?> =
        withContext(Dispatchers.IO) {
            val destName = if (trash) TRASH else ARCHIVE
            val result = HashMap<String, String?>()
            withStore(account) { store ->
                // Parse every identity before issuing a move; malformed/local-only IDs are not
                // server messages and must not lead to actions against another UID.
                val items = msgs.map { it to YahooUid.parse(it.remoteId) }
                for ((folderName, group) in items.groupBy { it.second.folder }) {
                    val src = store.getFolder(folderName) as IMAPFolder
                    src.open(JFolder.READ_WRITE)
                    try {
                        for (chunk in group.chunked(200)) {
                            val validated = chunk.map { (entity, id) -> Triple(entity, id, requireMessage(account, src, entity, id)) }
                            if (sameFolder(folderName, destName)) {
                                validated.forEach { (entity, id, _) -> result[entity.msgKey] = remoteId(src, src.uidValidity, id.uid) }
                                continue
                            }
                            requireSafeMove(store)
                            val dest = store.getFolder(destName) as IMAPFolder
                            if (!dest.exists()) check(dest.create(JFolder.HOLDS_MESSAGES)) { "Could not create Yahoo destination folder" }
                            // De-duplicate and sort by source UID to keep COPYUID assignments
                            // aligned with the actual messages submitted to MOVE.
                            val unique = validated.distinctBy { it.second.uid }.sortedBy { it.second.uid }
                            val moved = src.moveUIDMessages(unique.map { it.third }.toTypedArray(), dest)
                            check(moved != null && moved.size == unique.size) { "Yahoo did not return all moved message UIDs; refresh to locate them" }
                            val assignments = unique.mapIndexed { index, item ->
                                val assigned = moved[index] ?: error("Yahoo did not return a moved message UID; refresh to locate it")
                                item.second.uid to remoteId(dest, assigned.uidvalidity, assigned.uid)
                            }.toMap()
                            validated.forEach { (entity, id, _) -> result[entity.msgKey] = assignments.getValue(id.uid) }
                        }
                    } finally {
                        runCatching { if (src.isOpen) src.close(false) }
                    }
                }
            }
            result
        }

    override suspend fun archive(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, ARCHIVE)

    /** Yahoo's spam folder is "Bulk"; resolve it for the current account, never another account. */
    private fun findJunk(store: Store): String? {
        val marked = try {
            store.defaultFolder.list("*").firstOrNull { f ->
                (f as? IMAPFolder)?.attributes?.any { it.equals("\\Junk", ignoreCase = true) } == true
            }?.fullName
        } catch (_: javax.mail.MessagingException) {
            null
        }
        return marked ?: listOf("Bulk", "Bulk Mail", "Spam", "Junk").firstOrNull { store.getFolder(it).exists() }
    }

    override suspend fun notSpam(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, INBOX)

    override suspend fun spam(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, null)
    override suspend fun restore(account: AccountEntity, msg: MessageEntity): String? = moveTo(account, msg, INBOX)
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
                uids?.firstOrNull()?.let { sentRemote = remoteId(sent, it.uidvalidity, it.uid) }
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
                check(att.messageKey == msg.msgKey) { "Yahoo attachment belongs to a different message" }
                val id = YahooUid.parse(msg.remoteId)
                val f = store.getFolder(id.folder) as IMAPFolder
                f.open(JFolder.READ_ONLY)
                try {
                    val message = requireMessage(account, f, msg, id)
                    (message as? IMAPMessage)?.peek = true
                    var part: Part = message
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
                override fun messagesRemoved(e: javax.mail.event.MessageCountEvent?) = onChange()
            })
            inbox.addMessageChangedListener { onChange() }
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
