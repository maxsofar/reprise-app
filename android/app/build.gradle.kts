import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The TMDB token (for age ratings, genres and cast) lives in local.properties, out of git:
// tmdb.token=eyJ…  Without it the app asks TMDB through the project's proxy instead.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
// -Ptmdb.token= (empty) makes a build with no token, as a release should be: it asks the proxy.
val tmdbToken: String = (project.findProperty("tmdb.token") as String?) ?: localProps.getProperty("tmdb.token", "")
// Google Drive sync needs an OAuth client of the "TVs and Limited Input devices" kind from Google
// Cloud (see sync-server/README.md): google.clientId=…apps.googleusercontent.com and
// google.clientSecret=…  Without them the Google Drive choice says it isn't available.
val googleClientId: String = localProps.getProperty("google.clientId", "")
val googleClientSecret: String = localProps.getProperty("google.clientSecret", "")

android {
    namespace = "dev.player.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.reprise.tv"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "TMDB_TOKEN", "\"$tmdbToken\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"$googleClientSecret\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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
    val composeBom = platform("androidx.compose:compose-bom:2026.05.01")
    implementation(composeBom)
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    // Search, Home, Settings… for the menu and buttons (already in the local Gradle cache).
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")

    val media3 = "1.9.2"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    // SMB network shares (the Files section): Android has no SMB client of its own.
    // Draws the sign-in QR code on the TV.
    implementation("com.google.zxing:core:3.5.3")

    implementation("com.hierynomus:smbj:0.14.0")
    // Lists a server's shares (Windows' SRVSVC), which smbj alone can't.
    implementation("com.rapid7.client:dcerpc:0.12.13")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; use the real one there.
    testImplementation("org.json:json:20250517")
}
