package com.trimail.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.trimail.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only on a clean test app/emulator; never connects to a mail account. */
@RunWith(AndroidJUnit4::class)
class UpgradeDeviceTest {
    @Test fun roomOpensAndValidatesV3UpgradeWithoutLosingCache() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val name = "upgrade-test.db"
        ctx.deleteDatabase(name)
        try {
            val exported = instrumentation.context.assets
                .open("com.trimail.data.local.TriMailDatabase/4.json").bufferedReader().use { it.readText() }
            val entities = JSONObject(exported).getJSONObject("database").getJSONArray("entities")
            val file = ctx.getDatabasePath(name)
            file.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(file, null).use { prior ->
                // v3 has exactly the same entities/indexes except v4's additive fields/table.
                for (i in 0 until entities.length()) {
                    val e = entities.getJSONObject(i)
                    val table = e.getString("tableName")
                    if (table == "clean_history") continue
                    var sql = e.getString("createSql").replace("\${TABLE_NAME}", table)
                    if (table == "messages") sql = sql.replace(", `replyTo` TEXT", "")
                    if (table == "pending_actions") sql = sql.replace(", `expectedRemoteId` TEXT", "").replace(", `cleanup` TEXT", "")
                    prior.execSQL(sql)
                    val indices = e.getJSONArray("indices")
                    for (j in 0 until indices.length()) prior.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
                for (i in 0 until entities.length()) {
                    val triggers = entities.getJSONObject(i).optJSONArray("contentSyncTriggers") ?: continue
                    for (j in 0 until triggers.length()) prior.execSQL(triggers.getString(j))
                }
                val values = ContentValues()
                prior.rawQuery("PRAGMA table_info(messages)", null).use { rows ->
                    while (rows.moveToNext()) {
                        val column = rows.getString(1)
                        if (column == "id" || rows.getInt(3) == 0) continue
                        if (rows.getString(2) == "INTEGER") values.put(column, 0) else values.put(column, "")
                    }
                }
                values.put("msgKey", "old-message")
                values.put("accountId", "test-account")
                values.put("remoteId", "old-remote")
                values.put("subject", "Preserve my email")
                values.put("bodyText", "Cached body")
                values.put("folder", "INBOX")
                prior.insertOrThrow("messages", null, values)
                prior.execSQL("INSERT INTO pending_actions(accountId,msgKey,action,createdAt,attempts) VALUES ('test-account','old-message','TRASH',1,2)")
                prior.version = 3
            }
            val db = Room.databaseBuilder(ctx, TriMailDatabase::class.java, name)
                .addMigrations(*TriMailDatabase.ALL_MIGRATIONS).build()
            try {
                runBlocking {
                    val message = db.messageDao().getByKey("old-message")!!
                    assertEquals("Preserve my email", message.subject)
                    assertEquals("Cached body", message.bodyText)
                    assertEquals(null, message.replyTo)
                    assertFalse(message.important)
                    val dao = db.messageDao()
                    dao.setImportant(message.msgKey, true)
                    // A refresh from either provider may carry only fresh remote state.
                    dao.upsertMerging(message.copy(subject = "Refreshed mail"))
                    assertEquals("Refreshed mail", dao.getByKey(message.msgKey)!!.subject)
                    assertEquals(true, dao.getByKey(message.msgKey)!!.important)
                    assertEquals(listOf(message.msgKey), dao.observeImportant("test-account").first().map { it.msgKey })
                    assertEquals(1, dao.countImportant().first())
                    dao.setImportant(message.msgKey, false)
                    dao.upsertMerging(message.copy(subject = "Refreshed again", important = true))
                    assertFalse(dao.getByKey(message.msgKey)!!.important)
                    assertEquals(0, dao.countImportant().first())
                    val action = db.pendingActionDao().all().single()
                    assertEquals("TRASH", action.action)
                    assertEquals(2, action.attempts)
                    assertEquals(null, action.expectedRemoteId)
                }
            } finally { db.close() }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun mainActivityStartsWithoutAccounts() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> assertFalse(activity.isFinishing) }
        }
    }
}
