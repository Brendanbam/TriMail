# TriMail

A native Android email client (Kotlin, Jetpack Compose, Material 3) that unifies **2 Gmail accounts + 1 Yahoo Mail account** into one inbox, sorts mail into smart buckets on-device, and tracks what needs a reply and what you're waiting on.

[Privacy policy](PRIVACY.md)

## Features

- **Unified Inbox** with colour-coded account badges (Gmail 1 = blue, Gmail 2 = red, Yahoo = purple — editable) and a quick-filter bar: All / Gmail 1 / Gmail 2 / Yahoo.
- **Smart Buckets** (on-device, rule-based + weighted keyword classifier): Primary, Receipts & Orders, Bills & Subscriptions, Newsletters & Promos.
- **Package & bill extraction**: UPS / USPS / FedEx / DHL / Amazon / OnTrac tracking numbers with tap-to-track links; bill amounts and due dates.
- **One-tap Unsubscribe**: reads `List-Unsubscribe` / `List-Unsubscribe-Post` (RFC 8058 one-click POST, or sends the mailto: request from the receiving account).
- **Needs Reply** queue (incoming mail ending in a question or request that you haven't answered) and **Waiting On** (your sent mail with no reply after 2, 3 or 5 days, with a one-tap "Nudge").
- **Important**: tap the flag on any email, or use message/selection actions, to save it in a dedicated account-filterable Important queue. Flags are local to TriMail, survive normal sync, and protect mail from policy-based Auto-Clean. In **Settings → Important flags**, export a passphrase-encrypted transfer file. On the new device, reconnect the same accounts, sync mail, keep Auto-Clean off, and restore the file. Restore only adds flags to unambiguous matching mail that has downloaded; keep the file to retry after older mail syncs. No message contents or sign-in secrets are exported.
- **Snooze** (Later Today, Tomorrow Morning, This Weekend, or a custom date/time) via WorkManager.
- **Sender & domain rules**: auto-label, auto-archive, mute, pin — across all three accounts.
- **Auto-Clean**: daily optional cleanup with eleven cleanup-specific categories, including separate newsletters, promos, social updates, receipts, delivered shipping, account updates, verification codes, bills, personal/work, security and other. Configure presets or custom retention (1–3650 days), with per-account overrides. Existing users must opt into new categories. Personal and security mail always stay put; Important, pinned, starred, snoozed, labelled and Needs-Reply mail are protected. Only promotions may go to Trash; other categories archive. Shipping updates require confirmed delivery. Review the actual eligible emails before a manual cleanup, then restore confirmed moves from Cleanup history.
- **Background sync** every 15 minutes (WorkManager), optional **Yahoo IMAP IDLE push**, grouped notifications per account with **Mark read / Archive / Reply** (inline reply).
- **Threaded conversations**, sandboxed HTML rendering (no JavaScript; images load normally while tracking pixels are stripped, and all remote content is blocked with a warning on emails that look like phishing — or choose Always show / Always block), attachment download/open, compose / reply / reply-all / forward with **Send From** (defaults to the receiving account), light rich text (bold, italic, bullets, links).
- **Offline full-text search** (Room FTS4) across subjects, senders, bodies and attachment names.
- Configurable **swipe actions** (Archive, Delete, Read/Unread, Snooze, Move), light/dark/dynamic colour, two-pane layout on foldables and tablets.

## Architecture

```
app/src/main/java/com/trimail/
├── TriMailApp.kt              Hilt application, WorkManager config, channels
├── MainActivity.kt            Navigation host, notification deep links, mailto:
├── di/AppModule.kt            Room, OkHttp, Json, DataStore, repository bindings
├── domain/                    Pure Kotlin (no Android)
│   ├── model/Models.kt        Unified EmailMessage, accounts, rules, settings
│   ├── repository/            Repository interfaces
│   ├── classify/              SmartCategorizer, ActionDetector (Needs Reply),
│   │                          PackageBillExtractor, RulesEngine, UnsubscribeParser
│   └── util/                  HTML→text, light markdown, snooze times
├── data/
│   ├── local/                 Room entities, DAOs, FTS4 index, mappers
│   ├── prefs/                 DataStore settings, EncryptedSharedPreferences
│   ├── remote/MailProvider.kt Provider abstraction, MIME builder, thread keys
│   ├── remote/gmail/          Gmail REST API + Google Identity AuthorizationClient (OAuth 2.0)
│   ├── remote/yahoo/          Jakarta Mail IMAP/SMTP (App Password) + IDLE
│   └── repository/            MailRepositoryImpl (sync pipeline), accounts, rules
├── sync/                      SyncWorker, SnoozeWorker, scheduler, notifications,
│                              notification action receiver, IMAP IDLE service
└── ui/                        Compose screens: mailbox (unified inbox), thread,
                               compose, accounts, rules, settings, tracker
```

Gmail uses the REST API (`gmail.modify`, `gmail.send`, `gmail.readonly`) with incremental `history` sync. Yahoo uses IMAP (`imap.mail.yahoo.com:993`, SSL) and SMTP (`smtp.mail.yahoo.com:465`, SSL); sent mail is appended to Yahoo's Sent folder so threading and Waiting On work.

---

## Setup

You need to do three one-time things: create a signing key, register the app with Google, and make a Yahoo App Password. Order matters — the Google step needs the signing key's SHA-1.

### 1. Create a signing key (once, keep it forever)

Obtainium can only install updates signed with the same key, and Google sign-in is locked to that key's fingerprint. On any computer with Java installed:

```bash
keytool -genkeypair -v -keystore trimail.jks -alias trimail \
  -keyalg RSA -keysize 2048 -validity 10000
```

Pick a password and remember it. Then get the fingerprint and a base64 copy:

```bash
keytool -list -v -keystore trimail.jks -alias trimail | grep SHA1
base64 -w0 trimail.jks > trimail.jks.b64      # macOS: base64 -i trimail.jks -o trimail.jks.b64
```

In your GitHub repo → **Settings → Secrets and variables → Actions → New repository secret**, add:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `trimail.jks.b64` |
| `KEYSTORE_PASSWORD` | your keystore password |
| `KEY_ALIAS` | `trimail` |
| `KEY_PASSWORD` | your key password (same as above if you didn't set a separate one) |

Back up `trimail.jks` somewhere safe. Never commit it (it's in `.gitignore`).

### 2. Google Cloud OAuth Client ID (for both Gmail accounts)

1. Go to <https://console.cloud.google.com/> → create a project (e.g. "TriMail").
2. **APIs & Services → Library** → search **Gmail API** → **Enable**.
3. **APIs & Services → OAuth consent screen** (now called **Google Auth Platform**):
   - User type: **External**. App name "TriMail", your email as support/developer contact.
   - **Data access / Scopes** → add `.../auth/gmail.modify`, `.../auth/gmail.send`, `.../auth/gmail.readonly`.
   - **Audience**: add **both Gmail addresses as test users**.
4. **Credentials → Create credentials → OAuth client ID** → type **Android**:
   - Package name: `com.trimail.app`
   - SHA-1: the fingerprint from step 1.
   - No client secret or `google-services.json` is needed — Google Play services matches the app by package + signature.
5. **Publishing status note:** while the app is in **Testing**, Google expires Gmail grants after **7 days**, and TriMail will show a "Reconnect Gmail" notification weekly. To avoid that, click **Publish app** (In production). Because it's unverified, you'll see a "Google hasn't verified this app" screen when signing in — tap **Advanced → Go to TriMail (unsafe)**. That's expected for a personal app with fewer than 100 users.

Then in the app: **Accounts → Add Gmail account** → pick the account → approve access. Repeat for the second Gmail.

### 3. Yahoo App Password

1. Sign in at <https://login.yahoo.com/myaccount/security/>.
2. Make sure **2-step verification** is on (Yahoo requires it for app passwords).
3. **Generate app password** (sometimes under "Other ways to sign in") → name it "TriMail" → copy the 16-letter code.
4. In the app: **Accounts → Add Yahoo Mail account** → enter your Yahoo address and that code. It's stored encrypted with an Android Keystore key.

### 4. Build & install via GitHub Actions + Obtainium

1. Push this project to a GitHub repo on the `main` branch (public or private).
2. The **Build APK** workflow (`.github/workflows/build.yml`) runs on every push: it builds a signed release APK and publishes a GitHub Release tagged `v1.0.<run number>` with the APK attached.
3. In **Obtainium** → **Add App** → paste the repo URL (`https://github.com/<you>/TriMail`). For a private repo, add a GitHub personal access token in Obtainium's settings.
4. Every push produces a higher version code, so Obtainium sees each build as an update.

### Building locally

Open in Android Studio (Ladybug or newer, JDK 17) and run, or:

```bash
./gradlew assembleDebug
```

Debug builds use the package `com.trimail.app.debug` — add a second Android OAuth client for that package + your debug SHA-1 (`./gradlew signingReport`) if you want Gmail sign-in in debug builds.

## Notes & limits

- Gmail push needs a Pub/Sub backend, so Gmail syncs every 15 minutes (or on pull-to-refresh). Yahoo can be near-instant with **Settings → Yahoo push (IMAP IDLE)**; Android 15 caps that kind of background service at about 6 hours a day, after which the 15-minute sync takes over.
- First sync pulls the latest ~120 inbox and ~60 sent messages per account; after that it's incremental, and older inbox mail (up to ~1,500 per account) is downloaded 100 at a time in the background so offline search covers more history.
- Archive / delete / read changes are recorded durably before contacting the provider. Pending actions remain visible; repeated failures pause for explicit retry. Auto-Clean verifies server protection flags and records confirmed moves in its cleanup history.
- Categorisation, tracking-number and bill extraction run entirely on the device. Use **Move / recategorize** on a message to correct a bucket — your choice sticks.
- Snooze and categories are local to TriMail; archive, delete, and read state sync back to Gmail/Yahoo.

### Reliability upgrade notes

- Saved drafts and their attachment copies remain on this device; open the composer and tap Drafts to recover or discard them. Sending snapshots the entire draft; uncertain delivery is not blindly retried.
- Search covers downloaded mail, not all server history. Waiting On and Needs Reply retain eligible cached conversations until answered or dismissed. Automated-message classification is heuristic.
- Yahoo move operations require supported safe IMAP capabilities and verified message identity; legacy identities may need a sync before an action can proceed. Yahoo OAuth depends on the provider approving mailbox access.
- Cleanup history confirms server moves, supports restoring mail still in Archive/Trash, and refuses unsafe or ambiguous operations.
