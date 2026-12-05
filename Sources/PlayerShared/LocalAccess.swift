import Foundation
import PlayerCore

/// Access to files and folders picked from the system (Finder, the Files app).
///
/// The Mac app isn't sandboxed: a path is readable as long as the file is there. An iPad app may
/// read only what the user picked, and only until it quits, so each pick is kept as a bookmark
/// and opened again when needed. A folder's bookmark covers everything inside it: that's how
/// Files browses USB drives and network shares, and how Up Next finds the next file.
public enum LocalAccess {
    private static let bookmarksKey = "localBookmarks"
    private static let foldersKey = "localFolders"
    private static let lock = NSLock()
    /// Bookmarks already opened in this run, by the address they were saved under.
    nonisolated(unsafe) private static var opened: [String: URL] = [:]

    /// Remembers a picked file or folder, so it can be opened after the app restarts.
    public static func remember(_ url: URL, asFolder: Bool = false) {
        #if os(iOS)
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let data = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) else { return }
        lock.withLock {
            var all = UserDefaults.standard.dictionary(forKey: bookmarksKey) as? [String: Data] ?? [:]
            all[key(url)] = data
            UserDefaults.standard.set(all, forKey: bookmarksKey)
            opened[key(url)] = nil
        }
        #endif
        if asFolder {
            var list = folders.map(key)
            if !list.contains(key(url)) { list.append(key(url)) }
            UserDefaults.standard.set(list, forKey: foldersKey)
        }
    }

    /// The folders added to Files (iPad), in the order they were added.
    public static var folders: [URL] {
        (UserDefaults.standard.stringArray(forKey: foldersKey) ?? []).compactMap(URL.init(string:))
    }

    public static func forgetFolder(_ url: URL) {
        UserDefaults.standard.set(folders.map(key).filter { $0 != key(url) }, forKey: foldersKey)
        lock.withLock {
            var all = UserDefaults.standard.dictionary(forKey: bookmarksKey) as? [String: Data] ?? [:]
            all[key(url)] = nil
            UserDefaults.standard.set(all, forKey: bookmarksKey)
            opened[key(url)] = nil
        }
    }

    /// The file or folder at `url`, readable now; nil when it isn't reachable (deleted, the
    /// drive unplugged, the share not connected, or never picked on this iPad).
    public static func open(_ url: URL) -> URL? {
        guard url.isFileURL else { return url }
        #if os(iOS)
        // Its own bookmark, else that of a folder it's in.
        if let own = openBookmark(key(url)) { return reachable(own) }
        for folder in folders {
            let base = key(folder)
            guard key(url).hasPrefix(base.hasSuffix("/") ? base : base + "/") else { continue }
            guard let root = openBookmark(base) else { continue }
            let rest = String(key(url).dropFirst(base.count)).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            let inside = rest.split(separator: "/").reduce(root) { $0.appendingPathComponent(String($1).removingPercentEncoding ?? String($1)) }
            return reachable(inside)
        }
        return nil
        #else
        return reachable(url)
        #endif
    }

    /// Whether Continue Watching should offer a saved address on this device.
    public static func isOpenable(_ source: MediaSource) -> Bool {
        LocalFiles.isOpenable(source) { url in
            #if os(iOS)
            // Without opening anything: picked on this iPad, as a file or inside an added folder.
            let k = key(url)
            let saved = UserDefaults.standard.dictionary(forKey: bookmarksKey) as? [String: Data] ?? [:]
            return saved[k] != nil || folders.contains { k.hasPrefix(key($0).hasSuffix("/") ? key($0) : key($0) + "/") }
            #else
            return FileManager.default.fileExists(atPath: url.path)
            #endif
        }
    }

    private static func reachable(_ url: URL) -> URL? {
        FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    #if os(iOS)
    /// Resolves a bookmark and starts access, once a run: access lasts until the app quits.
    private static func openBookmark(_ key: String) -> URL? {
        lock.withLock {
            if let url = opened[key] { return url }
            let all = UserDefaults.standard.dictionary(forKey: bookmarksKey) as? [String: Data] ?? [:]
            guard let data = all[key] else { return nil }
            var stale = false
            guard let url = try? URL(resolvingBookmarkData: data, options: [], relativeTo: nil, bookmarkDataIsStale: &stale),
                  url.startAccessingSecurityScopedResource() else { return nil }
            if stale, let fresh = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
                var updated = all
                updated[key] = fresh
                UserDefaults.standard.set(updated, forKey: bookmarksKey)
            }
            opened[key] = url
            return url
        }
    }
    #endif

    /// The address a file is saved and synced under: its file URL, folders without a trailing slash.
    public static func address(of url: URL) -> String { key(url) }

    private static func key(_ url: URL) -> String {
        let s = url.standardizedFileURL.absoluteString
        return s.hasSuffix("/") ? String(s.dropLast()) : s
    }
}

import UniformTypeIdentifiers

public extension PlayRequest {
    /// Plays a file on this device; its folder's name stands in for a show's.
    static func file(_ url: URL) -> PlayRequest {
        PlayRequest(source: .url(LocalAccess.address(of: url)), fileName: url.lastPathComponent,
                    collectionTitle: url.deletingLastPathComponent().lastPathComponent)
    }
}

/// The file types the Open dialogs offer: every video, MKV and the other containers too.
public enum VideoTypes {
    public static let all: [UTType] = {
        var types: [UTType] = [.movie, .video, .mpeg4Movie, .quickTimeMovie, .avi, .mpeg2TransportStream]
        for ext in TorrentFile.videoExtensions.sorted() {
            if let t = UTType(filenameExtension: ext), !types.contains(t) { types.append(t) }
        }
        return types
    }()
}
