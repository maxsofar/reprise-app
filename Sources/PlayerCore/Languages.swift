import Foundation

/// Languages offered for the audio and subtitle preferences: ISO 639-1 codes, the form HLS
/// playlists and Android use. Track tags in files are often ISO 639-2 ("rus", "eng"); players
/// match both.
public enum Languages {
    public static let codes = [
        "en", "ru", "uk", "be", "kk", "de", "fr", "es", "it", "pt", "pl", "cs", "nl", "sv", "fi",
        "tr", "he", "ar", "ja", "ko", "zh", "hi",
    ]

    /// "Russian", in the device's own language.
    public static func name(_ code: String, locale: Locale = .current) -> String {
        locale.localizedString(forLanguageCode: code)?.capitalized(with: locale) ?? code
    }
}
