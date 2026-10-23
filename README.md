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
`-PbundleWeb` also writes a gzip copy of each wasm, js and html file, which the server sends to browsers that accept
gzip. The content-hashed `<hash>.wasm` files are cached for a year (`immutable`); `index.html`, `kontor.js` and the
rest are `no-cache`, so a new deploy shows up on the next visit.

### Testing

Server tests go through the HTTP API only (in-process server, temporary SQLite, `FakeMailbox`, `FakeSuggester`,
controllable clock); they never read or write the database directly. The one exception is `SchemaUpgradeTest`: a
database in an earlier release's layout cannot be produced through today's API, so it creates (or strips) those
tables with plain JDBC first, then checks through the API that the server upgrades it in place.

## Run

```
cp .env.example .env     # set KONTOR_BIND_ADDR to this host's Tailscale IP
docker compose up --build
```

Needs Docker Compose 2.20 or newer. The server is published on that Tailscale address only (ADR-0001). The database lives in the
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
"Jetzt abrufen" (`POST /api/pull`). Each new email must carry a DKIM pass for the bank's domain or a subdomain of it
(`KONTOR_BANK_DOMAIN`, default `sparkasse.de`: `kontowecker.sparkasse.de` passes, `evilsparkasse.de` does not), is
recorded by Message-ID (never imported twice) and gets the
`Kontor/Imported` label. Emails Kontor cannot read create no Transactions and are recorded for Review.
`GET /api/status` shows the Mailbox section (`configured`, `lastPullAt`, `lastError`, `reviewCount`, and what the last
Pull, scheduled or on demand, skipped for DKIM: `lastSkippedDkim` and `lastSkippedDomains`, the domains those emails did
pass for); Einstellungen shows it.

### The Gmail Mailbox

The server reads Gmail over IMAP (ADR-0002). Enable IMAP in Gmail, create an app password and put
`KONTOR_MAILBOX_USER` and `KONTOR_MAILBOX_PASSWORD` into `.env` (see `.env.example`). They are read from the
environment only and never appear in any API response. Without them the server has no Mailbox and Pulls answer 503.

- A label Import Rule reads the IMAP folder of that name (nested labels as `Eltern/Kind`). A sender Import Rule
  searches Gmail's All Mail folder (found by its `\All` attribute, so localized names such as
  `[Gmail]/Alle Nachrichten` work) for that From address. Spam (`\Junk`, or a folder named Spam) is never read.
- Emails are read with `BODY.PEEK`, so they stay unread in Gmail.
- DKIM comes from the first `Authentication-Results` header written by `mx.google.com`; its `dkim=pass` domains are
  what the Pull checks against `KONTOR_BANK_DOMAIN`. A skipped email is logged with the domains that did pass, so a wrong
  `KONTOR_BANK_DOMAIN` is visible in the server log (`Skipping <id>: no DKIM pass for sparkasse.de (DKIM passed for: ...)`)
  and in Einstellungen (`lastSkippedDomains`).
- `Kontor/Imported` is added by IMAP `COPY` into that folder, which on Gmail adds the label and keeps every other.
- `GET /api/status` also carries `mailboxConnection` (`ok`, `error`), a live connection check shown in Einstellungen
  (cached for 30 seconds).

The adapter is tested against GreenMail (plain IMAP). Gmail specifics (`\All`/`\Junk` attributes, COPY as labelling,
Gmail's header format) are not exercised there and need one real run.

## Balance and Gaps

Every Transaction Email's `Neuer Saldo` is stored as a Balance snapshot, together with the sum of the Transactions
read from that email (fixed at Extraction; a database from before this is backfilled from its Transactions at start).
Emails are applied in received order; for each one, previous Balance + its Transactions must equal its Balance, otherwise a Gap
(Lücke) is recorded with the missing amount (signed, like a Transaction) and the dates from the previous
Balance to this email. The first email of an Account only sets the starting Balance. An email a later
Pull delivers out of order is slotted into received order: its successor's open Gap is re-computed
(it may disappear); filled and acknowledged Gaps are never reopened or changed.

An email that went to Prüfen records no Balance, but the bank's next Balance includes its Transactions. So the expected
Balance is previous Balance + this email's Transactions + the Transactions on that Account entered in Prüfen for
emails received between the previous Balance's email and this one. Resolving an email in Prüfen re-checks the next
Balance on the chosen Account the same way a late email does: an open Gap it explains is dropped (or narrowed).

A Gap is filled by creating a manual Transaction on the same Account for exactly the missing amount
(`POST /api/transactions`), or acknowledged with `POST /api/gaps/{id}/acknowledge`; a record is kept
either way. `GET /api/gaps[?state=OPEN|FILLED|ACKNOWLEDGED]` lists them; `GET /api/overview` returns the
Übersicht data (`balances` per Account, `openGaps`) and is where later tickets add their sections.

## Spending on Übersicht

`GET /api/overview[?month=2026-10]` also returns `spending` for that month (default: the current month by the server clock, Berlin time; `currentMonth` is in the answer, so the apps know where "next" ends; a malformed month is a 400). The definition, tested in `SpendingApiTest`:

- Every Transaction of the month on every Account counts, Bargeld included; transfers between Accounts are not recognised. A Transaction belongs to the month of its own date, so a Refund in a later month nets there, not against the original purchase.
- Transactions are grouped by Category; those without one form the bucket "Ohne Kategorie". A Transaction with a suggested Category is counted in that Category (the suggestion is its `categoryId`).
- A Category's net spending is outgoing minus incoming (Erstattungen) in that Category. "Ohne Kategorie" counts only outgoing Transactions: an uncategorized incoming one (say, a salary still waiting for its Vorschlag) is not known to be a refund and never offsets anything. A group that nets to zero or below (refunds exceed spending, or a pure income Category such as Einkommen) is not spending: it is left out of the chart and counts as 0. A surplus refund never reduces another Category.
- `totalCents` is the sum of the groups that remain, so the chart always adds up to the shown total. It is not "all outgoing minus all incoming": a refund only offsets spending in its own (real) Category, and income never offsets anything. Groups are sorted by amount, then name.

## Prüfen (Review)

Emails Kontor cannot read wait in Prüfen with their original text (`GET /api/review/emails`). The owner
either enters their Transactions by hand on a chosen Account (`POST /api/review/emails/{id}/transactions`,
body `{accountId, transactions: [{date, amountCents, direction, merchant, note?}]}`) or marks the email
"Kein Umsatz" (`POST /api/review/emails/{id}/dismiss`). Either way it is handled for good: handled emails
stay recorded, so later Pulls never import them again, and handling one twice answers 409.
Transactions entered this way are plain manual Transactions (`origin: MANUAL`, fully editable) that also
carry the email's id (`emailId`); no Balance is recorded for them, but they count towards the next Balance's Gap
check (see Balance and Gaps). The number of waiting emails is
`mailbox.reviewCount` in `GET /api/status`, which is what the Prüfen badge shows.

## Merchant Category

New Transactions start without a Category. When the owner gives one a Category (in Umsätze, or when confirming a
Vorschlag), that becomes the Merchant Category of its Merchant (exact string) and every later imported Transaction of that
Merchant gets it automatically; the Merchant's Transactions still waiting for a Category take it at once. This is the
default, and needs no model (ADR-0006).

Einstellungen lists every saved Merchant Category (Händler-Kategorien), where each can be changed or removed:

- `GET /api/merchant-categories` lists them as `{merchant, categoryId}`, by Merchant.
- `PUT /api/merchant-categories` with `{merchant, categoryId}` changes an existing entry (404 for an unknown Merchant or
  Category). Like an owner choice on a Transaction, the Merchant's pending and suggested Transactions take it too;
  Transactions that already have a Category keep it.
- `DELETE /api/merchant-categories?merchant=...` removes an entry (204, or 404): new Transactions of that Merchant then
  start uncategorized again. Existing Transactions keep their Category.

## Category Suggestion (optional)

Off by default (ADR-0006). A Transaction imported from an email whose Merchant (exact string) has no Merchant Category is queued for a
Category Suggestion. A background worker asks the Category Suggester port (`CategorySuggester` in
`Suggestions.kt`: `suggest(merchant, categoryNames): String`, answering one of the Category names or
`"unknown"`) about one Merchant at a time, never from a Pull or a request, and applies the answer to all of that
Merchant's pending Transactions at once (one call per Merchant). The Category counts in totals right away and
the Transaction carries `suggested: true` (shown as "Vorschlag") until the owner confirms or changes it.
`"unknown"` (or a name that is no Category) leaves it uncategorized; a Merchant with a Merchant Category is
never sent to the Suggester. There is no Suggester unless `KONTOR_OLLAMA_URL` is set (then `Main.kt` wires the
Ollama adapter); without it nothing is queued or suggested, and whatever an earlier run left pending is dropped at start.

- `GET /api/suggestions` lists the Transactions with an unconfirmed Vorschlag.
- `POST /api/suggestions/{id}/confirm` with `{categoryId}` confirms (the Transaction's own Category) or changes
  the Vorschlag; either way the Category becomes the Merchant Category and the Merchant's other pending or
  suggested Transactions take it too. 409 if the Transaction has no open Vorschlag.
- `PUT /api/transactions/{id}` clears the flag too: setting a Category on a Vorschlag (the same one is a
  confirmation) or any changed Category is an owner choice. A note-only save of an uncategorized Transaction
  does not stop its pending suggestion.
- An owner choice always wins: the worker only writes to Transactions still pending and uncategorized, in one
  database transaction, so a late answer never overwrites a Category chosen meanwhile.
- A Suggester exception leaves the Transaction uncategorized and pending; that Merchant is retried after 30 s,
  60 s, 120 s, 240 s, ... (capped at 15 minutes, measured on the server clock) and never given up on: it stays
  pending, and the status keeps showing the error and the next retry, until the Suggester answers. Other Merchants are not held back, and an idle or
  backing-off worker sleeps (`SuggestionSchedule.pollInterval`) instead of spinning. Retry state is in memory.
- `GET /api/status` gains `suggestionsPending` (Merchants waiting for an answer, retries included; 0 without a
  Suggester), `suggestionsUnconfirmed` (Vorschläge), `suggestionsError` and `suggestionsRetryAt`.
  Prüfen shows the pending count and error; its navigation badge still counts only unreadable emails
  (`mailbox.reviewCount`), because Vorschläge are already applied and optional to review.

### The Ollama Suggester

`OllamaCategorySuggester` (ADR-0005) asks a local `gemma-4-E2B-it` (4-bit) in Ollama. It is opt-in: set
`COMPOSE_PROFILES=llm` in `.env` (see `.env.example`), which also sets `KONTOR_OLLAMA_URL=http://ollama:11434` for the
server. Then `docker compose up` starts an
`ollama` service (image `ollama/ollama:0.40.6`, model `gemma4:e2b-it-q4_K_M`, pulled on first start, ~4.6 GB, kept in the
`ollama-models` volume). It has no published port: it is reachable only as `http://ollama:11434` from the `kontor` service,
which waits until the model is present. Ollama has no authentication, so never add a `ports:` entry to it (ADR-0001).

Turning it off again (or upgrading an install from before it was opt-in): remove `COMPOSE_PROFILES=llm` from `.env`.
`docker compose up` does not stop a container whose profile is no longer active, so stop and remove it, and drop the
model volume if you want the disk space back:

```
docker compose --profile llm rm -sf ollama
docker volume rm "$(basename "$PWD")_ollama-models"   # the compose project name, by default the directory name
docker compose up -d
```

- Environment: `KONTOR_OLLAMA_URL` (from `.env`; unset means no Suggester) and `KONTOR_OLLAMA_MODEL`
  (default `gemma4:e2b-it-q4_K_M`, from `OLLAMA_MODEL` in `.env`). Without Docker, run Ollama yourself and set the URL.
- Each request goes to `/api/chat` with thinking off (Ollama only enforces the schema without it, ollama#18774), temperature 0,
  `keep_alive: 30s` (the model unloads shortly after a batch) and a JSON schema whose only values are the owner's current
  Category names plus `"unknown"`, built per call. A readable answer outside that set counts as `"unknown"`; an unreachable
  Ollama, an error status or an unreadable answer throws, so the worker retries later. The request timeout is 120 s because a
  cold model load on the home server is slow.
- The prompt is `server/src/main/resources/prompts/category-suggester-v1.txt`: a German system prompt, a `---` line, then
  few-shot examples as `Merchant => Category`. Examples whose Category no longer exists are left out of the request. A prompt
  change goes into a new versioned file (`-v2`), not an edit.
- `./gradlew :server:test` needs no Ollama: the adapter is tested against an in-process fake of `/api/chat`, which covers the
  request shape and the answer handling, not what the model answers.
- Opt-in evaluation against a real Ollama (not part of `test`): `KONTOR_OLLAMA_URL=http://localhost:11434 ./gradlew :server:evalSuggester`
  sends the ~45 German Merchants of `server/src/test/resources/eval/merchants.tsv` (none is a few-shot example) and prints the accuracy
  and the misses. It fails at once with a message when Ollama is unreachable or the model is not pulled. To reach the compose
  Ollama from the host for a run, temporarily publish its port on loopback only (`127.0.0.1:11434:11434`) or run
  `docker compose exec ollama ollama ...`; remove it again afterwards.

## Umsätze: search, edit and delete

`GET /api/transactions` takes optional filters that AND-combine: `month=YYYY-MM`, `categoryId`, `accountId` and
`q` (case-insensitive substring of Händler or note). A malformed value is a 400.

`PUT /api/transactions/{id}`: every field is optional and a missing field means "unchanged" (`categoryId`,
`note`, `accountId`, `date`, `amountCents` as the positive magnitude, `direction`, `merchant`, `originalAmount`). Clearing is
explicit: a blank `note` removes the note, `clearCategory: true` makes the Umsatz uncategorized (together with
`categoryId` it is a 400), `clearOriginalAmount: true` removes the Original Amount (likewise). Only a changed Category
teaches the Merchant Category, under the Händler as saved.

Original Amount: a manual Umsatz (created, edited, or entered in Prüfen) may carry `originalAmount: {amountMinor, currency}`,
the amount it was charged in when that was not EUR: the positive magnitude in the currency's minor units (cents; yen for
JPY) and the ISO 4217 code, three uppercase letters, never `EUR` (otherwise 400). It is kept for reference only and shown
in the Umsatz details; every total uses the EUR `amountCents`.

"Imported" means origin `EMAIL`, created by Extraction. On those only Category and note can change; a different
Konto, date, amount, direction, Händler or Original Amount answers 422 with `{message, code: "imported_field_locked"}` and nothing
is applied (resending the stored values is fine). Manual Transactions, including those entered from an email in
Prüfen, are fully editable.

`DELETE /api/transactions/{id}` is permanent (204). The email stays processed, so no Pull brings a deleted imported
Umsatz back. Deleting an Importregel keeps its Umsätze.

Gaps: a manual Umsatz fills a Lücke by Konto and exact amount. Deleting it, or editing its Konto or amount so it no
longer matches, reopens the Lücke; an edit that makes it match an open Lücke fills that one. Changing only note, date
or Category leaves Lücken alone. Deleting an imported Umsatz does not change the Gap check of its email: the sum of
the email's Transactions is stored with its Balance at Extraction, so a later recheck still uses what the bank reported.
