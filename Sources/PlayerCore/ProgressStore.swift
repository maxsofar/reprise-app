import Foundation

/// One saved playback position. This is the record every device reads and writes, both in the
/// local cache and on the sync server.
public struct PlaybackProgress: Codable, Hashable, Identifiable, Sendable {
    public var id: String { key }

    public var key: String
    public var source: MediaSource
    public var title: String
    /// Torrent title, for "Continue watching" when the file name alone is cryptic.
    public var collectionTitle: String?
    public var position: Double
    public var duration: Double
    public var updatedAt: Date
    public var deviceID: String
    public var deviceName: String
    /// Removed from Continue Watching. Kept (as a tombstone) so the removal reaches every device.
    public var deleted: Bool
    /// The episode after this one in the same torrent, so any device can offer it once this one is
    /// finished without first fetching the torrent's file list.
    public var next: NextEpisode?
    /// Audio and subtitle tracks chosen while watching, for the next episodes of the show.
    public var audio: TrackPick?
    public var subtitles: TrackPick?

    public init(source: MediaSource, title: String, collectionTitle: String? = nil,
                position: Double, duration: Double, updatedAt: Date = Date(),
                deviceID: String, deviceName: String, deleted: Bool = false, next: NextEpisode? = nil,
                audio: TrackPick? = nil, subtitles: TrackPick? = nil) {
        self.key = source.key
        self.source = source
        self.title = title
        self.collectionTitle = collectionTitle
        self.position = position
        self.duration = duration
        self.updatedAt = updatedAt
        self.deviceID = deviceID
        self.deviceName = deviceName
        self.deleted = deleted
        self.next = next
        self.audio = audio
        self.subtitles = subtitles
    }

    enum CodingKeys: String, CodingKey {
        case key, source, title, collectionTitle, position, duration, updatedAt, deviceID, deviceName, deleted, next, audio, subtitles
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        key = try c.decode(String.self, forKey: .key)
        source = try c.decode(MediaSource.self, forKey: .source)
        title = try c.decode(String.self, forKey: .title)
        collectionTitle = try c.decodeIfPresent(String.self, forKey: .collectionTitle)
        position = try c.decode(Double.self, forKey: .position)
        duration = try c.decode(Double.self, forKey: .duration)
        updatedAt = try c.decode(Date.self, forKey: .updatedAt)
        deviceID = try c.decode(String.self, forKey: .deviceID)
        deviceName = try c.decode(String.self, forKey: .deviceName)
        deleted = try c.decodeIfPresent(Bool.self, forKey: .deleted) ?? false
        next = try c.decodeIfPresent(NextEpisode.self, forKey: .next)
        audio = try c.decodeIfPresent(TrackPick.self, forKey: .audio)
        subtitles = try c.decodeIfPresent(TrackPick.self, forKey: .subtitles)
    }

    public var fraction: Double { duration > 0 ? min(max(position / duration, 0), 1) : 0 }

    /// Treat the last ~5% (credits) as finished.
    public var isFinished: Bool { duration > 0 && fraction >= 0.95 }

    /// Worth offering "Resume from…": past the first 30 s, not finished, not removed.
    public var isResumable: Bool { !deleted && position >= 30 && !isFinished }

    /// Where to start when resuming: a few seconds early so the viewer gets context back.
    public var resumePosition: Double { max(0, position - 5) }

    /// Conflict rule between devices: the most recent write wins.
    public static func newest(_ a: PlaybackProgress?, _ b: PlaybackProgress?) -> PlaybackProgress? {
        switch (a, b) {
        case let (a?, b?): a.updatedAt >= b.updatedAt ? a : b
        case let (a?, nil): a
        case let (nil, b?): b
        case (nil, nil): nil
        }
    }
}

/// JSON coding shared by the local cache and the sync server: dates are milliseconds since
/// 1970 (what the server compares), and older ISO-8601 files still load.
public enum ProgressCoding {
    public static var encoder: JSONEncoder {
        let e = JSONEncoder()
        e.dateEncodingStrategy = .millisecondsSince1970
        e.outputFormatting = [.sortedKeys]
        return e
    }

    public static var decoder: JSONDecoder {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .custom { decoder in
            let c = try decoder.singleValueContainer()
            if let ms = try? c.decode(Double.self) { return Date(timeIntervalSince1970: ms / 1000) }
            let s = try c.decode(String.self)
            if let date = ISO8601DateFormatter().date(from: s) { return date }
            throw DecodingError.dataCorruptedError(in: c, debugDescription: "Unrecognised date \(s)")
        }
        return d
    }
}

public protocol ProgressStore: Sendable {
    func progress(for key: String) async throws -> PlaybackProgress?
    /// Saves unless the store already holds a newer record for the same key.
    func save(_ progress: PlaybackProgress) async throws
    func remove(key: String) async throws
    /// Most recently updated first; removed entries excluded.
    func recent(limit: Int) async throws -> [PlaybackProgress]
}

/// Device-local store: a JSON file. On its own it's a single-device store; under
/// `SyncingProgressStore` it's the offline cache.
public actor LocalProgressStore: ProgressStore {
    private let fileURL: URL
    private var records: [String: PlaybackProgress]

    public init(fileURL: URL) {
        self.fileURL = fileURL
        if let data = try? Data(contentsOf: fileURL),
           let list = try? ProgressCoding.decoder.decode([PlaybackProgress].self, from: data) {
            records = Dictionary(list.map { ($0.key, $0) }, uniquingKeysWith: { PlaybackProgress.newest($0, $1)! })
        } else {
            records = [:]
        }
    }

    public static func defaultURL(appName: String = "Player") -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent(appName, isDirectory: true).appendingPathComponent("progress.json")
    }

    public func progress(for key: String) async throws -> PlaybackProgress? {
        records[key].flatMap { $0.deleted ? nil : $0 }
    }

    public func save(_ progress: PlaybackProgress) async throws {
        records[progress.key] = PlaybackProgress.newest(records[progress.key], progress)
        try persist()
    }

    public func remove(key: String) async throws {
        _ = try tombstone(key: key)
    }

    public func recent(limit: Int) async throws -> [PlaybackProgress] {
        Array(records.values.filter { !$0.deleted }.sorted { $0.updatedAt > $1.updatedAt }.prefix(limit))
    }

    // MARK: For syncing

    /// Marks a record removed (now), returning the tombstone to send to other devices.
    func tombstone(key: String, at date: Date = Date()) throws -> PlaybackProgress? {
        guard var r = records[key], !r.deleted else { return nil }
        r.deleted = true
        r.updatedAt = date
        records[key] = r
        try persist()
        return r
    }

    /// Any record, including tombstones.
    func record(for key: String) -> PlaybackProgress? { records[key] }

    var allKeys: [String] { Array(records.keys) }

    /// Applies records from other devices (newest wins). Returns true if anything changed.
    func merge(_ incoming: [PlaybackProgress]) throws -> Bool {
        var changed = false
        for r in incoming {
            let winner = PlaybackProgress.newest(records[r.key], r)
            if winner != records[r.key] {
                records[r.key] = winner
                changed = true
            }
        }
        if changed { try persist() }
        return changed
    }

    private func persist() throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try ProgressCoding.encoder.encode(Array(records.values)).write(to: fileURL, options: .atomic)
    }
}
