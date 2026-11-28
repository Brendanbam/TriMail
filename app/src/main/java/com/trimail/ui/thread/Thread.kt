package com.trimail.ui.thread

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.ReplyAll
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Unsubscribe
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.Attachment
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.domain.util.HtmlText
import com.trimail.ui.components.MoveDialog
import com.trimail.ui.components.SnoozeDialog
import com.trimail.ui.components.HtmlMessageView
import com.trimail.ui.components.CategoryChip
import com.trimail.ui.components.LabelChip
import com.trimail.ui.components.fullTime
import com.trimail.ui.mailbox.ComposeNav
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.color
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ThreadViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: MailRepository,
    accountRepo: AccountRepository,
    settingsRepo: SettingsRepository,
) : ViewModel() {

    private val key = MutableStateFlow(savedState.get<String>("key"))

    val message = key.filterNotNull().flatMapLatest { repo.observeMessage(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val thread = message.flatMapLatest { m -> if (m == null) flowOf(emptyList()) else repo.observeThread(m.threadKey) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val attachments = message.flatMapLatest { m -> if (m == null) flowOf(emptyList()) else repo.observeThreadAttachments(m.threadKey) }
        .map { l -> l.groupBy { it.messageKey } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val accounts = accountRepo.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    /** Messages for which the user tapped "Show images". */
    val imagesAllowed = MutableStateFlow(setOf<String>())

    private val _events = MutableSharedFlow<ThreadEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    init {
        key.value?.let { markRead(it) }
    }

    fun load(k: String) {
        if (key.value == k) return
        key.value = k
        imagesAllowed.value = emptySet()
        markRead(k)
    }

    private fun markRead(k: String) = viewModelScope.launch {
        runCatching { if (repo.getMessage(k)?.isRead == false) repo.setRead(k, true) }
    }

    private fun act(done: String?, close: Boolean, block: suspend (String) -> Unit) {
        val k = key.value ?: return
        viewModelScope.launch {
            runCatching { block(k) }
                .onSuccess {
                    done?.let { _events.tryEmit(ThreadEvent.Message(it)) }
                    if (close) _events.tryEmit(ThreadEvent.Close)
                }
                .onFailure { _events.tryEmit(ThreadEvent.Message(it.message ?: "Failed")) }
        }
    }

    fun archive() = act("Archived", true) { repo.archive(it) }
    fun trash() = act("Moved to Trash", true) { repo.trash(it) }
    fun markUnread() = act("Marked unread", true) { repo.setRead(it, false) }
    fun togglePin() = act(null, false) { repo.setPinned(it, message.value?.pinned != true) }
    fun snooze(until: Long) = act("Snoozed", true) { repo.snooze(it, until) }
    fun move(target: MoveTarget) = act("Moved", target !is MoveTarget.ToCategory) { repo.move(it, target) }
    fun allowImages(msgKey: String) { imagesAllowed.value = imagesAllowed.value + msgKey }

    fun unsubscribe(msgKey: String) = viewModelScope.launch {
        when (val r = repo.unsubscribe(msgKey)) {
            is UnsubscribeOutcome.Done -> _events.tryEmit(ThreadEvent.Message(r.how))
            is UnsubscribeOutcome.Failed -> _events.tryEmit(ThreadEvent.Message(r.reason))
            is UnsubscribeOutcome.OpenUrl -> _events.tryEmit(ThreadEvent.OpenUrl(r.url))
        }
    }

    fun openAttachment(a: Attachment) = viewModelScope.launch {
        _events.tryEmit(ThreadEvent.Message("Downloading ${a.filename}…"))
        runCatching { repo.downloadAttachment(a.id) }
            .onSuccess { _events.tryEmit(ThreadEvent.OpenFile(it, a.mimeType)) }
            .onFailure { _events.tryEmit(ThreadEvent.Message("Download failed: ${it.message}")) }
    }
}

sealed interface ThreadEvent {
    data class Message(val text: String) : ThreadEvent
    data class OpenUrl(val url: String) : ThreadEvent
    data class OpenFile(val file: File, val mime: String) : ThreadEvent
    data object Close : ThreadEvent
}

@Composable
fun ThreadScreen(onBack: () -> Unit, onCompose: ComposeNav, vm: ThreadViewModel = hiltViewModel()) {
    ThreadContent(vm, onBack, onCompose)
}

@Composable
fun ThreadContent(vm: ThreadViewModel, onBack: (() -> Unit)?, onCompose: ComposeNav) {
    val message by vm.message.collectAsState()
    val thread by vm.thread.collectAsState()
    val attachments by vm.attachments.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val settings by vm.settings.collectAsState()
    val allowed by vm.imagesAllowed.collectAsState()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showSnooze by remember { mutableStateOf(false) }
    var showMove by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val accountMap = accounts.associateBy { it.id }

    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is ThreadEvent.Message -> snackbar.showSnackbar(e.text)
                is ThreadEvent.OpenUrl -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url))) }
                is ThreadEvent.OpenFile -> runCatching {
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", e.file)
                    ctx.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            e.file.name,
                        )
                    )
                }
                ThreadEvent.Close -> onBack?.invoke()
            }
        }
    }

    if (showSnooze) SnoozeDialog(onDismiss = { showSnooze = false }) { showSnooze = false; vm.snooze(it) }
    if (showMove) MoveDialog(onDismiss = { showMove = false }) { showMove = false; vm.move(it) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = vm::archive) { Icon(Icons.Default.Archive, "Archive") }
                    IconButton(onClick = vm::trash) { Icon(Icons.Default.Delete, "Delete") }
                    IconButton(onClick = { showSnooze = true }) { Icon(Icons.Default.Snooze, "Snooze") }
                    IconButton(onClick = vm::markUnread) { Icon(Icons.Default.MarkEmailUnread, "Mark unread") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (message?.pinned == true) "Unpin" else "Pin") },
                            leadingIcon = { Icon(Icons.Default.PushPin, null) },
                            onClick = { menu = false; vm.togglePin() },
                        )
                        DropdownMenuItem(
                            text = { Text("Move / recategorize") },
                            leadingIcon = { Icon(Icons.Default.DriveFileMove, null) },
                            onClick = { menu = false; showMove = true },
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val head = message
        if (head == null) {
            Text("Loading…", Modifier.padding(padding).padding(24.dp))
            return@Scaffold
        }
        val lastKey = thread.lastOrNull()?.key
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(head.subject.ifBlank { "(no subject)" }, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AccountBadge(accountMap[head.accountId])
                        CategoryChip(head.category)
                        head.labels.forEach { LabelChip(it) }
                    }
                }
            }
            items(thread, key = { it.key }) { m ->
                MessageCard(
                    m = m,
                    accountLabel = accountMap[m.accountId]?.label,
                    initiallyExpanded = m.key == lastKey || m.key == head.key || !m.isRead,
                    blockImages = settings.blockRemoteImages && m.key !in allowed,
                    attachments = attachments[m.key].orEmpty(),
                    onShowImages = { vm.allowImages(m.key) },
                    onAttachment = vm::openAttachment,
                    onUnsubscribe = { vm.unsubscribe(m.key) },
                    onOpenUrl = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } },
                )
                HorizontalDivider()
            }
            item {
                val target = thread.lastOrNull { !it.isOutgoing } ?: head
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onCompose("REPLY", target.key, null, null) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Reply, null); Spacer(Modifier.width(4.dp)); Text("Reply")
                    }
                    OutlinedButton(onClick = { onCompose("REPLY_ALL", target.key, null, null) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.ReplyAll, null); Spacer(Modifier.width(4.dp)); Text("All")
                    }
                    OutlinedButton(onClick = { onCompose("FORWARD", (thread.lastOrNull() ?: head).key, null, null) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Forward, null); Spacer(Modifier.width(4.dp)); Text("Fwd")
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageCard(
    m: EmailMessage,
    accountLabel: String?,
    initiallyExpanded: Boolean,
    blockImages: Boolean,
    attachments: List<Attachment>,
    onShowImages: () -> Unit,
    onAttachment: (Attachment) -> Unit,
    onUnsubscribe: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var expanded by remember(m.key) { mutableStateOf(initiallyExpanded) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.displayFrom, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (expanded) "${m.fromEmail}\nto ${m.to.joinToString()}" + (if (m.cc.isNotEmpty()) "\ncc ${m.cc.joinToString()}" else "")
                    else m.snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 6 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(fullTime(m.dateMillis), style = MaterialTheme.typography.labelSmall)
                accountLabel?.let { Text("via $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (!expanded) return@Column

        // Smart extraction cards
        if (m.tracking.isNotEmpty()) {
            InfoCard(Icons.Default.LocalShipping, "Package tracking", Category.RECEIPTS.color()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    m.tracking.forEach { t -> AssistChip(onClick = { onOpenUrl(t.url) }, label = { Text("${t.carrier} · ${t.number}") }) }
                }
            }
        }
        if (m.billAmount != null || m.billDueDate != null) {
            InfoCard(Icons.Default.Payments, "Bill", Category.BILLS.color()) {
                Text(listOfNotNull(m.billAmount?.let { "Amount: $it" }, m.billDueDate?.let { "Due: $it" }).joinToString("   "))
            }
        }
        if (m.listUnsubscribe != null && !m.isOutgoing) {
            TextButton(onClick = onUnsubscribe) {
                Icon(Icons.Default.Unsubscribe, null); Spacer(Modifier.width(6.dp)); Text("Unsubscribe")
            }
        }

        Spacer(Modifier.height(8.dp))
        val html = m.bodyHtml
        if (html != null) {
            if (blockImages && HtmlText.hasRemoteImages(html)) {
                TextButton(onClick = onShowImages) {
                    Icon(Icons.Default.Image, null); Spacer(Modifier.width(6.dp)); Text("Remote images blocked · Show images")
                }
            }
            HtmlMessageView(html, blockRemote = blockImages)
        } else {
            Text(m.bodyText, style = MaterialTheme.typography.bodyMedium)
        }

        if (attachments.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                attachments.forEach { a ->
                    AssistChip(
                        onClick = { onAttachment(a) },
                        leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                        label = { Text("${a.filename} · ${formatSize(a.size)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, tint: androidx.compose.ui.graphics.Color, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = tint); Spacer(Modifier.width(8.dp))
                Text(title, fontWeight = FontWeight.SemiBold, color = tint)
            }
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "?"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / 1048576.0)
}
