import Foundation
import Observation
import PlayerCore

/// Library folders: folders on this device, on a drive or on a network share that are scanned for
/// videos, each matched against TMDB by its name. A match becomes a title in the library; a video
/// TMDB doesn't know stays in Files only.
@MainActor @Observable
public final class LibraryFolders {
    public static let shared = LibraryFolders()

    struct File: Codable, Hashable {
        let path: String
        let address: String
        let size: Int64
        var id: Int { LibraryFolders.stableID(address) }
    }

    struct Title: Codable, Hashable {
        let folder: String
        let tmdbId: Int
        let isSeries: Bool
        let title: String
        let originalTitle: String?
        let year: Int?
        let poster: URL?
        let backdrop: URL?
        let addedAt: Int64
        let files: [File]

        var hash: String { LibraryFolders.hash(tmdbId, isSeries) }
    }

    /// The folders in the library, by `LocalAccess.address`.
    public private(set) var folders: [String]
    private(set) var titles: [Title]
    /// The folders that couldn't be read at the last scan.
    public private(set) var offline: Set<String> = []
    @ObservationIgnored private var scanning: Task<Void, Never>?
    /// Called when the titles change, so the library can show them.
    @ObservationIgnored public var onChange: (() -> Void)?

    private static let foldersKey = "libraryFolders"
    private static let file: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Reprise", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("library-files.json")
    }()

    private init() {
        folders = UserDefaults.standard.stringArray(forKey: Self.foldersKey) ?? []
        titles = (try? Data(contentsOf: Self.file)).flatMap { try? JSONDecoder().decode([Title].self, from: $0) } ?? []
    }

    nonisolated static func hash(_ id: Int, _ isSeries: Bool) -> String { "files-\(isSeries ? "tv" : "movie")-\(id)" }
    public nonisolated static func isHash(_ hash: String) -> Bool { hash.hasPrefix("files-") }

    /// A number for an address that holds still between runs (`hashValue` doesn't).
    nonisolated static func stableID(_ s: String) -> Int {
        var h: UInt32 = 5381
        for b in s.utf8 { h = h &* 33 &+ UInt32(b) }
        return Int(h & 0x7fffffff)
    }

    public func contains(_ folder: URL) -> Bool { folders.contains(LocalAccess.address(of: folder)) }

    public func toggle(_ folder: URL) {
        let address = LocalAccess.address(of: folder)
        if let i = folders.firstIndex(of: address) {
            folders.remove(at: i)
            titles.removeAll { $0.folder == address }
            save()
            onChange?()
        } else {
            folders.append(address)
            save()
            scan()
        }
    }

    private func save() {
        UserDefaults.standard.set(folders, forKey: Self.foldersKey)
        if let data = try? JSONEncoder().encode(titles) { try? data.write(to: Self.file, options: .atomic) }
    }

    /// Reads every library folder again, matches the videos in them to TMDB, and updates the library.
    public func scan() {
        scanning?.cancel()
        guard !folders.isEmpty else { return }
        let folders = folders, earlier = titles
        scanning = Task { [weak self] in
            var found: [Title] = []
            var offline = Set<String>()
            for address in folders {
                if Task.isCancelled { return }
                if let titles = await Self.scanFolder(address, earlier: earlier.filter { $0.folder == address }) {
                    found += titles
                } else {
                    offline.insert(address)
                    found += earlier.filter { $0.folder == address }  // keep what was there
                }
            }
            guard let self, !Task.isCancelled else { return }
            self.titles = found
            self.offline = offline
            self.save()
            self.onChange?()
        }
    }

    /// The titles in the folder at [address]; nil when it can't be read now.
    private static func scanFolder(_ address: String, earlier: [Title]) async -> [Title]? {
        guard let url = URL(string: address), let root = LocalAccess.open(url) else { return nil }
        let videos = await Task.detached(priority: .utility) { () -> [URL] in
            var out: [URL] = []
            func walk(_ folder: URL, _ depth: Int) {
                let contents = LocalFiles.contents(of: folder)
                out += contents.videos
                if depth < 5 { for f in contents.folders where out.count < 3000 { walk(f, depth + 1) } }
            }
            walk(root, 0)
            return out
        }.value
        let guessed = videos.compactMap { v -> (NameGuess, URL)? in
            FileArt.guess(path: v.standardizedFileURL.pathComponents, isFile: true).map { ($0, v) }
        }
        let store = FileArtStore.shared
        let distinct = Array(Set(guessed.map(\.0)))
        for chunk in stride(from: 0, to: distinct.count, by: 4) {
            await withTaskGroup(of: Void.self) { group in
                for g in distinct[chunk..<min(chunk + 4, distinct.count)] { group.addTask { await store.load(g) } }
            }
        }
        let before = Dictionary(earlier.map { ("\($0.tmdbId)-\($0.isSeries)", $0.addedAt) }, uniquingKeysWith: { a, _ in a })
        let now = Int64(Date().timeIntervalSince1970)
        var groups: [String: (TMDBTitle, [File])] = [:]
        for (g, v) in guessed {
            guard let t = store.title(for: g) else { continue }
            let size = Int64((try? v.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
            let file = File(path: v.standardizedFileURL.path, address: LocalAccess.address(of: v), size: size)
            groups["\(t.id)-\(t.isSeries)", default: (t, [])].1.append(file)
        }
        return groups.map { key, group in
            let t = group.0
            return Title(folder: address, tmdbId: t.id, isSeries: t.isSeries, title: t.title, originalTitle: t.originalTitle,
                         year: t.year, poster: t.posterURL, backdrop: t.backdropURL, addedAt: before[key] ?? now, files: group.1)
        }
    }

    /// The titles as library entries: one per TMDB title, with the files of every folder that has it.
    func torrents() -> [Torrent] {
        Dictionary(grouping: titles, by: \.hash).values.map { group in
            let first = group[0]
            let files = group.flatMap(\.files).reduce(into: [Int: File]()) { $0[$1.id] = $1 }.values
                .map { TorrentFile(id: $0.id, path: $0.path, length: $0.size) }
            let info = TitleInfo(title: first.title, originalTitle: first.originalTitle == first.title ? nil : first.originalTitle,
                                 year: first.year, posterURL: first.poster, backdropURL: first.backdrop,
                                 isSeries: first.isSeries, tmdbId: first.tmdbId)
            return Torrent(hash: first.hash, title: first.title, files: Array(files), info: info,
                           timestamp: group.map(\.addedAt).min() ?? 0)
        }
    }

    /// Where a library file is, for the player.
    func address(hash: String, fileID: Int) -> String? {
        titles.first { $0.hash == hash }?.files.first { $0.id == fileID }?.address
    }

    /// Whether every folder holding this title was unreadable at the last scan.
    public func isOffline(hash: String) -> Bool {
        let holding = titles.filter { $0.hash == hash }.map(\.folder)
        return !holding.isEmpty && holding.allSatisfy(offline.contains)
    }
}
