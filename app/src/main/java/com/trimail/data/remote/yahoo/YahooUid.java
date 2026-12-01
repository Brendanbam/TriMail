package com.trimail.data.remote.yahoo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** IMAP identities and contiguous progress, independent of the transport for offline testing. */
final class YahooUid {
    private static final long MAX_UID = 0xffff_ffffL;

    static final class RemoteId {
        final String folder;
        final long validity; // 0 only for a legacy Folder|uid id
        final long uid;

        RemoteId(String folder, long validity, long uid) {
            this.folder = folder;
            this.validity = validity;
            this.uid = uid;
        }
    }

    static long checkedUid(long uid) {
        if (uid <= 0 || uid > MAX_UID) throw new IllegalArgumentException("Invalid Yahoo IMAP UID or UIDVALIDITY");
        return uid;
    }

    static RemoteId parse(String id) {
        String[] parts = id.split("\\|", -1);
        if ((parts.length != 2 && parts.length != 3) || parts[0].trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid Yahoo message identity");
        }
        long validity = parts.length == 3 ? checkedUid(Long.parseLong(parts[1])) : 0;
        return new RemoteId(parts[0], validity, checkedUid(Long.parseLong(parts[parts.length - 1])));
    }

    static String encode(String folder, long validity, long uid) {
        if (folder.trim().isEmpty() || folder.indexOf('|') >= 0) throw new IllegalArgumentException("Invalid Yahoo folder");
        return folder + "|" + checkedUid(validity) + "|" + checkedUid(uid);
    }

    static String cacheKey(String accountId, String messageId, String remoteId, String legacyRemoteId,
                           long savedValidity, Map<String, String> keysByRemoteId) {
        if (messageId != null) return accountId + ":" + messageId;
        String freshKey = accountId + ":" + remoteId;
        RemoteId live = parse(remoteId);
        if (live.validity == 0) return freshKey;
        // A migrated/moved message may keep its original local key. The exact new
        // generation/UID proves this is that same message regardless of its old key.
        String current = keysByRemoteId.get(remoteId);
        if (current != null && current.startsWith(accountId + ":")) return current;
        if (legacyRemoteId == null || live.validity != savedValidity) return freshKey;
        RemoteId legacy = parse(legacyRemoteId);
        boolean sameFolder = live.folder.equals(legacy.folder)
            || (live.folder.equalsIgnoreCase("Inbox") && legacy.folder.equalsIgnoreCase("Inbox"));
        String legacyKey = accountId + ":" + legacyRemoteId;
        // Never infer a legacy match merely from a coincidentally reused key/UID.
        if (legacy.validity == 0 && sameFolder && legacy.uid == live.uid &&
            legacyKey.equals(keysByRemoteId.get(legacyRemoteId))) {
            return legacyKey;
        }
        return freshKey;
    }

    static void verifyGeneration(RemoteId id, long current, long saved) {
        long expected = id.validity != 0 ? id.validity : saved;
        if (expected <= 0 || expected > MAX_UID || expected != current) {
            throw new IllegalStateException("Yahoo mailbox identity changed; refresh the message before trying again");
        }
    }

    static void verifyMessage(RemoteId id, long actualUid, String cachedMessageId, String liveMessageId) {
        if (actualUid != id.uid) throw new IllegalStateException("Yahoo message no longer on server");
        if (cachedMessageId != null && !cachedMessageId.trim().isEmpty()) {
            if (!cachedMessageId.equals(liveMessageId)) throw new IllegalStateException("Yahoo message identity changed; refresh before trying again");
        } else if (id.validity == 0) {
            // A legacy row has no persisted generation; a matching header is mandatory even
            // if the account's most recently observed UIDVALIDITY equals the server's value.
            throw new IllegalStateException("Unverified legacy Yahoo message; refresh before trying again");
        }
    }

    static boolean canClean(boolean flagged, boolean seen, boolean deleted, boolean requireRead) {
        return !flagged && !deleted && (!requireRead || seen);
    }

    static void requireSafeMove(boolean move, boolean uidplus) {
        // Do not retry an uncertain MOVE by copying/deleting, or ever issue folder-wide EXPUNGE.
        if (!move || !uidplus) throw new IllegalStateException("Yahoo server doesn't support a safe UID MOVE");
    }

    static final class Progress<T> {
        final List<T> values;
        final long cursor;
        final boolean complete;

        Progress(List<T> values, long cursor, boolean complete) {
            this.values = values;
            this.cursor = cursor;
            this.complete = complete;
        }
    }

    interface Fetcher<T> { T fetch(long uid) throws Exception; }

    /** The cursor is a high-water mark (forward) or low-water mark (backfill), never past a failure. */
    static <T> Progress<T> consumePrefix(long cursor, List<Long> uids, boolean ascending, Fetcher<T> parser) {
        // Validate the whole input before invoking parsers; unknown or out-of-order UIDs
        // cannot be used to prove a range was consumed.
        long previous = cursor;
        for (long uid : uids) {
            checkedUid(uid);
            if (ascending ? uid <= previous : uid >= previous) throw new IllegalArgumentException("Invalid Yahoo UID order");
            previous = uid;
        }

        List<T> values = new ArrayList<>();
        for (long uid : uids) {
            try {
                T value = parser.fetch(uid);
                if (value == null) return new Progress<>(values, cursor, false);
                values.add(value);
                cursor = uid;
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                return new Progress<>(values, cursor, false);
            }
        }
        return new Progress<>(values, cursor, true);
    }
}
