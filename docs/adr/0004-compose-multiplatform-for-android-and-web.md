# Compose Multiplatform for both Android and web

The Android app and the web app share one Compose Multiplatform UI module, and the web target is Kotlin/Wasm. Material 3 Expressive design on both platforms was the top priority. As of October 2026, CMP's web target is Beta: it renders to a canvas, has only basic accessibility, uses hash-based URLs and needs Chrome 119, Firefox 120 or Safari 18.2. Material 3 Expressive is only available in the alpha `org.jetbrains.compose.material3` artifacts. These costs were accepted because the app is single-user, runs on a tailnet, is used from modern browsers and doesn't care about SEO.

## Considered Options

- **Native Compose on Android plus a separate TypeScript web frontend.** Rejected: it means two UIs, and on the web Material 3 Expressive exists only in the labs components of `@material/web`, which is in maintenance mode.

## Consequences

Pin exact CMP and material3 versions. Expect API churn in Expressive components until material3 1.5 reaches stable and CMP picks it up.
