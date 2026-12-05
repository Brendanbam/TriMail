package com.trimail.domain.backup

import org.junit.Assert.*
import org.junit.Test

class ImportantBackupCodecTest {
    private val password = "test unique passphrase".toCharArray()
    private val gmail = requireNotNull(ImportantBackupCodec.marker("GMAIL", " A@Example.invalid ", "abcdef1234", null, 99))
    private val yahoo = requireNotNull(ImportantBackupCodec.marker("YAHOO", "b@example.invalid", "Inbox|1", "<id@example.invalid>", 923))

    @Test fun preservesOnlyValidAccountScopedMarkers() {
        val file = ImportantBackupCodec.encode(listOf(gmail, yahoo, gmail), password)
        assertEquals(listOf(gmail, yahoo), ImportantBackupCodec.decode(file.inputStream(), password))
        assertEquals("a@example.invalid", gmail.account)
        assertEquals(0L, gmail.date)
        assertFalse(file.decodeToString().contains(yahoo.account))
        assertFalse(file.contentEquals(ImportantBackupCodec.encode(listOf(gmail, yahoo, gmail), password)))
        assertNull(ImportantBackupCodec.marker("YAHOO", yahoo.account, "Inbox|1", null, 923))
        assertNull(ImportantBackupCodec.marker("GMAIL", gmail.account, "local-draft", null, 99))
    }

    @Test fun rejectsWrongPasswordAlteredFileAndTruncation() {
        val file = ImportantBackupCodec.encode(listOf(gmail), password)
        assertTrue(runCatching { ImportantBackupCodec.decode(file.inputStream(), "a wrong passphrase".toCharArray()) }.isFailure)
        val tampered = file.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertTrue(runCatching { ImportantBackupCodec.decode(tampered.inputStream(), password) }.isFailure)
        assertTrue(runCatching { ImportantBackupCodec.decode(file.copyOf(20).inputStream(), password) }.isFailure)
    }
}
