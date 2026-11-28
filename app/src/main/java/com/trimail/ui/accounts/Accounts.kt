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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.data.remote.gmail.GmailAuth
import com.trimail.data.remote.gmail.GmailProvider
import com.trimail.domain.model.AccountType
import com.trimail.domain.model.MailAccount
import com.trimail.domain.repository.AccountRepository
import com.trimail.sync.SyncScheduler
import com.trimail.ui.components.relativeTime
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.AccountColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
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

    val accounts = repo.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val busy = MutableStateFlow(false)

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
        runCatching { repo.addYahoo(email.trim(), password, name.ifBlank { email.substringBefore('@') }) }
            .onSuccess {
                busy.value = false
                _messages.tryEmit("Added ${it.label} · ${it.email}")
                scheduler.syncNow()
                onOk()
            }
            .onFailure { fail("Yahoo sign-in failed — check the address and App Password. (${it.message})") }
    }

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
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    var showYahoo by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MailAccount?>(null) }
    var confirmRemove by remember { mutableStateOf<MailAccount?>(null) }

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val name = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (r.resultCode == Activity.RESULT_OK && name != null) vm.authorizeGmail(name) else vm.cancelBusy()
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        vm.onConsentResult(r.data, r.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(vm) { vm.consent.collect { consent.launch(IntentSenderRequest.Builder(it).build()) } }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    fun pickGoogleAccount() {
        chooser.launch(
            AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Accounts") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(
                "TriMail is built for 2 Gmail accounts + 1 Yahoo account. Every message is tagged with a coloured badge for the account that received it.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            accounts.forEach { a ->
                Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    ListItem(
                        leadingContent = { Box(Modifier.size(16.dp).background(AccountColors.of(a.colorIndex), CircleShape)) },
                        headlineContent = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AccountBadge(a); Text(a.email)
                            }
                        },
                        supportingContent = {
                            Text(
                                when {
                                    a.needsReauth -> "⚠ Sign-in expired — tap reconnect"
                                    a.lastError != null -> "Last sync error: ${a.lastError}"
                                    a.lastSyncMillis > 0 -> "Synced ${relativeTime(a.lastSyncMillis)} · ${if (a.type == AccountType.GMAIL) "Gmail API (OAuth)" else "IMAP/SMTP (App Password)"}"
                                    else -> "Waiting for first sync…"
                                },
                                color = if (a.needsReauth || a.lastError != null) Color(0xFFD93025) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        trailingContent = {
                            Row {
                                if (a.needsReauth || a.lastError != null) IconButton(onClick = {
                                    if (a.type == AccountType.GMAIL) { vm.authorizeGmail(a.email) } else { showYahoo = true }
                                    Unit
                                }) { Icon(Icons.Default.Refresh, "Reconnect") }
                                IconButton(onClick = { editing = a }) { Icon(Icons.Default.Edit, "Edit") }
                                IconButton(onClick = { confirmRemove = a }) { Icon(Icons.Default.Delete, "Remove") }
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            val gmailCount = accounts.count { it.type == AccountType.GMAIL }
            Button(onClick = { pickGoogleAccount() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null); Text(" Add Gmail account" + if (gmailCount < 2) " (${gmailCount + 1} of 2)" else "")
            }
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = { showYahoo = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null); Text(" Add Yahoo Mail account")
            }
            if (busy) {
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            }
            Spacer(Modifier.height(24.dp))
            Text("Yahoo needs an App Password", style = MaterialTheme.typography.titleSmall)
            Text(
                "Yahoo blocks your normal password for mail apps. Open Yahoo Account Security → Generate app password, name it “TriMail”, and paste the 16-letter code here.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://login.yahoo.com/myaccount/security/app-password"))) }
            }) { Text("Open Yahoo App Passwords") }
        }
    }

    if (showYahoo) YahooDialog(busy, onDismiss = { showYahoo = false }) { email, pw, name ->
        vm.addYahoo(email, pw, name) { showYahoo = false }
    }

    editing?.let { a ->
        var label by remember(a.id) { mutableStateOf(a.label) }
        var color by remember(a.id) { mutableStateOf(a.colorIndex) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit ${a.email}") },
            text = {
                Column {
                    OutlinedTextField(label, { label = it }, label = { Text("Badge label") }, singleLine = true)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccountColors.palette.indices.forEach { i ->
                            Box(
                                Modifier.size(if (i == color) 32.dp else 26.dp)
                                    .background(AccountColors.of(i), CircleShape)
                                    .clickable { color = i },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.rename(a.id, label); vm.setColor(a.id, color); editing = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }

    confirmRemove?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove ${a.label}?") },
            text = { Text("This removes ${a.email} and its cached mail from this device. Nothing is deleted on the server.") },
            confirmButton = { TextButton(onClick = { vm.remove(a.id); confirmRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun YahooDialog(busy: Boolean, onDismiss: () -> Unit, onSubmit: (String, String, String) -> Unit) {
    var email by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Yahoo Mail") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    email, { email = it }, label = { Text("Yahoo email") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("App Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                OutlinedTextField(name, { name = it }, label = { Text("Your name (for sent mail)") }, singleLine = true)
                Text("IMAP imap.mail.yahoo.com:993 SSL · SMTP smtp.mail.yahoo.com:465 SSL", style = MaterialTheme.typography.labelSmall)
                if (busy) CircularProgressIndicator()
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && email.contains('@') && pw.isNotBlank(), onClick = { onSubmit(email, pw, name) }) {
                Text("Connect")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
