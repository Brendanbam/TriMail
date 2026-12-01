package com.trimail.ui.thread

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Event
import com.trimail.domain.util.CalendarInvite
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.ReplyAll
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Unsubscribe
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import com.trimail.domain.model.Folder
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.domain.util.HtmlText
import com.trimail.ui.components.CategoryChip
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckIconButton
import com.trimail.ui.components.HtmlMessageView
import com.trimail.domain.classify.EmailSafety
import com.trimail.domain.classify.ImagePolicy
import com.trimail.domain.classify.UnsubscribeParser
import com.trimail.domain.model.ImageMode
import androidx.compose.material.icons.filled.Warning
import com.trimail.ui.components.LabelChip
import com.trimail.ui.components.MoveDialog
import com.trimail.ui.components.PillButton
import com.trimail.ui.components.SnoozeDialog
import com.trimail.ui.components.StatusPill
import com.trimail.ui.components.fullTime
import com.trimail.ui.mailbox.ComposeNav
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.theme.Deck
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
        runCatching { repo.markThreadRead(k) }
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
    fun restore() = act("Restored to inbox", true) { repo.restore(it) }
    fun resumeFollowUp(msgKey: String) = viewModelScope.launch {
        runCatching { repo.restoreFollowUp(msgKey) }
            .onSuccess { _events.tryEmit(ThreadEvent.Message("Follow-up resumed")) }
            .onFailure { _events.tryEmit(ThreadEvent.Message(it.message ?: "Couldn't resume follow-up")) }
    }
    fun reportSpam() = act("Reported as spam", true) { repo.reportSpam(it) }
    fun notSpam() = act("Moved to inbox — not spam", true) { repo.notSpam(it) }
    fun rsvp(msgKey: String, answer: CalendarInvite.Companion.Rsvp) = viewModelScope.launch {
        runCatching { repo.rsvp(msgKey, answer) }
            .onSuccess { _events.tryEmit(ThreadEvent.Message("${answer.verb} — the organizer has been told")) }
            .onFailure { _events.tryEmit(ThreadEvent.Message(it.message ?: "Couldn't send your reply")) }
    }
    fun blockSender() {
        val k = key.value ?: return
        viewModelScope.launch {
            runCatching { repo.blockSender(k) }
                .onSuccess { email ->
                    _events.tryEmit(ThreadEvent.Message(email?.let { "Blocked $it — future mail goes to spam (undo in Rules)" } ?: "Can't block this sender"))
                    if (email != null) _events.tryEmit(ThreadEvent.Close)
                }
                .onFailure { _events.tryEmit(ThreadEvent.Message(it.message ?: "Failed")) }
        }
    }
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

/**
 * Thread detail. Used full-screen (notification deep links) and as the slide-over sheet on the
 * mailbox (`embedded = true`), where the stream stays visible behind it.
 */
@Composable
fun ThreadContent(vm: ThreadViewModel, onBack: (() -> Unit)?, onCompose: ComposeNav, embedded: Boolean = false) {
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
    val accountMap = accounts.associateBy { it.id }
    val deck = Deck.colors
    val openUrl: (String) -> Unit = { url -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is ThreadEvent.Message -> snackbar.showSnackbar(e.text)
                is ThreadEvent.OpenUrl -> openUrl(e.url)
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

    val head = message
    val account = head?.let { accountMap[it.accountId] }
    val accent = account?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    val replyTarget = thread.lastOrNull { !it.isOutgoing } ?: head

    Scaffold(
        containerColor = if (embedded) deck.card else deck.background,
        contentWindowInsets = if (embedded) WindowInsets(0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
        topBar = {
            ThreadActionBar(
                embedded = embedded,
                pinned = head?.pinned == true,
                onBack = onBack,
                onArchive = vm::archive,
                onDelete = vm::trash,
                onSnooze = { showSnooze = true },
                onUnread = vm::markUnread,
                onPin = vm::togglePin,
                onMove = { showMove = true },
                onSpam = vm::reportSpam,
                onBlock = vm::blockSender,
                inSpam = head?.folder == Folder.SPAM,
                canRestore = head?.folder in setOf(Folder.ARCHIVE, Folder.TRASH),
                onRestore = vm::restore,
                onNotSpam = vm::notSpam,
                onPrint = { printThread(ctx, head?.subject.orEmpty(), thread) },
            )
        },
        bottomBar = {
            if (head != null && replyTarget != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (embedded) deck.card else deck.background)
                        .then(if (embedded) Modifier else Modifier.navigationBarsPadding())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillButton(
                        "Reply from ${account?.label ?: "account"}",
                        { onCompose("REPLY", replyTarget.key, null, null) },
                        modifier = Modifier.weight(1f),
                        icon = Icons.AutoMirrored.Filled.Reply,
                        color = accent,
                        filled = true,
                    )
                    DeckIconButton(Icons.AutoMirrored.Filled.ReplyAll, "Reply all", { onCompose("REPLY_ALL", replyTarget.key, null, null) }, tint = accent)
                    DeckIconButton(Icons.AutoMirrored.Filled.Forward, "Forward", { onCompose("FORWARD", (thread.lastOrNull() ?: head).key, null, null) }, tint = accent)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (head == null) {
            Text("Loading…", Modifier.padding(padding).padding(24.dp), color = deck.textMuted)
            return@Scaffold
        }
        val lastKey = thread.lastOrNull()?.key
        val tracking = thread.flatMap { it.tracking }.distinctBy { it.number }
        val bill = thread.lastOrNull { it.billAmount != null || it.billDueDate != null }
        val inviteMsg = thread.lastOrNull { !it.isOutgoing && it.calendar != null }
        val invite = remember(inviteMsg?.key, inviteMsg?.calendar) { CalendarInvite.parse(inviteMsg?.calendar) }
        val otp = remember(thread) {
            thread.lastOrNull { !it.isOutgoing }?.let { com.trimail.domain.util.OtpExtractor.find(it.subject, it.bodyText.ifBlank { it.snippet }) }
        }
        // No one-tap unsubscribe on scams: it would only confirm the address is live.
        val unsub = thread.lastOrNull {
            !it.isOutgoing && UnsubscribeParser.parse(it.listUnsubscribe, it.listUnsubscribePost) != null &&
                EmailSafety.suspiciousReason(it.fromName, it.fromEmail, it.subject, it.bodyText, it.bodyHtml, true) == null
        }

        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "subject") {
                Column {
                    Text(head.subject.ifBlank { "(no subject)" }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AccountBadge(account)
                        CategoryChip(head.category)
                        if (head.needsReply && !head.followUpDismissed) StatusPill("Needs reply", Color(0xFFF59E0B))
                        head.labels.forEach { LabelChip(it) }
                        StatusPill("${thread.size} message${if (thread.size == 1) "" else "s"}", deck.textMuted)
                    }
                }
            }

            // ---- smart extraction cards above the conversation
            if (inviteMsg != null && invite != null) {
                // No RSVP buttons on your own meetings.
                val mine = invite.organizerEmail?.equals(accountMap[inviteMsg.accountId]?.email, ignoreCase = true) == true
                item(key = "invite") { InviteCard(invite, rsvp = invite.canRsvp && !mine, onRsvp = { vm.rsvp(inviteMsg.key, it) }, onAdd = { addToCalendar(ctx, invite) }) }
            }
            if (head.folder == com.trimail.domain.model.Folder.SPAM) {
                item(key = "spam") {
                    DeckCard(tint = Color(0xFFEF4444), modifier = Modifier.fillMaxWidth()) {
                        CardHeader(Icons.Default.Report, "This conversation is in Spam", Color(0xFFEF4444))
                        Spacer(Modifier.height(8.dp))
                        PillButton("Not spam — move to inbox", { vm.notSpam() }, icon = Icons.Default.Inbox, color = Color(0xFF10B981), filled = true)
                    }
                }
            }
            if (otp != null) {
                item(key = "otp") {
                    val tint = Color(0xFF8B5CF6)
                    DeckCard(tint = tint, modifier = Modifier.fillMaxWidth()) {
                        CardHeader(Icons.Default.Key, "Sign-in code", tint)
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                otp,
                                Modifier.weight(1f).clickable { com.trimail.sync.CodeClipboard.copy(ctx, otp) },
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                letterSpacing = androidx.compose.ui.unit.TextUnit(4f, androidx.compose.ui.unit.TextUnitType.Sp),
                            )
                            PillButton("Copy", { com.trimail.sync.CodeClipboard.copy(ctx, otp) }, icon = Icons.Default.ContentCopy, color = tint, filled = true)
                        }
                    }
                }
            }
            if (tracking.isNotEmpty()) {
                item(key = "tracking") {
                    DeckCard(tint = Category.RECEIPTS.color(), modifier = Modifier.fillMaxWidth()) {
                        CardHeader(Icons.Default.LocalShipping, "Package tracking", Category.RECEIPTS.color())
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            tracking.forEach { t ->
                                val label = listOfNotNull(t.status?.takeIf { it != com.trimail.domain.model.PackageStatus.NONE }?.label, t.carrier).joinToString(" · ")
                                PillButton(
                                    "$label · ${t.number.takeLast(8)}",
                                    { com.trimail.ui.tracker.TrackActivity.open(ctx, t.url, "${t.carrier} · ${t.number.takeLast(8)}") },
                                    color = Category.RECEIPTS.color(),
                                )
                            }
                        }
                    }
                }
            }
            if (bill != null) {
                item(key = "bill") {
                    DeckCard(tint = Category.BILLS.color(), modifier = Modifier.fillMaxWidth()) {
                        CardHeader(Icons.Default.Payments, "Bill", Category.BILLS.color())
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            bill.billAmount?.let { BillFact("Amount", it) }
                            bill.billDueDate?.let { BillFact("Due", it) }
                        }
                    }
                }
            }
            if (unsub != null) {
                item(key = "unsub") {
                    DeckCard(tint = Category.NEWSLETTERS.color(), contentPadding = 12.dp, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Unsubscribe, null, tint = Category.NEWSLETTERS.color())
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Mailing list", fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Stop getting mail from ${unsub.displayFrom}", style = MaterialTheme.typography.bodySmall,
                                    color = deck.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            PillButton("Unsubscribe", { vm.unsubscribe(unsub.key) }, color = Category.NEWSLETTERS.color(), filled = true)
                        }
                    }
                }
            }

            items(thread, key = { it.key }) { m ->
                MessageCard(
                    m = m,
                    account = accountMap[m.accountId],
                    initiallyExpanded = m.key == lastKey || m.key == head.key || !m.isRead,
                    imageMode = settings.imageMode,
                    imagesAllowed = m.key in allowed,
                    attachments = attachments[m.key].orEmpty(),
                    onShowImages = { vm.allowImages(m.key) },
                    onAttachment = vm::openAttachment,
                    onResumeFollowUp = { vm.resumeFollowUp(m.key) },
                )
            }
        }
    }
}

@Composable
private fun ThreadActionBar(
    embedded: Boolean,
    pinned: Boolean,
    onBack: (() -> Unit)?,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onSnooze: () -> Unit,
    onUnread: () -> Unit,
    onPin: () -> Unit,
    onMove: () -> Unit,
    onSpam: () -> Unit,
    onBlock: () -> Unit,
    inSpam: Boolean,
    canRestore: Boolean,
    onRestore: () -> Unit,
    onNotSpam: () -> Unit,
    onPrint: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (embedded) Modifier else Modifier.background(Deck.colors.background).statusBarsPadding())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onBack != null) {
            DeckIconButton(if (embedded) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack, "Close", onBack)
        }
        Spacer(Modifier.weight(1f))
        DeckIconButton(Icons.Default.Archive, "Archive", onArchive)
        DeckIconButton(Icons.Default.Delete, "Delete", onDelete)
        DeckIconButton(Icons.Default.Snooze, "Snooze", onSnooze)
        DeckIconButton(Icons.Default.MarkEmailUnread, "Mark unread", onUnread)
        Box {
            DeckIconButton(Icons.Default.MoreVert, "More", { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (pinned) "Unpin" else "Pin") },
                    leadingIcon = { Icon(Icons.Default.PushPin, null) },
                    onClick = { menu = false; onPin() },
                )
                DropdownMenuItem(
                    text = { Text("Move / recategorize") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                    onClick = { menu = false; onMove() },
                )
                DropdownMenuItem(
                    text = { Text("Print / save as PDF") },
                    leadingIcon = { Icon(Icons.Default.Print, null) },
                    onClick = { menu = false; onPrint() },
                )
                if (canRestore) DropdownMenuItem(
                    text = { Text("Restore to inbox") },
                    leadingIcon = { Icon(Icons.Default.Inbox, null) },
                    onClick = { menu = false; onRestore() },
                )
                if (inSpam) DropdownMenuItem(
                    text = { Text("Not spam") },
                    leadingIcon = { Icon(Icons.Default.Inbox, null) },
                    onClick = { menu = false; onNotSpam() },
                ) else DropdownMenuItem(
                    text = { Text("Report spam") },
                    leadingIcon = { Icon(Icons.Default.Report, null) },
                    onClick = { menu = false; onSpam() },
                )
                DropdownMenuItem(
                    text = { Text("Block sender") },
                    leadingIcon = { Icon(Icons.Default.Block, null) },
                    onClick = { menu = false; onBlock() },
                )
            }
        }
    }
}

@Composable
private fun CardHeader(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(title, fontWeight = FontWeight.Bold, color = tint)
    }
}

@Composable
private fun BillFact(label: String, value: String) {
    Column {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MessageCard(
    m: EmailMessage,
    account: MailAccount?,
    initiallyExpanded: Boolean,
    imageMode: ImageMode,
    imagesAllowed: Boolean,
    attachments: List<Attachment>,
    onShowImages: () -> Unit,
    onAttachment: (Attachment) -> Unit,
    onResumeFollowUp: () -> Unit,
) {
    var expanded by remember(m.key) { mutableStateOf(initiallyExpanded) }
    var showMessageMenu by remember(m.key) { mutableStateOf(false) }
    val deck = Deck.colors
    val accent = account?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Deck.cardShape)
            .background(if (deck.isDark) deck.elevated else deck.card)
            .border(1.dp, deck.border, Deck.cardShape)
            .drawBehind { drawRect(accent, size = Size(4.dp.toPx(), size.height)) }
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.displayFrom.trim().take(1).uppercase(), color = accent, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(m.displayFrom, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (expanded) "to ${m.to.joinToString()}" + (if (m.cc.isNotEmpty()) " · cc ${m.cc.joinToString()}" else "")
                    else m.snippet,
                    style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                    maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(fullTime(m.dateMillis), style = MaterialTheme.typography.labelSmall, color = deck.textMuted)
            if (m.followUpDismissed) Box {
                DeckIconButton(Icons.Default.MoreVert, "Message actions", { showMessageMenu = true })
                DropdownMenu(expanded = showMessageMenu, onDismissRequest = { showMessageMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Resume follow-up") },
                        onClick = { showMessageMenu = false; onResumeFollowUp() },
                    )
                }
            }
        }
        if (!expanded) return@Column

        Spacer(Modifier.height(10.dp))
        val html = m.bodyHtml
        // Only judge mail other people sent us.
        val suspicious = remember(m) {
            if (m.isOutgoing) null
            else EmailSafety.suspiciousReason(
                m.fromName, m.fromEmail, m.subject, m.bodyText, m.bodyHtml,
                UnsubscribeParser.parse(m.listUnsubscribe, m.listUnsubscribePost) != null,
            )
        }
        val policy = EmailSafety.imagePolicy(imageMode, suspicious != null, imagesAllowed)
        if (suspicious != null) {
            DeckCard(tint = Color(0xFFF43F5E), contentPadding = 12.dp, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, null, tint = Color(0xFFF43F5E))
                    Spacer(Modifier.width(8.dp))
                    Text("This email looks suspicious", fontWeight = FontWeight.Bold, color = Color(0xFFF43F5E))
                }
                Text(
                    "$suspicious. " +
                        (if (policy == ImagePolicy.BLOCK_ALL) "Remote images are blocked. "
                        else "Remote images are allowed for this message. ") +
                        "Don't click links or enter passwords unless you're sure it's real.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp),
                )
                if (html != null && policy == ImagePolicy.BLOCK_ALL) {
                    PillButton("Show images anyway", onShowImages, icon = Icons.Default.Image, color = deck.textMuted, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        if (html != null) {
            if (suspicious == null && policy == ImagePolicy.BLOCK_ALL && HtmlText.hasRemoteImages(html)) {
                PillButton("Remote images blocked · Show", onShowImages, icon = Icons.Default.Image, color = deck.textMuted, modifier = Modifier.padding(bottom = 8.dp))
            }
            if (policy == ImagePolicy.BLOCK_TRACKERS) {
                val trackers = remember(html) { EmailSafety.stripTrackers(html).second }
                if (trackers > 0) {
                    Text(
                        "🛡 Blocked $trackers tracking pixel${if (trackers == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall, color = deck.textMuted, modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }
            HtmlMessageView(html, policy)
        } else {
            Text(m.bodyText, style = MaterialTheme.typography.bodyMedium)
        }

        if (attachments.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                attachments.forEach { a ->
                    PillButton("${a.filename} · ${formatSize(a.size)}", { onAttachment(a) }, icon = Icons.Default.AttachFile, color = accent)
                }
            }
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "?"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / 1048576.0)
}

// ---------------------------------------------------------------- meeting invites

@Composable
private fun InviteCard(invite: CalendarInvite, rsvp: Boolean, onRsvp: (CalendarInvite.Companion.Rsvp) -> Unit, onAdd: () -> Unit) {
    val tint = Color(0xFF3B82F6)
    DeckCard(tint = tint, modifier = Modifier.fillMaxWidth()) {
        CardHeader(Icons.Default.Event, if (invite.isCancelled) "Event cancelled" else "Meeting invite", if (invite.isCancelled) Color(0xFFEF4444) else tint)
        Spacer(Modifier.height(8.dp))
        Text(invite.summary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(inviteWhen(invite), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        invite.location?.let { Text("📍 $it", style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted, modifier = Modifier.padding(top = 2.dp)) }
        (invite.organizerName ?: invite.organizerEmail)?.let {
            Text("Organizer: $it", style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rsvp) {
                PillButton("Accept", { onRsvp(CalendarInvite.Companion.Rsvp.ACCEPT) }, color = Color(0xFF10B981), filled = true)
                PillButton("Maybe", { onRsvp(CalendarInvite.Companion.Rsvp.TENTATIVE) }, color = Color(0xFFF59E0B))
                PillButton("Decline", { onRsvp(CalendarInvite.Companion.Rsvp.DECLINE) }, color = Color(0xFFEF4444))
            }
            if (!invite.isCancelled) PillButton("Add to calendar", onAdd, icon = Icons.Default.Event, color = tint)
        }
    }
}

private fun inviteWhen(i: CalendarInvite): String {
    val zone = java.time.ZoneId.systemDefault()
    val s = java.time.Instant.ofEpochMilli(i.start).atZone(zone)
    val day = java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d")
    val time = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    if (i.allDay) return s.format(day) + " · all day"
    val e = i.end?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
    return s.format(day) + " · " + s.format(time) + (e?.let { " – " + (if (it.toLocalDate() == s.toLocalDate()) "" else it.format(day) + " ") + it.format(time) } ?: "")
}

private fun addToCalendar(ctx: android.content.Context, i: CalendarInvite) {
    val intent = Intent(Intent.ACTION_INSERT).setData(android.provider.CalendarContract.Events.CONTENT_URI)
        .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, i.start)
        .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, i.end ?: (i.start + 60 * 60 * 1000))
        .putExtra(android.provider.CalendarContract.EXTRA_EVENT_ALL_DAY, i.allDay)
        .putExtra(android.provider.CalendarContract.Events.TITLE, i.summary)
        .putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, i.location)
        .putExtra(android.provider.CalendarContract.Events.DESCRIPTION, i.description)
    runCatching { ctx.startActivity(intent) }
}

// ---------------------------------------------------------------- print / PDF

/** Lays out an offline copy of the conversation, then opens Android's print / Save as PDF dialog. */
private fun printThread(ctx: android.content.Context, subject: String, thread: List<com.trimail.domain.model.EmailMessage>) {
    if (thread.isEmpty()) return
    val esc = com.trimail.domain.util.HtmlText::escape
    val body = thread.joinToString("<hr style=\"border:none;border-top:1px solid #ccc;margin:24px 0\">") { m ->
        val content = m.bodyHtml
            ?: "<pre style=\"white-space:pre-wrap;font-family:inherit\">${esc(m.bodyText)}</pre>"
        "<div style=\"font-size:12px;color:#555;margin-bottom:12px\"><b>${esc(m.displayFrom)}</b> &lt;${esc(m.fromEmail)}&gt;<br>" +
            "${esc(fullTime(m.dateMillis))}<br>To: ${esc(m.to.joinToString())}</div>$content"
    }
    val html = """<!doctype html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; script-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'">
        <style>body{font-family:sans-serif;color:#111;margin:24px} img{max-width:100%!important;height:auto!important} table{max-width:100%!important}</style>
        </head><body><h2 style="margin-top:0">${esc(subject.ifBlank { "(no subject)" })}</h2>$body</body></html>"""
    val web = android.webkit.WebView(ctx)
    web.settings.javaScriptEnabled = false
    web.settings.allowFileAccess = false
    web.settings.allowContentAccess = false
    web.settings.domStorageEnabled = false
    // Printing must not contact senders, even when Always show / Show images was selected.
    web.settings.blockNetworkLoads = true
    web.settings.blockNetworkImage = true
    web.webViewClient = object : android.webkit.WebViewClient() {
        override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest) = true
        override fun onPageFinished(view: android.webkit.WebView, url: String?) {
            val pm = ctx.getSystemService(android.content.Context.PRINT_SERVICE) as? android.print.PrintManager ?: return
            val name = subject.ifBlank { "Email" }.replace(Regex("[^\\w .-]"), "").take(60).ifBlank { "Email" }
            runCatching { pm.print(name, view.createPrintDocumentAdapter(name), android.print.PrintAttributes.Builder().build()) }
        }
    }
    // Keep the last few alive: the print dialog keeps reading from the page after it opens.
    printing += web
    while (printing.size > 3) printing.removeAt(0).destroy()
    web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
}

private val printing = mutableListOf<android.webkit.WebView>()
