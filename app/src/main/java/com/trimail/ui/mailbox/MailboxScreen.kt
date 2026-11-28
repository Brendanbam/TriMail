package com.trimail.ui.mailbox

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Mailbox
import com.trimail.ui.components.MoveDialog
import com.trimail.ui.components.SnoozeDialog
import com.trimail.ui.components.SwipeableMessageRow
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.thread.ThreadContent
import com.trimail.ui.thread.ThreadViewModel
import kotlinx.coroutines.launch

typealias ComposeNav = (mode: String, key: String?, to: String?, subject: String?) -> Unit

private fun Mailbox.icon(): ImageVector = when (this) {
    Mailbox.INBOX -> Icons.Default.Inbox
    Mailbox.NEEDS_REPLY -> Icons.Default.QuestionAnswer
    Mailbox.WAITING_ON -> Icons.Default.HourglassTop
    Mailbox.SNOOZED -> Icons.Default.Snooze
    Mailbox.PINNED -> Icons.Default.PushPin
    Mailbox.SENT -> Icons.Default.Send
    Mailbox.ARCHIVE -> Icons.Default.Archive
    Mailbox.TRASH -> Icons.Default.Delete
}

@Composable
fun MailboxScreen(
    onOpenThread: (String) -> Unit,
    onCompose: ComposeNav,
    onNavigate: (String) -> Unit,
    vm: MailboxViewModel = hiltViewModel(),
) {
    val messages by vm.messages.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val settings by vm.settings.collectAsState()
    val unread by vm.unread.collectAsState()
    val counts by vm.counts.collectAsState()
    val accountFilter by vm.accountFilter.collectAsState()
    val category by vm.category.collectAsState()
    val query by vm.query.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val prompt by vm.prompt.collectAsState()
    val selectedKey by vm.selectedKey.collectAsState()

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    var searching by remember { mutableStateOf(false) }
    val accountMap = accounts.associateBy { it.id }

    LaunchedEffect(vm) {
        vm.events.collect { msg ->
            if (msg.startsWith("open:")) {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(msg.removePrefix("open:")))) }
            } else snackbar.showSnackbar(msg)
        }
    }

    when (val p = prompt) {
        is PendingPrompt.Snooze -> SnoozeDialog(onDismiss = { vm.prompt.value = null }) { vm.snooze(p.key, it) }
        is PendingPrompt.Move -> MoveDialog(onDismiss = { vm.prompt.value = null }) { vm.move(p.key, it) }
        null -> Unit
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "TriMail", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 28.dp, top = 20.dp, bottom = 12.dp),
                    )
                    Mailbox.entries.forEach { b ->
                        val badge = when (b) {
                            Mailbox.INBOX -> unread.values.sum()
                            else -> counts[b] ?: 0
                        }
                        NavigationDrawerItem(
                            label = { Text(b.title) },
                            icon = { Icon(b.icon(), null) },
                            selected = b == vm.box,
                            badge = { if (badge > 0) Text(badge.toString()) },
                            onClick = { scope.launch { drawer.close() }; if (b != vm.box) onNavigate("mailbox/${b.name}") },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 28.dp))
                    NavigationDrawerItem(
                        label = { Text("Packages & Bills") }, icon = { Icon(Icons.Default.LocalShipping, null) },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNavigate("tracker") },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    NavigationDrawerItem(
                        label = { Text("Auto-Clean") }, icon = { Icon(Icons.Default.CleaningServices, null) },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNavigate("clean") },
                        badge = { if (settings.autoClean.enabled) Text("On") },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    NavigationDrawerItem(
                        label = { Text("Sender rules") }, icon = { Icon(Icons.Default.Rule, null) },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNavigate("rules") },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    NavigationDrawerItem(
                        label = { Text("Accounts") }, icon = { Icon(Icons.Default.ManageAccounts, null) },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNavigate("accounts") },
                        badge = { if (accounts.any { it.needsReauth }) Icon(Icons.Default.Warning, null, tint = Color(0xFFD93025)) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    NavigationDrawerItem(
                        label = { Text("Settings") }, icon = { Icon(Icons.Default.Settings, null) },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNavigate("settings") },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "Menu") }
                    },
                    title = {
                        if (searching) {
                            TextField(
                                value = query, onValueChange = { vm.query.value = it },
                                placeholder = { Text("Search all mail") }, singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else Text(vm.box.title)
                    },
                    actions = {
                        IconButton(onClick = { searching = !searching; if (!searching) vm.query.value = "" }) {
                            Icon(if (searching) Icons.Default.Close else Icons.Default.Search, "Search")
                        }
                    },
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { onCompose("NEW", null, null, null) },
                    icon = { Icon(Icons.Default.Edit, null) },
                    text = { Text("Compose") },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                // Account quick-filter bar
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = accountFilter == null, onClick = { vm.accountFilter.value = null },
                            label = { Text("All" + unread.values.sum().takeIf { it > 0 }?.let { " · $it" }.orEmpty()) },
                        )
                    }
                    items(accounts, key = { it.id }) { a ->
                        val c = AccountColors.of(a.colorIndex)
                        FilterChip(
                            selected = accountFilter == a.id,
                            onClick = { vm.accountFilter.value = if (accountFilter == a.id) null else a.id },
                            leadingIcon = { Box(Modifier.size(10.dp).padding(0.dp)) { Badge(containerColor = c) } },
                            label = { Text(a.label + (unread[a.id]?.takeIf { it > 0 }?.let { " · $it" } ?: "")) },
                        )
                    }
                }
                if (vm.box == Mailbox.INBOX && query.isBlank()) {
                    val tabs = Category.entries
                    ScrollableTabRow(selectedTabIndex = category?.let { tabs.indexOf(it) + 1 } ?: 0, edgePadding = 8.dp) {
                        Tab(selected = category == null, onClick = { vm.category.value = null }, text = { Text("All") })
                        tabs.forEach { c ->
                            Tab(selected = category == c, onClick = { vm.category.value = c }, text = { Text(c.short) })
                        }
                    }
                }
                if (accounts.isEmpty()) {
                    EmptyState("No accounts yet", "Add your Gmail and Yahoo accounts to get started.") {
                        TextButton(onClick = { onNavigate("accounts") }) { Text("Add accounts") }
                    }
                    return@Column
                }

                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val twoPane = maxWidth >= 720.dp
                    val list: @Composable (Modifier) -> Unit = { mod ->
                        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = mod) {
                            if (messages.isEmpty()) {
                                EmptyState(emptyTitle(vm.box, query), "Pull down to sync.") {}
                            } else {
                                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                                    items(messages, key = { it.key }) { m ->
                                        SwipeableMessageRow(
                                            message = m,
                                            account = accountMap[m.accountId],
                                            swipeLeft = settings.swipeLeft,
                                            swipeRight = settings.swipeRight,
                                            selected = twoPane && m.key == selectedKey,
                                            onSwipe = { vm.onSwipe(m, it) },
                                            onClick = {
                                                if (twoPane) { vm.selectedKey.value = m.key } else { onOpenThread(m.key) }
                                                Unit
                                            },
                                            trailing = { Trailing(vm, m, onCompose) },
                                        )
                                        HorizontalDivider(Modifier.padding(start = 68.dp), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }
                    }
                    if (twoPane) {
                        Row(Modifier.fillMaxSize()) {
                            list(Modifier.weight(0.42f).fillMaxHeight())
                            VerticalDivider()
                            Box(Modifier.weight(0.58f).fillMaxHeight()) {
                                val key = selectedKey
                                if (key == null) {
                                    EmptyState("Select a conversation", "Your messages open here.") {}
                                } else {
                                    val tvm: ThreadViewModel = hiltViewModel(key = "pane")
                                    LaunchedEffect(key) { tvm.load(key) }
                                    ThreadContent(tvm, onBack = null, onCompose = onCompose)
                                }
                            }
                        }
                    } else list(Modifier.fillMaxSize())
                }
            }
        }
    }
}

private fun emptyTitle(box: Mailbox, query: String) = when {
    query.isNotBlank() -> "No results for “$query”"
    box == Mailbox.NEEDS_REPLY -> "Nothing needs a reply 🎉"
    box == Mailbox.WAITING_ON -> "You're not waiting on anyone"
    box == Mailbox.SNOOZED -> "Nothing snoozed"
    else -> "All caught up"
}

@Composable
private fun Trailing(vm: MailboxViewModel, m: EmailMessage, onCompose: ComposeNav) {
    when (vm.box) {
        Mailbox.NEEDS_REPLY -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            AssistChip(onClick = { onCompose("REPLY", m.key, null, null) }, label = { Text("Reply") })
            AssistChip(onClick = { vm.dismissFollowUp(m.key) }, label = { Text("No reply needed") })
        }
        Mailbox.WAITING_ON -> Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Text("Sent ${relativeTime(m.dateMillis)} · no reply", style = MaterialTheme.typography.labelSmall)
            AssistChip(onClick = { onCompose("NUDGE", m.key, null, null) }, label = { Text("Nudge") })
            AssistChip(onClick = { vm.dismissFollowUp(m.key) }, label = { Text("Done") })
        }
        Mailbox.SNOOZED -> AssistChip(onClick = { vm.unsnooze(m.key) }, label = { Text("Unsnooze now") })
        Mailbox.INBOX -> if (m.category == Category.NEWSLETTERS && m.listUnsubscribe != null) {
            AssistChip(onClick = { vm.unsubscribe(m.key) }, label = { Text("Unsubscribe") })
        }
        else -> Unit
    }
}

@Composable
fun EmptyState(title: String, subtitle: String, action: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.width(8.dp))
        action()
    }
}
