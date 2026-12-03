import java.util.Properties

plugins {
    kotlin("jvm") version "2.2.20" apply false
    kotlin("plugin.serialization") version "2.2.20" apply false
    kotlin("multiplatform") version "2.2.20" apply false
    kotlin("plugin.compose") version "2.2.20" apply false
    id("org.jetbrains.compose") version "1.9.0" apply false
    id("com.android.application") version "8.11.1" apply false
}

val spotifyClientId = providers.gradleProperty("spotifyClientId")
    .orElse(providers.environmentVariable("SPOTIFY_CLIENT_ID"))
    .orElse(providers.fileContents(layout.projectDirectory.file("local.properties")).asText.map {
        Properties().apply { it.reader().use(::load) }.getProperty("spotifyClientId", "")
    }).getOrElse("")
require(spotifyClientId.isEmpty() || spotifyClientId.matches(Regex("[a-zA-Z0-9]{32}"))) {
    "Expected a 32-character Spotify Client ID"
}
extra["tuneprintSpotifyClientId"] = spotifyClientId

tasks.register("checkPlayerConfiguration") {
    doLast {
        require(spotifyClientId.isNotBlank()) { "Set SPOTIFY_CLIENT_ID before packaging a player build." }
    }
}
