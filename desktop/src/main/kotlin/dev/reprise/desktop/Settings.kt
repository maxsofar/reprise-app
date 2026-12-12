package dev.reprise.desktop

import org.json.JSONObject
import java.io.File
import java.util.UUID

val isWindows = System.getProperty("os.name").startsWith("Windows")

/** Where the app keeps its settings, progress and pictures. */
val appDir: File = run {
    val home = System.getProperty("user.home")
    val base = when {
        isWindows -> File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "Reprise")
        // Not "Reprise": the Mac app's own folder.
        System.getProperty("os.name").startsWith("Mac") -> File(home, "Library/Application Support/RepriseDesktop")
        else -> File(home, ".config/reprise")
    }
    base.apply { mkdirs() }
}

/** Settings in one JSON file in the user's own profile folder. */
class Settings(private val file: File = File(appDir, "settings.json")) {
    private val json = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    // Compose watches this copy, so screens that read a setting redraw when it changes.
    private val observed = androidx.compose.runtime.mutableStateMapOf<String, String>().also { map ->
        json.keys().forEach { map[it] = json.optString(it, "") }
    }

    operator fun get(key: String): String = observed[key] ?: ""

    @Synchronized
    operator fun set(key: String, value: String) {
        json.put(key, value)
        observed[key] = value
        file.writeText(json.toString(2))
    }

    val deviceID: String
        get() = get("deviceID").ifEmpty { UUID.randomUUID().toString().uppercase().also { set("deviceID", it) } }

    val deviceName: String =
        System.getenv("COMPUTERNAME") ?: runCatching { java.net.InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrDefault("PC")
}
