package com.trimail.ui.compose

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckIconButton
import com.trimail.ui.components.PillButton
import com.trimail.ui.theme.Deck
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.Draft
import com.trimail.data.remote.Addresses
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.OutgoingAttachment
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.util.HtmlText
import com.trimail.domain.util.LiteMarkdown
import com.trimail.ui.components.fullTime
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.thread.formatSize
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.automirrored.filled.Undo
import kotlinx.coroutines.withContext
import javax.inject.Inject

import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

data class ComposeState(
    val draft: LocalDraft = LocalDraft(),
    val accounts: List<MailAccount> = emptyList(),
    val savedDrafts: List<LocalDraft> = emptyList(),
    val unreadableDrafts: Int = 0,
    val busy: Boolean = false,
    val sending: Boolean = false,
    val countdown: Int? = null,
    val error: String? = null,
    val loadError: String? = null,
    val storageError: String? = null,
    val done: Boolean = false,
    val ready: Boolean = false,
    val hasEdits: Boolean = false,
    val suggestFor: String? = null,
    val suggestions: List<com.trimail.domain.model.Contact> = emptyList(),
) {
    val locked get() = busy || sending || countdown != null
    val editable get() = ready && !locked && !done && !draft.deliveryUncertain
}

@HiltViewModel
class ComposeViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val repo: MailRepository,
    private val accountRepo: AccountRepository,
) : ViewModel() {
    val state = MutableStateFlow(ComposeState())
    private val store = LocalDraftStore(context.noBackupFilesDir.resolve("compose-drafts"))
    private val saveLock = Mutex()
    private var saveJob: Job? = null
    private var saveGeneration = 0L
    private var sendJob: Job? = null
    private var suggestJob: Job? = null
    private var activeDraftId: String? = null
    private var loadJob: Job? = null

    init { openComposer() }

    fun openComposer() {
        if (state.value.ready || state.value.done || state.value.locked || loadJob?.isActive == true) return
        state.update { it.copy(loadError = null) }
        loadJob = viewModelScope.launch {
            try {
                val accounts = accountRepo.getAccounts()
                val saved = withContext(Dispatchers.IO) { store.list() }
                val restored = saved.drafts.firstOrNull {
                    it.id == savedState.get<String>("localDraftId") && !DraftSessions.isOpen(it.id)
                }
                val initial = restored ?: initialDraft(accounts)
                if (state.value.done) return@launch
                check(DraftSessions.claim(initial.id)) { "This draft is already open" }
                activeDraftId = initial.id
                savedState["localDraftId"] = initial.id
                state.value = ComposeState(
                    draft = initial, accounts = accounts,
                    savedDrafts = saved.drafts.filterNot { it.id == initial.id },
                    unreadableDrafts = saved.unreadable, ready = true, hasEdits = restored != null,
                )
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(loadError = e.message ?: "Couldn't open composer") }
            }
        }
    }

    private suspend fun initialDraft(accounts: List<MailAccount>): LocalDraft {
        val mode = savedState.get<String>("mode") ?: "NEW"
        val key = savedState.get<String>("key")
        var d = LocalDraft(
            fromId = accounts.firstOrNull()?.id, to = savedState.get<String>("to").orEmpty(),
            subject = savedState.get<String>("subject").orEmpty(),
        )
        if (key == null) return d
        val orig = repo.getMessage(key) ?: error("Original message is no longer available")
        val me = accounts.firstOrNull { it.id == orig.accountId }
        d = d.copy(fromId = orig.accountId, replyKey = orig.key)
        val header = "On ${fullTime(orig.dateMillis)}, ${orig.displayFrom} <${orig.fromEmail}> wrote:"
        val quoteText = header + "\n" + orig.bodyText.lines().joinToString("\n") { "> $it" }
        val quoteHtml = "<br><div>${HtmlText.escape(header)}</div><blockquote style=\"margin:0 0 0 .8ex;border-left:2px solid #ccc;padding-left:1ex\">" +
            (orig.bodyHtml ?: HtmlText.escape(orig.bodyText).replace("\n", "<br>")) + "</blockquote>"
        val reSubject = if (orig.subject.startsWith("re:", true)) orig.subject else "Re: ${orig.subject}"
        // Reply-To can be different from From; prefer it for inbound replies, never for outgoing follow-ups.
        val replyTo = Addresses.parse(orig.replyTo).map { it.email }.filter { it.isNotBlank() }
            .ifEmpty { listOf(orig.fromEmail) }
        val to = if (orig.isOutgoing) orig.to else replyTo
        return when (mode) {
            "REPLY" -> d.copy(to = to.joinToString(", "), subject = reSubject, quotedText = quoteText, quotedHtml = quoteHtml)
            "REPLY_ALL" -> {
                val excluded = (Addresses.emailsOnly(to) + listOfNotNull(me?.email)).map { it.lowercase() }.toSet()
                val cc = Addresses.emailsOnly(if (orig.isOutgoing) orig.cc else orig.to + orig.cc)
                    .filterNot { it.lowercase() in excluded }.distinctBy { it.lowercase() }
                d.copy(to = to.joinToString(", "), cc = cc.joinToString(", "), showCc = cc.isNotEmpty(),
                    subject = reSubject, quotedText = quoteText, quotedHtml = quoteHtml)
            }
            "NUDGE" -> d.copy(
                to = orig.to.joinToString(", "), cc = orig.cc.joinToString(", "), showCc = orig.cc.isNotEmpty(),
                subject = reSubject, body = "Hi — just following up on this. Let me know when you get a chance!",
                quotedText = quoteText, quotedHtml = quoteHtml,
            )
            "FORWARD" -> {
                val fwdHeader = "---------- Forwarded message ----------\nFrom: ${orig.displayFrom} <${orig.fromEmail}>\n" +
                    "Date: ${fullTime(orig.dateMillis)}\nSubject: ${orig.subject}\nTo: ${orig.to.joinToString()}\n"
                // Only this message's attachments, never attachments from other messages in the thread.
                val originals = repo.observeThreadAttachments(orig.threadKey).first()
                    .filter { it.messageKey == orig.key }.map {
                        LocalAttachment(name = it.filename.safeName(), mime = it.mimeType.safeMime(),
                            size = it.size.coerceAtLeast(0L), originalId = it.id)
                    }
                d.copy(
                    subject = if (orig.subject.startsWith("fwd:", true)) orig.subject else "Fwd: ${orig.subject}",
                    isForward = true, quotedText = fwdHeader + "\n" + orig.bodyText,
                    quotedHtml = "<br><div>${HtmlText.escape(fwdHeader).replace("\n", "<br>")}</div>" +
                        (orig.bodyHtml ?: HtmlText.escape(orig.bodyText).replace("\n", "<br>")),
                    files = originals, originalAttachmentsMissing = orig.hasAttachments && originals.isEmpty(),
                )
            }
            else -> d
        }
    }

    private fun stopQueuedSave() {
        saveGeneration++
        saveJob?.cancel()
        saveJob = null
    }

    /** Serialize writes and supersede any queued autosave before a critical operation. */
    private suspend fun persistNow(draft: LocalDraft) {
        stopQueuedSave()
        saveLock.withLock { withContext(Dispatchers.IO) { store.save(draft) } }
        state.update { it.copy(storageError = null) }
    }

    private fun queueSave(immediate: Boolean = false) {
        stopQueuedSave()
        val generation = saveGeneration
        val draft = state.value.draft
        saveJob = viewModelScope.launch {
            try {
                if (!immediate) delay(180)
                saveLock.withLock {
                    if (generation == saveGeneration) withContext(Dispatchers.IO) { store.save(draft) }
                }
                if (generation == saveGeneration) state.update { it.copy(storageError = null) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == saveGeneration) state.update {
                    it.copy(storageError = "Draft couldn't be saved locally. Keep this screen open and try again.")
                }
            }
        }
    }

    fun saveOnBackground() {
        if (state.value.hasEdits && !state.value.locked && !state.value.done) queueSave(immediate = true)
    }

    fun edit(f: (LocalDraft) -> LocalDraft) {
        if (!state.value.editable) return
        val next = f(state.value.draft)
        if (next == state.value.draft) return
        state.update { it.copy(draft = next.copy(updatedAt = System.currentTimeMillis()), hasEdits = true) }
        queueSave()
    }

    fun clearError() = state.update { it.copy(error = null) }

    /** Close/back save the local draft; only the explicit discard action deletes it. */
    fun close() {
        val s = state.value
        if (s.locked || s.done) return
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                if (s.hasEdits) persistNow(s.draft)
                state.update { it.copy(busy = false, done = true) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(busy = false, storageError = "Draft couldn't be saved. Try again before closing.") }
            }
        }
    }

    fun discard() {
        val s = state.value
        if (s.locked || s.done) return
        state.update { it.copy(busy = true) }
        stopQueuedSave()
        viewModelScope.launch {
            try {
                saveLock.withLock { withContext(Dispatchers.IO) { store.delete(s.draft.id) } }
                state.update { it.copy(busy = false, done = true) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(busy = false, error = "Couldn't discard the local draft. Try again.") }
            }
        }
    }

    fun openDraft(id: String) {
        val s = state.value
        if (!s.ready || s.locked || s.done) return
        if (!DraftSessions.claim(id)) {
            state.update { it.copy(error = "That draft is already open in another composer") }
            return
        }
        state.update { it.copy(busy = true) }
        clearSuggestions()
        viewModelScope.launch {
            try {
                if (s.hasEdits) persistNow(s.draft)
                val saved = withContext(Dispatchers.IO) { store.list() }
                val next = saved.drafts.firstOrNull { it.id == id } ?: error("Saved draft no longer available")
                activeDraftId?.let(DraftSessions::release)
                activeDraftId = next.id
                savedState["localDraftId"] = next.id
                state.update {
                    it.copy(draft = next, savedDrafts = saved.drafts.filterNot { draft -> draft.id == next.id },
                        unreadableDrafts = saved.unreadable, hasEdits = true, busy = false, storageError = null, error = null)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(busy = false, error = e.message ?: "Couldn't open saved draft") }
            } finally {
                if (activeDraftId != id) DraftSessions.release(id)
            }
        }
    }

    override fun onCleared() {
        activeDraftId?.let(DraftSessions::release)
        activeDraftId = null
        super.onCleared()
    }

    private fun recipientValue(d: LocalDraft, name: String) = when (name) { "cc" -> d.cc; "bcc" -> d.bcc; else -> d.to }

    fun typeRecipients(field: String, value: String) {
        if (!state.value.editable) return
        edit { when (field) { "cc" -> it.copy(cc = value); "bcc" -> it.copy(bcc = value); else -> it.copy(to = value) } }
        val token = value.substringAfterLast(',').substringAfterLast(';').trim()
        clearSuggestions()
        if (token.length < 2) return
        val id = state.value.draft.id
        suggestJob = viewModelScope.launch {
            delay(120)
            val found = try { repo.suggestContacts(token) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            if (state.value.editable && state.value.draft.id == id && recipientValue(state.value.draft, field) == value) {
                state.update { it.copy(suggestFor = field, suggestions = found) }
            }
        }
    }

    fun pickSuggestion(c: com.trimail.domain.model.Contact) {
        val s = state.value
        if (!s.editable) return
        val field = s.suggestFor ?: return
        val current = recipientValue(s.draft, field)
        val cut = maxOf(current.lastIndexOf(','), current.lastIndexOf(';'))
        val head = if (cut >= 0) current.substring(0, cut + 1) + " " else ""
        val next = head + c.formatted + ", "
        edit { when (field) { "cc" -> it.copy(cc = next); "bcc" -> it.copy(bcc = next); else -> it.copy(to = next) } }
        clearSuggestions()
    }

    fun clearSuggestions() {
        suggestJob?.cancel()
        state.update { it.copy(suggestFor = null, suggestions = emptyList()) }
    }

    fun addFiles(uris: List<Uri>) {
        val s = state.value
        if (!s.editable || uris.isEmpty()) return
        state.update { it.copy(busy = true) }
        clearSuggestions()
        viewModelScope.launch {
            val errors = mutableListOf<String>()
            var updated = s.draft
            try {
                // Flush old metadata before making new blobs, so an autosave can't prune them.
                if (s.hasEdits) persistNow(s.draft) else stopQueuedSave()
                val added = saveLock.withLock {
                    withContext(Dispatchers.IO) {
                        var remaining = MAX_ATTACHMENTS_BYTES - s.draft.files.sumOf { it.size }
                        uris.mapNotNull { uri ->
                            try {
                                var name = "attachment"
                                var declaredSize: Long? = null
                                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                                    null, null, null)?.use { c ->
                                    if (c.moveToFirst()) {
                                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                                        if (ni >= 0) name = c.getString(ni) ?: name
                                        if (si >= 0 && !c.isNull(si)) declaredSize = c.getLong(si).takeIf { it >= 0 }
                                    }
                                }
                                val file = store.importFile(s.draft.id, name, context.contentResolver.getType(uri)
                                    ?: "application/octet-stream", remaining, declaredSize) { context.contentResolver.openInputStream(uri) }
                                remaining -= file.size
                                file
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                errors += e.message ?: "Couldn't attach file"
                                null
                            }
                        }
                    }
                }
                if (added.isNotEmpty()) {
                    updated = s.draft.copy(files = s.draft.files + added, updatedAt = System.currentTimeMillis())
                    persistNow(updated)
                }
                state.update { it.copy(draft = updated, busy = false, hasEdits = s.hasEdits || added.isNotEmpty(),
                    error = errors.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Some files were not attached: ")) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(draft = updated, busy = false, hasEdits = s.hasEdits || updated != s.draft,
                    storageError = "Couldn't save attachments to the local draft. Try saving again.") }
            }
        }
    }

    /** Explicitly allow another attempt only after the user has checked Sent for the original. */
    fun allowRetry() {
        val s = state.value
        if (!s.draft.deliveryUncertain || s.locked) return
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val unlocked = s.draft.copy(deliveryUncertain = false, updatedAt = System.currentTimeMillis())
            try {
                persistNow(unlocked)
                state.update { it.copy(draft = unlocked, busy = false, hasEdits = true) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(busy = false, storageError = "Can't update local draft. Sending remains locked.") }
            }
        }
    }

    fun undoSend() {
        if (state.value.countdown == null) return
        sendJob?.cancel()
        state.update { it.copy(countdown = null, hasEdits = true) }
        queueSave(immediate = true)
    }

    private fun validate(d: LocalDraft, accounts: List<MailAccount>) {
        require(accounts.any { it.id == d.fromId }) { "Pick an available account to send from" }
        val to = ComposeRecipients.parse(d.to)
        val cc = ComposeRecipients.parse(d.cc)
        val bcc = ComposeRecipients.parse(d.bcc)
        require(to.isNotEmpty() || cc.isNotEmpty() || bcc.isNotEmpty()) { "Add at least one recipient" }
        require(d.subject.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Subject contains an invalid line break" }
        require(!d.originalAttachmentsMissing) { "Original attachments unavailable; confirm forwarding without them" }
        require(d.files.sumOf { it.size } <= MAX_ATTACHMENTS_BYTES) { "Attachments exceed the 15 MB total limit" }
    }

    fun send() {
        val s = state.value
        if (!s.editable) return
        try { validate(s.draft, s.accounts) }
        catch (e: IllegalArgumentException) {
            state.update { it.copy(error = e.message ?: "Check the message details") }
            return
        }
        // Snapshot ALL fields and lock editing before the first suspension, including attachment removal.
        val snapshot = s.draft.copy(updatedAt = System.currentTimeMillis())
        clearSuggestions()
        state.update { it.copy(draft = snapshot, countdown = UNDO_SECONDS, error = null, hasEdits = true) }
        sendJob = viewModelScope.launch {
            try {
                persistNow(snapshot)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(countdown = null, storageError = "Couldn't save this draft. Message not sent.") }
                return@launch
            }
            for (left in UNDO_SECONDS downTo 1) {
                state.update { it.copy(countdown = left) }
                delay(1000)
            }
            state.update { it.copy(countdown = null, sending = true) }
            sendNow(snapshot)
        }
    }

    private suspend fun sendNow(snapshot: LocalDraft) {
        var contactedProvider = false
        try {
            val files = mutableListOf<OutgoingAttachment>()
            var remaining = MAX_ATTACHMENTS_BYTES
            for (f in snapshot.files) {
                val data = if (f.originalId != null) {
                    val downloaded = repo.downloadAttachment(f.originalId)
                    withContext(Dispatchers.IO) {
                        readLimited(downloaded, remaining).also {
                            // A provider may report encoded rather than decoded size, but a nonempty
                            // remote attachment must never become an empty file in the forwarded message.
                            if (it.isEmpty() && f.size > 0) throw IOException("Original attachment unavailable: ${f.name}")
                        }
                    }
                } else withContext(Dispatchers.IO) { store.readFile(snapshot.id, f, remaining) }
                remaining -= data.size
                files += OutgoingAttachment(f.name, f.mime, data)
            }
            val quoteT = if (snapshot.includeQuote && snapshot.quotedText.isNotBlank()) "\n\n" + snapshot.quotedText else ""
            val quoteH = if (snapshot.includeQuote) snapshot.quotedHtml else ""
            val outgoing = Draft(
                fromAccountId = requireNotNull(snapshot.fromId), to = ComposeRecipients.parse(snapshot.to),
                cc = ComposeRecipients.parse(snapshot.cc), bcc = ComposeRecipients.parse(snapshot.bcc),
                subject = snapshot.subject, bodyText = LiteMarkdown.toPlain(snapshot.body) + quoteT,
                bodyHtml = LiteMarkdown.toHtml(snapshot.body) + quoteH, attachments = files,
                inReplyToKey = snapshot.replyKey, isForward = snapshot.isForward,
            )
            // A crash after this point leaves a durable "delivery uncertain" draft. Never auto-resend.
            val attempted = snapshot.copy(deliveryUncertain = true)
            persistNow(attempted)
            state.update { it.copy(draft = attempted) }
            contactedProvider = true
            repo.send(outgoing)
            try {
                saveLock.withLock { withContext(Dispatchers.IO) { store.delete(snapshot.id) } }
                state.update { it.copy(sending = false, done = true) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.update { it.copy(sending = false, error = "Mail was sent, but local cleanup failed. Discard this copy; do not resend.") }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            state.update {
                it.copy(sending = false, error = if (contactedProvider) {
                    "Delivery not confirmed. Check Sent before retrying. ${e.message.orEmpty()}"
                } else "Message not sent. ${e.message ?: "Check attachments or storage and try again."}")
            }
        }
    }

    private companion object { const val UNDO_SECONDS = 5 }
}

@Composable
fun ComposeScreen(onDone: () -> Unit, vm: ComposeViewModel = hiltViewModel()) {
    val s by vm.state.collectAsState()
    val d = s.draft
    val editable = s.editable
    val snackbar = remember { SnackbarHostState() }
    var body by remember(d.id, s.ready) { mutableStateOf(TextFieldValue(d.body, TextRange(d.body.length))) }
    var showSaved by remember { mutableStateOf(false) }
    var showFullQuote by remember(d.id) { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmRetry by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { vm.addFiles(it) }

    LaunchedEffect(s.done) { if (s.done) onDone() }
    androidx.activity.compose.BackHandler { vm.close() }
    LaunchedEffect(s.error) { s.error?.let { snackbar.showSnackbar(it); vm.clearError() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.saveOnBackground() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun changeBody(value: TextFieldValue) {
        if (!editable) return
        body = value
        vm.edit { it.copy(body = value.text) }
        vm.clearSuggestions()
    }
    fun wrap(prefix: String, suffix: String = prefix) {
        val sel = body.selection
        val t = body.text
        val next = t.substring(0, sel.min) + prefix + t.substring(sel.min, sel.max) + suffix + t.substring(sel.max)
        changeBody(TextFieldValue(next, TextRange(sel.max + prefix.length + if (sel.collapsed) 0 else suffix.length)))
    }
    fun bullet() {
        val t = body.text
        val lineStart = t.lastIndexOf('\n', (body.selection.min - 1).coerceAtLeast(0)).let { if (it < 0 || body.selection.min == 0) 0 else it + 1 }
        changeBody(TextFieldValue(t.substring(0, lineStart) + "- " + t.substring(lineStart), TextRange(body.selection.max + 2)))
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard draft?") },
            text = { Text("This removes the saved message and its private attachment copies from this device.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; vm.discard() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep draft") } },
        )
    }
    if (confirmRetry) {
        AlertDialog(
            onDismissRequest = { confirmRetry = false },
            title = { Text("Check Sent before retrying") },
            text = { Text("The provider may have accepted this message. Check the sending account's Sent folder before unlocking the draft. Retrying may deliver a duplicate.") },
            confirmButton = { TextButton(onClick = { confirmRetry = false; vm.allowRetry() }) { Text("I've checked — unlock") } },
            dismissButton = { TextButton(onClick = { confirmRetry = false }) { Text("Keep locked") } },
        )
    }

    val deck = Deck.colors
    val from = s.accounts.firstOrNull { it.id == d.fromId }
    val accent = from?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = deck.card, unfocusedContainerColor = deck.card,
        focusedBorderColor = accent, unfocusedBorderColor = deck.border,
    )

    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = deck.background,
        topBar = {
            Column(Modifier.fillMaxWidth().background(deck.background).statusBarsPadding()) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    val compact = maxWidth < 300.dp
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DeckIconButton(Icons.Default.Close, "Save and close", vm::close, enabled = !s.locked)
                        Text(
                            if (d.replyKey != null && !d.isForward) "Reply" else if (d.isForward) "Forward" else if (compact) "New" else "New message",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (!s.locked && s.ready) DeckIconButton(Icons.Default.AttachFile, "Attach", { picker.launch("*/*") }, enabled = editable)
                        if (s.countdown != null) {
                            PillButton("Undo · ${s.countdown}", vm::undoSend, icon = Icons.AutoMirrored.Filled.Undo, color = Color(0xFFF59E0B), filled = true)
                        } else if (s.sending || s.busy) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                        } else if (compact) {
                            DeckIconButton(Icons.AutoMirrored.Filled.Send, "Send", vm::send, tint = accent, enabled = editable)
                        } else {
                            PillButton("Send", vm::send, icon = Icons.AutoMirrored.Filled.Send, color = accent, filled = true, enabled = editable)
                        }
                    }
                }
                val status = when {
                    s.countdown != null -> "Message queued · Undo to return to editing"
                    s.sending -> "Preparing or sending message…"
                    s.busy -> "Working on your draft…"
                    else -> null
                }
                if (status != null) Text(
                    status, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!s.ready) {
                    DeckCard(modifier = Modifier.fillMaxWidth()) {
                        if (s.loadError == null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                Text("Opening composer…", color = deck.textMuted)
                            }
                        } else {
                            Text("Couldn't open composer", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                            Text(s.loadError.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                            PillButton("Retry opening", vm::openComposer, color = accent, enabled = !s.locked)
                        }
                    }
                } else {
                    if (s.savedDrafts.isNotEmpty() || s.unreadableDrafts > 0) {
                        DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Saved drafts (${s.savedDrafts.size})", fontWeight = FontWeight.Bold)
                                    Text("Stored on this device only", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                                }
                                if (s.savedDrafts.isNotEmpty()) {
                                    PillButton(if (showSaved) "Hide" else "Open", { showSaved = !showSaved }, color = accent, enabled = !s.locked)
                                }
                            }
                            if (s.unreadableDrafts > 0) {
                                Text("${s.unreadableDrafts} saved draft(s) couldn't be read; their files have been retained.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (showSaved) s.savedDrafts.forEach { saved ->
                                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(Deck.cardShape).clickable(enabled = !s.locked) {
                                        showSaved = false; vm.openDraft(saved.id)
                                    }.padding(vertical = 8.dp)
                                ) {
                                    Text(saved.subject.ifBlank { "(No subject)" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(saved.to.ifBlank { saved.bcc.ifBlank { saved.cc } }.ifBlank { "No recipient" },
                                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(if (saved.deliveryUncertain) "Delivery not confirmed · Check Sent" else fullTime(saved.updatedAt),
                                        color = if (saved.deliveryUncertain) MaterialTheme.colorScheme.error else deck.textMuted,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (s.storageError != null) {
                        Text(s.storageError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (d.deliveryUncertain) {
                        DeckCard(modifier = Modifier.fillMaxWidth(), tint = Color(0xFFF59E0B), contentPadding = 12.dp) {
                            Text("Delivery not confirmed", fontWeight = FontWeight.Bold)
                            Text("Do not resend until you've checked Sent on the sending account. Close to keep this draft.",
                                style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                            PillButton("Check Sent · Unlock", { confirmRetry = true }, color = Color(0xFFF59E0B), enabled = !s.locked)
                        }
                    }
                    DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                        Text("SEND FROM", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = deck.textMuted)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            s.accounts.forEach { a ->
                                PillButton(a.label, { vm.edit { it.copy(fromId = a.id) } }, color = AccountColors.of(a.colorIndex), filled = a.id == d.fromId, enabled = editable)
                            }
                        }
                        if (from != null) {
                            Text(from.email, style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(top = 8.dp))
                        } else {
                            Text("Pick an available sending account.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    val recipientKeyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next)
                    OutlinedTextField(
                        value = d.to, onValueChange = { v -> vm.typeRecipients("to", v) }, enabled = editable,
                        label = { Text("To") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        shape = Deck.cardShape, colors = fieldColors, keyboardOptions = recipientKeyboard,
                    )
                    if (editable && s.suggestFor == "to") Suggestions(s.suggestions, vm::pickSuggestion)
                    // Never hide populated Cc/Bcc recipients: the user needs to review them before sending.
                    if (d.cc.isBlank() && d.bcc.isBlank()) {
                        TextButton(onClick = { vm.edit { it.copy(showCc = !it.showCc) }; vm.clearSuggestions() }, enabled = editable) {
                            Text(if (d.showCc) "Hide Cc/Bcc" else "Add Cc/Bcc")
                        }
                    }
                    if (d.showCc || d.cc.isNotBlank() || d.bcc.isNotBlank()) {
                        OutlinedTextField(
                            value = d.cc, onValueChange = { v -> vm.typeRecipients("cc", v) }, label = { Text("Cc") }, enabled = editable,
                            singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors, keyboardOptions = recipientKeyboard,
                        )
                        if (editable && s.suggestFor == "cc") Suggestions(s.suggestions, vm::pickSuggestion)
                        OutlinedTextField(
                            value = d.bcc, onValueChange = { v -> vm.typeRecipients("bcc", v) }, label = { Text("Bcc") }, enabled = editable,
                            singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors, keyboardOptions = recipientKeyboard,
                        )
                        if (editable && s.suggestFor == "bcc") Suggestions(s.suggestions, vm::pickSuggestion)
                    }
                    OutlinedTextField(
                        value = d.subject, onValueChange = { v -> vm.edit { it.copy(subject = v) }; vm.clearSuggestions() }, label = { Text("Subject") }, enabled = editable,
                        singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                    Row(
                        Modifier.clip(Deck.pillShape).background(deck.elevated).border(1.dp, deck.border, Deck.pillShape).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { wrap("**") }, enabled = editable) { Icon(Icons.Default.FormatBold, "Bold") }
                        IconButton(onClick = { wrap("*") }, enabled = editable) { Icon(Icons.Default.FormatItalic, "Italic") }
                        IconButton(onClick = { bullet() }, enabled = editable) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Bullet") }
                        IconButton(onClick = { wrap("[", "](https://)") }, enabled = editable) { Icon(Icons.Default.Link, "Link") }
                    }
                    OutlinedTextField(
                        value = body, onValueChange = ::changeBody, placeholder = { Text("Write your message…") }, enabled = editable,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 520.dp), shape = Deck.containerShape, colors = fieldColors,
                    )
                    if (d.files.isNotEmpty()) {
                        DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 8.dp) {
                            d.files.forEachIndexed { index, f ->
                                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.AttachFile, null, tint = accent)
                                    Column(Modifier.weight(1f)) {
                                        Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("${formatSize(f.size)}${if (f.originalId != null) " · Original attachment" else ""}", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                                    }
                                    IconButton(onClick = { vm.edit { it.copy(files = it.files - f) } }, enabled = editable) {
                                        Icon(Icons.Default.Close, "Remove ${f.name}")
                                    }
                                }
                            }
                        }
                    }
                    val attachedBytes = d.files.sumOf { it.size }
                    Text(
                        "${if (attachedBytes == 0L) "0 B" else formatSize(attachedBytes)} attached · 15 MB total limit",
                        color = if (attachedBytes > MAX_ATTACHMENTS_BYTES) MaterialTheme.colorScheme.error else deck.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (d.originalAttachmentsMissing) {
                        DeckCard(modifier = Modifier.fillMaxWidth(), tint = Color(0xFFF59E0B), contentPadding = 12.dp) {
                            Text("Original attachments unavailable", fontWeight = FontWeight.Bold)
                            Text("TriMail couldn't find this message's attachments. You can attach them manually or continue without them.",
                                style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                            PillButton("Continue without originals", { vm.edit { it.copy(originalAttachmentsMissing = false) } },
                                color = Color(0xFFF59E0B), enabled = editable)
                        }
                    }
                    if (d.quotedText.isNotBlank()) {
                        DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (d.isForward) "Forwarded message" else "Quoted text",
                                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                PillButton(if (d.includeQuote) "Remove" else "Include",
                                    { vm.edit { it.copy(includeQuote = !it.includeQuote) } }, color = deck.textMuted, enabled = editable)
                            }
                            if (d.includeQuote) {
                                Text(
                                    if (showFullQuote || d.quotedText.length <= 1500) d.quotedText else d.quotedText.take(1500) + "…",
                                    style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(top = 10.dp),
                                )
                                if (d.quotedText.length > 1500) TextButton(onClick = { showFullQuote = !showFullQuote }) {
                                    Text(if (showFullQuote) "Show preview" else "Show full quoted text")
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (s.hasEdits) "Your draft autosaves locally" else "Drafts stay on this device",
                            style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.weight(1f))
                        TextButton(onClick = { confirmDiscard = true }, enabled = !s.locked) {
                            Text("Discard draft", color = if (s.locked) deck.textMuted else MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}

/** Address suggestions under a recipient field: tap one to add it. */
@Composable
private fun Suggestions(list: List<com.trimail.domain.model.Contact>, onPick: (com.trimail.domain.model.Contact) -> Unit) {
    if (list.isEmpty()) return
    DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 6.dp) {
        list.forEach { c ->
            Column(
                Modifier.fillMaxWidth().clip(Deck.cardShape).clickable { onPick(c) }.padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(c.name.ifBlank { c.email }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (c.name.isNotBlank()) Text(c.email, style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
