import Foundation

/// A file in a sync folder: its name and a tag that changes whenever its contents do.
public struct SyncFolderEntry: Equatable, Sendable {
    public let name: String
    public let tag: String
    public init(name: String, tag: String) { self.name = name; self.tag = tag }
}

/// A folder of small files somewhere online: what folder sync needs from a WebDAV folder or Google Drive.
public protocol SyncFolder: Sendable {
    /// The files in the folder. Creates the folder when it isn't there.
    func list() async throws -> [SyncFolderEntry]
    /// A file's contents, or nil when there's no such file.
    func get(_ name: String) async throws -> Data?
    func put(_ name: String, _ data: Data) async throws
}

/// Sync through a folder. Each device writes one file of its own, `progress-<device>.json`, with
/// every record it has saved, so two devices never write the same file; each reads the others'
/// files when they change and keeps the newest copy of every record, the same rule as the sync
/// server's. Nothing waits for changes: they're looked for every minute or so while the app is
/// open, and before playing. The TV's files work the same way; records other than playback
/// positions (its online library) are skipped here.
public actor FolderSyncTransport: SyncTransport {
    public nonisolated let id: String
    public nonisolated var waits: Bool { false }

    private let folder: any SyncFolder
    private let deviceID: String
    private let deviceName: String
    private var ownName: String { "progress-\(deviceID).json" }

    /// What this device's file holds; read from the folder before the first write.
    private var own: [String: PlaybackProgress]?
    /// Each file's tag when it was last read, so a file is read again only once it has changed.
    private var seen: [String: String] = [:]

    public init(folder: any SyncFolder, id: String, deviceID: String, deviceName: String) {
        self.id = id
        self.folder = folder
        self.deviceID = deviceID
        self.deviceName = deviceName
    }

    public func check() async throws {
        _ = try await folder.list()
    }

    public func send(_ records: [PlaybackProgress]) async throws -> Bool {
        var mine: [String: PlaybackProgress]
        if let own {
            mine = own
        } else {
            let existing = try await folder.get(ownName).flatMap(Self.records(in:)) ?? []
            mine = Dictionary(existing.map { ($0.key, $0) }, uniquingKeysWith: { a, b in PlaybackProgress.newest(a, b)! })
        }
        for r in records { mine[r.key] = PlaybackProgress.newest(mine[r.key], r) }
        own = mine
        struct File: Encodable { let version = 1; let deviceID: String; let deviceName: String; let records: [PlaybackProgress] }
        let data = try ProgressCoding.encoder.encode(File(deviceID: deviceID, deviceName: deviceName, records: Array(mine.values)))
        try await folder.put(ownName, data)
        return true
    }

    public func fetch(since: Int, wait: Int) async throws -> (seq: Int, records: [PlaybackProgress]) {
        var out: [PlaybackProgress] = []
        for entry in try await folder.list() where entry.name.hasPrefix("progress-") && entry.name.hasSuffix(".json") {
            // This device's own file is read once, before it has written; after that it holds nothing new.
            if seen[entry.name] == entry.tag || (entry.name == ownName && own != nil) { continue }
            guard let data = try await folder.get(entry.name),
                  let records = Self.records(in: data) else { continue } // half-written or newer: skipped until it changes
            if entry.name == ownName, own == nil {
                own = Dictionary(records.map { ($0.key, $0) }, uniquingKeysWith: { a, b in PlaybackProgress.newest(a, b)! })
            }
            out += records
            seen[entry.name] = entry.tag
        }
        return (0, out)
    }

    /// A device file's playback positions, record by record so one it can't read doesn't stop the rest.
    static func records(in data: Data) -> [PlaybackProgress]? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let raw = obj["records"] as? [Any] else { return nil }
        let decoder = ProgressCoding.decoder
        return raw.compactMap { item in
            guard let d = try? JSONSerialization.data(withJSONObject: item) else { return nil }
            return try? decoder.decode(PlaybackProgress.self, from: d)
        }
    }
}
