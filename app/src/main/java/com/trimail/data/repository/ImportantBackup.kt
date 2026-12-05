package com.trimail.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.trimail.data.local.TriMailDatabase
import com.trimail.domain.backup.ImportantBackupCodec
import com.trimail.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ImportantBackup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: TriMailDatabase,
    private val stateLock: MailStateLock,
    private val settings: SettingsRepository,
) {
    data class Exported(val count: Int, val skipped: Int)
    data class Restored(val applied: Int, val alreadyMarked: Int, val unmatched: Int)

    class CleanupEnabled : IllegalStateException()
    class TooManyMarkers : IllegalStateException()

    // Keep account identity plus the queried IDs below SQLite's binding limit.
    private val batchSize = 400

    suspend fun export(uri: Uri, password: CharArray): Exported = withContext(Dispatchers.IO) {
        val (markers, skipped) = stateLock.mutex.withLock {
            db.withTransaction {
                val accounts = db.accountDao().getAll().associateBy { it.id }
                val rows = db.messageDao().importantBackupRows(ImportantBackupCodec.MAX_MARKERS + 1)
                if (rows.size > ImportantBackupCodec.MAX_MARKERS) throw TooManyMarkers()
                val identified = rows.mapNotNull { row ->
                    val account = accounts[row.accountId] ?: return@mapNotNull null
                    ImportantBackupCodec.marker(account.type, account.email, row.remoteId, row.messageIdHeader, row.dateMillis)
                }.distinct()
                identified to (rows.size - identified.size)
            }
        }
        val data = ImportantBackupCodec.encode(markers, password)
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
        Exported(markers.size, skipped)
    }

    suspend fun restore(uri: Uri, password: CharArray): Restored = withContext(Dispatchers.IO) {
        val markers = checkNotNull(context.contentResolver.openInputStream(uri)).use {
            ImportantBackupCodec.decode(it, password)
        }
        stateLock.mutex.withLock {
            if (settings.current().autoClean.enabled) throw CleanupEnabled()
            db.withTransaction {
                val accounts = db.accountDao().getAll().groupBy { it.type to it.email.trim().lowercase(Locale.ROOT) }
                val messages = db.messageDao()
                val matched = markers.groupBy { it.provider to it.account }.flatMap { (scope, entries) ->
                    val account = accounts[scope]?.singleOrNull() ?: return@flatMap emptyList()
                    val hits = entries.map { it.identifier }.distinct().chunked(batchSize).flatMap { ids ->
                        when (scope.first) {
                            "GMAIL" -> messages.backupGmailMatches(account.id, ids)
                            "YAHOO" -> messages.backupYahooMatches(account.id, ids)
                            else -> emptyList()
                        }
                    }.groupBy { row ->
                        ImportantBackupCodec.marker(account.type, account.email, row.remoteId, row.messageIdHeader, row.dateMillis)
                    }
                    // Multiple current rows sharing this identity are ambiguous. Don't mark any.
                    entries.mapNotNull { hits[it]?.singleOrNull()?.msgKey }
                }
                val applied = matched.distinct().chunked(batchSize).sumOf { messages.restoreImportant(it) }
                Restored(applied, matched.size - applied, markers.size - matched.size)
            }
        }
    }
}
