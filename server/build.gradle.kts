import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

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
    val webDir = webOut.map { it.dir("web") }
    val copyWeb = tasks.register<Sync>("copyWebApp") {
        from(project(":app").tasks.named("wasmJsBrowserDistribution"))
        into(webDir)
        // A gzip copy next to each wasm, js and html file, served instead when the browser accepts it (see Application.kt):
        // compressed once here at the best level rather than on every request.
        doLast {
            webDir.get().asFile.walk().filter { it.isFile && it.extension in setOf("wasm", "js", "html") }.forEach { file ->
                val gzip = object : GZIPOutputStream(file.resolveSibling("${file.name}.gz").outputStream()) {
                    init { def.setLevel(Deflater.BEST_COMPRESSION) }
                }
                gzip.use { out -> file.inputStream().use { it.copyTo(out) } }
            }
        }
    }
    sourceSets.main { resources.srcDir(webOut) }
    tasks.processResources { dependsOn(copyWeb) }
}

tasks.test { useJUnitPlatform() }

// Opt-in check of the real Category Suggester against a running Ollama (KONTOR_OLLAMA_URL, optional KONTOR_OLLAMA_MODEL).
// Not part of `test` or `check`; prints accuracy and misses. See README.
tasks.register<JavaExec>("evalSuggester") {
    group = "verification"
    description = "Sends real German Merchant strings to Ollama (KONTOR_OLLAMA_URL) and prints the accuracy. Needs a running Ollama."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "kontor.server.SuggesterEvaluationKt"
}
