plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.androidKmpLibrary)
}

kotlin {
    jvmToolchain(21)
    android {
        namespace = "kontor.app"
        compileSdk = 37
        minSdk = 26
        // Packages composeResources (the bundled fonts) into the APK; without it Android silently falls back to Roboto.
        androidResources { enable = true }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "kontor"
        browser { commonWebpackConfig { outputFileName = "kontor.js" } }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.compose.material3)
            implementation(libs.compose.navigation)
            implementation(libs.material.kolor)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.ui.backhandler)
            implementation(libs.compose.components.resources)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
        }
        androidMain.dependencies { implementation(libs.ktor.client.okhttp) }
        wasmJsMain.dependencies { implementation(libs.ktor.client.js) }
    }
}
