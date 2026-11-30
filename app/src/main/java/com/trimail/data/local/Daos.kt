package com.trimail.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class KeyTracking(val msgKey: String, val tracking: String?)
data class RecipientRow(val toList: String, val ccList: String)
data class SenderRow(val fromName: String, val fromEmail: String, val n: Int)

@Dao
abstract class MessageDao {

    // ---------- reads ----------

    @Query("SELECT * FROM messages WHERE msgKey = :key")
    abstract suspend fun getByKey(key: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE msgKey = :key")
    abstract fun observeByKey(key: String): Flow<MessageEntity?>

    @Query("SELECT * FROM messages WHERE threadKey = :threadKey ORDER BY dateMillis ASC")
    abstract fun observeThread(threadKey: String): Flow<List<MessageEntity>>

    /** Latest message per thread in a folder; pinned threads float to the top. */
    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages WHERE id IN (
            SELECT id FROM (
                SELECT id, MAX(dateMillis) FROM messages
                WHERE folder = :folder AND snoozedUntil IS NULL
                  AND (:accountId IS NULL OR accountId = :accountId)
                  AND (:category IS NULL OR category = :category)
                GROUP BY threadKey
            )
        )
        -- A snoozed conversation stays hidden until it wakes up or a newer reply arrives.
        AND NOT EXISTS (SELECT 1 FROM messages s WHERE s.threadKey = messages.threadKey AND s.snoozedUntil IS NOT NULL AND s.dateMillis >= messages.dateMillis)
        ORDER BY pinned DESC, dateMillis DESC LIMIT :limit
        """
    )
    abstract fun observeFolder(folder: String, accountId: String?, category: String?, limit: Int = 500): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages WHERE snoozedUntil IS NOT NULL
          AND (:accountId IS NULL OR accountId = :accountId)
        ORDER BY snoozedUntil ASC
        """
    )
    abstract fun observeSnoozed(accountId: String?): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages WHERE pinned = 1 AND folder NOT IN ('TRASH', 'SPAM')
          AND (:accountId IS NULL OR accountId = :accountId)
        ORDER BY dateMillis DESC
        """
    )
    abstract fun observePinned(accountId: String?): Flow<List<MessageEntity>>

    /** Incoming asks with no later outgoing message in the same thread. */
    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages m
        WHERE m.isOutgoing = 0 AND m.needsReply = 1 AND m.followUpDismissed = 0
          AND m.folder NOT IN ('TRASH', 'SPAM') AND m.dateMillis > :since
          AND (:accountId IS NULL OR m.accountId = :accountId)
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 1 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 0 GROUP BY threadKey)
          )
        ORDER BY m.dateMillis DESC
        """
    )
    abstract fun observeNeedsReply(accountId: String?, since: Long): Flow<List<MessageEntity>>

    /** Last sent message per thread, older than the cutoff, with nothing received after it. */
    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages m
        WHERE m.isOutgoing = 1 AND m.followUpDismissed = 0
          AND m.dateMillis < :cutoff AND m.dateMillis > :since
          AND (:accountId IS NULL OR m.accountId = :accountId)
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 0 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 1 GROUP BY threadKey)
          )
        ORDER BY m.dateMillis ASC
        """
    )
    abstract fun observeWaitingOn(accountId: String?, cutoff: Long, since: Long): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT $LIGHT_COLUMNS_Q FROM messages
        JOIN messages_fts ON messages.id = messages_fts.rowid
        WHERE messages_fts MATCH :query
          AND messages.folder != 'SPAM'
          AND (:accountId IS NULL OR messages.accountId = :accountId)
        ORDER BY messages.dateMillis DESC LIMIT 300
        """
    )
    abstract fun search(query: String, accountId: String?): Flow<List<MessageEntity>>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE tracking IS NOT NULL AND folder NOT IN ('TRASH', 'SPAM') ORDER BY dateMillis DESC LIMIT 200")
    abstract fun observePackages(): Flow<List<MessageEntity>>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE category = 'BILLS' AND isOutgoing = 0 AND folder NOT IN ('TRASH', 'SPAM') ORDER BY dateMillis DESC LIMIT 200")
    abstract fun observeBills(): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT accountId, COUNT(*) AS count FROM messages
        WHERE folder = 'INBOX' AND isRead = 0 AND snoozedUntil IS NULL
        GROUP BY accountId
        """
    )
    abstract fun observeUnreadCounts(): Flow<List<AccountCount>>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE notified = 0 AND isOutgoing = 0 AND isRead = 0 AND muted = 0 AND folder = 'INBOX' AND snoozedUntil IS NULL")
    abstract suspend fun pendingNotifications(): List<MessageEntity>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE isOutgoing = 0 AND folder NOT IN ('TRASH', 'SPAM') ORDER BY dateMillis DESC LIMIT 3000")
    abstract suspend fun recentIncoming(): List<MessageEntity>

    @Query("SELECT remoteId FROM messages WHERE accountId = :accountId AND folder = 'INBOX' AND remoteId LIKE 'Inbox|%' AND dateMillis >= :since")
    abstract suspend fun yahooInboxRemoteIdsSince(accountId: String, since: Long): List<String>

    // ---------- counts (Triage Radar) ----------

    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT threadKey, MAX(dateMillis) AS d FROM messages
            WHERE folder = 'INBOX' AND snoozedUntil IS NULL GROUP BY threadKey
        ) t
        WHERE NOT EXISTS (SELECT 1 FROM messages s WHERE s.threadKey = t.threadKey AND s.snoozedUntil IS NOT NULL AND s.dateMillis >= t.d)
        """
    )
    abstract fun countInboxThreads(): Flow<Int>

    @Query("SELECT COUNT(*) FROM messages WHERE snoozedUntil IS NOT NULL")
    abstract fun countSnoozed(): Flow<Int>

    @Query("SELECT COUNT(*) FROM messages WHERE pinned = 1 AND folder NOT IN ('TRASH', 'SPAM')")
    abstract fun countPinned(): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM messages m
        WHERE m.isOutgoing = 0 AND m.needsReply = 1 AND m.followUpDismissed = 0
          AND m.folder NOT IN ('TRASH', 'SPAM') AND m.dateMillis > :since
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 1 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 0 GROUP BY threadKey)
          )
        """
    )
    abstract fun countNeedsReply(since: Long): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM messages m
        WHERE m.isOutgoing = 1 AND m.followUpDismissed = 0
          AND m.dateMillis < :cutoff AND m.dateMillis > :since
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 0 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 1 GROUP BY threadKey)
          )
        """
    )
    abstract fun countWaitingOn(cutoff: Long, since: Long): Flow<Int>

    // ---------- widget snapshots ----------

    @Query("SELECT accountId, COUNT(*) AS count FROM messages WHERE folder = 'INBOX' AND isRead = 0 AND snoozedUntil IS NULL GROUP BY accountId")
    abstract suspend fun unreadCountsNow(): List<AccountCount>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE folder = 'INBOX' AND isRead = 0 AND isOutgoing = 0 AND muted = 0 AND snoozedUntil IS NULL ORDER BY dateMillis DESC LIMIT :limit")
    abstract suspend fun latestUnread(limit: Int): List<MessageEntity>

    /** Newest conversation per thread across every inbox (the widget's list). */
    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages WHERE id IN (
            SELECT id FROM (
                SELECT id, MAX(dateMillis) FROM messages
                WHERE folder = 'INBOX' AND snoozedUntil IS NULL
                GROUP BY threadKey
            )
        )
        AND NOT EXISTS (SELECT 1 FROM messages s WHERE s.threadKey = messages.threadKey AND s.snoozedUntil IS NOT NULL AND s.dateMillis >= messages.dateMillis)
        ORDER BY dateMillis DESC LIMIT :limit
        """
    )
    abstract fun observeLatestInboxThreads(limit: Int): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT COUNT(*) FROM messages m
        WHERE m.isOutgoing = 0 AND m.needsReply = 1 AND m.followUpDismissed = 0
          AND m.folder NOT IN ('TRASH', 'SPAM') AND m.dateMillis > :since
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 1 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 0 GROUP BY threadKey)
          )
        """
    )
    abstract suspend fun countNeedsReplyNow(since: Long): Int

    @Query(
        """
        SELECT COUNT(*) FROM messages m
        WHERE m.isOutgoing = 1 AND m.followUpDismissed = 0
          AND m.dateMillis < :cutoff AND m.dateMillis > :since
          AND NOT EXISTS (
              SELECT 1 FROM messages r
              WHERE r.threadKey = m.threadKey AND r.isOutgoing = 0 AND r.dateMillis > m.dateMillis
          )
          AND m.id IN (
              SELECT id FROM (SELECT id, MAX(dateMillis) FROM messages WHERE isOutgoing = 1 GROUP BY threadKey)
          )
        """
    )
    abstract suspend fun countWaitingOnNow(cutoff: Long, since: Long): Int

    // ---------- auto-clean ----------

    @Query(
        """
        SELECT $LIGHT_COLUMNS FROM messages
        WHERE folder = 'INBOX' AND isOutgoing = 0 AND category != 'PRIMARY'
          AND snoozedUntil IS NULL AND pinned = 0 AND isStarred = 0
          AND dateMillis < :olderThan
        ORDER BY dateMillis ASC LIMIT 2000
        """
    )
    abstract suspend fun cleanCandidates(olderThan: Long): List<MessageEntity>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE msgKey IN (:keys)")
    abstract suspend fun getByKeys(keys: List<String>): List<MessageEntity>

    /** Full rows (with bodies) — for the few messages about to be notified. */
    @Query("SELECT * FROM messages WHERE msgKey IN (:keys)")
    abstract suspend fun getFullByKeys(keys: List<String>): List<MessageEntity>

    /** Every message in a conversation (no bodies), for whole-conversation actions. */
    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE threadKey = :threadKey")
    abstract suspend fun threadMembers(threadKey: String): List<MessageEntity>

    @Query("SELECT $LIGHT_COLUMNS FROM messages WHERE folder = 'INBOX' AND isOutgoing = 0 AND fromEmail = :email COLLATE NOCASE")
    abstract suspend fun inboxFromSender(email: String): List<MessageEntity>

    /** Bulk senders ranked by how much of their mail goes unopened. */
    @Query(
        """
        SELECT fromEmail, MAX(fromName) AS fromName, COUNT(*) AS total,
               SUM(CASE WHEN isRead = 0 THEN 1 ELSE 0 END) AS unread,
               MAX(CASE WHEN listUnsubscribe IS NOT NULL THEN msgKey END) AS unsubKey
        FROM messages
        WHERE isOutgoing = 0 AND category = 'NEWSLETTERS' AND dateMillis > :since AND fromEmail != ''
        GROUP BY fromEmail COLLATE NOCASE
        HAVING COUNT(*) >= 3 AND SUM(CASE WHEN isRead = 0 THEN 1 ELSE 0 END) * 2 >= COUNT(*)
        ORDER BY unread DESC, total DESC LIMIT 40
        """
    )
    abstract fun observeNeverOpenedSenders(since: Long): Flow<List<SenderStatRow>>

    // ---------- writes ----------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(m: MessageEntity): Long

    @Update
    abstract suspend fun update(m: MessageEntity)

    /**
     * Inserts or refreshes a message from the server while keeping purely local state
     * (snooze, pin, mute, user category overrides, dismissals). Returns true when new.
     */
    @Transaction
    open suspend fun upsertMerging(incoming: MessageEntity): Boolean {
        val e = getByKey(incoming.msgKey)
        if (e == null) {
            insert(incoming)
            return true
        }
        update(
            incoming.copy(
                id = e.id,
                category = if (e.categoryLocked) e.category else incoming.category,
                categoryLocked = e.categoryLocked,
                snoozedUntil = e.snoozedUntil,
                pinned = e.pinned || incoming.pinned,
                muted = e.muted || incoming.muted,
                labels = (e.labels.split(',') + incoming.labels.split(','))
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
                followUpDismissed = e.followUpDismissed,
                notified = e.notified || incoming.notified,
                bodyHtml = incoming.bodyHtml ?: e.bodyHtml,
                bodyText = incoming.bodyText.ifBlank { e.bodyText },
                calendar = incoming.calendar ?: e.calendar,
                // Snoozed mail stays hidden even if the server says it's in the inbox.
                folder = incoming.folder,
            )
        )
        return false
    }

    /** Writes only the fields sender rules can change (never touches bodies). */
    @Query(
        """
        UPDATE messages SET labels = :labels, folder = :folder, muted = :muted, isRead = :isRead,
            notified = :notified, needsReply = :needsReply, pinned = :pinned
        WHERE msgKey = :key
        """
    )
    abstract suspend fun applyRuleResult(
        key: String, labels: String, folder: String, muted: Boolean, isRead: Boolean,
        notified: Boolean, needsReply: Boolean, pinned: Boolean,
    )

    @Query("UPDATE messages SET isRead = :read WHERE msgKey = :key")
    abstract suspend fun setRead(key: String, read: Boolean)

    @Query("UPDATE messages SET isRead = :read WHERE accountId = :accountId AND remoteId = :remoteId")
    abstract suspend fun setReadByRemoteId(accountId: String, remoteId: String, read: Boolean)

    @Query("UPDATE messages SET folder = :folder WHERE msgKey = :key")
    abstract suspend fun setFolder(key: String, folder: String)

    @Query("UPDATE messages SET folder = :folder, remoteId = :remoteId WHERE msgKey = :key")
    abstract suspend fun setFolderAndRemote(key: String, folder: String, remoteId: String)

    @Query("UPDATE messages SET folder = 'ARCHIVE' WHERE accountId = :accountId AND remoteId IN (:remoteIds)")
    abstract suspend fun archiveByRemoteIds(accountId: String, remoteIds: List<String>)

    @Query("SELECT remoteId FROM messages WHERE accountId = :accountId AND remoteId IN (:remoteIds)")
    abstract suspend fun existingRemoteIds(accountId: String, remoteIds: List<String>): List<String>

    @Query("UPDATE messages SET folder = :folder WHERE accountId = :accountId AND remoteId = :remoteId AND (:onlyFrom IS NULL OR folder = :onlyFrom)")
    abstract suspend fun moveByRemoteId(accountId: String, remoteId: String, folder: String, onlyFrom: String?)

    @Query("SELECT toList, ccList FROM messages WHERE isOutgoing = 1 AND (toList LIKE :like OR ccList LIKE :like) ORDER BY dateMillis DESC LIMIT 300")
    abstract suspend fun sentRecipients(like: String): List<RecipientRow>

    @Query(
        """
        SELECT fromName, fromEmail, COUNT(*) AS n FROM messages
        WHERE isOutgoing = 0 AND isBulk = 0 AND listUnsubscribe IS NULL AND folder != 'SPAM'
          AND (fromEmail LIKE :like OR fromName LIKE :like)
        GROUP BY lower(fromEmail) ORDER BY n DESC LIMIT 30
        """
    )
    abstract suspend fun senders(like: String): List<SenderRow>

    @Query("SELECT msgKey, tracking FROM messages WHERE tracking IS NOT NULL")
    abstract suspend fun trackedRows(): List<KeyTracking>

    @Query("UPDATE messages SET tracking = :tracking WHERE msgKey = :key")
    abstract suspend fun setTracking(key: String, tracking: String?)

    @Query("UPDATE messages SET snoozedUntil = :until WHERE msgKey = :key")
    abstract suspend fun setSnooze(key: String, until: Long?)

    @Query("UPDATE messages SET pinned = :pinned WHERE msgKey = :key")
    abstract suspend fun setPinned(key: String, pinned: Boolean)

    @Query("UPDATE messages SET category = :category, categoryLocked = 1 WHERE msgKey = :key")
    abstract suspend fun setCategory(key: String, category: String)

    @Query("UPDATE messages SET followUpDismissed = 1 WHERE msgKey = :key")
    abstract suspend fun dismissFollowUp(key: String)

    @Query("UPDATE messages SET notified = 1 WHERE msgKey IN (:keys)")
    abstract suspend fun markNotified(keys: List<String>)

    @Query("DELETE FROM messages WHERE accountId = :accountId AND remoteId IN (:remoteIds)")
    abstract suspend fun deleteByRemoteIds(accountId: String, remoteIds: List<String>)

    @Query("DELETE FROM messages WHERE accountId = :accountId")
    abstract suspend fun deleteAccount(accountId: String)
}

@Dao
abstract class AttachmentDao {
    @Query("SELECT a.* FROM attachments a JOIN messages m ON a.messageKey = m.msgKey WHERE m.threadKey = :threadKey")
    abstract fun observeForThread(threadKey: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE id = :id")
    abstract suspend fun get(id: Long): AttachmentEntity?

    @Query("SELECT COUNT(*) FROM attachments WHERE messageKey = :messageKey")
    abstract suspend fun countFor(messageKey: String): Int

    @Insert
    abstract suspend fun insertAll(list: List<AttachmentEntity>)

    @Query("UPDATE attachments SET localPath = :path WHERE id = :id")
    abstract suspend fun setLocalPath(id: Long, path: String)

    @Query("DELETE FROM attachments WHERE messageKey LIKE :accountPrefix || '%'")
    abstract suspend fun deleteForAccount(accountPrefix: String)

    @Transaction
    open suspend fun insertIfMissing(messageKey: String, list: List<AttachmentEntity>) {
        if (list.isNotEmpty() && countFor(messageKey) == 0) insertAll(list)
    }
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY sortOrder")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY sortOrder")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: String): AccountEntity?

    @Upsert
    suspend fun upsert(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE accounts SET needsReauth = :needs, lastError = :error WHERE id = :id")
    suspend fun setStatus(id: String, needs: Boolean, error: String?)

    /** Written by the regular sync; never touches older-mail progress (the background job owns that). */
    @Query(
        """
        UPDATE accounts SET gmailHistoryId = :historyId, yahooInboxLastUid = :inLast, yahooInboxValidity = :inValidity,
            yahooSentLastUid = :sentLast, yahooSentValidity = :sentValidity, lastSyncMillis = :syncedAt,
            needsReauth = 0, lastError = NULL
        WHERE id = :id
        """
    )
    suspend fun updateSyncState(
        id: String, historyId: String?, inLast: Long, inValidity: Long, sentLast: Long, sentValidity: Long, syncedAt: Long,
    )

    @Query(
        """
        UPDATE accounts SET gmailBackfillToken = :token, yahooInboxLowUid = :lowUid, backfillCount = :count, backfillDone = :done
        WHERE id = :id
        """
    )
    suspend fun updateBackfill(id: String, token: String?, lowUid: Long, count: Int, done: Boolean)
}

@Dao
interface RuleDao {
    @Query("SELECT * FROM rules ORDER BY id")
    fun observeAll(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules WHERE enabled = 1")
    suspend fun enabled(): List<RuleEntity>

    @Upsert
    suspend fun upsert(rule: RuleEntity)

    @Query("DELETE FROM rules WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface PendingActionDao {
    @Query("SELECT * FROM pending_actions ORDER BY id")
    suspend fun all(): List<PendingActionEntity>

    @Query("SELECT COUNT(*) FROM pending_actions")
    fun observeCount(): Flow<Int>

    @Insert
    suspend fun insert(a: PendingActionEntity): Long

    @Query("DELETE FROM pending_actions WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE pending_actions SET attempts = attempts + 1 WHERE id = :id")
    suspend fun bump(id: Long)

    /** A newer action on the same message supersedes older ones (e.g. read then unread). */
    @Query("DELETE FROM pending_actions WHERE msgKey = :msgKey AND action IN (:actions)")
    suspend fun deleteFor(msgKey: String, actions: List<String>)

    @Query("DELETE FROM pending_actions WHERE accountId = :accountId")
    suspend fun deleteAccount(accountId: String)
}
