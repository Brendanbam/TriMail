package com.trimail.data.remote.gmail

import com.trimail.data.remote.FolderMove
import com.trimail.domain.model.Folder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class GmailSyncPolicyTest {
    private fun history(vararg records: String) = GmailHistoryChanges().apply {
        records.forEach { applyRecord(Json.parseToJsonElement(it).jsonObject) }
    }

    @Test fun recoveryRechecksCachedIdsOutsideRecentFolderWindows() {
        assertEquals(listOf("new", "cached", "older"), fullSyncIds(listOf("new", "cached"), listOf("cached", "older")))
    }

    @Test fun specialFoldersTakePrecedenceRegardlessOfLabelOrder() {
        assertEquals(Folder.TRASH, gmailFolder(setOf("SENT", "INBOX", "SPAM", "TRASH")))
        assertEquals(Folder.SPAM, gmailFolder(setOf("INBOX", "SPAM")))
        assertEquals(Folder.SENT, gmailFolder(setOf("STARRED", "SENT")))
        assertEquals(Folder.ARCHIVE, gmailFolder(setOf("STARRED")))
        assertEquals(null, gmailFolder(setOf("DRAFT", "INBOX")))
    }

    @Test fun trashAdditionWithInboxRemovalUsesAuthoritativeSnapshot() {
        val plan = history("""{
            "labelsAdded":[{"message":{"id":"a","labelIds":["TRASH","UNREAD","STARRED"]},"labelIds":["TRASH"]}],
            "labelsRemoved":[{"message":{"id":"a","labelIds":["STARRED","TRASH","UNREAD"]},"labelIds":["INBOX"]}]
        }""").plan(setOf("a"))
        assertEquals(mapOf("a" to FolderMove.TO_TRASH), plan.folderMoves)
        assertEquals(mapOf("a" to false), plan.readStates)
        assertEquals(mapOf("a" to true), plan.starStates)
        assertTrue(plan.labelRefreshIds.isEmpty())
    }

    @Test fun archiveFromInboxRetainsSentLabel() {
        val plan = history("""{
            "labelsRemoved":[{"message":{"id":"a","labelIds":["SENT"]},"labelIds":["INBOX"]}]
        }""").plan(setOf("a"))
        assertEquals(mapOf("a" to FolderMove.TO_SENT), plan.folderMoves)
    }

    @Test fun latestFlagDeltaWinsAcrossHistoryRecords() {
        val plan = history(
            """{"labelsAdded":[{"message":{"id":"a"},"labelIds":["UNREAD","STARRED"]}]}""",
            """{"labelsRemoved":[{"message":{"id":"a"},"labelIds":["UNREAD","STARRED"]}]}"""
        ).plan(setOf("a"))
        assertEquals(mapOf("a" to true), plan.readStates)
        assertEquals(mapOf("a" to false), plan.starStates)
    }

    @Test fun ambiguousSameRecordLabelConflictRequiresAuthoritativeRefresh() {
        val plan = history("""{
            "labelsAdded":[{"message":{"id":"a"},"labelIds":["UNREAD","SPAM"]}],
            "labelsRemoved":[{"message":{"id":"a"},"labelIds":["UNREAD","INBOX"]}]
        }""").plan(setOf("a"))
        assertEquals(listOf("a"), plan.labelRefreshIds)
        assertTrue(plan.readStates.isEmpty())
        assertTrue(plan.folderMoves.isEmpty())
    }

    @Test fun restoringSpamWithoutLabelSnapshotRefreshesKnownMessage() {
        val plan = history("""{
            "labelsRemoved":[{"message":{"id":"a"},"labelIds":["SPAM"]}]
        }""").plan(setOf("a"))
        assertEquals(listOf("a"), plan.labelRefreshIds)
    }

    @Test fun newlySentKnownIdStillDownloadsServerAttachmentMetadata() {
        val plan = history("""{
            "messagesAdded":[{"message":{"id":"sent","labelIds":["SENT"]}}]
        }""").plan(setOf("sent"))
        assertEquals(listOf("sent"), plan.downloadIds)
    }

    @Test fun unknownSpamArrivesButUnknownFlagChangesDoNotDownloadOldMessages() {
        val plan = history("""{
            "labelsAdded":[{"message":{"id":"spam"},"labelIds":["SPAM"]},{"message":{"id":"older"},"labelIds":["STARRED"]}]
        }""").plan(emptySet())
        assertEquals(listOf("spam"), plan.downloadIds)
        assertTrue(plan.labelRefreshIds.isEmpty())
        assertTrue(plan.starStates.isEmpty())
    }

    @Test fun permanentDeletionWinsOverAnyFolderOrFlagChange() {
        val plan = history(
            """{"labelsAdded":[{"message":{"id":"a"},"labelIds":["INBOX","STARRED"]}]}""",
            """{"messagesDeleted":[{"message":{"id":"a"}}],"labelsRemoved":[{"message":{"id":"a"},"labelIds":["TRASH"]}]}"""
        ).plan(setOf("a"))
        assertEquals(setOf("a"), plan.deletedIds)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.labelRefreshIds.isEmpty())
        assertTrue(plan.starStates.isEmpty())
    }

    @Test fun externalLargeTextBodyUsesAttachmentContentInsteadOfEmptyString() = runBlocking {
        val body = Json.parseToJsonElement("""{"size":5,"data":"","attachmentId":"large"}""").jsonObject
        val bytes = gmailPartBytes(body) { id ->
            assertEquals("large", id)
            Json.parseToJsonElement("""{"size":5,"data":"SGVsbG8"}""").jsonObject
        }
        assertArrayEquals("Hello".toByteArray(), bytes)
    }

    @Test fun quotaInterruptedBatchOnlyConfirmsCheckedMissingIds() = runBlocking {
        val batch = fetchGmailBatch(listOf("5", "4", "3", "2", "1")) { id ->
            when (id) {
                "5" -> null
                "1" -> throw GmailHttpException(429, "quota")
                else -> "mail:$id"
            }
        }
        assertFalse(batch.complete)
        assertEquals(setOf("5"), batch.confirmedMissing)
        assertEquals(listOf("mail:4", "mail:3", "mail:2"), batch.kept)
        assertEquals("old-cursor", batch.cursor("old-cursor", "new-cursor"))
    }

    @Test fun attachmentReadFailureIsNotAnExplicitlyMissingMessage() = runBlocking {
        try {
            fetchGmailBatch<String>(listOf("1")) { throw GmailHttpException(404, "attachment unavailable") }
            fail("A MIME attachment error must abort the batch without deleting the message")
        } catch (e: GmailHttpException) {
            assertEquals(404, e.code)
        }
    }

    @Test fun malformedExternalBodyDoesNotSilentlyBecomeEmpty() = runBlocking {
        val body = Json.parseToJsonElement("""{"attachmentId":"large","size":5}""").jsonObject
        try {
            gmailPartBytes(body) { Json.parseToJsonElement("""{"size":5,"data":""}""").jsonObject }
            fail("Missing external bytes must not be interpreted as a complete body")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("no MIME part data"))
        }
    }

    @Test fun archiveSupersedesFailedRestoreWithoutLeavingTrashOrSpam() = runBlocking {
        var labels = setOf("TRASH", "SPAM", "UNREAD", "STARRED", "Label_123")
        val calls = mutableListOf<String>()
        applyGmailFolderIntent(labels, Folder.ARCHIVE,
            untrash = {
                calls += "untrash"
                // Gmail may restore the message to INBOX when untrashing.
                labels = labels - "TRASH" + "INBOX"
            },
            modify = { add, remove ->
                calls += "modify"
                labels = (labels + add) - remove.toSet()
            },
        )
        assertEquals(listOf("untrash", "modify"), calls)
        assertEquals(setOf("UNREAD", "STARRED", "Label_123"), labels)
        assertEquals(Folder.ARCHIVE, gmailFolder(labels))
    }

    @Test fun spamSupersedesFailedRestoreFromTrashAndPreservesOtherLabels() = runBlocking {
        var labels = setOf("TRASH", "SENT", "STARRED")
        applyGmailFolderIntent(labels, Folder.SPAM,
            untrash = { labels = labels - "TRASH" + "INBOX" },
            modify = { add, remove -> labels = (labels + add) - remove.toSet() },
        )
        assertEquals(setOf("SPAM", "SENT", "STARRED"), labels)
        assertEquals(Folder.SPAM, gmailFolder(labels))
    }

    @Test fun restoreFromSpamDoesNotUntrashAndConvergesToInbox() = runBlocking {
        var labels = setOf("SPAM", "UNREAD", "Label_123")
        applyGmailFolderIntent(labels, Folder.INBOX,
            untrash = { fail("A spam message must not be untrashed") },
            modify = { add, remove -> labels = (labels + add) - remove.toSet() },
        )
        assertEquals(setOf("INBOX", "UNREAD", "Label_123"), labels)
    }

    @Test fun archiveRetryAfterUntrashSucceededAndModifyFailedIsIdempotent() = runBlocking {
        var labels = setOf("TRASH", "STARRED")
        try {
            applyGmailFolderIntent(labels, Folder.ARCHIVE,
                untrash = { labels = labels - "TRASH" + "INBOX" },
                modify = { _, _ -> throw IOException("network failed") },
            )
            fail("The failed archive must remain queued")
        } catch (_: IOException) {
            assertEquals(setOf("STARRED", "INBOX"), labels)
        }
        applyGmailFolderIntent(labels, Folder.ARCHIVE,
            untrash = { fail("A retried archive must not untrash again") },
            modify = { add, remove -> labels = (labels + add) - remove.toSet() },
        )
        assertEquals(setOf("STARRED"), labels)
    }

    @Test fun archiveNeverClearsGmailSentOrReadAndStarLabels() = runBlocking {
        var labels = setOf("INBOX", "SENT", "UNREAD", "STARRED")
        applyGmailFolderIntent(labels, Folder.ARCHIVE,
            untrash = { fail("An inbox message must not be untrashed") },
            modify = { add, remove -> labels = (labels + add) - remove.toSet() },
        )
        assertEquals(setOf("SENT", "UNREAD", "STARRED"), labels)
        assertEquals(Folder.SENT, gmailFolder(labels))
    }

    @Test fun cleanupFailsClosedWhenLabelsChangedOnServer() {
        assertTrue(gmailCleanupAllowed(setOf("INBOX"), requireRead = true))
        assertTrue(gmailCleanupAllowed(setOf("INBOX", "UNREAD"), requireRead = false))
        assertFalse(gmailCleanupAllowed(setOf("INBOX", "UNREAD"), requireRead = true))
        assertFalse(gmailCleanupAllowed(setOf("INBOX", "STARRED"), requireRead = false))
        assertFalse(gmailCleanupAllowed(setOf("INBOX", "TRASH"), requireRead = false))
        assertFalse(gmailCleanupAllowed(setOf("INBOX", "SPAM"), requireRead = false))
        assertFalse(gmailCleanupAllowed(setOf("SENT"), requireRead = false))
        assertFalse(gmailCleanupAllowed(setOf("INBOX", "DRAFT"), requireRead = false))
    }

    @Test fun gmailSendClientDoesNotAutomaticallyRetryLostConnectionsOrRedirects() {
        val defaultClient = OkHttpClient.Builder().retryOnConnectionFailure(true).followRedirects(true).build()
        val sendClient = gmailSendClient(defaultClient)
        assertFalse(sendClient.retryOnConnectionFailure)
        assertFalse(sendClient.followRedirects)
        assertFalse(sendClient.followSslRedirects)
        assertTrue(gmailOneShotBody("message".toRequestBody()).isOneShot())
        assertTrue(defaultClient.retryOnConnectionFailure)
    }

    @Test fun inlineAttachmentHasDownloadablePartReference() {
        val payload = Json.parseToJsonElement("""{
            "partId":"","mimeType":"multipart/mixed","parts":[
                {"partId":"0","mimeType":"text/plain","body":{"data":"SGk","size":2}},
                {"partId":"1","mimeType":"application/pdf","filename":"doc.pdf","body":{"data":"YQ","size":1}}
            ]
        }""").jsonObject
        val part = requireNotNull(findGmailPart(payload, "1"))
        val reference = gmailAttachmentReference(part)
        assertEquals("mime-part:1", reference)
        assertEquals("1", gmailInlinePartId(requireNotNull(reference)))
        val attachments = gmailAttachments(payload)
        assertEquals(1, attachments.size)
        assertEquals("doc.pdf", attachments.single().filename)
        assertEquals(1L, attachments.single().size)
        assertEquals("mime-part:1", attachments.single().remotePartId)
    }
}
