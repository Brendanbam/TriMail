package com.trimail.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.AttachmentEntity
import com.trimail.data.local.MessageEntity
import com.trimail.data.local.TriMailDatabase
import com.trimail.data.local.toDomain
import com.trimail.data.remote.Addresses
import com.trimail.data.remote.MailProvider
import com.trimail.data.remote.RawMail
import com.trimail.data.remote.gmail.GmailProvider
import com.trimail.data.remote.yahoo.YahooImapProvider
import com.trimail.domain.classify.ActionDetector
import com.trimail.domain.classify.AutoCleaner
import com.trimail.domain.classify.EmailSafety
import com.trimail.data.local.PendingActionEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderStat
import com.trimail.data.local.toEntity
import com.trimail.domain.classify.ClassifierInput
import com.trimail.domain.classify.PackageBillExtractor
import com.trimail.domain.classify.RulesEngine
import com.trimail.domain.classify.SmartCategorizer
import com.trimail.domain.classify.ShipmentStatus as ShipmentStatusReader
import com.trimail.domain.classify.UnsubscribeParser
import com.trimail.domain.model.AccountType
import com.trimail.domain.model.Attachment
import com.trimail.domain.model.Category
import com.trimail.domain.model.Draft
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.Mailbox
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.ReauthRequiredException
import com.trimail.domain.model.RuleAction
import com.trimail.domain.model.SenderRule
import com.trimail.domain.model.SyncSummary
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.domain.util.HtmlText
import com.trimail.sync.SyncScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MailRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: TriMailDatabase,
    private val gmail: GmailProvider,
    private val yahoo: YahooImapProvider,
    private val settings: SettingsRepository,
    private val scheduler: SyncScheduler,
    private val http: OkHttpClient,
) : MailRepository {

    private val messages = db.messageDao()
    private val attachments = db.attachmentDao()
    private val accounts = db.accountDao()
    private val rules = db.ruleDao()
    private val pending = db.pendingActionDao()

    private companion object {
        /** Keep any single stored email well under SQLite's 2 MB cursor window. */
        const val MAX_HTML_CHARS = 600_000
        const val MAX_TEXT_CHARS = 200_000
        const val MAX_ATTEMPTS = 10
        const val A_READ = "READ"
        const val A_UNREAD = "UNREAD"
        const val A_ARCHIVE = "ARCHIVE"
        const val A_TRASH = "TRASH"
        const val A_SPAM = "SPAM"
        const val A_NOT_SPAM = "NOT_SPAM"
    }

    /** Re-evaluates time windows (Needs Reply / Waiting On) every 15 minutes while observed. */
    private val ticker = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(15 * 60_000L)
        }
    }

    private fun provider(a: AccountEntity): MailProvider =
        if (a.type == AccountType.GMAIL.name) gmail else yahoo

    private fun Flow<List<MessageEntity>>.domain() = map { list -> list.map { it.toDomain() } }

    private val dayMs = 24L * 60 * 60 * 1000

    // ------------------------------------------------------------------ observe

    override fun observeMailbox(box: Mailbox, accountId: String?, category: Category?): Flow<List<EmailMessage>> = when (box) {
        Mailbox.INBOX -> messages.observeFolder(Folder.INBOX.name, accountId, category?.name).domain()
        Mailbox.SENT -> messages.observeFolder(Folder.SENT.name, accountId, null).domain()
        Mailbox.ARCHIVE -> messages.observeFolder(Folder.ARCHIVE.name, accountId, category?.name).domain()
        Mailbox.TRASH -> messages.observeFolder(Folder.TRASH.name, accountId, null).domain()
        Mailbox.SPAM -> messages.observeFolder(Folder.SPAM.name, accountId, null).domain()
        Mailbox.SNOOZED -> messages.observeSnoozed(accountId).domain()
        Mailbox.PINNED -> messages.observePinned(accountId).domain()
        Mailbox.NEEDS_REPLY -> ticker.flatMapLatest { now -> messages.observeNeedsReply(accountId, now - 30 * dayMs) }.domain()
        Mailbox.WAITING_ON -> combine(settings.settings, ticker) { s, now -> s.waitingOnDays to now }.flatMapLatest { (days, now) ->
            messages.observeWaitingOn(accountId, now - days * dayMs, now - 45 * dayMs)
        }.domain()
    }

    override fun search(query: String, accountId: String?): Flow<List<EmailMessage>> {
        // Prefix-match every term: "amaz ord" -> amaz* ord*
        val fts = query.trim().split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}@._-]"), "") }
            .filter { it.isNotBlank() }
            .joinToString(" ") { "$it*" }
        return messages.search(fts.ifBlank { "\"\"" }, accountId).domain()
    }

    override fun observeThread(threadKey: String) = messages.observeThread(threadKey).domain()
    override fun observeMessage(key: String) = messages.observeByKey(key).map { it?.toDomain() }
    override fun observeThreadAttachments(threadKey: String): Flow<List<Attachment>> =
        attachments.observeForThread(threadKey).map { l -> l.map { it.toDomain() } }

    override fun observeUnreadCounts(): Flow<Map<String, Int>> =
        messages.observeUnreadCounts().map { l -> l.associate { it.accountId to it.count } }

    /** Cheap COUNT queries — the Triage Radar never loads message rows. */
    override fun observeMailboxCounts(): Flow<Map<Mailbox, Int>> = combine(
        messages.countInboxThreads(),
        ticker.flatMapLatest { now -> messages.countNeedsReply(now - 30 * dayMs) },
        combine(settings.settings, ticker) { s, now -> s.waitingOnDays to now }
            .flatMapLatest { (days, now) -> messages.countWaitingOn(now - days * dayMs, now - 45 * dayMs) },
        messages.countSnoozed(),
        messages.countPinned(),
    ) { inbox, reply, waiting, snoozed, pinned ->
        mapOf(
            Mailbox.INBOX to inbox, Mailbox.NEEDS_REPLY to reply, Mailbox.WAITING_ON to waiting,
            Mailbox.SNOOZED to snoozed, Mailbox.PINNED to pinned,
        )
    }

    override fun observePendingActions(): Flow<Int> = pending.observeCount()

    override fun observePackages() = messages.observePackages().domain()
    override fun observeBills() = messages.observeBills().domain()
    override suspend fun getMessage(key: String) = messages.getByKey(key)?.toDomain()

    // ------------------------------------------------------------------ sync

    override suspend fun syncAll(): SyncSummary {
        val ruleList = rules.enabled().map { it.toDomain() }
        // All accounts at once: Gmail 1, Gmail 2 and Yahoo don't wait on each other.
        val errors = coroutineScope {
            accounts.getAll().map { account ->
                async {
                    try {
                        syncOne(account, ruleList)
                        null
                    } catch (e: ReauthRequiredException) {
                        accounts.setStatus(account.id, true, e.message)
                        "${account.label}: sign-in needed"
                    } catch (e: Exception) {
                        accounts.setStatus(account.id, false, e.message?.take(200))
                        "${account.label}: ${e.message?.take(120) ?: e.javaClass.simpleName}"
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val pending = messages.pendingNotifications()
        if (pending.isNotEmpty()) messages.markNotified(pending.map { it.msgKey })
        // Notifications look for sign-in codes, so give them full bodies (only the newest few are shown).
        val newest = pending.sortedByDescending { it.dateMillis }
        val full = newest.take(30).map { it.msgKey }.let { keys -> messages.getFullByKeys(keys).associateBy { it.msgKey } }
        return SyncSummary(newest.map { (full[it.msgKey] ?: it).toDomain() }, errors)
    }

    private suspend fun syncOne(account: AccountEntity, ruleList: List<SenderRule>) {
        val p = provider(account)
        val result = p.sync(account) { ids ->
            ids.chunked(500).flatMapTo(HashSet()) { messages.existingRemoteIds(account.id, it) }
        }
        val remoteArchive = mutableListOf<MessageEntity>()
        val remoteRead = mutableListOf<MessageEntity>()
        val remoteSpam = mutableListOf<MessageEntity>()

        db.withTransaction {
            for (raw in result.messages) {
                val st = store(raw, notified = result.initial, ruleList)
                if (st.isNew && !result.initial) {
                    if (st.spam) remoteSpam += st.entity
                    else if (st.archive) remoteArchive += st.entity
                    if (st.read && !st.spam) remoteRead += st.entity
                }
            }
            // Chunked: SQLite caps how many values one IN (...) may hold.
            result.deletedRemoteIds.chunked(500).forEach { messages.deleteByRemoteIds(account.id, it) }
            result.readStates.forEach { (rid, read) -> messages.setReadByRemoteId(account.id, rid, read) }
            result.folderMoves.forEach { (rid, move) ->
                when (move) {
                    com.trimail.data.remote.FolderMove.TO_INBOX -> messages.moveByRemoteId(account.id, rid, Folder.INBOX.name, null)
                    com.trimail.data.remote.FolderMove.ARCHIVE_IF_INBOX -> messages.moveByRemoteId(account.id, rid, Folder.ARCHIVE.name, Folder.INBOX.name)
                    com.trimail.data.remote.FolderMove.TO_TRASH -> messages.moveByRemoteId(account.id, rid, Folder.TRASH.name, null)
                    com.trimail.data.remote.FolderMove.TO_SPAM -> messages.moveByRemoteId(account.id, rid, Folder.SPAM.name, null)
                }
            }
            val present = result.inboxPresent
            val since = result.inboxWindowSince
            if (present != null && since != null) {
                val gone = messages.yahooInboxRemoteIdsSince(account.id, since).filter { it !in present }
                gone.chunked(500).forEach { messages.archiveByRemoteIds(account.id, it) }
            }
            val u = result.updatedAccount
            accounts.updateSyncState(
                u.id, u.gmailHistoryId, u.yahooInboxLastUid, u.yahooInboxValidity,
                u.yahooSentLastUid, u.yahooSentValidity, System.currentTimeMillis(),
            )
            if (result.resetBackfill) accounts.updateBackfill(u.id, u.gmailBackfillToken, u.yahooInboxLowUid, u.backfillCount, u.backfillDone)
        }
        // Rule side-effects that must reach the server (queued for retry if they fail).
        remoteRead.forEach { remote(account, it, A_READ) }
        remoteArchive.forEach { remote(account, it, A_ARCHIVE) }
        remoteSpam.forEach { remote(account, it, A_SPAM) }
        // Partial sync: everything downloaded so far is saved; report why the rest is pending.
        result.incomplete?.let { throw java.io.IOException(it) }
    }

    override suspend fun backfillAll(): Int {
        val ruleList = rules.enabled().map { it.toDomain() }
        var added = 0
        for (account in accounts.getAll()) {
            if (account.backfillDone || account.needsReauth) continue
            val r = runCatching { provider(account).backfill(account) }.getOrNull() ?: continue
            db.withTransaction {
                // Older mail is stored quietly: never notified, rules applied locally only.
                for (raw in r.backfill) store(raw, notified = true, ruleList)
                val u = r.updatedAccount
                accounts.updateBackfill(u.id, u.gmailBackfillToken, u.yahooInboxLowUid, u.backfillCount, u.backfillDone)
            }
            added += r.backfill.size
        }
        return added
    }

    private data class Stored(val entity: MessageEntity, val isNew: Boolean, val archive: Boolean, val read: Boolean, val spam: Boolean)

    private suspend fun store(raw: RawMail, notified: Boolean, ruleList: List<SenderRule>): Stored {
        val r = applyRules(classify(raw).copy(notified = notified), ruleList)
        val entity = r.entity
        val isNew = messages.upsertMerging(entity)
        attachments.insertIfMissing(raw.key, raw.attachments.map {
            AttachmentEntity(messageKey = raw.key, filename = it.filename, mimeType = it.mimeType, size = it.size, remotePartId = it.remotePartId)
        })
        return Stored(entity, isNew, r.archive, r.read, r.spam)
    }

    // ------------------------------------------------------------------ server actions + retry queue

    /** Superseding pairs: a newer action replaces queued older ones for the same message. */
    private fun supersedes(action: String) = when (action) {
        A_READ, A_UNREAD -> listOf(A_READ, A_UNREAD)
        else -> listOf(A_ARCHIVE, A_TRASH, A_SPAM, A_NOT_SPAM)
    }

    private suspend fun perform(a: AccountEntity, m: MessageEntity, action: String) {
        val p = provider(a)
        when (action) {
            A_READ -> p.setRead(a, m, true)
            A_UNREAD -> p.setRead(a, m, false)
            A_ARCHIVE -> p.archive(a, m)?.let { messages.setFolderAndRemote(m.msgKey, Folder.ARCHIVE.name, it) }
            A_TRASH -> p.trash(a, m)?.let { messages.setFolderAndRemote(m.msgKey, Folder.TRASH.name, it) }
            A_SPAM -> p.spam(a, m)?.let { messages.setFolderAndRemote(m.msgKey, Folder.SPAM.name, it) }
            A_NOT_SPAM -> p.notSpam(a, m)?.let { messages.setFolderAndRemote(m.msgKey, Folder.INBOX.name, it) }
        }
    }

    /** Pushes a change to Gmail/Yahoo; if that fails (offline, rate-limited, expired sign-in) it's queued and retried. */
    private suspend fun remote(a: AccountEntity, m: MessageEntity, action: String) {
        try {
            perform(a, m, action)
        } catch (e: Exception) {
            enqueue(a.id, m.msgKey, action)
        }
    }

    private suspend fun enqueue(accountId: String, msgKey: String, action: String) {
        pending.deleteFor(msgKey, supersedes(action))
        pending.insert(PendingActionEntity(accountId = accountId, msgKey = msgKey, action = action, createdAt = System.currentTimeMillis()))
        scheduler.scheduleRetry() // network-constrained, so it runs as soon as you're back online
    }

    override suspend fun replayPending(): Int {
        var done = 0
        val accountMap = accounts.getAll().associateBy { it.id }
        for (item in pending.all()) {
            val account = accountMap[item.accountId]
            val m = messages.getByKeys(listOf(item.msgKey)).firstOrNull()
            if (account == null || m == null) { pending.delete(item.id); continue }
            try {
                perform(account, m, item.action)
                pending.delete(item.id)
                done++
            } catch (e: Exception) {
                if (item.attempts + 1 >= MAX_ATTEMPTS) pending.delete(item.id) else pending.bump(item.id)
            }
        }
        return done
    }

    /** Runs the on-device categorizer + extractors and builds the cached row. */
    private fun classify(raw: RawMail): MessageEntity {
        val text = raw.bodyText.ifBlank { raw.bodyHtml?.let { HtmlText.toPlain(it) }.orEmpty() }
        val tracking = if (raw.isOutgoing) emptyList() else PackageBillExtractor.tracking(raw.subject, text)
        val category = if (raw.isOutgoing) Category.PRIMARY else SmartCategorizer.classify(
            ClassifierInput(
                fromEmail = raw.fromEmail, fromName = raw.fromName, subject = raw.subject, body = text,
                hasListUnsubscribe = raw.listUnsubscribe != null, isBulk = raw.isBulk,
                providerHint = raw.providerHint, hasTrackingNumber = tracking.isNotEmpty(),
            )
        )
        val needsReply = !raw.isOutgoing && ActionDetector.needsReply(raw.subject, text, raw.fromEmail, category, raw.isBulk || raw.listUnsubscribe != null)
        val isBill = category == Category.BILLS
        return MessageEntity(
            msgKey = raw.key, accountId = raw.accountId, remoteId = raw.remoteId, remoteThreadId = raw.remoteThreadId,
            threadKey = raw.threadKey, folder = raw.folder.name, fromName = raw.fromName, fromEmail = raw.fromEmail,
            toList = raw.to.joinToString(", "), ccList = raw.cc.joinToString(", "), subject = raw.subject,
            snippet = HtmlText.snippet(ActionDetector.latestContent(text).ifBlank { text }),
            bodyText = text.take(MAX_TEXT_CHARS),
            bodyHtml = raw.bodyHtml?.let {
                if (it.length <= MAX_HTML_CHARS) it
                else it.take(MAX_HTML_CHARS) + "<p style=\"color:#888\"><i>This very large email was shortened on this device.</i></p>"
            },
            dateMillis = raw.dateMillis, isRead = raw.isRead,
            isStarred = raw.isStarred, isOutgoing = raw.isOutgoing, hasAttachments = raw.attachments.isNotEmpty(),
            attachmentNames = raw.attachments.joinToString(" ") { it.filename }, category = category.name,
            needsReply = needsReply, isBulk = raw.isBulk, listUnsubscribe = raw.listUnsubscribe,
            listUnsubscribePost = raw.listUnsubscribePost, messageIdHeader = raw.messageId, inReplyTo = raw.inReplyTo,
            referencesHeader = raw.references,
            tracking = PackageBillExtractor.encodeTracking(tracking),
            billDueDate = if (isBill) PackageBillExtractor.dueDate(raw.subject, text) else null,
            billAmount = if (isBill) PackageBillExtractor.amount(raw.subject, text) else null,
            calendar = raw.calendar?.take(50_000),
        )
    }

    /** Returns (updated entity, needs remote archive, needs remote mark-read). */
    private data class RuleResult(val entity: MessageEntity, val archive: Boolean, val read: Boolean, val spam: Boolean)

    private fun applyRules(m: MessageEntity, ruleList: List<SenderRule>): RuleResult {
        if (m.isOutgoing) return RuleResult(m, false, false, false)
        var e = m
        var archive = false
        var read = false
        var spam = false
        for (r in ruleList.filter { RulesEngine.matches(it, m.fromEmail) }) {
            when (r.action) {
                RuleAction.LABEL -> r.label?.takeIf { it.isNotBlank() }?.let { lbl ->
                    e = e.copy(labels = (e.labels.split(',') + lbl).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","))
                }
                RuleAction.ARCHIVE -> if (e.folder == Folder.INBOX.name) { e = e.copy(folder = Folder.ARCHIVE.name); archive = true }
                RuleAction.MUTE -> { e = e.copy(muted = true, isRead = true, notified = true, needsReply = false); read = true }
                RuleAction.PIN -> e = e.copy(pinned = true)
                // Blocked sender: straight to spam, never notified.
                RuleAction.BLOCK -> if (e.folder == Folder.INBOX.name || e.folder == Folder.ARCHIVE.name) {
                    e = e.copy(folder = Folder.SPAM.name, isRead = true, notified = true, needsReply = false, pinned = false)
                    spam = true
                }
            }
        }
        if (spam) archive = false
        return RuleResult(e, archive, read, spam)
    }

    override suspend fun applyRulesToExisting(): Int {
        val ruleList = rules.enabled().map { it.toDomain() }
        if (ruleList.isEmpty()) return 0
        var changed = 0
        val all = messages.recentIncoming()
        val accountMap = accounts.getAll().associateBy { it.id }
        for (m in all) {
            val rr = applyRules(m, ruleList)
            val e = rr.entity; val archive = rr.archive; val read = rr.read
            if (e != m) {
                // Light rows have no bodies, so write only the rule-controlled fields.
                messages.applyRuleResult(e.msgKey, e.labels, e.folder, e.muted, e.isRead, e.notified, e.needsReply, e.pinned)
                changed++
                val acct = accountMap[m.accountId] ?: continue
                if (rr.spam) { remote(acct, m, A_SPAM); continue }
                if (read && !m.isRead) remote(acct, m, A_READ)
                if (archive) remote(acct, m, A_ARCHIVE)
            }
        }
        return changed
    }

    // ------------------------------------------------------------------ actions

    private suspend fun withAccount(key: String, block: suspend (AccountEntity, MessageEntity, MailProvider) -> Unit) {
        val m = messages.getByKey(key) ?: return
        val a = accounts.get(m.accountId) ?: return
        block(a, m, provider(a))
    }

    override suspend fun setRead(key: String, read: Boolean) = withAccount(key) { a, m, p ->
        if (m.isRead == read) return@withAccount
        messages.setRead(key, read)
        remote(a, m, if (read) A_READ else A_UNREAD)
    }

    override suspend fun refreshPackageStatuses(): Int = withContext(Dispatchers.IO) {
        val stale = messages.trackedRows().filter { r -> PackageBillExtractor.decodeTracking(r.tracking).any { it.status == null } }
        var n = 0
        stale.map { it.msgKey }.chunked(40).forEach { keys ->
            val full = messages.getFullByKeys(keys)
            db.withTransaction {
                for (m in full) {
                    val text = m.bodyText.ifBlank { m.bodyHtml?.let { HtmlText.toPlain(it) }.orEmpty() }
                    val fresh = PackageBillExtractor.tracking(m.subject, text)
                    // Keep the numbers we had; just add what the email says about them.
                    val old = PackageBillExtractor.decodeTracking(m.tracking)
                    val merged = old.map { o ->
                        fresh.firstOrNull { it.number == o.number }
                            ?: o.copy(status = ShipmentStatusReader.read(m.subject, text).status)
                    }
                    messages.setTracking(m.msgKey, PackageBillExtractor.encodeTracking(merged))
                    n++
                }
            }
        }
        n
    }

    override suspend fun markThreadRead(key: String) = withAccount(key) { a, m, _ ->
        val unread = messages.threadMembers(m.threadKey).filter { !it.isRead && it.accountId == a.id }
        if (unread.isEmpty()) return@withAccount
        db.withTransaction { unread.forEach { messages.setRead(it.msgKey, true) } }
        unread.forEach { remote(a, it, A_READ) }
    }

    /**
     * Archive/trash act on the whole conversation (like Gmail), otherwise the conversation
     * would pop straight back into the inbox showing its previous message.
     */
    private suspend fun moveConversation(key: String, target: Folder, action: String, include: (MessageEntity) -> Boolean) =
        withAccount(key) { a, m, _ ->
            val members = (messages.threadMembers(m.threadKey).filter { it.accountId == a.id && include(it) } + m).distinctBy { it.msgKey }
            db.withTransaction {
                members.forEach {
                    messages.setFolder(it.msgKey, target.name)
                    messages.setSnooze(it.msgKey, null)
                }
            }
            members.filter { it.snoozedUntil != null }.forEach { scheduler.cancelSnooze(it.msgKey) }
            members.forEach { remote(a, it, action) }
        }

    override suspend fun archive(key: String) =
        moveConversation(key, Folder.ARCHIVE, A_ARCHIVE) { it.folder == Folder.INBOX.name }

    override suspend fun trash(key: String) =
        moveConversation(key, Folder.TRASH, A_TRASH) { it.folder != Folder.TRASH.name }

    override suspend fun reportSpam(key: String) =
        moveConversation(key, Folder.SPAM, A_SPAM) { !it.isOutgoing && it.folder != Folder.SPAM.name && it.folder != Folder.TRASH.name }

    override suspend fun suggestContacts(query: String): List<com.trimail.domain.model.Contact> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        if (q.length < 2) return@withContext emptyList()
        val like = "%" + q.replace("%", "").replace("_", "") + "%"
        val mine = accounts.getAll().map { it.email.lowercase() }.toSet()
        val score = HashMap<String, Pair<String, Int>>() // email -> (best name, score)
        fun add(name: String, email: String, points: Int) {
            val e = email.trim().lowercase()
            if (e.isBlank() || '@' !in e || e in mine) return
            if (!(e.contains(q) || name.lowercase().contains(q))) return
            if (Regex("no-?reply|donotreply|mailer-daemon|bounce").containsMatchIn(e)) return
            val old = score[e]
            score[e] = (if (old == null || old.first.isBlank()) name.trim() else old.first) to ((old?.second ?: 0) + points)
        }
        // People you've written to count most.
        messages.sentRecipients(like).forEach { r ->
            (Addresses.parse(r.toList) + Addresses.parse(r.ccList)).forEach { add(it.name, it.email, 3) }
        }
        messages.senders(like).forEach { add(it.fromName, it.fromEmail, it.n) }
        score.entries.sortedByDescending { it.value.second }.take(6)
            .map { com.trimail.domain.model.Contact(it.value.first, it.key) }
    }

    override suspend fun rsvp(key: String, answer: com.trimail.domain.util.CalendarInvite.Companion.Rsvp) {
        val m = messages.getByKey(key) ?: error("Message not found")
        val invite = com.trimail.domain.util.CalendarInvite.parse(m.calendar) ?: error("No invite in this email")
        val organizer = invite.organizerEmail ?: error("This invite has no organizer to reply to")
        val account = accounts.get(m.accountId) ?: error("Account not found")
        val name = account.displayName.ifBlank { account.email }
        val text = "$name has ${answer.verb.lowercase()} this invitation: ${invite.summary}"
        send(
            Draft(
                fromAccountId = account.id, to = listOf(organizer), cc = emptyList(), bcc = emptyList(),
                subject = "${answer.verb}: ${invite.summary}", bodyText = text, bodyHtml = HtmlText.escape(text),
                inReplyToKey = key,
                calendarReply = com.trimail.domain.util.CalendarInvite.reply(invite, account.email, name, answer),
            )
        )
    }

    override suspend fun notSpam(key: String) {
        val m = messages.getByKey(key) ?: return
        moveConversation(key, Folder.INBOX, A_NOT_SPAM) { it.folder == Folder.SPAM.name }
        // Rescuing someone you'd blocked also unblocks them.
        rules.enabled().map { it.toDomain() }
            .filter { it.action == RuleAction.BLOCK && it.match == RuleMatch.SENDER && it.pattern.equals(m.fromEmail, true) }
            .forEach { rules.delete(it.id) }
    }

    override suspend fun blockSender(key: String): String? {
        val m = messages.getByKey(key) ?: return null
        val email = m.fromEmail.trim()
        if (email.isBlank() || m.isOutgoing) return null
        val existing = rules.enabled().map { it.toDomain() }
            .any { it.match == RuleMatch.SENDER && it.action == RuleAction.BLOCK && it.pattern.equals(email, true) }
        if (!existing) rules.upsert(SenderRule(match = RuleMatch.SENDER, pattern = email, action = RuleAction.BLOCK).toEntity())
        reportSpam(key)
        // Everything else already in your inbox from them goes too.
        messages.inboxFromSender(email).forEach { runCatching { reportSpam(it.msgKey) } }
        return email
    }

    override suspend fun move(key: String, target: MoveTarget) = when (target) {
        is MoveTarget.ToCategory -> messages.setCategory(key, target.category.name)
        MoveTarget.ToArchive -> archive(key)
        MoveTarget.ToTrash -> trash(key)
        MoveTarget.ToSpam -> reportSpam(key)
    }

    override suspend fun snooze(key: String, until: Long) {
        messages.setSnooze(key, until)
        scheduler.scheduleSnooze(key, until)
    }

    override suspend fun unsnooze(key: String) {
        messages.setSnooze(key, null)
        setRead(key, false) // also marks it unread on Gmail/Yahoo so the next sync doesn't flip it back
        scheduler.cancelSnooze(key)
    }

    override suspend fun setPinned(key: String, pinned: Boolean) = messages.setPinned(key, pinned)
    override suspend fun dismissFollowUp(key: String) = messages.dismissFollowUp(key)

    override suspend fun unsubscribe(key: String): UnsubscribeOutcome {
        val m = messages.getByKey(key) ?: return UnsubscribeOutcome.Failed("Message not found")
        // Unsubscribing from a scam just confirms your address is live.
        EmailSafety.suspiciousReason(m.fromName, m.fromEmail, m.subject, m.bodyText, m.bodyHtml, m.listUnsubscribe != null)?.let {
            return UnsubscribeOutcome.Failed("Not unsubscribing — this email looks suspicious, and unsubscribing would confirm your address. Delete it instead.")
        }
        val opts = UnsubscribeParser.parse(m.listUnsubscribe, m.listUnsubscribePost)
            ?: return UnsubscribeOutcome.Failed("This sender didn't include an unsubscribe link")
        if (opts.oneClick && opts.url != null) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    http.newCall(
                        Request.Builder().url(opts.url).post(FormBody.Builder().add("List-Unsubscribe", "One-Click").build()).build()
                    ).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }
            if (ok) return UnsubscribeOutcome.Done("Unsubscribed (one-click)")
        }
        if (opts.mailto != null) {
            return runCatching {
                send(
                    Draft(
                        fromAccountId = m.accountId, to = listOf(opts.mailto), cc = emptyList(), bcc = emptyList(),
                        subject = opts.mailtoSubject ?: "unsubscribe", bodyText = "unsubscribe", bodyHtml = "unsubscribe",
                    )
                )
                UnsubscribeOutcome.Done("Unsubscribe email sent to ${opts.mailto}")
            }.getOrElse { UnsubscribeOutcome.Failed(it.message ?: "Couldn't send unsubscribe email") }
        }
        return opts.url?.let { UnsubscribeOutcome.OpenUrl(it) } ?: UnsubscribeOutcome.Failed("No usable unsubscribe method")
    }

    override suspend fun send(draft: Draft) {
        val account = accounts.get(draft.fromAccountId) ?: error("Pick an account to send from")
        val original = draft.inReplyToKey?.let { messages.getByKey(it) }
        val sent = provider(account).send(account, draft, original)
        messages.upsertMerging(classify(sent).copy(notified = true))
    }

    override suspend fun quickReply(key: String, text: String) {
        val m = messages.getByKey(key) ?: return
        val to = Addresses.parse(m.fromEmail).map { it.email }.ifEmpty { listOf(m.fromEmail) }
        val subject = if (m.subject.startsWith("re:", ignoreCase = true)) m.subject else "Re: ${m.subject}"
        send(
            Draft(
                fromAccountId = m.accountId, to = to, cc = emptyList(), bcc = emptyList(), subject = subject,
                bodyText = text, bodyHtml = HtmlText.escape(text).replace("\n", "<br>"), inReplyToKey = key,
            )
        )
        messages.setRead(key, true)
    }

    // ------------------------------------------------------------------ auto-clean

    override suspend fun planAutoClean(settings: AutoCleanSettings): CleanPlan {
        val minDays = AutoCleaner.minDays(settings) ?: return CleanPlan(emptyList())
        val now = System.currentTimeMillis()
        val candidates = messages.cleanCandidates(now - minDays * dayMs).map { it.toDomain() }
        return AutoCleaner.plan(candidates, settings, now)
    }

    override suspend fun executeAutoClean(plan: CleanPlan): Int {
        if (plan.items.isEmpty()) return 0
        val accountMap = accounts.getAll().associateBy { it.id }
        var done = 0
        plan.items.groupBy { it.accountId to it.action }.forEach { (group, items) ->
            val (accountId, action) = group
            val account = accountMap[accountId] ?: return@forEach
            val trash = action == CleanAction.TRASH
            val folder = if (trash) Folder.TRASH.name else Folder.ARCHIVE.name
            val entities = items.map { it.key }.chunked(500).flatMap { messages.getByKeys(it) }
            // Local first so the inbox updates instantly, then push to the server in bulk.
            db.withTransaction { entities.forEach { messages.setFolder(it.msgKey, folder) } }
            done += entities.size
            try {
                val moved = provider(account).cleanMany(account, entities, trash)
                moved.forEach { (key, rid) -> if (rid != null) messages.setFolderAndRemote(key, folder, rid) }
            } catch (e: Exception) {
                // Whole batch failed (offline, rate limit): queue each message for retry.
                entities.forEach { enqueue(account.id, it.msgKey, if (trash) A_TRASH else A_ARCHIVE) }
            }
        }
        return done
    }

    override fun observeNeverOpenedSenders(): Flow<List<SenderStat>> =
        messages.observeNeverOpenedSenders(System.currentTimeMillis() - 90 * dayMs).map { rows ->
            rows.map { SenderStat(it.fromEmail, it.fromName.orEmpty(), it.total, it.unread, it.unsubKey) }
        }

    override suspend fun autoArchiveSender(email: String): Int {
        val existing = rules.enabled().map { it.toDomain() }
            .any { it.match == RuleMatch.SENDER && it.action == RuleAction.ARCHIVE && it.pattern.equals(email, true) }
        if (!existing) rules.upsert(SenderRule(match = RuleMatch.SENDER, pattern = email, action = RuleAction.ARCHIVE).toEntity())
        val inbox = messages.inboxFromSender(email)
        return executeAutoClean(CleanPlan(inbox.map {
            com.trimail.domain.model.CleanItem(it.msgKey, it.accountId, Category.valueOf(it.category), CleanAction.ARCHIVE)
        }))
    }

    override suspend fun downloadAttachment(attachmentId: Long): File {
        val att = attachments.get(attachmentId) ?: error("Attachment not found")
        att.localPath?.let { File(it) }?.takeIf { it.exists() }?.let { return it }
        val m = messages.getByKey(att.messageKey) ?: error("Message not found")
        val a = accounts.get(m.accountId) ?: error("Account not found")
        val bytes = provider(a).downloadAttachment(a, m, att)
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "attachments").apply { mkdirs() }
            val safe = att.filename.replace(Regex("[^\\w.\\- ]"), "_").ifBlank { "attachment" }
            val file = File(dir, "${att.id}_$safe")
            file.writeBytes(bytes)
            attachments.setLocalPath(att.id, file.absolutePath)
            file
        }
    }
}
