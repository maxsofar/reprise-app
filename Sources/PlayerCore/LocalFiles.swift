import Foundation

/// Videos in folders on this device (its disk, a USB drive, a mounted network share), played as
/// `.url("file://…")` sources.
public enum LocalFiles {
    public static func isVideo(_ url: URL) -> Bool {
        TorrentFile.videoExtensions.contains(url.pathExtension.lowercased())
    }

    /// What's in a folder: its folders, then its videos, each in Finder's order (Episode 2 before
    /// Episode 10). Hidden files and everything else are left out.
    public static func contents(of folder: URL) -> (folders: [URL], videos: [URL]) {
        let keys: [URLResourceKey] = [.isDirectoryKey, .isHiddenKey]
        let items = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: keys,
                                                                  options: [.skipsHiddenFiles])) ?? []
        var folders: [URL] = [], videos: [URL] = []
        for item in items {
            let values = try? item.resourceValues(forKeys: Set(keys))
            if values?.isHidden == true { continue }
            if values?.isDirectory == true {
                // A packaged movie (.mov bundle, .dvdmedia…) isn't browsed into.
                folders.append(item)
            } else if isVideo(item) {
                videos.append(item)
            }
        }
        return (sorted(folders), sorted(videos))
    }

    /// The video after `file` in its folder, for Up Next.
    public static func next(after file: URL) -> URL? {
        let videos = contents(of: file.deletingLastPathComponent()).videos
        guard let i = videos.firstIndex(where: { $0.standardizedFileURL.path == file.standardizedFileURL.path }),
              i + 1 < videos.count else { return nil }
        return videos[i + 1]
    }

    static func sorted(_ urls: [URL]) -> [URL] {
        urls.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
    }

    /// Whether a saved address is one this kind of device could open at all: streams, and files
    /// on this device. Another device's local files (the TV's `content://`, its `smb://` shares,
    /// another computer's `file://`) aren't, so Continue Watching leaves them out.
    public static func isOpenable(_ source: MediaSource, fileExists: (URL) -> Bool) -> Bool {
        guard case let .url(string) = source else { return true }
        guard let url = URL(string: string), let scheme = url.scheme?.lowercased() else { return false }
        switch scheme {
        case "http", "https": return true
        case "file": return fileExists(url)
        default: return false
        }
    }
}
