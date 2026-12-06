import PlayerCore
import SwiftUI

/// The one button a title's page and the home hero lead with.
public struct MainAction {
    /// "Resume", "Play", "Play Next".
    public let title: String
    /// "S1 · E3 · 32 min left", "S1 · E4", or nil for a film from the start.
    public let detail: String?
    public let systemImage: String
    public let request: PlayRequest
}

/// Where a file stands for the viewer.
public enum WatchState: Equatable {
    case unwatched
    case inProgress(PlaybackProgress)
    case watched
}

extension Torrent {
    /// A series: from TMDB when Lampa added it, otherwise from the release name.
    public var isShow: Bool {
        info.isSeries || title.range(of: #"(?i)\bseason\b|сезон|\bS\d{2}\b"#, options: .regularExpression) != nil
    }
}

/// A video in one of a title's releases.
public struct ReleaseFile: Identifiable {
    public let torrent: Torrent
    public let file: TorrentFile
    public var id: String { "\(torrent.hash.lowercased()):\(file.id)" }
}

extension AppModel {
    /// Everything TorrServer holds of one show (a torrent per season, say): the entries with the same
    /// TMDB id. A film, or a show with no TMDB id, is its own release.
    public func releases(of torrent: Torrent) -> [Torrent] {
        guard torrent.isShow, let id = torrent.info.tmdbId else { return [torrent] }
        let others = torrents.filter { $0.isShow && $0.info.tmdbId == id && $0.hash != torrent.hash }
        return [torrent] + others
    }

    /// The library's titles: one torrent stands for each show, however many releases it has.
    public var titles: [Torrent] {
        var seen = Set<Int>()
        return torrents.filter { t in
            guard t.isShow, let id = t.info.tmdbId else { return true }
            return seen.insert(id).inserted
        }
    }

    public var shows: [Torrent] { titles.filter(\.isShow) }
    public var movies: [Torrent] { titles.filter { !$0.isShow } }

    public func torrent(hash: String) -> Torrent? { torrents.first { $0.hash == hash } }

    /// The Continue Watching card for this torrent, if there is one.
    public func upNext(for torrent: Torrent) -> UpNextItem? {
        let groups = Set(releases(of: torrent).map { "torrent:\($0.hash.lowercased())" })
        return upNext.first { groups.contains($0.group) }
    }

    public func watchState(_ source: MediaSource) -> WatchState {
        guard let r = progressRecords.first(where: { $0.key == source.key && !$0.deleted }) else { return .unwatched }
        if r.isFinished { return .watched }
        return r.isResumable ? .inProgress(r) : .unwatched
    }

    /// Resume where the viewer is, start the next episode, or play from the beginning.
    public func mainAction(for torrent: Torrent) -> MainAction? {
        if let item = upNext(for: torrent) {
            let episode = Torrent.episodeLabel(episodePath(for: item))
            if item.isNextEpisode {
                return MainAction(title: "Play", detail: episode, systemImage: "play.fill", request: playRequest(for: item))
            }
            let left = timeLeft(item.record.duration - item.record.position)
            return MainAction(title: "Resume", detail: [episode, left].compactMap { $0 }.joined(separator: " · "),
                              systemImage: "play.fill", request: playRequest(for: item))
        }
        guard let first = orderedVideos(group: torrent).first else { return nil }
        return MainAction(title: "Play", detail: Torrent.episodeLabel(first.file.path), systemImage: "play.fill",
                          request: playRequest(torrent: first.torrent, file: first.file))
    }

    /// Video files in watching order: by season and episode, then by name.
    public func orderedVideos(_ torrent: Torrent) -> [TorrentFile] {
        files(for: torrent).filter(\.isVideo).sorted(by: Self.watchingOrder)
    }

    /// The videos of all of a title's releases in watching order.
    public func orderedVideos(group torrent: Torrent) -> [ReleaseFile] {
        releases(of: torrent)
            .flatMap { t in files(for: t).filter(\.isVideo).map { ReleaseFile(torrent: t, file: $0) } }
            .sorted { Self.watchingOrder($0.file, $1.file) }
    }

    private static func watchingOrder(_ a: TorrentFile, _ b: TorrentFile) -> Bool {
        switch (Torrent.episodeNumber(a.path), Torrent.episodeNumber(b.path)) {
        case let (x?, y?) where x != y: return x < y
        case (_?, nil): return true
        case (nil, _?): return false
        default: return a.path.localizedStandardCompare(b.path) == .orderedAscending
        }
    }

    /// Home's hero carousel: what's being watched first, then the newest arrivals, each with a backdrop.
    public var carousel: [Torrent] {
        var seen = Set<String>()
        var list: [Torrent] = []
        for item in upNext {
            if case let .torrent(hash, _) = item.source,
               let t = torrents.first(where: { $0.hash.lowercased() == hash.lowercased() }) { list.append(t) }
        }
        list += torrents
        var shows = Set<Int>()
        list = list.filter { t in
            if t.isShow, let id = t.info.tmdbId, !shows.insert(id).inserted { return false }
            return t.info.backdropURL != nil && seen.insert(t.hash.lowercased()).inserted
        }
        if list.count > 7 { list = Array(list.prefix(7)) }
        if list.isEmpty, let first = torrents.first { return [first] }
        return list
    }

    /// The torrent to feature at the top of Home: what's being watched, else the newest arrival.
    public var featured: Torrent? {
        for item in upNext {
            if case let .torrent(hash, _) = item.source,
               let t = torrents.first(where: { $0.hash.lowercased() == hash.lowercased() }), t.info.backdropURL != nil {
                return t
            }
        }
        return torrents.first { $0.info.backdropURL != nil } ?? torrents.first
    }
}

extension UpNextItem {
    /// "S1 · E3 · 32 min left", "Up Next · S1 · E4", "32 min left"; the episode read from [path]
    /// (AppModel's `episodePath(for:)`), else from the file's name.
    public func cardLine(path: String? = nil) -> String {
        let episode = Torrent.episodeLabel(path ?? fileName)
        if isNextEpisode { return ["Up Next", episode].compactMap { $0 }.joined(separator: " · ") }
        return [episode, timeLeft(record.duration - record.position)].compactMap { $0 }.joined(separator: " · ")
    }
}
