import Foundation
import Testing
@testable import PlayerCore

/// Runs `scripts/webdav_test_server.py` on a free port with a temporary folder.
final class WebDavServerProcess: @unchecked Sendable {
    let process = Process()
    let port: Int
    let root: URL

    init(user: String = "me", password: String = "secret") async throws {
        port = Int.random(in: 20000...40000)
        root = FileManager.default.temporaryDirectory.appendingPathComponent("dav-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let script = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("scripts/webdav_test_server.py")
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["python3", "-I", script.path, "--host", "127.0.0.1", "--port", String(port),
                             "--root", root.path, "--user", user, "--password", password]
        process.environment = ["WEBDAV_QUIET": "1", "PATH": "/opt/homebrew/bin:/usr/bin:/bin"]
        try process.run()
        for _ in 0..<50 {
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(port)/")!)
            req.httpMethod = "OPTIONS"
            if (try? await URLSession.shared.data(for: req)) != nil { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw SyncError.invalidResponse
    }

    func config(folder: String = "Player Sync", password: String = "secret") -> WebDavConfig {
        WebDavConfig(folderURL: WebDavConfig.normalizedURL(from: "http://127.0.0.1:\(port)/\(folder)")!,
                     user: "me", password: password)
    }

    func stop() {
        process.terminate()
        process.waitUntilExit()
    }
}

func folderDevice(_ name: String, _ server: WebDavServerProcess) async -> SyncingProgressStore {
    let store = makeDevice(name)
    await store.configure(transport: WebDavTransport(config: server.config(), deviceID: name.uppercased(), deviceName: name))
    return store
}

@Suite(.serialized)
struct WebDavTests {
    @Test func makesFolderAddressesWhole() {
        #expect(WebDavConfig.normalizedURL(from: "dav.example.com/Player")?.absoluteString == "https://dav.example.com/Player/")
        #expect(WebDavConfig.normalizedURL(from: " https://webdav.yandex.ru ")?.absoluteString == "https://webdav.yandex.ru/")
        #expect(WebDavConfig.normalizedURL(from: "http://nas.local:5005/My Player")?.absoluteString == "http://nas.local:5005/My%20Player/")
        #expect(WebDavConfig.normalizedURL(from: "http://nas.local:5005/My%20Player/")?.absoluteString == "http://nas.local:5005/My%20Player/")
        #expect(WebDavConfig.normalizedURL(from: "") == nil)
        #expect(WebDavConfig.normalizedURL(from: "ftp://x/y") == nil)
    }

    @Test func listsFilesNotFolders() {
        let xml = """
            <?xml version="1.0"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/progress-AB.json</D:href>
                <D:propstat><D:prop><D:resourcetype/><D:getetag>"1"</D:getetag></D:prop></D:propstat></D:response>
              <D:response><D:href>https://cloud.example.com/remote.php/dav/files/me/My%20Player/progress-CD.json</D:href>
                <D:propstat><D:prop><D:resourcetype/><D:getlastmodified>Sun, 06 Dec 2026 10:00:00 GMT</D:getlastmodified><D:getcontentlength>42</D:getcontentlength></D:prop></D:propstat></D:response>
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/old/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
            </D:multistatus>
            """
        let entries = WebDavFolder.parseListing(Data(xml.utf8),
                                                folderURL: URL(string: "https://cloud.example.com/remote.php/dav/files/me/My%20Player/")!)
        #expect(entries == [
            .init(name: "progress-AB.json", tag: "\"1\""),
            .init(name: "progress-CD.json", tag: "Sun, 06 Dec 2026 10:00:00 GMT/42"),
        ])
    }

    @Test func progressTravelsThroughTheFolder() async throws {
        let server = try await WebDavServerProcess()
        defer { server.stop() }
        let mac = await folderDevice("mac", server), ipad = await folderDevice("ipad", server)

        try await mac.save(progress(1, 754, device: "Mac"))
        #expect(await mac.pendingCount == 0)
        // The folder was made, and holds the Mac's file only.
        let files = try FileManager.default.contentsOfDirectory(atPath: server.root.appendingPathComponent("Player Sync").path)
        #expect(files == ["progress-MAC.json"])

        await ipad.syncNow()
        #expect(try await ipad.progress(for: "torrent:hash:1")?.position == 754)

        // A removal, and a newer position, travel back the other way.
        try await ipad.remove(key: "torrent:hash:1")
        try await ipad.save(progress(2, 99, device: "iPad"))
        await ipad.syncNow()
        await mac.syncNow()
        #expect(try await mac.progress(for: "torrent:hash:1") == nil)
        #expect(try await mac.progress(for: "torrent:hash:2")?.position == 99)
    }

    @Test func newestWriteWins() async throws {
        let server = try await WebDavServerProcess()
        defer { server.stop() }
        let a = await folderDevice("a", server), b = await folderDevice("b", server)
        let now = Date()
        try await b.save(progress(1, 1800, device: "b", at: now))
        try await a.save(progress(1, 300, device: "a", at: now.addingTimeInterval(-120)))
        await a.syncNow()
        await b.syncNow()
        #expect(try await a.progress(for: "torrent:hash:1")?.position == 1800)
        #expect(try await b.progress(for: "torrent:hash:1")?.position == 1800)
    }

    @Test func wrongPasswordIsSaidPlainly() async throws {
        let server = try await WebDavServerProcess()
        defer { server.stop() }
        let transport = WebDavTransport(config: server.config(password: "nope"), deviceID: "X", deviceName: "x")
        await #expect(throws: WebDavError.self) { try await transport.check() }
        let store = makeDevice("x")
        await store.configure(transport: transport)
        try await store.save(progress(1, 100, device: "x"))
        #expect(await store.pendingCount == 1) // kept for later
        if case let .failed(message) = await store.syncState {
            #expect(message.contains("user name or password"))
        } else {
            Issue.record("expected failed state, got \(await store.syncState)")
        }
    }
}
