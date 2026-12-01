package com.trimail.ui.tracker

import android.view.View
import androidx.compose.material.icons.filled.Refresh
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import com.trimail.ui.components.StatusPill
import com.trimail.domain.model.TrackedPackage
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.classify.ShipmentStatus
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class TrackerLoad<T>(val items: List<T> = emptyList(), val loading: Boolean = true, val error: Boolean = false)

@HiltViewModel
class TrackerViewModel @Inject constructor(
    private val repo: MailRepository,
    accounts: AccountRepository,
    private val live: com.trimail.data.prefs.LiveTrackStore,
) : ViewModel() {
    private val reload = MutableStateFlow(0)

    private fun <T> load(source: Flow<List<T>>) = reload.flatMapLatest {
        source.map { TrackerLoad(it, loading = false) }
            .onStart { emit(TrackerLoad<T>()) }
            .catch { emit(TrackerLoad<T>(loading = false, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TrackerLoad<T>())

    fun retryLoading() { reload.value++ }

    /** One entry per tracking number, built from every email that mentions it plus the carrier's own page. */
    val packages = load(kotlinx.coroutines.flow.combine(repo.observePackages(), live.state) { msgs, checks ->
        ShipmentStatus.group(msgs, live = checks)
    }.flowOn(kotlinx.coroutines.Dispatchers.Default))

    /** Packages to look up on the carrier sites this visit (built once, or again on "Re-check"). */
    val checkQueue = MutableStateFlow<List<TrackedPackage>>(emptyList())
    val checking = MutableStateFlow<String?>(null)
    val carrierNote = MutableStateFlow<String?>(null)
    private var queued = false

    fun onPackages(list: List<TrackedPackage>) {
        if (queued || list.isEmpty()) return
        queued = true
        checkQueue.value = pickForCheck(list, force = false)
    }

    fun recheck() {
        if (checkQueue.value.isNotEmpty()) return
        checkQueue.value = pickForCheck(packages.value.items, force = true)
        carrierNote.value = if (checkQueue.value.isEmpty()) "No packages need a carrier lookup right now." else null
    }

    fun finishCheck() {
        checking.value = null
        checkQueue.value = emptyList()
        carrierNote.value = "Carrier lookups finished. Open Track live for current details."
    }

    private fun pickForCheck(list: List<TrackedPackage>, force: Boolean): List<TrackedPackage> {
        val now = System.currentTimeMillis()
        val day = 24L * 60 * 60 * 1000
        return list.filter { p ->
            val confirmedDelivered = p.status == PackageStatus.DELIVERED && !p.assumed
            val recent = p.checkedAt != null && now - p.checkedAt < 3 * 60 * 60 * 1000
            !confirmedDelivered && now - p.latest.dateMillis < 120 * day && (force || !recent)
        }.sortedWith(compareBy<TrackedPackage> { it.settled }.thenByDescending { it.latest.dateMillis })
            .filter { it.carrier != "Amazon" } // needs your Amazon sign-in; "Track live" still works
            .take(30)
    }

    fun record(number: String, check: com.trimail.domain.model.LiveCheck?) {
        // A failed read is remembered too, so we don't hammer the carrier; it's retried after a few hours.
        live.put(number, check ?: com.trimail.domain.model.LiveCheck(PackageStatus.NONE, null, null, System.currentTimeMillis()))
    }

    init {
        // Package emails saved before delivery status existed get read once.
        viewModelScope.launch { runCatching { repo.refreshPackageStatuses() } }
    }

    val bills = load(repo.observeBills())
    val accounts = accounts.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}

@Composable
fun TrackerScreen(onBack: () -> Unit, onOpenThread: (String) -> Unit, vm: TrackerViewModel = hiltViewModel()) {
    val packageLoad by vm.packages.collectAsState()
    val billLoad by vm.bills.collectAsState()
    val packages = packageLoad.items
    val bills = billLoad.items
    val accounts by vm.accounts.collectAsState()
    val map = accounts.associateBy { it.id }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val deck = Deck.colors

    val queue by vm.checkQueue.collectAsState()
    val checking by vm.checking.collectAsState()
    val carrierNote by vm.carrierNote.collectAsState()
    androidx.compose.runtime.LaunchedEffect(packages) { vm.onPackages(packages) }

    Scaffold(
        containerColor = deck.background,
        topBar = {
            DeckTopBar("Packages & Bills", onBack) {
                if (tab == 0 && packages.isNotEmpty()) {
                    if (queue.isNotEmpty()) CircularProgressIndicator(
                        Modifier.size(24.dp).semantics { contentDescription = "Checking carrier pages" },
                        strokeWidth = 2.dp,
                    ) else com.trimail.ui.components.DeckIconButton(Icons.Default.Refresh, "Re-check with carriers", vm::recheck)
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // Reads carrier tracking pages behind the list, one at a time, never in the accessibility tree.
            if (queue.isNotEmpty()) LiveChecker(queue, onChecking = { vm.checking.value = it }, onResult = vm::record, onFinished = vm::finishCheck)
            Column(Modifier.fillMaxSize().background(deck.background)) {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PillButton(
                        if (packageLoad.loading || packageLoad.error) "Packages" else "Packages · ${packages.size}",
                        { tab = 0 }, modifier = Modifier.semantics { selected = tab == 0; role = Role.Tab },
                        icon = Icons.Default.LocalShipping, color = Category.RECEIPTS.color(), filled = tab == 0,
                    )
                    PillButton(
                        if (billLoad.loading || billLoad.error) "Bills" else "Bills · ${bills.size}",
                        { tab = 1 }, modifier = Modifier.semantics { selected = tab == 1; role = Role.Tab },
                        icon = Icons.Default.Payments, color = Category.BILLS.color(), filled = tab == 1,
                    )
                }
                if (tab == 0) {
                    val active = packages.count { !it.settled }
                    val note = when {
                        checking != null -> "Checking carrier · …${checking.orEmpty().takeLast(8)}"
                        queue.isNotEmpty() -> "Preparing carrier lookups…"
                        else -> carrierNote
                    }
                    if (packages.isNotEmpty()) Text(
                        "$active on the way · ${packages.size - active} delivered or older",
                        style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                    note?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = deck.textMuted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                    }
                    when {
                        packageLoad.loading -> TrackerLoading("Loading packages…")
                        packageLoad.error -> EmptyState("Could not load packages", "Try loading downloaded shipping emails again.") {
                            PillButton("Retry loading", vm::retryLoading)
                        }
                        packages.isEmpty() -> EmptyState(
                            "No tracking numbers found yet",
                            "TriMail looks for tracking numbers in downloaded shipping emails across your accounts.",
                        ) {}
                        else -> PackageList(packages, map, onOpenThread)
                    }
                } else when {
                    billLoad.loading -> TrackerLoading("Loading bills…")
                    billLoad.error -> EmptyState("Could not load bills", "Try loading downloaded bills again.") {
                        PillButton("Retry loading", vm::retryLoading)
                    }
                    bills.isEmpty() -> EmptyState(
                        "No bills found yet",
                        "TriMail looks for statements and renewal notices in downloaded email across your accounts.",
                    ) {}
                    else -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(bills, key = { it.key }) { m ->
                            TrackerCard(m, map[m.accountId], onOpen = { onOpenThread(m.key) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerLoading(label: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(28.dp))
        Text(label, modifier = Modifier.padding(top = 12.dp), color = Deck.colors.textMuted)
    }
}

@Composable
private fun TrackerCard(
    m: EmailMessage,
    account: com.trimail.domain.model.MailAccount?,
    onOpen: () -> Unit,
) {
    val tint = Category.BILLS.color()
    DeckCard(modifier = Modifier.fillMaxWidth(), onClick = onOpen) {
        FlowRow(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AccountBadge(account)
            Text(relativeTime(m.dateMillis), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        }
        Text(m.displayFrom, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            m.subject.ifBlank { "(No subject)" }, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            m.billAmount?.let { Fact("Amount", it) }
            m.billDueDate?.let { Fact("Due", it) }
            if (m.billAmount == null && m.billDueDate == null) {
                StatusPill("Statement / renewal notice", tint)
            }
        }
        PillButton("Open email", onOpen, icon = Icons.Default.Email, color = tint, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

// ---------------------------------------------------------------- packages

private fun PackageStatus.color(): Color = when (this) {
    PackageStatus.DELIVERED -> Color(0xFF10B981)
    PackageStatus.OUT_FOR_DELIVERY -> Color(0xFFF59E0B)
    PackageStatus.IN_TRANSIT -> Color(0xFF3B82F6)
    PackageStatus.EXCEPTION -> Color(0xFFEF4444)
    PackageStatus.LABEL_CREATED -> Color(0xFF8B5CF6)
    PackageStatus.NONE -> Color(0xFF8B93A7)
}

private fun PackageStatus.icon(): ImageVector = when (this) {
    PackageStatus.DELIVERED -> Icons.Default.CheckCircle
    PackageStatus.OUT_FOR_DELIVERY -> Icons.Default.LocalShipping
    PackageStatus.IN_TRANSIT -> Icons.Default.LocalShipping
    PackageStatus.EXCEPTION -> Icons.Default.Warning
    PackageStatus.LABEL_CREATED -> Icons.Default.Inventory2
    PackageStatus.NONE -> Icons.AutoMirrored.Filled.HelpOutline
}

@Composable
private fun PackageList(
    packages: List<TrackedPackage>,
    accounts: Map<String, com.trimail.domain.model.MailAccount>,
    onOpenThread: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val active = packages.filter { !it.settled }
    val settled = packages.filter { it.settled }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val shownSettled = if (showAll) settled else settled.take(15)
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (active.isNotEmpty()) {
            item(key = "h_active") { SectionHeader("On the way", active.size) }
            items(active, key = { "a_" + it.number }) { p ->
                PackageCard(p, accounts[p.latest.accountId], ctx, onOpenThread)
            }
        }
        if (settled.isNotEmpty()) {
            item(key = "h_settled") { SectionHeader("Delivered & older", settled.size) }
            items(shownSettled, key = { "s_" + it.number }) { p ->
                PackageCard(p, accounts[p.latest.accountId], ctx, onOpenThread)
            }
            if (!showAll && settled.size > shownSettled.size) {
                item(key = "more") {
                    PillButton("Show ${settled.size - shownSettled.size} more", { showAll = true }, color = Deck.colors.textMuted)
                }
            } else if (showAll && settled.size > 15) {
                item(key = "fewer") {
                    PillButton("Show fewer older packages", { showAll = false }, color = Deck.colors.textMuted)
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int) {
    Text(
        "${title.uppercase()} · $count",
        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Deck.colors.textMuted,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp).semantics { heading() },
    )
}

@Composable
private fun PackageCard(
    p: TrackedPackage,
    account: com.trimail.domain.model.MailAccount?,
    ctx: android.content.Context,
    onOpenThread: (String) -> Unit,
) {
    val tint = if (p.assumed) p.status.color().copy(alpha = 0.7f) else p.status.color()
    val trackTitle = "${p.carrier} · ${p.number.takeLast(8)}"
    DeckCard(tint = if (p.settled) null else tint, modifier = Modifier.fillMaxWidth(), onClick = { TrackActivity.open(ctx, p.url, trackTitle) }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(if (p.assumed) "Likely delivered" else p.status.label, tint, icon = p.status.icon())
            AccountBadge(account)
            Text(relativeTime(p.latest.dateMillis), style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        }
        Text(
            p.merchant, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            p.latest.subject, style = MaterialTheme.typography.bodySmall, color = Deck.colors.textMuted,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (!p.assumed && p.status != PackageStatus.NONE && p.status != PackageStatus.EXCEPTION) {
            Spacer(Modifier.height(10.dp))
            JourneyBar(p.status.step, tint)
        }
        val where = listOfNotNull(
            p.location?.let { "Location: $it" },
            p.eta?.let { "Arriving $it" },
        )
        p.detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        }
        if (where.isNotEmpty()) {
            Text(
                where.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Track live", { TrackActivity.open(ctx, p.url, trackTitle) }, icon = Icons.Default.LocalShipping, color = tint, filled = true)
            PillButton(
                "Latest email",
                { onOpenThread(p.latest.key) }, icon = Icons.Default.Email, color = Deck.colors.textMuted,
            )
        }
        val source = when {
            p.checkedAt != null && !p.assumed && p.detail != null -> "Carrier details · ${relativeTime(p.checkedAt)}"
            p.assumed -> "Likely delivered based on age or estimated date; not carrier-confirmed"
            else -> "Based on available tracking information"
        }
        Text("${p.carrier} · ${p.number}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        Text(source, style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
        Text("${p.emails.size} related email${if (p.emails.size == 1) "" else "s"}" +
            if (p.checkedAt != null && p.detail == null) " · last lookup ${relativeTime(p.checkedAt)}" else "",
            style = MaterialTheme.typography.labelSmall, color = Deck.colors.textMuted)
    }
}

/** Label created → Shipped → Out for delivery → Delivered. */
@Composable
private fun JourneyBar(step: Int, tint: Color) {
    val labels = listOf("Label created", "Shipped", "Out for delivery", "Delivered")
    val index = step.coerceIn(0, labels.lastIndex)
    Column(Modifier.clearAndSetSemantics { contentDescription = "Shipping progress, step ${index + 1} of 4: ${labels[index]}" }) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            labels.indices.forEach { i ->
                Box(
                    Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp))
                        .background(if (i <= index) tint else Deck.colors.textMuted.copy(alpha = 0.2f))
                )
            }
        }
        Text(
            "Step ${index + 1} of 4 · ${labels[index]}",
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/**
 * Loads each queued package's carrier tracking page in a WebView kept behind the list and reads the
 * page text for the current status — the same page "Track live" shows, read for you.
 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LiveChecker(
    queue: List<TrackedPackage>,
    onChecking: (String?) -> Unit,
    onResult: (String, com.trimail.domain.model.LiveCheck?) -> Unit,
    onFinished: () -> Unit,
) {
    var web by remember { mutableStateOf<android.webkit.WebView?>(null) }
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            android.webkit.WebView(ctx).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = false
                isLongClickable = false
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkImage = true
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean {
                        val sc = request.url.scheme?.lowercase()
                        return sc != "https" && sc != "http"
                    }
                }
                web = this
            }
        },
        onReset = null,
        onRelease = { view ->
            web = null
            view.stopLoading()
            view.destroy()
        },
    )
    androidx.compose.runtime.LaunchedEffect(web, queue) {
        val w = web ?: return@LaunchedEffect
        try {
            for (p in queue) {
                onChecking(p.number)
                val result = kotlinx.coroutines.withTimeoutOrNull(25_000) {
                    w.stopLoading()
                    w.loadUrl("about:blank")
                    kotlinx.coroutines.delay(500)
                    w.loadUrl(p.url)
                    kotlinx.coroutines.delay(3_000)
                    var found: com.trimail.domain.model.LiveCheck? = null
                    while (found == null) {
                        found = ShipmentStatus.readLivePage(p.number, pageText(w))
                        if (found == null) kotlinx.coroutines.delay(1_500)
                    }
                    found
                }
                onResult(p.number, result)
            }
            onFinished()
        } finally {
            onChecking(null)
        }
    }
}

private suspend fun pageText(w: android.webkit.WebView): String =
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        w.evaluateJavascript("(function(){return document.body ? document.body.innerText : '';})()") { raw ->
            val text = runCatching { org.json.JSONArray("[$raw]").getString(0) }.getOrDefault("")
            if (cont.isActive) cont.resumeWith(Result.success(text))
        }
    }
