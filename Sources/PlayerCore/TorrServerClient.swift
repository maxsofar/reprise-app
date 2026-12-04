import Foundation

public struct TorrServerConfig: Codable, Hashable, Sendable {
    public var baseURL: URL
    public var username: String?
    public var password: String?

    public init(baseURL: URL, username: String? = nil, password: String? = nil) {
        self.baseURL = baseURL
        self.username = username
        self.password = password
    }

    /// Value for an `Authorization` header when TorrServer runs with basic auth (`--httpauth`).
    public var authorizationHeader: String? {
        guard let username, !username.isEmpty else { return nil }
        let token = Data("\(username):\(password ?? "")".utf8).base64EncodedString()
        return "Basic \(token)"
    }

    /// Accepts "192.168.1.10", "192.168.1.10:8090", "http://nas.local:8090", etc.
    public static func normalizedURL(from input: String, defaultPort: Int = 8090) -> URL? {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        if !text.contains("://") { text = "http://" + text }
        guard var comps = URLComponents(string: text), let host = comps.host, !host.isEmpty else { return nil }
        if comps.port == nil, comps.scheme == "http", !input.contains(":") { comps.port = defaultPort }
        while comps.path.hasSuffix("/") { comps.path.removeLast() }
        return comps.url
    }
}

public enum TorrServerError: LocalizedError, Sendable {
    case badStatus(Int, String)
    case unauthorized
    case invalidResponse(String)

    public var errorDescription: String? {
        switch self {
        case let .badStatus(code, body): "TorrServer returned HTTP \(code)\(body.isEmpty ? "" : ": \(body)")"
        case .unauthorized: "TorrServer rejected the credentials (HTTP 401)."
        case let .invalidResponse(detail): "Unexpected response from TorrServer: \(detail)"
        }
    }
}

/// Thin client for the TorrServer (MatriX) HTTP API. Torrenting happens on the server;
/// the player only lists torrents and plays `/stream` URLs.
public struct TorrServerClient: Sendable {
    public let config: TorrServerConfig
    private let session: URLSession

    public init(config: TorrServerConfig, session: URLSession = .shared) {
        self.config = config
        self.session = session
    }

    // MARK: API

    /// `GET /echo` returns the server version; used as a connection test.
    public func echo() async throws -> String {
        let data = try await send(request(path: "echo"))
        return String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public func list() async throws -> [Torrent] {
        let data = try await send(torrentsRequest(["action": "list"]))
        if data.isEmpty || String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespaces) == "null" {
            return []
        }
        return try decode([Torrent].self, from: data)
    }

    /// Current status. For a torrent that is only stored in the DB ("Torrent in db"), this does
    /// NOT load it, so `files` stays empty; use `activate(hash:)` for that.
    public func get(hash: String) async throws -> Torrent {
        try decode(Torrent.self, from: try await send(torrentsRequest(["action": "get", "hash": hash])))
    }

    /// `GET /stream?link=<hash>&stat` loads the torrent on the server (fetching metadata from
    /// peers if needed) and returns its status including `file_stats`. Lampa uses the same call.
    public func activate(hash: String) async throws -> Torrent {
        var comps = components(path: "stream")
        comps.queryItems = [URLQueryItem(name: "link", value: hash), URLQueryItem(name: "stat", value: nil)]
        let data = try await send(authorized(URLRequest(url: comps.url!, timeoutInterval: 90)))
        return try decode(Torrent.self, from: data)
    }

    @discardableResult
    public func add(link: String, title: String = "", poster: String = "") async throws -> Torrent {
        let body: [String: Any] = ["action": "add", "link": link, "title": title, "poster": poster, "save_to_db": true]
        return try decode(Torrent.self, from: try await send(torrentsRequest(body)))
    }

    public func remove(hash: String) async throws {
        _ = try await send(torrentsRequest(["action": "rem", "hash": hash]))
    }

    /// Asks the server to buffer the start of a file before the player opens it.
    public func preload(hash: String, fileIndex: Int) async throws {
        var comps = components(path: "stream")
        comps.queryItems = [
            URLQueryItem(name: "link", value: hash),
            URLQueryItem(name: "index", value: String(fileIndex)),
            URLQueryItem(name: "preload", value: nil),
        ]
        _ = try await send(authorized(URLRequest(url: comps.url!, timeoutInterval: 120)))
    }

    /// Playable URL for a file. The filename goes in the path so players can tell the container
    /// from the extension; TorrServer ignores it.
    public func streamURL(hash: String, file: TorrentFile) -> URL {
        var comps = components(path: "stream/" + file.name)
        comps.queryItems = [
            URLQueryItem(name: "link", value: hash),
            URLQueryItem(name: "index", value: String(file.id)),
            URLQueryItem(name: "play", value: nil),
        ]
        return comps.url!
    }

    /// HTTP headers a player must send with stream requests (auth only, for now).
    public var streamHeaders: [String: String] {
        config.authorizationHeader.map { ["Authorization": $0] } ?? [:]
    }

    // MARK: Plumbing

    private func components(path: String) -> URLComponents {
        let url = config.baseURL.appendingPathComponent(path)
        return URLComponents(url: url, resolvingAgainstBaseURL: false)!
    }

    private func request(path: String) -> URLRequest {
        authorized(URLRequest(url: config.baseURL.appendingPathComponent(path), timeoutInterval: 15))
    }

    private func torrentsRequest(_ body: [String: Any]) throws -> URLRequest {
        var req = request(path: "torrents")
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        // Waking a torrent (get/add) can take a while when peers are slow to answer.
        req.timeoutInterval = 60
        return req
    }

    private func authorized(_ request: URLRequest) -> URLRequest {
        var req = request
        if let auth = config.authorizationHeader { req.setValue(auth, forHTTPHeaderField: "Authorization") }
        return req
    }

    private func send(_ request: URLRequest) async throws -> Data {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw TorrServerError.invalidResponse("not an HTTP response")
        }
        if http.statusCode == 401 { throw TorrServerError.unauthorized }
        guard (200..<300).contains(http.statusCode) else {
            let body = String(decoding: data.prefix(300), as: UTF8.self)
            throw TorrServerError.badStatus(http.statusCode, body)
        }
        return data
    }

    private func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch {
            throw TorrServerError.invalidResponse(String(describing: error))
        }
    }
}
