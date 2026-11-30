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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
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

    suspend fun get(token: String, path: String, params: List<Pair<String, String>> = emptyList()): JsonObject {
        val url = (base + path).toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        return execute(Request.Builder().url(url).header("Authorization", "Bearer $token").build())
    }

    suspend fun post(token: String, path: String, body: JsonObject = JsonObject(emptyMap())): JsonObject {
        val req = Request.Builder().url(base + path)
            .header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return execute(req)
    }

    /** Runs a request, waiting and retrying (1s, 2s, 4s, 8s, 16s) whenever Gmail says to slow down. */
    private suspend fun execute(req: Request): JsonObject {
        var wait = 1_000L
        repeat(6) { attempt ->
            try {
                pace()
                return withContext(Dispatchers.IO) {
                    http.newCall(req).execute().use { r ->
                        val s = r.body?.string().orEmpty()
                        if (!r.isSuccessful) throw GmailHttpException(r.code, s)
                        if (s.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(s).jsonObject
                    }
                }
            } catch (e: GmailHttpException) {
                if (!e.isRateLimit || attempt == 5) throw e
                delay(wait + (0..500).random())
                wait *= 2
            }
        }
        error("unreachable")
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.arr(k: String): JsonArray = (this[k] as? JsonArray) ?: JsonArray(emptyList())
private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject

@Singleton
class GmailProvider @Inject constructor(
    private val api: GmailApi,
    private val auth: GmailAuth,
) : MailProvider {

    private val initialInbox = 120
    private val initialSent = 60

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

    override suspend fun sync(account: AccountEntity, known: com.trimail.data.remote.KnownIds): SyncResult = withToken(account) { token ->
        val history = account.gmailHistoryId
        if (history == null) fullSync(token, account, known) else try {
            incrementalSync(token, account, history, known)
        } catch (e: GmailHttpException) {
            if (e.code == 404) fullSync(token, account, known) else throw e
        }
    }

    /** One page of older inbox mail; runs from the background worker so refresh stays fast. */
    override suspend fun backfill(account: AccountEntity): SyncResult? {
        if (account.gmailHistoryId == null || account.backfillDone) return null
        return withToken(account) { token ->
            if (account.backfillCount >= BACKFILL_LIMIT) return@withToken SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
            // Accounts set up before backfill existed: skip past the first page we already have.
            val pageToken = account.gmailBackfillToken ?: listPage(token, "INBOX", initialInbox, null).second
                ?: return@withToken SyncResult(emptyList(), account.copy(backfillDone = true), initial = false)
            val (ids, next) = listPage(token, "INBOX", BACKFILL_PAGE, pageToken)
            val older = fetchAll(token, account, ids)
            val count = account.backfillCount + ids.size
            SyncResult(
                messages = emptyList(),
                backfill = older,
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
        pageToken?.let { params += "pageToken" to it }
        val resp = api.get(token, "/messages", params)
        return resp.arr("messages").mapNotNull { it.jsonObject.str("id") } to resp.str("nextPageToken")
    }

    private suspend fun fullSync(token: String, account: AccountEntity, known: com.trimail.data.remote.KnownIds): SyncResult {
        val profile = api.get(token, "/profile")
        val historyId = profile.str("historyId")
        val (inboxIds, nextInbox) = listPage(token, "INBOX", initialInbox, null)
        val ids = (inboxIds + listIds(token, "SENT", initialSent)).distinct()
        val have = known.of(ids)
        val (msgs, complete) = fetchSome(token, account, ids.filter { it !in have })
        if (!complete) {
            // Keep what we got; stay in "first sync" mode so the next sync finishes the job (skipping saved ones).
            return SyncResult(
                msgs, account, initial = true,
                incomplete = "Gmail asked TriMail to slow down — first download is ${msgs.size + have.size} of ${ids.size}, finishing on the next sync",
            )
        }
        return SyncResult(
            msgs,
            account.copy(gmailHistoryId = historyId, gmailBackfillToken = nextInbox, backfillCount = 0, backfillDone = nextInbox == null),
            initial = true,
            resetBackfill = true,
        )
    }

    /**
     * Applies Gmail's change log. Label changes (read/unread, archive, trash, spam) are applied locally
     * from the log itself; only genuinely new messages are downloaded. Re-downloading every relabelled
     * message is what used to blow through Gmail's quota after a big archive.
     */
    private suspend fun incrementalSync(token: String, account: AccountEntity, startHistoryId: String, known: com.trimail.data.remote.KnownIds): SyncResult {
        val added = LinkedHashSet<String>()      // new messages (or moved back into view) -> download if we don't have them
        val refetch = LinkedHashSet<String>()    // restored from trash/spam: download to learn where they went
        val deleted = LinkedHashSet<String>()
        val moves = HashMap<String, com.trimail.data.remote.FolderMove>()
        val reads = HashMap<String, Boolean>()
        var pageToken: String? = null
        var latest = startHistoryId
        do {
            val params = mutableListOf("startHistoryId" to startHistoryId, "maxResults" to "500")
            pageToken?.let { params += "pageToken" to it }
            val resp = api.get(token, "/history", params)
            resp.str("historyId")?.let { latest = it }
            for (h in resp.arr("history")) {
                val ho = h.jsonObject
                ho.arr("messagesAdded").forEach { it.jsonObject.obj("message")?.str("id")?.let(added::add) }
                ho.arr("messagesDeleted").forEach { it.jsonObject.obj("message")?.str("id")?.let(deleted::add) }
                ho.arr("labelsAdded").forEach { rec ->
                    val id = rec.jsonObject.obj("message")?.str("id") ?: return@forEach
                    for (l in rec.jsonObject.arr("labelIds").map { it.jsonPrimitive.content }) when (l) {
                        "UNREAD" -> reads[id] = false
                        "INBOX" -> { moves[id] = com.trimail.data.remote.FolderMove.TO_INBOX; added += id }
                        "TRASH" -> moves[id] = com.trimail.data.remote.FolderMove.TO_TRASH
                        "SPAM" -> moves[id] = com.trimail.data.remote.FolderMove.TO_SPAM
                    }
                }
                ho.arr("labelsRemoved").forEach { rec ->
                    val id = rec.jsonObject.obj("message")?.str("id") ?: return@forEach
                    for (l in rec.jsonObject.arr("labelIds").map { it.jsonPrimitive.content }) when (l) {
                        "UNREAD" -> reads[id] = true
                        "INBOX" -> moves[id] = com.trimail.data.remote.FolderMove.ARCHIVE_IF_INBOX
                        "TRASH", "SPAM" -> { deleted -= id; refetch += id }
                    }
                }
            }
            pageToken = resp.str("nextPageToken")
        } while (pageToken != null)

        val have = known.of((added + refetch).toList())
        val toFetch = (added.filter { it !in have } + refetch).distinct().filter { it !in deleted }
        val (msgs, complete) = fetchSome(token, account, toFetch)
        // Fetched but not kept = now spam/draft, or already gone: remove locally too.
        val kept = msgs.mapTo(HashSet()) { it.remoteId }
        val dropped = if (complete) toFetch.filter { it !in kept } else emptyList()
        return SyncResult(
            msgs,
            // Cut short by Gmail: keep the old position so the rest is picked up next time (already-saved ones are skipped).
            account.copy(gmailHistoryId = if (complete) latest else startHistoryId),
            initial = false,
            deletedRemoteIds = deleted.toList() + dropped,
            readStates = reads.filterKeys { it !in deleted },
            folderMoves = moves.filterKeys { it !in deleted && it !in kept },
            incomplete = if (complete) null else "Gmail asked TriMail to slow down — got ${msgs.size} of ${toFetch.size} new emails, the rest come on the next sync",
        )
    }

    private suspend fun listIds(token: String, label: String, max: Int): List<String> {
        val resp = api.get(token, "/messages", listOf("labelIds" to label, "maxResults" to max.toString()))
        return resp.arr("messages").mapNotNull { it.jsonObject.str("id") }
    }

    /**
     * Downloads messages newest-first; if Gmail still says "slow down" after retries, stops and returns
     * what it has (complete = false) instead of throwing everything away.
     */
    private suspend fun fetchSome(token: String, account: AccountEntity, ids: List<String>): Pair<List<RawMail>, Boolean> {
        val out = ArrayList<RawMail>()
        for (chunk in ids.sortedByDescending { it.toBigIntegerOrNull(16) ?: java.math.BigInteger.ZERO }.chunked(20)) {
            try {
                out += fetchAll(token, account, chunk)
            } catch (e: GmailHttpException) {
                if (e.isRateLimit) return out to false
                throw e
            }
        }
        return out to true
    }

    private suspend fun fetchAll(token: String, account: AccountEntity, ids: List<String>): List<RawMail> = coroutineScope {
        ids.chunked(4).flatMap { chunk ->
            chunk.map { id ->
                async {
                    try {
                        parse(account, api.get(token, "/messages/$id", listOf("format" to "full")))
                    } catch (e: GmailHttpException) {
                        if (e.code == 404) null else throw e
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun decode(data: String?): ByteArray =
        if (data.isNullOrEmpty()) ByteArray(0) else Base64.getUrlDecoder().decode(data.replace("=", ""))

    /** Gmail returns part bytes in the sender's charset; honour it so accents and £/€ don't turn into "Â£". */
    private fun charsetOf(part: JsonObject): java.nio.charset.Charset =
        com.trimail.data.remote.Charsets2.of(
            part.arr("headers").map { it.jsonObject }.firstOrNull { it.str("name").equals("Content-Type", true) }?.str("value")
        )

    private fun parse(account: AccountEntity, m: JsonObject): RawMail? {
        val id = m.str("id") ?: return null
        val labels = m.arr("labelIds").map { it.jsonPrimitive.content }
        if ("DRAFT" in labels || "CHAT" in labels || "SPAM" in labels) return null
        val threadId = m.str("threadId") ?: id
        val payload = m.obj("payload") ?: JsonObject(emptyMap())
        val headers = HashMap<String, String>()
        payload.arr("headers").forEach { h ->
            val ho = h.jsonObject
            val name = ho.str("name")?.lowercase() ?: return@forEach
            if (name !in headers) headers[name] = ho.str("value").orEmpty()
        }

        var text: String? = null
        var html: String? = null
        var calendar: String? = null
        val attachments = mutableListOf<RawAttachment>()
        fun walk(part: JsonObject) {
            val mime = part.str("mimeType").orEmpty().lowercase()
            val body = part.obj("body")
            val filename = part.str("filename").orEmpty()
            val attId = body?.str("attachmentId")
            when {
                mime.startsWith("multipart/") -> part.arr("parts").forEach { walk(it.jsonObject) }
                filename.isNotEmpty() && attId != null -> attachments += RawAttachment(
                    filename, mime.ifBlank { "application/octet-stream" },
                    body?.str("size")?.toLongOrNull() ?: 0L, attId,
                )
                mime == "text/plain" && text == null -> text = String(decode(body?.str("data")), charsetOf(part))
                mime == "text/html" && html == null -> html = String(decode(body?.str("data")), charsetOf(part))
                mime == "text/calendar" && calendar == null && body?.str("data") != null ->
                    calendar = String(decode(body.str("data")), charsetOf(part))
            }
        }
        walk(payload)

        val from = Addresses.parse(headers["from"]).firstOrNull() ?: Addresses.Addr("", "")
        val folder = when {
            "TRASH" in labels -> Folder.TRASH
            "INBOX" in labels -> Folder.INBOX
            "SENT" in labels -> Folder.SENT
            else -> Folder.ARCHIVE
        }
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
        )
    }

    private suspend fun modify(account: AccountEntity, id: String, addLabels: List<String>, removeLabels: List<String>) {
        withToken(account) { token ->
            api.post(token, "/messages/$id/modify", buildJsonObject {
                putJsonArray("addLabelIds") { addLabels.forEach { label -> add(JsonPrimitive(label)) } }
                putJsonArray("removeLabelIds") { removeLabels.forEach { label -> add(JsonPrimitive(label)) } }
            })
        }
    }

    override suspend fun setRead(account: AccountEntity, msg: MessageEntity, read: Boolean) =
        if (read) modify(account, msg.remoteId, emptyList(), listOf("UNREAD"))
        else modify(account, msg.remoteId, listOf("UNREAD"), emptyList())

    override suspend fun archive(account: AccountEntity, msg: MessageEntity): String? {
        modify(account, msg.remoteId, emptyList(), listOf("INBOX"))
        return null
    }

    override suspend fun spam(account: AccountEntity, msg: MessageEntity): String? {
        // Same as Gmail's "Report spam": also teaches Gmail's filter about this sender.
        modify(account, msg.remoteId, listOf("SPAM"), listOf("INBOX"))
        return null
    }

    override suspend fun notSpam(account: AccountEntity, msg: MessageEntity): String? {
        modify(account, msg.remoteId, listOf("INBOX"), listOf("SPAM"))
        return null
    }

    override suspend fun trash(account: AccountEntity, msg: MessageEntity): String? {
        withToken(account) { token -> api.post(token, "/messages/${msg.remoteId}/trash") }
        return null
    }

    override suspend fun send(account: AccountEntity, draft: Draft, original: MessageEntity?): RawMail {
        val built = MimeComposer.build(Session.getInstance(Properties()), account.email, account.displayName, draft, original)
        val raw = ByteArrayOutputStream().also { built.message.writeTo(it) }.toByteArray()
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val threadId = if (draft.isForward) null else original?.takeIf { it.accountId == account.id }?.remoteThreadId
        val resp = withToken(account) { token ->
            api.post(token, "/messages/send", buildJsonObject {
                put("raw", encoded)
                threadId?.let { put("threadId", it) }
            })
        }
        val id = resp.str("id") ?: error("Gmail send returned no id")
        val tid = resp.str("threadId") ?: id
        return RawMail(
            key = Keys.gmailMessage(account.id, id), accountId = account.id, remoteId = id,
            remoteThreadId = tid, threadKey = Keys.gmailThread(account.id, tid), folder = Folder.SENT,
            fromName = account.displayName, fromEmail = account.email, to = draft.to, cc = draft.cc,
            subject = draft.subject, bodyText = draft.bodyText, bodyHtml = draft.bodyHtml,
            dateMillis = System.currentTimeMillis(), isRead = true, isStarred = false, isOutgoing = true,
            attachments = emptyList(), listUnsubscribe = null, listUnsubscribePost = null,
            messageId = built.messageId, inReplyTo = built.inReplyTo, references = built.references,
            isBulk = false, providerHint = null,
        )
    }

    override suspend fun downloadAttachment(account: AccountEntity, msg: MessageEntity, att: AttachmentEntity): ByteArray =
        withToken(account) { token ->
            val resp = api.get(token, "/messages/${msg.remoteId}/attachments/${att.remotePartId}")
            decode(resp.str("data"))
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
