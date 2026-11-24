import java.security.MessageDigest

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("pl.tuneprint.server.ServerKt")
}

val spotifyClientId = rootProject.extra["tuneprintSpotifyClientId"] as String
tasks.distZip { dependsOn(":checkPlayerConfiguration") }
tasks.distTar { dependsOn(":checkPlayerConfiguration") }

val composeDistribution = project(":composeApp").layout.buildDirectory.dir("dist/wasmJs/productionExecutable")

tasks.processResources {
    dependsOn(":composeApp:wasmJsBrowserDistribution")
    from(composeDistribution) {
        include("composeResources/**")
        into("web")
    }
    from(composeDistribution) {
        into("web/compose")
        include("*.wasm", "*.js", "*.LICENSE.txt")
    }
    inputs.property("spotifyClientId", spotifyClientId)
    val assets = layout.projectDirectory.dir("src/main/resources/web").asFile
    val version by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        assets.listFiles().orEmpty().sortedBy { it.name }.forEach { digest.update(it.readBytes()) }
        composeDistribution.get().asFile.listFiles().orEmpty().filter { it.extension == "js" }.sortedBy { it.name }.forEach { digest.update(it.readBytes()) }
        digest.digest().take(8).joinToString("") { "%02x".format(it) }
    }
    filesMatching(listOf("web/index.html", "web/app.js")) {
        filter { it.replace("__WEB_VERSION__", version) }
    }
    filesMatching("web/index.html") {
        filter { it.replace("__SPOTIFY_CLIENT_ID__", spotifyClientId) }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("io.ktor:ktor-server-cio:3.3.1")
    implementation("io.ktor:ktor-server-websockets:3.3.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:3.3.1")
    testImplementation("io.ktor:ktor-client-websockets:3.3.1")
}
