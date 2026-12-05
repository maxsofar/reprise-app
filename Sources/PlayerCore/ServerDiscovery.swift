import Foundation
#if canImport(Darwin)
import Darwin
#endif

/// A server found on the local network by ``ServerDiscovery``.
public struct DiscoveredServer: Hashable, Sendable, Identifiable {
    public enum Kind: Hashable, Sendable {
        case torrServer
        case sync
    }

    public let kind: Kind
    public let host: String
    public let port: Int
    /// What the server said about itself, e.g. "MatriX.152".
    public let detail: String

    public init(kind: Kind, host: String, port: Int, detail: String) {
        self.kind = kind
        self.host = host
        self.port = port
        self.detail = detail
    }

    public var id: String { "\(kind):\(host):\(port)" }
    /// What goes in the settings field.
    public var address: String { "\(host):\(port)" }
}

/// Finds TorrServer and the sync service on the local network without any setup on the servers:
/// neither announces itself (no Bonjour), so this asks every address in the device's own subnet
/// on the default ports. A /24 takes a second or two.
public enum ServerDiscovery {
    public static let torrServerPort = 8090
    public static let syncPort = 8095

    /// Short timeouts: on a LAN a live server answers in milliseconds.
    public static let probeSession: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 1.5
        config.timeoutIntervalForResource = 2.5
        config.waitsForConnectivity = false
        config.httpMaximumConnectionsPerHost = 2
        return URLSession(configuration: config)
    }()

    /// Results arrive as they're found; the stream finishes when every address has been tried.
    public static func scan(hosts: [String]? = nil, session: URLSession = probeSession,
                            maxConcurrent: Int = 96) -> AsyncStream<DiscoveredServer> {
        let hosts = hosts ?? candidateHosts()
        return AsyncStream { continuation in
            let task = Task {
                await withTaskGroup(of: [DiscoveredServer].self) { group in
                    var next = hosts.makeIterator()
                    func addNext() -> Bool {
                        guard let host = next.next() else { return false }
                        group.addTask { await probe(host: host, session: session) }
                        return true
                    }
                    for _ in 0..<maxConcurrent where !addNext() { break }
                    while let found = await group.next() {
                        found.forEach { continuation.yield($0) }
                        if Task.isCancelled { group.cancelAll(); break }
                        _ = addNext()
                    }
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Both default ports on one host.
    static func probe(host: String, session: URLSession) async -> [DiscoveredServer] {
        async let torr = probeTorrServer(host: host, session: session)
        async let sync = probeSync(host: host, session: session)
        return [await torr, await sync].compactMap { $0 }
    }

    static func probeTorrServer(host: String, session: URLSession) async -> DiscoveredServer? {
        guard let url = URL(string: "http://\(host):\(torrServerPort)/echo"),
              let (data, response) = try? await session.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let version = parseEcho(data)
        else { return nil }
        return DiscoveredServer(kind: .torrServer, host: host, port: torrServerPort, detail: version)
    }

    static func probeSync(host: String, session: URLSession) async -> DiscoveredServer? {
        guard let url = URL(string: "http://\(host):\(syncPort)/v1/health"),
              let (data, response) = try? await session.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let detail = parseHealth(data)
        else { return nil }
        return DiscoveredServer(kind: .sync, host: host, port: syncPort, detail: detail)
    }

    /// TorrServer's `/echo` answers with its bare version ("MatriX.152", "1.2.133"). Anything
    /// long or HTML-looking is some other web server on that port.
    static func parseEcho(_ data: Data) -> String? {
        let text = String(decoding: data.prefix(256), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.count <= 48, !text.contains("<"), !text.contains("{") else { return nil }
        return text
    }

    /// player-sync's `/v1/health`: {"ok": true, "version": 1, "seq": N}; nil for one that runs
    /// only the online catalog ("sync": false), which these apps have no use for.
    static func parseHealth(_ data: Data) -> String? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              obj["ok"] as? Bool == true, obj["seq"] is Int, obj["sync"] as? Bool != false
        else { return nil }
        return "player-sync v\(obj["version"] as? Int ?? 1)"
    }

    // MARK: Addresses to try

    /// Every host address in the subnet of each active private IPv4 interface, this device
    /// included (a server may run right here). Subnets larger than /24 are narrowed to the
    /// device's own /24 to keep the scan short.
    public static func candidateHosts() -> [String] {
        var networks: [(UInt32, UInt32)] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return [] }
        defer { freeifaddrs(ifaddr) }
        for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let ifa = ptr.pointee
            let flags = Int32(ifa.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0,
                  let addr = ifa.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
                  let mask = ifa.ifa_netmask
            else { continue }
            let ip = addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            let m = mask.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            networks.append((ip, m))
        }
        var seen = Set<String>()
        var result: [String] = []
        for (ip, mask) in networks {
            for host in hosts(near: ip, mask: mask) where seen.insert(host).inserted {
                result.append(host)
            }
        }
        return result
    }

    /// Hosts to try for one interface; empty for public addresses and point-to-point links
    /// (VPN tunnels with a /32 have no neighbours to find).
    static func hosts(near ip: UInt32, mask: UInt32) -> [String] {
        guard isPrivate(ip) else { return [] }
        let effectiveMask = max(mask, 0xFFFF_FF00) // at most a /24
        guard effectiveMask <= 0xFFFF_FFFC else { return [] } // /31 and /32: nothing to scan
        let network = ip & effectiveMask
        let broadcast = network | ~effectiveMask
        guard broadcast > network + 1 else { return [] }
        // Nearby addresses first: servers usually sit close to the router and to this device.
        return ((network + 1)..<broadcast).sorted { distance($0, ip) < distance($1, ip) }.map(format)
    }

    static func isPrivate(_ ip: UInt32) -> Bool {
        (ip & 0xFF00_0000) == 0x0A00_0000 ||   // 10.0.0.0/8
        (ip & 0xFFF0_0000) == 0xAC10_0000 ||   // 172.16.0.0/12
        (ip & 0xFFFF_0000) == 0xC0A8_0000      // 192.168.0.0/16
    }

    private static func distance(_ a: UInt32, _ b: UInt32) -> UInt32 { a > b ? a - b : b - a }

    static func format(_ ip: UInt32) -> String {
        "\(ip >> 24 & 0xFF).\(ip >> 16 & 0xFF).\(ip >> 8 & 0xFF).\(ip & 0xFF)"
    }
}
