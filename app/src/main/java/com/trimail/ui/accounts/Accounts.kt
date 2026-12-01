package com.trimail.ui.accounts

import android.accounts.AccountManager
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.data.remote.gmail.GmailAuth
import com.trimail.data.remote.gmail.GmailProvider
import com.trimail.domain.model.AccountType
import com.trimail.domain.model.MailAccount
import com.trimail.domain.repository.AccountRepository
import com.trimail.sync.SyncScheduler
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckSectionLabel
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.theme.Deck
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AccountSetupViewModel @Inject constructor(
    private val repo: AccountRepository,
    private val gmailAuth: GmailAuth,
    private val gmail: GmailProvider,
    private val scheduler: SyncScheduler,
) : ViewModel() {

    val accounts: StateFlow<List<MailAccount>?> = repo.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val busy = MutableStateFlow(false)
    val yahooError = MutableStateFlow<String?>(null)

    private val _consent = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 1)
    val consent = _consent.asSharedFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    private var pendingEmail: String? = null

    /** Step 2: the user picked a Google account on the device; ask for Gmail scopes. */
    fun authorizeGmail(email: String) = viewModelScope.launch {
        busy.value = true
        pendingEmail = email
        runCatching { gmailAuth.authorize(email) }
            .onSuccess { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) _consent.tryEmit(pi)
                else finishGmail(email, r.accessToken)
            }
            .onFailure { fail("Google authorization failed: ${it.message}") }
    }

    /** Step 3: consent screen returned. */
    fun onConsentResult(data: Intent?, ok: Boolean) = viewModelScope.launch {
        val email = pendingEmail
        if (!ok || email == null) return@launch fail("Gmail access was not granted")
        runCatching { gmailAuth.resultFromIntent(data) }
            .onSuccess { finishGmail(email, it.accessToken) }
            .onFailure { fail("Google authorization failed: ${it.message}") }
    }

    private suspend fun finishGmail(email: String, token: String?) {
        if (token == null) return fail("No access token returned")
        runCatching {
            val canonical = gmail.profileEmail(token)
            repo.addGmail(canonical, canonical.substringBefore('@'))
        }.onSuccess {
            busy.value = false
            _messages.tryEmit("Added ${it.label} · ${it.email}")
            scheduler.syncNow()
        }.onFailure { fail("Couldn't reach Gmail: ${it.message}") }
    }

    fun addYahoo(email: String, password: String, name: String, onOk: () -> Unit) = viewModelScope.launch {
        busy.value = true
        yahooError.value = null
        runCatching { repo.addYahoo(email.trim(), password, name.ifBlank { email.substringBefore('@') }) }
            .onSuccess {
                busy.value = false
                _messages.tryEmit("Added ${it.label} · ${it.email}")
                scheduler.syncNow()
                onOk()
            }
            .onFailure {
                // The dialog remains open after an error, so the message must be visible inside it.
                yahooError.value = "Yahoo sign-in failed — check the address, App Password and your connection."
                busy.value = false
            }
    }

    fun clearYahooError() { yahooError.value = null }

    fun remove(id: String) = viewModelScope.launch { repo.remove(id) }
    fun rename(id: String, label: String) = viewModelScope.launch { repo.rename(id, label) }
    fun setColor(id: String, color: Int) = viewModelScope.launch { repo.setColor(id, color) }
    fun cancelBusy() { busy.value = false }

    private fun fail(msg: String) {
        busy.value = false
        _messages.tryEmit(msg)
    }
}

@Composable
fun AccountSetupScreen(onBack: () -> Unit, vm: AccountSetupViewModel = hiltViewModel()) {
    val accounts by vm.accounts.collectAsState()
    val busy by vm.busy.collectAsState()
    val yahooError by vm.yahooError.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var choosingGoogle by remember { mutableStateOf(false) }
    var showYahoo by remember { mutableStateOf(false) }
    var yahooReconnect by remember { mutableStateOf<MailAccount?>(null) }
    var editing by remember { mutableStateOf<MailAccount?>(null) }
    var confirmRemove by remember { mutableStateOf<MailAccount?>(null) }
    val connecting = busy || choosingGoogle
    val connected = accounts.orEmpty()

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        choosingGoogle = false
        val name = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (r.resultCode == Activity.RESULT_OK && name != null) vm.authorizeGmail(name) else vm.cancelBusy()
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        vm.onConsentResult(r.data, r.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(vm) {
        vm.consent.collect {
            runCatching { consent.launch(IntentSenderRequest.Builder(it).build()) }.onFailure {
                vm.cancelBusy()
                snackbar.showSnackbar("Couldn't open the Gmail authorization screen")
            }
        }
    }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    fun pickGoogleAccount() {
        if (connecting) return
        choosingGoogle = true
        runCatching {
            chooser.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null))
        }.onFailure {
            choosingGoogle = false
            scope.launch { snackbar.showSnackbar("Couldn't open the Google account chooser") }
        }
    }

    Scaffold(
        containerColor = Deck.colors.background,
        topBar = { DeckTopBar("Accounts", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Manage your connected Gmail and Yahoo accounts. Each has its own coloured badge so you can easily identify its mail.",
                style = MaterialTheme.typography.bodyMedium, color = Deck.colors.textMuted,
            )
            if (connecting) DeckCard(modifier = Modifier.fillMaxWidth()) {
                ConnectionProgress()
            }
            DeckSectionLabel("Connected accounts")
            when {
                accounts == null -> DeckCard(modifier = Modifier.fillMaxWidth()) { ConnectionProgress("Loading accounts…") }
                connected.isEmpty() -> DeckCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No accounts connected", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Connect Gmail or Yahoo Mail below to start receiving messages.", color = Deck.colors.textMuted)
                }
                else -> connected.forEach { a ->
                    AccountCard(
                        a, enabled = !connecting,
                        onReconnect = {
                            if (a.type == AccountType.GMAIL) vm.authorizeGmail(a.email)
                            else { vm.clearYahooError(); yahooReconnect = a; showYahoo = true }
                        },
                        onEdit = { editing = a },
                        onRemove = { confirmRemove = a },
                    )
                }
            }
            DeckSectionLabel("Connect an account")
            val gmailCount = connected.count { it.type == AccountType.GMAIL }
            Button(onClick = { pickGoogleAccount() }, enabled = accounts != null && !connecting, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp))
                Text("Add Gmail account" + if (gmailCount < 2) " (${gmailCount + 1} of 2)" else "")
            }
            FilledTonalButton(
                onClick = { vm.clearYahooError(); yahooReconnect = null; showYahoo = true },
                enabled = accounts != null && !connecting, modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Add Yahoo Mail account")
            }
            DeckCard(modifier = Modifier.fillMaxWidth()) {
                Text("Yahoo needs an App Password", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Yahoo blocks your normal password for mail apps. Open Yahoo Account Security → Generate app password, name it “TriMail”, and paste the 16-letter code here.",
                    style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted,
                )
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://login.yahoo.com/myaccount/security/app-password"))) }
                        .onFailure { scope.launch { snackbar.showSnackbar("Couldn't open Yahoo Account Security") } }
                }) { Text("Open Yahoo App Passwords") }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    if (showYahoo) YahooDialog(
        busy = busy,
        reconnect = yahooReconnect,
        error = yahooError,
        onDismiss = { vm.clearYahooError(); showYahoo = false; yahooReconnect = null },
    ) { email, pw, name ->
        vm.addYahoo(email, pw, name) { showYahoo = false; yahooReconnect = null }
    }

    editing?.let { a ->
        var label by remember(a.id) { mutableStateOf(a.label) }
        var color by remember(a.id) { mutableStateOf(((a.colorIndex % AccountColors.palette.size) + AccountColors.palette.size) % AccountColors.palette.size) }
        val colorNames = listOf("Blue", "Rose", "Violet", "Green", "Amber", "Teal", "Pink", "Slate")
        AlertDialog(
            onDismissRequest = { editing = null },
            modifier = Modifier.imePadding(),
            title = { Text("Edit account") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(a.email, style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted)
                    OutlinedTextField(
                        label, { label = it }, label = { Text("Badge label") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    Text("Badge colour", style = MaterialTheme.typography.labelLarge)
                    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AccountColors.palette.indices.forEach { i ->
                            Box(
                                Modifier.size(48.dp)
                                    .selectable(selected = i == color, role = Role.RadioButton, onClick = { color = i })
                                    .semantics { contentDescription = colorNames[i] },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(34.dp).then(
                                    if (i == color) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape).padding(4.dp)
                                    else Modifier.padding(4.dp)
                                ).background(AccountColors.of(i), CircleShape))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = label.isNotBlank(), onClick = { vm.rename(a.id, label); vm.setColor(a.id, color); editing = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }

    confirmRemove?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove account?") },
            text = {
                Text(
                    "This removes ${a.label} (${a.email}) and its cached mail from this device. Nothing is deleted on the server.",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { vm.remove(a.id); confirmRemove = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ConnectionProgress(label: String = "Connecting account…") {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AccountCard(a: MailAccount, enabled: Boolean, onReconnect: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
    DeckCard(modifier = Modifier.fillMaxWidth()) {
        AccountBadge(a)
        Spacer(Modifier.height(8.dp))
        Text(a.email, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            if (a.type == AccountType.GMAIL) "Gmail API (OAuth)" else "IMAP / SMTP (App Password)",
            color = Deck.colors.textMuted, style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            when {
                a.needsReauth -> "Sign-in expired · Reconnect required"
                a.lastError != null -> "Last sync error: ${a.lastError}"
                a.lastSyncMillis > 0 -> "Synced ${relativeTime(a.lastSyncMillis)}"
                else -> "Waiting for first sync…"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (a.needsReauth || a.lastError != null) MaterialTheme.colorScheme.error else Deck.colors.textMuted,
        )
        Spacer(Modifier.height(4.dp))
        // The full email address has its own line; action labels wrap naturally at narrow widths.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (a.needsReauth || a.lastError != null) TextButton(onClick = onReconnect, enabled = enabled) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Reconnect")
            }
            TextButton(onClick = onEdit, enabled = enabled) {
                Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Edit")
            }
            TextButton(onClick = onRemove, enabled = enabled) {
                Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Remove")
            }
        }
    }
}

@Composable
private fun YahooDialog(
    busy: Boolean,
    reconnect: MailAccount?,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (String, String, String) -> Unit,
) {
    var email by remember(reconnect?.id) { mutableStateOf(reconnect?.email.orEmpty()) }
    // Never save credentials to the saved-state Bundle.
    var pw by remember { mutableStateOf("") }
    var name by remember(reconnect?.id) { mutableStateOf(reconnect?.displayName.orEmpty()) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(if (reconnect == null) "Add Yahoo Mail" else "Reconnect Yahoo Mail") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    email, { email = it }, label = { Text("Yahoo email") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), enabled = !busy, readOnly = reconnect != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("App Password") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (reconnect == null) ImeAction.Next else ImeAction.Done),
                )
                if (reconnect == null) OutlinedTextField(
                    name, { name = it }, label = { Text("Your name (for sent mail)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Text("IMAP imap.mail.yahoo.com:993 SSL · SMTP smtp.mail.yahoo.com:465 SSL", style = MaterialTheme.typography.labelSmall)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (busy) ConnectionProgress("Connecting to Yahoo…")
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && email.contains('@') && pw.isNotBlank(), onClick = { onSubmit(email, pw, name) }) {
                Text(if (reconnect == null) "Connect" else "Reconnect")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}
