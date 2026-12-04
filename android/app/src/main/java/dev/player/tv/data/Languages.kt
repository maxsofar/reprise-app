package dev.player.tv.data

import java.util.Locale

/** Languages offered for the audio and subtitle preferences (ISO 639-1), as on Mac and iPad. */
object Languages {
    val codes = listOf(
        "en", "ru", "uk", "be", "kk", "de", "fr", "es", "it", "pt", "pl", "cs", "nl", "sv", "fi",
        "tr", "he", "ar", "ja", "ko", "zh", "hi",
    )

    /** "Russian", in the device's own language. */
    fun name(code: String): String {
        val locale = Locale.getDefault()
        return Locale(code).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }.ifEmpty { code }
    }
}
