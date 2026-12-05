import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/// A folder in the viewer's own cloud storage, over WebDAV (Nextcloud, ownCloud, Yandex Disk,
/// Koofr, a NAS…): sync without running a server. `folderURL` is the folder's full address and
/// ends with "/".
public struct WebDavConfig: Hashable, Sendable {
    public var folderURL: URL
    public var user: String
    public var password: String

    public init(folderURL: URL, user: String, password: String) {
        self.folderURL = folderURL
        self.user = user
        self.password = password
    }

    /// The folder's address as typed, made whole: https:// when no scheme is given, spaces and
    /// other letters encoded, and a closing "/". Nil when it isn't an address.
    public static func normalizedURL(from input: String) -> URL? {
        let trimmed = input.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else { return nil }
        let withScheme = trimmed.contains("://") ? trimmed : "https://" + trimmed
        // Decode first, so an address that was already encoded isn't encoded twice.
        let decoded = withScheme.removingPercentEncoding ?? withScheme
        guard var comps = URLComponents(string: decoded)
                ?? URLComponents(string: decoded.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed) ?? ""),
              let scheme = comps.scheme?.lowercased(), ["http", "https"].contains(scheme),
              let host = comps.host, !host.isEmpty else { return nil }
        if !comps.path.hasSuffix("/") { comps.path += "/" }
        comps.query = nil
        comps.fragment = nil
        return comps.url
    }
}

public enum WebDavError: LocalizedError, Sendable {
    case unauthorized
    case forbidden(String)
    case noParent
    case badStatus(Int, String)

    public var errorDescription: String? {
        switch self {
        case .unauthorized: "The folder's server rejected the user name or password."
        case let .forbidden(doing): "The folder's server doesn't allow this account to \(doing)."
        case .noParent: "The folder's parent folder doesn't exist on the server."
        case let .badStatus(code, doing): "Couldn't \(doing): the server returned HTTP \(code)."
        }
    }
}

/// The four WebDAV requests sync needs.
public struct WebDavFolder: Sendable {
    /// A file in the folder: its name and a tag that changes whenever its contents do.
    public struct Entry: Equatable, Sendable {
        public let name: String
        public let tag: String
        public init(name: String, tag: String) { self.name = name; self.tag = tag }
    }

    public let config: WebDavConfig
    private let session: URLSession

    public init(config: WebDavConfig, session: URLSession = .shared) {
        self.config = config
        self.session = session
    }

    /// The files in the folder (not the folder itself, nor folders in it). Creates the folder when it isn't there.
    public func list() async throws -> [Entry] {
        var req = request(config.folderURL, "PROPFIND")
        req.setValue("1", forHTTPHeaderField: "Depth")
        req.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(#"<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getetag/><d:getlastmodified/><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"#.utf8)
        let (data, code) = try await send(req)
        if code == 404 {
            try await create()
            return []
        }
        try check(code, "read the folder")
        return Self.parseListing(data, folderURL: config.folderURL)
    }

    /// A file's contents, or nil when there's no such file.
    public func get(_ name: String) async throws -> Data? {
        let (data, code) = try await send(request(fileURL(name), "GET"))
        if code == 404 { return nil }
        try check(code, "read \(name)")
        return data
    }

    public func put(_ name: String, _ data: Data) async throws {
        var req = request(fileURL(name), "PUT")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = data
        var (_, code) = try await send(req)
        if code == 404 || code == 409 {
            // The folder was removed meanwhile (or never made): make it, and try once more.
            try await create()
            (_, code) = try await send(req)
        }
        try check(code, "save \(name)")
    }

    private func create() async throws {
        let (_, code) = try await send(request(config.folderURL, "MKCOL"))
        if code == 405 { return } // there already
        if code == 409 { throw WebDavError.noParent }
        try check(code, "create the folder")
    }

    private func fileURL(_ name: String) -> URL {
        config.folderURL.appendingPathComponent(name, isDirectory: false)
    }

    private func request(_ url: URL, _ method: String) -> URLRequest {
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = method
        req.cachePolicy = .reloadIgnoringLocalCacheData
        if !config.user.isEmpty || !config.password.isEmpty {
            let pair = Data("\(config.user):\(config.password)".utf8).base64EncodedString()
            req.setValue("Basic \(pair)", forHTTPHeaderField: "Authorization")
        }
        return req
    }

    private func send(_ req: URLRequest) async throws -> (Data, Int) {
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else { throw SyncError.invalidResponse }
        return (data, http.statusCode)
    }

    private func check(_ code: Int, _ doing: String) throws {
        switch code {
        case 200..<300: return
        case 401: throw WebDavError.unauthorized
        case 403: throw WebDavError.forbidden(doing)
        default: throw WebDavError.badStatus(code, doing)
        }
    }

    /// A PROPFIND answer's files: names decoded, the folder itself and folders in it left out.
    public static func parseListing(_ data: Data, folderURL: URL) -> [Entry] {
        let reader = ListingReader()
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.delegate = reader
        parser.parse()
        let folderPath = folderURL.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return reader.responses.compactMap { r in
            guard let href = r.values["href"], !r.isFolder else { return nil }
            // An href is a path or a whole address; either way its last part is the name.
            let rawPath = URLComponents(string: href)?.percentEncodedPath ?? href
            if rawPath.hasSuffix("/") { return nil }
            let path = rawPath.removingPercentEncoding ?? rawPath
            if path.trimmingCharacters(in: CharacterSet(charactersIn: "/")) == folderPath { return nil }
            guard let name = path.split(separator: "/").last.map(String.init), !name.isEmpty else { return nil }
            // Some servers have no ETag: the time and size stand in for it.
            let tag = r.values["getetag"]
                ?? [r.values["getlastmodified"], r.values["getcontentlength"]].compactMap { $0 }.joined(separator: "/")
            return Entry(name: name, tag: tag)
        }
    }

    private final class ListingReader: NSObject, XMLParserDelegate {
        struct Response { var values: [String: String] = [:]; var isFolder = false }
        var responses: [Response] = []
        private var current: Response?
        private var text = ""

        func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
                    attributes: [String: String] = [:]) {
            guard namespaceURI == "DAV:" else { return }
            if name == "response" { current = Response() }
            if name == "collection" { current?.isFolder = true }
            text = ""
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            guard namespaceURI == "DAV:" else { return }
            if name == "response", let r = current {
                responses.append(r)
                current = nil
            } else if ["href", "getetag", "getlastmodified", "getcontentlength"].contains(name) {
                let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if !value.isEmpty, current?.values[name] == nil { current?.values[name] = value }
            }
            text = ""
        }
    }
}

/// Sync through a WebDAV folder. Each device writes one file of its own,
/// `progress-<device>.json`, with every record it has saved, so two devices never write the same
/// file; each reads the others' files when they change and keeps the newest copy of every record,
/// the same rule as the sync server's. Nothing waits for changes: they're looked for every minute
/// or so while the app is open, and before playing. The TV's files work the same way; records
/// other than playback positions (its online library) are skipped here.
public actor WebDavTransport: SyncTransport {
    public nonisolated let id: String
    public nonisolated var waits: Bool { false }

    private let folder: WebDavFolder
    private let deviceID: String
    private let deviceName: String
    private var ownName: String { "progress-\(deviceID).json" }

    /// What this device's file holds; read from the folder before the first write.
    private var own: [String: PlaybackProgress]?
    /// Each file's tag when it was last read, so a file is read again only once it has changed.
    private var seen: [String: String] = [:]

    public init(config: WebDavConfig, deviceID: String, deviceName: String, session: URLSession = .shared) {
        id = "webdav:" + config.folderURL.absoluteString
        folder = WebDavFolder(config: config, session: session)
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
