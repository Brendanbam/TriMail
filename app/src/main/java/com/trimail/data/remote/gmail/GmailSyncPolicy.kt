package com.trimail.data.remote.gmail

import com.trimail.data.remote.FolderMove
import com.trimail.data.remote.RawAttachment
import com.trimail.domain.model.Folder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.Base64

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.arr(k: String): JsonArray = (this[k] as? JsonArray) ?: JsonArray(emptyList())
internal fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
internal fun JsonObject.labelSet(): Set<String> = arr("labelIds").mapTo(LinkedHashSet()) { it.jsonPrimitive.content }

/** Full recovery must recheck cached IDs even when they are no longer present in a recent listing. */
internal fun fullSyncIds(recent: List<String>, cached: List<String>): List<String> = (recent + cached).distinct()

internal fun gmailFolder(labels: Set<String>): Folder? = when {
    "DRAFT" in labels || "CHAT" in labels -> null
    "TRASH" in labels -> Folder.TRASH
    "SPAM" in labels -> Folder.SPAM
    "INBOX" in labels -> Folder.INBOX
    "SENT" in labels -> Folder.SENT
    else -> Folder.ARCHIVE
}

internal fun gmailCleanupAllowed(labels: Set<String>, requireRead: Boolean): Boolean =
    gmailFolder(labels) == Folder.INBOX && "STARRED" !in labels && (!requireRead || "UNREAD" !in labels)

/**
 * Folder intents supersede earlier failed optimistic moves. Inspect the current remote labels
 * instead of the cached folder, and leave Trash through Gmail's dedicated untrash operation
 * before applying the latest requested folder. INBOX/SPAM changes preserve all other labels.
 */
internal suspend fun applyGmailFolderIntent(
    labels: Set<String>,
    target: Folder,
    untrash: suspend () -> Unit,
    modify: suspend (add: List<String>, remove: List<String>) -> Unit,
) {
    if (gmailFolder(labels) == null) throw IOException("Gmail message is not in a supported mail folder")
    val (add, remove) = when (target) {
        Folder.ARCHIVE -> emptyList<String>() to listOf("INBOX", "SPAM")
        Folder.SPAM -> listOf("SPAM") to listOf("INBOX")
        Folder.INBOX -> listOf("INBOX") to listOf("SPAM")
        else -> error("Unsupported Gmail folder intent")
    }
    if ("TRASH" in labels) untrash()
    modify(add, remove)
}

/** A failed transport may have submitted a send; the client must not replay it transparently. */
internal fun gmailSendClient(http: OkHttpClient): OkHttpClient = http.newBuilder()
    .retryOnConnectionFailure(false)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

internal fun gmailOneShotBody(delegate: RequestBody): RequestBody = object : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
}

internal fun Folder.gmailMove(): FolderMove = when (this) {
    Folder.TRASH -> FolderMove.TO_TRASH
    Folder.SPAM -> FolderMove.TO_SPAM
    Folder.INBOX -> FolderMove.TO_INBOX
    Folder.SENT -> FolderMove.TO_SENT
    Folder.ARCHIVE -> FolderMove.TO_ARCHIVE
}

internal data class GmailHistoryPlan(
    val downloadIds: List<String>,
    val labelRefreshIds: List<String>,
    val deletedIds: Set<String>,
    val folderMoves: Map<String, FolderMove>,
    val readStates: Map<String, Boolean>,
    val starStates: Map<String, Boolean>,
)

/**
 * History pages are chronological, but the separate added/removed arrays within one record cannot
 * tell us which folder wins by order alone. Prefer a complete, consistent message label snapshot.
 * If absent or ambiguous, query current labels for cached messages rather than guess their folder.
 */
internal class GmailHistoryChanges {
    private val created = LinkedHashSet<String>()
    private val candidates = LinkedHashSet<String>()
    private val deleted = LinkedHashSet<String>()
    private val excluded = LinkedHashSet<String>()
    private val refresh = LinkedHashSet<String>()
    private val touched = LinkedHashSet<String>()
    private val folders = HashMap<String, FolderMove>()
    private val reads = HashMap<String, Boolean>()
    private val stars = HashMap<String, Boolean>()

    private data class Record(
        val adds: MutableSet<String> = HashSet(),
        val removes: MutableSet<String> = HashSet(),
        val snapshots: MutableList<Set<String>> = mutableListOf(),
    )

    val lookupIds: List<String> get() = (touched + created + deleted).toList()

    fun applyRecord(record: JsonObject) {
        val changes = LinkedHashMap<String, Record>()
        record.arr("messagesAdded").forEach { entry ->
            entry.jsonObject.obj("message")?.str("id")?.let { created += it }
        }
        record.arr("messagesDeleted").forEach { entry ->
            entry.jsonObject.obj("message")?.str("id")?.let { deleted += it }
        }
        fun collect(field: String, adding: Boolean) {
            record.arr(field).forEach { entry ->
                val change = entry.jsonObject
                val message = change.obj("message") ?: return@forEach
                val id = message.str("id") ?: return@forEach
                val r = changes.getOrPut(id) { Record() }
                if (adding) r.adds += change.labelSet() else r.removes += change.labelSet()
                // A missing labelIds field (common in history) is not an empty label snapshot.
                if (message["labelIds"] is JsonArray) r.snapshots += message.labelSet()
            }
        }
        collect("labelsAdded", true)
        collect("labelsRemoved", false)
        for ((id, r) in changes) {
            val changed = r.adds + r.removes
            if (changed.none { it in FOLDER_LABELS || it == "UNREAD" || it == "STARRED" }) continue
            touched += id
            if (r.adds.any { it in VISIBLE_LABELS } || r.removes.any { it in SPECIAL_LABELS }) candidates += id

            // Conflicting snapshots/deltas are not authoritative, even if one happens to be last
            // in the JSON arrays. Fall back to a fresh labels-only request.
            val snapshot = r.snapshots.firstOrNull()?.takeIf { labels ->
                r.snapshots.all { it == labels } && labels.containsAll(r.adds) && r.removes.none { it in labels }
            }
            if (snapshot != null) {
                refresh -= id
                val folder = gmailFolder(snapshot)
                if (folder == null) {
                    excluded += id
                } else {
                    excluded -= id
                    folders[id] = folder.gmailMove()
                    reads[id] = "UNREAD" !in snapshot
                    stars[id] = "STARRED" in snapshot
                }
            } else if (changed.any { it in FOLDER_LABELS } || r.adds.intersect(r.removes).isNotEmpty()) {
                excluded -= id
                refresh += id
            } else {
                if ("UNREAD" in r.adds) reads[id] = false
                if ("UNREAD" in r.removes) reads[id] = true
                if ("STARRED" in r.adds) stars[id] = true
                if ("STARRED" in r.removes) stars[id] = false
            }
        }
    }

    fun plan(known: Set<String>): GmailHistoryPlan {
        val gone = deleted + excluded
        // Always re-fetch messagesAdded, even locally known sent IDs; a successful send may have
        // been stored before its server-generated attachment IDs were available.
        val downloads = (created + candidates.filterNot { it in known }).filterNot { it in gone }
        val labels = refresh.filter { it in known && it !in downloads && it !in gone }
        val direct = known - gone - downloads.toSet() - labels.toSet()
        return GmailHistoryPlan(
            downloads,
            labels,
            gone,
            folders.filterKeys { it in direct },
            reads.filterKeys { it in direct },
            stars.filterKeys { it in direct },
        )
    }

    private companion object {
        val VISIBLE_LABELS = setOf("INBOX", "SENT", "TRASH", "SPAM")
        val SPECIAL_LABELS = setOf("TRASH", "SPAM", "DRAFT", "CHAT")
        val FOLDER_LABELS = VISIBLE_LABELS + SPECIAL_LABELS
    }
}

internal data class GmailBatch<T : Any>(val values: Map<String, T?>, val complete: Boolean) {
    val kept: List<T> get() = values.values.filterNotNull()
    val confirmedMissing: Set<String> get() = values.filterValues { it == null }.keys
    fun cursor(previous: String?, latest: String): String? = if (complete) latest else previous
}

/**
 * A null result means an explicitly missing or excluded message, not an unattempted ID.
 * Quota failures keep completed chunks and never advance the cursor.
 */
internal suspend fun <T : Any> fetchGmailBatch(ids: List<String>, fetch: suspend (String) -> T?): GmailBatch<T> {
    val out = LinkedHashMap<String, T?>()
    for (chunk in ids.sortedByDescending { it.toBigIntegerOrNull(16) ?: java.math.BigInteger.ZERO }.chunked(4)) {
        try {
            out.putAll(coroutineScope { chunk.map { id -> async { id to fetch(id) } }.awaitAll() })
        } catch (e: GmailHttpException) {
            if (e.isRateLimit) return GmailBatch(out, false)
            throw e
        }
    }
    return GmailBatch(out, true)
}

private const val MIME_PART_PREFIX = "mime-part:"

internal fun gmailAttachmentReference(part: JsonObject): String? =
    part.obj("body")?.str("attachmentId")?.takeIf(String::isNotEmpty)
        ?: part.str("partId")?.let { MIME_PART_PREFIX + it }

/** One metadata extractor serves message sync and confirmed-send attachment discovery. */
internal fun gmailAttachments(payload: JsonObject): List<RawAttachment> = buildList {
    fun walk(part: JsonObject) {
        val mime = part.str("mimeType").orEmpty().lowercase()
        if (mime.startsWith("multipart/")) {
            part.arr("parts").forEach { walk(it.jsonObject) }
            return
        }
        val filename = part.str("filename").orEmpty()
        if (filename.isNotEmpty()) {
            gmailAttachmentReference(part)?.let { reference ->
                add(RawAttachment(
                    filename, mime.ifBlank { "application/octet-stream" },
                    part.obj("body")?.str("size")?.toLongOrNull() ?: 0L, reference,
                ))
            }
        }
    }
    walk(payload)
}

internal fun gmailInlinePartId(reference: String): String? =
    reference.takeIf { it.startsWith(MIME_PART_PREFIX) }?.removePrefix(MIME_PART_PREFIX)

internal fun findGmailPart(part: JsonObject, id: String): JsonObject? {
    if (part.str("partId") == id) return part
    return part.arr("parts").firstNotNullOfOrNull { findGmailPart(it.jsonObject, id) }
}

/** Read ordinary inline MIME bodies and bodies that Gmail stores with an external attachment ID. */
internal suspend fun gmailPartBytes(
    body: JsonObject?,
    loadAttachment: suspend (String) -> JsonObject,
): ByteArray? {
    if (body == null) return null
    val inline = body.str("data")
    if (!inline.isNullOrEmpty()) return Base64.getUrlDecoder().decode(inline)
    val externalId = body.str("attachmentId")?.takeIf(String::isNotEmpty)
    val source = if (externalId == null) body else loadAttachment(externalId)
    val data = source.str("data")
    val size = source.str("size")?.toLongOrNull() ?: body.str("size")?.toLongOrNull()
    if (data.isNullOrEmpty()) {
        if (size != null && size > 0) throw IOException("Gmail returned no MIME part data")
        if (data == null && size == null) {
            if (externalId != null) throw IOException("Gmail returned no attachment content")
            return null
        }
        return ByteArray(0)
    }
    return Base64.getUrlDecoder().decode(data)
}
