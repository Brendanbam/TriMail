package com.trimail.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Report
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import android.widget.FrameLayout
import android.view.View
import android.content.Context
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.QuestionAnswer
import com.trimail.ui.theme.Deck
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import com.trimail.domain.classify.EmailSafety
import com.trimail.domain.classify.ImagePolicy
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
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.trimail.ui.theme.contrastInk
import com.trimail.ui.theme.readableOn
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

private fun SwipeAction.icon(): ImageVector = when (this) {
    SwipeAction.ARCHIVE -> Icons.Default.Archive
    SwipeAction.DELETE -> Icons.Default.Delete
    SwipeAction.TOGGLE_READ -> Icons.Default.MarkEmailRead
    SwipeAction.SNOOZE -> Icons.Default.Snooze
    SwipeAction.MOVE -> Icons.AutoMirrored.Filled.DriveFileMove
    SwipeAction.NONE -> Icons.Default.Archive
}

private fun SwipeAction.tint(): Color = when (this) {
    SwipeAction.ARCHIVE -> Color(0xFF10B981)
    SwipeAction.DELETE -> Color(0xFFF43F5E)
    SwipeAction.TOGGLE_READ -> Color(0xFF3B82F6)
    SwipeAction.SNOOZE -> Color(0xFFF59E0B)
    SwipeAction.MOVE -> Color(0xFF8B5CF6)
    SwipeAction.NONE -> Color.Gray
}

/** Message card with swipe actions; the swipe background is clipped to the card's rounded shape. */
@Composable
fun SwipeableMessageRow(
    message: EmailMessage,
    account: MailAccount?,
    swipeLeft: SwipeAction,
    swipeRight: SwipeAction,
    selected: Boolean,
    onSwipe: (SwipeAction) -> Unit,
    onClick: () -> Unit,
    waiting: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    checked: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onImportant: (() -> Unit)? = null,
) {
    val currentSwipe by rememberUpdatedState(onSwipe)
    val left by rememberUpdatedState(swipeLeft)
    val right by rememberUpdatedState(swipeRight)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> currentSwipe(right)
                SwipeToDismissBoxValue.EndToStart -> currentSwipe(left)
                SwipeToDismissBoxValue.Settled -> Unit
            }
            false // always snap back; the list updates from the database
        },
    )
    SwipeToDismissBox(
        state = state,
        modifier = modifier.clip(Deck.cardShape),
        enableDismissFromStartToEnd = swipeRight != SwipeAction.NONE,
        enableDismissFromEndToStart = swipeLeft != SwipeAction.NONE,
        backgroundContent = {
            val dir = state.dismissDirection
            val action = if (dir == SwipeToDismissBoxValue.StartToEnd) swipeRight else swipeLeft
            Box(
                Modifier.fillMaxSize().clip(Deck.cardShape).background(action.tint().copy(alpha = 0.9f)).padding(horizontal = 24.dp),
                contentAlignment = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (dir != SwipeToDismissBoxValue.Settled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(action.icon(), null, tint = action.tint().contrastInk())
                        Spacer(Modifier.width(8.dp))
                        Text(action.title, color = action.tint().contrastInk(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
    ) {
        MessageRow(message, account, selected, onClick, waiting = waiting, trailing = trailing, checked = checked, onLongClick = onLongClick, onImportant = onImportant)
    }
}

/**
 * Rounded 16.dp message card: account-coloured 4.dp accent bar, sender + time, bold subject,
 * 2-line snippet and compact status pills.
 */
@Composable
fun MessageRow(
    m: EmailMessage,
    account: MailAccount?,
    selected: Boolean = false,
    onClick: () -> Unit,
    waiting: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    checked: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onImportant: (() -> Unit)? = null,
) {
    val deck = Deck.colors
    val accent = account?.let { AccountColors.of(it.colorIndex) } ?: MaterialTheme.colorScheme.primary
    val bg = when {
        checked -> accent.copy(alpha = 0.26f).compositeOver(deck.card)
        selected -> accent.copy(alpha = 0.12f).compositeOver(deck.card)
        else -> deck.card
    }
    val unread = !m.isRead
    val isCardSelected = selected
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Deck.cardShape)
            .background(bg)
            .border(if (checked) 2.dp else 1.dp, if (checked) accent else if (selected) accent.copy(alpha = 0.5f) else deck.border, Deck.cardShape)
            .drawBehind { drawRect(accent, size = Size(if (checked) 8.dp.toPx() else 4.dp.toPx(), size.height)) }
            .semantics { this.selected = checked || isCardSelected }
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (unread) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent).semantics { contentDescription = "Unread" })
                Spacer(Modifier.width(6.dp))
            }
            Text(
                if (m.isOutgoing) "To: ${m.to.firstOrNull().orEmpty()}" else m.displayFrom,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Medium,
                color = if (unread) MaterialTheme.colorScheme.onSurface else deck.textMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (m.pinned) {
                Icon(Icons.Default.PushPin, "Pinned", Modifier.size(14.dp), tint = accent)
                Spacer(Modifier.width(4.dp))
            }
            if (m.hasAttachments) {
                Icon(Icons.Default.AttachFile, "Has attachment", Modifier.size(14.dp), tint = deck.textMuted)
                Spacer(Modifier.width(4.dp))
            }
            Text(relativeTime(m.dateMillis), style = MaterialTheme.typography.labelSmall, color = deck.textMuted)
            if (onImportant != null) {
                IconButton(onClick = onImportant, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (m.important) Icons.Default.Flag else Icons.Outlined.Flag,
                        if (m.important) "Remove important flag" else "Mark as important",
                        tint = if (m.important) Color(0xFFF59E0B).readableOn(bg) else deck.textMuted,
                    )
                }
            } else if (m.important) {
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Default.Flag, "Important", Modifier.size(18.dp), tint = Color(0xFFF59E0B).readableOn(bg))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            m.subject.ifBlank { "(no subject)" },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (m.snippet.isNotBlank()) {
            Text(
                m.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = deck.textMuted,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AccountBadge(account)
            if (m.needsReply && !m.isOutgoing && !m.followUpDismissed) StatusPill("Needs reply", Color(0xFFF59E0B), Icons.Default.QuestionAnswer)
            if (waiting) StatusPill("Waiting on", Color(0xFF14B8A6), Icons.Default.HourglassTop)
            if (m.category != Category.PRIMARY && !m.isOutgoing) CategoryChip(m.category)
            m.tracking.firstOrNull()?.let { t ->
                StatusPill(if (m.tracking.size > 1) "${t.carrier} +${m.tracking.size - 1}" else t.carrier, Category.RECEIPTS.color(), Icons.Default.LocalShipping)
            }
            if (m.billAmount != null || m.billDueDate != null) {
                StatusPill(
                    listOfNotNull(m.billAmount, m.billDueDate?.let { "due $it" }).joinToString(" · "),
                    Category.BILLS.color(), Icons.Default.Payments,
                )
            }
            m.snoozedUntil?.let { StatusPill(relativeTime(it), Color(0xFFF59E0B), Icons.Default.Snooze) }
            m.labels.take(2).forEach { LabelChip(it) }
        }
        trailing?.invoke()
    }
}

@Composable
fun CategoryChip(c: Category) {
    StatusPill(c.short, c.color())
}

@Composable
fun LabelChip(text: String) {
    StatusPill(text, MaterialTheme.colorScheme.tertiary, Icons.AutoMirrored.Filled.Label)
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
                ListItem(
                    headlineContent = { Text("Spam") },
                    leadingContent = { Icon(Icons.Default.Report, null) },
                    modifier = Modifier.clickable { onPick(MoveTarget.ToSpam) },
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Reports the email's real content height (px) whenever it changes — images loading, zooming, etc.
 *
 * It measures the content itself (the #tm-root wrapper), not the page: a page is never shorter than
 * the view, so emails built with "fill the screen" sections used to lock in a too-tall height and
 * leave a big blank area under them.
 */
private class EmailWebView(context: Context, private val onHeight: (Int) -> Unit) : WebView(context) {
    private var last = -1
    private var pending = false

    private val measure = Runnable {
        pending = false
        // Runs as the app, not as the email: the page's CSP blocks the email's own scripts.
        evaluateJavascript(
            "(function(){var r=document.getElementById('tm-root');if(!r)return -1;" +
                "return Math.ceil(r.getBoundingClientRect().bottom+window.scrollY+8);})()",
        ) { result ->
            val css = result?.trim('"')?.toDoubleOrNull() ?: -1.0
            @Suppress("DEPRECATION")
            val h = if (css > 0) (css * scale).toInt() else computeVerticalScrollRange()
            report(h)
        }
    }

    private fun report(px: Int) {
        val h = px.coerceIn(1, 200_000)
        if (kotlin.math.abs(h - last) > 2) {
            last = h
            onHeight(h)
        }
    }

    /** Re-measure shortly after anything redraws (coalesced so it runs at most a few times a second). */
    fun scheduleMeasure(delayMs: Long = 120) {
        if (pending) return
        pending = true
        postDelayed(measure, delayMs)
    }

    fun resetHeight() { last = -1 }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        scheduleMeasure()
    }
}

/**
 * Host for the email WebView. WebView asks its parent not to intercept touches, which stops the
 * conversation list from scrolling when your finger starts on the email; swallowing that request
 * lets vertical drags and flings scroll the list, while sideways pans and pinch-zoom still reach the email.
 */
private class EmailFrame(context: Context, val web: WebView) : FrameLayout(context) {
    init {
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
}

private class SandboxClient(@Volatile var policy: ImagePolicy) : WebViewClient() {
    override fun onPageFinished(view: WebView, url: String?) {
        (view as? EmailWebView)?.let { w ->
            w.scheduleMeasure(0)
            // Late images and fonts settle after "finished".
            w.postDelayed({ w.scheduleMeasure(0) }, 600)
            w.postDelayed({ w.scheduleMeasure(0) }, 2000)
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // Don't let an automated redirect/meta refresh launch another app or leak an open event.
        if (!request.isForMainFrame || !request.hasGesture()) return true
        val uri = request.url
        val ctx = view.context
        // Only web, email and phone links leave the app; intent:, file:, market: etc. are ignored.
        when (uri.scheme?.lowercase()) {
            "http", "https", "tel" -> runCatching {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "mailto" -> runCatching {
                // Compose the reply in TriMail itself.
                ctx.startActivity(Intent(Intent.ACTION_SENDTO, uri).setPackage(ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        val scheme = request.url.scheme?.lowercase()
        val remote = scheme == "http" || scheme == "https"
        val block = when (policy) {
            ImagePolicy.ALLOW_ALL -> false
            ImagePolicy.BLOCK_ALL -> remote
            ImagePolicy.BLOCK_TRACKERS -> remote && EmailSafety.isTrackerUrl(url)
        }
        return if (block) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null
    }
}

/**
 * Sandboxed HTML renderer: the email's scripts are blocked (CSP), file and content access are disabled and links open in the
 * browser. [policy] decides remote content: everything, everything except tracking pixels, or nothing.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlMessageView(html: String, policy: ImagePolicy, modifier: Modifier = Modifier) {
    val body = remember(html, policy) {
        if (policy == ImagePolicy.BLOCK_TRACKERS) EmailSafety.stripTrackers(html).first else html
    }
    val doc = remember(body, policy) {
        // Inline content stays visible offline. Scripts, frames, form posts and unexpected
        // schemes are never permitted; network access also has an independent WebSettings gate.
        val resources = if (policy == ImagePolicy.BLOCK_ALL) "data:" else "data: https: http:"
        val styles = if (policy == ImagePolicy.BLOCK_ALL) "'unsafe-inline'" else "'unsafe-inline' https: http:"
        """<!doctype html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src $resources; style-src $styles; font-src $resources; media-src $resources; script-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{height:auto!important;min-height:0!important;overflow:visible!important}
        #tm-root{display:flow-root} table[height="100%"],table[style*="height:100%"],table[style*="height: 100%"]{height:auto!important}
        body{margin:0;padding:4px;word-wrap:break-word;overflow-wrap:anywhere;font-family:sans-serif;color:#202124;background:#fff}
        img{max-width:100%!important;height:auto!important} table{max-width:100%!important} pre{white-space:pre-wrap}</style>
        </head><body><div id="tm-root">$body</div></body></html>"""
    }
    val density = LocalDensity.current
    // The email is exactly as tall as its content, so it never scrolls inside itself;
    // the conversation list does all the vertical scrolling and flinging.
    var contentPx by remember(doc) { mutableIntStateOf(0) }
    val height = with(density) { if (contentPx > 0) contentPx.toDp() else 120.dp }
    Surface(color = Color.White, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(height),
            factory = { ctx ->
                EmailFrame(ctx, EmailWebView(ctx) { contentPx = it }.apply {
                    overScrollMode = View.OVER_SCROLL_NEVER
                    isVerticalScrollBarEnabled = false
                    // Only so TriMail can measure the email; the email's own scripts are blocked by the CSP above.
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    webViewClient = SandboxClient(policy)
                })
            },
            update = { frame ->
                val wv = frame.web
                val client = wv.webViewClient as? SandboxClient
                val tag = "${doc.hashCode()}_$policy"
                if (wv.tag != tag) {
                    val blockAll = policy == ImagePolicy.BLOCK_ALL
                    client?.policy = policy
                    wv.settings.blockNetworkImage = blockAll
                    wv.settings.blockNetworkLoads = blockAll
                    wv.tag = tag
                    (wv as? EmailWebView)?.resetHeight()
                    wv.loadDataWithBaseURL(null, doc, "text/html", "utf-8", null)
                }
            },
        )
    }
}
