package com.trimail.data.repository

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.io.File
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.TriMailDatabase
import com.trimail.data.local.toDomain
import com.trimail.data.local.toEntity
import com.trimail.data.prefs.SecureStore
import com.trimail.data.remote.yahoo.YahooImapProvider
import com.trimail.domain.model.AccountType
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.SenderRule
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.RulesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccountRepositoryImpl @Inject constructor(
    private val db: TriMailDatabase,
    private val secure: SecureStore,
    private val yahoo: YahooImapProvider,
    private val stateLock: MailStateLock,
    @ApplicationContext private val context: Context,
) : AccountRepository {

    private val dao = db.accountDao()

    override fun observeAccounts(): Flow<List<MailAccount>> = dao.observeAll().map { l -> l.map { it.toDomain() } }
    override suspend fun getAccounts(): List<MailAccount> = dao.getAll().map { it.toDomain() }

    /** Default palette slots: 0 = Gmail 1 (blue), 1 = Gmail 2 (red), 2 = Yahoo (purple). */
    private suspend fun nextSlot(type: AccountType): Pair<String, Int> {
        val all = dao.getAll()
        return if (type == AccountType.GMAIL) {
            val n = generateSequence(1) { it + 1 }.first { n -> all.none { it.label == "Gmail $n" } }
            "Gmail $n" to if (n == 1) 0 else if (n == 2) 1 else 3 + n
        } else {
            val n = generateSequence(0) { it + 1 }.first { n -> all.none { it.label == (if (n == 0) "Yahoo" else "Yahoo ${n + 1}") } }
            (if (n == 0) "Yahoo" else "Yahoo ${n + 1}") to if (n == 0) 2 else 4 + n
        }
    }

    override suspend fun addGmail(email: String, displayName: String): MailAccount = stateLock.mutex.withLock {
        dao.getAll().firstOrNull { it.type == AccountType.GMAIL.name && it.email.equals(email, true) }?.let {
            dao.setStatus(it.id, false, null)
            return@withLock it.copy(needsReauth = false, lastError = null).toDomain()
        }
        val (label, color) = nextSlot(AccountType.GMAIL)
        val e = AccountEntity(
            id = UUID.randomUUID().toString().take(8), type = AccountType.GMAIL.name, email = email,
            displayName = displayName, label = label, colorIndex = color, sortOrder = dao.getAll().size,
        )
        dao.upsert(e)
        e.toDomain()
    }

    override suspend fun testYahoo(email: String, appPassword: String) {
        yahoo.test(email.trim(), appPassword.replace(" ", ""))
    }

    override suspend fun addYahoo(email: String, appPassword: String, displayName: String): MailAccount = stateLock.mutex.withLock {
        val pw = appPassword.replace(" ", "")
        testYahoo(email, pw)
        val existing = dao.getAll().firstOrNull { it.type == AccountType.YAHOO.name && it.email.equals(email.trim(), true) }
        val e = existing?.copy(needsReauth = false, lastError = null) ?: run {
            val (label, color) = nextSlot(AccountType.YAHOO)
            AccountEntity(
                id = UUID.randomUUID().toString().take(8), type = AccountType.YAHOO.name, email = email.trim(),
                displayName = displayName, label = label, colorIndex = color, sortOrder = dao.getAll().size,
            )
        }
        secure.putPassword(e.id, pw)
        dao.upsert(e)
        e.toDomain()
    }

    override suspend fun remove(accountId: String) = stateLock.mutex.withLock {
        val paths = db.attachmentDao().pathsForAccount("$accountId:")
        db.withTransaction {
            db.messageDao().deleteAccount(accountId)
            db.pendingActionDao().deleteAccount(accountId)
            db.cleanHistoryDao().deleteAccount(accountId)
            db.attachmentDao().deleteForAccount("$accountId:")
            dao.delete(accountId)
        }
        secure.remove(accountId)
        withContext(Dispatchers.IO) {
            val root = File(context.cacheDir, "attachments").canonicalFile
            paths.forEach { path ->
                runCatching { File(path).canonicalFile.takeIf { it.parentFile == root }?.delete() }
            }
        }
        Unit
    }

    override suspend fun rename(accountId: String, label: String) = stateLock.mutex.withLock {
        dao.get(accountId)?.let { dao.upsert(it.copy(label = label.trim().ifBlank { it.label })) }
        Unit
    }

    override suspend fun setColor(accountId: String, colorIndex: Int) = stateLock.mutex.withLock {
        dao.get(accountId)?.let { dao.upsert(it.copy(colorIndex = colorIndex)) }
        Unit
    }
}

@Singleton
class RulesRepositoryImpl @Inject constructor(db: TriMailDatabase) : RulesRepository {
    private val dao = db.ruleDao()
    override fun observeRules(): Flow<List<SenderRule>> = dao.observeAll().map { l -> l.map { it.toDomain() } }
    override suspend fun save(rule: SenderRule) = dao.upsert(rule.toEntity())
    override suspend fun delete(id: Long) = dao.delete(id)
}
