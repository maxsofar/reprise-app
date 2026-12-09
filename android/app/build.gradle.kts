import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes from keystore.properties (out of git) or, in CI, from the REPRISE_* variables.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun signingValue(key: String, env: String): String? = signing.getProperty(key) ?: System.getenv(env)?.takeIf { it.isNotEmpty() }

android {
    namespace = "dev.player.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.reprise.tv"
        minSdk = 28
        targetSdk = 36
        // A release sets these: ./gradlew :app:assembleRelease -PversionName=0.2 -PversionCode=2
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "0.1"
    }

    val keystorePath = signingValue("storeFile", "REPRISE_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) create("release") {
            storeFile = file(keystorePath)
            storePassword = signingValue("storePassword", "REPRISE_KEYSTORE_PASSWORD")
            keyAlias = signingValue("keyAlias", "REPRISE_KEY_ALIAS") ?: "reprise"
            keyPassword = signingValue("keyPassword", "REPRISE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            // R8: Compose runs markedly faster shrunk and optimised (see proguard-rules.pro).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Unsigned when there's no keystore: the build still works, the APK just can't be installed.
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
    implementation(project(":core"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    // Search, Home, Settings… for the menu and buttons (already in the local Gradle cache).
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.tv:tv-material:1.1.0")
    // The phone and tablet interface: Material 3 (ripples, navigation bar, menus, sheets).
    implementation("androidx.compose.material3:material3")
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
