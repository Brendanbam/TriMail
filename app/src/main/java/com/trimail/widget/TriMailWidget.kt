package com.trimail.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.unit.ColorProvider as FixedColor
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

/** Everything the widget shows, read once per update. */
data class WidgetData(
    val accounts: List<AccountRow>,
    val needsReply: Int,
    val waitingOn: Int,
    val latest: List<MessageRow>,
) {
    val totalUnread: Int get() = accounts.sumOf { it.unread }
}

data class AccountRow(val label: String, val colorIndex: Int, val unread: Int, val needsReauth: Boolean)
data class MessageRow(val id: Long, val key: String, val from: String, val subject: String, val colorIndex: Int, val dateMillis: Long)

// Deck palette, light / dark, following the phone's theme.
private val Surface = ColorProvider(day = Color(0xFFFFFDF9), night = Color(0xFF121621))
private val Card = ColorProvider(day = Color(0xFFEDE8DD), night = Color(0xFF1A2030))
private val OnSurface = ColorProvider(day = Color(0xFF1E1B16), night = Color(0xFFE7EAF2))
private val Muted = ColorProvider(day = Color(0xFF6B6558), night = Color(0xFF8B93A7))
private val Amber = Color(0xFFF59E0B)
private val Teal = Color(0xFF14B8A6)

class TriMailWidget : GlanceAppWidget() {

    companion object {
        private val SMALL = DpSize(110.dp, 110.dp)
        private val WIDE = DpSize(250.dp, 110.dp)
        private val TALL = DpSize(250.dp, 250.dp)
    }

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = load(context)
        provideContent { Content(data) }
    }

    private suspend fun load(context: Context): WidgetData {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val db = ep.db()
        val dao = db.messageDao()
        val day = 24L * 60 * 60 * 1000
        val now = System.currentTimeMillis()
        val waitDays = runCatching { ep.settings().current().waitingOnDays }.getOrDefault(3)
        val unread = dao.unreadCountsNow().associate { it.accountId to it.count }
        val accounts = db.accountDao().getAll()
        val colorById = accounts.associate { it.id to it.colorIndex }
        return WidgetData(
            accounts = accounts.map { AccountRow(it.label, it.colorIndex, unread[it.id] ?: 0, it.needsReauth) },
            needsReply = dao.countNeedsReplyNow(now - 30 * day),
            waitingOn = dao.countWaitingOnNow(now - waitDays * day, now - 45 * day),
            latest = dao.latestUnread(8).map {
                MessageRow(it.id, it.msgKey, it.fromName.ifBlank { it.fromEmail }, it.subject.ifBlank { "(no subject)" }, colorById[it.accountId] ?: 0, it.dateMillis)
            },
        )
    }

    @Composable
    private fun Content(data: WidgetData) {
        val size = LocalSize.current
        val context = LocalContext.current
        val wide = size.width >= WIDE.width
        val tall = size.height >= TALL.height
        Column(
            GlanceModifier
                .fillMaxSize()
                .background(ImageProvider(R.drawable.widget_background))
                .cornerRadius(24.dp)
                .padding(12.dp),
        ) {
            Header(data, wide, context)
            Spacer(GlanceModifier.height(8.dp))
            if (data.accounts.isEmpty()) {
                Text("Open TriMail to add your accounts", style = TextStyle(color = Muted, fontSize = 13.sp),
                    modifier = GlanceModifier.clickable(actionStartActivity(openApp(context))))
                return@Column
            }
            if (wide) {
                AccountChips(data.accounts, context)
                Spacer(GlanceModifier.height(6.dp))
                TriageRow(data, context)
            } else {
                data.accounts.forEach { AccountLine(it) }
            }
            if (tall) {
                Spacer(GlanceModifier.height(8.dp))
                if (data.latest.isEmpty()) {
                    Text("All caught up ✨", style = TextStyle(color = Muted, fontSize = 13.sp))
                } else {
                    LazyColumn(GlanceModifier.fillMaxWidth()) {
                        items(data.latest, itemId = { it.id }) { m -> MessageItem(m, context) }
                    }
                }
            }
        }
    }

    @Composable
    private fun Header(data: WidgetData, wide: Boolean, context: Context) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                GlanceModifier.size(32.dp).background(ImageProvider(R.drawable.widget_brand)).cornerRadius(10.dp)
                    .clickable(actionStartActivity(openApp(context))),
                contentAlignment = Alignment.Center,
            ) {
                Text("3M", style = TextStyle(color = FixedColor(Color.White), fontWeight = FontWeight.Bold, fontSize = 12.sp))
            }
            Spacer(GlanceModifier.width(8.dp))
            Column(GlanceModifier.defaultWeight().clickable(actionStartActivity(openApp(context)))) {
                Text(
                    if (data.totalUnread == 0) "All clear" else "${data.totalUnread} unread",
                    style = TextStyle(color = OnSurface, fontWeight = FontWeight.Bold, fontSize = 15.sp), maxLines = 1,
                )
                if (wide) Text("TriMail", style = TextStyle(color = Muted, fontSize = 11.sp), maxLines = 1)
            }
            IconButton(R.drawable.ic_widget_refresh, "Sync now", actionRunCallback<RefreshAction>())
            if (wide) {
                Spacer(GlanceModifier.width(6.dp))
                IconButton(R.drawable.ic_widget_compose, "Compose", actionStartActivity(compose(context)))
            }
        }
    }

    @Composable
    private fun IconButton(icon: Int, description: String, action: androidx.glance.action.Action) {
        Box(
            GlanceModifier.size(32.dp).background(Card).cornerRadius(16.dp).clickable(action),
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(icon), description, GlanceModifier.size(18.dp))
        }
    }

    @Composable
    private fun AccountChips(accounts: List<AccountRow>, context: Context) {
        Row(GlanceModifier.fillMaxWidth()) {
            accounts.take(3).forEachIndexed { i, a ->
                if (i > 0) Spacer(GlanceModifier.width(6.dp))
                Row(
                    GlanceModifier.defaultWeight().background(Card).cornerRadius(14.dp).padding(horizontal = 8.dp, vertical = 6.dp)
                        .clickable(actionStartActivity(openApp(context))),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(GlanceModifier.size(8.dp).background(AccountColors.of(a.colorIndex)).cornerRadius(4.dp)) {}
                    Spacer(GlanceModifier.width(6.dp))
                    Text(
                        if (a.needsReauth) "${a.label} ⚠" else a.label,
                        style = TextStyle(color = OnSurface, fontSize = 11.sp), maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Text(
                        a.unread.toString(),
                        style = TextStyle(color = FixedColor(AccountColors.of(a.colorIndex)), fontWeight = FontWeight.Bold, fontSize = 13.sp),
                    )
                }
            }
        }
    }

    @Composable
    private fun AccountLine(a: AccountRow) {
        Row(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.size(8.dp).background(AccountColors.of(a.colorIndex)).cornerRadius(4.dp)) {}
            Spacer(GlanceModifier.width(6.dp))
            Text(a.label, style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 1, modifier = GlanceModifier.defaultWeight())
            Text(a.unread.toString(), style = TextStyle(color = OnSurface, fontWeight = FontWeight.Bold, fontSize = 13.sp))
        }
    }

    @Composable
    private fun TriageRow(data: WidgetData, context: Context) {
        Row(GlanceModifier.fillMaxWidth()) {
            TriagePill("Needs reply", data.needsReply, Amber, GlanceModifier.defaultWeight(), context)
            Spacer(GlanceModifier.width(6.dp))
            TriagePill("Waiting on", data.waitingOn, Teal, GlanceModifier.defaultWeight(), context)
        }
    }

    @Composable
    private fun TriagePill(label: String, count: Int, color: Color, modifier: GlanceModifier, context: Context) {
        Row(
            modifier.background(Card).cornerRadius(14.dp).padding(horizontal = 10.dp, vertical = 6.dp)
                .clickable(actionStartActivity(openApp(context))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = TextStyle(color = Muted, fontSize = 11.sp), maxLines = 1, modifier = GlanceModifier.defaultWeight())
            Text(count.toString(), style = TextStyle(color = FixedColor(color), fontWeight = FontWeight.Bold, fontSize = 13.sp))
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
                Box(GlanceModifier.width(4.dp).height(40.dp).background(AccountColors.of(m.colorIndex))) {}
                Column(GlanceModifier.defaultWeight().padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.from, style = TextStyle(color = OnSurface, fontWeight = FontWeight.Bold, fontSize = 12.sp), maxLines = 1,
                            modifier = GlanceModifier.defaultWeight())
                        Text(time(m.dateMillis), style = TextStyle(color = Muted, fontSize = 10.sp))
                    }
                    Text(m.subject, style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 1)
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

private fun compose(context: Context) = openApp(context).setAction(MainActivity.ACTION_COMPOSE)

/** "Sync now" button: kicks off a sync and redraws; the sync redraws again when it finishes. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        ep.scheduler().syncNow()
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
    fun refresh() {
        scope.launch { runCatching { TriMailWidget().updateAll(context) } }
    }
}
