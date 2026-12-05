import Foundation

/// The file that follows another in the same torrent.
public struct NextEpisode: Codable, Hashable, Sendable {
    public var fileIndex: Int
    /// File name, shown before the torrent's file list has been loaded.
    public var title: String
    /// Its path in the release (or on this device), for a season only its folder names
    /// ("Season 2/Серия 04.avi"). Records from before it was kept, and the TV's, have none.
    public var path: String?

    public init(fileIndex: Int, title: String, path: String? = nil) {
        self.fileIndex = fileIndex
        self.title = title
        self.path = path
    }

    /// What its season and episode are read from.
    public var episodePath: String { path ?? title }

    /// The video after `file` in `files`, in the order the library lists them. Only for episodes:
    /// a file without a season and episode number (a film) has no "next".
    public static func after(_ file: TorrentFile, in files: [TorrentFile]) -> NextEpisode? {
        guard Torrent.episodeLabel(file.path) != nil else { return nil }
        let videos = files.filter(\.isVideo).sorted { $0.path.localizedStandardCompare($1.path) == .orderedAscending }
        guard let i = videos.firstIndex(where: { $0.id == file.id }), i + 1 < videos.count else { return nil }
        let next = videos[i + 1]
        guard Torrent.episodeLabel(next.path) != nil else { return nil }
        return NextEpisode(fileIndex: next.id, title: next.name, path: next.path)
    }
}

/// One card in Continue Watching: resume something, or start the next episode of a show.
public struct UpNextItem: Identifiable, Hashable, Sendable {
    public var id: String { group }
    /// One card per torrent: the show, or the film.
    public let group: String
    /// The record the card comes from: what was watched last.
    public let record: PlaybackProgress
    /// Every record behind this card, so removing the card removes the whole show.
    public let keys: [String]
    /// True when the last episode was finished and this card starts the one after it.
    public let isNextEpisode: Bool

    public var source: MediaSource {
        guard isNextEpisode, let next = record.next, case let .torrent(hash, _) = record.source else { return record.source }
        return .torrent(hash: hash, fileIndex: next.fileIndex)
    }

    public var fileName: String { isNextEpisode ? record.next?.title ?? record.title : record.title }

    /// 0…1, for the progress bar. A next episode hasn't been started.
    public var fraction: Double { isNextEpisode ? 0 : record.fraction }
}

public enum UpNext {
    /// Continue Watching, newest first: per show, the episode in progress, or the next one after a
    /// finished episode. Shows that are finished, and things only glanced at, are left out.
    public static func items(from records: [PlaybackProgress], limit: Int = 30) -> [UpNextItem] {
        var groups: [String: [PlaybackProgress]] = [:]
        var order: [String] = []
        for r in records.filter({ !$0.deleted }).sorted(by: { $0.updatedAt > $1.updatedAt }) {
            let g = group(of: r)
            if groups[g] == nil { order.append(g) }
            groups[g, default: []].append(r)
        }
        var items: [UpNextItem] = []
        for g in order {
            let rs = groups[g]!
            // Newest record that gives a card: so a few seconds of a later episode doesn't hide one
            // that's half watched.
            for r in rs {
                if r.isResumable {
                    items.append(UpNextItem(group: g, record: r, keys: rs.map(\.key), isNextEpisode: false))
                    break
                }
                if r.isFinished {
                    if r.next != nil {
                        items.append(UpNextItem(group: g, record: r, keys: rs.map(\.key), isNextEpisode: true))
                    }
                    break // finished the last episode (or a film): nothing to offer
                }
            }
            if items.count == limit { break }
        }
        return items
    }

    static func group(of r: PlaybackProgress) -> String { group(of: r.source) }

    static func group(of source: MediaSource) -> String {
        if case let .torrent(hash, _) = source { return "torrent:\(hash.lowercased())" }
        return source.key
    }
}
