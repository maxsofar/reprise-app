import Foundation

public struct CatalogItem: Codable, Hashable, Sendable, Identifiable {
    public let ref: String
    public let title: String
    public let year: Int?
    public let details: String
    public let poster: String?

    public var id: String { ref }
}

public struct CatalogVariant: Codable, Hashable, Sendable, Identifiable {
    public let ref: String
    public let name: String
    public let title: String

    public var id: String { ref }
}

public struct CatalogOption: Codable, Hashable, Sendable, Identifiable {
    public let ref: String
    public let name: String
    public let active: Bool?
    public let season: Int?
    public let episode: Int?

    public var id: String { ref }
}

public struct CatalogQuality: Codable, Hashable, Sendable, Identifiable {
    public let label: String
    public let url: String

    public var id: String { label }
}

public struct CatalogSubtitle: Codable, Hashable, Sendable, Identifiable {
    public let label: String
    public let url: String

    public var id: String { "\(label):\(url)" }
}

public struct CatalogResponse: Codable, Hashable, Sendable {
    public enum Kind: String, Codable, Sendable {
        case list
        case movie
        case series
        case streams
        case empty
    }

    public let kind: Kind
    public let message: String?
    public let items: [CatalogItem]?
    public let variants: [CatalogVariant]?
    public let voices: [CatalogOption]?
    public let seasons: [CatalogOption]?
    public let episodes: [CatalogOption]?
    public let url: String?
    public let qualities: [CatalogQuality]?
    public let subtitles: [CatalogSubtitle]?
}

/// Client for the media catalog endpoints on the player server (`/v1/catalog/*`).
public struct CatalogClient: Sendable {
    public let config: SyncServerConfig
    private let session: URLSession

    public init(config: SyncServerConfig, session: URLSession = .shared) {
        self.config = config
        self.session = session
    }

    public func search(query: String, year: Int? = nil) async throws -> CatalogResponse {
        var components = URLComponents(
            url: config.baseURL.appendingPathComponent("v1/catalog/search"),
            resolvingAgainstBaseURL: false
        )!
        var items = [URLQueryItem(name: "q", value: query)]
        if let year {
            items.append(URLQueryItem(name: "year", value: String(year)))
        }
        components.queryItems = items
        guard let url = components.url else { throw SyncError.invalidResponse }
        return try await fetch(url: url)
    }

    public func item(ref: String) async throws -> CatalogResponse {
        var components = URLComponents(
            url: config.baseURL.appendingPathComponent("v1/catalog/item"),
            resolvingAgainstBaseURL: false
        )!
        components.queryItems = [URLQueryItem(name: "ref", value: ref)]
        guard let url = components.url else { throw SyncError.invalidResponse }
        return try await fetch(url: url)
    }

    /// Resolves a relative `/v1/catalog/asset?...` path returned by the server to a full URL.
    public func resolveURL(_ pathOrURL: String) -> URL? {
        if let u = URL(string: pathOrURL), u.scheme != nil {
            return u
        }
        return URL(string: pathOrURL, relativeTo: config.baseURL)?.absoluteURL
    }

    private func fetch(url: URL) async throws -> CatalogResponse {
        var req = URLRequest(url: url, timeoutInterval: 20)
        if let token = config.token, !token.isEmpty {
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else { throw SyncError.invalidResponse }
        if http.statusCode == 401 { throw SyncError.unauthorized }
        guard (200..<300).contains(http.statusCode) else { throw SyncError.badStatus(http.statusCode) }
        guard let decoded = try? JSONDecoder().decode(CatalogResponse.self, from: data) else {
            throw SyncError.invalidResponse
        }
        return decoded
    }
}
