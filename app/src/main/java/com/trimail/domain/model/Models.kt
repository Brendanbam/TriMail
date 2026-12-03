package com.trimail.domain.model

enum class AccountType { GMAIL, YAHOO }

data class MailAccount(
    val id: String,
    val type: AccountType,
    val email: String,
    val displayName: String,
    /** Short label shown in badges: "Gmail 1", "Gmail 2", "Yahoo". */
    val label: String,
    val colorIndex: Int,
    val needsReauth: Boolean,
    val lastSyncMillis: Long,
    val lastError: String?,
)

enum class Category(val title: String, val short: String) {
    PRIMARY("Primary", "Primary"),
    RECEIPTS("Receipts & Orders", "Receipts"),
    BILLS("Bills & Subscriptions", "Bills"),
    NEWSLETTERS("Newsletters & Promos", "Promos"),
}

enum class Folder { INBOX, SENT, ARCHIVE, TRASH, SPAM }

enum class Mailbox(val title: String) {
    INBOX("Unified Inbox"),
    NEEDS_REPLY("Needs Reply"),
    WAITING_ON("Waiting On"),
    SNOOZED("Snoozed"),
    PINNED("Pinned"),
    IMPORTANT("Important"),
    SENT("Sent"),
    ARCHIVE("Archive"),
    TRASH("Trash"),
    SPAM("Spam"),
}

/** Where a package is in its journey, read from the shipping emails. [step] drives the progress bar. */
enum class PackageStatus(val label: String, val step: Int) {
    LABEL_CREATED("Label created", 0),
    IN_TRANSIT("In transit", 1),
    OUT_FOR_DELIVERY("Out for delivery", 2),
    DELIVERED("Delivered", 3),
    EXCEPTION("Delivery issue", 1),
    /** Looked, found nothing that says where it is. */
    NONE("Status unknown", -1),
}

/**
 * A tracking number found in an email, plus what that email said about it.
 * [status] is null for rows saved before status reading existed (they get re-read once).
 */
data class TrackingInfo(
    val carrier: String,
    val number: String,
    val url: String,
    val status: PackageStatus? = null,
    val location: String? = null,
    val eta: String? = null,
)

/** One package across all of its emails (order confirmation, shipped, out for delivery, delivered…). */
data class TrackedPackage(
    val number: String,
    val carrier: String,
    val url: String,
    val status: PackageStatus,
    val location: String?,
    val eta: String?,
    val merchant: String,
    val latest: EmailMessage,
    val emails: List<EmailMessage>,
    /** Delivered, or no news for weeks — shown in the "Delivered & older" section. */
    val settled: Boolean,
    /** Status is a best guess (delivery date long past, no carrier confirmation yet). */
    val assumed: Boolean = false,
    /** Latest scan read from the carrier's tracking page, e.g. "Delivered, In/At Mailbox". */
    val detail: String? = null,
    /** When the carrier's page was last read (null = never). */
    val checkedAt: Long? = null,
)

/** Result of reading a carrier tracking page. */
data class LiveCheck(val status: PackageStatus, val location: String?, val detail: String?, val checkedAt: Long, val eta: String? = null)

data class Attachment(
    val id: Long,
    val messageKey: String,
    val filename: String,
    val mimeType: String,
    val size: Long,
    val localPath: String?,
)

/** Unified message model shared by Gmail and Yahoo. */
data class EmailMessage(
    val key: String,
    val accountId: String,
    val threadKey: String,
    val folder: Folder,
    val fromName: String,
    val fromEmail: String,
    val to: List<String>,
    val cc: List<String>,
    val subject: String,
    val snippet: String,
    val bodyText: String,
    val bodyHtml: String?,
    val dateMillis: Long,
    val isRead: Boolean,
    val isStarred: Boolean,
    val isOutgoing: Boolean,
    val hasAttachments: Boolean,
    val category: Category,
    val needsReply: Boolean,
    val listUnsubscribe: String?,
    val listUnsubscribePost: String?,
    val messageIdHeader: String?,
    val references: String?,
    val snoozedUntil: Long?,
    val pinned: Boolean,
    val muted: Boolean,
    val labels: List<String>,
    val tracking: List<TrackingInfo>,
    val billDueDate: String?,
    val billAmount: String?,
    val calendar: String? = null,
    val replyTo: String? = null,
    val followUpDismissed: Boolean = false,
    val important: Boolean = false,
    val bulkMail: Boolean = false,
) {
    val displayFrom: String get() = fromName.ifBlank { fromEmail }
}

enum class SwipeAction(val title: String) {
    NONE("None"),
    ARCHIVE("Archive"),
    DELETE("Delete"),
    TOGGLE_READ("Mark read / unread"),
    SNOOZE("Snooze"),
    MOVE("Move"),
}

enum class RuleMatch(val title: String) { SENDER("Sender address"), DOMAIN("Sender domain") }

enum class RuleAction(val title: String) {
    LABEL("Auto-label"),
    ARCHIVE("Auto-archive"),
    MUTE("Mute (no notifications, mark read)"),
    PIN("Pin to top"),
    BLOCK("Block (send to spam)"),
}

data class SenderRule(
    val id: Long = 0,
    val match: RuleMatch,
    val pattern: String,
    val action: RuleAction,
    val label: String? = null,
    val enabled: Boolean = true,
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** How remote images in emails are handled. */
enum class ImageMode(val title: String, val description: String) {
    SMART("Smart", "Show images, strip tracking pixels, block everything only on suspicious emails"),
    ALWAYS("Always show", "Load every image, including trackers, except suspicious emails until you tap Show images"),
    BLOCK("Always block", "Block remote images until you tap Show images"),
}

enum class NotifyMode(val title: String, val description: String) {
    IMPORTANT("Important only", "Sign-in codes, security alerts, people writing to you, package deliveries and bills due. Everything else arrives silently."),
    ALL("All new mail", "Every new email in your inboxes (muted senders excepted)."),
    OFF("Off", "No email notifications. Account problems are still reported."),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val waitingOnDays: Int = 3,
    val swipeLeft: SwipeAction = SwipeAction.ARCHIVE,
    val swipeRight: SwipeAction = SwipeAction.TOGGLE_READ,
    val imageMode: ImageMode = ImageMode.SMART,
    val imapIdle: Boolean = false,
    val notifyMode: NotifyMode = NotifyMode.IMPORTANT,
    val autoClean: AutoCleanSettings = AutoCleanSettings(),
    val lastAutoClean: Long = 0,
) {
    val notifications: Boolean get() = notifyMode != NotifyMode.OFF
}

enum class CleanAction(val title: String) { ARCHIVE("Archive"), TRASH("Move to Trash") }

/** Cleanup-only categories: independent of the broad inbox buckets. */
enum class CleanupCategory(val title: String, val short: String) {
    PROMOTION("Promotions & offers", "Promos"),
    NEWSLETTER("Newsletters", "Newsletters"),
    SOCIAL("Social media notifications", "Social"),
    RECEIPT("Receipts & orders", "Receipts"),
    SHIPPING("Delivered shipping updates", "Shipping"),
    ACCOUNT("Account notifications", "Account"),
    VERIFICATION("Verification codes", "Codes"),
    BILL("Bills & subscriptions", "Bills"),
    PERSONAL("Personal & work", "Personal"),
    SECURITY("Security alerts", "Security"),
    OTHER("Other / uncategorized", "Other");

    val isProtected: Boolean get() = this == PERSONAL || this == SECURITY

    companion object {
        val extraDefaults = mapOf(NEWSLETTER to 14, SOCIAL to 14, SHIPPING to 1, ACCOUNT to 30, VERIFICATION to 1, OTHER to 0)
    }
}

/** Auto-Clean policy. Zero means never; account rules override the default for that category. */
data class AutoCleanSettings(
    val enabled: Boolean = false,
    val promoDays: Int = 7,
    val receiptDays: Int = 30,
    val billDays: Int = 0,
    val onlyRead: Boolean = true,
    val promoAction: CleanAction = CleanAction.ARCHIVE,
    val extraDays: Map<CleanupCategory, Int> = CleanupCategory.extraDefaults,
    val accountDays: Map<String, Map<CleanupCategory, Int>> = emptyMap(),
) {
    fun days(category: CleanupCategory, accountId: String? = null): Int {
        if (category.isProtected) return 0
        val global = when (category) {
            CleanupCategory.PROMOTION -> promoDays
            CleanupCategory.RECEIPT -> receiptDays
            CleanupCategory.BILL -> billDays
            else -> extraDays[category] ?: 0
        }
        return (accountId?.let { accountDays[it]?.get(category) } ?: global).coerceIn(0, 3650)
    }

    fun withDays(category: CleanupCategory, days: Int?, accountId: String? = null): AutoCleanSettings {
        if (category.isProtected) return this
        val value = days?.coerceIn(0, 3650)
        if (accountId != null) {
            val rules = accountDays[accountId].orEmpty().toMutableMap()
            if (value == null) rules.remove(category) else rules[category] = value
            return copy(accountDays = if (rules.isEmpty()) accountDays - accountId else accountDays + (accountId to rules))
        }
        if (value == null) return this
        return when (category) {
            CleanupCategory.PROMOTION -> copy(promoDays = value)
            CleanupCategory.RECEIPT -> copy(receiptDays = value)
            CleanupCategory.BILL -> copy(billDays = value)
            else -> copy(extraDays = extraDays + (category to value))
        }
    }
}

data class CleanHistoryItem(val key: String, val subject: String, val action: CleanAction, val cleanedAt: Long, val canRestore: Boolean)

data class CleanItem(
    val key: String, val accountId: String, val category: CleanupCategory, val action: CleanAction,
    val subject: String = "", val sender: String = "",
)

data class CleanPlan(val items: List<CleanItem>, val manualSenderArchive: Boolean = false, val automatic: Boolean = false) {
    val size: Int get() = items.size
    val byCategory: Map<CleanupCategory, Int> get() = items.groupingBy { it.category }.eachCount()
}

/** A bulk sender and how often you actually open their mail. */
data class SenderStat(
    val email: String,
    val name: String,
    val total: Int,
    val unread: Int,
    val unsubscribeKey: String?,
)

class OutgoingAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

data class Draft(
    val fromAccountId: String,
    val to: List<String>,
    val cc: List<String>,
    val bcc: List<String>,
    val subject: String,
    val bodyText: String,
    val bodyHtml: String,
    val attachments: List<OutgoingAttachment> = emptyList(),
    /** Key of the message being replied to / forwarded (for threading headers). */
    val inReplyToKey: String? = null,
    val isForward: Boolean = false,
    /** iCalendar METHOD:REPLY body for meeting RSVPs (sent as a text/calendar part). */
    val calendarReply: String? = null,
)

sealed interface UnsubscribeOutcome {
    data class Done(val how: String) : UnsubscribeOutcome
    data class OpenUrl(val url: String) : UnsubscribeOutcome
    data class Failed(val reason: String) : UnsubscribeOutcome
}

/** Where a message can be "moved" to from the swipe / menu action. */
data class Contact(val name: String, val email: String) {
    /** What goes in the To field: "Name <email>" (just the address if the name would confuse the comma-separated list). */
    val formatted: String get() = if (name.isBlank() || name.contains(',') || name.contains('<')) email else "$name <$email>"
}

sealed interface MoveTarget {
    data class ToCategory(val category: Category) : MoveTarget
    data object ToArchive : MoveTarget
    data object ToTrash : MoveTarget
    data object ToSpam : MoveTarget
}

data class SyncSummary(val newMessages: List<EmailMessage>, val errors: List<String>)

class ReauthRequiredException(val email: String, cause: Throwable? = null) :
    Exception("Sign-in for $email expired — reconnect it in Accounts", cause)
