package com.trimail.sync

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.trimail.MainActivity
import com.trimail.R
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.MailAccount
import com.trimail.domain.repository.MailRepository
import com.trimail.ui.theme.AccountColors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NotificationHelper @Inject constructor(@ApplicationContext private val context: Context) {

    companion object {
        const val CHANNEL_MAIL = "mail"
        const val CHANNEL_CODES = "codes"
        const val CHANNEL_SYSTEM = "system"
        const val CHANNEL_SYNC = "sync_service"
        const val CHANNEL_CLEAN = "auto_clean"
        const val EXTRA_KEY = "msg_key"
        const val EXTRA_NOTIF_ID = "notif_id"
        const val EXTRA_GROUP = "group"
        const val REPLY_INPUT = "reply_text"
        const val ACTION_READ = "com.trimail.action.READ"
        const val ACTION_ARCHIVE = "com.trimail.action.ARCHIVE"
        const val ACTION_REPLY = "com.trimail.action.REPLY"
        const val ACTION_COPY_CODE = "com.trimail.action.COPY_CODE"
        const val EXTRA_CODE = "otp_code"
        const val OPEN_KEY = "open_message_key"
    }

    private val nm = NotificationManagerCompat.from(context)

    fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(NotificationChannel(CHANNEL_MAIL, "New mail", NotificationManager.IMPORTANCE_DEFAULT))
        // Codes expire in minutes, so they pop up on screen.
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_CODES, "Sign-in codes", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "One-time passcodes and verification codes, with a Copy button"
            }
        )
        mgr.createNotificationChannel(NotificationChannel(CHANNEL_SYSTEM, "Account alerts", NotificationManager.IMPORTANCE_DEFAULT))
        mgr.createNotificationChannel(NotificationChannel(CHANNEL_SYNC, "Push sync (Yahoo IDLE)", NotificationManager.IMPORTANCE_MIN))
        mgr.createNotificationChannel(NotificationChannel(CHANNEL_CLEAN, "Auto-Clean summaries", NotificationManager.IMPORTANCE_LOW))
    }

    private fun canPost(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Permission may be revoked between building and posting a notification. */
    private fun post(id: Int, notification: android.app.Notification) {
        if (!canPost()) return
        try {
            nm.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission was revoked; email sync remains successful.
        }
    }

    /** The system can display this version without exposing account, sender, subject, or actions. */
    private fun publicVersion(channel: String, text: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("TriMail")
        .setContentText(text)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .build()

    fun notifyNew(messages: List<EmailMessage>, accounts: List<MailAccount>, snoozed: Boolean = false) {
        if (!canPost() || messages.isEmpty()) return
        val byAccount = accounts.associateBy { it.id }
        messages.groupBy { it.accountId }.forEach { (accountId, list) ->
            val account = byAccount[accountId]
            val group = "trimail_group_$accountId"
            val color = account?.let { AccountColors.argb(it.colorIndex) } ?: 0xFF3558C8.toInt()
            val label = account?.label ?: "Mail"
            val codes = list.associate { m -> m.key to com.trimail.domain.util.OtpExtractor.find(m.subject, m.bodyText.ifBlank { m.snippet }) }
            list.take(8).forEach { m ->
                val id = m.key.hashCode()
                val code = codes[m.key]
                val why = com.trimail.domain.classify.NotifyFilter.reason(m)
                val b = NotificationCompat.Builder(context, if (code != null) CHANNEL_CODES else CHANNEL_MAIL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setColor(color)
                    .setContentTitle(if (snoozed) "⏰ ${m.displayFrom}" else m.displayFrom)
                    .setContentText(m.subject.ifBlank { "(no subject)" })
                    .setStyle(NotificationCompat.BigTextStyle().bigText(
                        (if (code != null) "Code: $code\n" else "") + "${m.subject}\n${m.snippet}"
                    ))
                    .setSubText(listOfNotNull(label, why?.label).joinToString(" · "))
                    .setPriority(if (code != null) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                    .setWhen(m.dateMillis)
                    .setGroup(group)
                    .setAutoCancel(true)
                    .setVisibility(if (code != null) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
                    .setCategory(NotificationCompat.CATEGORY_EMAIL)
                    .setContentIntent(openIntent(m.key, id))
                if (code != null) {
                    // Code emails: copy button first (Android shows at most three), no reply.
                    b.addAction(authenticatedAction("Copy code", copyIntent(code, m.key, id, group)))
                        .addAction(authenticatedAction("Mark read", actionIntent(ACTION_READ, m.key, id, group)))
                        .addAction(authenticatedAction("Archive", actionIntent(ACTION_ARCHIVE, m.key, id, group)))
                } else {
                    b.setPublicVersion(publicVersion(CHANNEL_MAIL, "New email"))
                        .addAction(authenticatedAction("Mark read", actionIntent(ACTION_READ, m.key, id, group)))
                        .addAction(authenticatedAction("Archive", actionIntent(ACTION_ARCHIVE, m.key, id, group)))
                        .addAction(replyAction(m.key, id, group))
                }
                val n = b.build()
                post(id, n)
            }
            val summary = NotificationCompat.Builder(context, CHANNEL_MAIL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(color)
                .setContentTitle("$label · ${list.size} new")
                .setStyle(NotificationCompat.InboxStyle().also { s ->
                    // Never leak a code in the summary of an otherwise secret notification.
                    list.take(6).forEach {
                        s.addLine(if (codes[it.key] != null) "New verification code" else "${it.displayFrom}: ${it.subject}")
                    }
                    s.setSummaryText(account?.email ?: label)
                })
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(CHANNEL_MAIL, "New email"))
                .setGroup(group)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .setContentIntent(openIntent(null, group.hashCode()))
                .build()
            post(group.hashCode(), summary)
        }
    }

    fun notifyReauth(account: MailAccount) {
        if (!canPost()) return
        val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Reconnect ${account.label}")
            .setContentText("${account.email} needs you to sign in again")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(CHANNEL_SYSTEM, "An account needs attention"))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, account.id.hashCode(),
                    Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "accounts"),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()
        post(("reauth" + account.id).hashCode(), n)
    }

    fun notifyCleaned(count: Int, byCategory: Map<com.trimail.domain.model.CleanupCategory, Int>) {
        if (!canPost()) return
        val detail = byCategory.entries.sortedByDescending { it.value }
            .joinToString(" · ") { "${it.value} ${it.key.short.lowercase()}" }
        val n = NotificationCompat.Builder(context, CHANNEL_CLEAN)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Auto-Clean tidied $count message${if (count == 1) "" else "s"}")
            .setContentText(detail)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(CHANNEL_CLEAN, "Auto-Clean finished"))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 9001,
                    Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "clean"),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()
        post(9001, n)
    }

    /** Cancels one email's notification, and its account summary if that was the last one in the group. */
    fun cancel(id: Int, group: String? = null) {
        nm.cancel(id)
        if (group == null || Build.VERSION.SDK_INT < 24) return
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        val left = runCatching { mgr.activeNotifications }.getOrDefault(emptyArray())
            .count { it.notification.group == group && it.id != id && it.id != group.hashCode() }
        if (left == 0) nm.cancel(group.hashCode())
    }

    private fun openIntent(key: String?, requestCode: Int): PendingIntent {
        val i = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            key?.let { putExtra(OPEN_KEY, it) }
        }
        return PendingIntent.getActivity(context, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun actionIntent(action: String, key: String, id: Int, group: String): PendingIntent {
        val i = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_KEY, key)
            putExtra(EXTRA_NOTIF_ID, id)
            putExtra(EXTRA_GROUP, group)
        }
        return PendingIntent.getBroadcast(context, (action + key).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun authenticatedAction(label: String, intent: PendingIntent): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, label, intent).setAuthenticationRequired(true).build()

    private fun copyIntent(code: String, key: String, id: Int, group: String): PendingIntent {
        val i = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_COPY_CODE
            putExtra(EXTRA_KEY, key)
            putExtra(EXTRA_NOTIF_ID, id)
            putExtra(EXTRA_GROUP, group)
            putExtra(EXTRA_CODE, code)
        }
        return PendingIntent.getBroadcast(context, (ACTION_COPY_CODE + key).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun replyAction(key: String, id: Int, group: String): NotificationCompat.Action {
        val input = RemoteInput.Builder(REPLY_INPUT).setLabel("Reply…").build()
        val i = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_KEY, key)
            putExtra(EXTRA_NOTIF_ID, id)
            putExtra(EXTRA_GROUP, group)
        }
        // Direct-reply intents must be mutable so the system can attach the typed text.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(context, (ACTION_REPLY + key).hashCode(), i, flags)
        return NotificationCompat.Action.Builder(0, "Reply", pi)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(true)
            .setAuthenticationRequired(true)
            .build()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReceiverEntryPoint {
    fun repo(): MailRepository
    fun notifier(): NotificationHelper
    fun widget(): com.trimail.widget.WidgetUpdater
}

class NotificationActionReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        // Action authentication is supported by Android 12+. Enforce it here too on
        // all supported versions, including legacy pending intents created before an update.
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return
        if (keyguard.isDeviceLocked || keyguard.isKeyguardLocked) return
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
        val repo = ep.repo()
        val notifier = ep.notifier()
        val key = intent.getStringExtra(NotificationHelper.EXTRA_KEY) ?: return
        val id = intent.getIntExtra(NotificationHelper.EXTRA_NOTIF_ID, 0)
        val group = intent.getStringExtra(NotificationHelper.EXTRA_GROUP)
        val pending = goAsync()
        scope.launch {
            var handled = true
            try {
                when (intent.action) {
                    NotificationHelper.ACTION_COPY_CODE -> {
                        handled = withContext(Dispatchers.Main.immediate) {
                            intent.getStringExtra(NotificationHelper.EXTRA_CODE)?.let { CodeClipboard.copy(context, it) } == true
                        }
                        if (handled) repo.setRead(key, true)
                    }
                    NotificationHelper.ACTION_READ -> repo.setRead(key, true)
                    NotificationHelper.ACTION_ARCHIVE -> repo.archive(key)
                    NotificationHelper.ACTION_REPLY -> {
                        val text = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(NotificationHelper.REPLY_INPUT)?.toString()
                        if (!text.isNullOrBlank()) repo.quickReply(key, text)
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (handled) {
                    notifier.cancel(id, group)
                    ep.widget().refresh()
                }
                pending.finish()
            }
        }
    }
}

/** Copies a sign-in code, flagged sensitive so Android hides it in the clipboard preview. */
object CodeClipboard {
    /** Call on the main thread. A failed/locked copy returns false without exposing the code. */
    fun copy(context: Context, code: String): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
        if (keyguard.isDeviceLocked || keyguard.isKeyguardLocked) return false
        val cm = context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
        val clip = android.content.ClipData.newPlainText("Verification code", code)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean(
                if (Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE",
                true,
            )
        }
        val copied = runCatching { cm.setPrimaryClip(clip) }.isSuccess
        // Android 13+ shows its own sensitive clipboard preview; never echo the OTP in a toast.
        if (copied && Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(context, "Verification code copied", android.widget.Toast.LENGTH_SHORT).show()
        }
        return copied
    }
}
