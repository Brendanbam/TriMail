package com.trimail.ui.tracker

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Payments
import com.trimail.ui.components.DeckCard
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.components.PillButton
import com.trimail.ui.theme.Deck
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.ui.components.relativeTime
import com.trimail.ui.mailbox.EmptyState
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.color
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class TrackerViewModel @Inject constructor(repo: MailRepository, accounts: AccountRepository) : ViewModel() {
    val packages = repo.observePackages().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val bills = repo.observeBills().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val accounts = accounts.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}

@Composable
fun TrackerScreen(onBack: () -> Unit, onOpenThread: (String) -> Unit, vm: TrackerViewModel = hiltViewModel()) {
    val packages by vm.packages.collectAsState()
    val bills by vm.bills.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val map = accounts.associateBy { it.id }
    var tab by remember { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    val deck = Deck.colors

    Scaffold(
        containerColor = deck.background,
        topBar = { DeckTopBar("Packages & Bills", onBack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Packages · ${packages.size}", { tab = 0 }, icon = Icons.Default.LocalShipping, color = Category.RECEIPTS.color(), filled = tab == 0)
                PillButton("Bills · ${bills.size}", { tab = 1 }, icon = Icons.Default.Payments, color = Category.BILLS.color(), filled = tab == 1)
            }
            val list = if (tab == 0) packages else bills
            if (list.isEmpty()) {
                EmptyState(
                    if (tab == 0) "No tracking numbers found yet" else "No bills found yet",
                    "TriMail scans receipts and statements from all accounts automatically.",
                ) {}
                return@Column
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, key = { it.key }) { m ->
                    TrackerCard(m, map[m.accountId], isBill = tab == 1, onOpen = { onOpenThread(m.key) }) { url ->
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerCard(
    m: EmailMessage,
    account: com.trimail.domain.model.MailAccount?,
    isBill: Boolean,
    onOpen: () -> Unit,
    onUrl: (String) -> Unit,
) {
    val tint = if (isBill) Category.BILLS.color() else Category.RECEIPTS.color()
    DeckCard(modifier = Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccountBadge(account)
            Text(m.displayFrom, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(relativeTime(m.dateMillis), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        }
        Text(
            m.subject, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        if (isBill) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                m.billAmount?.let { Fact("Amount", it, tint) }
                m.billDueDate?.let { Fact("Due", it, tint) }
                if (m.billAmount == null && m.billDueDate == null) {
                    Text("Statement / renewal notice", color = tint, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                m.tracking.forEach { t ->
                    PillButton("${t.carrier} · ${t.number}", { onUrl(t.url) }, icon = Icons.Default.LocalShipping, color = tint)
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, tint: androidx.compose.ui.graphics.Color) {
    Column {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = tint)
    }
}
