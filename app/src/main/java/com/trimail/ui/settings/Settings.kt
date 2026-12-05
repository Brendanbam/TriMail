package com.trimail.ui.settings

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.BuildConfig
import com.trimail.data.repository.ImportantBackup
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.ImageMode
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.ThemeMode
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.SyncScheduler
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckSectionLabel
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.theme.Deck
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val scheduler: SyncScheduler,
    private val importantBackup: ImportantBackup,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = _messages.asSharedFlow()

    fun set(block: suspend SettingsRepository.() -> Unit) = viewModelScope.launch {
        try { repo.block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { _messages.tryEmit("Couldn't save setting. Try again.") }
    }

    private val _transferringFlags = MutableStateFlow(false)
    val transferringFlags = _transferringFlags.asStateFlow()
    // Kept only in memory so rotation during the picker doesn't lose the passphrase.
    private var pendingPassphrase: CharArray? = null

    fun prepareFlagTransfer(password: CharArray): Boolean {
        if (_transferringFlags.value) {
            password.fill('\u0000')
            return false
        }
        pendingPassphrase = password
        _transferringFlags.value = true
        return true
    }

    fun transferImportant(uri: Uri?, exporting: Boolean) {
        val password = pendingPassphrase
        pendingPassphrase = null
        if (uri == null || password == null) {
            password?.fill('\u0000')
            _transferringFlags.value = false
            if (uri != null) _messages.tryEmit("Backup transfer was interrupted. Enter your passphrase and try again.")
            return
        }
        viewModelScope.launch {
            try {
                if (exporting) {
                    val result = importantBackup.export(uri, password)
                    _messages.emit("Saved ${result.count} flags. ${result.skipped} had no reliable message ID.")
                } else {
                    val result = importantBackup.restore(uri, password)
                    _messages.emit(
                        "Restored ${result.applied}; ${result.alreadyMarked} already marked; ${result.unmatched} not matched. " +
                            if (result.unmatched > 0) "Keep the file and retry after syncing older mail." else "",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ImportantBackup.CleanupEnabled) {
                _messages.emit("Turn off Auto-Clean before restoring flags.")
            } catch (_: ImportantBackup.TooManyMarkers) {
                _messages.emit("This file can hold up to 5,000 flags.")
            } catch (_: Exception) {
                _messages.emit(if (exporting) "Couldn't save Important flags." else "Couldn't open the backup. Check the passphrase and file.")
            } finally {
                password.fill('\u0000')
                _transferringFlags.value = false
            }
        }
    }

    fun filePickerUnavailable() {
        clearPendingPassphrase()
        _messages.tryEmit("Android’s file picker couldn't open.")
    }

    private fun clearPendingPassphrase() {
        pendingPassphrase?.fill('\u0000')
        pendingPassphrase = null
        _transferringFlags.value = false
    }

    override fun onCleared() {
        clearPendingPassphrase()
        super.onCleared()
    }

    fun syncNow() {
        runCatching { scheduler.syncNow() }
            .onSuccess { _messages.tryEmit("Sync requested") }
            .onFailure { _messages.tryEmit("Couldn't request sync. Try again.") }
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onNavigate: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsState()
    val s = settings
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    Scaffold(
        containerColor = Deck.colors.background,
        topBar = { DeckTopBar("Settings", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val content = Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()
        if (s == null) {
            Box(content, contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text("Loading settings…", color = Deck.colors.textMuted)
                }
            }
            return@Scaffold
        }
        Column(content.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Section("Appearance")
            SettingsGroup {
                Choice("Theme", ThemeMode.entries, s.themeMode, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { m -> vm.set { setThemeMode(m) } }
                if (Build.VERSION.SDK_INT >= 31) Toggle("Dynamic color (Material You)", null, s.dynamicColor) { v -> vm.set { setDynamicColor(v) } }
            }

            Section("Swipe actions")
            SettingsGroup {
                Choice("Swipe right", SwipeAction.entries, s.swipeRight, { it.title }) { a -> vm.set { setSwipeRight(a) } }
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                Choice("Swipe left", SwipeAction.entries, s.swipeLeft, { it.title }) { a -> vm.set { setSwipeLeft(a) } }
            }

            Section("Tracking")
            SettingsGroup {
                Choice("Waiting On: flag sent mail with no reply after", listOf(2, 3, 5), s.waitingOnDays, { "$it days" }) { d -> vm.set { setWaitingOnDays(d) } }
            }

            Section("Privacy")
            SettingsGroup {
                Choice("Email images", ImageMode.entries, s.imageMode, { it.title }) { m -> vm.set { setImageMode(m) } }
                Text(
                    s.imageMode.description, style = MaterialTheme.typography.bodySmall,
                    color = Deck.colors.textMuted, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }

            Section("Sync & notifications")
            SettingsGroup {
                Choice("Notify me about", com.trimail.domain.model.NotifyMode.entries, s.notifyMode, { it.title }) { m -> vm.set { setNotifyMode(m) } }
                Text(
                    s.notifyMode.description, style = MaterialTheme.typography.bodySmall,
                    color = Deck.colors.textMuted, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                Toggle(
                    "Yahoo push (IMAP IDLE)",
                    "Near-instant Yahoo delivery using a low-priority foreground service. Gmail syncs every 15 minutes.",
                    s.imapIdle,
                ) { v -> vm.set { setImapIdle(v) } }
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                ListItem(
                    headlineContent = { Text("Sync now") },
                    supportingContent = { Text("Background sync runs every 15 minutes on any network") },
                    trailingContent = { Icon(Icons.Default.Refresh, null) },
                    modifier = Modifier.clickable(role = Role.Button) { vm.syncNow() },
                )
            }

            Section("Organize")
            SettingsGroup {
                ImportantTransferSettings(vm, s.autoClean.enabled)
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                SettingsLink("Auto-Clean", if (s.autoClean.enabled) "On · category and account rules" else "Off · configure cleanup rules") { onNavigate("clean") }
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                SettingsLink("Sender & domain rules") { onNavigate("rules") }
                HorizontalDivider(color = Deck.colors.border, modifier = Modifier.padding(horizontal = 12.dp))
                SettingsLink("Accounts") { onNavigate("accounts") }
            }
            Text(
                "TriMail ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

private enum class FlagTransfer { EXPORT, RESTORE }

@Composable
private fun ImportantTransferSettings(vm: SettingsViewModel, autoCleanEnabled: Boolean) {
    var mode by remember { mutableStateOf<FlagTransfer?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val busy by vm.transferringFlags.collectAsState()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        vm.transferImportant(uri, exporting = true)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.transferImportant(uri, exporting = false)
    }

    ListItem(
        headlineContent = { Text("Important flags") },
        supportingContent = { Text("On this device. Use an encrypted file to move them to another phone.") },
    )
    Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = !busy, onClick = { mode = FlagTransfer.EXPORT }) { Text("Export flags") }
        TextButton(enabled = !busy, onClick = { mode = FlagTransfer.RESTORE }) { Text("Restore flags") }
    }
    if (busy) Text("Working…", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

    val active = mode ?: return
    val exporting = active == FlagTransfer.EXPORT
    fun close() {
        passphrase = ""
        confirmation = ""
        mode = null
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(if (exporting) "Export Important flags" else "Restore Important flags") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(when {
                    exporting -> "Create a passphrase of at least 12 characters. The file contains encrypted flag identifiers only, not your mail or sign-in details. Keep the passphrase somewhere safe."
                    autoCleanEnabled -> "Turn off Auto-Clean in Settings first. Reconnect the same accounts and sync before restoring flags."
                    else -> "Reconnect the same accounts and sync first. Restore only adds flags to matching downloaded mail. Keep Auto-Clean off until your flags have been restored."
                })
                if (exporting || !autoCleanEnabled) {
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { if (it.length <= 128) passphrase = it },
                        label = { Text("Backup passphrase") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
                if (exporting) {
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { if (it.length <= 128) confirmation = it },
                        label = { Text("Confirm passphrase") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
            }
        },
        confirmButton = {
            if (exporting || !autoCleanEnabled) TextButton(
                enabled = passphrase.length >= 12 && (!exporting || passphrase == confirmation),
                onClick = {
                    val prepared = vm.prepareFlagTransfer(passphrase.toCharArray())
                    close()
                    if (prepared) {
                        try {
                            if (exporting) export.launch("TriMail-Important.triimportant")
                            else restore.launch(arrayOf("*/*"))
                        } catch (_: Exception) {
                            vm.filePickerUnavailable()
                        }
                    }
                },
            ) { Text(if (exporting) "Choose where to save" else "Choose backup file") }
        },
        dismissButton = { TextButton(onClick = ::close) { Text("Cancel") } },
    )
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    DeckCard(modifier = Modifier.fillMaxWidth(), contentPadding = 0.dp, content = content)
}

@Composable
private fun Section(title: String) {
    DeckSectionLabel(title, modifier = Modifier.semantics { heading() })
}

@Composable
private fun SettingsLink(title: String, subtitle: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle != null) { { Text(subtitle) } } else null,
        trailingContent = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Deck.colors.textMuted) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle != null) { { Text(subtitle) } } else null,
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { o -> FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(label(o)) }) }
        }
    }
}
