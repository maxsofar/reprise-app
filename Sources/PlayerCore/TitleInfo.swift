import Foundation

/// What a torrent is, for display: clean title, year, artwork and description.
///
/// Comes from the TMDB record Lampa stores in TorrServer's `data` field when it adds a torrent,
/// so no API key or extra lookup is needed. Torrents added any other way fall back to a title
/// cleaned up from the torrent name and TorrServer's own `poster` field.
public struct TitleInfo: Hashable, Sendable {
    /// Localized title (Lampa's language), e.g. "Белый лотос".
    public let title: String
    /// Original title when it differs, e.g. "The White Lotus".
    public let originalTitle: String?
    public let year: Int?
    public let overview: String?
    /// TMDB rating out of 10.
    public let rating: Double?
    public let posterURL: URL?
    public let backdropURL: URL?
    public let isSeries: Bool
    public let seasons: Int?
    /// The title's TMDB id, when Lampa's record says it came from TMDB; lets the apps ask TMDB for it in another language.
    public let tmdbId: Int?

    /// "2021 · The White Lotus", or whichever parts exist.
    public var subtitle: String {
        [year.map(String.init), originalTitle].compactMap { $0 }.joined(separator: " · ")
    }

    public init(title: String, originalTitle: String? = nil, year: Int? = nil, overview: String? = nil,
                rating: Double? = nil, posterURL: URL? = nil, backdropURL: URL? = nil,
                isSeries: Bool = false, seasons: Int? = nil, tmdbId: Int? = nil) {
        self.title = title
        self.originalTitle = originalTitle
        self.year = year
        self.overview = overview
        self.rating = rating
        self.posterURL = posterURL
        self.backdropURL = backdropURL
        self.isSeries = isSeries
        self.seasons = seasons
        self.tmdbId = tmdbId
    }

    /// - Parameters:
    ///   - torrentTitle: TorrServer's title for the torrent.
    ///   - poster: TorrServer's `poster` field.
    ///   - data: TorrServer's `data` field (a JSON string), if any.
    public static func parse(torrentTitle: String, poster: String?, data: String?) -> TitleInfo {
        if let data, let movie = lampaMovie(data), let info = fromTMDB(movie, poster: poster) {
            return info
        }
        let (title, year) = cleanTorrentTitle(torrentTitle)
        return TitleInfo(title: title, year: year, posterURL: imageURL(poster))
    }

    // MARK: Lampa / TMDB

    static func lampaMovie(_ data: String) -> [String: Any]? {
        guard let bytes = data.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: bytes) as? [String: Any]
        else { return nil }
        return obj["movie"] as? [String: Any]
    }

    static func fromTMDB(_ m: [String: Any], poster: String?) -> TitleInfo? {
        func text(_ key: String) -> String? {
            (m[key] as? String).flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.flatMap { $0.isEmpty ? nil : $0 }
        }
        // TV shows use name/original_name/first_air_date; films title/original_title/release_date.
        let isSeries = m["first_air_date"] != nil || m["number_of_seasons"] != nil
        guard let title = isSeries ? text("name") ?? text("title") : text("title") ?? text("name") else { return nil }
        let original = isSeries ? text("original_name") ?? text("original_title") : text("original_title") ?? text("original_name")
        let date = text(isSeries ? "first_air_date" : "release_date") ?? text("release_date") ?? text("first_air_date")
        let rating = (m["vote_average"] as? NSNumber)?.doubleValue
        return TitleInfo(
            title: title,
            originalTitle: original.flatMap { $0.caseInsensitiveCompare(title) == .orderedSame ? nil : $0 },
            year: date.flatMap { Int($0.prefix(4)) },
            overview: text("overview"),
            rating: rating.flatMap { $0 > 0 ? $0 : nil },
            posterURL: tmdbImage(text("poster_path"), size: "w342") ?? imageURL(poster),
            backdropURL: tmdbImage(text("backdrop_path"), size: "w1280"),
            isSeries: isSeries,
            seasons: (m["number_of_seasons"] as? NSNumber)?.intValue,
            tmdbId: (m["source"] as? String ?? "tmdb") == "tmdb" ? (m["id"] as? Int).flatMap { $0 > 0 ? $0 : nil } : nil)
    }

    static func tmdbImage(_ path: String?, size: String) -> URL? {
        guard let path, path.hasPrefix("/") else { return nil }
        return URL(string: "https://image.tmdb.org/t/p/\(size)\(path)")
    }

    /// TorrServer's poster field, made loadable: Lampa writes "http://image.tmdb.org/...//x.jpg".
    static func imageURL(_ raw: String?) -> URL? {
        guard var s = raw?.trimmingCharacters(in: .whitespaces), !s.isEmpty else { return nil }
        if s.hasPrefix("http://image.tmdb.org") { s = "https" + s.dropFirst(4) }
        if let r = s.range(of: "://") {
            let rest = s[r.upperBound...].replacingOccurrences(of: "//", with: "/")
            s = String(s[..<r.upperBound]) + rest
        }
        return URL(string: s)
    }

    // MARK: Torrent names

    /// "[LAMPA] Белый лотос (1 сезон) / The White Lotus / 2021 / ..." → ("Белый лотос", 2021).
    static func cleanTorrentTitle(_ raw: String) -> (String, Int?) {
        var s = raw
        // Leading tags: "[LAMPA] ", "[Rutracker] ".
        while s.hasPrefix("["), let close = s.firstIndex(of: "]") {
            s = String(s[s.index(after: close)...]).trimmingCharacters(in: .whitespaces)
        }
        let year = firstYear(in: s)
        var title = s.components(separatedBy: " / ").first ?? s
        // Release details in brackets: "(1 сезон: 1-6 серии из 6)", "[2007, BDRip]".
        title = title.replacingOccurrences(of: #"\s*[\(\[][^\)\]]*[\)\]]"#, with: "", options: .regularExpression)
        title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return (title.isEmpty ? raw : title, year)
    }

    static func firstYear(in s: String) -> Int? {
        guard let r = s.range(of: #"(?<!\d)(19[0-9]{2}|20[0-9]{2})(?!\d)"#, options: .regularExpression) else { return nil }
        return Int(s[r])
    }
}

extension Torrent {
    /// Season and episode, for sorting and grouping.
    public struct EpisodeNumber: Hashable, Comparable, Sendable {
        public let season: Int
        public let episode: Int

        public static func < (a: Self, b: Self) -> Bool { (a.season, a.episode) < (b.season, b.episode) }
    }

    private static let episodePatterns = [#"[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})"#, #"(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)"#]
        .map { try! NSRegularExpression(pattern: $0) }

    /// A season in a folder's name: "Season 2", "Hannah Montana season 2", "Сезон 2", "2 сезон", "S02".
    private static let folderSeason = [
        #"(?i)(?:season|сезон)[ ._-]*(\d{1,2})(?!\d)"#,
        #"(?i)(?<!\d)(\d{1,2})[ ._-]*(?:season|сезон)"#,
        #"(?i)(?<![a-z0-9])s(\d{1,2})(?![0-9e])"#,
    ].map { try! NSRegularExpression(pattern: $0) }

    /// An episode in a name with no season in it: "Серия 04", "Episode 4", "E04", "04", "04. Title".
    private static let bareEpisode = [
        #"(?i)(?:серия|episode|ep|эпизод)[ ._-]*(\d{1,3})(?!\d)"#,
        #"(?i)(\d{1,3})[ ._-]*(?:серия|episode)"#,
        #"(?i)(?<![a-z0-9])e(\d{1,3})(?!\d)"#,
        #"^(\d{1,3})(?:\D|$)"#,
    ].map { try! NSRegularExpression(pattern: $0) }

    /// "The.White.Lotus.S01E02..." → season 1, episode 2. Also "1x02". Given a file's path, a name
    /// that holds only the episode ("Season 2/Серия 04.avi") takes its season from the folders.
    /// (The same rules as the TV app's.)
    public static func episodeNumber(_ path: String) -> EpisodeNumber? {
        let name = (path as NSString).lastPathComponent
        for regex in episodePatterns {
            if let n = groups(regex, name), n.count == 2 { return EpisodeNumber(season: n[0], episode: n[1]) }
        }
        let folders = (path as NSString).deletingLastPathComponent.split(separator: "/").map(String.init).reversed()
        guard let season = folders.lazy.compactMap({ f in folderSeason.lazy.compactMap { groups($0, f)?.first }.first }).first
        else { return nil }
        let stem = (name as NSString).deletingPathExtension
        guard let episode = bareEpisode.lazy.compactMap({ groups($0, stem)?.first }).first else { return nil }
        return EpisodeNumber(season: season, episode: episode)
    }

    private static func groups(_ regex: NSRegularExpression, _ s: String) -> [Int]? {
        guard let m = regex.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return nil }
        let values = (1..<m.numberOfRanges).compactMap { Range(m.range(at: $0), in: s).flatMap { Int(s[$0]) } }
        return values.isEmpty ? nil : values
    }

    /// "S1 · E2", for a file's path (or name).
    public static func episodeLabel(_ path: String) -> String? {
        episodeNumber(path).map { "S\($0.season) · E\($0.episode)" }
    }

    /// What the release is, from its name and file names: "4K", "Dolby Vision", "HDR10", "Atmos".
    public var qualityBadges: [String] { Self.qualityBadges(in: [title] + files.map(\.name)) }

    public static func qualityBadges(in names: [String]) -> [String] {
        let text = names.joined(separator: " ")
        func has(_ pattern: String) -> Bool {
            text.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil
        }
        var badges: [String] = []
        if has(#"2160p|\b4K\b|\bUHD\b"#) { badges.append("4K") }
        else if has(#"1080[pi]"#) { badges.append("HD") }
        if has(#"dolby[ ._-]?vision|(?<![a-z])DV(?![a-z])|(?<![a-z])DVP[5-8](?!\d)|\bDoVi\b"#) { badges.append("Dolby Vision") }
        if has(#"HDR10\+|HDR10Plus"#) { badges.append("HDR10+") }
        else if has(#"(?<![a-z])HDR"#) { badges.append("HDR") }
        if has(#"atmos"#) { badges.append("Atmos") }
        return badges
    }
}

/// A title's words and pictures as TMDB has them in one language.
public struct LocalizedTitle: Codable, Hashable, Sendable {
    public let title: String
    public let originalTitle: String?
    public let overview: String?
    public let posterURL: URL?
    public let backdropURL: URL?

    /// Reads TMDB's answer for `movie/{id}` or `tv/{id}`; nil when it has no title.
    public static func parse(_ data: Data, isSeries: Bool) -> LocalizedTitle? {
        guard let m = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        func text(_ key: String) -> String? {
            (m[key] as? String).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.flatMap { $0.isEmpty ? nil : $0 }
        }
        guard let title = isSeries ? text("name") ?? text("title") : text("title") ?? text("name") else { return nil }
        return LocalizedTitle(
            title: title,
            originalTitle: isSeries ? text("original_name") ?? text("original_title") : text("original_title") ?? text("original_name"),
            overview: text("overview"),
            posterURL: TitleInfo.tmdbImage(text("poster_path"), size: "w342"),
            backdropURL: TitleInfo.tmdbImage(text("backdrop_path"), size: "w1280"))
    }
}

extension TitleInfo {
    /// This title with its words and pictures swapped for [l]'s; what TMDB lacks in that language stays as it was.
    public func localized(_ l: LocalizedTitle) -> TitleInfo {
        TitleInfo(
            title: l.title,
            originalTitle: l.originalTitle.flatMap { $0.caseInsensitiveCompare(l.title) == .orderedSame ? nil : $0 } ?? originalTitle,
            year: year, overview: l.overview ?? overview, rating: rating,
            posterURL: l.posterURL ?? posterURL, backdropURL: l.backdropURL ?? backdropURL,
            isSeries: isSeries, seasons: seasons, tmdbId: tmdbId)
    }
}

/// The "content language" setting: which language the library's titles and descriptions are shown in.
public enum ContentLanguage {
    /// Show what Lampa stored with each title, whatever language that is.
    public static let library = "library"

    /// The TMDB language to ask for; nil leaves the library's own text. `setting` is nil for Automatic
    /// (the device's language), "library", or an ISO 639-1 code.
    public static func tmdb(for setting: String?) -> String? {
        switch setting {
        case ContentLanguage.library: nil
        case let code?: code
        case nil: Locale.current.language.languageCode?.identifier ?? "en"
        }
    }
}
