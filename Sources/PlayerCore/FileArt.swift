import Foundation

/// What a file or folder name says it is, for looking it up on TMDB.
public struct NameGuess: Hashable, Sendable {
    public let title: String
    public let year: Int?
    /// It names episodes or seasons.
    public let isSeries: Bool
    /// It's written like a release ("Dune.2021.1080p", "Lost S01"), so it is a film or show; a
    /// plain name ("Music", "Breaking Bad") may be anything until its folder is seen to hold videos.
    public let isRelease: Bool

    public init(title: String, year: Int?, isSeries: Bool, isRelease: Bool = true) {
        self.title = title
        self.year = year
        self.isSeries = isSeries
        self.isRelease = isRelease
    }
}

/// A film or show TMDB knows.
public struct TMDBTitle: Hashable, Sendable {
    public let id: Int
    public let title: String
    public let originalTitle: String?
    public let isSeries: Bool
    public let year: Int?
    public let backdropURL: URL?
    public let posterURL: URL?

    public init(id: Int, title: String, originalTitle: String? = nil, isSeries: Bool, year: Int?, backdropURL: URL? = nil, posterURL: URL? = nil) {
        self.id = id
        self.title = title
        self.originalTitle = originalTitle
        self.isSeries = isSeries
        self.year = year
        self.backdropURL = backdropURL
        self.posterURL = posterURL
    }
}

/// One episode as TMDB describes it.
public struct TMDBEpisode: Hashable, Sendable {
    public let number: Int
    public let name: String?
    /// A frame from the episode.
    public let stillURL: URL?
    public let overview: String?
    /// "2021-07-11".
    public let airDate: String?
    /// Minutes.
    public let runtime: Int?

    public init(number: Int, name: String?, stillURL: URL?, overview: String? = nil, airDate: String? = nil, runtime: Int? = nil) {
        self.number = number
        self.name = name
        self.stillURL = stillURL
        self.overview = overview
        self.airDate = airDate
        self.runtime = runtime
    }
}

/// Reads film and show names out of file and folder names, the way people (and release groups)
/// write them: "The.White.Lotus.S02.1080p.WEB-DL", "Dune (2021) 2160p", "Season 2/Серия 04.avi".
/// The same rules as the TV app's.
public enum FileArt {
    /// Where the name stops and the release's details begin.
    private static let cut: [NSRegularExpression] = [
        #"[Ss]\d{1,2}[ ._-]?[Ee]\d{1,3}"#,
        #"(?<!\d)\d{1,2}x\d{2,3}(?!\d)"#,
        #"(?i)(?<![a-zа-я0-9])(?:s\d{1,2}|season[ ._-]*\d{1,2}|сезон[ ._-]*\d{1,2}|\d{1,2}[ ._-]*(?:season|сезон)|серия[ ._-]*\d|episode[ ._-]*\d|complete|full[ ._-]?season)(?![a-zа-я])"#,
        // A picture size ("1920x1080"), which would otherwise pass for the year 1920.
        #"(?<![0-9])\d{3,4}[xх×]\d{3,4}(?![0-9])"#,
        #"(?i)(?<![a-z0-9])(?:2160p|1080[pi]|720p|480p|576p|4k|uhd|hdr\d*|dv|sdr|web[ ._-]?dl|web[ ._-]?rip|webrip|bdrip|brrip|blu[ ._-]?ray|bdremux|remux|hdtv|hdrip|dvdrip|dvd\d?|x26[45]|h[ ._]?26[45]|hevc|avc|xvid|divx|aac\d*|ac3|dts|ddp?\d|atmos|10bit|proper|repack|extended|unrated|imax|rus|eng|multi|amzn|nf|hmax|itunes)(?![a-z0-9])"#,
    ].map(regex)
    private static let year = regex(#"(?<![0-9])(19[2-9]\d|20[0-4]\d)(?![0-9])"#)
    private static let seriesMark = regex(#"(?i)[Ss]\d{1,2}[ ._-]?[Ee]\d{1,3}|(?<!\d)\d{1,2}x\d{2,3}(?!\d)|(?<![a-zа-я0-9])(?:s\d{1,2}|season|сезон|серия|episode)(?![a-zа-я])"#)
    private static let dotted = regex(#"\p{L}[._]\p{L}"#)

    /// Names that say where something is, not what it is.
    private static let generic: Set<String> = [
        "video", "videos", "movie", "movies", "film", "films", "tv", "tv shows", "shows", "series", "serials",
        "downloads", "download", "torrents", "media", "new", "new folder", "extras", "featurettes", "bonus", "specials",
        "subs", "subtitles", "sample", "public", "share", "shared", "users", "home", "data", "storage", "usb", "nas", "documents",
        "desktop", "dcim", "camera", "internal storage", "torrent", "temp", "tmp", "other", "misc", "old", "archive", "backup",
        "видео", "фильмы", "кино", "сериалы", "мультфильмы", "мультики", "загрузки", "новая папка",
    ]

    /// The title in one file or folder name, or nil when it holds none ("Season 2", "Серия 04",
    /// "1080p", "Movies"). The year is taken only when a title comes before it ("1917 (2019)").
    public static func guess(_ name: String, isFile: Bool = false) -> NameGuess? {
        var s = isFile ? (name as NSString).deletingPathExtension : name
        let series = matches(seriesMark, s)
        // A leading "[Group]".
        s = s.replacingOccurrences(of: #"^\s*\[[^\]]*\]\s*"#, with: "", options: .regularExpression)
        // Everything from the first marker of the release's details on.
        let ns = s as NSString
        let end = cut.compactMap { $0.firstMatch(in: s, range: NSRange(location: 0, length: ns.length))?.range.location }.min() ?? ns.length
        let tagged = end < ns.length
        s = ns.substring(to: end)
        // A second title in brackets after the first ("Bruce Almighty [Брюс всемогущий]"): TMDB
        // can't be asked for both at once. A bracketed year stays.
        if s.prefix(while: { $0 != "[" }).contains(where: { $0.isLetter || $0.isNumber }) {
            s = s.replacingOccurrences(of: #"\[(?![^\]]*(?:19|20)\d\d)[^\]]*\]"#, with: " ", options: .regularExpression)
        }
        let isDotted = matches(dotted, s)
        // The year: the last one that has a title before it ("2001 A Space Odyssey 1968": 1968).
        var found: Int?
        let years = year.matches(in: s, range: NSRange(location: 0, length: (s as NSString).length))
        if let m = years.last(where: { m in (s as NSString).substring(to: m.range.location).contains { $0.isLetter || $0.isNumber } }) {
            found = Int((s as NSString).substring(with: m.range))
            s = (s as NSString).substring(to: m.range.location)
        }
        s = s.replacingOccurrences(of: #"[._]"#, with: " ", options: .regularExpression)
            .replacingOccurrences(of: #"[\[\](){}]"#, with: " ", options: .regularExpression)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: " -–,+"))
        if s.isEmpty || (!s.contains { $0.isLetter } && found == nil) { return nil }
        if generic.contains(s.lowercased()) { return nil }
        // A drive letter ("D"), a share's one-letter name.
        if s.count < 2 { return nil }
        return NameGuess(title: s, year: found, isSeries: series, isRelease: isFile || series || tagged || isDotted || found != nil)
    }

    /// The title for the item at the end of [components] ("Show", "Season 1", "Show.S01E02.mkv"):
    /// its own name, or the nearest of up to three folders above it that has one. A file named
    /// after its episode only ("Серия 04", "05. Pilot" in a season folder) takes its show from them.
    public static func guess(path components: [String], isFile: Bool) -> NameGuess? {
        let parts = components.filter { !$0.isEmpty && $0 != "/" }
        guard let own = parts.last else { return nil }
        let path = parts.joined(separator: "/")
        let episode = isFile ? episodeNumber(path: path) : nil
        let episodeOnly = episode != nil && own.range(of: #"^\s*\d{1,3}\b"#, options: .regularExpression) != nil
        if !episodeOnly, let g = guess(own, isFile: isFile) { return g }
        for folder in parts.dropLast().reversed().prefix(3) {
            // A folder a video is in holds media, whatever its name looks like.
            if let g = guess(folder) {
                return NameGuess(title: g.title, year: g.year, isSeries: g.isSeries || episode != nil, isRelease: isFile || g.isRelease)
            }
        }
        return nil
    }

    /// Whether a folder's contents are a film's or a show's: videos in it, or season folders.
    public static func holdsMedia(folders: [String], hasVideos: Bool) -> Bool {
        hasVideos || folders.contains { matches(seriesMark, $0) }
    }

    /// The best of TMDB's answers for [guess]: the kind and year it names, else the most
    /// popular; nil when none is close. (TMDB answers nearly anything with something: "Dune" for
    /// "Dune Part Two" isn't taken, "Dune: Part Two" is.)
    public static func pick(_ guess: NameGuess, from results: [TMDBTitle]) -> TMDBTitle? {
        func norm(_ s: String?) -> String {
            String((s ?? "").lowercased().replacingOccurrences(of: "ё", with: "е").filter { $0.isLetter || $0.isNumber })
        }
        let q = norm(guess.title)
        func close(_ name: String?) -> Bool {
            let n = norm(name)
            guard !n.isEmpty, !q.isEmpty else { return false }
            if n == q { return true }
            let (short, long) = n.count < q.count ? (n, q) : (q, n)
            return long.hasPrefix(short) && Double(short.count) >= 0.75 * Double(long.count)
        }
        return results.enumerated()
            .filter { close($0.element.title) || close($0.element.originalTitle) }
            .min { score($0, guess, norm: norm) < score($1, guess, norm: norm) }?
            .element
    }

    private static func score(_ item: (offset: Int, element: TMDBTitle), _ guess: NameGuess, norm: (String?) -> String) -> Int {
        let t = item.element
        var score = item.offset
        if let y = guess.year {
            score += t.year == y ? -20 : (t.year.map { abs($0 - y) <= 1 } ?? false) ? -10 : 10
        }
        if guess.isSeries && !t.isSeries { score += 15 }
        let q = norm(guess.title)
        if norm(t.title) == q || norm(t.originalTitle) == q { score -= 5 }
        return score
    }

    /// Season and episode of the file at [path], its season from the folders when the name hasn't one.
    public static func episodeNumber(path: String) -> Torrent.EpisodeNumber? { Torrent.episodeNumber(path) }

    // MARK: Helpers

    private static func regex(_ pattern: String) -> NSRegularExpression {
        try! NSRegularExpression(pattern: pattern)
    }

    private static func matches(_ re: NSRegularExpression, _ s: String) -> Bool {
        re.firstMatch(in: s, range: NSRange(location: 0, length: (s as NSString).length)) != nil
    }
}

/// Asks TMDB about films and shows. With an API Read Access Token (a build from source with its own)
/// it goes to TMDB directly; with none, which is every release build, through `proxy`, which adds the
/// project's key so users never need one.
public struct TMDBClient: Sendable {
    public static let proxy = "https://player-site-delta.vercel.app/api/tmdb"
    private var base: String { token.isEmpty ? Self.proxy : "https://api.themoviedb.org/3" }
    let token: String
    let language: String
    private let session: URLSession

    public init(token: String = "", language: String = "en", session: URLSession = .shared) {
        self.token = token
        self.language = language
        self.session = session
    }

    /// TMDB's answer to a search, as it came (for keeping on disk); `parseSearch` reads it.
    public func searchData(_ query: String) async throws -> Data {
        var c = URLComponents(string: "\(base)/search/multi")!
        c.queryItems = [.init(name: "query", value: query), .init(name: "language", value: language), .init(name: "include_adult", value: "false")]
        return try await get(c.url!)
    }

    /// A film's or show's details in [language] (this client's by default), as TMDB sent them; `LocalizedTitle.parse` reads them.
    public func detailsData(id: Int, isSeries: Bool, language: String? = nil) async throws -> Data {
        var c = URLComponents(string: "\(base)/\(isSeries ? "tv" : "movie")/\(id)")!
        c.queryItems = [.init(name: "language", value: language ?? self.language)]
        return try await get(c.url!)
    }

    /// A season's episodes, by episode number.
    public func season(id: Int, season: Int) async throws -> [Int: TMDBEpisode] {
        var c = URLComponents(string: "\(base)/tv/\(id)/season/\(season)")!
        c.queryItems = [.init(name: "language", value: language)]
        return Self.parseSeason(try await get(c.url!))
    }

    /// A title's age rating, cast, logo, trailers and recommendations in one answer, as TMDB sent it;
    /// `TMDBExtras.parse` reads it.
    public func extrasData(id: Int, isSeries: Bool) async throws -> Data {
        let more = isSeries ? "content_ratings,credits,images,videos,recommendations" : "release_dates,credits,images,videos,recommendations"
        // Logos and trailers in other languages come only when asked for by name; null is "no words".
        let short = language.split(separator: "-").first.map(String.init) ?? language
        var c = URLComponents(string: "\(base)/\(isSeries ? "tv" : "movie")/\(id)")!
        c.queryItems = [
            .init(name: "language", value: language), .init(name: "append_to_response", value: more),
            .init(name: "include_image_language", value: "\(short),en,null"),
            .init(name: "include_video_language", value: "\(short),en"),
        ]
        return try await get(c.url!)
    }

    private func get(_ url: URL) async throws -> Data {
        var req = URLRequest(url: url, timeoutInterval: 20)
        if !token.isEmpty { req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw URLError(.badServerResponse) }
        return data
    }

    /// Films and shows in a search's answer, most popular first; ones with no picture are left out.
    public static func parseSearch(_ data: Data) -> [TMDBTitle] {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let results = json["results"] as? [[String: Any]] else { return [] }
        return results.compactMap { r in
            func text(_ key: String) -> String? {
                (r[key] as? String)?.trimmingCharacters(in: .whitespaces).nilIfEmpty.flatMap { $0 == "null" ? nil : $0 }
            }
            let kind = r["media_type"] as? String
            guard kind == "tv" || kind == "movie", let id = r["id"] as? Int else { return nil }
            let series = kind == "tv"
            guard let title = text(series ? "name" : "title") else { return nil }
            let backdrop = TitleInfo.tmdbImage(text("backdrop_path"), size: "w780")
            let poster = TitleInfo.tmdbImage(text("poster_path"), size: "w342")
            if backdrop == nil && poster == nil { return nil }
            return TMDBTitle(
                id: id, title: title, originalTitle: text(series ? "original_name" : "original_title"),
                isSeries: series, year: text(series ? "first_air_date" : "release_date").flatMap { Int($0.prefix(4)) },
                backdropURL: backdrop, posterURL: poster
            )
        }
    }

    public static func parseSeason(_ data: Data) -> [Int: TMDBEpisode] {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let episodes = json["episodes"] as? [[String: Any]] else { return [:] }
        var out: [Int: TMDBEpisode] = [:]
        for e in episodes {
            guard let n = e["episode_number"] as? Int, n > 0 else { continue }
            func text(_ key: String) -> String? {
                (e[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
            }
            // TMDB's stand-in when nobody has named it ("Episode 3", "Эпизод 3"); the card says that already.
            let name = text("name").flatMap { $0.range(of: #"^\D{0,12}\s\#(n)$"#, options: .regularExpression) == nil ? $0 : nil }
            out[n] = TMDBEpisode(number: n, name: name,
                                 stillURL: TitleInfo.tmdbImage(e["still_path"] as? String, size: "w500"),
                                 overview: text("overview"), airDate: text("air_date"),
                                 runtime: (e["runtime"] as? Int).flatMap { $0 > 0 ? $0 : nil })
        }
        return out
    }
}
