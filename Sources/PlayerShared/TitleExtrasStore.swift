import CryptoKit
import Foundation
import Observation
import PlayerCore

/// What a title's page shows beyond Lampa's record (logo, cast, age rating, related, episodes' text),
/// asked of TMDB in the content language and kept on disk a week.
@MainActor @Observable
public final class TitleExtrasStore {
    public static let shared = TitleExtrasStore()

    private var extras: [String: TMDBExtras] = [:]
    private var seasons: [String: [Int: TMDBEpisode]] = [:]
    @ObservationIgnored private var asked = Set<String>()
    @ObservationIgnored private let directory: URL = {
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("tmdb-extras", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()
    private static let token: String = {
        let token = Bundle.main.object(forInfoDictionaryKey: "TMDBToken") as? String ?? ""
        return token.hasPrefix("$(") ? "" : token
    }()
    private var language: String {
        ContentLanguage.tmdb(for: UserDefaults.standard.string(forKey: "contentLanguage"))
            ?? Locale.current.language.languageCode?.identifier ?? "en"
    }

    public func extras(id: Int?) -> TMDBExtras? { id.flatMap { extras["\(language):\($0)"] } }
    public func episode(id: Int?, season: Int, episode: Int) -> TMDBEpisode? {
        id.flatMap { seasons["\(language):\($0):\(season)"]?[episode] }
    }
    public func episodes(id: Int?, season: Int) -> [Int: TMDBEpisode] {
        id.flatMap { seasons["\(language):\($0):\(season)"] } ?? [:]
    }

    public func load(id: Int, isSeries: Bool) async {
        let lang = language
        let key = "\(lang):\(id)"
        guard asked.insert(key).inserted else { return }
        let file = directory.appendingPathComponent(Self.digest("\(key)|\(isSeries)") + ".json")
        do {
            let fresh = (try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
                .map { Date().timeIntervalSince($0) < 7 * 24 * 3600 } ?? false
            let data: Data
            if fresh, let kept = try? Data(contentsOf: file) {
                data = kept
            } else {
                data = try await TMDBClient(token: Self.token, language: lang).extrasData(id: id, isSeries: isSeries)
                try? data.write(to: file, options: .atomic)
            }
            if let parsed = TMDBExtras.parse(data, isSeries: isSeries, language: lang) { extras[key] = parsed }
        } catch {
            asked.remove(key)
        }
    }

    public func loadSeason(id: Int, season: Int) async {
        let lang = language
        let key = "\(lang):\(id):\(season)"
        guard asked.insert(key).inserted else { return }
        do {
            seasons[key] = try await TMDBClient(token: Self.token, language: lang).season(id: id, season: season)
        } catch {
            asked.remove(key)
        }
    }

    private static func digest(_ s: String) -> String {
        SHA256.hash(data: Data(s.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}
