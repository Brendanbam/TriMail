package com.trimail.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.MoveTarget
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.util.SnoozeTimes
import com.trimail.ui.theme.AccountBadge
import com.trimail.ui.theme.AccountColors
import com.trimail.ui.theme.color
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dayFmt = DateTimeFormatter.ofPattern("MMM d")
private val yearFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
private val longFmt = DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a")

fun relativeTime(millis: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val now = ZonedDateTime.now(zone)
    return when {
        t.toLocalDate() == now.toLocalDate() -> t.format(timeFmt)
        t.year == now.year -> t.format(dayFmt)
        else -> t.format(yearFmt)
    }
}

fun fullTime(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(longFmt)

private fun SwipeAction.icon(read: Boolean): ImageVector = when (this) {
    SwipeAction.ARCHIVE -> Icons.Default.Archive
    SwipeAction.DELETE -> Icons.Default.Delete
    SwipeAction.TOGGLE_READ -> if (read) Icons.Default.MarkEmailRead else Icons.Default.MarkEmailRead
    SwipeAction.SNOOZE -> Icons.Default.Snooze
    SwipeAction.MOVE -> Icons.Default.DriveFileMove
    SwipeAction.NONE -> Icons.Default.Archive
}

private fun SwipeAction.tint(): Color = when (this) {
    SwipeAction.ARCHIVE -> Color(0xFF188038)
    SwipeAction.DELETE -> Color(0xFFD93025)
    SwipeAction.TOGGLE_READ -> Color(0xFF1A73E8)
    SwipeAction.SNOOZE -> Color(0xFFE37400)
    SwipeAction.MOVE -> Color(0xFF7E3FF2)
    SwipeAction.NONE -> Color.Gray
}

@Composable
fun SwipeableMessageRow(
    message: EmailMessage,
    account: MailAccount?,
    swipeLeft: SwipeAction,
    swipeRight: SwipeAction,
    selected: Boolean,
    onSwipe: (SwipeAction) -> Unit,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val currentSwipe by rememberUpdatedState(onSwipe)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> currentSwipe(swipeRight)
                SwipeToDismissBoxValue.EndToStart -> currentSwipe(swipeLeft)
                SwipeToDismissBoxValue.Settled -> Unit
            }
            false // always snap back; the list updates from the database
        },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = swipeRight != SwipeAction.NONE,
        enableDismissFromEndToStart = swipeLeft != SwipeAction.NONE,
        backgroundContent = {
            val dir = state.dismissDirection
            val action = if (dir == SwipeToDismissBoxValue.StartToEnd) swipeRight else swipeLeft
            Box(
                Modifier.fillMaxSize().background(action.tint().copy(alpha = 0.85f)).padding(horizontal = 24.dp),
                contentAlignment = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (dir != SwipeToDismissBoxValue.Settled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(action.icon(message.isRead), null, tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(action.title, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
    ) {
        MessageRow(message, account, selected, onClick, trailing)
    }
}

@Composable
fun MessageRow(
    m: EmailMessage,
    account: MailAccount?,
    selected: Boolean = false,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    val weight = if (m.isRead) FontWeight.Normal else FontWeight.Bold
    Surface(color = bg, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            val avatarColor = account?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
            Box(
                Modifier.size(40.dp).background(avatarColor.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    (if (m.isOutgoing) m.to.firstOrNull() ?: "?" else m.displayFrom).trim().take(1).uppercase(),
                    color = avatarColor, fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (m.isOutgoing) "To: ${m.to.firstOrNull().orEmpty()}" else m.displayFrom,
                        fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (m.pinned) Icon(Icons.Default.PushPin, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        relativeTime(m.dateMillis), style = MaterialTheme.typography.labelSmall,
                        fontWeight = weight, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    m.subject.ifBlank { "(no subject)" }, fontWeight = weight, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    m.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountBadge(account)
                    if (m.category != Category.PRIMARY && !m.isOutgoing) CategoryChip(m.category)
                    m.labels.take(2).forEach { LabelChip(it) }
                    if (m.hasAttachments) Icon(Icons.Default.AttachFile, null, Modifier.size(14.dp))
                    if (m.tracking.isNotEmpty()) Icon(Icons.Default.LocalShipping, null, Modifier.size(14.dp))
                    m.billAmount?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Category.BILLS.color()) }
                    m.snoozedUntil?.let {
                        Text("⏰ ${relativeTime(it)}", style = MaterialTheme.typography.labelSmall, color = Category.BILLS.color())
                    }
                }
                trailing?.invoke()
            }
        }
    }
}

@Composable
fun CategoryChip(c: Category) {
    val col = c.color()
    Surface(color = col.copy(alpha = 0.12f), contentColor = col, shape = RoundedCornerShape(4.dp)) {
        Text(c.short, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
    }
}

@Composable
fun LabelChip(text: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(4.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
    }
}

@Composable
fun SnoozeDialog(onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        CustomSnoozePicker(onDismiss, onPick)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Snooze until…") },
        text = {
            Column {
                listOf(
                    "Later today" to SnoozeTimes.laterToday(),
                    "Tomorrow morning" to SnoozeTimes.tomorrowMorning(),
                    "This weekend" to SnoozeTimes.thisWeekend(),
                ).forEach { (label, time) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        supportingContent = {
                            Text(fullTime(time))
                        },
                        modifier = Modifier.clickable { onPick(time) },
                    )
                }
                ListItem(headlineContent = { Text("Pick date & time…") }, modifier = Modifier.clickable { custom = true })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CustomSnoozePicker(onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    var step by remember { mutableStateOf(0) }
    val dateState = rememberDatePickerState(initialSelectedDateMillis = System.currentTimeMillis() + 86_400_000L)
    val timeState = rememberTimePickerState(initialHour = 8, initialMinute = 0)
    if (step == 0) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = { TextButton(onClick = { step = 1 }, enabled = dateState.selectedDateMillis != null) { Text("Next") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        ) { DatePicker(dateState) }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Time") },
            text = { TimePicker(timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val date = Instant.ofEpochMilli(dateState.selectedDateMillis ?: return@TextButton)
                        .atZone(ZoneOffset.UTC).toLocalDate()
                    onPick(SnoozeTimes.at(date, LocalTime.of(timeState.hour, timeState.minute)))
                }) { Text("Snooze") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}

@Composable
fun MoveDialog(onDismiss: () -> Unit, onPick: (MoveTarget) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to") },
        text = {
            Column {
                Category.entries.forEach { c ->
                    ListItem(
                        headlineContent = { Text(c.title) },
                        leadingContent = { Box(Modifier.size(12.dp).background(c.color(), CircleShape)) },
                        modifier = Modifier.clickable { onPick(MoveTarget.ToCategory(c)) },
                    )
                }
                ListItem(
                    headlineContent = { Text("Archive") },
                    leadingContent = { Icon(Icons.Default.Inventory2, null) },
                    modifier = Modifier.clickable { onPick(MoveTarget.ToArchive) },
                )
                ListItem(
                    headlineContent = { Text("Trash") },
                    leadingContent = { Icon(Icons.Default.Delete, null) },
                    modifier = Modifier.clickable { onPick(MoveTarget.ToTrash) },
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private class SandboxClient(var blockRemote: Boolean) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val scheme = request.url.scheme?.lowercase()
        return if (blockRemote && (scheme == "http" || scheme == "https")) {
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        } else null
    }
}

/**
 * Sandboxed HTML renderer: JavaScript, file and content access are disabled; links open in the
 * browser; remote loads (tracking pixels, images, CSS) are blocked unless the user allows them.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlMessageView(html: String, blockRemote: Boolean, modifier: Modifier = Modifier) {
    val doc = remember(html) {
        """<!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>body{margin:0;padding:4px;word-wrap:break-word;overflow-wrap:anywhere;font-family:sans-serif;color:#202124;background:#fff}
        img{max-width:100%!important;height:auto!important} table{max-width:100%!important} pre{white-space:pre-wrap}</style>
        </head><body>$html</body></html>"""
    }
    Surface(color = Color.White, shape = RoundedCornerShape(8.dp), modifier = modifier.fillMaxWidth()) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    isVerticalScrollBarEnabled = false
                    webViewClient = SandboxClient(blockRemote)
                }
            },
            update = { wv ->
                val client = wv.webViewClient as? SandboxClient
                val tag = "${doc.hashCode()}_$blockRemote"
                if (wv.tag != tag) {
                    client?.blockRemote = blockRemote
                    wv.settings.blockNetworkImage = blockRemote
                    wv.settings.blockNetworkLoads = blockRemote
                    wv.tag = tag
                    wv.loadDataWithBaseURL(null, doc, "text/html", "utf-8", null)
                }
            },
        )
    }
}
