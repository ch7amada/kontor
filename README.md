# kontor

A local-first finance manager app for Android. See `GLOSSARY.md` for the domain language and `docs/adr/` for decisions.

## Modules

Two Gradle modules (ADR-0007), plus one that only builds a profile for `app`:

| Module | What |
|---|---|
| `core` | Pure Kotlin JVM library: domain models, money/date helpers, SQLite persistence (`SqlDatabase`), Sparkasse email Extraction, Balance & Gap reconciliation, monthly Spending, `KontorService`, and the IMAP `Mailbox` adapter. |
| `app` | Android application (`com.android.application`, Jetpack Compose Material 3 Expressive): local `AndroidSqlDatabase`, Keystore-encrypted Mailbox settings, WorkManager periodic Pulls, SQLite backup export/import, and the four screens (Übersicht, Umsätze, Prüfen, Einstellungen). |
| `baselineprofile` | Drives the app on a device to record its Baseline Profile (code Android compiles ahead of time). Not part of the APK. |

## Install

Download the latest signed APK (`Kontor-<version>.apk`) from [GitHub Releases](https://github.com/ch7amada/kontor/releases) and sideload it on Android 8.0+ (API 26+).

## Build and test

Needs JDK 21 and, for the APK, the Android SDK (API 37).

```
./gradlew :core:test           # JVM unit & integration tests (temporary SQLite, FakeMailbox, GreenMail IMAP, controllable clock)
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease # signed release APK when ~/.local/share/kontor/android-signing/{kontor.p12,password} is present
```

Release builds are shrunk by R8; `app/proguard-rules.pro` keeps the mail library, which finds its classes by name.

The Baseline Profile in `app/src/release/generated/baselineProfiles/` is checked in. Regenerate it after larger UI
changes, with an emulator or a rooted device attached. Use one without real data: the run may uninstall the app.
`ANDROID_SERIAL` picks the device if several are attached:

```
ANDROID_SERIAL=emulator-5554 ./gradlew :app:generateReleaseBaselineProfile
```

## Importing Kontowecker emails

The Gmail/IMAP Mailbox is configured directly in **Einstellungen → Postfach** (email address, Gmail app password, and
optional IMAP server/port/bank DKIM domain; ADR-0002). The password is stored encrypted with an Android Keystore
AES-256-GCM key and never leaves the device.

Import Rules (by Gmail label or sender address, each with an Account and a start date) are managed in Einstellungen.
A Pull runs:
- on demand ("Jetzt abrufen" in Einstellungen),
- automatically when the app opens (debounced to avoid repeated pulls on rotation), and
- periodically in the background every 15 minutes via Android WorkManager while a network connection is available.

Each new email must carry a DKIM pass for the bank's domain or a subdomain of it (default `sparkasse.de`:
`kontowecker.sparkasse.de` passes, `evilsparkasse.de` does not), is recorded by Message-ID (never imported twice,
ADR-0003), and gets the `Kontor/Imported` label. Emails Kontor cannot read create no Transactions and wait in **Prüfen**.

- A label Import Rule reads the IMAP folder of that name (nested labels as `Eltern/Kind`). A sender Import Rule
  searches Gmail's All Mail folder (found by its `\All` attribute, so localized names such as
  `[Gmail]/Alle Nachrichten` work) for that From address. Spam (`\Junk`, or a folder named Spam) is never read.
- Emails are read with `BODY.PEEK`, so they stay unread in Gmail.
- DKIM comes from the first `Authentication-Results` header written by `mx.google.com`; its `dkim=pass` domains are
  checked against the configured bank domain. Skipped counts and passing domains are shown in Einstellungen.
- `Kontor/Imported` is added by IMAP `COPY` into that folder, which on Gmail adds the label and keeps every other.

## Backup and restore

All data lives locally in the app's SQLite database (`kontor.db`). In **Einstellungen → Datenbank**:

- **Datenbank exportieren** writes a consistent standalone SQLite snapshot (`VACUUM INTO`, with a WAL-checkpointed copy
  fallback on Android 8–10) to any location chosen in the Android file picker (`kontor-backup-YYYY-MM-DD.db`).
- **Datenbank importieren** validates and imports a Kontor SQLite file, replacing the local database, upgrading older
  schemas in place, and reconciling open Gaps. Databases exported from the former Kontor server are directly compatible.

## Balance and Gaps

Every Transaction Email's `Neuer Saldo` is stored as a Balance snapshot, together with the sum of the Transactions
read from that email (fixed at Extraction). Emails are chained in ledger balance order (handling out-of-order deliveries);
for each step, previous Balance + its Transactions + Prüfen Transactions in between must equal its Balance, otherwise a
Gap (Lücke) is recorded with the missing signed amount and date range. The first email of an Account only sets the
starting Balance.

A Gap is filled by creating a manual Transaction on the same Account for exactly the missing amount, or acknowledged
with "Zur Kenntnis genommen"; a record is kept either way. Deleting or changing a manual Transaction that filled a Gap
reopens the Gap.

## Spending on Übersicht

Übersicht shows the current Giro Kontostand, open Lücken, waiting Prüfen emails, and the net balance for either a
calendar month (Monatsbilanz, default: current month in `Europe/Berlin` time) or a saved custom inclusive date range
(Zeitraum, persisted until changed or switched back to Monat):

- Every Transaction in the selected period on every Account counts, Bargeld included; transfers between Accounts are not
  recognised.
- Transactions are grouped by Category; those without one form "Ohne Kategorie".
- Each group's signed net is incoming minus outgoing; groups that net to zero are omitted.
- `incomeCents` sums positive-net groups, `expenseCents` sums negative-net groups as a positive magnitude, and
  `netCents = incomeCents - expenseCents`. Groups are sorted by magnitude, then sign (income first), then name.

## Prüfen (Review)

Emails Kontor cannot read wait in Prüfen with their original text. The owner either enters their Transactions by hand
on a chosen Account or marks the email "Kein Umsatz". Either way it is handled for good and never imported again.
Transactions entered in Prüfen are plain manual Transactions (`origin: MANUAL`, fully editable) linked to the email
(`emailId`); they count towards the next Balance's Gap check and the current Kontostand.

## Merchant Category

New Transactions start without a Category unless their Merchant already has a Merchant Category. When the owner gives a
Transaction a Category, that becomes the Merchant Category of its Merchant (exact string), fills in any other
uncategorized Transactions of that Merchant, and applies automatically to every later Transaction (imported, manual, or
resolved from Prüfen) of that Merchant (ADR-0006). Transactions that already have a Category keep it. Saved Merchant
Categories can be viewed, changed, or removed in Einstellungen under **Händler-Kategorien**.

## Umsätze: search, edit and delete

Umsätze supports AND-combined filters by month, Category, Account, and case-insensitive substring search across Händler
and Notiz.

- **Manual Transactions** (including those entered in Prüfen) are fully editable, including an optional Original Amount
  in a foreign ISO 4217 currency (kept for reference only; totals always use EUR).
- **Imported Transactions** (`origin: EMAIL`) lock bank facts (Account, date, amount, direction, Merchant, Original
  Amount); only Category and note can be changed.
- **Deleting** any Transaction is permanent; deleted imported Transactions never reappear on later Pulls.
