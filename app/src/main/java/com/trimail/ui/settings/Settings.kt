package com.trimail.ui.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.BuildConfig
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.ImageMode
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.ThemeMode
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    fun set(block: suspend SettingsRepository.() -> Unit) = viewModelScope.launch { repo.block() }
    fun syncNow() = scheduler.syncNow()
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onNavigate: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Section("Appearance")
            Choice("Theme", ThemeMode.entries, s.themeMode, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { m -> vm.set { setThemeMode(m) } }
            if (Build.VERSION.SDK_INT >= 31) Toggle("Dynamic color (Material You)", null, s.dynamicColor) { v -> vm.set { setDynamicColor(v) } }

            Section("Swipe actions")
            Choice("Swipe right", SwipeAction.entries, s.swipeRight, { it.title }) { a -> vm.set { setSwipeRight(a) } }
            Choice("Swipe left", SwipeAction.entries, s.swipeLeft, { it.title }) { a -> vm.set { setSwipeLeft(a) } }

            Section("Tracking")
            Choice("Waiting On: flag sent mail with no reply after", listOf(2, 3, 5), s.waitingOnDays, { "$it days" }) { d -> vm.set { setWaitingOnDays(d) } }

            Section("Privacy")
            Choice("Email images", ImageMode.entries, s.imageMode, { it.title }) { m -> vm.set { setImageMode(m) } }
            Text(
                s.imageMode.description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
            )

            Section("Sync & notifications")
            Choice("Notify me about", com.trimail.domain.model.NotifyMode.entries, s.notifyMode, { it.title }) { m -> vm.set { setNotifyMode(m) } }
            Text(
                s.notifyMode.description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
            )
            Toggle(
                "Yahoo push (IMAP IDLE)",
                "Near-instant Yahoo delivery using a low-priority foreground service. Gmail syncs every 15 minutes.",
                s.imapIdle,
            ) { v -> vm.set { setImapIdle(v) } }
            ListItem(
                headlineContent = { Text("Sync now") },
                supportingContent = { Text("Background sync runs every 15 minutes on any network") },
                modifier = Modifier.clickable { vm.syncNow() },
            )

            Section("Organize")
            ListItem(
                headlineContent = { Text("Auto-Clean") },
                supportingContent = { Text(if (s.autoClean.enabled) "On · promos after ${s.autoClean.promoDays}d, receipts after ${s.autoClean.receiptDays}d" else "Off") },
                modifier = Modifier.clickable { onNavigate("clean") },
            )
            ListItem(headlineContent = { Text("Sender & domain rules") }, modifier = Modifier.clickable { onNavigate("rules") })
            ListItem(headlineContent = { Text("Accounts") }, modifier = Modifier.clickable { onNavigate("accounts") })
            HorizontalDivider()
            Text(
                "TriMail ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle != null) { { Text(subtitle) } } else null,
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!checked) },
    )
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(label(o)) }) }
        }
    }
}
