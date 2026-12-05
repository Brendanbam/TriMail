# TriMail Privacy Policy

Effective November 30, 2026. This policy describes the Android application currently published in this repository and identifies the planned Yahoo OAuth integration separately.

## Purpose and data processed

TriMail is an independent Android email client. Connecting an account allows it to retrieve messages, metadata, folder state and attachments and to send messages and synchronize mailbox actions. The app stores a local cache for offline search and performs email categorization, sender rules, package/bill extraction, reply tracking, and calendar-invitation interpretation on the device. Features can be controlled in app settings where available. The proposed Yahoo authorization will request only mailbox read and write permissions, not Yahoo contacts or calendar scopes.

## Storage and security

Mail and metadata are cached in Android app-private storage; attachment downloads may be stored in the app's cache and opened in other apps. Unfinished drafts and copied outgoing attachments are saved in app-private non-backup storage so they can be recovered after closing the app. Drafts remain until sent or discarded, including when their original sending account is disconnected. App passwords are encrypted with an Android Keystore-backed AES-GCM key. The proposed Yahoo OAuth implementation must similarly protect tokens, avoid logging secrets, and support revocation and reconnect. Android application backup is disabled. An optional export in Settings creates a passphrase-encrypted file at a location you choose. It includes provider and account identifiers plus the message identifiers needed to restore Important flags, but not message contents, attachments, passwords, tokens, or cleanup settings. The chosen storage provider may keep the encrypted file after uninstall. A device's own security controls remain important; the Room mail database is not independently encrypted by TriMail.

## External connections and sharing

TriMail communicates directly with Gmail and Yahoo to send and synchronize email; it has no TriMail-operated email backend in the reviewed source. Sending or replying shares the message with selected recipients through the mail provider. Unsubscribe actions, external links, tracking websites, calendar export, attachment opening and optional remote email content can contact or share relevant information with third-party services or apps. Those services have their own privacy policies. TriMail's reviewed source does not implement sale of mailbox data, advertising targeting based on mailbox contents, or advertising monetization of Yahoo data.

## Your choices and deletion

Users can choose which accounts to connect, manage rules and optional features, and control loading of remote email content. Removing an account removes local synced mail records, stored credentials, and tracked attachment-cache files. Files previously exported to other apps or orphaned cache files may remain until cleared. Unsent drafts are preserved for recovery; their sending account can be changed or they can be deleted from the composer. Clearing app storage or uninstalling removes TriMail's app-private data. Mail already stored at the provider or shared with another app or recipient is not deleted by removing TriMail. Users can manage or revoke authorization with their mail provider.

## Privacy inquiries

Contact the independent maintainer through the [TriMail project](https://github.com/Brendanbam/TriMail) or its maintainer's GitHub profile for privacy inquiries. Do not post private mailbox contents, account credentials or personal information to public issue trackers. This policy will be updated before new data-processing features are released.

