package com.trimail.ui.compose

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID

class LocalDraftTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun draftAndAttachmentSurviveReopeningStore() {
        val root = temp.newFolder()
        val store = LocalDraftStore(root)
        val draft = LocalDraft(id = UUID.randomUUID().toString(), fromId = "account-a", to = "A <a@example.com>",
            cc = "c@example.com", bcc = "b@example.com", subject = "Subject", body = "**body**",
            replyKey = "origin", isForward = true, quotedText = "> text", quotedHtml = "<b>text</b>",
            includeQuote = false, showCc = true, deliveryUncertain = true)
        val attachment = store.importFile(draft.id, "test.txt", "text/plain", 10) {
            ByteArrayInputStream("hello".toByteArray())
        }
        val saved = draft.copy(files = listOf(attachment))
        store.save(saved)

        val reopened = LocalDraftStore(root)
        assertEquals(saved, reopened.list().drafts.single())
        assertArrayEquals("hello".toByteArray(), reopened.readFile(saved.id, attachment, 10))
        reopened.delete(saved.id)
        assertTrue(reopened.list().drafts.isEmpty())
    }

    @Test fun oversizedStreamIsRejectedWithoutLeavingAFile() {
        val root = temp.newFolder()
        val store = LocalDraftStore(root)
        val id = UUID.randomUUID().toString()
        assertThrows(IOException::class.java) {
            store.importFile(id, "big.dat", "application/octet-stream", 4) {
                ByteArrayInputStream(ByteArray(5))
            }
        }
        assertTrue(root.walkTopDown().none { it.isFile })
    }

    @Test fun unreadableAttachmentNeverBecomesAnEmptyFile() {
        val store = LocalDraftStore(temp.newFolder())
        val draft = LocalDraft(id = UUID.randomUUID().toString())
        val attachment = LocalAttachment(id = UUID.randomUUID().toString(), name = "gone.txt", mime = "text/plain", size = 5)
        assertThrows(IOException::class.java) { store.readFile(draft.id, attachment, 10) }
        assertThrows(IOException::class.java) { store.importFile(draft.id, "gone.txt", "text/plain", 10) { null } }
    }

    @Test fun acceptsDisplayNamesAndSemicolonSeparatedAddresses() {
        assertEquals(listOf("one@example.com", "two@example.com"),
            ComposeRecipients.parse("\"Doe, Jane\" <one@example.com>; two@example.com,"))
    }

    @Test fun refusesInvalidOrInjectedAddressInsteadOfSilentlyDroppingIt() {
        assertThrows(IllegalArgumentException::class.java) { ComposeRecipients.parse("valid@example.com, invalid") }
        assertThrows(IllegalArgumentException::class.java) { ComposeRecipients.parse("valid@example.com\nBcc: hidden@example.com") }
    }
}
