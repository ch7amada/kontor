plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinSerialization)
    application
}

kotlin { jvmToolchain(21) }

application { mainClass = "kontor.server.MainKt" }

dependencies {
    implementation(project(":shared"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.json)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.sqlite.jdbc)
    implementation(libs.logback)
    implementation(libs.angus.mail)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.greenmail)
}

// Web app bundling: opt-in (-PbundleWeb) so plain `:server:build`/tests don't build wasm.
val bundleWeb = providers.gradleProperty("bundleWeb").isPresent
val webOut = layout.buildDirectory.dir("generated/web")
if (bundleWeb) {
    val copyWeb = tasks.register<Sync>("copyWebApp") {
        from(project(":app").tasks.named("wasmJsBrowserDistribution"))
        into(webOut.map { it.dir("web") })
    }
    sourceSets.main { resources.srcDir(webOut) }
    tasks.processResources { dependsOn(copyWeb) }
}

tasks.test { useJUnitPlatform() }
