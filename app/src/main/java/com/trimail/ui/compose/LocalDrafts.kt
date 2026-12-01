package com.trimail.ui.compose

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.mail.internet.InternetAddress

@Serializable
data class LocalAttachment(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mime: String,
    val size: Long,
    /** Original message attachment ID, when forwarding. Otherwise backed by a private file. */
    val originalId: Long? = null,
)

@Serializable
data class LocalDraft(
    val id: String = UUID.randomUUID().toString(),
    val fromId: String? = null,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val showCc: Boolean = false,
    val subject: String = "",
    val body: String = "",
    val quotedText: String = "",
    val quotedHtml: String = "",
    val includeQuote: Boolean = true,
    val replyKey: String? = null,
    val isForward: Boolean = false,
    val originalAttachmentsMissing: Boolean = false,
    val files: List<LocalAttachment> = emptyList(),
    /** Set on disk before contacting a provider. A restored marker prevents blind re-send. */
    val deliveryUncertain: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

internal data class SavedDrafts(val drafts: List<LocalDraft>, val unreadable: Int)

/** Phone-only drafts. Each draft has an atomic metadata file and immutable private attachment blobs. */
internal class LocalDraftStore(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private companion object { val ioLock = Any() }

    private fun directory(id: String): File {
        // Never use an arbitrary name or file path from a provider or a serialized draft.
        require(UUID.fromString(id).toString() == id) { "Invalid draft/attachment ID" }
        return File(root, id)
    }

    private fun blob(draftId: String, fileId: String): File {
        require(UUID.fromString(fileId).toString() == fileId) { "Invalid attachment ID" }
        return File(directory(draftId), "files/$fileId")
    }

    fun list(): SavedDrafts = synchronized(ioLock) {
        val folders = if (!root.exists()) emptyList() else
            (root.listFiles() ?: throw IOException("Can't access local draft storage"))
                .filter { it.isDirectory && File(it, "draft.json").isFile }
        val found = mutableListOf<LocalDraft>()
        var failures = 0
        for (folder in folders) {
            try {
                val draft = json.decodeFromString<LocalDraft>(File(folder, "draft.json").readText())
                require(directory(draft.id) == folder)
                found += draft
            } catch (_: Exception) {
                // Never silently replace or delete an unreadable draft.
                failures++
            }
        }
        SavedDrafts(found.sortedByDescending { it.updatedAt }, failures)
    }

    fun save(draft: LocalDraft) = synchronized(ioLock) {
        val folder = directory(draft.id)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Can't create draft storage")
        val target = File(folder, "draft.json")
        val temp = File.createTempFile("draft-", ".tmp", folder)
        try {
            temp.outputStream().use { stream ->
                stream.write(json.encodeToString(draft).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        // Metadata is committed. It's now safe to release blobs removed from this draft.
        val retained = draft.files.filter { it.originalId == null }.map { it.id }.toSet()
        File(folder, "files").listFiles().orEmpty().filter { it.name !in retained }.forEach { it.delete() }
    }

    fun delete(id: String) = synchronized(ioLock) {
        if (!directory(id).deleteRecursively()) throw IOException("Can't remove saved draft")
    }

    fun importFile(
        draftId: String, name: String, mime: String, maxBytes: Long, declaredSize: Long? = null, open: () -> InputStream?,
    ): LocalAttachment {
        if (declaredSize != null && declaredSize > maxBytes) throw IOException("Attachments exceed the 15 MB total limit")
        val id = UUID.randomUUID().toString()
        val target = blob(draftId, id)
        val folder = target.parentFile ?: throw IOException("Invalid draft directory")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Can't create attachment storage")
        val temp = File.createTempFile("attachment-", ".tmp", folder)
        try {
            val size = (open() ?: throw IOException("Can't read attachment: $name")).use { input ->
                temp.outputStream().use { output ->
                    copyLimited(input, output, maxBytes).also { output.fd.sync() }
                }
            }
            if (declaredSize != null && declaredSize > 0 && size == 0L) throw IOException("Couldn't read attachment: $name")
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return LocalAttachment(id, name.safeName(), mime.safeMime(), size)
        } finally {
            temp.delete()
        }
    }

    fun readFile(draftId: String, attachment: LocalAttachment, maxBytes: Long): ByteArray {
        val file = blob(draftId, attachment.id)
        if (!file.isFile || file.length() != attachment.size) {
            throw IOException("Attachment unavailable: ${attachment.name}. Reattach it before sending.")
        }
        return readLimited(file, maxBytes).also {
            if (it.size.toLong() != attachment.size) throw IOException("Attachment changed: ${attachment.name}")
        }
    }
}

/** Deep links can stack composers. Never let two view models edit/send the same saved draft. */
internal object DraftSessions {
    private val active = mutableSetOf<String>()
    @Synchronized fun claim(id: String) = active.add(id)
    @Synchronized fun release(id: String) { active.remove(id) }
    @Synchronized fun isOpen(id: String) = id in active
}

// Leave room for MIME/base64 encoding and the message itself on both providers.
internal const val MAX_ATTACHMENTS_BYTES = 15L * 1024 * 1024

internal fun readLimited(file: File, maxBytes: Long): ByteArray {
    if (!file.isFile || file.length() > maxBytes) throw IOException("Attachment unavailable or too large (15 MB total)")
    return ByteArrayOutputStream().apply {
        file.inputStream().use { copyLimited(it, this, maxBytes) }
    }.toByteArray()
}

private fun copyLimited(input: InputStream, output: OutputStream, maxBytes: Long): Long {
    if (maxBytes < 0) throw IOException("Attachments exceed the 15 MB total limit")
    var size = 0L
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        if (read == 0) continue
        if (read > maxBytes - size) throw IOException("Attachments exceed the 15 MB total limit")
        output.write(buffer, 0, read)
        size += read
    }
    return size
}

internal fun String.safeName() = replace(Regex("[\\x00-\\x1f\\x7f]"), "_").take(255).ifBlank { "attachment" }
internal fun String.safeMime() = takeIf { it.matches(Regex("[a-zA-Z0-9!#$&^_.+\\-]+/[a-zA-Z0-9!#$&^_.+\\-]+")) }
    ?: "application/octet-stream"

/** Strict parse of user input; unlike address extraction, an invalid token must not disappear. */
internal object ComposeRecipients {
    fun parse(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Recipient contains an invalid line break" }
        var quoted = false
        var escaped = false
        var brackets = 0
        var comments = 0
        val normalized = buildString {
            for (ch in value) {
                if (escaped) {
                    append(ch)
                    escaped = false
                    continue
                }
                when {
                    ch == '\\' && (quoted || comments > 0) -> { append(ch); escaped = true }
                    ch == '"' && comments == 0 -> { quoted = !quoted; append(ch) }
                    !quoted && ch == '(' -> { comments++; append(ch) }
                    !quoted && ch == ')' -> { comments--; append(ch) }
                    !quoted && comments == 0 && ch == '<' -> { brackets++; append(ch) }
                    !quoted && comments == 0 && ch == '>' -> { brackets--; append(ch) }
                    !quoted && comments == 0 && brackets == 0 && ch == ';' -> append(',')
                    else -> append(ch)
                }
            }
        }
        require(!quoted && brackets == 0 && comments == 0 && !escaped) { "Invalid recipient address" }
        return try {
            val addresses = InternetAddress.parse(normalized, true)
            require(addresses.isNotEmpty()) { "Enter an email address" }
            addresses.map { address ->
                require(!address.isGroup) { "Enter individual email addresses" }
                address.validate()
                address.address
            }
        } catch (e: Exception) {
            throw IllegalArgumentException("Enter a valid email address (for example, name@example.com)", e)
        }
    }
}
