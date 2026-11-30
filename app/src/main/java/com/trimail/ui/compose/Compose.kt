package com.trimail.ui.compose

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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

data class PickedFile(val uri: Uri, val name: String, val mime: String, val size: Long)

data class ComposeState(
    val accounts: List<MailAccount> = emptyList(),
    val fromId: String? = null,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val showCc: Boolean = false,
    val subject: String = "",
    val initialBody: String = "",
    val quotedText: String = "",
    val quotedHtml: String = "",
    val includeQuote: Boolean = true,
    val replyKey: String? = null,
    val isForward: Boolean = false,
    val files: List<PickedFile> = emptyList(),
    val sending: Boolean = false,
    val error: String? = null,
    val done: Boolean = false,
    val ready: Boolean = false,
    /** Seconds left before the email actually goes (Undo send window); null when not counting down. */
    val countdown: Int? = null,
    /** Address suggestions for the field being typed in ("to" / "cc" / "bcc"). */
    val suggestFor: String? = null,
    val suggestions: List<com.trimail.domain.model.Contact> = emptyList(),
)

@HiltViewModel
class ComposeViewModel @Inject constructor(
    savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val repo: MailRepository,
    private val accountRepo: AccountRepository,
) : ViewModel() {

    val state = MutableStateFlow(ComposeState())

    init {
        val mode = savedState.get<String>("mode") ?: "NEW"
        val key = savedState.get<String>("key")
        val to = savedState.get<String>("to")
        val subject = savedState.get<String>("subject")
        viewModelScope.launch {
            val accounts = accountRepo.getAccounts()
            var s = ComposeState(accounts = accounts, fromId = accounts.firstOrNull()?.id, to = to.orEmpty(), subject = subject.orEmpty())
            val orig = key?.let { repo.getMessage(it) }
            if (orig != null) {
                val me = accounts.firstOrNull { it.id == orig.accountId }
                // "Send From" defaults to whichever account received the original.
                s = s.copy(fromId = orig.accountId, replyKey = orig.key)
                val header = "On ${fullTime(orig.dateMillis)}, ${orig.displayFrom} <${orig.fromEmail}> wrote:"
                val quoteText = header + "\n" + orig.bodyText.lines().joinToString("\n") { "> $it" }
                val quoteHtml = "<br><div>${HtmlText.escape(header)}</div><blockquote style=\"margin:0 0 0 .8ex;border-left:2px solid #ccc;padding-left:1ex\">" +
                    (orig.bodyHtml ?: HtmlText.escape(orig.bodyText).replace("\n", "<br>")) + "</blockquote>"
                fun reSubject() = if (orig.subject.startsWith("re:", true)) orig.subject else "Re: ${orig.subject}"
                s = when (mode) {
                    "REPLY" -> s.copy(to = if (orig.isOutgoing) orig.to.joinToString(", ") else orig.fromEmail, subject = reSubject(), quotedText = quoteText, quotedHtml = quoteHtml)
                    "REPLY_ALL" -> {
                        val mine = me?.email.orEmpty()
                        val others = (orig.to + orig.cc).filterNot { it.contains(mine, ignoreCase = true) }
                        s.copy(
                            to = if (orig.isOutgoing) orig.to.joinToString(", ") else orig.fromEmail,
                            cc = if (orig.isOutgoing) orig.cc.joinToString(", ") else others.joinToString(", "),
                            showCc = others.isNotEmpty(), subject = reSubject(), quotedText = quoteText, quotedHtml = quoteHtml,
                        )
                    }
                    "NUDGE" -> s.copy(
                        to = orig.to.joinToString(", "), cc = orig.cc.joinToString(", "), showCc = orig.cc.isNotEmpty(),
                        subject = reSubject(),
                        initialBody = "Hi — just following up on this. Let me know when you get a chance!",
                        quotedText = quoteText, quotedHtml = quoteHtml,
                    )
                    "FORWARD" -> {
                        val fwdHeader = "---------- Forwarded message ----------\nFrom: ${orig.displayFrom} <${orig.fromEmail}>\n" +
                            "Date: ${fullTime(orig.dateMillis)}\nSubject: ${orig.subject}\nTo: ${orig.to.joinToString()}\n"
                        s.copy(
                            subject = if (orig.subject.startsWith("fwd:", true)) orig.subject else "Fwd: ${orig.subject}",
                            isForward = true,
                            quotedText = fwdHeader + "\n" + orig.bodyText,
                            quotedHtml = "<br><div>${HtmlText.escape(fwdHeader).replace("\n", "<br>")}</div>" +
                                (orig.bodyHtml ?: HtmlText.escape(orig.bodyText).replace("\n", "<br>")),
                        )
                    }
                    else -> s
                }
            }
            state.value = s.copy(ready = true)
        }
    }

    fun update(f: (ComposeState) -> ComposeState) = state.update(f)

    private var suggestJob: kotlinx.coroutines.Job? = null

    /** Updates a recipient field and looks up matches for the address being typed (the part after the last comma). */
    fun typeRecipients(field: String, value: String) {
        state.update {
            when (field) { "cc" -> it.copy(cc = value); "bcc" -> it.copy(bcc = value); else -> it.copy(to = value) }
        }
        val token = value.substringAfterLast(',').substringAfterLast(';').trim()
        suggestJob?.cancel()
        if (token.length < 2) { state.update { it.copy(suggestFor = null, suggestions = emptyList()) }; return }
        suggestJob = viewModelScope.launch {
            kotlinx.coroutines.delay(120)
            val found = runCatching { repo.suggestContacts(token) }.getOrDefault(emptyList())
            state.update { it.copy(suggestFor = field, suggestions = found) }
        }
    }

    fun pickSuggestion(c: com.trimail.domain.model.Contact) {
        val s = state.value
        val field = s.suggestFor ?: return
        val current = when (field) { "cc" -> s.cc; "bcc" -> s.bcc; else -> s.to }
        val cut = maxOf(current.lastIndexOf(','), current.lastIndexOf(';'))
        val head = if (cut >= 0) current.substring(0, cut + 1) + " " else ""
        val next = head + c.formatted + ", "
        state.update {
            when (field) { "cc" -> it.copy(cc = next); "bcc" -> it.copy(bcc = next); else -> it.copy(to = next) }
                .copy(suggestFor = null, suggestions = emptyList())
        }
    }

    fun clearSuggestions() {
        if (state.value.suggestFor != null) state.update { it.copy(suggestFor = null, suggestions = emptyList()) }
    }

    private var sendJob: kotlinx.coroutines.Job? = null

    /** Cancels a send during the Undo window; the message stays open for editing. */
    fun undoSend() {
        sendJob?.cancel()
        sendJob = null
        state.update { it.copy(countdown = null) }
    }

    fun addFiles(uris: List<Uri>) {
        val picked = uris.mapNotNull { uri ->
            runCatching {
                var name = "attachment"
                var size = 0L
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0) size = c.getLong(si)
                    }
                }
                PickedFile(uri, name, context.contentResolver.getType(uri) ?: "application/octet-stream", size)
            }.getOrNull()
        }
        state.update { it.copy(files = it.files + picked) }
    }

    private fun split(s: String) = s.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    fun send(body: String) {
        val s0 = state.value
        if (s0.fromId == null) return state.update { it.copy(error = "Add an account first") }
        if (split(s0.to).isEmpty()) return state.update { it.copy(error = "Add at least one recipient") }
        if (sendJob != null) return
        // Undo send: a short countdown before anything leaves the phone.
        sendJob = viewModelScope.launch {
            for (left in UNDO_SECONDS downTo 1) {
                state.update { it.copy(countdown = left) }
                kotlinx.coroutines.delay(1000)
            }
            state.update { it.copy(countdown = null) }
            sendNow(body)
            sendJob = null
        }
    }

    private companion object { const val UNDO_SECONDS = 5 }

    private suspend fun sendNow(body: String) {
        val s = state.value
        val from = s.fromId ?: return
        state.update { it.copy(sending = true, error = null) }
        run {
            runCatching {
                val files = withContext(Dispatchers.IO) {
                    s.files.map { f ->
                        val bytes = context.contentResolver.openInputStream(f.uri)?.use { it.readBytes() } ?: ByteArray(0)
                        OutgoingAttachment(f.name, f.mime, bytes)
                    }
                }
                val quoteT = if (s.includeQuote && s.quotedText.isNotBlank()) "\n\n" + s.quotedText else ""
                val quoteH = if (s.includeQuote) s.quotedHtml else ""
                repo.send(
                    Draft(
                        fromAccountId = from, to = split(s.to), cc = split(s.cc), bcc = split(s.bcc),
                        subject = s.subject, bodyText = LiteMarkdown.toPlain(body) + quoteT,
                        bodyHtml = LiteMarkdown.toHtml(body) + quoteH, attachments = files,
                        inReplyToKey = s.replyKey, isForward = s.isForward,
                    )
                )
            }.onSuccess { state.update { it.copy(sending = false, done = true) } }
                .onFailure { e -> state.update { it.copy(sending = false, error = e.message ?: "Send failed") } }
        }
    }
}

@Composable
fun ComposeScreen(onDone: () -> Unit, vm: ComposeViewModel = hiltViewModel()) {
    val s by vm.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var body by remember { mutableStateOf(TextFieldValue("")) }
    var bodyInit by remember { mutableStateOf(false) }
    var fromMenu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { vm.addFiles(it) }

    LaunchedEffect(s.ready) {
        if (s.ready && !bodyInit) {
            body = TextFieldValue(s.initialBody, TextRange(s.initialBody.length)); bodyInit = true
        }
    }
    LaunchedEffect(s.done) { if (s.done) onDone() }
    androidx.activity.compose.BackHandler(enabled = s.countdown != null || s.sending) {}
    LaunchedEffect(s.error) { s.error?.let { snackbar.showSnackbar(it); vm.update { st -> st.copy(error = null) } } }

    fun wrap(prefix: String, suffix: String = prefix) {
        val sel = body.selection
        val t = body.text
        val newText = t.substring(0, sel.min) + prefix + t.substring(sel.min, sel.max) + suffix + t.substring(sel.max)
        body = TextFieldValue(newText, TextRange(sel.max + prefix.length + if (sel.collapsed) 0 else suffix.length))
    }

    fun bullet() {
        val t = body.text
        val lineStart = t.lastIndexOf('\n', (body.selection.min - 1).coerceAtLeast(0)).let { if (it < 0 || body.selection.min == 0) 0 else it + 1 }
        body = TextFieldValue(t.substring(0, lineStart) + "- " + t.substring(lineStart), TextRange(body.selection.max + 2))
    }

    val deck = Deck.colors
    val from = s.accounts.firstOrNull { it.id == s.fromId }
    val accent = from?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = deck.card, unfocusedContainerColor = deck.card,
        focusedBorderColor = accent, unfocusedBorderColor = deck.border,
    )

    Scaffold(
        containerColor = deck.background,
        topBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(deck.background)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // During the Undo window, leaving would cancel the send, so Close/back wait for it.
                DeckIconButton(Icons.Default.Close, "Discard", { if (s.countdown == null && !s.sending) onDone() })
                Text(
                    if (s.replyKey != null && !s.isForward) "Reply" else if (s.isForward) "Forward" else "New message",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                )
                DeckIconButton(Icons.Default.AttachFile, "Attach", { picker.launch("*/*") })
                if (s.countdown != null) {
                    PillButton("Undo · ${s.countdown}", { vm.undoSend() }, icon = Icons.AutoMirrored.Filled.Undo, color = Color(0xFFF59E0B), filled = true)
                } else if (s.sending) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                } else {
                    PillButton("Send", { vm.send(body.text) }, icon = Icons.AutoMirrored.Filled.Send, color = accent, filled = true)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Send From — one pill per account, coloured by account; defaults to the account that received the original.
            DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                Text("SEND FROM", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = deck.textMuted)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.accounts.forEach { a ->
                        PillButton(a.label, { vm.update { it.copy(fromId = a.id) } }, color = AccountColors.of(a.colorIndex), filled = a.id == s.fromId)
                    }
                }
                from?.let {
                    Text(it.email, style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(top = 8.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = s.to, onValueChange = { v -> vm.typeRecipients("to", v) },
                    label = { Text("To") }, singleLine = true, modifier = Modifier.weight(1f),
                    shape = Deck.cardShape, colors = fieldColors,
                )
                Spacer(Modifier.width(8.dp))
                PillButton("Cc/Bcc", { vm.update { it.copy(showCc = !it.showCc) } }, color = deck.textMuted, filled = false)
            }
            if (s.suggestFor == "to") Suggestions(s.suggestions, vm::pickSuggestion)
            if (s.showCc) {
                OutlinedTextField(
                    value = s.cc, onValueChange = { v -> vm.typeRecipients("cc", v) }, label = { Text("Cc") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors,
                )
                if (s.suggestFor == "cc") Suggestions(s.suggestions, vm::pickSuggestion)
                OutlinedTextField(
                    value = s.bcc, onValueChange = { v -> vm.typeRecipients("bcc", v) }, label = { Text("Bcc") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors,
                )
                if (s.suggestFor == "bcc") Suggestions(s.suggestions, vm::pickSuggestion)
            }
            OutlinedTextField(
                value = s.subject, onValueChange = { v -> vm.update { it.copy(subject = v, suggestFor = null, suggestions = emptyList()) } }, label = { Text("Subject") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = Deck.cardShape, colors = fieldColors,
            )
            // Pill markdown toolbar (light markdown → HTML on send)
            Row(
                Modifier
                    .clip(Deck.pillShape)
                    .background(deck.elevated)
                    .border(1.dp, deck.border, Deck.pillShape)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { wrap("**") }) { Icon(Icons.Default.FormatBold, "Bold") }
                IconButton(onClick = { wrap("*") }) { Icon(Icons.Default.FormatItalic, "Italic") }
                IconButton(onClick = { bullet() }) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Bullet") }
                IconButton(onClick = { wrap("[", "](https://)") }) { Icon(Icons.Default.Link, "Link") }
            }
            OutlinedTextField(
                value = body, onValueChange = { body = it; vm.clearSuggestions() }, placeholder = { Text("Write your message…") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp), shape = Deck.containerShape, colors = fieldColors,
            )
            if (s.files.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.files.forEach { f ->
                        PillButton(
                            "${f.name} · ${formatSize(f.size)}  ✕", { vm.update { it.copy(files = it.files - f) } },
                            icon = Icons.Default.AttachFile, color = accent,
                        )
                    }
                }
            }
            if (s.quotedText.isNotBlank()) {
                DeckCard(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp), contentPadding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (s.isForward) "Forwarded message" else "Quoted text",
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                        )
                        PillButton(
                            if (s.includeQuote) "Remove" else "Include",
                            { vm.update { it.copy(includeQuote = !it.includeQuote) } }, color = deck.textMuted,
                        )
                    }
                    if (s.includeQuote) {
                        Text(
                            s.quotedText.take(1500), style = MaterialTheme.typography.bodySmall,
                            color = deck.textMuted, modifier = Modifier.padding(top = 10.dp),
                        )
                    }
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
                Text(c.name.ifBlank { c.email }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (c.name.isNotBlank()) Text(c.email, style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted, maxLines = 1)
            }
        }
    }
}
