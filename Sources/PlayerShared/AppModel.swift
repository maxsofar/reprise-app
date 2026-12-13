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
    /// How progress syncs: through the sync server, a WebDAV folder, or not at all.
    public private(set) var syncKind: SyncKind
    public private(set) var folderAddress: String
    public private(set) var folderUser: String
    private var folderPassword: String
    /// Google sign-in for Drive sync, with the OAuth client this app was built with (none: Drive isn't offered).
    public let googleSignIn = GoogleSignIn(
        clientID: Bundle.main.object(forInfoDictionaryKey: "GoogleClientID") as? String ?? "",
        clientSecret: Bundle.main.object(forInfoDictionaryKey: "GoogleClientSecret") as? String ?? "")
    /// The Google account progress syncs through, when signed in; empty if Google didn't say.
    public private(set) var driveEmail: String
    private var driveRefresh: String
    public var driveSignedIn: Bool { !driveRefresh.isEmpty }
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
        let savedSyncAddress = defaults.string(forKey: "syncAddress") ?? ""
        syncAddress = savedSyncAddress
        syncToken = Keychain.password(account: "token", service: Keychain.syncServer) ?? ""
        folderAddress = defaults.string(forKey: "folderAddress") ?? ""
        folderUser = defaults.string(forKey: "folderUser") ?? ""
        folderPassword = Keychain.password(account: "folder", service: Keychain.syncFolder) ?? ""
        driveEmail = defaults.string(forKey: "driveEmail") ?? ""
        driveRefresh = Keychain.password(account: "refresh", service: Keychain.googleDrive) ?? ""
        let savedKind = defaults.string(forKey: "syncKind").flatMap(SyncKind.init(rawValue:))
        syncKind = savedKind ?? (savedSyncAddress.isEmpty ? .off : .server)
        audioLanguage = defaults.string(forKey: "audioLanguage")
        subtitleLanguage = defaults.string(forKey: "subtitleLanguage")
        contentLanguage = defaults.string(forKey: "contentLanguage")
        Task { await startSync() }
    }

    // MARK: Sync

    public static let defaultSyncPort = 8095

    public var syncConfig: SyncServerConfig? {
        guard let url = TorrServerConfig.normalizedURL(from: syncAddress, defaultPort: Self.defaultSyncPort) else { return nil }
        return SyncServerConfig(baseURL: url, token: syncToken.isEmpty ? nil : syncToken)
    }

    public var folderConfig: WebDavConfig? {
        WebDavConfig.normalizedURL(from: folderAddress).map { WebDavConfig(folderURL: $0, user: folderUser, password: folderPassword) }
    }

    /// Where progress syncs now, or nil: it stays on this device.
    private var syncTransport: (any SyncTransport)? {
        switch syncKind {
        case .off: nil
        case .server: syncConfig.map { SyncClient(config: $0) }
        case .folder: folderConfig.map { WebDavTransport(config: $0, deviceID: deviceID, deviceName: deviceName) }
        case .drive: driveTransport(refreshToken: driveRefresh, email: driveEmail)
        }
    }

    private func driveTransport(refreshToken: String, email: String) -> FolderSyncTransport? {
        guard !refreshToken.isEmpty, googleSignIn.configured else { return nil }
        return FolderSyncTransport(signIn: googleSignIn, refreshToken: refreshToken, account: email.isEmpty ? "account" : email,
                                   deviceID: deviceID, deviceName: deviceName)
    }

    public var syncOn: Bool { syncTransport != nil }

    private func startSync() async {
        await store.setHandlers(
            onChange: { await AppModel.shared.refreshContinueWatching() },
            onState: { state in await MainActor.run { AppModel.shared.syncState = state } }
        )
        await store.configure(transport: syncTransport)
        syncState = await store.syncNow()
        await store.startLive()
        await refreshContinueWatching()
    }

    /// Tests the sync server first; settings are only kept if it answers, and progress then syncs
    /// through it. Empty address turns sync off.
    public func updateSync(address: String, token: String) async throws {
        let trimmed = address.trimmingCharacters(in: .whitespaces)
        if !trimmed.isEmpty {
            guard let url = TorrServerConfig.normalizedURL(from: trimmed, defaultPort: Self.defaultSyncPort) else {
                throw URLError(.badURL)
            }
            try await SyncClient(config: SyncServerConfig(baseURL: url, token: token.isEmpty ? nil : token)).check()
        }
        syncAddress = trimmed
        syncToken = token
        defaults.set(trimmed, forKey: "syncAddress")
        Keychain.setPassword(token, account: "token", service: Keychain.syncServer)
        await apply(trimmed.isEmpty ? .off : .server)
    }

    /// Checks the folder can be read (making it when it isn't there) before saving, and syncs
    /// through it. Empty address turns sync off.
    public func updateSyncFolder(address: String, user: String, password: String) async throws {
        let trimmed = address.trimmingCharacters(in: .whitespaces)
        let name = user.trimmingCharacters(in: .whitespaces)
        if !trimmed.isEmpty {
            guard let url = WebDavConfig.normalizedURL(from: trimmed) else { throw URLError(.badURL) }
            try await WebDavTransport(config: WebDavConfig(folderURL: url, user: name, password: password),
                                      deviceID: deviceID, deviceName: deviceName).check()
        }
        folderAddress = trimmed
        folderUser = name
        folderPassword = password
        defaults.set(trimmed, forKey: "folderAddress")
        defaults.set(name, forKey: "folderUser")
        Keychain.setPassword(password, account: "folder", service: Keychain.syncFolder)
        await apply(trimmed.isEmpty ? .off : .folder)
    }

    /// Waits for the viewer to enter `code` at Google, checks the Drive folder can be read, and
    /// syncs through it.
    public func finishDriveSignIn(_ code: GoogleSignIn.DeviceCode) async throws {
        let account = try await googleSignIn.finish(code)
        try await driveTransport(refreshToken: account.refreshToken, email: account.email ?? "")?.check()
        let previous = driveRefresh
        driveRefresh = account.refreshToken
        driveEmail = account.email ?? ""
        Keychain.setPassword(driveRefresh, account: "refresh", service: Keychain.googleDrive)
        defaults.set(driveEmail, forKey: "driveEmail")
        if !previous.isEmpty, previous != driveRefresh { await googleSignIn.revoke(previous) }
        await apply(.drive)
    }

    /// Syncs through Google Drive again, signed in as before.
    public func useDrive() async {
        await apply(.drive)
    }

    /// Forgets the Google account here and at Google; sync turns off if it went through Drive.
    public func signOutOfDrive() async {
        let token = driveRefresh
        driveRefresh = ""
        driveEmail = ""
        Keychain.setPassword("", account: "refresh", service: Keychain.googleDrive)
        defaults.removeObject(forKey: "driveEmail")
        if syncKind == .drive { await apply(.off) }
        await googleSignIn.revoke(token)
    }

    /// Keeps progress on this device only; the server's and the folder's settings stay, to turn back on.
    public func turnSyncOff() async {
        await apply(.off)
    }

    /// The saved folder password, for a Save that leaves the field empty.
    public var currentFolderPassword: String { folderPassword }
    public var currentPassword: String { password }
    public var currentSyncToken: String { syncToken }

    private func apply(_ kind: SyncKind) async {
        syncKind = kind
        defaults.set(kind.rawValue, forKey: "syncKind")
        await startSync()
    }

    /// Before resuming, fetch the latest position from other devices, but never hold up
    /// playback for more than a moment.
    public func syncBeforePlay() async {
        guard syncOn else { return }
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

    /// The language titles and descriptions are shown in: nil is Automatic (the device's), else an ISO 639-1 code. Changing it reloads the library.
    public var contentLanguage: String? {
        didSet {
            guard contentLanguage != oldValue else { return }
            defaults.set(contentLanguage, forKey: "contentLanguage")
            FileArtStore.shared.reset()
            Task { await refresh() }
        }
    }
    @ObservationIgnored private let localizer = TitleLocalizer()
    @ObservationIgnored private var localizing: Task<Void, Never>?

    /// Swaps each library title's text for TMDB's in the content language: what's known comes at once,
    /// the rest as it arrives.
    private func localizeLibrary() {
        localizing?.cancel()
        guard let language = ContentLanguage.tmdb(for: contentLanguage) else { return }
        func apply(_ hash: String, _ found: LocalizedTitle) {
            if let i = torrents.firstIndex(where: { $0.hash == hash }) { torrents[i].info = torrents[i].info.localized(found) }
        }
        var missing: [(hash: String, id: Int, isSeries: Bool)] = []
        for t in torrents {
            guard let id = t.info.tmdbId else { continue }
            if let found = localizer.cached(id: id, isSeries: t.info.isSeries, language: language) { apply(t.hash, found) }
            else { missing.append((t.hash, id, t.info.isSeries)) }
        }
        guard !missing.isEmpty else { return }
        localizing = Task {
            for chunk in stride(from: 0, to: missing.count, by: 6) {
                let batch = missing[chunk..<min(chunk + 6, missing.count)]
                await withTaskGroup(of: (String, LocalizedTitle?).self) { group in
                    for m in batch {
                        group.addTask { (m.hash, await self.localizer.load(id: m.id, isSeries: m.isSeries, language: language)) }
                    }
                    for await (hash, found) in group {
                        if Task.isCancelled { return }
                        if let found { apply(hash, found) }
                    }
                }
            }
        }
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

    /// What TorrServer has; the library is these and the titles of the library folders.
    @ObservationIgnored private var serverTorrents: [Torrent] = []

    /// Puts the library folders' titles among the server's, newest first. A title the server has too stays the server's.
    public func mergeLibrary() {
        let onServer = Set(serverTorrents.compactMap { t in t.info.tmdbId.map { "\($0)-\(t.info.isSeries)" } })
        let files = LibraryFolders.shared.torrents().filter { t in !onServer.contains("\(t.info.tmdbId ?? 0)-\(t.info.isSeries)") }
        for t in files { details[t.hash] = t }
        torrents = (serverTorrents + files).sorted { ($0.timestamp ?? 0) > ($1.timestamp ?? 0) }
        localizeLibrary()
    }

    /// Scans the library folders now and again whenever they're changed.
    public func startLibraryFolders() {
        LibraryFolders.shared.onChange = { [weak self] in self?.mergeLibrary() }
        mergeLibrary()
        LibraryFolders.shared.scan()
    }

    public func refresh() async {
        LibraryFolders.shared.scan()
        guard let client else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        do {
            if serverVersion == nil { serverVersion = try? await client.echo() }
            serverTorrents = try await client.list()
            mergeLibrary()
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

    /// What a file's season and episode are read from: its path in the release (so a name like
    /// "Серия 04" takes its season from a "Season 2" folder), or on this device; else its name.
    /// The release's own file list comes first: records the TV wrote carry no paths.
    public func episodePath(source: MediaSource, fileName: String, next: NextEpisode? = nil) -> String {
        switch source {
        case let .torrent(hash, fileIndex):
            let torrent = details[hash] ?? torrents.first { $0.hash.lowercased() == hash.lowercased() }
            return torrent.flatMap { t in files(for: t).first { $0.id == fileIndex }?.path } ?? next?.episodePath ?? fileName
        case let .url(string):
            guard let url = URL(string: string), url.isFileURL else { return next?.episodePath ?? fileName }
            return next?.episodePath ?? url.path
        }
    }

    /// The path a Continue Watching card's episode is read from.
    public func episodePath(for item: UpNextItem) -> String {
        episodePath(source: item.source, fileName: item.fileName, next: item.isNextEpisode ? item.record.next : nil)
    }

    /// What to play for a Continue Watching card. The player looks up the episode after a next
    /// episode itself, once it's playing.
    public func playRequest(for item: UpNextItem) -> PlayRequest {
        PlayRequest(source: item.source, fileName: item.fileName,
                    collectionTitle: titleInfo(for: item.record)?.title ?? item.record.collectionTitle,
                    next: item.isNextEpisode ? nil : item.record.next)
    }

    /// What the player is titled: the film's or show's name rather than the release's file name.
    public func playerTitle(for request: PlayRequest) -> (title: String, subtitle: String?) {
        let file = (request.fileName as NSString).deletingPathExtension
        guard case let .torrent(hash, _) = request.source,
              let name = request.collectionTitle, !name.isEmpty else { return (file, request.collectionTitle) }
        let path = episodePath(source: request.source, fileName: request.fileName)
        if let n = Torrent.episodeNumber(path) { return (name, "Season \(n.season), Episode \(n.episode)") }
        // A pack of several films: the file says which one this is.
        let torrent = details[hash] ?? torrents.first { $0.hash.lowercased() == hash.lowercased() }
        let videos = torrent.map { files(for: $0).filter(\.isVideo).count } ?? 0
        return videos > 1 ? (file, name) : (name, nil)
    }

    public func loadDetails(for hash: String) async {
        if LibraryFolders.isHash(hash) { return }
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
        if LibraryFolders.isHash(torrent.hash) {
            errorMessage = "This title comes from a library folder: take the folder out of the library in Files."
            return
        }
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

/// How progress syncs between devices.
public enum SyncKind: String, Sendable, CaseIterable {
    case off, server, folder, drive
}
