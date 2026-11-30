package com.trimail.ui.mailbox

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Mailbox
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.UnsubscribeOutcome
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.SyncCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the UI should prompt for after a swipe (snooze picker / move picker). */
enum class DeckMode { STREAMS, BUCKETS }

sealed interface PendingPrompt {
    data class Snooze(val key: String) : PendingPrompt
    data class Move(val key: String) : PendingPrompt
}

@HiltViewModel
class MailboxViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: MailRepository,
    accountRepo: AccountRepository,
    private val settingsRepo: SettingsRepository,
    private val coordinator: SyncCoordinator,
) : ViewModel() {

    /** Which triage view / mailbox is showing (switchable in place from the Triage Radar). */
    val box = MutableStateFlow(
        runCatching { Mailbox.valueOf(savedState.get<String>("box") ?: "INBOX") }.getOrDefault(Mailbox.INBOX)
    )
    val mode = MutableStateFlow(DeckMode.STREAMS)

    val accountFilter = MutableStateFlow<String?>(null)
    /** Buckets/streams group client-side, so the database query covers every category. */
    val category = MutableStateFlow<Category?>(null)
    val query = MutableStateFlow("")
    val refreshing = MutableStateFlow(false)
    val prompt = MutableStateFlow<PendingPrompt?>(null)
    val selectedKey = MutableStateFlow<String?>(null)
    /** Multi-select: long-press a card to start, tap others to add/remove. */
    val selection = MutableStateFlow<Set<String>>(emptySet())

    fun toggleSelect(key: String) { selection.value = selection.value.let { if (key in it) it - key else it + key } }
    fun selectAll(keys: List<String>) { selection.value = keys.toSet() }
    fun clearSelection() { selection.value = emptySet() }

    enum class Bulk(val done: String) { READ("Marked read"), UNREAD("Marked unread"), ARCHIVE("Archived"), TRASH("Moved to Trash"), SPAM("Reported as spam"), NOT_SPAM("Moved to inbox") }

    fun bulk(action: Bulk) {
        val keys = selection.value.toList()
        if (keys.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            var ok = 0
            for (k in keys) runCatching {
                when (action) {
                    Bulk.READ -> repo.markThreadRead(k)
                    Bulk.UNREAD -> repo.setRead(k, false)
                    Bulk.ARCHIVE -> repo.archive(k)
                    Bulk.TRASH -> repo.trash(k)
                    Bulk.SPAM -> repo.reportSpam(k)
                    Bulk.NOT_SPAM -> repo.notSpam(k)
                }
            }.onSuccess { ok++ }
            _events.tryEmit("${action.done}: $ok conversation${if (ok == 1) "" else "s"}")
        }
    }

    fun notSpam(key: String) = launch("Moved to inbox — not spam") { repo.notSpam(key) }

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    val accounts = accountRepo.observeAccounts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val unread = repo.observeUnreadCounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val counts = repo.observeMailboxCounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val messages = combine(box, accountFilter, category, query.debounce(200)) { b, a, c, q -> Query(b, a, c, q) }
        .flatMapLatest { q ->
            if (q.text.isNotBlank()) repo.search(q.text, q.account) else repo.observeMailbox(q.box, q.account, q.category)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private data class Query(val box: Mailbox, val account: String?, val category: Category?, val text: String)

    init {
        if (box.value == Mailbox.INBOX) refresh(silent = true)
    }

    fun followSystemTheme() = viewModelScope.launch {
        settingsRepo.setThemeMode(com.trimail.domain.model.ThemeMode.SYSTEM)
    }

    fun setTheme(dark: Boolean) = viewModelScope.launch {
        settingsRepo.setThemeMode(if (dark) com.trimail.domain.model.ThemeMode.DARK else com.trimail.domain.model.ThemeMode.LIGHT)
    }

    fun refresh(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) refreshing.value = true
            val errors = runCatching { coordinator.run() }.getOrElse { listOf(it.message ?: "Sync failed") }
            refreshing.value = false
            if (!silent) errors.firstOrNull()?.let { _events.tryEmit(it) }
        }
    }

    fun onSwipe(m: EmailMessage, action: SwipeAction) {
        when (action) {
            SwipeAction.ARCHIVE -> launch("Archived") { repo.archive(m.key) }
            SwipeAction.DELETE -> launch("Moved to Trash") { repo.trash(m.key) }
            SwipeAction.TOGGLE_READ -> launch(null) { if (m.isRead) repo.setRead(m.key, false) else repo.markThreadRead(m.key) }
            SwipeAction.SNOOZE -> prompt.value = PendingPrompt.Snooze(m.key)
            SwipeAction.MOVE -> prompt.value = PendingPrompt.Move(m.key)
            SwipeAction.NONE -> Unit
        }
    }

    fun snooze(key: String, until: Long) { prompt.value = null; launch("Snoozed") { repo.snooze(key, until) } }
    fun move(key: String, target: MoveTarget) { prompt.value = null; launch("Moved") { repo.move(key, target) } }
    fun unsnooze(key: String) = launch("Back in inbox") { repo.unsnooze(key) }
    fun dismissFollowUp(key: String) = launch("Marked done") { repo.dismissFollowUp(key) }
    fun unsubscribe(key: String) = viewModelScope.launch {
        when (val r = repo.unsubscribe(key)) {
            is UnsubscribeOutcome.Done -> _events.tryEmit(r.how)
            is UnsubscribeOutcome.Failed -> _events.tryEmit(r.reason)
            is UnsubscribeOutcome.OpenUrl -> _events.tryEmit("open:" + r.url)
        }
    }

    private fun launch(done: String?, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }
                .onSuccess { done?.let { _events.tryEmit(it) } }
                .onFailure { _events.tryEmit(it.message ?: "Something went wrong") }
        }
    }
}
