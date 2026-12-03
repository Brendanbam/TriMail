package com.trimail.ui.clean

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckSectionLabel
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.components.PillButton
import com.trimail.ui.components.StatusPill
import com.trimail.ui.theme.Deck
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanupCategory
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.SenderStat
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.SyncCoordinator
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.color
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

data class CleanPreview(val policy: AutoCleanSettings? = null, val plan: CleanPlan? = null, val error: Boolean = false)
data class CleanupRows<T>(val items: List<T> = emptyList(), val loading: Boolean = true, val error: Boolean = false)

private data class SenderConfirmation(val sender: SenderStat, val archive: Boolean)

private fun startsAutoTrash(previous: AutoCleanSettings, next: AutoCleanSettings): Boolean {
    if (!next.enabled || next.promoAction != CleanAction.TRASH) return false
    return (listOf<String?>(null) + previous.accountDays.keys + next.accountDays.keys).any { accountId ->
        val before = previous.days(CleanupCategory.PROMOTION, accountId)
        val after = next.days(CleanupCategory.PROMOTION, accountId)
        after > 0 && (!previous.enabled || previous.promoAction != CleanAction.TRASH ||
            before == 0 || after < before || (previous.onlyRead && !next.onlyRead))
    }
}

@HiltViewModel
class AutoCleanViewModel @Inject constructor(
    private val repo: MailRepository,
    private val settingsRepo: SettingsRepository,
    private val coordinator: SyncCoordinator,
    accountsRepo: AccountRepository,
) : ViewModel() {

    val settings = settingsRepo.settings.map<AppSettings, AppSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val accounts = accountsRepo.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val reload = MutableStateFlow(0)
    private val settingsLock = Mutex()
    val preview = combine(
        settingsRepo.settings.map { it.autoClean.copy(enabled = true) }.distinctUntilChanged(), reload,
    ) { policy, _ -> policy }.flatMapLatest { policy ->
        flow {
            emit(CleanPreview(policy))
            emit(CleanPreview(policy, repo.planAutoClean(policy)))
        }.catch { emit(CleanPreview(policy, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CleanPreview())

    private fun <T> load(source: Flow<List<T>>) = reload.flatMapLatest {
        source.map { CleanupRows(it, loading = false) }
            .onStart { emit(CleanupRows<T>()) }
            .catch { emit(CleanupRows<T>(loading = false, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CleanupRows<T>())

    val history = load(repo.observeCleanHistory())
    val senders = load(repo.observeNeverOpenedSenders())
    val pending = repo.observePendingActions().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val workLabel = MutableStateFlow<String?>(null)
    val handledSenders = MutableStateFlow(setOf<String>())

    private val _msg = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _msg.asSharedFlow()

    fun refreshPreview() { reload.value++ }

    fun update(block: (AutoCleanSettings) -> AutoCleanSettings, confirmedTrash: Boolean = false) = viewModelScope.launch {
        try {
            settingsLock.withLock {
                if (workLabel.value != null) return@withLock
                val current = settingsRepo.current().autoClean
                val next = block(current)
                if (!confirmedTrash && startsAutoTrash(current, next)) {
                    // A second quick settings tap may have raced the screen's previous snapshot.
                    _msg.tryEmit("Automatic Trash needs confirmation. Review the updated settings and try again.")
                    return@withLock
                }
                settingsRepo.setAutoClean(next)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _msg.tryEmit("Could not save cleanup settings")
        }
    }

    private fun work(label: String, failure: String, block: suspend () -> Unit) {
        if (workLabel.value != null) return
        workLabel.value = label
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _msg.tryEmit(failure)
            } finally {
                workLabel.value = null
                refreshPreview()
            }
        }
    }

    fun cleanNow(confirmedPlan: CleanPlan) = work("Cleaning…", "Could not complete cleanup; check pending changes") {
        val n = coordinator.cleanNow(confirmedPlan)
        _msg.tryEmit("$n moves confirmed by your mail providers. Pending changes are shown separately.")
    }

    fun undo(key: String) = work("Requesting restore…", "Restore failed") {
        repo.undoClean(key)
        _msg.tryEmit("Restore requested — check pending changes or your inbox")
    }

    fun unsubscribe(s: SenderStat) {
        val key = s.unsubscribeKey ?: return
        work("Requesting unsubscribe…", "Unsubscribe could not be completed") {
            when (val r = repo.unsubscribe(key)) {
                is UnsubscribeOutcome.Done -> { handledSenders.value += s.email; _msg.tryEmit(r.how) }
                is UnsubscribeOutcome.Failed -> _msg.tryEmit(r.reason)
                is UnsubscribeOutcome.OpenUrl -> _msg.tryEmit("open:" + r.url)
            }
        }
    }

    fun autoArchive(s: SenderStat) = work(
        "Creating sender rule…", "Could not finish auto-archive setup; check Sender rules and pending changes",
    ) {
        val n = repo.autoArchiveSender(s.email)
        handledSenders.value += s.email
        _msg.tryEmit("Future mail from ${s.name.ifBlank { s.email }} will skip the inbox" +
            if (n > 0) " · $n archive moves confirmed" else " · check pending changes for current mail")
    }
}

@Composable
fun AutoCleanScreen(onBack: () -> Unit, vm: AutoCleanViewModel = hiltViewModel()) {
    val loadedSettings by vm.settings.collectAsState()
    val all = loadedSettings
    if (all == null) {
        Scaffold(containerColor = Deck.colors.background, topBar = { DeckTopBar("Auto-Clean", onBack) }) { padding ->
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp))
            }
        }
        return
    }
    val s = all.autoClean
    val accounts by vm.accounts.collectAsState()
    var selectedAccount by rememberSaveable { mutableStateOf<String?>(null) }
    val accountId = selectedAccount?.takeIf { selected -> accounts.any { it.id == selected } }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    val preview by vm.preview.collectAsState()
    val senders by vm.senders.collectAsState()
    val history by vm.history.collectAsState()
    val pending by vm.pending.collectAsState()
    val handled by vm.handledSenders.collectAsState()
    val workLabel by vm.workLabel.collectAsState()
    val working = workLabel != null
    val previewCurrent = preview.policy == s.copy(enabled = true)
    val plan = preview.plan.takeIf { previewCurrent }
    val visibleSenders = senders.items.filter { it.email !in handled }
    val snackbar = remember { SnackbarHostState() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var confirmPlan by remember { mutableStateOf<CleanPlan?>(null) }
    var confirmSender by remember { mutableStateOf<SenderConfirmation?>(null) }
    var confirmPolicy by remember { mutableStateOf<((AutoCleanSettings) -> AutoCleanSettings)?>(null) }

    fun changePolicy(change: (AutoCleanSettings) -> AutoCleanSettings) {
        val next = change(s)
        if (startsAutoTrash(s, next)) confirmPolicy = change else vm.update(change)
    }

    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            if (m.startsWith("open:")) {
                if (runCatching {
                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(m.removePrefix("open:"))))
                }.isFailure) snackbar.showSnackbar("Could not open the unsubscribe page")
            } else snackbar.showSnackbar(m)
        }
    }

    Scaffold(
        containerColor = Deck.colors.background,
        topBar = { DeckTopBar("Auto-Clean", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val deck = Deck.colors
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                DeckCard(tint = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Deck.brandGradient),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Default.CleaningServices, null, tint = Color.White) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Clean automatically every day", fontWeight = FontWeight.Bold)
                            Text(
                                if (all.lastAutoClean > 0) "Last ran ${relativeTime(all.lastAutoClean)}" else "Runs after a background sync, once a day",
                                style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                            )
                        }
                        Switch(
                            checked = s.enabled, onCheckedChange = { on -> changePolicy { it.copy(enabled = on) } },
                            enabled = !working, modifier = Modifier.semantics { contentDescription = "Clean automatically every day" },
                        )
                    }
                }
            }

            item {
                DeckCard(tint = if ((plan?.size ?: 0) > 0) Category.RECEIPTS.color() else null, modifier = Modifier.fillMaxWidth()) {
                    val headline = when {
                        !previewCurrent -> "Calculating cleanup estimate…"
                        preview.error -> "Could not calculate cleanup estimate"
                        plan == null -> "Calculating cleanup estimate…"
                        plan.size == 0 -> "No eligible messages right now"
                        else -> "Ready to tidy ${plan.size} message${if (plan.size == 1) "" else "s"}"
                    }
                    Text(headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (previewCurrent && preview.error) "Try refreshing the estimate before cleaning."
                        else "All connected accounts · Based on downloaded mail and your current settings. Eligibility is checked again before moving messages.",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (plan != null && plan.size > 0) {
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            plan.byCategory.forEach { (c, n) -> StatusPill("${c.short} · $n", c.tint()) }
                        }
                        val trash = plan.items.count { it.action == CleanAction.TRASH }
                        Text("${plan.size - trash} to Archive · $trash to Trash", style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    if (working || (!previewCurrent || (!preview.error && plan == null))) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(workLabel ?: "Checking eligible messages…", color = deck.textMuted)
                        }
                    }
                    FlowRow(
                        modifier = Modifier.padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (plan != null && plan.size > 0 && !preview.error) {
                            PillButton("View eligible emails", { showPreview = true }, enabled = !working)
                            PillButton(
                                "Clean now", { confirmPlan = plan }, icon = Icons.Default.CleaningServices,
                                color = Category.RECEIPTS.color(), filled = true, enabled = !working,
                            )
                        }
                        PillButton("Refresh estimate", vm::refreshPreview, enabled = !working && previewCurrent && (plan != null || preview.error))
                    }
                }
            }

            item {
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text("What gets tidied", fontWeight = FontWeight.Bold)
                    Text("Choose retention for all accounts, or override a specific mailbox.", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                    FlowRow(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillButton("All accounts", { selectedAccount = null }, filled = accountId == null,
                            modifier = Modifier.semantics { selected = accountId == null }, enabled = !working)
                        accounts.forEach { a ->
                            PillButton(a.label, { selectedAccount = a.id }, filled = accountId == a.id,
                                modifier = Modifier.semantics { selected = accountId == a.id }, enabled = !working)
                        }
                    }
                    if (accountId != null) Text("Editing ${accounts.firstOrNull { it.id == accountId }?.email.orEmpty()}. Use default to inherit the all-account setting.",
                        modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                    else Text("New categories start disabled for existing Auto-Clean setups. Enable the ones you want.",
                        modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                    CleanupCategory.entries.forEach { c ->
                        key(c, accountId) {
                            if (c.isProtected) {
                                Column(Modifier.padding(top = 12.dp)) {
                                    Text(c.title, fontWeight = FontWeight.SemiBold)
                                    Text("Always protected · Never cleaned", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                                }
                            } else {
                                val override = accountId?.let { s.accountDays[it]?.get(c) }
                                DaysChoice(c, s.days(c, accountId), accountId != null, override == null, !working) { days ->
                                    changePolicy { it.withDays(c, days, accountId) }
                                }
                            }
                        }
                    }

                    Text("Promotions go to (all accounts)", style = MaterialTheme.typography.bodyMedium, color = deck.textMuted, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CleanAction.entries.forEach { a ->
                            PillButton(
                                a.title, { changePolicy { it.copy(promoAction = a) } },
                                modifier = Modifier.semantics { selected = s.promoAction == a },
                                color = Category.NEWSLETTERS.color(), filled = s.promoAction == a, enabled = !working,
                            )
                        }
                    }
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Only clean mail I've opened", fontWeight = FontWeight.SemiBold)
                            Text("Unread mail stays put until you've seen it", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                        }
                        Switch(
                            checked = s.onlyRead, onCheckedChange = { v -> changePolicy { it.copy(onlyRead = v) } },
                            enabled = !working, modifier = Modifier.semantics { contentDescription = "Only clean mail I've opened" },
                        )
                    }
                    Text(
                        "Personal mail, security alerts, Important, pinned, starred, snoozed, labelled and Needs Reply mail are protected. " +
                            "Shipping mail requires clear, confirmed delivery; multiple or uncertain tracking numbers stay protected. Only promotions may go to Trash; other categories are archive-only.",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }

            item {
                DeckSectionLabel("Cleanup history")
                Text("Server-confirmed moves only. Restore individual messages to your inbox.", color = deck.textMuted,
                    style = MaterialTheme.typography.bodySmall)
                if (pending > 0) Text("$pending mail changes pending (all mail actions)", color = deck.textMuted,
                    style = MaterialTheme.typography.labelSmall)
                when {
                    history.loading -> Text("Loading cleanup history…", color = deck.textMuted)
                    history.error -> {
                        Text("Could not load cleanup history.", color = MaterialTheme.colorScheme.error)
                        PillButton("Retry loading", vm::refreshPreview, enabled = !working)
                    }
                    history.items.isEmpty() -> Text("No confirmed cleanup moves yet.", color = deck.textMuted)
                }
            }
            items(history.items, key = { "clean:" + it.key }) { entry ->
                DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    Text(entry.subject.ifBlank { "(no subject)" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${entry.action.title} · ${relativeTime(entry.cleanedAt)}", color = deck.textMuted,
                        style = MaterialTheme.typography.labelSmall)
                    if (entry.canRestore) PillButton("Restore to inbox", { vm.undo(entry.key) }, color = deck.textMuted, enabled = !working, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item {
                DeckSectionLabel("Senders you never open")
                Text(
                    "Bulk senders from the last 90 days where you've left at least half their mail unopened.",
                    style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(horizontal = 4.dp),
                )
                when {
                    senders.loading -> Text("Loading senders…", color = deck.textMuted)
                    senders.error -> {
                        Text("Could not load sender suggestions.", color = MaterialTheme.colorScheme.error)
                        PillButton("Retry loading", vm::refreshPreview, enabled = !working)
                    }
                    visibleSenders.isEmpty() -> Text("No remaining suggestions.", color = deck.textMuted, modifier = Modifier.padding(4.dp, 12.dp))
                }
            }

            items(visibleSenders, key = { it.email }) { st ->
                DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
                    Text(st.name.ifBlank { st.email }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${st.email} · ${st.total} emails, ${st.unread} unopened",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 10.dp)) {
                        if (st.unsubscribeKey != null) {
                            PillButton("Unsubscribe", { confirmSender = SenderConfirmation(st, archive = false) }, color = Category.NEWSLETTERS.color(), enabled = !working)
                        }
                        PillButton("Always archive", { confirmSender = SenderConfirmation(st, archive = true) }, color = deck.textMuted, enabled = !working)
                    }
                }
            }
        }
    }

    if (showPreview && plan != null) {
        val accountLabels = accounts.associate { it.id to it.label }
        AlertDialog(
            onDismissRequest = { showPreview = false },
            title = { Text("Eligible emails across accounts (${plan.size})") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(plan.items, key = { it.key }) { entry ->
                        Column {
                            Text(entry.subject.ifBlank { "(no subject)" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(entry.sender, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${accountLabels[entry.accountId] ?: "Mailbox"} · ${entry.category.short} · ${entry.action.title}",
                                style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPreview = false }) { Text("Close") }
            },
        )
    }

    confirmPlan?.let { confirmed ->
        val trash = confirmed.items.count { it.action == CleanAction.TRASH }
        val archive = confirmed.size - trash
        AlertDialog(
            onDismissRequest = { confirmPlan = null },
            title = { Text("Clean up to ${confirmed.size} messages?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$archive to Archive · $trash to Trash", fontWeight = FontWeight.Bold)
                    Text("This cleans across all connected accounts, including in Gmail and Yahoo. Messages that no longer qualify are skipped.")
                    Text("No email is permanently deleted by Auto-Clean. Providers may later empty Trash automatically. Confirmed moves appear in Cleanup history, where you can request a restore.")
                }
            },
            confirmButton = {
                TextButton(enabled = !working, onClick = { confirmPlan = null; vm.cleanNow(confirmed) }) {
                    Text("Move messages", color = if (trash > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = { TextButton(onClick = { confirmPlan = null }) { Text("Cancel") } },
        )
    }

    confirmSender?.let { confirmed ->
        val sender = confirmed.sender
        AlertDialog(
            onDismissRequest = { confirmSender = null },
            title = { Text(if (confirmed.archive) "Create archive rule?" else "Unsubscribe from this sender?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(sender.email, fontWeight = FontWeight.Bold)
                    Text(
                        if (confirmed.archive) "This creates a sender rule and requests archive of existing matching inbox mail across your accounts. Future messages from this address will skip the inbox. You can edit the rule in Sender rules."
                        else "This requests unsubscribe for the selected mailing list. It may send a request or open a website for confirmation. Existing emails remain in your mailbox."
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !working, onClick = {
                    confirmSender = null
                    if (confirmed.archive) vm.autoArchive(confirmed.sender) else vm.unsubscribe(confirmed.sender)
                }) { Text(if (confirmed.archive) "Create rule" else "Unsubscribe") }
            },
            dismissButton = { TextButton(onClick = { confirmSender = null }) { Text("Cancel") } },
        )
    }

    confirmPolicy?.let { change ->
        AlertDialog(
            onDismissRequest = { confirmPolicy = null },
            title = { Text("Enable automatic moves to Trash?") },
            text = {
                Text("Eligible promotions will be moved to Trash during daily cleanup, including in Gmail and Yahoo. Other categories are only archived. Providers may later empty Trash. You can change this policy at any time.",
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(enabled = !working, onClick = { confirmPolicy = null; vm.update(change, confirmedTrash = true) }) {
                    Text("Enable", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmPolicy = null }) { Text("Cancel") } },
        )
    }
}

private fun CleanupCategory.tint(): Color = when (this) {
    CleanupCategory.PROMOTION, CleanupCategory.NEWSLETTER -> Category.NEWSLETTERS.color()
    CleanupCategory.SHIPPING, CleanupCategory.RECEIPT -> Category.RECEIPTS.color()
    CleanupCategory.BILL -> Category.BILLS.color()
    else -> Category.PRIMARY.color()
}

@Composable
private fun DaysChoice(category: CleanupCategory, days: Int, perAccount: Boolean, inherited: Boolean, enabled: Boolean, onPick: (Int?) -> Unit) {
    val options = when (category) {
        CleanupCategory.VERIFICATION -> listOf(1, 3, 7, 14)
        CleanupCategory.SHIPPING -> listOf(1, 3, 7, 14)
        CleanupCategory.PROMOTION, CleanupCategory.NEWSLETTER, CleanupCategory.SOCIAL -> listOf(3, 7, 14, 30)
        CleanupCategory.BILL -> listOf(60, 90, 180, 365)
        else -> listOf(14, 30, 60, 90)
    }
    var custom by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(top = 12.dp)) {
        Text(category.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        val current = if (days == 0) "Never" else "$days days"
        val detail = if (category == CleanupCategory.SHIPPING) "Only confirmed deliveries, based on message age" else "Older than selected age"
        Text("$detail · $current${if (perAccount && inherited) " (default)" else ""}", style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (perAccount) {
                PillButton("Use default", { onPick(null) }, modifier = Modifier.semantics { selected = inherited },
                    color = category.tint(), filled = inherited, enabled = enabled)
            }
            (options + 0).forEach { d ->
                val picked = days == d && (!perAccount || !inherited)
                PillButton(if (d == 0) "Never" else "$d days", { onPick(d) },
                    modifier = Modifier.semantics { selected = picked }, color = category.tint(), filled = picked, enabled = enabled)
            }
            val customSelected = days > 0 && days !in options && (!perAccount || !inherited)
            PillButton(if (customSelected) "Custom · $days days" else "Custom", { input = days.takeIf { it > 0 }?.toString().orEmpty(); custom = true },
                modifier = Modifier.semantics { selected = customSelected }, color = category.tint(), filled = customSelected, enabled = enabled)
        }
    }
    if (custom) {
        val value = input.toIntOrNull()
        val valid = value != null && value in 1..3650
        AlertDialog(
            onDismissRequest = { custom = false },
            title = { Text("Custom retention") },
            text = {
                OutlinedTextField(value = input, onValueChange = { input = it.filter(Char::isDigit).take(4) },
                    label = { Text("Days (1–3650)") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    isError = input.isNotEmpty() && !valid)
            },
            confirmButton = { TextButton(enabled = enabled && valid, onClick = { custom = false; onPick(value) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { custom = false }) { Text("Cancel") } },
        )
    }
}
