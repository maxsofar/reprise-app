import Foundation
import Testing
@testable import PlayerCore

struct DiscoveryTests {
    private func ip(_ s: String) -> UInt32 {
        s.split(separator: ".").reduce(0) { $0 << 8 | UInt32($1)! }
    }

    @Test func scansOwnSlash24() {
        let hosts = ServerDiscovery.hosts(near: ip("192.168.3.57"), mask: ip("255.255.255.0"))
        #expect(hosts.count == 254)
        #expect(hosts.first == "192.168.3.57") // this device first, then its neighbours
        #expect(hosts.contains("192.168.3.1") && hosts.contains("192.168.3.254"))
        #expect(!hosts.contains("192.168.3.0") && !hosts.contains("192.168.3.255"))
    }

    @Test func narrowsLargeSubnets() {
        let hosts = ServerDiscovery.hosts(near: ip("10.1.20.5"), mask: ip("255.255.0.0"))
        #expect(hosts.count == 254)
        #expect(hosts.allSatisfy { $0.hasPrefix("10.1.20.") })
    }

    @Test func skipsPublicAndPointToPoint() {
        #expect(ServerDiscovery.hosts(near: ip("8.8.8.8"), mask: ip("255.255.255.0")).isEmpty)
        #expect(ServerDiscovery.hosts(near: ip("192.168.3.57"), mask: ip("255.255.255.255")).isEmpty)
        // Tailscale-style CGNAT addresses aren't a LAN to sweep.
        #expect(ServerDiscovery.hosts(near: ip("100.101.1.2"), mask: ip("255.255.255.0")).isEmpty)
    }

    @Test func recognisesTorrServerEcho() {
        #expect(ServerDiscovery.parseEcho(Data("MatriX.152\n".utf8)) == "MatriX.152")
        #expect(ServerDiscovery.parseEcho(Data("<html><body>router</body></html>".utf8)) == nil)
        #expect(ServerDiscovery.parseEcho(Data()) == nil)
    }

    @Test func recognisesSyncHealth() {
        #expect(ServerDiscovery.parseHealth(Data(#"{"ok": true, "version": 1, "seq": 24}"#.utf8)) == "player-sync v1")
        #expect(ServerDiscovery.parseHealth(Data(#"{"status": "up"}"#.utf8)) == nil)
        // A catalog-only server isn't a sync server.
        #expect(ServerDiscovery.parseHealth(Data(#"{"ok": true, "seq": 0, "sync": false, "catalog": true}"#.utf8)) == nil)
        #expect(ServerDiscovery.parseHealth(Data(#"{"ok": true, "seq": 3, "sync": true, "catalog": true}"#.utf8)) == "player-sync v1")
    }

    @Test func findsServersAmongHosts() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [DiscoveryMockProtocol.self]
        let session = URLSession(configuration: config)
        var found: [DiscoveredServer] = []
        for await server in ServerDiscovery.scan(hosts: ["10.0.0.2", "10.0.0.3", "10.0.0.4"], session: session) {
            found.append(server)
        }
        #expect(Set(found.map(\.address)) == ["10.0.0.3:8090", "10.0.0.3:8095"])
        #expect(found.first { $0.kind == .torrServer }?.detail == "MatriX.152")
    }
}

/// Only 10.0.0.3 runs the servers.
final class DiscoveryMockProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let url = request.url!
        guard url.host == "10.0.0.3" else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotConnectToHost))
            return
        }
        let body = url.path == "/echo" ? "MatriX.152" : #"{"ok":true,"version":1,"seq":3}"#
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
