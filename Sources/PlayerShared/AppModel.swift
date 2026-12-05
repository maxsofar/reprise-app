import Foundation
import Observation
import PlayerCore
#if canImport(UIKit)
import UIKit
#endif

/// What a player window plays. Codable so SwiftUI can restore player windows.
public struct PlayRequest: Codable, Hashable, Sendable {
    public var source: MediaSource
    public var fileName: String
    public var collectionTitle: String?
    /// The episode after this one, saved with the progress so Continue Watching can offer it.
    public var next: NextEpisode?

    public init(source: MediaSource, fileName: String, collectionTitle: String? = nil, next: NextEpisode? = nil) {
        self.source = source
        self.fileName = fileName
        self.collectionTitle = collectionTitle
        self.next = next
    }
}

/// App-wide state shared by the library window and all player windows.
@MainActor @Observable
public final class AppModel {
    public static let shared = AppModel()

    public private(set) var serverAddress: String
    public private(set) var username: String
    private var password: String

    public var torrents: [Torrent] = []
    /// Full details (with file lists) fetched via `get`, keyed by hash.
    public var details: [String: Torrent] = [:]
    public var loadingDetails: Set<String> = []
    public var isRefreshing = false
    public var errorMessage: String?
    public var serverVersion: String?
    /// Every file in progress, for the progress shown next to files on a torrent's page.
    public var continueWatching: [PlaybackProgress] = []
    /// Continue Watching cards: one per show or film, moving on to the next episode.
    public var upNext: [UpNextItem] = []
    /// Every saved position, newest first: for the tracks chosen earlier in a show.
    public private(set) var progressRecords: [PlaybackProgress] = []

    public let store: SyncingProgressStore
    public private(set) var syncAddress: String
    private var syncToken: String
    public private(set) var syncState: SyncState = .off
    public let deviceID: String
    public let deviceName: String

    private let defaults = UserDefaults.standard

    private init() {
        serverAddress = defaults.string(forKey: "serverAddress") ?? ""
        username = defaults.string(forKey: "serverUsername") ?? ""
        password = Keychain.password(account: defaults.string(forKey: "serverUsername") ?? "") ?? ""
        if let id = defaults.string(forKey: "deviceID") {
            deviceID = id
        } else {
            deviceID = UUID().uuidString
            defaults.set(deviceID, forKey: "deviceID")
        }
        deviceName = Self.currentDeviceName()
        store = SyncingProgressStore(local: LocalProgressStore(fileURL: LocalProgressStore.defaultURL()),
                                     stateURL: SyncingProgressStore.defaultStateURL())
        syncAddress = defaults.string(forKey: "syncAddress") ?? ""
        syncToken = Keychain.password(account: "token", service: Keychain.syncServer) ?? ""
        audioLanguage = defaults.string(forKey: "audioLanguage")
        subtitleLanguage = defaults.string(forKey: "subtitleLanguage")
        Task { await startSync() }
    }

    // MARK: Sync

    public static let defaultSyncPort = 8095

    public var syncConfig: SyncServerConfig? {
        guard let url = TorrServerConfig.normalizedURL(from: syncAddress, defaultPort: Self.defaultSyncPort) else { return nil }
        return SyncServerConfig(baseURL: url, token: syncToken.isEmpty ? nil : syncToken)
    }

    public var catalogClient: CatalogClient? {
        guard let syncConfig else { return nil }
        return CatalogClient(config: syncConfig)
    }

    private func startSync() async {
        await store.setHandlers(
            onChange: { await AppModel.shared.refreshContinueWatching() },
            onState: { state in await MainActor.run { AppModel.shared.syncState = state } }
        )
        await store.configure(syncConfig)
        syncState = await store.syncNow()
        await store.startLive()
        await refreshContinueWatching()
    }

    /// Tests the sync server first; settings are only kept if it answers. Empty address turns sync off.
    public func updateSync(address: String, token: String) async throws {
        let trimmed = address.trimmingCharacters(in: .whitespaces)
        if !trimmed.isEmpty {
            guard let url = TorrServerConfig.normalizedURL(from: trimmed, defaultPort: Self.defaultSyncPort) else {
                throw URLError(.badURL)
            }
            let client = SyncClient(config: SyncServerConfig(baseURL: url, token: token.isEmpty ? nil : token))
            _ = try await client.health()
            _ = try await client.pull(since: Int.max) // checks the token without downloading anything
        }
        syncAddress = trimmed
        syncToken = token
        defaults.set(trimmed, forKey: "syncAddress")
        Keychain.setPassword(token, account: "token", service: Keychain.syncServer)
        await startSync()
    }

    /// Before resuming, fetch the latest position from other devices, but never hold up
    /// playback for more than a moment.
    public func syncBeforePlay() async {
        guard syncConfig != nil else { return }
        let store = self.store
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await store.syncNow() }
            group.addTask { try? await Task.sleep(for: .seconds(2.5)) }
            await group.next()
            group.cancelAll()
        }
    }

    public func syncNow() async {
        syncState = await store.syncNow()
        await refreshContinueWatching()
    }

    // MARK: Languages

    /// Audio language to pick when a file has it (ISO 639-1); nil plays the file's default track.
    public var audioLanguage: String? {
        didSet { defaults.set(audioLanguage, forKey: "audioLanguage") }
    }
    /// Subtitles to show when a file has them (ISO 639-1); nil shows none (forced subtitles still
    /// appear, as the player decides).
    public var subtitleLanguage: String? {
        didSet { defaults.set(subtitleLanguage, forKey: "subtitleLanguage") }
    }

    // MARK: Finding servers

    /// Servers found by the last network scan, in the order they answered.
    public private(set) var discovered: [DiscoveredServer] = []
    public private(set) var isScanning = false
    /// Whether a scan has finished since launch, so "nothing found" can be told apart from "not looked".
    public private(set) var hasScanned = false

    /// Looks for TorrServer and player-sync on this device's network. Returns what was found.
    @discardableResult
    public func scanNetwork() async -> [DiscoveredServer] {
        guard !isScanning else { return discovered }
        isScanning = true
        discovered = []
        defer { isScanning = false; hasScanned = true }
        for await server in ServerDiscovery.scan() where !discovered.contains(server) {
            discovered.append(server)
        }
        return discovered
    }

    public var config: TorrServerConfig? {
        guard let url = TorrServerConfig.normalizedURL(from: serverAddress) else { return nil }
        return TorrServerConfig(baseURL: url, username: username, password: password)
    }

    public var client: TorrServerClient? { config.map { TorrServerClient(config: $0) } }

    public var isConfigured: Bool { config != nil }

    // MARK: Server settings

    /// Tests the connection first; settings are only kept if the server answers.
    public func updateServer(address: String, username: String, password: String) async throws -> String {
        guard let url = TorrServerConfig.normalizedURL(from: address) else {
            throw URLError(.badURL)
        }
        let candidate = TorrServerClient(config: TorrServerConfig(baseURL: url, username: username, password: password))
        let version = try await candidate.echo()
        serverAddress = address
        self.username = username
        self.password = password
        defaults.set(address, forKey: "serverAddress")
        defaults.set(username, forKey: "serverUsername")
        Keychain.setPassword(password, account: username)
        serverVersion = version
        details = [:]
        await refresh()
        return version
    }

    // MARK: Library

    public func refresh() async {
        guard let client else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        do {
            if serverVersion == nil { serverVersion = try? await client.echo() }
            torrents = try await client.list().sorted { ($0.timestamp ?? 0) > ($1.timestamp ?? 0) }
            errorMessage = nil
        } catch {
            errorMessage = "Can't reach TorrServer: \(error.localizedDescription)" + Self.localNetworkHint(error)
        }
        await refreshContinueWatching()
    }

    /// macOS and iPadOS block LAN access until the user allows the app under Local Network privacy, and
    /// report it as "not connected to the internet".
    public static func localNetworkHint(_ error: Error) -> String {
        guard (error as? URLError)?.code == .notConnectedToInternet else { return "" }
        #if os(macOS)
        return " If the server is on your local network, allow Player in System Settings → Privacy & Security → Local Network."
        #else
        return " If the server is on your local network, allow Player in Settings → Privacy & Security → Local Network."
        #endif
    }

    private static func currentDeviceName() -> String {
        #if os(macOS)
        return Host.current().localizedName ?? "Mac"
        #else
        return UIDevice.current.name
        #endif
    }

    public func refreshContinueWatching() async {
        let records = (try? await store.recent(limit: 2000)) ?? []
        progressRecords = records
        // Leaving out what this device can't open: the TV's own files and shares, another computer's files.
        let openable = records.filter { LocalAccess.isOpenable($0.source) }
        continueWatching = openable.filter(\.isResumable)
        upNext = UpNext.items(from: openable)
    }

    /// What to play for a torrent file, with the episode after it.
    public func playRequest(torrent: Torrent, file: TorrentFile) -> PlayRequest {
        PlayRequest(source: .torrent(hash: torrent.hash, fileIndex: file.id), fileName: file.name,
                    collectionTitle: torrent.info.title, next: NextEpisode.after(file, in: files(for: torrent)))
    }

    /// What to play for a Continue Watching card. The player looks up the episode after a next
    /// episode itself, once it's playing.
    public func playRequest(for item: UpNextItem) -> PlayRequest {
        PlayRequest(source: item.source, fileName: item.fileName,
                    collectionTitle: titleInfo(for: item.record)?.title ?? item.record.collectionTitle,
                    next: item.isNextEpisode ? nil : item.record.next)
    }

    public func loadDetails(for hash: String) async {
        guard let client, !loadingDetails.contains(hash) else { return }
        loadingDetails.insert(hash)
        defer { loadingDetails.remove(hash) }
        do {
            // Stored-only torrents need waking before the server knows their files.
            details[hash] = try await client.activate(hash: hash)
        } catch {
            errorMessage = "Couldn't load files: \(error.localizedDescription)"
        }
    }

    public func files(for torrent: Torrent) -> [TorrentFile] {
        let files = details[torrent.hash]?.files ?? torrent.files
        return files.sorted { $0.path.localizedStandardCompare($1.path) == .orderedAscending }
    }

    public func add(link: String) async {
        guard let client else { return }
        do {
            let torrent = try await client.add(link: link)
            details[torrent.hash] = torrent
            await refresh()
        } catch {
            errorMessage = "Couldn't add torrent: \(error.localizedDescription)"
        }
    }

    public func remove(_ torrent: Torrent) async {
        guard let client else { return }
        do {
            try await client.remove(hash: torrent.hash)
            await refresh()
        } catch {
            errorMessage = "Couldn't remove torrent: \(error.localizedDescription)"
        }
    }

    public func progress(for source: MediaSource) -> PlaybackProgress? {
        continueWatching.first { $0.key == source.key }
    }

    public func forget(_ progress: PlaybackProgress) async {
        try? await store.remove(key: progress.key)
        await refreshContinueWatching()
    }

    /// Removes a whole show (every episode's progress) from Continue Watching.
    public func forget(_ item: UpNextItem) async {
        for key in item.keys { try? await store.remove(key: key) }
        await refreshContinueWatching()
    }
}
