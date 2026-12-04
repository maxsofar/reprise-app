import Foundation
import Testing
@testable import PlayerCore

/// Runs `sync-server/player_sync.py` on a free port with a temporary database.
final class SyncServerProcess: @unchecked Sendable {
    let process = Process()
    let port: Int
    let dir: URL

    init(token: String? = nil) async throws {
        port = Int.random(in: 20000...40000)
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("sync-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let script = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("sync-server/player_sync.py")
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        var args = ["python3", "-I", script.path, "--host", "127.0.0.1", "--port", String(port),
                    "--db", dir.appendingPathComponent("progress.db").path]
        if let token { args += ["--token", token] }
        process.arguments = args
        process.environment = ["PLAYER_SYNC_QUIET": "1", "PATH": "/opt/homebrew/bin:/usr/bin:/bin"]
        process.standardOutput = FileHandle.nullDevice
        try process.run()
        // Wait until it answers.
        for _ in 0..<50 {
            if (try? await SyncClient(config: config(token: token)).health()) != nil { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw SyncError.invalidResponse
    }

    func config(token: String? = nil) -> SyncServerConfig {
        SyncServerConfig(baseURL: URL(string: "http://127.0.0.1:\(port)")!, token: token)
    }

    func stop() {
        process.terminate()
        process.waitUntilExit()
    }
}

/// One simulated device: its own local cache and sync state.
func makeDevice(_ name: String) -> SyncingProgressStore {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("device-\(name)-\(UUID().uuidString)")
    return SyncingProgressStore(local: LocalProgressStore(fileURL: dir.appendingPathComponent("progress.json")),
                                stateURL: dir.appendingPathComponent("sync-state.json"))
}

func progress(_ key: Int, _ position: Double, device: String, at date: Date = Date()) -> PlaybackProgress {
    PlaybackProgress(source: .torrent(hash: "HASH", fileIndex: key), title: "ep\(key).mkv", collectionTitle: "Show",
                     position: position, duration: 3600, updatedAt: date, deviceID: device, deviceName: device)
}

final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var n = 0
    func bump() { lock.withLock { n += 1 } }
    var value: Int { lock.withLock { n } }
}

@Suite(.serialized)
struct SyncTests {
    @Test func progressReachesOtherDevice() async throws {
        let server = try await SyncServerProcess()
        defer { server.stop() }
        let mac = makeDevice("mac"), ipad = makeDevice("ipad")
        await mac.configure(server.config())
        await ipad.configure(server.config())

        try await mac.save(progress(1, 754, device: "Mac"))
        #expect(await mac.pendingCount == 0)
        await ipad.syncNow()

        let onIPad = try #require(try await ipad.progress(for: "torrent:hash:1"))
        #expect(onIPad.position == 754)
        #expect(onIPad.deviceName == "Mac")
        #expect(await ipad.syncState != .off)
    }

    @Test func removalSyncs() async throws {
        let server = try await SyncServerProcess()
        defer { server.stop() }
        let a = makeDevice("a"), b = makeDevice("b")
        await a.configure(server.config())
        await b.configure(server.config())

        try await a.save(progress(1, 600, device: "a"))
        await b.syncNow()
        #expect(try await b.recent(limit: 10).count == 1)

        try await b.remove(key: "torrent:hash:1")
        await a.syncNow()
        #expect(try await a.recent(limit: 10).isEmpty)
        #expect(try await a.progress(for: "torrent:hash:1") == nil)
    }

    @Test func newestWriteWins() async throws {
        let server = try await SyncServerProcess()
        defer { server.stop() }
        let a = makeDevice("a"), b = makeDevice("b")
        await a.configure(server.config())
        await b.configure(server.config())
        let now = Date()

        try await b.save(progress(1, 1800, device: "b", at: now))
        // A was offline and saves an older position later; it must not overwrite B's.
        try await a.save(progress(1, 300, device: "a", at: now.addingTimeInterval(-120)))
        await a.syncNow()
        #expect(try await a.progress(for: "torrent:hash:1")?.position == 1800)
        await b.syncNow()
        #expect(try await b.progress(for: "torrent:hash:1")?.position == 1800)
    }

    @Test func offlineChangesAreQueuedAndSentLater() async throws {
        let server = try await SyncServerProcess()
        defer { server.stop() }
        let a = makeDevice("a"), b = makeDevice("b")

        // Server unreachable: saves still work locally and stay queued.
        await a.configure(SyncServerConfig(baseURL: URL(string: "http://127.0.0.1:9")!))
        try await a.save(progress(1, 100, device: "a"))
        try await a.save(progress(2, 200, device: "a"))
        #expect(try await a.recent(limit: 10).count == 2)
        #expect(await a.pendingCount == 2)
        if case .failed = await a.syncState {} else { Issue.record("expected failed state, got \(await a.syncState)") }

        // Switching to the real server uploads everything local.
        await a.configure(server.config())
        await a.syncNow()
        #expect(await a.pendingCount == 0)
        await b.configure(server.config())
        await b.syncNow()
        #expect(try await b.recent(limit: 10).map(\.position).sorted() == [100, 200])
    }

    @Test func liveUpdatesArriveWithinSeconds() async throws {
        let server = try await SyncServerProcess()
        defer { server.stop() }
        let tv = makeDevice("tv"), mac = makeDevice("mac")
        await tv.configure(server.config())
        await mac.configure(server.config())

        let changes = Counter()
        await tv.setHandlers(onChange: { changes.bump() }, onState: { _ in })
        await tv.syncNow()
        await tv.startLive()
        try await Task.sleep(for: .milliseconds(300)) // long poll is open

        let saved = Date()
        try await mac.save(progress(5, 1234, device: "Mac"))
        while changes.value == 0, Date().timeIntervalSince(saved) < 5 {
            try await Task.sleep(for: .milliseconds(50))
        }
        let latency = Date().timeIntervalSince(saved)
        print("live update latency: \(String(format: "%.2f", latency)) s")
        #expect(changes.value >= 1)
        #expect(latency < 2)
        #expect(try await tv.progress(for: "torrent:hash:5")?.position == 1234)
        await tv.stopLive()
    }

    @Test func tokenIsRequiredWhenSet() async throws {
        let server = try await SyncServerProcess(token: "s3cret")
        defer { server.stop() }
        await #expect(throws: SyncError.self) {
            _ = try await SyncClient(config: server.config(token: "wrong")).pull(since: 0)
        }
        let ok = try await SyncClient(config: server.config(token: "s3cret")).pull(since: 0)
        #expect(ok.records.isEmpty)
    }

    @Test func oldISODateFilesStillLoad() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString)/progress.json")
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let legacy = #"[{"key":"torrent:abc:1","source":{"torrent":{"hash":"abc","fileIndex":1}},"title":"a.mkv","position":600,"duration":3600,"updatedAt":"2026-12-03T22:07:40Z","deviceID":"d","deviceName":"Mac"}]"#
        try Data(legacy.utf8).write(to: url)
        let store = LocalProgressStore(fileURL: url)
        let r = try #require(try await store.progress(for: "torrent:abc:1"))
        #expect(r.position == 600)
        #expect(r.deleted == false)
    }
}
