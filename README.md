# kontor

A finance manager app. See `GLOSSARY.md` for the domain language and `docs/adr/` for decisions.

## Modules

Four Gradle modules, not three: Android Gradle Plugin 9 does not allow a Kotlin Multiplatform
module to also be the Android application, so the APK comes from a thin entry point.

| Module | What |
|---|---|
| `shared` | Kotlin Multiplatform (jvm, android, wasmJs): API models and money helpers. Money is `Long` euro cents everywhere. |
| `server` | Ktor + SQLite (Exposed). All domain logic and persistence; also serves the web app. |
| `app` | Compose Multiplatform UI (android, wasmJs). A thin client of the server API. |
| `androidApp` | Thin `com.android.application` entry point wrapping `app`. |

## Build and test

Needs JDK 21 and, for the APK, the Android SDK (API 37).

```
./gradlew :server:test                      # API tests: in-process server, temporary SQLite, controllable clock
./gradlew :shared:jvmTest
./gradlew :androidApp:assembleDebug         # androidApp/build/outputs/apk/debug/androidApp-debug.apk (sideload)
./gradlew :app:wasmJsBrowserDistribution    # the web app
./gradlew :server:installDist -PbundleWeb   # server with the web app bundled in
```

The Android app asks for the server URL on first launch; the web app uses the origin it was served from.

## Run

```
cp .env.example .env     # set KONTOR_BIND_ADDR to this host's Tailscale IP
docker compose up --build
```

The server is published on that Tailscale address only (ADR-0001). The database lives in the
`kontor-data` volume. Without Docker, `server/build/install/server/bin/server` reads `KONTOR_DB`,
`KONTOR_HOST` (default `127.0.0.1`) and `KONTOR_PORT` (default `8080`).

## Backup and restore

Every night at 03:00 (Europe/Berlin) the server writes a consistent snapshot of the database next to
it, in the same volume: `/data/kontor-backup-YYYY-MM-DD.db` (SQLite `VACUUM INTO`, safe while the
server runs). The newest 7 are kept, older ones are deleted. If the server was down at 03:00, the
backup is made as soon as it is up again. A failed backup is logged and, together with the time of
the last success, shown by `GET /api/status` under `backup` (`lastSuccessAt`, `lastErrorAt`,
`lastError`); a failure is retried after an hour.

A backup is a plain SQLite database, so restoring means replacing the database file:

```
docker compose stop kontor
docker compose run --rm --no-deps --entrypoint sh kontor -c \
  'cd /data && rm -f kontor.db-wal kontor.db-shm && cp kontor-backup-2026-03-14.db kontor.db'
docker compose up -d
```

Use the date of the backup you want. Without Docker: stop the server, delete `kontor.db-wal` and
`kontor.db-shm` next to the database, copy the backup over `kontor.db`, start the server. These
backups live in the same volume as the database, so they protect against a bad update or a corrupted
database, not against losing the disk; copy them elsewhere for that.

## Importing Kontowecker emails

Import Rules (by Gmail label or sender address, each with an Account and a start date) are managed in
Einstellungen or via `/api/import-rules`. A Pull runs at server start, then every 15 minutes, and on
"Jetzt abrufen" (`POST /api/pull`). Each new email must carry a DKIM pass for the bank's domain
(`BANK_DOMAIN` in `Mailbox.kt`), is recorded by Message-ID (never imported twice) and gets the
`Kontor/Imported` label. Emails Kontor cannot read create no Transactions and are recorded for Review.
`GET /api/status` shows the Mailbox section (`configured`, `lastPullAt`, `lastError`, `reviewCount`).

### The Gmail Mailbox

The server reads Gmail over IMAP (ADR-0002). Enable IMAP in Gmail, create an app password and put
`KONTOR_MAILBOX_USER` and `KONTOR_MAILBOX_PASSWORD` into `.env` (see `.env.example`). They are read from the
environment only and never appear in any API response. Without them the server has no Mailbox and Pulls answer 503.

- A label Import Rule reads the IMAP folder of that name (nested labels as `Eltern/Kind`). A sender Import Rule
  searches Gmail's All Mail folder (found by its `\All` attribute, so localized names such as
  `[Gmail]/Alle Nachrichten` work) for that From address. Spam (`\Junk`, or a folder named Spam) is never read.
- Emails are read with `BODY.PEEK`, so they stay unread in Gmail.
- DKIM comes from the first `Authentication-Results` header written by `mx.google.com`; its `dkim=pass` domains are
  what the Pull checks against `BANK_DOMAIN`. A skipped email is logged with the domains that did pass, so a wrong
  `BANK_DOMAIN` is visible in the server log (`Skipping <id>: no DKIM pass for sparkasse.de (DKIM passed for: ...)`).
- `Kontor/Imported` is added by IMAP `COPY` into that folder, which on Gmail adds the label and keeps every other.
- `GET /api/status` also carries `mailboxConnection` (`ok`, `error`), a live connection check shown in Einstellungen
  (cached for 30 seconds).

The adapter is tested against GreenMail (plain IMAP). Gmail specifics (`\All`/`\Junk` attributes, COPY as labelling,
Gmail's header format) are not exercised there and need one real run.

## Balance and Gaps

Every Transaction Email's `Neuer Saldo` is stored as a Balance snapshot. Emails are applied in received
order; for each one, previous Balance + its Transactions must equal its Balance, otherwise a Gap
(Lücke) is recorded with the missing amount (signed, like a Transaction) and the dates from the previous
Balance to this email. The first email of an Account only sets the starting Balance. An email a later
Pull delivers out of order is slotted into received order: its successor's open Gap is re-computed
(it may disappear); filled and acknowledged Gaps are never reopened or changed.

A Gap is filled by creating a manual Transaction on the same Account for exactly the missing amount
(`POST /api/transactions`), or acknowledged with `POST /api/gaps/{id}/acknowledge`; a record is kept
either way. `GET /api/gaps[?state=OPEN|FILLED|ACKNOWLEDGED]` lists them; `GET /api/overview` returns the
Übersicht data (`balances` per Account, `openGaps`) and is where later tickets add their sections.

## Prüfen (Review)

Emails Kontor cannot read wait in Prüfen with their original text (`GET /api/review/emails`). The owner
either enters their Transactions by hand on a chosen Account (`POST /api/review/emails/{id}/transactions`,
body `{accountId, transactions: [{date, amountCents, direction, merchant, note?}]}`) or marks the email
"Kein Umsatz" (`POST /api/review/emails/{id}/dismiss`). Either way it is handled for good: handled emails
stay recorded, so later Pulls never import them again, and handling one twice answers 409.
Transactions entered this way are plain manual Transactions (`origin: MANUAL`, fully editable) that also
carry the email's id (`emailId`); no Balance is recorded for them. The number of waiting emails is
`mailbox.reviewCount` in `GET /api/status`, which is what the Prüfen badge shows.

## Umsätze: search, edit and delete

`GET /api/transactions` takes optional filters that AND-combine: `month=YYYY-MM`, `categoryId`, `accountId` and
`q` (case-insensitive substring of Händler or note). A malformed value is a 400.

`PUT /api/transactions/{id}`: every field is optional and a missing field means "unchanged" (`categoryId`,
`note`, `accountId`, `date`, `amountCents` as the positive magnitude, `direction`, `merchant`). Clearing is
explicit: a blank `note` removes the note, `clearCategory: true` makes the Umsatz uncategorized (together with
`categoryId` it is a 400). Only a changed Category teaches the Merchant Category, under the Händler as saved.

"Imported" means origin `EMAIL`, created by Extraction. On those only Category and note can change; a different
Konto, date, amount, direction or Händler answers 422 with `{message, code: "imported_field_locked"}` and nothing
is applied (resending the stored values is fine). Manual Transactions, including those entered from an email in
Prüfen, are fully editable.

`DELETE /api/transactions/{id}` is permanent (204). The email stays processed, so no Pull brings a deleted imported
Umsatz back. Deleting an Importregel keeps its Umsätze.

Gaps: a manual Umsatz fills a Lücke by Konto and exact amount. Deleting it, or editing its Konto or amount so it no
longer matches, reopens the Lücke; an edit that makes it match an open Lücke fills that one. Changing only note, date
or Category leaves Lücken alone. Known limit: deleting an imported Umsatz lowers the sum the Gap check uses for its
email, so a later out-of-order email next to it can raise a Lücke for exactly that amount (which the owner can
acknowledge).
