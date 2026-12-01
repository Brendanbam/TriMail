package com.trimail.data.remote.gmail

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.AttachmentEntity
import com.trimail.data.local.MessageEntity
import com.trimail.data.remote.Addresses
import com.trimail.data.remote.CleanupProtectedException
import com.trimail.data.remote.Keys
import com.trimail.data.remote.KnownIds
import com.trimail.data.remote.MailProvider
import com.trimail.data.remote.MimeComposer
import com.trimail.data.remote.RawMail
import com.trimail.data.remote.SyncResult
import com.trimail.domain.model.Draft
import com.trimail.domain.model.Folder
import com.trimail.domain.model.ReauthRequiredException
import com.trimail.domain.util.HtmlText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.Properties
import javax.inject.Inject
import javax.inject.Singleton
import javax.mail.Session

class GmailHttpException(val code: Int, val body: String) : Exception(friendly(code, body)) {
    /** Google's "slow down" answers: 429, or 403 with a rate/quota reason. */
    val isRateLimit: Boolean
        get() = code == 429 || (code == 403 && Regex("rateLimitExceeded|userRateLimitExceeded|Quota exceeded|RESOURCE_EXHAUSTED").containsMatchIn(body))

    private companion object {
        fun friendly(code: Int, body: String): String {
            val msg = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            return when {
                code == 429 || (code == 403 && msg?.contains("Quota", true) == true) ->
                    "Gmail is rate-limiting TriMail; it will catch up on the next sync"
                code == 401 -> "Gmail sign-in expired"
                else -> "Gmail error $code${msg?.let { ": " + it.take(120) } ?: ""}"
            }
        }
    }
}

/** OAuth 2.0 via Google Identity Services AuthorizationClient — tokens are per Google account on device. */
@Singleton
class GmailAuth @Inject constructor(@ApplicationContext private val context: Context) {

    companion object {
        val SCOPES = listOf(
            "https://www.googleapis.com/auth/gmail.modify",
            "https://www.googleapis.com/auth/gmail.send",
            "https://www.googleapis.com/auth/gmail.readonly",
        )
    }

    private val client get() = Identity.getAuthorizationClient(context)

    suspend fun authorize(email: String): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(SCOPES.map { Scope(it) })
            .setAccount(Account(email, "com.google"))
            .build()
        return client.authorize(request).await()
    }

    fun resultFromIntent(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data ?: Intent())

    /** Silent token for background work; throws [ReauthRequiredException] if the user must consent again. */
    suspend fun accessToken(email: String): String {
        val result = try {
            authorize(email)
        } catch (e: com.google.android.gms.common.api.ApiException) {
            if (e.statusCode == com.google.android.gms.common.api.CommonStatusCodes.SIGN_IN_REQUIRED) throw ReauthRequiredException(email, e)
            throw java.io.IOException("Google authorization failed (${e.statusCode})", e)
        }
        val pending: PendingIntent? = result.pendingIntent
        if (result.hasResolution() && pending != null) throw ReauthRequiredException(email)
        return result.accessToken ?: throw ReauthRequiredException(email)
    }

    suspend fun clearToken(token: String) = withContext(Dispatchers.IO) {
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }
}

@Singleton
class GmailApi @Inject constructor(private val http: OkHttpClient, private val json: Json) {
    private val base = "https://gmail.googleapis.com/gmail/v1/users/me"
    private val sendHttp = gmailSendClient(http)

    /** Spaces every Gmail request (all accounts, sync + background) to stay well under Google's per-minute quota. */
    private val gate = kotlinx.coroutines.sync.Mutex()
    private var nextSlot = 0L
    private suspend fun pace() {
        val wait = gate.withLock {
            val now = System.currentTimeMillis()
            val slot = maxOf(now, nextSlot)
            nextSlot = slot + MIN_GAP_MS
            slot - now
        }
        if (wait > 0) delay(wait)
    }

    private companion object { const val MIN_GAP_MS = 110L }

    suspend fun get(
        token: String, path: String, params: List<Pair<String, String>> = emptyList(),
        retryRateLimit: Boolean = true,
    ): JsonObject {
        val url = (base + path).toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        return execute(Request.Builder().url(url).header("Authorization", "Bearer $token").build(), retryRateLimit)
    }

    suspend fun post(token: String, path: String, body: JsonObject = JsonObject(emptyMap()), sendOnce: Boolean = false): JsonObject {
        val requestBody = body.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(base + path)
            .header("Authorization", "Bearer $token")
            .post(if (sendOnce) gmailOneShotBody(requestBody) else requestBody)
            .build()
        return execute(req, client = if (sendOnce) sendHttp else http)
    }

    /** Runs a request, waiting and retrying (1s, 2s, 4s, 8s, 16s) whenever Gmail says to slow down. */
    private suspend fun execute(req: Request, retryRateLimit: Boolean = true, client: OkHttpClient = http): JsonObject {
        var wait = 1_000L
        repeat(6) { attempt ->
            try {
                pace()
                return withContext(Dispatchers.IO) {
                    client.newCall(req).execute().use { r ->
                        val s = r.body?.string().orEmpty()
                        if (!r.isSuccessful) throw GmailHttpException(r.code, s)
                        if (s.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(s).jsonObject
                    }
                }
            } catch (e: GmailHttpException) {
                if (!retryRateLimit || !e.isRateLimit || attempt == 5) throw e
                delay(wait + (0..500).random())
                wait *= 2
            }
        }
        error("unreachable")
    }
}

@Singleton
class GmailProvider @Inject constructor(
    private val api: GmailApi,
    private val auth: GmailAuth,
) : MailProvider {

    private val initialInbox = 120
    private val initialSent = 60
    private val initialSpam = 60
    private val initialTrash = 60

    private class ExpiredHistoryException : Exception()

    private companion object {
        const val BACKFILL_PAGE = 100
        const val BACKFILL_LIMIT = 1500
    }

    private suspend fun <T> withToken(account: AccountEntity, block: suspend (String) -> T): T {
        val token = auth.accessToken(account.email)
        return try {
            block(token)
        } catch (e: GmailHttpException) {
            if (e.code != 401) throw e
            auth.clearToken(token)
            block(auth.accessToken(account.email))
        }
    }

    override suspend fun sync(account: AccountEntity, known: KnownIds): SyncResult = withToken(account) { token ->
        val history = account.gmailHistoryId
        if (history == null) fullSync(token, account, known) else try {
            incrementalSync(token, account, history, known)
        } catch (_: ExpiredHistoryException) {
            fullSync(token, account, known)
        }
    }

    /** One page of older inbox mail; runs from the background worker so refresh stays fast. */
    override suspend fun backfill(account: AccountEntity, known: KnownIds): SyncResult? {
        if (account.gmailHistoryId == null || account.backfillDone) return null
        return withToken(account) { token ->
            if (account.backfillCount >= BACKFILL_LIMIT) return@withToken SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
            // Accounts set up before backfill existed: skip past the first page we already have.
            val pageToken = account.gmailBackfillToken ?: listPage(token, "INBOX", initialInbox, null).second
                ?: return@withToken SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
            val (ids, next) = listPage(token, "INBOX", BACKFILL_PAGE, pageToken)
            val older = fetchGmailBatch(ids) { id -> fetchMessage(token, account, id) }
            if (!older.complete) throw IOException("Gmail asked TriMail to slow down — older mail will be retried")
            val count = account.backfillCount + ids.size
            SyncResult(
                messages = emptyList(),
                backfill = older.kept,
                initial = false,
                updatedAccount = account.copy(
                    gmailBackfillToken = next,
                    backfillCount = count,
                    backfillDone = next == null || count >= BACKFILL_LIMIT,
                ),
            )
        }
    }

    private suspend fun listPage(token: String, label: String, max: Int, pageToken: String?): Pair<List<String>, String?> {
        val params = mutableListOf("labelIds" to label, "maxResults" to max.toString())
        if (label == "SPAM" || label == "TRASH") params += "includeSpamTrash" to "true"
        pageToken?.let { params += "pageToken" to it }
        val resp = api.get(token, "/messages", params)
        return resp.arr("messages").mapNotNull { it.jsonObject.str("id") } to resp.str("nextPageToken")
    }

    private suspend fun fullSync(token: String, account: AccountEntity, known: KnownIds): SyncResult {
        // Read the mailbox cursor BEFORE listing/fetching. Changes during this download are
        // then replayed on the next incremental sync rather than lost.
        val historyId = api.get(token, "/profile").str("historyId")
            ?: throw IOException("Gmail profile returned no history cursor")
        val (inboxIds, nextInbox) = listPage(token, "INBOX", initialInbox, null)
        val recent = inboxIds +
            listPage(token, "SENT", initialSent, null).first +
            listPage(token, "SPAM", initialSpam, null).first +
            listPage(token, "TRASH", initialTrash, null).first

        // The bounded newest-folder windows are NOT the set of messages still on Gmail.
        // Revalidate every cached message on a reset (also after an interrupted first sync)
        // to discover archived, trashed, starred/unstarred, or permanently deleted messages.
        val ids = fullSyncIds(recent, known.all())
        val fetched = fetchGmailBatch(ids) { id -> fetchMessage(token, account, id) }
        val msgs = fetched.kept
        val gone = fetched.confirmedMissing.toList()
        if (!fetched.complete) {
            // Only explicitly checked IDs may be removed; leave the history/backfill cursor
            // unchanged until the entire reconciliation succeeds.
            return SyncResult(
                msgs, account, initial = true,
                deletedRemoteIds = gone,
                incomplete = "Gmail asked TriMail to slow down — checked ${fetched.values.size} of ${ids.size} messages, finishing on the next sync",
            )
        }
        return SyncResult(
            msgs,
            account.copy(gmailHistoryId = historyId, gmailBackfillToken = nextInbox, backfillCount = 0, backfillDone = nextInbox == null),
            initial = true,
            deletedRemoteIds = gone,
            resetBackfill = true,
        )
    }

    /**
     * Gmail history is chronological, but label add/remove arrays within a record are unordered.
     * Use complete folder/flag snapshots where available; query labels only when ambiguous.
     */
    private suspend fun incrementalSync(token: String, account: AccountEntity, startHistoryId: String, known: KnownIds): SyncResult {
        val changes = GmailHistoryChanges()
        var pageToken: String? = null
        var latest = startHistoryId
        do {
            val params = mutableListOf("startHistoryId" to startHistoryId, "maxResults" to "500")
            pageToken?.let { params += "pageToken" to it }
            val resp = try {
                api.get(token, "/history", params)
            } catch (e: GmailHttpException) {
                // Only this endpoint's 404 means the history cursor expired. A missing
                // attachment/body must not accidentally trigger full-mailbox reconciliation.
                if (e.code == 404) throw ExpiredHistoryException()
                throw e
            }
            resp.str("historyId")?.let { latest = it }
            resp.arr("history").forEach { changes.applyRecord(it.jsonObject) }
            pageToken = resp.str("nextPageToken")
        } while (pageToken != null)

        val plan = changes.plan(known.of(changes.lookupIds))
        val fetched = fetchGmailBatch(plan.downloadIds) { id -> fetchMessage(token, account, id) }
        // A labels-only fetch avoids redownloading large bodies for bulk moves. Do not make
        // further requests if new-message download already hit a quota limit.
        val refreshed = if (fetched.complete) fetchGmailBatch(plan.labelRefreshIds) { id ->
            getMessage(token, id, "minimal")?.labelSet()?.takeIf { gmailFolder(it) != null }
        } else GmailBatch<Set<String>>(emptyMap(), false)
        val complete = fetched.complete && refreshed.complete
        val moves = plan.folderMoves.toMutableMap()
        val reads = plan.readStates.toMutableMap()
        val stars = plan.starStates.toMutableMap()
        for ((id, labels) in refreshed.values) {
            if (labels == null) continue
            moves[id] = requireNotNull(gmailFolder(labels)).gmailMove()
            reads[id] = "UNREAD" !in labels
            stars[id] = "STARRED" in labels
        }
        val gone = (plan.deletedIds + fetched.confirmedMissing + refreshed.confirmedMissing).toList()
        return SyncResult(
            fetched.kept,
            account.copy(gmailHistoryId = if (refreshed.complete) fetched.cursor(startHistoryId, latest) else startHistoryId),
            initial = false,
            deletedRemoteIds = gone,
            readStates = reads,
            folderMoves = moves,
            starStates = stars,
            incomplete = if (complete) null else "Gmail asked TriMail to slow down — checked ${fetched.values.size + refreshed.values.size} of ${plan.downloadIds.size + plan.labelRefreshIds.size} messages, finishing on the next sync",
        )
    }

    private suspend fun getMessage(token: String, id: String, format: String, retryRateLimit: Boolean = true): JsonObject? {
        val result = try {
            api.get(token, "/messages/$id", listOf("format" to format), retryRateLimit)
        } catch (e: GmailHttpException) {
            if (e.code == 404) return null
            throw e
        }
        if (result.str("id") != id) throw IOException("Gmail returned an unexpected message ID")
        return result
    }

    private suspend fun fetchMessage(token: String, account: AccountEntity, id: String): RawMail? =
        getMessage(token, id, "full")?.let { parse(token, account, it) }

    /** Gmail returns part bytes in the sender's charset; honour it so accents and £/€ don't turn into "Â£". */
    private fun charsetOf(part: JsonObject): java.nio.charset.Charset =
        com.trimail.data.remote.Charsets2.of(
            part.arr("headers").map { it.jsonObject }.firstOrNull { it.str("name").equals("Content-Type", true) }?.str("value")
        )

    private suspend fun parse(token: String, account: AccountEntity, m: JsonObject): RawMail? {
        val id = m.str("id") ?: throw IOException("Gmail returned a message without an ID")
        val labels = m.labelSet()
        val folder = gmailFolder(labels) ?: return null
        val threadId = m.str("threadId") ?: id
        val payload = m.obj("payload") ?: throw IOException("Gmail returned no message payload")
        val headers = HashMap<String, String>()
        payload.arr("headers").forEach { h ->
            val ho = h.jsonObject
            val name = ho.str("name")?.lowercase() ?: return@forEach
            if (name !in headers) headers[name] = ho.str("value").orEmpty()
        }

        var text: String? = null
        var html: String? = null
        var calendar: String? = null
        val attachments = gmailAttachments(payload)
        suspend fun partText(part: JsonObject): String? =
            gmailPartBytes(part.obj("body")) { attId ->
                api.get(token, "/messages/$id/attachments/$attId")
            }?.let { String(it, charsetOf(part)) }

        suspend fun walk(part: JsonObject) {
            val mime = part.str("mimeType").orEmpty().lowercase()
            val filename = part.str("filename").orEmpty()
            when {
                mime.startsWith("multipart/") -> part.arr("parts").forEach { walk(it.jsonObject) }
                mime == "text/calendar" && calendar == null -> calendar = partText(part)
                filename.isNotEmpty() -> Unit // named text files are attachments, not the message body
                mime == "text/plain" && text == null -> text = partText(part)
                mime == "text/html" && html == null -> html = partText(part)
            }
        }
        walk(payload)

        val from = Addresses.parse(headers["from"]).firstOrNull() ?: Addresses.Addr("", "")
        val outgoing = "SENT" in labels || from.email.equals(account.email, ignoreCase = true)
        val bodyText = text ?: html?.let { HtmlText.toPlain(it) } ?: m.str("snippet").orEmpty()
        return RawMail(
            key = Keys.gmailMessage(account.id, id),
            accountId = account.id,
            remoteId = id,
            remoteThreadId = threadId,
            threadKey = Keys.gmailThread(account.id, threadId),
            folder = folder,
            fromName = from.name,
            fromEmail = from.email,
            to = Addresses.parse(headers["to"]).map(Addresses::format),
            cc = Addresses.parse(headers["cc"]).map(Addresses::format),
            subject = headers["subject"].orEmpty(),
            bodyText = bodyText,
            bodyHtml = html,
            dateMillis = m.str("internalDate")?.toLongOrNull() ?: System.currentTimeMillis(),
            isRead = "UNREAD" !in labels,
            isStarred = "STARRED" in labels,
            isOutgoing = outgoing,
            attachments = attachments,
            listUnsubscribe = headers["list-unsubscribe"],
            listUnsubscribePost = headers["list-unsubscribe-post"],
            messageId = headers["message-id"],
            inReplyTo = headers["in-reply-to"],
            references = headers["references"],
            isBulk = headers["precedence"]?.lowercase()?.let { it == "bulk" || it == "list" } == true ||
                headers.containsKey("list-id"),
            providerHint = labels.firstOrNull { it.startsWith("CATEGORY_") },
            calendar = calendar,
            replyTo = headers["reply-to"],
        )
    }

    private suspend fun modifyLabels(token: String, id: String, addLabels: List<String>, removeLabels: List<String>) {
        api.post(token, "/messages/$id/modify", buildJsonObject {
            putJsonArray("addLabelIds") { addLabels.forEach { label -> add(JsonPrimitive(label)) } }
            putJsonArray("removeLabelIds") { removeLabels.forEach { label -> add(JsonPrimitive(label)) } }
        })
    }

    private suspend fun modify(account: AccountEntity, id: String, addLabels: List<String>, removeLabels: List<String>) {
        withToken(account) { token -> modifyLabels(token, id, addLabels, removeLabels) }
    }

    override suspend fun setRead(account: AccountEntity, msg: MessageEntity, read: Boolean) =
        if (read) modify(account, msg.remoteId, emptyList(), listOf("UNREAD"))
        else modify(account, msg.remoteId, listOf("UNREAD"), emptyList())

    private suspend fun moveFromCurrentFolder(account: AccountEntity, msg: MessageEntity, target: Folder): String? {
        withToken(account) { token ->
            // The local folder is optimistic and may reflect an earlier failed intent.
            val current = getMessage(token, msg.remoteId, "minimal")
                ?: throw IOException("Gmail message no longer exists")
            applyGmailFolderIntent(
                current.labelSet(), target,
                untrash = { api.post(token, "/messages/${msg.remoteId}/untrash"); Unit },
                modify = { add, remove -> modifyLabels(token, msg.remoteId, add, remove) },
            )
        }
        return null
    }

    override suspend fun archive(account: AccountEntity, msg: MessageEntity): String? =
        moveFromCurrentFolder(account, msg, Folder.ARCHIVE)

    override suspend fun spam(account: AccountEntity, msg: MessageEntity): String? =
        moveFromCurrentFolder(account, msg, Folder.SPAM)

    override suspend fun notSpam(account: AccountEntity, msg: MessageEntity): String? =
        moveFromCurrentFolder(account, msg, Folder.INBOX)

    override suspend fun trash(account: AccountEntity, msg: MessageEntity): String? {
        withToken(account) { token -> api.post(token, "/messages/${msg.remoteId}/trash") }
        return null
    }

    override suspend fun restore(account: AccountEntity, msg: MessageEntity): String? =
        moveFromCurrentFolder(account, msg, Folder.INBOX)

    override suspend fun send(account: AccountEntity, draft: Draft, original: MessageEntity?): RawMail {
        val built = MimeComposer.build(Session.getInstance(Properties()), account.email, account.displayName, draft, original)
        val raw = ByteArrayOutputStream().also { built.message.writeTo(it) }.toByteArray()
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val threadId = if (draft.isForward) null else original?.takeIf { it.accountId == account.id }?.remoteThreadId
        val resp = withToken(account) { token ->
            api.post(token, "/messages/send", buildJsonObject {
                put("raw", encoded)
                threadId?.let { put("threadId", it) }
            }, sendOnce = true)
        }
        val id = resp.str("id") ?: error("Gmail send returned no id")
        val tid = resp.str("threadId") ?: id
        // The send is already accepted. Only the server payload can provide real IDs for
        // attachments. This lookup is optional and must never turn a successful send into an
        // ordinary send failure; the next history sync re-fetches messagesAdded even if cached.
        val sentAttachments = if (draft.attachments.isEmpty()) emptyList() else try {
            withToken(account) { token ->
                getMessage(token, id, "full", retryRateLimit = false)?.obj("payload")?.let(::gmailAttachments)
                    ?: emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        return RawMail(
            key = Keys.gmailMessage(account.id, id), accountId = account.id, remoteId = id,
            remoteThreadId = tid, threadKey = Keys.gmailThread(account.id, tid), folder = Folder.SENT,
            fromName = account.displayName, fromEmail = account.email, to = draft.to, cc = draft.cc,
            subject = draft.subject, bodyText = draft.bodyText, bodyHtml = draft.bodyHtml,
            dateMillis = System.currentTimeMillis(), isRead = true, isStarred = false, isOutgoing = true,
            attachments = sentAttachments, listUnsubscribe = null, listUnsubscribePost = null,
            messageId = built.messageId, inReplyTo = built.inReplyTo, references = built.references,
            isBulk = false, providerHint = null,
        )
    }

    override suspend fun downloadAttachment(account: AccountEntity, msg: MessageEntity, att: AttachmentEntity): ByteArray =
        withToken(account) { token ->
            val inlineId = gmailInlinePartId(att.remotePartId)
            val body = if (inlineId != null) {
                val payload = getMessage(token, msg.remoteId, "full")?.obj("payload")
                    ?: throw IOException("Gmail message no longer exists")
                val part = findGmailPart(payload, inlineId)
                    ?: throw IOException("Gmail attachment part no longer exists")
                part.obj("body")
            } else api.get(token, "/messages/${msg.remoteId}/attachments/${att.remotePartId}")
            gmailPartBytes(body) { id -> api.get(token, "/messages/${msg.remoteId}/attachments/$id") }
                ?: throw IOException("Gmail returned no attachment content")
        }

    override suspend fun canClean(account: AccountEntity, msg: MessageEntity, requireRead: Boolean): Boolean =
        withToken(account) { token ->
            val labels = getMessage(token, msg.remoteId, "minimal")?.labelSet() ?: return@withToken false
            gmailCleanupAllowed(labels, requireRead)
        }

    override suspend fun cleanOne(account: AccountEntity, msg: MessageEntity, trash: Boolean, requireRead: Boolean): String? =
        withToken(account) { token ->
            val labels = getMessage(token, msg.remoteId, "minimal")?.labelSet()
                ?: throw CleanupProtectedException()
            if (!gmailCleanupAllowed(labels, requireRead)) throw CleanupProtectedException()
            // Cleanup is not an explicit folder move. Never untrash or remove SPAM, even if
            // another client moves the message between the eligibility check and this request.
            if (trash) api.post(token, "/messages/${msg.remoteId}/trash")
            else modifyLabels(token, msg.remoteId, emptyList(), listOf("INBOX"))
            null
        }

    override suspend fun cleanMany(account: AccountEntity, msgs: List<MessageEntity>, trash: Boolean): Map<String, String?> {
        if (trash) {
            // Trash uses the documented messages.trash call, paced to stay under Gmail's rate limit.
            withToken(account) { token ->
                msgs.chunked(4).forEach { chunk ->
                    coroutineScope { chunk.map { m -> async { api.post(token, "/messages/${m.remoteId}/trash") } }.awaitAll() }
                }
            }
            return emptyMap()
        }
        // Archive = remove the INBOX label; batchModify accepts up to 1000 ids per call.
        msgs.chunked(500).forEach { chunk ->
            withToken(account) { token ->
                api.post(token, "/messages/batchModify", buildJsonObject {
                    putJsonArray("ids") { chunk.forEach { m -> add(JsonPrimitive(m.remoteId)) } }
                    putJsonArray("removeLabelIds") { add(JsonPrimitive("INBOX")) }
                })
            }
        }
        return emptyMap()
    }

    /** Used during account setup: confirms the token works and returns the canonical address. */
    suspend fun profileEmail(token: String): String =
        api.get(token, "/profile").str("emailAddress") ?: error("No email in Gmail profile")
}
