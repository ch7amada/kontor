plugins {
    alias(libs.plugins.kotlinJvm)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(libs.kotlinx.datetime)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.angus.mail)

    testImplementation(kotlin("test"))
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.greenmail)
}

tasks.test { useJUnitPlatform() }
