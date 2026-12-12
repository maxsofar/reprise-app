import java.util.Properties
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.2.10"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
    id("org.jetbrains.compose") version "1.9.0"
}

// The server, sync and library code is the Android app's own: compiled from there, not copied.
val shared = listOf(
    "Fetch", "FolderSync", "GoogleDrive", "Http", "Models", "Release", "ServerDiscovery", "Sync",
    "TitleInfo", "TorrServerClient", "TrackPick", "UpNext", "WebDav",
).map { "dev/player/tv/data/$it.kt" } + "dev/player/tv/NaturalSort.kt"

// Google sign-in for Drive sync: from ../android/local.properties, or the environment (CI). Never in git.
val localProps = Properties().apply {
    rootProject.file("../android/local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun secret(property: String, variable: String): String = localProps.getProperty(property) ?: System.getenv(variable) ?: ""

val keys = layout.buildDirectory.dir("generated/keys")
val generateKeys by tasks.registering {
    val id = secret("google.clientId", "GOOGLE_CLIENT_ID")
    val clientSecret = secret("google.clientSecret", "GOOGLE_CLIENT_SECRET")
    inputs.property("id", id)
    inputs.property("secret", clientSecret)
    outputs.dir(keys)
    doLast {
        fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
        keys.get().asFile.resolve("Keys.kt").writeText(
            "package dev.reprise.desktop\n\nobject Keys {\n    val googleClientId = ${quoted(id)}\n    val googleClientSecret = ${quoted(clientSecret)}\n}\n"
        )
    }
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            srcDir("../android/core/src/main/java")
            srcDir(generateKeys)
            exclude { element -> element.file.path.replace('\\', '/').let { p -> "/android/core/src/" in p && !element.isDirectory && shared.none(p::endsWith) } }
        }
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20250517")
    implementation("net.java.dev.jna:jna:5.17.0") // colours the Windows title bar
}

compose.desktop {
    application {
        mainClass = "dev.reprise.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Reprise"
            packageVersion = (project.findProperty("versionName") as String?) ?: "1.0.0"
            description = "Home video player"
            modules("java.naming", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                menu = true
                shortcut = true
                perUserInstall = true
                upgradeUuid = "6f2c1f0e-6a53-4b4e-9a0b-3d1c6f0c9a51"
            }
        }
    }
}
