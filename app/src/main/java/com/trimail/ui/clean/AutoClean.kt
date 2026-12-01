package com.trimail.ui.clean

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import com.trimail.domain.model.CleanPlan
import com.trimail.domain.model.SenderStat
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.SyncCoordinator
import com.trimail.ui.components.CategoryChip
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.color
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AutoCleanViewModel @Inject constructor(
    private val repo: MailRepository,
    private val settingsRepo: SettingsRepository,
    private val coordinator: SyncCoordinator,
) : ViewModel() {

    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val history = repo.observeCleanHistory().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val pending = repo.observePendingActions().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val senders = repo.observeNeverOpenedSenders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val preview = MutableStateFlow(CleanPlan(emptyList()))
    val working = MutableStateFlow(false)
    val handledSenders = MutableStateFlow(setOf<String>())

    private val _msg = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _msg.asSharedFlow()

    init {
        // Re-preview whenever the policy changes.
        viewModelScope.launch {
            settingsRepo.settings.map { it.autoClean.copy(enabled = true) }.distinctUntilChanged().collectLatest { refreshPreview(it) }
        }
    }

    private suspend fun refreshPreview(s: AutoCleanSettings = settings.value.autoClean) {
        preview.value = runCatching { repo.planAutoClean(s) }.getOrDefault(CleanPlan(emptyList()))
    }

    fun update(block: (AutoCleanSettings) -> AutoCleanSettings) = viewModelScope.launch {
        settingsRepo.setAutoClean(block(settings.value.autoClean))
    }

    fun cleanNow(confirmedPlan: CleanPlan) = viewModelScope.launch {
        working.value = true
        val n = runCatching { coordinator.cleanNow(confirmedPlan) }.getOrElse { _msg.tryEmit(it.message ?: "Clean failed"); -1 }
        working.value = false
        if (n >= 0) _msg.tryEmit("$n moves confirmed by your mail providers. Pending changes are shown separately.")
        refreshPreview()
    }

    fun undo(key: String) = viewModelScope.launch {
        runCatching { repo.undoClean(key) }
            .onSuccess { _msg.tryEmit("Restore requested — check pending changes or your inbox") }
            .onFailure { _msg.tryEmit(it.message ?: "Restore failed") }
    }

    fun unsubscribe(s: SenderStat) = viewModelScope.launch {
        val key = s.unsubscribeKey ?: return@launch
        when (val r = repo.unsubscribe(key)) {
            is UnsubscribeOutcome.Done -> { handledSenders.value += s.email; _msg.tryEmit(r.how) }
            is UnsubscribeOutcome.Failed -> _msg.tryEmit(r.reason)
            is UnsubscribeOutcome.OpenUrl -> _msg.tryEmit("open:" + r.url)
        }
    }

    fun autoArchive(s: SenderStat) = viewModelScope.launch {
        val n = runCatching { repo.autoArchiveSender(s.email) }.getOrDefault(0)
        handledSenders.value += s.email
        _msg.tryEmit("Future mail from ${s.name.ifBlank { s.email }} will skip the inbox" + if (n > 0) " · archived $n" else "")
        refreshPreview()
    }
}

@Composable
fun AutoCleanScreen(onBack: () -> Unit, vm: AutoCleanViewModel = hiltViewModel()) {
    val all by vm.settings.collectAsState()
    val s = all.autoClean
    val plan by vm.preview.collectAsState()
    val senders by vm.senders.collectAsState()
    val history by vm.history.collectAsState()
    val pending by vm.pending.collectAsState()
    val handled by vm.handledSenders.collectAsState()
    val working by vm.working.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var confirmPlan by remember { mutableStateOf<CleanPlan?>(null) }

    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            if (m.startsWith("open:")) runCatching {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(m.removePrefix("open:"))))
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
                        Switch(checked = s.enabled, onCheckedChange = { on -> vm.update { it.copy(enabled = on) } })
                    }
                }
            }

            item {
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text("What gets tidied", fontWeight = FontWeight.Bold)
                    DaysChoice(Category.NEWSLETTERS, "Newsletters & promos older than", listOf(3, 7, 14, 30), s.promoDays, allowNever = true) { d -> vm.update { it.copy(promoDays = d) } }
                    DaysChoice(Category.RECEIPTS, "Receipts & orders older than", listOf(14, 30, 60, 90), s.receiptDays, allowNever = true) { d -> vm.update { it.copy(receiptDays = d) } }
                    DaysChoice(Category.BILLS, "Bills & subscriptions older than", listOf(60, 90, 180), s.billDays, allowNever = true) { d -> vm.update { it.copy(billDays = d) } }

                    Text("Promos go to", style = MaterialTheme.typography.bodyMedium, color = deck.textMuted, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CleanAction.entries.forEach { a ->
                            PillButton(a.title, { vm.update { it.copy(promoAction = a) } }, color = Category.NEWSLETTERS.color(), filled = s.promoAction == a)
                        }
                    }
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Only clean mail I've opened", fontWeight = FontWeight.SemiBold)
                            Text("Unread mail stays put until you've seen it", style = MaterialTheme.typography.bodySmall, color = deck.textMuted)
                        }
                        Switch(checked = s.onlyRead, onCheckedChange = { v -> vm.update { it.copy(onlyRead = v) } })
                    }
                    Text(
                        "Never touched: Primary mail, anything pinned, starred, snoozed, labelled by a rule, or waiting on your reply. " +
                            "Receipts with a tracking number are kept for at least 14 days. Receipts and bills are only ever archived.",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }

            item {
                DeckCard(tint = if (plan.size > 0) Category.RECEIPTS.color() else null, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (plan.size == 0) "Your inbox is already tidy ✨" else "Ready to tidy ${plan.size} message${if (plan.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    )
                    if (plan.size > 0) {
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            plan.byCategory.forEach { (c, n) -> StatusPill("${c.short} · $n", c.color()) }
                        }
                        Spacer(Modifier.height(14.dp))
                        if (working) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Cleaning…", color = deck.textMuted)
                            }
                        } else {
                            PillButton(
                                "Clean now", { confirmPlan = plan }, icon = Icons.Default.CleaningServices,
                                color = Category.RECEIPTS.color(), filled = true, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                DeckSectionLabel("Cleanup history")
                Text("Server-confirmed moves only. Restore individual messages to your inbox.", color = deck.textMuted,
                    style = MaterialTheme.typography.bodySmall)
                if (pending > 0) Text("$pending mail changes pending (all mail actions)", color = deck.textMuted,
                    style = MaterialTheme.typography.labelSmall)
                if (history.isEmpty()) Text("No confirmed cleanup moves yet.", color = deck.textMuted)
            }
            items(history, key = { "clean:" + it.key }) { entry ->
                DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    Text(entry.subject.ifBlank { "(no subject)" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${entry.action.title} · ${relativeTime(entry.cleanedAt)}", color = deck.textMuted,
                        style = MaterialTheme.typography.labelSmall)
                    if (entry.canRestore) PillButton("Restore to inbox", { vm.undo(entry.key) }, color = deck.textMuted)
                }
            }
            item {
                DeckSectionLabel("Senders you never open")
                Text(
                    "Bulk senders from the last 90 days where you've left at least half their mail unopened.",
                    style = MaterialTheme.typography.bodySmall, color = deck.textMuted, modifier = Modifier.padding(horizontal = 4.dp),
                )
                if (senders.isEmpty()) Text("None yet — nice.", color = deck.textMuted, modifier = Modifier.padding(4.dp, 12.dp))
            }

            items(senders.filter { it.email !in handled }, key = { it.email }) { st ->
                DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
                    Text(st.name.ifBlank { st.email }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${st.email} · ${st.total} emails, ${st.unread} unopened",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                        if (st.unsubscribeKey != null) {
                            PillButton("Unsubscribe", { vm.unsubscribe(st) }, color = Category.NEWSLETTERS.color(), filled = true)
                        }
                        PillButton("Always archive", { vm.autoArchive(st) }, color = deck.textMuted)
                    }
                }
            }
        }
    }

    confirmPlan?.let { confirmed ->
        AlertDialog(
            onDismissRequest = { confirmPlan = null },
            title = { Text("Clean ${confirmed.size} messages?") },
            text = {
                Text(
                    if (confirmed.items.any { it.action == CleanAction.TRASH }) "Promos go to Trash; receipts and bills are archived. This also happens in Gmail and Yahoo."
                    else "Everything is archived — still searchable and still in Gmail / Yahoo, just out of your inbox."
                )
            },
            confirmButton = { TextButton(onClick = { confirmPlan = null; vm.cleanNow(confirmed) }) { Text("Clean") } },
            dismissButton = { TextButton(onClick = { confirmPlan = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DaysChoice(category: Category, title: String, options: List<Int>, selected: Int, allowNever: Boolean, onPick: (Int) -> Unit) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = category.color(), fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { d -> PillButton("$d days", { onPick(d) }, color = category.color(), filled = selected == d) }
            if (allowNever) PillButton("Never", { onPick(0) }, color = category.color(), filled = selected == 0)
        }
    }
}
