import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Shared by the TV and phone interfaces: TorrServer, sync, TMDB, the library and the app model.
// Keys live in local.properties, out of git (see ../app/build.gradle.kts for what each is for).
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val tmdbToken: String = (project.findProperty("tmdb.token") as String?) ?: localProps.getProperty("tmdb.token", "")
// CI has no local.properties: the same keys can come from the environment.
val googleClientId: String = localProps.getProperty("google.clientId") ?: System.getenv("GOOGLE_CLIENT_ID") ?: ""
val googleClientSecret: String = localProps.getProperty("google.clientSecret") ?: System.getenv("GOOGLE_CLIENT_SECRET") ?: ""

android {
    namespace = "dev.player.tv.core"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        buildConfigField("String", "TMDB_TOKEN", "\"$tmdbToken\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"$googleClientSecret\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // `api`: the screens in :app use these through the model.
    api(platform("androidx.compose:compose-bom:2026.05.01"))
    api("androidx.compose.runtime:runtime")

    val media3 = "1.9.2"
    api("androidx.media3:media3-exoplayer:$media3")
    api("androidx.media3:media3-exoplayer-hls:$media3")

    // SMB network shares (the Files section): Android has no SMB client of its own.
    api("com.hierynomus:smbj:0.14.0")
    // Lists a server's shares (Windows' SRVSVC), which smbj alone can't.
    api("com.rapid7.client:dcerpc:0.12.13")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; use the real one there.
    testImplementation("org.json:json:20250517")
}
