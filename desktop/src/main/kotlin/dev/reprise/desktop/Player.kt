package dev.reprise.desktop

import java.io.File

/** Where playback is, in seconds. */
data class Position(val position: Double, val duration: Double)

/** Playback is mpv's: it plays about anything (MKV, DTS, TrueHD, picture subtitles) in its own window. */
object Mpv {
    /** The mpv to run: the one set in Settings, else one found where it is usually installed. */
    fun find(chosen: String): File? {
        val name = if (isWindows) "mpv.exe" else "mpv"
        val home = System.getProperty("user.home")
        val usual = if (isWindows) listOfNotNull(
            System.getProperty("compose.application.resources.dir"),
            System.getenv("ProgramFiles")?.let { "$it\\mpv" },
            System.getenv("ProgramFiles")?.let { "$it\\MPV Player" },
            System.getenv("LOCALAPPDATA")?.let { "$it\\Programs\\mpv" },
            System.getenv("LOCALAPPDATA")?.let { "$it\\Microsoft\\WinGet\\Links" },
            "$home\\scoop\\shims",
            "C:\\mpv",
        ) else listOf("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/Applications/mpv.app/Contents/MacOS")
        val path = System.getenv("PATH")?.split(File.pathSeparatorChar).orEmpty()
        return (listOf(File(chosen)) + (path + usual).map { File(it, name) }).firstOrNull { it.isFile && it.name.startsWith("mpv", true) }
    }

    private val script: File by lazy {
        File(appDir, "reprise.lua").apply { writeBytes(Mpv::class.java.getResourceAsStream("/reprise.lua")!!.readBytes()) }
    }
    private val status = File(appDir, "position.txt")

    fun start(
        mpv: File, url: String, title: String, from: Double?, headers: Map<String, String>,
        audioLanguage: String, subtitleLanguage: String,
    ): Process {
        status.delete()
        val command = mutableListOf(
            mpv.absolutePath,
            "--force-window=immediate",
            "--force-media-title=$title",
            "--script=${script.absolutePath}",
            // Torrents arrive unevenly: read well ahead.
            "--cache=yes",
            "--demuxer-max-bytes=512MiB",
            "--network-timeout=90",
        )
        from?.let { command += "--start=+${it.toLong()}" }
        headers.forEach { (k, v) -> command += "--http-header-fields-append=$k: $v" }
        if (audioLanguage.isNotEmpty()) command += "--alang=$audioLanguage"
        if (subtitleLanguage.isNotEmpty()) command += "--slang=$subtitleLanguage"
        command += url
        return ProcessBuilder(command)
            .apply { environment()["REPRISE_STATUS"] = status.absolutePath }
            .redirectErrorStream(true)
            .redirectOutput(File(appDir, "mpv.log"))
            .start()
    }

    fun position(): Position? = runCatching {
        val (p, d) = status.readText().trim().split(' ').map(String::toDouble)
        Position(p, d)
    }.getOrNull()
}
