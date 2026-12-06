import CryptoKit
import Foundation
import Observation
import PlayerCore

/// Artwork for files and folders: what TMDB says each name is, looked up in the background and
/// kept on disk a month (a name's answer rarely changes). Works with the TMDB token the app was
/// built with (Info.plist's TMDBToken), or through the project's proxy when there is none.
@MainActor @Observable
public final class FileArtStore {
    public static let shared = FileArtStore()

    /// Each name's match; nil inside for a name TMDB doesn't know (so it isn't asked again).
    private var titles: [NameGuess: TMDBTitle?] = [:]
    private var seasons: [String: [Int: TMDBEpisode]] = [:]
    @ObservationIgnored private var asked = Set<NameGuess>()
    @ObservationIgnored private var seasonsAsked = Set<String>()
    private static let token: String = {
        let token = Bundle.main.object(forInfoDictionaryKey: "TMDBToken") as? String ?? ""
        return token.hasPrefix("$(") ? "" : token
    }()
    /// Asked in the content language setting's language (the device's, for "as in library").
    private var language: String {
        ContentLanguage.tmdb(for: UserDefaults.standard.string(forKey: "contentLanguage"))
            ?? Locale.current.language.languageCode?.identifier ?? "en"
    }
    @ObservationIgnored private var client: TMDBClient? { TMDBClient(token: Self.token, language: language) }
    @ObservationIgnored private let directory: URL = {
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("tmdb-names", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    public var isAvailable: Bool { client != nil }

    /// Forgets what's been matched, so names are looked up again in a new content language.
    func reset() {
        titles = [:]; seasons = [:]; asked = []; seasonsAsked = []
    }

    /// The TMDB title [guess] was matched to, once `load` has looked.
    public func title(for guess: NameGuess?) -> TMDBTitle? {
        guess.flatMap { titles[$0] ?? nil }
    }

    public func load(_ guess: NameGuess) async {
        guard let client, asked.insert(guess).inserted else { return }
        let file = directory.appendingPathComponent(Self.digest("\(language)|\(guess.title)|\(guess.year ?? 0)") + ".json")
        do {
            let fresh = (try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
                .map { Date().timeIntervalSince($0) < 30 * 24 * 3600 } ?? false
            let data: Data
            if fresh, let kept = try? Data(contentsOf: file) {
                data = kept
            } else {
                data = try await client.searchData(guess.title)
                try? data.write(to: file, options: .atomic)
            }
            titles[guess] = FileArt.pick(guess, from: TMDBClient.parseSearch(data))
        } catch {
            asked.remove(guess)  // try again next time
        }
    }

    /// TMDB's episode of a season of the show with TMDB [id], once `loadSeason` has fetched it.
    public func episode(id: Int, season: Int, episode: Int) -> TMDBEpisode? {
        seasons["\(id):\(season)"]?[episode]
    }

    public func loadSeason(id: Int, season: Int) async {
        let key = "\(id):\(season)"
        guard let client, seasonsAsked.insert(key).inserted else { return }
        do { seasons[key] = try await client.season(id: id, season: season) } catch { seasonsAsked.remove(key) }
    }

    // MARK: Files

    /// The guess for a file or folder on this device: release-style names at once, plain-named
    /// folders only when they hold videos or season folders (TMDB has a film called nearly anything).
    public nonisolated static func guess(for url: URL, isFolder: Bool) -> NameGuess? {
        guard let g = FileArt.guess(path: url.standardizedFileURL.pathComponents, isFile: !isFolder) else { return nil }
        if g.isRelease || !isFolder { return g }
        let contents = LocalFiles.contents(of: url)
        return FileArt.holdsMedia(folders: contents.folders.map(\.lastPathComponent), hasVideos: !contents.videos.isEmpty) ? g : nil
    }

    /// The picture for a file or folder [guess] was made from: an episode's own frame when TMDB
    /// has one, else the film's or show's backdrop.
    public func artwork(for guess: NameGuess?, path: String?) -> URL? {
        guard let title = title(for: guess) else { return nil }
        if title.isSeries, let path, let n = FileArt.episodeNumber(path: path),
           let still = episode(id: title.id, season: n.season, episode: n.episode)?.stillURL {
            return still
        }
        return title.backdropURL ?? title.posterURL
    }

    /// Looks [guess] up, then the season of the episode at [path] if it's a show's.
    public func load(_ guess: NameGuess, path: String?) async {
        await load(guess)
        if let title = title(for: guess), title.isSeries, let path, let n = FileArt.episodeNumber(path: path) {
            await loadSeason(id: title.id, season: n.season)
        }
    }

    private static func digest(_ s: String) -> String {
        SHA256.hash(data: Data(s.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}
