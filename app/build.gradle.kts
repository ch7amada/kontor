import java.io.File

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.baselineProfile)
}

kotlin { jvmToolchain(21) }

val signingDir = File(System.getProperty("user.home"), ".local/share/kontor/android-signing")
val releaseStoreFile = providers.gradleProperty("kontor.signing.store").orNull?.let(::File)
    ?: File(signingDir, "kontor.p12")
val releasePasswordFile = providers.gradleProperty("kontor.signing.passwordFile").orNull?.let(::File)
    ?: File(signingDir, "password")
val releaseKeyAlias = providers.gradleProperty("kontor.signing.alias").orNull ?: "kontor"

android {
    namespace = "kontor.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "kontor.android"
        minSdk = 26
        targetSdk = 37
        versionCode = 7
        versionName = "0.2.5"
    }
    signingConfigs {
        if (releaseStoreFile.isFile && releasePasswordFile.isFile) {
            create("release") {
                val password = releasePasswordFile.readText().trim()
                storeFile = releaseStoreFile
                storeType = "PKCS12"
                storePassword = password
                keyAlias = releaseKeyAlias
                keyPassword = password
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += listOf("META-INF/NOTICE.md", "META-INF/LICENSE.md")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.material.kolor)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
}
