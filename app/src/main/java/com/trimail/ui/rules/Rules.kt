package com.trimail.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.RuleAction
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderRule
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.RulesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RulesViewModel @Inject constructor(
    private val rules: RulesRepository,
    private val mail: MailRepository,
) : ViewModel() {
    val list = rules.observeRules().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _msg = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = _msg.asSharedFlow()

    fun save(r: SenderRule) = viewModelScope.launch { rules.save(r) }
    fun delete(id: Long) = viewModelScope.launch { rules.delete(id) }
    fun applyNow() = viewModelScope.launch {
        val n = runCatching { mail.applyRulesToExisting() }.getOrDefault(0)
        _msg.tryEmit("Rules applied to $n message${if (n == 1) "" else "s"}")
    }
}

@Composable
fun RulesScreen(onBack: () -> Unit, vm: RulesViewModel = hiltViewModel()) {
    val rules by vm.list.collectAsState()
    var editing by remember { mutableStateOf<SenderRule?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sender & domain rules") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { vm.applyNow() }) { Icon(Icons.AutoMirrored.Filled.PlaylistAddCheck, "Apply to existing mail") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = SenderRule(match = RuleMatch.DOMAIN, pattern = "", action = RuleAction.ARCHIVE) },
                icon = { Icon(Icons.Default.Add, null) }, text = { Text("New rule") },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Text(
                    "Rules run on every new message across all three accounts. Tap ✓ in the top bar to apply them to mail you already have.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
                )
            }
            items(rules, key = { it.id }) { r ->
                ListItem(
                    headlineContent = { Text((if (r.match == RuleMatch.DOMAIN) "@" else "") + r.pattern.removePrefix("@")) },
                    supportingContent = { Text(r.action.title + (r.label?.takeIf { r.action == RuleAction.LABEL }?.let { " → “$it”" } ?: "")) },
                    trailingContent = {
                        Row {
                            Switch(checked = r.enabled, onCheckedChange = { vm.save(r.copy(enabled = it)) })
                            IconButton(onClick = { vm.delete(r.id) }) { Icon(Icons.Default.Delete, "Delete") }
                        }
                    },
                    modifier = Modifier.padding(0.dp),
                )
                HorizontalDivider()
            }
        }
    }

    editing?.let { start ->
        var match by remember(start) { mutableStateOf(start.match) }
        var pattern by remember(start) { mutableStateOf(start.pattern) }
        var action by remember(start) { mutableStateOf(start.action) }
        var label by remember(start) { mutableStateOf(start.label.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Rule") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("When the sender…", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RuleMatch.entries.forEach { m -> FilterChip(selected = match == m, onClick = { match = m }, label = { Text(m.title) }) }
                    }
                    OutlinedTextField(
                        pattern, { pattern = it }, singleLine = true,
                        label = { Text(if (match == RuleMatch.DOMAIN) "Domain, e.g. amazon.com" else "Address, e.g. news@shop.com") },
                    )
                    Text("Then…", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RuleAction.entries.forEach { a -> FilterChip(selected = action == a, onClick = { action = a }, label = { Text(a.title) }) }
                    }
                    if (action == RuleAction.LABEL) OutlinedTextField(label, { label = it }, label = { Text("Label") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = pattern.isNotBlank(), onClick = {
                    vm.save(start.copy(match = match, pattern = pattern.trim(), action = action, label = label.ifBlank { null }))
                    editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}
