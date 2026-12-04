import Foundation

/// An audio or subtitle track chosen for a show, remembered with the progress (and synced) so the
/// next episodes, on any device, pick the same one. Identified by the file's track name (the
/// dub's studio, e.g. "LostFilm") and language, not by position or codec: those differ between
/// releases, and between the TV (original audio) and Apple devices (DTS converted to AC-3).
public struct TrackPick: Codable, Hashable, Sendable {
    /// The track's name in the file, e.g. "LostFilm"; nil when it has none.
    public var title: String?
    /// ISO 639-1, e.g. "ru".
    public var language: String?
    /// Subtitles turned off.
    public var off: Bool

    public init(title: String?, language: String?, off: Bool = false) {
        self.title = title?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        self.language = language?.lowercased().nilIfEmpty
        self.off = off
    }

    public static let subtitlesOff = TrackPick(title: nil, language: nil, off: true)

    enum CodingKeys: String, CodingKey { case title, language, off }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(title: try c.decodeIfPresent(String.self, forKey: .title),
                  language: try c.decodeIfPresent(String.self, forKey: .language),
                  off: try c.decodeIfPresent(Bool.self, forKey: .off) ?? false)
    }

    /// Index of the track to play: same name (and language), else same name, else same language.
    public func bestMatch(in tracks: [(title: String?, language: String?)]) -> Int? {
        guard !off else { return nil }
        func norm(_ s: String?) -> String? { s?.trimmingCharacters(in: .whitespaces).lowercased().nilIfEmpty }
        let t = norm(title), l = norm(language)
        if let t {
            if let i = tracks.firstIndex(where: { norm($0.title) == t && (l == nil || norm($0.language) == l) }) { return i }
            if let i = tracks.firstIndex(where: { norm($0.title) == t }) { return i }
        }
        if let l { return tracks.firstIndex { norm($0.language) == l } }
        return nil
    }
}

extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}

extension TrackPick {
    /// The most recent audio and subtitle picks for the show `source` belongs to: any episode of
    /// the same torrent, or the same file for a URL.
    public static func remembered(for source: MediaSource, in records: [PlaybackProgress]) -> (audio: TrackPick?, subtitles: TrackPick?) {
        let group = UpNext.group(of: source)
        let mine = records.filter { UpNext.group(of: $0.source) == group }.sorted { $0.updatedAt > $1.updatedAt }
        return (mine.first { $0.audio != nil }?.audio, mine.first { $0.subtitles != nil }?.subtitles)
    }
}
