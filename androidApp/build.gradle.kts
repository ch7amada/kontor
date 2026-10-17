plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin { jvmToolchain(21) }

android {
    namespace = "kontor.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "kontor.android"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation(project(":app"))
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
}
