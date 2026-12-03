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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import com.trimail.data.remote.KnownIds
import okhttp3.Dns
import java.net.UnknownHostException
import okhttp3.ConnectionPool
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
    private val stateLock: MailStateLock,
) : MailRepository {

    private val messages = db.messageDao()
    private val attachments = db.attachmentDao()
    private val accounts = db.accountDao()
    private val rules = db.ruleDao()
    private val pending = db.pendingActionDao()
    private val cleanHistory = db.cleanHistoryDao()

    private companion object {
        /** Keep any single stored email well under SQLite's 2 MB cursor window. */
        const val MAX_HTML_CHARS = 350_000
        const val MAX_TEXT_CHARS = 120_000
        const val MAX_ATTEMPTS = 10
        const val A_READ = "READ"
        const val A_UNREAD = "UNREAD"
        const val A_ARCHIVE = "ARCHIVE"
        const val A_TRASH = "TRASH"
        const val A_SPAM = "SPAM"
        const val A_NOT_SPAM = "NOT_SPAM"
        const val A_RESTORE = "RESTORE"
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
        Mailbox.IMPORTANT -> messages.observeImportant(accountId).domain()
        Mailbox.NEEDS_REPLY -> ticker.flatMapLatest { now -> messages.observeNeedsReply(accountId, 0L) }.domain()
        Mailbox.WAITING_ON -> combine(settings.settings, ticker) { s, now -> s.waitingOnDays to now }.flatMapLatest { (days, now) ->
            messages.observeWaitingOn(accountId, now - days * dayMs, 0L)
        }.domain()
    }

    override fun search(query: String, accountId: String?): Flow<List<EmailMessage>> {
        // Prefix-match every term: "amaz ord" -> amaz* ord*
        val fts = Regex("[\\p{L}\\p{N}]+").findAll(query.take(1000))
            .take(30).joinToString(" ") { "\"${it.value}*\"" }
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
        ticker.flatMapLatest { now -> messages.countNeedsReply(0L) },
        combine(settings.settings, ticker) { s, now -> s.waitingOnDays to now }
            .flatMapLatest { (days, now) -> messages.countWaitingOn(now - days * dayMs, 0L) },
        messages.countSnoozed(),
        messages.countPinned(),
    ) { inbox, reply, waiting, snoozed, pinned ->
        mapOf(
            Mailbox.INBOX to inbox, Mailbox.NEEDS_REPLY to reply, Mailbox.WAITING_ON to waiting,
            Mailbox.SNOOZED to snoozed, Mailbox.PINNED to pinned,
        )
    }.combine(messages.countImportant()) { counts, important -> counts + (Mailbox.IMPORTANT to important) }

    override fun observePendingActions(): Flow<Int> = pending.observeCount()
    override fun observeFailedActions(): Flow<Int> = pending.observeFailedCount()
    override suspend fun retryFailedActions() = stateLock.mutex.withLock {
        pending.retryFailed()
        scheduler.syncNow()
    }

    override suspend fun discardFailedActions() = stateLock.mutex.withLock {
        db.withTransaction {
            val affected = pending.all().filter { it.attempts >= MAX_ATTEMPTS }.map { it.accountId }.distinct()
            pending.discardFailed()
            affected.forEach { accounts.resetSyncCursor(it) }
        }
        scheduler.syncNow()
    }

    override fun observePackages() = messages.observePackages().domain()
    override fun observeBills() = messages.observeBills().domain()
    override suspend fun getMessage(key: String) = messages.getByKey(key)?.toDomain()

    // ------------------------------------------------------------------ sync

    override suspend fun syncAll(): SyncSummary = stateLock.mutex.withLock {
        val ruleList = rules.enabled().map { it.toDomain() }
        // All accounts at once: Gmail 1, Gmail 2 and Yahoo don't wait on each other.
        val errors = coroutineScope {
            accounts.getAll().map { account ->
                async {
                    try {
                        syncOne(account, ruleList)
                        null
                    } catch (e: CancellationException) { throw e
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
        pending.map { it.msgKey }.chunked(500).forEach { messages.markNotified(it) }
        // Notifications look for sign-in codes, so give them full bodies (only the newest few are shown).
        val newest = pending.sortedByDescending { it.dateMillis }
        val full = newest.take(30).map { it.msgKey }.let { keys -> messages.getFullByKeys(keys).associateBy { it.msgKey } }
        SyncSummary(newest.map { (full[it.msgKey] ?: it).toDomain() }, errors)
    }

    private fun knownIds(account: AccountEntity): KnownIds = object : KnownIds {
            override suspend fun of(remoteIds: List<String>) =
                remoteIds.chunked(500).flatMapTo(HashSet()) { messages.existingRemoteIds(account.id, it) }
            override suspend fun all() = messages.allRemoteIds(account.id)
            override suspend fun messageKeys(keys: List<String>) =
                keys.chunked(500).flatMapTo(HashSet()) { messages.knownKeys(account.id, it) }
            override suspend fun remoteIdsForKeys(keys: List<String>) =
                keys.chunked(500).flatMap { messages.getByKeys(it) }
                    .filter { it.accountId == account.id }.associate { it.msgKey to it.remoteId }
            override suspend fun keysForRemoteIds(ids: List<String>) =
                ids.chunked(500).flatMap { messages.keysForRemoteIds(account.id, it) }
                    .groupBy { it.remoteId }.filterValues { it.size == 1 }
                    .mapValues { it.value.single().msgKey }
    }

    private suspend fun syncOne(account: AccountEntity, ruleList: List<SenderRule>) {
        val result = provider(account).sync(account, knownIds(account))
        val remoteArchive = mutableListOf<MessageEntity>()
        val remoteRead = mutableListOf<MessageEntity>()
        val remoteSpam = mutableListOf<MessageEntity>()

        db.withTransaction {
            if (account.type == AccountType.YAHOO.name) {
                if (account.yahooInboxValidity > 0L && account.yahooInboxValidity != result.updatedAccount.yahooInboxValidity)
                    messages.quarantineYahooFolder(account.id, "Inbox|")
                if (account.yahooSentValidity > 0L && account.yahooSentValidity != result.updatedAccount.yahooSentValidity)
                    messages.quarantineYahooFolder(account.id, "Sent|")
            }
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
            result.starStates.forEach { (rid, starred) -> messages.setStarredByRemoteId(account.id, rid, starred) }
            result.folderMoves.forEach { (rid, move) ->
                when (move) {
                    com.trimail.data.remote.FolderMove.TO_INBOX -> messages.moveByRemoteId(account.id, rid, Folder.INBOX.name, null)
                    com.trimail.data.remote.FolderMove.ARCHIVE_IF_INBOX -> messages.moveByRemoteId(account.id, rid, Folder.ARCHIVE.name, Folder.INBOX.name)
                    com.trimail.data.remote.FolderMove.TO_TRASH -> messages.moveByRemoteId(account.id, rid, Folder.TRASH.name, null)
                    com.trimail.data.remote.FolderMove.TO_SPAM -> messages.moveByRemoteId(account.id, rid, Folder.SPAM.name, null)
                    com.trimail.data.remote.FolderMove.TO_SENT -> messages.moveByRemoteId(account.id, rid, Folder.SENT.name, null)
                    com.trimail.data.remote.FolderMove.TO_ARCHIVE -> messages.moveByRemoteId(account.id, rid, Folder.ARCHIVE.name, null)
                }
            }
            val present = result.inboxPresent
            val minUid = result.yahooInboxWindowMinUid
            if (present != null && minUid != null) {
                val validity = result.updatedAccount.yahooInboxValidity
                val gone = messages.yahooInboxRemoteIds(account.id).filter { id ->
                    val parts = id.split('|')
                    parts.size == 3 && parts[1].toLongOrNull() == validity &&
                        (parts[2].toLongOrNull() ?: 0) >= minUid && id !in present
                }
                gone.chunked(500).forEach { messages.archiveByRemoteIds(account.id, it) }
            }
            val u = result.updatedAccount
            accounts.updateSyncState(
                u.id, u.gmailHistoryId, u.yahooInboxLastUid, u.yahooInboxValidity,
                u.yahooSentLastUid, u.yahooSentValidity, System.currentTimeMillis(),
            )
            if (result.resetBackfill) accounts.updateBackfill(u.id, u.gmailBackfillToken, u.yahooInboxLowUid, u.backfillCount, u.backfillDone)
            // Cache and outbound intents commit together; an interrupted process cannot lose a rule action.
            remoteRead.forEach { recordIntent(account, it, A_READ) }
            remoteArchive.forEach { recordIntent(account, it, A_ARCHIVE) }
            remoteSpam.forEach { recordIntent(account, it, A_SPAM) }
            overlayPending(account)
        }
        if (remoteRead.isNotEmpty() || remoteArchive.isNotEmpty() || remoteSpam.isNotEmpty()) scheduler.scheduleRetry()
        // Partial sync: everything downloaded so far is saved; report why the rest is pending.
        result.incomplete?.let { throw java.io.IOException(it) }
    }

    override suspend fun backfillAll(): Int = stateLock.mutex.withLock {
        val ruleList = rules.enabled().map { it.toDomain() }
        var added = 0
        for (account in accounts.getAll()) {
            if (account.backfillDone || account.needsReauth) continue
            val r = try { provider(account).backfill(account, knownIds(account)) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { accounts.setStatus(account.id, e is ReauthRequiredException, e.message?.take(200)); null } ?: continue
            db.withTransaction {
                // Older mail is stored quietly: never notified, rules applied locally only.
                for (raw in r.backfill) store(raw, notified = true, ruleList)
                val u = r.updatedAccount
                accounts.updateBackfill(u.id, u.gmailBackfillToken, u.yahooInboxLowUid, u.backfillCount, u.backfillDone)
                overlayPending(account)
            }
            r.incomplete?.let { accounts.setStatus(account.id, false, it) }
            added += r.backfill.size
        }
        added
    }

    private data class Stored(val entity: MessageEntity, val isNew: Boolean, val archive: Boolean, val read: Boolean, val spam: Boolean)

    private suspend fun store(raw: RawMail, notified: Boolean, ruleList: List<SenderRule>): Stored {
        val classified = classify(raw).copy(notified = notified)
        val known = messages.getByKeys(listOf(raw.key)).isNotEmpty()
        val r = if (!known && !notified) applyRules(classified, ruleList) else {
            // Existing or historical rows reflect server state. Do not pretend an archive/block was synced.
            val localRules = ruleList.filter { it.action != RuleAction.ARCHIVE && it.action != RuleAction.BLOCK && it.action != RuleAction.MUTE }
            applyRules(classified, localRules)
        }
        val entity = r.entity
        val isNew = messages.upsertMerging(entity)
        attachments.insertIfMissing(raw.key, raw.attachments.map {
            AttachmentEntity(messageKey = raw.key, filename = it.filename, mimeType = it.mimeType, size = it.size, remotePartId = it.remotePartId)
        })
        return Stored(entity, isNew, r.archive, r.read, r.spam)
    }

    // ------------------------------------------------------------------ server actions + retry queue

    /** Latest intent per message and action dimension wins, even if its network call succeeds. */
    private fun supersedes(action: String) = when (action) {
        A_READ, A_UNREAD -> listOf(A_READ, A_UNREAD)
        else -> listOf(A_ARCHIVE, A_TRASH, A_SPAM, A_NOT_SPAM, A_RESTORE)
    }

    private fun targetFolder(action: String): Folder? = when (action) {
        A_ARCHIVE -> Folder.ARCHIVE
        A_TRASH -> Folder.TRASH
        A_SPAM -> Folder.SPAM
        A_NOT_SPAM, A_RESTORE -> Folder.INBOX
        else -> null
    }

    private suspend fun applyIntent(key: String, action: String) {
        when (action) {
            A_READ -> messages.setRead(key, true)
            A_UNREAD -> messages.setRead(key, false)
            else -> targetFolder(action)?.let { folder ->
                messages.setFolder(key, folder.name)
                messages.setSnooze(key, null)
            }
        }
    }

    // Called only inside a database transaction while holding the repository state lock.
    private suspend fun recordIntent(a: AccountEntity, m: MessageEntity, action: String, cleanup: String? = null): Long {
        pending.deleteFor(m.msgKey, supersedes(action))
        val id = pending.insert(PendingActionEntity(accountId = a.id, msgKey = m.msgKey,
            action = action, createdAt = System.currentTimeMillis(), expectedRemoteId = m.remoteId, cleanup = cleanup))
        // Cleanup is not optimistic: a message remains visible and can be protected until confirmed.
        if (cleanup == null) applyIntent(m.msgKey, action)
        return id
    }

    private fun identityMatches(a: AccountEntity, m: MessageEntity, item: PendingActionEntity): Boolean =
        m.accountId == a.id && (item.expectedRemoteId == m.remoteId ||
            (item.expectedRemoteId == null && a.type == AccountType.GMAIL.name))

    /** Keep unresolved optimistic changes after server refresh, never overlay a changed Yahoo identity. */
    private suspend fun overlayPending(a: AccountEntity) {
        for (item in pending.forAccount(a.id)) {
            val m = messages.getByKeys(listOf(item.msgKey)).firstOrNull()
            if (m == null || !identityMatches(a, m, item)) {
                // A MOVE may finish server-side but lose its response. Only resolve (never replay)
                // a changed UID if reconciliation found the stable message in the requested folder.
                val target = targetFolder(item.action)
                if (m != null && a.type == AccountType.YAHOO.name && item.expectedRemoteId != null &&
                    m.messageIdHeader != null && m.remoteId.split('|').size == 3 &&
                    target != null && target.name == m.folder) {
                    if (item.cleanup != null) cleanHistory.save(com.trimail.data.local.CleanHistoryEntity(
                        m.msgKey, a.id, item.action, System.currentTimeMillis()))
                    if (item.action == A_RESTORE) cleanHistory.delete(m.msgKey)
                    pending.delete(item.id)
                } else pending.pause(item.id)
                continue
            }
            if (item.cleanup == null) applyIntent(m.msgKey, item.action)
        }
    }

    private suspend fun perform(a: AccountEntity, m: MessageEntity, action: String): String? {
        val p = provider(a)
        return when (action) {
            A_READ -> { p.setRead(a, m, true); null }
            A_UNREAD -> { p.setRead(a, m, false); null }
            A_ARCHIVE -> p.archive(a, m)
            A_TRASH -> p.trash(a, m)
            A_SPAM -> p.spam(a, m)
            A_NOT_SPAM -> p.notSpam(a, m)
            A_RESTORE -> p.restore(a, m)
            else -> error("Unknown pending mail action")
        }
    }

    private suspend fun attempt(id: Long): Boolean {
        val item = pending.byId(id) ?: return false
        if (item.attempts >= MAX_ATTEMPTS) return false
        val a = accounts.get(item.accountId)
        val m = messages.getByKeys(listOf(item.msgKey)).firstOrNull()
        if (a == null || m == null || !identityMatches(a, m, item)) {
            pending.pause(id)
            return false
        }
        if (a.needsReauth) return false
        if (item.cleanup != null) {
            if (a.lastError != null) return false
            val policy = settings.current().autoClean
            val domain = m.toDomain()
            val cleanAction = if (item.action == A_TRASH) CleanAction.TRASH else CleanAction.ARCHIVE
            if (m.folder != Folder.INBOX.name ||
                (item.cleanup != "SENDER" && !AutoCleaner.shouldExecute(domain, policy, System.currentTimeMillis(),
                    cleanAction, item.cleanup == "AUTO"))) {
                pending.delete(id) // No longer eligible: deliberately cancel cleanup, never hide the email.
                return false
            }
        }
        try {
            val newRemote = if (item.cleanup != null) {
                provider(a).cleanOne(a, m, item.action == A_TRASH,
                    item.cleanup != "SENDER" && settings.current().autoClean.onlyRead)
            } else perform(a, m, item.action)
            db.withTransaction {
                if (newRemote != null) {
                    messages.setFolderAndRemote(m.msgKey, targetFolder(item.action)?.name ?: m.folder, newRemote)
                    pending.retarget(m.msgKey, m.remoteId, newRemote)
                }
                applyIntent(m.msgKey, item.action)
                if (item.cleanup != null) {
                    cleanHistory.save(com.trimail.data.local.CleanHistoryEntity(m.msgKey, a.id, item.action, System.currentTimeMillis()))
                }
                if (item.action == A_RESTORE) cleanHistory.delete(m.msgKey)
                pending.delete(id)
            }
            return true
        } catch (e: CancellationException) { throw e }
        catch (e: com.trimail.data.remote.CleanupProtectedException) {
            pending.delete(id)
        }
        catch (e: ReauthRequiredException) {
            accounts.setStatus(a.id, true, e.message)
        } catch (e: Exception) {
            pending.bump(id) // Never discard a user's failed action; 10 attempts pauses it for manual retry.
        }
        return false
    }

    private suspend fun remote(a: AccountEntity, m: MessageEntity, action: String): Boolean {
        val id = db.withTransaction { recordIntent(a, m, action) }
        scheduler.scheduleRetry()
        return attempt(id)
    }

    override suspend fun replayPending(): Int = stateLock.mutex.withLock {
        var done = 0
        // Fetch current rows per attempt because preceding moves can change the server UID.
        for (item in pending.all().filter { it.attempts < MAX_ATTEMPTS }.take(100)) {
            if (attempt(item.id)) done++
        }
        done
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
            referencesHeader = raw.references, replyTo = raw.replyTo,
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

    override suspend fun applyRulesToExisting(): Int = stateLock.mutex.withLock {
        val ruleList = rules.enabled().map { it.toDomain() }
        if (ruleList.isEmpty()) return@withLock 0
        var changed = 0
        val all = messages.recentIncoming()
        val accountMap = accounts.getAll().associateBy { it.id }
        for (m in all) {
            val rr = applyRules(m, ruleList)
            val e = rr.entity; val archive = rr.archive; val read = rr.read
            if (e != m) {
                val acct = accountMap[m.accountId] ?: continue
                val ids = db.withTransaction {
                    messages.applyRuleResult(e.msgKey, e.labels, e.folder, e.muted, e.isRead, e.notified, e.needsReply, e.pinned)
                    buildList {
                        if (rr.spam) add(recordIntent(acct, m, A_SPAM))
                        else {
                            if (read && !m.isRead) add(recordIntent(acct, m, A_READ))
                            if (archive) add(recordIntent(acct, m, A_ARCHIVE))
                        }
                    }
                }
                changed++
                if (ids.isNotEmpty()) scheduler.scheduleRetry()
                ids.forEach { attempt(it) }
            }
        }
        changed
    }

    // ------------------------------------------------------------------ actions

    private suspend fun withAccount(key: String, block: suspend (AccountEntity, MessageEntity, MailProvider) -> Unit) = stateLock.mutex.withLock {
        val m = messages.getByKey(key) ?: return@withLock
        val a = accounts.get(m.accountId) ?: return@withLock
        block(a, m, provider(a))
    }

    override suspend fun setRead(key: String, read: Boolean) = withAccount(key) { a, m, p ->
        if (m.isRead == read) return@withAccount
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
        val ids = db.withTransaction { unread.map { recordIntent(a, it, A_READ) } }
        scheduler.scheduleRetry()
        ids.forEach { attempt(it) }
    }

    /**
     * Archive/trash act on the whole conversation (like Gmail), otherwise the conversation
     * would pop straight back into the inbox showing its previous message.
     */
    private suspend fun moveConversation(key: String, target: Folder, action: String, include: (MessageEntity) -> Boolean) =
        withAccount(key) { a, m, _ ->
            val members = messages.threadMembers(m.threadKey).filter { it.accountId == a.id && include(it) }
            val ids = db.withTransaction { members.map { recordIntent(a, it, action) } }
            members.filter { it.snoozedUntil != null }.forEach { scheduler.cancelSnooze(it.msgKey) }
            if (ids.isNotEmpty()) scheduler.scheduleRetry()
            ids.forEach { attempt(it) }
        }

    override suspend fun archive(key: String) =
        moveConversation(key, Folder.ARCHIVE, A_ARCHIVE) { it.folder == Folder.INBOX.name }

    override suspend fun trash(key: String) =
        moveConversation(key, Folder.TRASH, A_TRASH) { it.folder != Folder.TRASH.name }

    override suspend fun restore(key: String) =
        moveConversation(key, Folder.INBOX, A_RESTORE) { it.folder == Folder.TRASH.name || it.folder == Folder.ARCHIVE.name }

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
        is MoveTarget.ToCategory -> stateLock.mutex.withLock { messages.setCategory(key, target.category.name) }
        MoveTarget.ToArchive -> archive(key)
        MoveTarget.ToTrash -> trash(key)
        MoveTarget.ToSpam -> reportSpam(key)
    }

    override suspend fun snooze(key: String, until: Long) = stateLock.mutex.withLock {
        messages.setSnooze(key, until)
        scheduler.scheduleSnooze(key, until)
    }

    override suspend fun unsnooze(key: String) {
        stateLock.mutex.withLock { messages.setSnooze(key, null) }
        setRead(key, false) // also marks it unread on Gmail/Yahoo so the next sync doesn't flip it back
        scheduler.cancelSnooze(key)
    }

    override suspend fun setPinned(key: String, pinned: Boolean) = stateLock.mutex.withLock { messages.setPinned(key, pinned) }

    override suspend fun setImportant(key: String, important: Boolean) {
        stateLock.mutex.withLock {
            check(messages.setImportant(key, important) > 0) { "Message no longer available" }
        }
    }
    override suspend fun dismissFollowUp(key: String) = messages.dismissFollowUp(key)
    override suspend fun restoreFollowUp(key: String) = messages.restoreFollowUp(key)

    private val unsubscribeHttp by lazy {
        http.newBuilder().connectionPool(ConnectionPool()).proxy(java.net.Proxy.NO_PROXY).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .dns(object : Dns {
                override fun lookup(host: String): List<java.net.InetAddress> {
                val addresses = Dns.SYSTEM.lookup(host)
                if (addresses.any { address ->
                    val b = address.address
                    val first = b[0].toInt() and 255
                    val second = b[1].toInt() and 255
                    address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress ||
                        address.isLinkLocalAddress || address.isMulticastAddress ||
                        (b.size == 16 && (first and 0xfe) == 0xfc) ||
                        (b.size == 4 && (first == 0 || first >= 224 || (first == 100 && second in 64..127) ||
                            (first == 198 && second in 18..19)))
                }) throw UnknownHostException("Unsubscribe destination is not a public address")
                return addresses
                }
            }).build()
    }

    override suspend fun unsubscribe(key: String): UnsubscribeOutcome {
        val m = messages.getByKey(key) ?: return UnsubscribeOutcome.Failed("Message not found")
        val opts = UnsubscribeParser.parse(m.listUnsubscribe, m.listUnsubscribePost)
            ?: return UnsubscribeOutcome.Failed("This sender didn't include a safe unsubscribe method")
        // Unsubscribing from a scam just confirms your address is live.
        EmailSafety.suspiciousReason(m.fromName, m.fromEmail, m.subject, m.bodyText, m.bodyHtml, true)?.let {
            return UnsubscribeOutcome.Failed("Not unsubscribing — this email looks suspicious, and unsubscribing would confirm your address. Delete it instead.")
        }
        if (opts.oneClick && opts.url != null && UnsubscribeParser.isSafeHttpsUrl(opts.url)) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    unsubscribeHttp.newCall(
                        Request.Builder().url(opts.url).post(FormBody.Builder().add("List-Unsubscribe", "One-Click").build()).build()
                    ).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }
            if (ok) return UnsubscribeOutcome.Done("Unsubscribed (one-click)")
            return UnsubscribeOutcome.Failed("Unsubscribe was not confirmed. Check the sender's website before trying again.")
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
        return opts.url?.takeIf(UnsubscribeParser::isSafeHttpsUrl)?.let { UnsubscribeOutcome.OpenUrl(it) } ?: UnsubscribeOutcome.Failed("No usable unsubscribe method")
    }

    override suspend fun send(draft: Draft) = stateLock.mutex.withLock {
        val account = accounts.get(draft.fromAccountId) ?: error("Pick an account to send from")
        val original = draft.inReplyToKey?.let { messages.getByKey(it) }
        val sent = provider(account).send(account, draft, original)
        store(sent, notified = true, ruleList = emptyList())
        Unit
    }

    override suspend fun quickReply(key: String, text: String) {
        val m = messages.getByKey(key) ?: return
        val to = Addresses.parse(m.replyTo).map { it.email }.filter { it.isNotBlank() }
            .ifEmpty { Addresses.parse(m.fromEmail).map { it.email }.ifEmpty { listOf(m.fromEmail) } }
        val subject = if (m.subject.startsWith("re:", ignoreCase = true)) m.subject else "Re: ${m.subject}"
        send(
            Draft(
                fromAccountId = m.accountId, to = to, cc = emptyList(), bcc = emptyList(), subject = subject,
                bodyText = text, bodyHtml = HtmlText.escape(text).replace("\n", "<br>"), inReplyToKey = key,
            )
        )
        setRead(key, true)
    }

    // ------------------------------------------------------------------ auto-clean

    override suspend fun planAutoClean(settings: AutoCleanSettings): CleanPlan {
        val minDays = AutoCleaner.minDays(settings) ?: return CleanPlan(emptyList())
        val now = System.currentTimeMillis()
        // Scan light rows in bounded pages, so protected Primary mail cannot crowd out eligible updates.
        return withContext(Dispatchers.Default) {
            val eligible = mutableListOf<com.trimail.domain.model.CleanItem>()
            var afterId = 0L
            while (eligible.size < 2000) {
                val page = messages.cleanCandidates(now - minDays * dayMs, afterId)
                if (page.isEmpty()) break
                eligible += AutoCleaner.plan(page.map { it.toDomain() }, settings, now).items
                afterId = page.last().id
                if (page.size < 500) break
            }
            CleanPlan(eligible.take(2000))
        }
    }

    override suspend fun executeAutoClean(plan: CleanPlan): Int = stateLock.mutex.withLock {
        if (plan.items.isEmpty()) return@withLock 0
        val now = System.currentTimeMillis()
        val policy = settings.current().autoClean
        val accountMap = accounts.getAll().associateBy { it.id }
        val existing = pending.all().map { it.msgKey }.toSet()
        val ids = db.withTransaction {
            plan.items.mapNotNull { item ->
                if (item.key in existing) return@mapNotNull null
                val account = accountMap[item.accountId] ?: return@mapNotNull null
                if (account.needsReauth || account.lastError != null) return@mapNotNull null
                val m = messages.getByKeys(listOf(item.key)).firstOrNull() ?: return@mapNotNull null
                if (m.accountId != account.id || m.folder != Folder.INBOX.name) return@mapNotNull null
                if (!plan.manualSenderArchive && (AutoCleaner.categoryFor(m.toDomain()) != item.category ||
                        !AutoCleaner.shouldExecute(m.toDomain(), policy, now,
                            item.action, plan.automatic))) return@mapNotNull null
                recordIntent(account, m, if (item.action == CleanAction.TRASH) A_TRASH else A_ARCHIVE,
                    if (plan.manualSenderArchive) "SENDER" else if (plan.automatic) "AUTO" else "MANUAL")
            }
        }
        if (ids.isNotEmpty()) scheduler.scheduleRetry()
        // Queue every eligible action first; bound foreground network work and count only confirmed successes.
        ids.take(40).count { attempt(it) }
    }

    override fun observeCleanHistory() = cleanHistory.observe().map { rows ->
        rows.map { row ->
            val action = if (row.action == A_TRASH) CleanAction.TRASH else CleanAction.ARCHIVE
            com.trimail.domain.model.CleanHistoryItem(row.msgKey, row.subject, action, row.cleanedAt,
                row.folder == if (action == CleanAction.TRASH) Folder.TRASH.name else Folder.ARCHIVE.name)
        }
    }

    override suspend fun undoClean(key: String) = withAccount(key) { a, m, _ ->
        val history = cleanHistory.get(key) ?: return@withAccount
        if (history.accountId == a.id && targetFolder(history.action)?.name == m.folder) {
            remote(a, m, A_RESTORE)
        }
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
            com.trimail.domain.model.CleanItem(it.msgKey, it.accountId, AutoCleaner.categoryFor(it.toDomain()), CleanAction.ARCHIVE)
        }, manualSenderArchive = true))
    }

    override suspend fun downloadAttachment(attachmentId: Long): File = stateLock.mutex.withLock {
        val att = attachments.get(attachmentId) ?: error("Attachment not found")
        att.localPath?.let { File(it) }?.takeIf { it.exists() }?.let { return@withLock it }
        require(att.size <= 25L * 1024 * 1024) { "Attachment exceeds the 25 MB download limit" }
        val m = messages.getByKey(att.messageKey) ?: error("Message not found")
        val a = accounts.get(m.accountId) ?: error("Account not found")
        val bytes = provider(a).downloadAttachment(a, m, att)
        require(bytes.size <= 25 * 1024 * 1024) { "Attachment exceeds the 25 MB download limit" }
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "attachments").apply { mkdirs() }
            val safe = att.filename.replace(Regex("[^\\w.\\- ]"), "_").take(150).ifBlank { "attachment" }
            val file = File(dir, "${att.id}_$safe")
            val temporary = File(dir, "${att.id}.part")
            temporary.writeBytes(bytes)
            check(temporary.renameTo(file)) { "Couldn't save attachment" }
            attachments.setLocalPath(att.id, file.absolutePath)
            file
        }
    }
}
