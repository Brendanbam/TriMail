package com.trimail.ui

import android.Manifest
import android.graphics.Bitmap
import android.content.ContentValues
import android.provider.MediaStore
import android.os.Environment
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.trimail.MainActivity
import com.trimail.data.local.AccountEntity
import com.trimail.data.local.MessageEntity
import com.trimail.data.local.TriMailDatabase
import com.trimail.data.prefs.SettingsRepositoryImpl
import com.trimail.data.repository.ImportantBackup
import com.trimail.data.repository.MailStateLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.io.File
import org.junit.Assert.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic, disconnected accounts only. Never contacts a mail provider. */
@RunWith(AndroidJUnit4::class)
class MailboxUiDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    private fun findNode(root: AccessibilityNodeInfo?, label: String, exact: Boolean = false): AccessibilityNodeInfo? {
        root ?: return null
        fun matches(text: CharSequence?) = text?.toString()?.let { if (exact) it == label else it.contains(label, ignoreCase = true) } == true
        if (matches(root.text) || matches(root.contentDescription)) return root
        for (i in 0 until root.childCount) findNode(root.getChild(i), label, exact)?.let { return it }
        return null
    }

    private fun waitFor(label: String, exact: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            findNode(automation.rootInActiveWindow, label, exact)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Missing UI element: $label")
    }

    private fun activate(label: String, long: Boolean = false, exact: Boolean = false) {
        var node: AccessibilityNodeInfo? = waitFor(label, exact)
        while (node != null) {
            if (if (long) node.isLongClickable else node.isClickable) {
                assertTrue(node.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            node = node.parent
        }
        error("Element is not actionable: $label")
    }

    private fun screenshot(name: String) {
        val image = checkNotNull(automation.takeScreenshot()) { "Could not capture UI screenshot" }
        val ctx = instrumentation.targetContext
        // Public Downloads on this disposable API 35 emulator survives the runner uninstall.
        // These images contain only synthetic account/message fixtures.
        check(Build.VERSION.SDK_INT >= 29)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TriMailUiAudit/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(ctx.contentResolver.openOutputStream(uri)).use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } finally {
            image.recycle()
        }
    }

    private fun sample(id: String, title: String) = MessageEntity(
        msgKey = "ui-$id", accountId = id, remoteId = "sample-$id", remoteThreadId = null,
        threadKey = "thread-$id", folder = "INBOX", fromName = "Example sender",
        fromEmail = "sender@example.invalid", toList = "", ccList = "", subject = title,
        snippet = "A fictional message for the layout test.", bodyText = "Nothing will be sent.",
        bodyHtml = null, dateMillis = System.currentTimeMillis(), isRead = true, isStarred = false,
        isOutgoing = false, hasAttachments = false, attachmentNames = "", category = "PRIMARY",
        needsReply = false, isBulk = false, listUnsubscribe = null, listUnsubscribePost = null,
        messageIdHeader = null, inReplyTo = null, referencesHeader = null, notified = true,
    )

    @Test fun encryptedRestoreIsAccountScopedAndProtectsMailFromCleanup() = runBlocking {
        val ctx = instrumentation.targetContext
        val isolated = Room.inMemoryDatabaseBuilder(ctx, TriMailDatabase::class.java).build()
        val dataDir = kotlin.io.path.createTempDirectory(ctx.cacheDir.toPath(), "important-backup").toFile()
        val scope = CoroutineScope(Dispatchers.IO)
        val lock = MailStateLock()
        val settings = SettingsRepositoryImpl(PreferenceDataStoreFactory.create(scope = scope) {
            File(dataDir, "test.preferences_pb")
        }, lock)
        val backup = ImportantBackup(ctx, isolated, lock, settings)
        val file = Uri.fromFile(File(dataDir, "export.triimportant"))
        val pass = "a reusable test password".toCharArray()
        val wrongPass = "a different test password".toCharArray()
        try {
            val accounts = isolated.accountDao()
            val messages = isolated.messageDao()
            val senderA = AccountEntity("original", "GMAIL", "work@example.invalid", "", "", 0, 0)
            val senderB = senderA.copy(id = "other", email = "personal@example.invalid")
            val synced = sample(senderA.id, "Mark this promotion").copy(
                remoteId = "ab12345678", dateMillis = 1, category = "PROMOS", important = true,
            )
            accounts.upsert(senderA)
            messages.insert(synced)
            assertEquals(ImportantBackup.Exported(1, 0), backup.export(file, pass))

            // Simulate a fresh device: account UUID and local row key differ.
            messages.deleteAccount(senderA.id)
            accounts.delete(senderA.id)
            accounts.upsert(senderA.copy(id = "new-device"))
            accounts.upsert(senderB)
            messages.insert(synced.copy(msgKey = "found", accountId = "new-device", important = false))
            messages.insert(synced.copy(msgKey = "unrelated", accountId = "other", important = false))
            assertTrue(messages.cleanCandidates(10).any { it.msgKey == "found" })
            assertTrue(runCatching { backup.restore(file, wrongPass) }.isFailure)
            assertEquals(false, messages.getByKey("found")?.important)

            settings.setAutoClean(settings.current().autoClean.copy(enabled = true))
            assertTrue(runCatching { backup.restore(file, pass) }.exceptionOrNull() is ImportantBackup.CleanupEnabled)
            assertEquals(false, messages.getByKey("found")?.important)
            settings.setAutoClean(settings.current().autoClean.copy(enabled = false))

            assertEquals(ImportantBackup.Restored(1, 0, 0), backup.restore(file, pass))
            assertEquals(true, messages.getByKey("found")?.important)
            assertEquals(false, messages.getByKey("unrelated")?.important)
            assertTrue(messages.cleanCandidates(10).none { it.msgKey == "found" })
            assertEquals(ImportantBackup.Restored(0, 1, 0), backup.restore(file, pass))
        } finally {
            pass.fill('\u0000')
            wrongPass.fill('\u0000')
            scope.cancel()
            isolated.close()
            dataDir.deleteRecursively()
        }
        Unit
    }

    @Test fun inboxControlsAndAccountScopedSelectionAreReachable() {
        val ctx = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val db = Room.databaseBuilder(ctx, TriMailDatabase::class.java, "trimail.db")
            .addMigrations(*TriMailDatabase.ALL_MIGRATIONS).build()
        val ids = listOf("ui-personal", "ui-work")
        try {
            runBlocking {
                ids.forEachIndexed { i, id ->
                    db.accountDao().upsert(AccountEntity(id, "GMAIL", "$id@example.invalid", id,
                        if (i == 0) "Personal" else "Work", i, i, needsReauth = true, backfillDone = true))
                    db.messageDao().insert(sample(id, if (i == 0) "Personal layout sample" else "Work layout sample"))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitFor("Search cached mail")
                waitFor("Work layout sample")
                waitFor("Compose")
                screenshot("inbox")
                activate("Work", exact = true)
                waitFor("ui-work@example.invalid")
                waitFor("Work layout sample")
                activate("Work layout sample", long = true)
                waitFor("1 selected")
                activate("Selection actions")
                activate("Select all in this view")
                automation.waitForIdle(250, 5_000)
                waitFor("1 selected")
                screenshot("selection")
                activate("Cancel selection")
                waitFor("Search cached mail")
                activate("Mark as important", exact = true)
                waitFor("Remove important flag", exact = true)
                activate("Important")
                waitFor("Work layout sample")
                assertTrue(findNode(automation.rootInActiveWindow, "Personal layout sample") == null)
                activate("Remove important flag", exact = true)
                waitFor("No important email")
                assertTrue(runBlocking { db.messageDao().getByKey("ui-ui-work")?.important == false })

            }
        } finally {
            runBlocking { ids.forEach { id -> db.messageDao().deleteAccount(id); db.accountDao().delete(id) } }
            db.close()
        }
    }
}
