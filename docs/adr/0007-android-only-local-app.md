# Merge the server into the Android app; drop the standalone server and web app

Kontor now runs as a single local-first Android application. All domain logic, SQLite persistence, IMAP mail pulling,
and UI live in the Android app (`:core` + `:app`). The standalone Ktor server, Docker setup, Compose Multiplatform web
app (`wasmJs`), and optional Ollama LLM Category Suggester are removed.

## Context

Running a separate home-server container behind Tailscale, maintaining a Compose Multiplatform web build, an HTTP API,
an offline read cache, and a separate thin Android client added operational and architectural overhead for a single-owner
finance tracker that is primarily used on Android.

## Decision

- **Two Gradle modules (`:core` + `:app`)**: `:core` is a pure Kotlin JVM module containing all domain models,
  formatting/validation helpers, SQLite schema/queries behind a minimal `SqlDatabase` interface, email Extraction,
  Balance/Gap reconciliation, monthly Spending, and the IMAP `Mailbox` adapter. `:app` is a standard
  `com.android.application` module with Jetpack Compose UI, Android-native `SQLiteDatabase`, Android Keystore-encrypted
  Mailbox credentials, WorkManager periodic Pulls, and manual SQLite export/import via Android Storage Access Framework.
- **Schema compatibility**: the SQLite schema stays table- and column-compatible with databases created by the former
  Kontor server, so an existing `kontor.db` can be imported directly in Einstellungen.
- **No LLM Category Suggestions**: Kontor relies exclusively on learned Merchant Categories (ADR-0006); the optional
  Ollama adapter and suggestion queue are removed.
- **Supersedes**: ADR-0001 (no server/tailnet access control needed), ADR-0004 (no Compose Multiplatform web app),
  ADR-0005 (no local LLM server). ADR-0002 (IMAP with app password) and ADR-0003 (dedup by Message-ID) still apply.
