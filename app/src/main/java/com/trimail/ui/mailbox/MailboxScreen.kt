package com.trimail.ui.mailbox

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Report
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.Mailbox
import com.trimail.domain.model.SwipeAction
import com.trimail.ui.components.BrandBadge
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckIconButton
import com.trimail.ui.components.DockItem
import com.trimail.ui.components.FloatingDock
import com.trimail.ui.components.GradientPill
import com.trimail.ui.components.MoveDialog
import com.trimail.ui.components.PillButton
import com.trimail.ui.components.SnoozeDialog
import com.trimail.ui.components.SwipeableMessageRow
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.theme.Deck
import com.trimail.ui.theme.color
import com.trimail.ui.theme.readableOn
import com.trimail.ui.theme.contrastInk
import com.trimail.ui.thread.ThreadContent
import com.trimail.ui.thread.ThreadViewModel
import kotlinx.coroutines.launch

typealias ComposeNav = (mode: String, key: String?, to: String?, subject: String?) -> Unit

private data class RadarItem(val box: Mailbox, val label: String, val icon: ImageVector, val color: Color)

private val radar = listOf(
    RadarItem(Mailbox.INBOX, "All Active", Icons.Default.Inbox, Color(0xFF3B82F6)),
    RadarItem(Mailbox.IMPORTANT, "Important", Icons.Default.Flag, Color(0xFFF59E0B)),
    RadarItem(Mailbox.NEEDS_REPLY, "Needs Reply", Icons.Default.QuestionAnswer, Color(0xFFF59E0B)),
    RadarItem(Mailbox.WAITING_ON, "Waiting On", Icons.Default.HourglassTop, Color(0xFF14B8A6)),
    RadarItem(Mailbox.PINNED, "Pinned", Icons.Default.PushPin, Color(0xFF8B5CF6)),
    RadarItem(Mailbox.SNOOZED, "Snoozed", Icons.Default.Snooze, Color(0xFFF43F5E)),
)

private fun Mailbox.icon(): ImageVector = when (this) {
    Mailbox.SENT -> Icons.AutoMirrored.Filled.Send
    Mailbox.ARCHIVE -> Icons.Default.Archive
    Mailbox.TRASH -> Icons.Default.Delete
    Mailbox.SPAM -> Icons.Default.Report
    else -> radar.firstOrNull { it.box == this }?.icon ?: Icons.Default.Inbox
}

/** Everything a message card needs from the screen, bundled so the stream/bucket layouts stay small. */
private class RowEnv(
    val vm: MailboxViewModel,
    val box: Mailbox?,
    val settings: AppSettings,
    val accounts: Map<String, MailAccount>,
    val selectedKey: String?,
    val onCompose: ComposeNav,
    val selection: Set<String>,
    val onOpen: (String) -> Unit,
)

@Composable
fun MailboxScreen(
    onOpenThread: (String) -> Unit,
    onCompose: ComposeNav,
    onNavigate: (String) -> Unit,
    vm: MailboxViewModel = hiltViewModel(),
) {
    val results by vm.results.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val settings by vm.settings.collectAsState()
    val unread by vm.unread.collectAsState()
    val counts by vm.counts.collectAsState()
    val box by vm.box.collectAsState()
    val mode by vm.mode.collectAsState()
    val accountFilter by vm.accountFilter.collectAsState()
    val query by vm.query.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val pendingActions by vm.pendingActions.collectAsState()
    val failedActions by vm.failedActions.collectAsState()
    val retrying by vm.retrying.collectAsState()
    val prompt by vm.prompt.collectAsState()
    val selectedKey by vm.selectedKey.collectAsState()
    val selection by vm.selection.collectAsState()
    androidx.activity.compose.BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val dark = Deck.colors.isDark
    val accountMap = accounts.associateBy { it.id }
    val searching = query.isNotBlank()
    val smartFolder = box in setOf(Mailbox.WAITING_ON, Mailbox.NEEDS_REPLY, Mailbox.IMPORTANT)
    val resultsMatch = results.mailbox == box && results.account == accountFilter && results.text == query
    val loading = !resultsMatch || results.loading
    val messages = if (loading) emptyList() else results.messages
    val accountLabel = accountFilter?.let { accountMap[it]?.label }

    LaunchedEffect(vm) {
        vm.events.collect { msg ->
            if (msg.startsWith("open:")) {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(msg.removePrefix("open:")))) }.onFailure { scope.launch { snackbar.showSnackbar("No app could open this link") } }
            } else scope.launch { snackbar.showSnackbar(msg) }
        }
    }
    // Streams already split by account, so a stale account filter would hide whole columns.
    LaunchedEffect(mode, smartFolder, searching) {
        if (mode == DeckMode.STREAMS && !smartFolder && !searching) vm.filterAccount(null)
    }
    LaunchedEffect(accounts, accountFilter) {
        if (accountFilter != null && accounts.none { it.id == accountFilter }) vm.filterAccount(null)
    }

    when (val p = prompt) {
        is PendingPrompt.Snooze -> SnoozeDialog(onDismiss = { vm.prompt.value = null }) { vm.snooze(p.key, it) }
        is PendingPrompt.Move -> MoveDialog(onDismiss = { vm.prompt.value = null }) { vm.move(p.key, it) }
        null -> Unit
    }

    val env = RowEnv(vm, if (searching) null else box, settings, accountMap, selectedKey, onCompose, selection) { vm.selectedKey.value = it }

    val pager = rememberPagerState(pageCount = { accounts.size + 1 })
    var selectedBucket by rememberSaveable { mutableStateOf(Category.PRIMARY) }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 720.dp
    val compact = maxWidth < 600.dp
    val tiny = maxWidth < 400.dp
    // Keep account cards comfortably readable even with more than two accounts.
    val multiStream = wide && maxWidth >= (accounts.size.coerceAtLeast(2) * 310).dp
    val bucketGrid = wide && maxHeight >= 640.dp
    val scopedAccount = if (!searching && !smartFolder && mode == DeckMode.STREAMS && !multiStream)
        accounts.getOrNull(pager.currentPage - 1)?.id else null
    val scopedBucket = if (!searching && !smartFolder && mode == DeckMode.BUCKETS && !bucketGrid) selectedBucket else null
    val invalidPage = mode == DeckMode.STREAMS && !multiStream && !searching && !smartFolder && pager.currentPage > accounts.size
    val selectableKeys = remember(messages, scopedAccount, scopedBucket, invalidPage) {
        if (invalidPage) emptyList() else visibleSelectionKeys(messages, scopedAccount, scopedBucket)
    }
    LaunchedEffect(scopedAccount, scopedBucket, mode) { vm.clearSelection() }
    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = Deck.colors.background,
        topBar = {
            if (selection.isNotEmpty()) SelectionBar(
                count = selection.size,
                inSpam = !searching && box == Mailbox.SPAM,
                canRestore = !searching && (box == Mailbox.TRASH || box == Mailbox.ARCHIVE),
                onClose = vm::clearSelection,
                onSelectAll = { vm.selectAll(selectableKeys) },
                onAction = { action ->
                    vm.selectAll(selection.filter { it in selectableKeys })
                    vm.bulk(action)
                },
            ) else CommandBar(
                query = query,
                keyboardVisible = keyboardVisible,
                onQuery = vm::setQuery,
                refreshing = refreshing,
                onSync = { vm.refresh() },
                dark = dark,
                onToggleTheme = { vm.setTheme(!dark) },
                onResetTheme = { vm.followSystemTheme(); scope.launch { snackbar.showSnackbar("Theme now follows your phone") } },
                needsReauth = accounts.any { it.needsReauth },
                onSelectBox = vm::selectMailbox,
                onNavigate = onNavigate,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!keyboardVisible && selectedKey == null && selection.isEmpty() && accounts.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    FloatingDock(Modifier.widthIn(max = 560.dp)) {
                        DockItem(Icons.Default.ViewColumn, if (tiny) "Stream" else "Tri-Stream", !searching && !smartFolder && mode == DeckMode.STREAMS) { vm.selectDeck(DeckMode.STREAMS) }
                        DockItem(Icons.Default.GridView, "Buckets", !searching && !smartFolder && mode == DeckMode.BUCKETS) { vm.selectDeck(DeckMode.BUCKETS) }
                        DockItem(Icons.Default.LocalShipping, if (tiny) "Track" else if (compact) "Packages" else "Packages & Bills", false) { onNavigate("tracker") }
                        DockItem(Icons.Default.CleaningServices, if (tiny) "Clean" else "Auto-Clean", false) { onNavigate("clean") }
                        GradientPill(if (compact) null else "Compose", Icons.Default.Edit, { onCompose("NEW", null, null, null) })
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (accounts.isNotEmpty() && !keyboardVisible) {
                    TriageRadar(box, counts, unread.values.sum(), !searching, vm::selectMailbox)
                    MailboxSyncBanner(accounts, refreshing, pendingActions, failedActions, retrying, vm::retryFailed, vm::discardFailed) {
                        onNavigate("accounts")
                    }
                }
                if (accounts.isNotEmpty() && !keyboardVisible && (searching || smartFolder)) {
                    AccountFilterRow(accounts, accountFilter, vm::filterAccount)
                    if (accountFilter != null) Text(
                        "Radar counts include all accounts",
                        style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                if (!keyboardVisible && !searching && !smartFolder && box !in setOf(Mailbox.SNOOZED, Mailbox.PINNED) && messages.size >= 500) {
                    Text(
                        "Showing up to 500 cached conversations; more may exist.",
                        style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                }
                PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        accounts.isEmpty() -> EmptyState("No accounts yet", "Add your Gmail and Yahoo accounts to light up the deck.") {
                            PillButton("Add accounts", { onNavigate("accounts") }, icon = Icons.Default.ManageAccounts, filled = true)
                        }
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(28.dp))
                        }
                        results.error -> EmptyState(
                            if (searching) "Search unavailable" else "Could not load mail",
                            if (searching) "Try another search. Only downloaded mail can be searched offline." else "Try syncing or switching mailboxes.",
                        ) {
                            PillButton("Try again", vm::retryLoad)
                        }
                        searching -> MessageList(
                            messages, env,
                            header = cachedSearchSummary(query, accountLabel, messages.size),
                            emptyTitle = "No cached matches for “$query”",
                            description = "Search covers downloaded subjects, senders, bodies and attachment names (except spam). Older inbox mail is downloaded gradually.",
                        )
                        box == Mailbox.IMPORTANT -> MessageList(
                            messages, env,
                            header = "${messages.size} important email${if (messages.size == 1) "" else "s"} · ${accountLabel ?: "All accounts"}",
                            emptyTitle = "No important email",
                            description = "Tap the flag on any email to save it here. Archived emails are included. TriMail flags are stored on this device.",
                        )
                        smartFolder -> MessageList(
                            messages, env,
                            header = "${messages.size} conversation${if (messages.size == 1) "" else "s"} · ${box.title} · ${accountLabel ?: "All accounts"}",
                            emptyTitle = if (box == Mailbox.WAITING_ON) "Nothing waiting on a reply" else "No reply requests",
                            description = if (box == Mailbox.WAITING_ON)
                                "Sent conversations with no detected human reply after ${settings.waitingOnDays} days. They stay eligible until answered or marked Done; only downloaded mail is checked."
                            else "Likely incoming asks that have not been answered or dismissed. Based on downloaded conversations.",
                        )
                        mode == DeckMode.STREAMS -> TriStream(accounts, messages, unread, env, multiStream, pager)
                        else -> Buckets(accounts, messages, accountFilter, env, bucketGrid, vm::filterAccount, selectedBucket) { selectedBucket = it }
                    }
                }
            }

            ThreadOverlay(selectedKey, wide, onClose = { vm.selectedKey.value = null }, onCompose = onCompose)
        }
    }
    }
}

@Composable
private fun MailboxSyncBanner(
    accounts: List<MailAccount>,
    refreshing: Boolean,
    pending: Int,
    failed: Int,
    retrying: Boolean,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onAccounts: () -> Unit,
) {
    val status = mailboxSyncStatus(accounts, refreshing, pending, failed, ::relativeTime)
    val needsAttention = accounts.any { it.needsReauth || it.lastError != null }
    var confirmDiscard by remember { mutableStateOf(false) }
    val canManagePaused = status.canRetry && !retrying
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                status.text,
                style = MaterialTheme.typography.labelSmall,
                color = if (status.warning) MaterialTheme.colorScheme.error else Deck.colors.textMuted,
                modifier = Modifier.weight(1f),
            )
            if (needsAttention && failed == 0) {
                PillButton("Accounts", onAccounts, color = MaterialTheme.colorScheme.error)
            }
        }
        if (failed > 0) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PillButton("Retry paused", onRetry, color = MaterialTheme.colorScheme.error, enabled = canManagePaused)
                PillButton("Discard paused changes", { confirmDiscard = true }, color = MaterialTheme.colorScheme.error, enabled = canManagePaused)
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard paused changes?") },
            text = {
                Text("This cancels all paused local actions, not the emails themselves. It does not delete remote email or undo changes already applied on the server. Your mailbox will refresh to show server state.")
            },
            confirmButton = {
                TextButton(
                    enabled = canManagePaused,
                    onClick = { confirmDiscard = false; onDiscard() },
                ) { Text("Discard paused changes", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") }
            },
        )
    }
}

// ---------------------------------------------------------------- multi-select

@Composable
private fun SelectionBar(
    count: Int,
    inSpam: Boolean,
    canRestore: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onAction: (MailboxViewModel.Bulk) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<MailboxViewModel.Bulk?>(null) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().background(Deck.colors.elevated).statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        val wideActions = maxWidth >= 500.dp && LocalDensity.current.fontScale < 1.3f
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DeckIconButton(Icons.Default.Close, "Cancel selection", onClose)
            Text("$count selected", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (wideActions) {
                DeckIconButton(Icons.Default.Archive, "Archive selected", { onAction(MailboxViewModel.Bulk.ARCHIVE) })
                DeckIconButton(Icons.Default.Delete, "Move selected to Trash", { confirm = MailboxViewModel.Bulk.TRASH })
            }
            DeckIconButton(Icons.Default.MarkEmailRead, "Mark selected read", { onAction(MailboxViewModel.Bulk.READ) })
            Box {
                DeckIconButton(Icons.Default.MoreVert, "Selection actions", { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Select all in this view") }, leadingIcon = { Icon(Icons.Default.SelectAll, null) }, onClick = { menu = false; onSelectAll() })
                    if (!wideActions) {
                        DropdownMenuItem(text = { Text("Archive selected") }, leadingIcon = { Icon(Icons.Default.Archive, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.ARCHIVE) })
                        DropdownMenuItem(text = { Text("Move selected to Trash") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; confirm = MailboxViewModel.Bulk.TRASH })
                    }
                    DropdownMenuItem(text = { Text("Mark as important") }, leadingIcon = { Icon(Icons.Default.Flag, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.IMPORTANT) })
                    DropdownMenuItem(text = { Text("Remove important flag") }, leadingIcon = { Icon(Icons.Outlined.Flag, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.NOT_IMPORTANT) })
                    DropdownMenuItem(text = { Text("Mark unread") }, leadingIcon = { Icon(Icons.Default.MarkEmailUnread, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.UNREAD) })
                    if (canRestore) DropdownMenuItem(text = { Text("Restore to inbox") }, leadingIcon = { Icon(Icons.Default.Inbox, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.RESTORE) })
                    if (inSpam) DropdownMenuItem(text = { Text("Not spam") }, leadingIcon = { Icon(Icons.Default.Inbox, null) }, onClick = { menu = false; onAction(MailboxViewModel.Bulk.NOT_SPAM) })
                    else DropdownMenuItem(text = { Text("Report spam") }, leadingIcon = { Icon(Icons.Default.Report, null) }, onClick = { menu = false; confirm = MailboxViewModel.Bulk.SPAM })
                }
            }
        }
    }
    confirm?.let { action ->
        val trash = action == MailboxViewModel.Bulk.TRASH
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (trash) "Move $count to Trash?" else "Report $count as spam?") },
            text = { Text(if (trash) "Only the selected conversations will be moved to Trash." else "Only the selected conversations will be moved to spam.") },
            confirmButton = { TextButton(onClick = { confirm = null; onAction(action) }) { Text(if (trash) "Move to Trash" else "Report spam", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- command bar & radar

@Composable
private fun CommandBar(
    query: String,
    keyboardVisible: Boolean,
    onQuery: (String) -> Unit,
    refreshing: Boolean,
    onSync: () -> Unit,
    dark: Boolean,
    onToggleTheme: () -> Unit,
    onResetTheme: () -> Unit,
    needsReauth: Boolean,
    onSelectBox: (Mailbox) -> Unit,
    onNavigate: (String) -> Unit,
) {
    val deck = Deck.colors
    val focus = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().background(deck.background).statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        val stackedSearch = maxWidth < 435.dp || LocalDensity.current.fontScale >= 1.2f
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!keyboardVisible || !stackedSearch) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandBadge()
                if (stackedSearch) {
                    Text("TriMail", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                } else {
                    SearchBox(query, onQuery, Modifier.weight(1f))
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (refreshing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else DeckIconButton(Icons.Default.Refresh, "Sync now", onSync)
                }
                DeckIconButton(
                    if (dark) Icons.Default.LightMode else Icons.Default.DarkMode,
                    if (dark) "Switch to light theme" else "Switch to dark theme",
                    onToggleTheme,
                    onLongClick = onResetTheme,
                )
                Box {
                    DeckIconButton(
                        if (needsReauth) Icons.Default.Warning else Icons.Default.MoreVert, "More", { menu = true },
                        tint = if (needsReauth) MaterialTheme.colorScheme.error else null,
                    )
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        listOf(Mailbox.SENT, Mailbox.ARCHIVE, Mailbox.TRASH, Mailbox.SPAM).forEach { b ->
                            DropdownMenuItem(
                                text = { Text(b.title) }, leadingIcon = { Icon(b.icon(), null) },
                                onClick = { menu = false; focus.clearFocus(); onSelectBox(b) },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Follow system theme") }, leadingIcon = { Icon(Icons.Default.LightMode, null) },
                            onClick = { menu = false; onResetTheme() })
                        DropdownMenuItem(text = { Text("Sender rules") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Rule, null) }, onClick = { menu = false; onNavigate("rules") })
                        DropdownMenuItem(
                            text = { Text(if (needsReauth) "Accounts — reconnect needed" else "Accounts") },
                            leadingIcon = { Icon(Icons.Default.ManageAccounts, null) },
                            onClick = { menu = false; onNavigate("accounts") },
                        )
                        DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Default.Settings, null) }, onClick = { menu = false; onNavigate("settings") })
                    }
                }
            }
            if (stackedSearch) SearchBox(query, onQuery, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SearchBox(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query, onValueChange = onQuery, modifier = modifier,
        singleLine = true, shape = Deck.pillShape,
        label = { Text("Search cached mail") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQuery(""); focus.clearFocus() }) { Icon(Icons.Default.Close, "Clear search") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
private fun TriageRadar(box: Mailbox, counts: Map<Mailbox, Int>, unreadTotal: Int, highlight: Boolean, onSelect: (Mailbox) -> Unit) {
    val chips = radar + if (radar.none { it.box == box }) listOf(RadarItem(box, box.title, box.icon(), Color(0xFF64748B))) else emptyList()
    val listState = rememberLazyListState()
    LaunchedEffect(box) {
        val index = chips.indexOfFirst { it.box == box }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(chips, key = { it.box.name }) { item ->
            val selected = highlight && item.box == box
            val count = when (item.box) {
                Mailbox.INBOX -> unreadTotal
                else -> counts[item.box] ?: 0
            }
            val deck = Deck.colors
            Row(
                Modifier
                    .clip(Deck.pillShape)
                    .background(if (selected) item.color.copy(alpha = 0.18f) else deck.card)
                    .border(1.dp, if (selected) item.color.copy(alpha = 0.6f) else deck.border, Deck.pillShape)
                    .heightIn(min = 48.dp)
                    .semantics {
                        this.selected = selected
                        contentDescription = "Open ${item.label} mailbox"
                        stateDescription = if (item.box == Mailbox.INBOX) "$count unread" else "$count messages"
                    }
                    .clickable(role = Role.Tab) { onSelect(item.box) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(item.icon, null, tint = item.color.readableOn(if (selected) item.color.copy(alpha = 0.18f).compositeOver(deck.card) else deck.card), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    item.label, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else deck.textMuted,
                )
                if (count > 0 || item.box != Mailbox.INBOX) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .clip(Deck.pillShape)
                            .background(if (count > 0) item.color else deck.elevated)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            if (count > 99) "99+" else count.toString(),
                            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                            color = if (count > 0) item.color.contrastInk() else deck.textMuted,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- tri-stream

@Composable
private fun TriStream(
    accounts: List<MailAccount>,
    messages: List<EmailMessage>,
    unread: Map<String, Int>,
    env: RowEnv,
    wide: Boolean,
    pager: PagerState,
) {
    val byAccount = remember(messages) { messages.groupBy { it.accountId } }
    if (wide) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            accounts.forEach { a ->
                StreamColumn(a, byAccount[a.id].orEmpty(), unread[a.id] ?: 0, env, Modifier.weight(1f).fillMaxHeight())
            }
        }
    } else {
        // Page 0 = "All" (every account mixed, newest first); pages 1..n = one account each.
        val scope = rememberCoroutineScope()
        val totalUnread = unread.values.sum()
        val tabsState = rememberLazyListState()
        LaunchedEffect(pager.currentPage) { tabsState.animateScrollToItem(pager.currentPage.coerceIn(0, accounts.size)) }
        Column(Modifier.fillMaxSize()) {
            LazyRow(
                state = tabsState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "all") {
                    val selected = pager.currentPage == 0
                    Row(
                        Modifier
                            .clip(Deck.pillShape)
                            .then(
                                if (selected) Modifier.background(Deck.brandGradient)
                                else Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                            )
                            .heightIn(min = 48.dp)
                            .semantics { this.selected = selected }
                            .clickable(role = Role.Tab) { env.vm.clearSelection(); scope.launch { pager.animateScrollToPage(0) } }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "All", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                        if (totalUnread > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                totalUnread.toString(), style = MaterialTheme.typography.labelSmall,
                                color = if (selected) Color.White else Deck.colors.textMuted,
                            )
                        }
                    }
                }
                items(accounts.size) { i ->
                    val a = accounts[i]
                    val c = AccountColors.of(a.colorIndex)
                    val selected = pager.currentPage == i + 1
                    Row(
                        Modifier
                            .clip(Deck.pillShape)
                            .background(if (selected) c else c.copy(alpha = 0.12f))
                            .heightIn(min = 48.dp)
                            .semantics { this.selected = selected }
                            .clickable(role = Role.Tab) { env.vm.clearSelection(); scope.launch { pager.animateScrollToPage(i + 1) } }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            a.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                            color = if (selected) c.contrastInk() else c.readableOn(Deck.colors.background),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp),
                        )
                        val n = unread[a.id] ?: 0
                        if (n > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(n.toString(), style = MaterialTheme.typography.labelSmall, color = if (selected) c.contrastInk() else c.readableOn(Deck.colors.background))
                        }
                    }
                }
            }
            HorizontalPager(state = pager, userScrollEnabled = env.selection.isEmpty(), modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp), pageSpacing = 12.dp, key = { page -> if (page == 0) "all" else accounts.getOrNull(page - 1)?.id ?: "removed-$page" }) { page ->
                if (page == 0) {
                    AllStream(messages, accounts.size, totalUnread, env)
                } else {
                    accounts.getOrNull(page - 1)?.let { a ->
                        StreamColumn(a, byAccount[a.id].orEmpty(), unread[a.id] ?: 0, env, Modifier.fillMaxSize(), showHeader = false)
                    }
                }
            }
        }
    }
}

/** Every account's mail in one list, newest first; cards keep their account-coloured stripe and badge. */
@Composable
private fun AllStream(messages: List<EmailMessage>, accountCount: Int, unread: Int, env: RowEnv) {
    val deck = Deck.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all_sub") {
            Text(
                "All $accountCount accounts · ${messages.size} conversations · $unread inbox unread",
                style = MaterialTheme.typography.labelSmall, color = deck.textMuted,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
        }
        if (messages.isEmpty()) {
            item(key = "all_empty") {
                DeckCard(contentPadding = 20.dp, modifier = Modifier.fillMaxWidth()) {
                    Text("All clear ✨", fontWeight = FontWeight.SemiBold)
                    Text("Nothing here across your accounts.", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                }
            }
        }
        items(messages, key = { it.key }) { m -> DeckMessage(m, env) }
    }
}

@Composable
private fun StreamColumn(
    account: MailAccount,
    list: List<EmailMessage>,
    unread: Int,
    env: RowEnv,
    modifier: Modifier,
    showHeader: Boolean = true,
) {
    val c = AccountColors.of(account.colorIndex)
    val deck = Deck.colors
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showHeader) {
            item(key = "header_${account.id}") {
                DeckCard(tint = c, contentPadding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(c))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(account.label, fontWeight = FontWeight.Bold, color = c.readableOn(deck.card), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(account.email, style = MaterialTheme.typography.labelSmall, color = deck.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("$unread unread", style = MaterialTheme.typography.labelSmall, color = deck.textMuted, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        } else {
            item(key = "sub_${account.id}") {
                Text(
                    "${account.email} · ${list.size} conversations · $unread inbox unread",
                    style = MaterialTheme.typography.labelSmall, color = deck.textMuted,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
            }
        }
        if (list.isEmpty()) {
            item(key = "empty_${account.id}") {
                DeckCard(contentPadding = 20.dp, modifier = Modifier.fillMaxWidth()) {
                    Text("Stream clear ✨", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (account.needsReauth) "Sign-in needed — reconnect in Accounts" else "Nothing here for ${account.label}.",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                    )
                }
            }
        }
        items(list, key = { it.key }) { m -> DeckMessage(m, env) }
    }
}

// ---------------------------------------------------------------- buckets

@Composable
private fun Buckets(
    accounts: List<MailAccount>,
    messages: List<EmailMessage>,
    accountFilter: String?,
    env: RowEnv,
    wide: Boolean,
    onFilter: (String?) -> Unit,
    selected: Category,
    onSelect: (Category) -> Unit,
) {
    val byCat = remember(messages) { messages.groupBy { it.category } }
    Column(Modifier.fillMaxSize()) {
        AccountFilterRow(accounts, accountFilter, onFilter)
        if (wide) {
            val cats = Category.entries
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                cats.chunked(2).forEach { pair ->
                    Row(
                        Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { c -> BucketPanel(c, byCat[c].orEmpty(), env, Modifier.weight(1f).fillMaxHeight()) }
                    }
                }
            }
        } else {
            val list = byCat[selected].orEmpty()
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "tiles") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Category.entries.chunked(2).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                pair.forEach { c ->
                                    BucketTile(c, byCat[c].orEmpty(), c == selected, Modifier.weight(1f)) { env.vm.clearSelection(); onSelect(c) }
                                }
                            }
                        }
                    }
                }
                if (list.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "No ${selected.short.lowercase()} mail here.", color = Deck.colors.textMuted,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(list, key = { it.key }) { m -> DeckMessage(m, env) }
            }
        }
    }
}

@Composable
private fun AccountFilterRow(accounts: List<MailAccount>, accountFilter: String?, onFilter: (String?) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all") {
            PillButton("All accounts", { onFilter(null) }, color = MaterialTheme.colorScheme.primary, filled = accountFilter == null)
        }
        items(accounts, key = { it.id }) { a ->
            PillButton(
                a.label, { onFilter(if (accountFilter == a.id) null else a.id) },
                color = AccountColors.of(a.colorIndex), filled = accountFilter == a.id,
            )
        }
    }
}

@Composable
private fun BucketTile(c: Category, list: List<EmailMessage>, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val col = c.color()
    val unread = list.count { !it.isRead }
    Column(
        modifier
            .clip(Deck.containerShape)
            .background(if (selected) col.copy(alpha = 0.18f) else Deck.colors.card)
            .border(1.dp, if (selected) col.copy(alpha = 0.6f) else Deck.colors.border, Deck.containerShape)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(col))
            Spacer(Modifier.width(6.dp))
            Text(c.short, fontWeight = FontWeight.Bold, color = col.readableOn(Deck.colors.card))
        }
        Text(list.size.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
        Text(
            if (unread > 0) "$unread unread" else list.firstOrNull()?.let { "Latest ${relativeTime(it.dateMillis)}" } ?: "Empty",
            style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted,
        )
    }
}

@Composable
private fun BucketPanel(c: Category, list: List<EmailMessage>, env: RowEnv, modifier: Modifier) {
    val col = c.color()
    Column(
        modifier
            .clip(Deck.containerShape)
            .background(Deck.colors.card.copy(alpha = 0.6f))
            .border(1.dp, Deck.colors.border, Deck.containerShape)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(col))
            Spacer(Modifier.width(8.dp))
            Text(c.title, fontWeight = FontWeight.Bold, color = col.readableOn(Deck.colors.card), modifier = Modifier.weight(1f))
            Text("${list.size}", style = MaterialTheme.typography.labelLarge, color = Deck.colors.textMuted)
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp)) {
            if (list.isEmpty()) item { Text("All clear", color = Deck.colors.textMuted, modifier = Modifier.padding(8.dp)) }
            items(list, key = { it.key }) { m -> DeckMessage(m, env) }
        }
    }
}

// ---------------------------------------------------------------- shared list pieces

@Composable
private fun MessageList(messages: List<EmailMessage>, env: RowEnv, header: String, emptyTitle: String, description: String) {
    if (messages.isEmpty()) {
        EmptyState(emptyTitle, description) {}
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "hdr") {
            Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(header, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted)
            }
        }
        items(messages, key = { it.key }) { m -> DeckMessage(m, env) }
    }
}

@Composable
private fun DeckMessage(m: EmailMessage, env: RowEnv) {
    SwipeableMessageRow(
        message = m,
        account = env.accounts[m.accountId],
        swipeLeft = if (env.selection.isEmpty()) env.settings.swipeLeft else SwipeAction.NONE,
        swipeRight = if (env.selection.isEmpty()) env.settings.swipeRight else SwipeAction.NONE,
        selected = m.key == env.selectedKey,
        onSwipe = { env.vm.onSwipe(m, it) },
        onClick = { if (env.selection.isNotEmpty()) env.vm.toggleSelect(m.key) else env.onOpen(m.key) },
        checked = m.key in env.selection,
        onLongClick = { env.vm.toggleSelect(m.key) },
        onImportant = if (env.selection.isEmpty()) ({ env.vm.setImportant(m.key, !m.important) }) else null,
        waiting = env.box == Mailbox.WAITING_ON,
        trailing = { if (env.selection.isEmpty()) Trailing(env, m) },
    )
}

@Composable
private fun Trailing(env: RowEnv, m: EmailMessage) {
    val vm = env.vm
    val accent = env.accounts[m.accountId]?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    when (env.box) {
        Mailbox.NEEDS_REPLY -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 10.dp)) {
            PillButton("Reply", { env.onCompose("REPLY", m.key, null, null) }, color = accent, filled = true)
            PillButton("No reply needed", { vm.dismissFollowUp(m.key) }, color = Deck.colors.textMuted)
        }
        Mailbox.WAITING_ON -> FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = 10.dp),
        ) {
            PillButton("Nudge", { env.onCompose("NUDGE", m.key, null, null) }, color = accent, filled = true)
            PillButton("Done", { vm.dismissFollowUp(m.key) }, color = Deck.colors.textMuted)
        }
        Mailbox.SNOOZED -> Row(Modifier.padding(top = 10.dp)) {
            PillButton("Unsnooze now", { vm.unsnooze(m.key) }, color = Color(0xFFF59E0B))
        }
        Mailbox.SPAM -> Row(Modifier.padding(top = 10.dp)) {
            PillButton("Not spam", { vm.notSpam(m.key) }, icon = Icons.Default.Inbox, color = Color(0xFF10B981))
        }
        Mailbox.INBOX -> if (m.category == Category.NEWSLETTERS && m.listUnsubscribe != null) {
            Row(Modifier.padding(top = 10.dp)) {
                PillButton("Unsubscribe", { vm.unsubscribe(m.key) }, icon = Icons.Default.AutoAwesome, color = Category.NEWSLETTERS.color())
            }
        }
        else -> Unit
    }
    if (env.box == null) {
        Text(
            "Folder: " + m.folder.name.lowercase().replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if ((env.box == Mailbox.TRASH || env.box == Mailbox.ARCHIVE || env.box == null) &&
        m.folder in setOf(Folder.TRASH, Folder.ARCHIVE)) {
        Row(Modifier.padding(top = 10.dp)) {
            PillButton("Restore to inbox", { vm.restore(m.key) }, color = accent)
        }
    }
    if (m.followUpDismissed && m.folder !in setOf(Folder.TRASH, Folder.SPAM)) {
        Row(Modifier.padding(top = 10.dp)) {
            PillButton("Resume follow-up", { vm.restoreFollowUp(m.key) }, color = accent)
        }
    }
}

// ---------------------------------------------------------------- thread slide-over

@Composable
private fun ThreadOverlay(selectedKey: String?, wide: Boolean, onClose: () -> Unit, onCompose: ComposeNav) {
    if (wide) {
        var lastKey by remember { mutableStateOf<String?>(null) }
        if (selectedKey != null) lastKey = selectedKey
        BackHandler(enabled = selectedKey != null, onBack = onClose)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sheetWidth = (maxWidth * 0.55f).coerceIn(420.dp, 680.dp)
            AnimatedVisibility(visible = selectedKey != null, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
                )
            }
            AnimatedVisibility(
                visible = selectedKey != null,
                enter = slideInHorizontally { it },
                exit = slideOutHorizontally { it },
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Surface(
                    color = Deck.colors.card,
                    shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                    modifier = Modifier
                        .width(sheetWidth)
                        .fillMaxHeight()
                        .border(1.dp, Deck.colors.border, RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)),
                ) {
                    lastKey?.let { key ->
                        val tvm: ThreadViewModel = hiltViewModel(key = "deck_pane")
                        LaunchedEffect(key) { tvm.load(key) }
                        ThreadContent(tvm, onBack = onClose, onCompose = onCompose, embedded = true)
                    }
                }
            }
        }
    } else if (selectedKey != null) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = sheet,
            containerColor = Deck.colors.card,
            dragHandle = { BottomSheetDefaults.DragHandle() },
        ) {
            val tvm: ThreadViewModel = hiltViewModel(key = "deck_sheet")
            LaunchedEffect(selectedKey) { tvm.load(selectedKey) }
            Box(Modifier.fillMaxHeight(0.94f)) {
                ThreadContent(tvm, onBack = onClose, onCompose = onCompose, embedded = true)
            }
        }
    }
}

@Composable
fun EmptyState(title: String, subtitle: String, action: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Deck.colors.textMuted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        action()
    }
}
