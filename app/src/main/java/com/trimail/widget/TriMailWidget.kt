package com.trimail.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.unit.ColorProvider as FixedColor
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.action.ActionParameters
import androidx.glance.Image
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.trimail.MainActivity
import com.trimail.R
import com.trimail.data.local.TriMailDatabase
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.NotificationHelper
import com.trimail.sync.SyncScheduler
import com.trimail.ui.theme.AccountColors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun db(): TriMailDatabase
    fun settings(): SettingsRepository
    fun scheduler(): SyncScheduler
}

data class MessageRow(
    val id: Long, val key: String, val from: String, val subject: String,
    val colorIndex: Int, val dateMillis: Long, val unread: Boolean,
)

// Deck palette, light / dark, following the phone's theme.
private val Card = ColorProvider(day = Color(0xFFEDE8DD), night = Color(0xFF1A2030))
private val OnSurface = ColorProvider(day = Color(0xFF1E1B16), night = Color(0xFFE7EAF2))
private val Accent = ColorProvider(day = Color(0xFF8B5CF6), night = Color(0xFFA78BFA))
private val Muted = ColorProvider(day = Color(0xFF6B6558), night = Color(0xFF8B93A7))

/** Home screen widget: just your newest emails from all inboxes, colour-coded by account. */
class TriMailWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        // Live data: a Glance session stays open for a while and later updates only recompose it,
        // so the list and the hourglass must come from flows, not values read once up here.
        val rowsFlow = rows(ep.db())
        val initialRows = rowsFlow.first()
        val syncFlow = WidgetSyncState.since(context)
        provideContent {
            val rows by rowsFlow.collectAsState(initialRows)
            val since by syncFlow.collectAsState()
            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(since) {
                // Let the hourglass expire on its own if a sync never reports back.
                if (since > 0) { delay((since + WidgetSyncState.MAX_MS - System.currentTimeMillis()).coerceAtLeast(0)); tick++ }
            }
            Content(rows, remember(since, tick) { WidgetSyncState.isSyncing(since) })
        }
    }

    private fun rows(db: TriMailDatabase): Flow<List<MessageRow>> =
        combine(db.accountDao().observeAll(), db.messageDao().observeLatestInboxThreads(30)) { accounts, msgs ->
            val colorById = accounts.associate { it.id to it.colorIndex }
            msgs.map {
                MessageRow(
                    it.id, it.msgKey, it.fromName.ifBlank { it.fromEmail }, it.subject.ifBlank { "(no subject)" },
                    colorById[it.accountId] ?: 0, it.dateMillis, !it.isRead,
                )
            }
        }.distinctUntilChanged()

    @Composable
    private fun Content(rows: List<MessageRow>, syncing: Boolean) {
        val context = LocalContext.current
        Box(
            GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_background))
                .cornerRadius(24.dp)
                .padding(8.dp),
            contentAlignment = Alignment.BottomEnd,
        ) {
            if (rows.isEmpty()) {
                Box(
                    GlanceModifier.fillMaxSize().clickable(actionStartActivity(openApp(context))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("No emails yet — open TriMail to sync", style = TextStyle(color = Muted, fontSize = 13.sp))
                }
            } else {
                LazyColumn(GlanceModifier.fillMaxSize()) {
                    items(rows, itemId = { it.id }) { m -> MessageItem(m, context) }
                    // Room at the end so the last email can scroll clear of the corner buttons.
                    item(itemId = Long.MIN_VALUE) { Spacer(GlanceModifier.height(48.dp)) }
                }
            }
            // Thin moving bar along the top while a sync runs.
            if (syncing) {
                Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LinearProgressIndicator(
                        GlanceModifier.fillMaxWidth().height(3.dp).cornerRadius(2.dp),
                        color = Accent, backgroundColor = FixedColor(Color.Transparent),
                    )
                }
            }
            // Floating corner buttons: open TriMail, and sync now.
            Row(GlanceModifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    GlanceModifier.size(40.dp).background(ImageProvider(R.drawable.widget_brand)).cornerRadius(20.dp)
                        .clickable(actionStartActivity(openApp(context))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("3M", style = TextStyle(color = FixedColor(Color.White), fontWeight = FontWeight.Bold, fontSize = 12.sp))
                }
                Spacer(GlanceModifier.width(8.dp))
                Box(
                    GlanceModifier.size(40.dp).background(ImageProvider(R.drawable.widget_fab)).cornerRadius(20.dp)
                        .clickable(actionRunCallback<RefreshAction>()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (syncing) {
                        CircularProgressIndicator(GlanceModifier.size(22.dp), color = Accent)
                    } else {
                        Image(ImageProvider(R.drawable.ic_widget_refresh), "Sync now", GlanceModifier.size(20.dp))
                    }
                }
            }
        }
    }

    @Composable
    private fun MessageItem(m: MessageRow, context: Context) {
        Column(GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Row(
                GlanceModifier.fillMaxWidth().background(Card).cornerRadius(12.dp)
                    .clickable(actionStartActivity(openThread(context, m.key))),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Account-coloured accent bar
                Box(GlanceModifier.width(4.dp).height(44.dp).background(AccountColors.of(m.colorIndex))) {}
                Column(GlanceModifier.defaultWeight().padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (m.unread) {
                            Box(GlanceModifier.size(7.dp).background(AccountColors.of(m.colorIndex)).cornerRadius(4.dp)) {}
                            Spacer(GlanceModifier.width(5.dp))
                        }
                        Text(
                            m.from,
                            style = TextStyle(
                                color = if (m.unread) OnSurface else Muted,
                                fontWeight = if (m.unread) FontWeight.Bold else FontWeight.Medium, fontSize = 13.sp,
                            ),
                            maxLines = 1, modifier = GlanceModifier.defaultWeight(),
                        )
                        Spacer(GlanceModifier.width(6.dp))
                        Text(time(m.dateMillis), style = TextStyle(color = Muted, fontSize = 11.sp))
                    }
                    Text(
                        m.subject,
                        style = TextStyle(color = if (m.unread) OnSurface else Muted, fontSize = 12.sp),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dayFmt = DateTimeFormatter.ofPattern("MMM d")

private fun time(millis: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    return if (t.toLocalDate() == ZonedDateTime.now(zone).toLocalDate()) t.format(timeFmt) else t.format(dayFmt)
}

private fun openApp(context: Context) =
    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

private fun openThread(context: Context, key: String) = openApp(context)
    .setData(Uri.parse("trimail://thread/" + Uri.encode(key))) // unique per message so each row gets its own tap target
    .putExtra(NotificationHelper.OPEN_KEY, key)

/** "Syncing…" flag shown on the widget's refresh button; expires on its own in case a sync never reports back. */
object WidgetSyncState {
    private const val PREFS = "trimail_widget"
    private const val KEY = "syncing_since"
    const val MAX_MS = 90_000L

    /** When the current widget-started sync began (0 = none); -1 until read from disk. */
    private val state = MutableStateFlow(-1L)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun since(context: Context): StateFlow<Long> {
        if (state.value < 0) state.compareAndSet(-1L, prefs(context).getLong(KEY, 0L))
        return state.asStateFlow()
    }

    fun start(context: Context) {
        val now = System.currentTimeMillis()
        prefs(context).edit().putLong(KEY, now).apply()
        state.value = now
    }

    fun finish(context: Context) {
        prefs(context).edit().remove(KEY).apply()
        state.value = 0L
    }

    fun isSyncing(since: Long) = since > 0 && System.currentTimeMillis() - since < MAX_MS
}

/** Safety redraw once the hourglass has expired (e.g. the refresh was tapped while offline). */
class WidgetTimeoutWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { TriMailWidget().updateAll(applicationContext) }
        return Result.success()
    }
}

/** Widget refresh button: shows the hourglass, then starts a sync; the sync redraws the widget when it's done. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        WidgetSyncState.start(context)
        ep.scheduler().syncNow()
        ep.scheduler().scheduleWidgetTimeout()
        TriMailWidget().update(context, glanceId)
    }
}

class TriMailWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TriMailWidget()
}

/** Redraws every TriMail widget; called after syncs and after actions that change counts. */
@Singleton
class WidgetUpdater @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Redraws widgets; pass syncFinished = true at the end of a sync to clear the refresh button's hourglass. */
    /** Any sync (app, background, Yahoo push or the widget) shows the spinner while it runs. */
    fun syncStarted() {
        WidgetSyncState.start(context)
        scope.launch { runCatching { TriMailWidget().updateAll(context) } }
    }

    fun refresh(syncFinished: Boolean = false) {
        if (syncFinished) WidgetSyncState.finish(context)
        scope.launch { runCatching { TriMailWidget().updateAll(context) } }
    }
}
