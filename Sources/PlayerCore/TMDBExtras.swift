import Foundation

public struct CastMember: Hashable, Sendable, Identifiable {
    public var id: String { name + "|" + (character ?? "") }
    public let name: String
    public let character: String?
    public let photoURL: URL?
}

/// The title as artwork (a transparent PNG).
public struct TMDBLogo: Hashable, Sendable {
    public let url: URL
    /// Width over height.
    public let aspectRatio: Double
}

/// What Lampa's record doesn't keep of a title's TMDB entry: age rating, genres, cast, logo, related.
public struct TMDBExtras: Hashable, Sendable {
    /// "18+", "16+"… (Russia's ratings when TMDB has them, else America's, in the same style).
    public var ageRating: String?
    public var genres: [String] = []
    public var cast: [CastMember] = []
    public var logo: TMDBLogo?
    public var related: [TMDBTitle] = []
    /// For a show its networks, for a film its studios.
    public var studios: [String] = []
    /// For a show who created it, for a film its directors.
    public var creators: [String] = []
    /// Languages spoken in it, in English.
    public var spokenLanguages: [String] = []
    /// Minutes: a film's length, or a show's usual episode.
    public var runtime: Int?
    /// "New Season", "New Episode"… when a show is on air.
    public var inProduction = false

    public static func parse(_ data: Data, isSeries: Bool, language: String = "en") -> TMDBExtras? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        func str(_ o: [String: Any], _ k: String) -> String? {
            (o[k] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty.flatMap { $0 == "null" ? nil : $0 }
        }
        func names(_ key: String, field: String = "name") -> [String] {
            var seen = Set<String>(), out: [String] = []
            for o in json[key] as? [[String: Any]] ?? [] {
                if let n = str(o, field), seen.insert(n).inserted { out.append(n) }
            }
            return out
        }

        var ratings: [String: String] = [:]
        if isSeries {
            for r in (json["content_ratings"] as? [String: Any])?["results"] as? [[String: Any]] ?? [] {
                if let c = str(r, "iso_3166_1"), let v = str(r, "rating") { ratings[c] = v }
            }
        } else {
            for r in (json["release_dates"] as? [String: Any])?["results"] as? [[String: Any]] ?? [] {
                guard let c = str(r, "iso_3166_1"),
                      let cert = (r["release_dates"] as? [[String: Any]] ?? []).lazy.compactMap({ str($0, "certification") }).first else { continue }
                ratings[c] = cert
            }
        }

        let credits = json["credits"] as? [String: Any]
        let cast: [CastMember] = (credits?["cast"] as? [[String: Any]] ?? []).prefix(20).compactMap { c in
            guard let name = str(c, "name") else { return nil }
            return CastMember(name: name, character: str(c, "character"),
                              photoURL: TitleInfo.tmdbImage(str(c, "profile_path"), size: "w185"))
        }
        let directors: [String] = {
            var seen = Set<String>(), out: [String] = []
            for c in credits?["crew"] as? [[String: Any]] ?? [] where c["job"] as? String == "Director" {
                if let n = str(c, "name"), seen.insert(n).inserted { out.append(n) }
            }
            return Array(out.prefix(3))
        }()

        var related: [TMDBTitle] = []
        for r in (json["recommendations"] as? [String: Any])?["results"] as? [[String: Any]] ?? [] {
            let series: Bool = switch r["media_type"] as? String { case "tv": true; case "movie": false; default: isSeries }
            guard let id = r["id"] as? Int,
                  let title = str(r, series ? "name" : "title") ?? str(r, "title") ?? str(r, "name") else { continue }
            let backdrop = TitleInfo.tmdbImage(str(r, "backdrop_path"), size: "w780")
            let poster = TitleInfo.tmdbImage(str(r, "poster_path"), size: "w342")
            if backdrop == nil && poster == nil { continue }
            related.append(TMDBTitle(id: id, title: title, originalTitle: str(r, series ? "original_name" : "original_title"),
                                     isSeries: series, year: str(r, series ? "first_air_date" : "release_date").flatMap { Int($0.prefix(4)) },
                                     backdropURL: backdrop, posterURL: poster))
            if related.count == 20 { break }
        }

        let short = language.split(separator: "-").first.map(String.init) ?? language
        let logos = ((json["images"] as? [String: Any])?["logos"] as? [[String: Any]] ?? []).filter {
            ($0["file_path"] as? String).map { $0.hasPrefix("/") && $0.hasSuffix(".png") } ?? false
        }
        func rank(_ o: [String: Any]) -> Int {
            switch o["iso_639_1"] as? String { case short: 0; case "en": 1; case nil, "": 2; default: 3 }
        }
        var logo: TMDBLogo?
        if let best = logos.enumerated().min(by: { (rank($0.element), $0.offset) < (rank($1.element), $1.offset) })?.element,
           let ratio = best["aspect_ratio"] as? Double, ratio > 0,
           let url = TitleInfo.tmdbImage(best["file_path"] as? String, size: "w500") {
            logo = TMDBLogo(url: url, aspectRatio: ratio)
        }

        let runtime: Int? = isSeries
            ? (json["episode_run_time"] as? [Int])?.first
            : json["runtime"] as? Int
        return TMDBExtras(
            ageRating: ageRating(ratings),
            genres: names("genres").map { $0.prefix(1).uppercased() + $0.dropFirst() },
            cast: cast, logo: logo, related: related,
            studios: Array(names(isSeries ? "networks" : "production_companies").prefix(3)),
            creators: isSeries ? Array(names("created_by").prefix(3)) : directors,
            spokenLanguages: names("spoken_languages", field: "english_name"),
            runtime: runtime.flatMap { $0 > 0 ? $0 : nil },
            inProduction: json["in_production"] as? Bool ?? false)
    }

    /// Russia's rating as it is ("18+"); failing that, America's put the same way.
    static func ageRating(_ byCountry: [String: String]) -> String? {
        if let r = byCountry["RU"] {
            let digits = r.filter(\.isNumber)
            if !digits.isEmpty { return "\(digits)+" }
        }
        if let r = byCountry["US"], let a = usAges[r.uppercased()] { return a }
        // Anywhere else that rates by age alone ("16", "MA 15+").
        for r in byCountry.values {
            if let m = r.trimmingCharacters(in: .whitespaces).range(of: #"^\D{0,4}(\d{1,2})\+?$"#, options: .regularExpression) {
                let digits = r[m].filter(\.isNumber)
                if !digits.isEmpty { return "\(digits)+" }
            }
        }
        return nil
    }

    private static let usAges = [
        "TV-MA": "18+", "NC-17": "18+", "R": "18+", "TV-14": "14+", "PG-13": "13+",
        "TV-PG": "7+", "PG": "7+", "TV-Y7": "7+", "TV-Y7-FV": "7+", "TV-G": "0+", "TV-Y": "0+", "G": "0+",
    ]
}
