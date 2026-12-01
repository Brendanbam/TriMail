package com.trimail.data.remote.yahoo;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import static org.junit.Assert.*;

public class YahooUidTest {
    @Test public void recycledUidCannotIdentifyCachedMessage() {
        YahooUid.RemoteId id = YahooUid.parse("Inbox|123|42");
        assertEquals("Inbox", id.folder);
        assertEquals(42L, id.uid);
        assertEquals(123L, id.validity);
        YahooUid.verifyGeneration(id, 123L, 0);
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyGeneration(id, 124L, 123L));
    }

    @Test public void legacyIdsNeedBothSavedGenerationAndMessageHeader() {
        YahooUid.RemoteId id = YahooUid.parse("Inbox|42");
        YahooUid.verifyGeneration(id, 123L, 123L);
        YahooUid.verifyMessage(id, 42L, "<old@example.test>", "<old@example.test>");
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyGeneration(id, 124L, 123L));
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyGeneration(id, 123L, 0L));
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyMessage(id, 42L, null, null));
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyMessage(id, 42L, "<old@example.test>", "<new@example.test>"));
    }

    @Test public void verifiedLegacyHeaderlessMessageKeepsItsLocalKey() {
        Map<String, String> cached = Collections.singletonMap("Inbox|42", "mail:Inbox|42");
        assertEquals("mail:Inbox|42", YahooUid.cacheKey("mail", null, "Inbox|123|42", "Inbox|42", 123L, cached));
        assertEquals("mail:<known@example.test>",
            YahooUid.cacheKey("mail", "<known@example.test>", "Inbox|123|42", "Inbox|42", 123L, cached));
    }

    @Test public void reusedUidOrUnverifiedLegacyKeyNeverOverwritesOldRow() {
        Map<String, String> cached = Collections.singletonMap("Inbox|42", "mail:Inbox|42");
        assertEquals("mail:Inbox|124|42", YahooUid.cacheKey("mail", null, "Inbox|124|42", "Inbox|42", 123L, cached));
        assertEquals("mail:Inbox|123|43", YahooUid.cacheKey("mail", null, "Inbox|123|43", "Inbox|42", 123L, cached));
        assertEquals("mail:Sent|123|42", YahooUid.cacheKey("mail", null, "Sent|123|42", "Inbox|42", 123L, cached));
        assertEquals("mail:Inbox|123|42", YahooUid.cacheKey("mail", null, "Inbox|123|42", "Inbox|42", 0L, cached));
        assertEquals("mail:Inbox|123|42", YahooUid.cacheKey("mail", null, "Inbox|123|42", "Inbox|42", 123L,
            Collections.singletonMap("Inbox|42", "mail:<unrelated@example.test>")));
        assertEquals("mail:Inbox|123|42", YahooUid.cacheKey("mail", null, "Inbox|123|42", "Inbox|42", 123L, Collections.emptyMap()));
    }

    @Test public void reparsingAlreadyMigratedOrMovedHeaderlessMessageDoesNotDuplicateIt() {
        Map<String, String> cached = new HashMap<>();
        cached.put("Inbox|123|42", "mail:Inbox|42");
        assertEquals("mail:Inbox|42", YahooUid.cacheKey("mail", null, "Inbox|123|42", "Inbox|42", 123L, cached));
        cached.clear();
        cached.put("Inbox|123|99", "mail:Archive|44");
        assertEquals("mail:Archive|44", YahooUid.cacheKey("mail", null, "Inbox|123|99", "Inbox|99", 123L, cached));
        cached.put("Inbox|99", "mail:Inbox|99");
        assertEquals("mail:Archive|44", YahooUid.cacheKey("mail", null, "Inbox|123|99", "Inbox|99", 123L, cached));
    }

    @Test public void missingUidCannotBeReportedAsSuccessfulAction() {
        YahooUid.RemoteId id = YahooUid.parse("Inbox|123|42");
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyMessage(id, -1L, null, null));
        assertThrows(IllegalStateException.class, () -> YahooUid.verifyMessage(id, 43L, null, null));
        YahooUid.verifyMessage(id, 42L, null, null);
    }

    @Test public void invalidRemoteIdsAndUidAssignmentsAreRejected() {
        for (String s : Arrays.asList("local|0", "Inbox|-1", "Inbox|0|42", "Inbox|123|0", "Inbox|4294967296|42", "Inbox||42", "42")) {
            assertThrows(IllegalArgumentException.class, () -> YahooUid.parse(s));
        }
        assertEquals("Trash|321|4294967295", YahooUid.encode("Trash", 321L, 4294967295L));
        assertThrows(IllegalArgumentException.class, () -> YahooUid.encode("Trash", 321L, -1L));
    }

    @Test public void moveRequiresSafeCapabilityAndNeverFallsBackToGlobalExpunge() {
        assertThrows(IllegalStateException.class, () -> YahooUid.requireSafeMove(false, true));
        assertThrows(IllegalStateException.class, () -> YahooUid.requireSafeMove(true, false));
        YahooUid.requireSafeMove(true, true);
    }

    @Test public void autoCleanRefusesStarredDeletedOrUnreadProtectedMail() {
        assertFalse(YahooUid.canClean(true, true, false, false));
        assertFalse(YahooUid.canClean(false, true, true, false));
        assertFalse(YahooUid.canClean(false, false, false, true));
        assertTrue(YahooUid.canClean(false, false, false, false));
        assertTrue(YahooUid.canClean(false, true, false, true));
    }

    @Test public void forwardCursorDoesNotSkipFailedMessage() {
        YahooUid.Progress<Long> p = YahooUid.consumePrefix(9L, Arrays.asList(10L, 11L, 12L), true, uid -> {
            if (uid == 11L) throw new IOException("parse failure");
            return uid;
        });
        assertEquals(Collections.singletonList(10L), p.values);
        assertEquals(10L, p.cursor);
        assertFalse(p.complete);
    }

    @Test public void backfillCursorCountsOnlySuccessfulMessages() {
        YahooUid.Progress<Long> p = YahooUid.consumePrefix(21L, Arrays.asList(20L, 18L, 17L), false, uid -> {
            if (uid == 18L) throw new IOException("parse failure");
            return uid;
        });
        assertEquals(Collections.singletonList(20L), p.values);
        assertEquals(20L, p.cursor);
        assertFalse(p.complete);
    }

    @Test public void emptyAndCompletePagesKeepAccurateCursor() {
        YahooUid.Progress<Long> empty = YahooUid.consumePrefix(55L, Collections.emptyList(), true, uid -> uid);
        assertEquals(55L, empty.cursor);
        assertTrue(empty.complete);
        YahooUid.Progress<Long> full = YahooUid.consumePrefix(6L, Arrays.asList(10L, 12L), true, uid -> uid);
        assertEquals(Arrays.asList(10L, 12L), full.values);
        assertEquals(12L, full.cursor);
        assertTrue(full.complete);
        YahooUid.Progress<Long> firstFailure = YahooUid.consumePrefix(9L, Arrays.asList(10L, 12L), true, uid -> { throw new IOException(); });
        assertEquals(9L, firstFailure.cursor);
        assertTrue(firstFailure.values.isEmpty());
        assertFalse(firstFailure.complete);
    }

    @Test public void cancellationMustNotBecomeApersistentParseFailure() {
        assertThrows(CancellationException.class,
            () -> YahooUid.consumePrefix(9L, Collections.singletonList(10L), true, uid -> { throw new CancellationException(); }));
    }

    @Test public void invalidOrOutOfOrderUidCannotAdvanceCursor() {
        assertThrows(IllegalArgumentException.class, () -> YahooUid.consumePrefix(9L, Arrays.asList(10L, -1L), true, uid -> uid));
        assertThrows(IllegalArgumentException.class, () -> YahooUid.consumePrefix(9L, Arrays.asList(11L, 10L), true, uid -> uid));
        assertThrows(IllegalArgumentException.class, () -> YahooUid.consumePrefix(20L, Arrays.asList(21L, 18L), false, uid -> uid));
    }
}
