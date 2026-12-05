import Foundation

public struct SyncServerConfig: Codable, Hashable, Sendable {
    public var baseURL: URL
    public var token: String?

    public init(baseURL: URL, token: String? = nil) {
        self.baseURL = baseURL
        self.token = token
    }
}

public enum SyncError: LocalizedError, Sendable {
    case unauthorized
    case badStatus(Int)
    case invalidResponse
    /// The server runs only the online catalog (started with --no-sync).
    case syncOff

    public var errorDescription: String? {
        switch self {
        case .unauthorized: "The sync server rejected the access token."
        case let .badStatus(code): "The sync server returned HTTP \(code)."
        case .invalidResponse: "Unexpected response from the sync server."
        case .syncOff: "That server doesn't sync progress (it was started with --no-sync)."
        }
    }
}

/// Where progress is synced: the sync server or a WebDAV folder. For both, the newest copy of a
/// record (by `updatedAt`) wins.
public protocol SyncTransport: Sendable {
    /// Which server or folder: a new one starts from scratch.
    var id: String { get }
    /// Whether `fetch` can wait for changes (a long poll); otherwise they're looked for now and then.
    var waits: Bool { get }
    /// Throws, with a message for the viewer, when it can't be reached or rejects the sign-in.
    func check() async throws
    /// Sends records; false when the other side had newer copies of some (worth fetching).
    func send(_ records: [PlaybackProgress]) async throws -> Bool
    /// Records changed after `since`, and the position to ask from next time.
    func fetch(since: Int, wait: Int) async throws -> (seq: Int, records: [PlaybackProgress])
}

/// Client for `sync-server/player_sync.py`.
public struct SyncClient: SyncTransport {
    public let config: SyncServerConfig
    private let session: URLSession

    public init(config: SyncServerConfig, session: URLSession = .shared) {
        self.config = config
        self.session = session
    }

    public struct Health: Decodable, Sendable {
        public let ok: Bool
        public let version: Int
        public let seq: Int
        /// Whether it syncs progress; a server from before it could be turned off doesn't say (it does).
        public let sync: Bool?
        /// Whether it also runs the online catalog (a separate setting, on the TV).
        public let catalog: Bool?
    }

    public var id: String { config.baseURL.absoluteString }
    public var waits: Bool { true }

    public func check() async throws {
        if try await health().sync == false { throw SyncError.syncOff }
        _ = try await pull(since: Int.max) // checks the token without downloading anything
    }

    public func send(_ records: [PlaybackProgress]) async throws -> Bool {
        try await push(records).accepted.count >= records.count
    }

    public func fetch(since: Int, wait: Int) async throws -> (seq: Int, records: [PlaybackProgress]) {
        try await pull(since: since, wait: wait)
    }

    public func health() async throws -> Health {
        let data = try await send(request("v1/health", timeout: 10))
        guard let h = try? JSONDecoder().decode(Health.self, from: data) else { throw SyncError.invalidResponse }
        return h
    }

    /// Sends records; returns the server's sequence number and the keys it kept (it drops
    /// records older than what it already has).
    public func push(_ records: [PlaybackProgress]) async throws -> (seq: Int, accepted: [String]) {
        var req = request("v1/progress", timeout: 20)
        req.httpMethod = "PUT"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let encoded = try ProgressCoding.encoder.encode(records)
        req.httpBody = Data(#"{"records":"#.utf8) + encoded + Data("}".utf8)
        struct Reply: Decodable { let seq: Int; let accepted: [String] }
        guard let r = try? JSONDecoder().decode(Reply.self, from: try await send(req)) else { throw SyncError.invalidResponse }
        return (r.seq, r.accepted)
    }

    /// Records changed after `since`. With `wait` > 0 the server holds the request until
    /// something changes or the wait runs out (long poll).
    public func pull(since: Int, wait: Int = 0) async throws -> (seq: Int, records: [PlaybackProgress]) {
        var comps = URLComponents(url: config.baseURL.appendingPathComponent("v1/progress"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "since", value: String(since)), URLQueryItem(name: "wait", value: String(wait))]
        var req = URLRequest(url: comps.url!, timeoutInterval: TimeInterval(wait + 15))
        if let token = config.token, !token.isEmpty { req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let data = try await send(req)

        // Decode record by record so one bad record (e.g. from a newer client) can't block sync.
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let seq = obj["seq"] as? Int, let raw = obj["records"] as? [Any] else { throw SyncError.invalidResponse }
        let decoder = ProgressCoding.decoder
        let records = raw.compactMap { item -> PlaybackProgress? in
            guard let d = try? JSONSerialization.data(withJSONObject: item) else { return nil }
            return try? decoder.decode(PlaybackProgress.self, from: d)
        }
        return (seq, records)
    }

    private func request(_ path: String, timeout: TimeInterval) -> URLRequest {
        var req = URLRequest(url: config.baseURL.appendingPathComponent(path), timeoutInterval: timeout)
        if let token = config.token, !token.isEmpty { req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        return req
    }

    private func send(_ req: URLRequest) async throws -> Data {
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else { throw SyncError.invalidResponse }
        if http.statusCode == 401 { throw SyncError.unauthorized }
        guard (200..<300).contains(http.statusCode) else { throw SyncError.badStatus(http.statusCode) }
        return data
    }
}

public enum SyncState: Equatable, Sendable {
    case off
    case syncing
    case synced(Date)
    case failed(String)

    public var description: String {
        switch self {
        case .off: "Off: progress stays on this device"
        case .syncing: "Syncing…"
        case let .synced(date): "Synced \(date.formatted(date: .omitted, time: .shortened))"
        case let .failed(message): "Offline: \(message)"
        }
    }
}

/// Progress store that works offline and syncs with the self-hosted server or a WebDAV folder:
/// - reads always come from the local cache, so the UI never waits on the network;
/// - writes land locally first and are queued until the other side has them;
/// - `startLive` keeps a long-poll open to the server, so a save on one device shows up on the
///   others within a second or two; a folder is looked at every minute instead.
public actor SyncingProgressStore: ProgressStore {
    private let local: LocalProgressStore
    private let stateURL: URL
    private var transport: (any SyncTransport)?
    /// A folder's file is written at most every `folderPushGap`; this is the write waiting its turn.
    private var laterPush: Task<Void, Never>?
    private var lastPush = Date.distantPast
    private static let folderPushGap: TimeInterval = 30
    private static let folderLookEvery: TimeInterval = 60

    private struct State: Codable {
        var server: String?
        var seq: Int = 0
        var pending: Set<String> = []
    }
    private var state: State
    public private(set) var syncState: SyncState = .off

    private var liveTask: Task<Void, Never>?
    private var onChange: (@Sendable () async -> Void)?
    private var onStateChange: (@Sendable (SyncState) async -> Void)?

    public init(local: LocalProgressStore, stateURL: URL) {
        self.local = local
        self.stateURL = stateURL
        state = (try? Data(contentsOf: stateURL)).flatMap { try? JSONDecoder().decode(State.self, from: $0) } ?? State()
    }

    public static func defaultStateURL(appName: String = "Player") -> URL {
        LocalProgressStore.defaultURL(appName: appName).deletingLastPathComponent().appendingPathComponent("sync-state.json")
    }

    /// `onChange`: records arrived from another device. `onState`: sync status changed.
    public func setHandlers(onChange: @escaping @Sendable () async -> Void,
                            onState: @escaping @Sendable (SyncState) async -> Void) {
        self.onChange = onChange
        self.onStateChange = onState
    }

    /// Switches to a sync server (or turns sync off with nil).
    public func configure(_ config: SyncServerConfig?) async {
        await configure(transport: config.map { SyncClient(config: $0) })
    }

    /// Switches servers or folders (or turns sync off with nil). A new one starts from scratch:
    /// everything local is queued for upload and everything remote is downloaded.
    public func configure(transport: (any SyncTransport)?) async {
        liveTask?.cancel()
        liveTask = nil
        laterPush?.cancel()
        laterPush = nil
        self.transport = transport
        let id = transport?.id
        if id != state.server {
            state.server = id
            state.seq = 0
            state.pending = id == nil ? [] : Set(await local.allKeys)
            persistState()
        }
        await setSyncState(transport == nil ? .off : .syncing)
    }

    // MARK: ProgressStore

    public func progress(for key: String) async throws -> PlaybackProgress? {
        try await local.progress(for: key)
    }

    public func save(_ progress: PlaybackProgress) async throws {
        try await local.save(progress)
        enqueue(progress.key)
        await pushSoon()
    }

    public func remove(key: String) async throws {
        guard try await local.tombstone(key: key) != nil else { return }
        enqueue(key)
        await pushSoon()
    }

    public func recent(limit: Int) async throws -> [PlaybackProgress] {
        try await local.recent(limit: limit)
    }

    // MARK: Sync

    /// Push queued changes, then pull everything new. Safe to call any time.
    @discardableResult
    public func syncNow() async -> SyncState {
        guard transport != nil else { return .off }
        laterPush?.cancel()
        laterPush = nil
        await pushPending()
        await pull(wait: 0)
        return syncState
    }

    /// Keeps looking for other devices' changes until `stopLive` or `configure`: a long poll to the
    /// server, or a look at the folder every minute. Retries with backoff when offline.
    public func startLive() {
        guard let transport, liveTask == nil else { return }
        let waits = transport.waits
        liveTask = Task { [weak self] in
            var backoff: UInt64 = 2
            while !Task.isCancelled {
                guard let self else { return }
                let ok = await self.pull(wait: waits ? 25 : 0)
                if Task.isCancelled { return }
                if ok {
                    backoff = 2
                    await self.pushPending()
                    if !waits { try? await Task.sleep(for: .seconds(Self.folderLookEvery)) }
                } else {
                    try? await Task.sleep(for: .seconds(Double(backoff)))
                    backoff = min(backoff * 2, 60)
                }
            }
        }
    }

    /// Stops looking for changes; a write still waiting its turn goes now (the app is being left).
    public func stopLive() {
        liveTask?.cancel()
        liveTask = nil
        if let waiting = laterPush {
            waiting.cancel()
            laterPush = nil
            Task { await pushPending() }
        }
    }

    public var pendingCount: Int { state.pending.count }

    private func enqueue(_ key: String) {
        guard transport != nil || state.server != nil else { return }
        state.pending.insert(key)
        persistState()
    }

    /// The server takes every save straight away. A folder's file is a whole file to upload each
    /// time, so while a video plays it's written at most every half minute.
    private func pushSoon() async {
        guard let transport else { return }
        if transport.waits { return await pushPending() }
        guard laterPush == nil else { return }
        let wait = lastPush.addingTimeInterval(Self.folderPushGap).timeIntervalSinceNow
        if wait <= 0 { return await pushPending() }
        laterPush = Task { [weak self] in
            try? await Task.sleep(for: .seconds(wait))
            guard !Task.isCancelled, let self else { return }
            await self.firePush()
        }
    }

    private func firePush() async {
        laterPush = nil
        await pushPending()
    }

    private func pushPending() async {
        guard let transport, !state.pending.isEmpty else { return }
        var batch: [PlaybackProgress] = []
        for key in state.pending {
            if let r = await local.record(for: key) { batch.append(r) }
        }
        lastPush = Date()
        do {
            let allTaken = try await transport.send(batch)
            // Records re-saved while the push was in flight stay queued.
            for sent in batch where await local.record(for: sent.key)?.updatedAt == sent.updatedAt {
                state.pending.remove(sent.key)
            }
            persistState()
            if !allTaken {
                // The other side had newer copies of some: fetch them.
                await pull(wait: 0)
            } else {
                await setSyncState(.synced(Date()))
            }
        } catch {
            await setSyncState(.failed(error.localizedDescription))
        }
    }

    @discardableResult
    private func pull(wait: Int) async -> Bool {
        guard let transport else { return false }
        let server = state.server
        do {
            let result = try await transport.fetch(since: state.seq, wait: wait)
            guard server == state.server else { return false } // switched servers meanwhile
            let changed = try await local.merge(result.records)
            state.seq = max(state.seq, result.seq)
            persistState()
            await setSyncState(.synced(Date()))
            if changed { await onChange?() }
            return true
        } catch is CancellationError {
            return false
        } catch let error as URLError where error.code == .cancelled {
            return false
        } catch {
            await setSyncState(.failed(error.localizedDescription))
            return false
        }
    }

    private func setSyncState(_ s: SyncState) async {
        let changedKind: Bool
        switch (syncState, s) {
        case (.synced, .synced): changedKind = false
        default: changedKind = syncState != s
        }
        syncState = s
        if changedKind { await onStateChange?(s) }
    }

    private func persistState() {
        try? FileManager.default.createDirectory(at: stateURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? JSONEncoder().encode(state).write(to: stateURL, options: .atomic)
    }
}
