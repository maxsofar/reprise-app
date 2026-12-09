import Foundation

/// A file inside a torrent, as reported by TorrServer (`file_stats`). `id` is 1-based and is
/// what TorrServer expects as `index` in `/stream` requests.
public struct TorrentFile: Codable, Hashable, Identifiable, Sendable {
    public let id: Int
    public let path: String
    public let length: Int64

    public init(id: Int, path: String, length: Int64) {
        self.id = id
        self.path = path
        self.length = length
    }

    public var name: String { (path as NSString).lastPathComponent }
    public var fileExtension: String { (path as NSString).pathExtension.lowercased() }
    public var isVideo: Bool { Self.videoExtensions.contains(fileExtension) }

    public static let videoExtensions: Set<String> = [
        "mkv", "mp4", "m4v", "mov", "avi", "ts", "m2ts", "mts", "webm",
        "wmv", "flv", "mpg", "mpeg", "vob", "ogv", "3gp",
    ]
}

/// A torrent known to TorrServer. Every status field is optional because TorrServer returns
/// different subsets depending on the torrent's state (in DB only, getting info, working, ...).
public struct Torrent: Decodable, Hashable, Identifiable, Sendable {
    public var id: String { hash }

    public let hash: String
    public let title: String
    public let poster: String?
    public let stat: Int?
    public let statString: String?
    public let torrentSize: Int64?
    public let loadedSize: Int64?
    public let preloadedBytes: Int64?
    public let preloadSize: Int64?
    public let downloadSpeed: Double?
    public let activePeers: Int?
    public let totalPeers: Int?
    public let connectedSeeders: Int?
    public let timestamp: Int64?
    public let files: [TorrentFile]
    /// Clean title, year and artwork (from Lampa's TMDB record when present, or TMDB in the chosen content language).
    public var info: TitleInfo

    public init(hash: String, title: String, files: [TorrentFile] = [], poster: String? = nil, data: String? = nil) {
        self.hash = hash
        self.title = title
        self.poster = poster
        self.files = files
        info = TitleInfo.parse(torrentTitle: title, poster: poster, data: data)
        stat = nil; statString = nil; torrentSize = nil; loadedSize = nil
        preloadedBytes = nil; preloadSize = nil; downloadSpeed = nil
        activePeers = nil; totalPeers = nil; connectedSeeders = nil; timestamp = nil
    }

    /// A title that isn't from TorrServer: one found in a library folder, with its info already known.
    public init(hash: String, title: String, files: [TorrentFile], info: TitleInfo, timestamp: Int64) {
        self.hash = hash
        self.title = title
        self.poster = info.posterURL?.absoluteString
        self.files = files
        self.info = info
        self.timestamp = timestamp
        stat = nil; statString = nil; torrentSize = nil; loadedSize = nil
        preloadedBytes = nil; preloadSize = nil; downloadSpeed = nil
        activePeers = nil; totalPeers = nil; connectedSeeders = nil
    }

    public var videoFiles: [TorrentFile] { files.filter(\.isVideo) }

    enum CodingKeys: String, CodingKey {
        case hash, title, name, poster, stat, data, timestamp
        case statString = "stat_string"
        case torrentSize = "torrent_size"
        case loadedSize = "loaded_size"
        case preloadedBytes = "preloaded_bytes"
        case preloadSize = "preload_size"
        case downloadSpeed = "download_speed"
        case activePeers = "active_peers"
        case totalPeers = "total_peers"
        case connectedSeeders = "connected_seeders"
        case fileStats = "file_stats"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        hash = try c.decode(String.self, forKey: .hash).lowercased()
        let title = try c.decodeIfPresent(String.self, forKey: .title)
        let name = try c.decodeIfPresent(String.self, forKey: .name)
        self.title = [title, name].compactMap { $0 }.first { !$0.isEmpty } ?? hash
        poster = try c.decodeIfPresent(String.self, forKey: .poster).flatMap { $0.isEmpty ? nil : $0 }
        stat = try c.decodeIfPresent(Int.self, forKey: .stat)
        statString = try c.decodeIfPresent(String.self, forKey: .statString)
        torrentSize = try c.decodeIfPresent(Int64.self, forKey: .torrentSize)
        loadedSize = try c.decodeIfPresent(Int64.self, forKey: .loadedSize)
        preloadedBytes = try c.decodeIfPresent(Int64.self, forKey: .preloadedBytes)
        preloadSize = try c.decodeIfPresent(Int64.self, forKey: .preloadSize)
        downloadSpeed = try c.decodeIfPresent(Double.self, forKey: .downloadSpeed)
        activePeers = try c.decodeIfPresent(Int.self, forKey: .activePeers)
        totalPeers = try c.decodeIfPresent(Int.self, forKey: .totalPeers)
        connectedSeeders = try c.decodeIfPresent(Int.self, forKey: .connectedSeeders)
        timestamp = try c.decodeIfPresent(Int64.self, forKey: .timestamp)

        let data = try c.decodeIfPresent(String.self, forKey: .data)
        info = TitleInfo.parse(torrentTitle: self.title, poster: poster, data: data)
        if let stats = try c.decodeIfPresent([TorrentFile].self, forKey: .fileStats), !stats.isEmpty {
            files = stats
        } else if let data {
            // Torrents stored in TorrServer's DB keep their file list in `data`, a JSON string
            // shaped like {"TorrServer":{"Files":[{"id":1,"path":"...","length":123}]}}.
            files = Self.filesFromStoredData(data)
        } else {
            files = []
        }
    }

    static func filesFromStoredData(_ data: String) -> [TorrentFile] {
        struct Stored: Decodable {
            struct Inner: Decodable { let Files: [TorrentFile]? }
            let TorrServer: Inner?
        }
        guard let bytes = data.data(using: .utf8),
              let stored = try? JSONDecoder().decode(Stored.self, from: bytes)
        else { return [] }
        return stored.TorrServer?.Files ?? []
    }
}

/// What the player is playing. The `key` is the identity used for progress sync, and it is
/// independent of the server address, so the same file matches on every device.
public enum MediaSource: Codable, Hashable, Sendable {
    case torrent(hash: String, fileIndex: Int)
    case url(String)

    public var key: String {
        switch self {
        case let .torrent(hash, fileIndex):
            return "torrent:\(hash.lowercased()):\(fileIndex)"
        case let .url(string):
            return "url:\(string)"
        }
    }
}
