import CryptoKit
import Foundation
import PlayerCore

/// Titles and descriptions in the user's content language: what TMDB says each library title is called and
/// about, kept on disk a month. The library itself carries only the text Lampa stored, in Lampa's language.
@MainActor
final class TitleLocalizer {
    private var memory: [String: LocalizedTitle] = [:]
    private let client: TMDBClient = {
        let token = Bundle.main.object(forInfoDictionaryKey: "TMDBToken") as? String ?? ""
        return TMDBClient(token: token.hasPrefix("$(") ? "" : token)
    }()
    private let directory: URL = {
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("tmdb-titles", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    private func key(_ id: Int, _ isSeries: Bool, _ language: String) -> String { "\(language)-\(isSeries ? "tv" : "movie")-\(id)" }

    /// What's already known, without asking TMDB.
    func cached(id: Int, isSeries: Bool, language: String) -> LocalizedTitle? {
        let k = key(id, isSeries, language)
        if let hit = memory[k] { return hit }
        let file = directory.appendingPathComponent(k + ".json")
        guard let values = try? file.resourceValues(forKeys: [.contentModificationDateKey]),
              let date = values.contentModificationDate, Date().timeIntervalSince(date) < 30 * 24 * 3600,
              let data = try? Data(contentsOf: file),
              let found = try? JSONDecoder().decode(LocalizedTitle.self, from: data) else { return nil }
        memory[k] = found
        return found
    }

    func load(id: Int, isSeries: Bool, language: String) async -> LocalizedTitle? {
        if let hit = cached(id: id, isSeries: isSeries, language: language) { return hit }
        guard let data = try? await client.detailsData(id: id, isSeries: isSeries, language: language),
              let found = LocalizedTitle.parse(data, isSeries: isSeries) else { return nil }
        let k = key(id, isSeries, language)
        memory[k] = found
        if let encoded = try? JSONEncoder().encode(found) {
            try? encoded.write(to: directory.appendingPathComponent(k + ".json"), options: .atomic)
        }
        return found
    }
}
