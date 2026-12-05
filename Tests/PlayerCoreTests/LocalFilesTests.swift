import Foundation
import Testing
@testable import PlayerCore

struct LocalFilesTests {
    private func folder(_ names: [String], dirs: [String] = []) throws -> URL {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("lf-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        for d in dirs { try FileManager.default.createDirectory(at: root.appendingPathComponent(d), withIntermediateDirectories: true) }
        for n in names { try Data().write(to: root.appendingPathComponent(n)) }
        return root
    }

    @Test func listsFoldersThenVideosInFinderOrder() throws {
        let root = try folder(["Episode 10.mkv", "Episode 2.MP4", "notes.txt", ".hidden.mkv", "Episode 1.avi"],
                              dirs: ["Season 2", "Season 1"])
        defer { try? FileManager.default.removeItem(at: root) }
        let c = LocalFiles.contents(of: root)
        #expect(c.folders.map(\.lastPathComponent) == ["Season 1", "Season 2"])
        #expect(c.videos.map(\.lastPathComponent) == ["Episode 1.avi", "Episode 2.MP4", "Episode 10.mkv"])
    }

    @Test func nextIsTheFollowingVideo() throws {
        let root = try folder(["e1.mkv", "e2.mkv", "e10.mkv", "cover.jpg"])
        defer { try? FileManager.default.removeItem(at: root) }
        #expect(LocalFiles.next(after: root.appendingPathComponent("e2.mkv"))?.lastPathComponent == "e10.mkv")
        #expect(LocalFiles.next(after: root.appendingPathComponent("e10.mkv")) == nil)
    }

    @Test func onlyStreamsAndFilesHereAreOpenable() {
        let here: (URL) -> Bool = { $0.path == "/Movies/a.mkv" }
        #expect(LocalFiles.isOpenable(.torrent(hash: "ab", fileIndex: 0), fileExists: here))
        #expect(LocalFiles.isOpenable(.url("http://server/stream/a.mkv"), fileExists: here))
        #expect(LocalFiles.isOpenable(.url("file:///Movies/a.mkv"), fileExists: here))
        #expect(!LocalFiles.isOpenable(.url("file:///Other/b.mkv"), fileExists: here))
        #expect(!LocalFiles.isOpenable(.url("content://media/external/video/1"), fileExists: here))
        #expect(!LocalFiles.isOpenable(.url("smb://pc/D/a.mkv"), fileExists: here))
    }
}
