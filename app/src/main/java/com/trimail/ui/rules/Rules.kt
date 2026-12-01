package com.trimail.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.RuleAction
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderRule
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.RulesRepository
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.theme.Deck
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RulesViewModel @Inject constructor(
    private val rules: RulesRepository,
    private val mail: MailRepository,
) : ViewModel() {
    val list: StateFlow<List<SenderRule>?> = rules.observeRules().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _msg = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = _msg.asSharedFlow()
    val applying = MutableStateFlow(false)

    fun save(r: SenderRule) = viewModelScope.launch {
        try { rules.save(r) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { _msg.tryEmit("Couldn't save rule. Try again.") }
    }

    fun delete(id: Long) = viewModelScope.launch {
        try { rules.delete(id) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { _msg.tryEmit("Couldn't delete rule. Try again.") }
    }

    fun applyNow() = viewModelScope.launch {
        if (applying.value) return@launch
        applying.value = true
        try {
            val n = mail.applyRulesToExisting()
            _msg.tryEmit("Rules applied to $n message${if (n == 1) "" else "s"}")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _msg.tryEmit("Couldn't finish applying rules. Try again.") }
        finally { applying.value = false }
    }
}

@Composable
fun RulesScreen(onBack: () -> Unit, vm: RulesViewModel = hiltViewModel()) {
    val rules by vm.list.collectAsState()
    val applying by vm.applying.collectAsState()
    val existing = rules.orEmpty()
    var editing by remember { mutableStateOf<SenderRule?>(null) }
    var confirmDelete by remember { mutableStateOf<SenderRule?>(null) }
    var confirmApply by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        containerColor = Deck.colors.background,
        topBar = { DeckTopBar("Sender & domain rules", onBack) },
        bottomBar = {
            Surface(color = Deck.colors.background) {
                Button(
                    onClick = { editing = SenderRule(match = RuleMatch.DOMAIN, pattern = "", action = RuleAction.ARCHIVE) },
                    enabled = rules != null && !applying,
                    modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("New rule")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text("Organize incoming mail automatically", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Enabled rules run on new mail across your connected accounts. You can also apply them to mail you already have.", style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted)
                    TextButton(onClick = { confirmApply = true }, enabled = !applying && existing.any { it.enabled }) {
                        if (applying) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp)); Text("Applying rules…")
                        } else {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAddCheck, null)
                            Spacer(Modifier.width(6.dp)); Text("Apply to existing mail")
                        }
                    }
                }
            }
            if (rules == null) item {
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text("Loading rules…", color = Deck.colors.textMuted)
                    }
                }
            } else if (existing.isEmpty()) item {
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No rules yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Create a rule to label, archive, mute, pin or block messages from a sender or domain.", color = Deck.colors.textMuted)
                }
            }
            items(existing, key = { it.id }) { r ->
                DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text(if (r.match == RuleMatch.DOMAIN) "Domain" else "Sender address", style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
                    Text((if (r.match == RuleMatch.DOMAIN) "@" else "") + r.pattern.removePrefix("@"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(r.action.title + (r.label?.takeIf { r.action == RuleAction.LABEL }?.let { " → “$it”" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                    Row(
                        Modifier.fillMaxWidth().toggleable(value = r.enabled, enabled = !applying, role = Role.Switch, onValueChange = { vm.save(r.copy(enabled = it)) }).padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (r.enabled) "Enabled" else "Disabled", color = Deck.colors.textMuted)
                        Switch(checked = r.enabled, onCheckedChange = null, enabled = !applying)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { editing = r }, enabled = !applying) {
                            Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Edit")
                        }
                        TextButton(onClick = { confirmDelete = r }, enabled = !applying) {
                            Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Delete")
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this rule?") },
            text = { Text("The rule for ${r.pattern} won't run on future mail. Changes it has already made are not undone.", modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { vm.delete(r.id); confirmDelete = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
    if (confirmApply) AlertDialog(
        onDismissRequest = { confirmApply = false },
        title = { Text("Apply enabled rules?") },
        text = { Text("This will run your enabled rules on existing mail. Depending on the actions you've chosen, messages may be moved, marked read, pinned, or labelled.") },
        confirmButton = { TextButton(onClick = { confirmApply = false; vm.applyNow() }) { Text("Apply rules") } },
        dismissButton = { TextButton(onClick = { confirmApply = false }) { Text("Cancel") } },
    )

    editing?.let { start ->
        var match by remember(start) { mutableStateOf(start.match) }
        var pattern by remember(start) { mutableStateOf(start.pattern) }
        var action by remember(start) { mutableStateOf(start.action) }
        var label by remember(start) { mutableStateOf(start.label.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            modifier = Modifier.imePadding(),
            title = { Text(if (start.id == 0L) "New rule" else "Edit rule") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("When the sender…", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RuleMatch.entries.forEach { m -> FilterChip(selected = match == m, onClick = { match = m }, label = { Text(m.title) }) }
                    }
                    OutlinedTextField(
                        pattern, { pattern = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (match == RuleMatch.DOMAIN) "Domain, e.g. amazon.com" else "Address, e.g. news@shop.com") },
                        keyboardOptions = KeyboardOptions(keyboardType = if (match == RuleMatch.SENDER) KeyboardType.Email else KeyboardType.Uri, imeAction = ImeAction.Done),
                    )
                    Text("Then…", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RuleAction.entries.forEach { a -> FilterChip(selected = action == a, onClick = { action = a }, label = { Text(a.title) }) }
                    }
                    if (action == RuleAction.LABEL) OutlinedTextField(
                        label, { label = it }, label = { Text("Label") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = pattern.trim().removePrefix("@").isNotBlank() && (action != RuleAction.LABEL || label.isNotBlank()), onClick = {
                    vm.save(start.copy(match = match, pattern = pattern.trim(), action = action, label = label.ifBlank { null }))
                    editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}
