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
