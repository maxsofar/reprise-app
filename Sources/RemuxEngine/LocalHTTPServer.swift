import Foundation
import Network

/// Minimal HTTP/1.1 server on 127.0.0.1 for AVPlayer: GET/HEAD, keep-alive, byte ranges.
final class LocalHTTPServer: @unchecked Sendable {
    struct Request: Sendable {
        let method: String
        let path: String
        let headers: [String: String]
    }

    struct Response: Sendable {
        var status: Int
        var contentType: String
        var body: Data

        static let notFound = Response(status: 404, contentType: "text/plain", body: Data("Not found".utf8))
    }

    typealias Handler = @Sendable (Request) async -> Response

    private let listener: NWListener
    private let handler: Handler
    private let queue = DispatchQueue(label: "player.remux.http")

    init(handler: @escaping Handler) throws {
        let params = NWParameters.tcp
        params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        params.allowLocalEndpointReuse = true
        listener = try NWListener(using: params)
        self.handler = handler
    }

    /// Starts listening and returns the port.
    func start() async throws -> UInt16 {
        listener.newConnectionHandler = { [weak self] conn in self?.accept(conn) }
        return try await withCheckedThrowingContinuation { (cont: CheckedContinuation<UInt16, Error>) in
            let once = Once()
            listener.stateUpdateHandler = { [weak listener] state in
                switch state {
                case .ready:
                    if let port = listener?.port?.rawValue { once.run { cont.resume(returning: port) } }
                case let .failed(error):
                    once.run { cont.resume(throwing: error) }
                case .cancelled:
                    once.run { cont.resume(throwing: CancellationError()) }
                default:
                    break
                }
            }
            listener.start(queue: queue)
        }
    }

    func stop() {
        listener.cancel()
    }

    // MARK: Connections

    private func accept(_ conn: NWConnection) {
        conn.start(queue: queue)
        receive(on: conn, buffer: Data())
    }

    private func receive(on conn: NWConnection, buffer: Data) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, _, isComplete, error in
            guard let self else { conn.cancel(); return }
            var buffer = buffer
            if let data { buffer.append(data) }
            if let end = buffer.range(of: Data("\r\n\r\n".utf8)) {
                let head = buffer[buffer.startIndex..<end.lowerBound]
                let rest = Data(buffer[end.upperBound...])
                guard let request = Self.parse(head) else { conn.cancel(); return }
                Task {
                    let response = await self.handler(request)
                    self.send(response, for: request, on: conn) {
                        self.receive(on: conn, buffer: rest)
                    }
                }
                return
            }
            if isComplete || error != nil || buffer.count > 64 * 1024 {
                conn.cancel()
                return
            }
            self.receive(on: conn, buffer: buffer)
        }
    }

    private static func parse(_ head: Data) -> Request? {
        let lines = String(decoding: head, as: UTF8.self).components(separatedBy: "\r\n")
        let first = lines.first?.split(separator: " ") ?? []
        guard first.count >= 2 else { return nil }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        let path = String(first[1]).components(separatedBy: "?")[0]
        return Request(method: String(first[0]), path: path, headers: headers)
    }

    private func send(_ response: Response, for request: Request, on conn: NWConnection, then next: @escaping @Sendable () -> Void) {
        var status = response.status
        var body = response.body
        var extra: [String] = []

        if status == 200, let range = request.headers["range"], let r = Self.byteRange(range, length: body.count) {
            status = 206
            extra.append("Content-Range: bytes \(r.lowerBound)-\(r.upperBound - 1)/\(body.count)")
            body = body.subdata(in: r)
        }
        let reason = [200: "OK", 206: "Partial Content", 404: "Not Found"][status] ?? "Error"
        var head = "HTTP/1.1 \(status) \(reason)\r\n"
        head += "Content-Type: \(response.contentType)\r\n"
        head += "Content-Length: \(body.count)\r\n"
        head += "Accept-Ranges: bytes\r\n"
        head += "Cache-Control: no-cache\r\n"
        head += "Connection: keep-alive\r\n"
        for line in extra { head += line + "\r\n" }
        head += "\r\n"

        var payload = Data(head.utf8)
        if request.method != "HEAD" { payload.append(body) }
        conn.send(content: payload, completion: .contentProcessed { error in
            if error != nil { conn.cancel() } else { next() }
        })
    }

    /// "bytes=a-b", "bytes=a-" or "bytes=-n".
    static func byteRange(_ header: String, length: Int) -> Range<Int>? {
        guard header.hasPrefix("bytes="), length > 0 else { return nil }
        let spec = header.dropFirst(6).split(separator: ",")[0]
        let parts = spec.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 2 else { return nil }
        if parts[0].isEmpty, let n = Int(parts[1]) {
            return max(0, length - n)..<length
        }
        guard let start = Int(parts[0]), start < length else { return nil }
        let end = Int(parts[1]).map { min($0, length - 1) } ?? length - 1
        return start <= end ? start..<(end + 1) : nil
    }
}

private final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func run(_ body: () -> Void) {
        lock.lock()
        defer { lock.unlock() }
        guard !done else { return }
        done = true
        body()
    }
}
