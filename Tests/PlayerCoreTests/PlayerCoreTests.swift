import Foundation
import Testing
@testable import PlayerCore

// MARK: - Mock HTTP

final class MockURLProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var handler: ((URLRequest) -> (Int, Data))?
    nonisolated(unsafe) static var lastRequest: URLRequest?
    nonisolated(unsafe) static var lastBody: Data?

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lastRequest = request
        Self.lastBody = request.httpBody ?? request.httpBodyStream.map(Self.read)
        let (status, data) = Self.handler?(request) ?? (500, Data())
        let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}

    static func read(_ stream: InputStream) -> Data {
        stream.open(); defer { stream.close() }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while stream.hasBytesAvailable {
            let n = stream.read(&buffer, maxLength: buffer.count)
            if n <= 0 { break }
            data.append(buffer, count: n)
        }
        return data
    }
}

func mockClient(username: String? = nil, password: String? = nil) -> TorrServerClient {
    let config = URLSessionConfiguration.ephemeral
    config.protocolClasses = [MockURLProtocol.self]
    return TorrServerClient(
        config: TorrServerConfig(baseURL: URL(string: "http://nas.local:8090")!, username: username, password: password),
        session: URLSession(configuration: config)
    )
}

// Tests share MockURLProtocol's static state, so they run one at a time.
@Suite(.serialized)
struct TorrServerClientTests {
    @Test func listDecodesStatusAndStoredFiles() async throws {
        MockURLProtocol.handler = { _ in
            (200, Data("""
            [
              {"title":"Big Movie","hash":"ABCDEF","stat":3,"stat_string":"Torrent working",
               "torrent_size":1000,"active_peers":12,"connected_seeders":4,
               "file_stats":[{"id":1,"path":"Big Movie/movie.mkv","length":900},{"id":2,"path":"Big Movie/info.nfo","length":1}]},
              {"name":"From DB","hash":"123","data":"{\\"TorrServer\\":{\\"Files\\":[{\\"id\\":1,\\"path\\":\\"a.mp4\\",\\"length\\":5}]}}"},
              {"hash":"bare"}
            ]
            """.utf8))
        }
        let torrents = try await mockClient().list()
        #expect(torrents.count == 3)
        #expect(torrents[0].hash == "abcdef")
        #expect(torrents[0].title == "Big Movie")
        #expect(torrents[0].videoFiles.map(\.name) == ["movie.mkv"])
        #expect(torrents[0].activePeers == 12)
        #expect(torrents[1].title == "From DB")
        #expect(torrents[1].files == [TorrentFile(id: 1, path: "a.mp4", length: 5)])
        #expect(torrents[2].title == "bare")
        #expect(torrents[2].files.isEmpty)

        let request = try #require(MockURLProtocol.lastRequest)
        #expect(request.httpMethod == "POST")
        #expect(request.url?.path == "/torrents")
        let body = try JSONSerialization.jsonObject(with: try #require(MockURLProtocol.lastBody)) as? [String: Any]
        #expect(body?["action"] as? String == "list")
    }

    @Test func emptyListIsNull() async throws {
        MockURLProtocol.handler = { _ in (200, Data("null".utf8)) }
        #expect(try await mockClient().list().isEmpty)
    }

    @Test func basicAuthHeaderIsSent() async throws {
        MockURLProtocol.handler = { _ in (200, Data("MatriX.135".utf8)) }
        let version = try await mockClient(username: "user", password: "pass").echo()
        #expect(version == "MatriX.135")
        let auth = MockURLProtocol.lastRequest?.value(forHTTPHeaderField: "Authorization")
        #expect(auth == "Basic " + Data("user:pass".utf8).base64EncodedString())
    }

    @Test func unauthorizedIsReported() async throws {
        MockURLProtocol.handler = { _ in (401, Data()) }
        await #expect(throws: TorrServerError.self) { try await mockClient().echo() }
    }

    @Test func activateUsesStreamStat() async throws {
        MockURLProtocol.handler = { _ in
            (200, Data(#"{"hash":"abc","title":"T","stat_string":"Torrent working","file_stats":[{"id":1,"path":"T/a.mkv","length":9}]}"#.utf8))
        }
        let torrent = try await mockClient().activate(hash: "abc")
        #expect(torrent.files.count == 1)
        let url = try #require(MockURLProtocol.lastRequest?.url)
        #expect(url.path == "/stream")
        #expect(url.query == "link=abc&stat")
    }

    @Test func lampaDataFieldIsIgnoredGracefully() async throws {
        MockURLProtocol.handler = { _ in
            (200, Data(#"[{"title":"[LAMPA] Film","category":"movie","hash":"h1","stat":5,"stat_string":"Torrent in db","data":"{\"lampa\":true,\"movie\":{\"id\":1}}"}]"#.utf8))
        }
        let torrents = try await mockClient().list()
        #expect(torrents.first?.title == "[LAMPA] Film")
        #expect(torrents.first?.files.isEmpty == true)
    }

    @Test func streamURLCarriesFileNameAndIndex() {
        let url = mockClient().streamURL(hash: "abc", file: TorrentFile(id: 3, path: "Show/S01E01 Pilot.mkv", length: 0))
        #expect(url.absoluteString == "http://nas.local:8090/stream/S01E01%20Pilot.mkv?link=abc&index=3&play")
    }
}

// MARK: - Config

struct ConfigTests {
    @Test(arguments: [
        ("192.168.1.10", "http://192.168.1.10:8090"),
        ("192.168.1.10:9000", "http://192.168.1.10:9000"),
        ("nas.local", "http://nas.local:8090"),
        ("https://ts.example.com/", "https://ts.example.com"),
        ("http://nas.local:8090/torrserver/", "http://nas.local:8090/torrserver"),
    ])
    func normalizesAddresses(input: String, expected: String) {
        #expect(TorrServerConfig.normalizedURL(from: input)?.absoluteString == expected)
    }

    @Test func rejectsEmpty() {
        #expect(TorrServerConfig.normalizedURL(from: "  ") == nil)
    }
}

// MARK: - Progress

struct ProgressTests {
    func record(_ position: Double, duration: Double = 6000, at date: Date = Date(), device: String = "mac") -> PlaybackProgress {
        PlaybackProgress(source: .torrent(hash: "ABC", fileIndex: 2), title: "movie.mkv", position: position,
                         duration: duration, updatedAt: date, deviceID: device, deviceName: device)
    }

    @Test func keyIsServerIndependentAndCaseInsensitive() {
        #expect(MediaSource.torrent(hash: "ABC", fileIndex: 2).key == "torrent:abc:2")
        #expect(record(10).key == "torrent:abc:2")
    }

    @Test func resumableRules() {
        #expect(!record(10).isResumable)              // too early
        #expect(record(600).isResumable)
        #expect(!record(5800).isResumable)            // in the credits
        #expect(record(600).resumePosition == 595)
    }

    @Test func localStoreKeepsNewestAndPersists() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "/progress.json")
        let store = LocalProgressStore(fileURL: url)
        let now = Date()

        try await store.save(record(600, at: now, device: "ipad"))
        // An older write arriving late (e.g. from an offline device) must not win.
        try await store.save(record(100, at: now.addingTimeInterval(-60), device: "tv"))
        #expect(try await store.progress(for: "torrent:abc:2")?.position == 600)

        try await store.save(record(900, at: now.addingTimeInterval(60), device: "mac"))
        let reopened = LocalProgressStore(fileURL: url)
        let saved = try #require(try await reopened.progress(for: "torrent:abc:2"))
        #expect(saved.position == 900)
        #expect(saved.deviceID == "mac")
        #expect(try await reopened.recent(limit: 10).count == 1)

        try await reopened.remove(key: saved.key)
        #expect(try await reopened.recent(limit: 10).isEmpty)
    }
}

struct TitleInfoTests {
    /// Trimmed from a real Lampa-added torrent.
    static let whiteLotusData = #"{"lampa":true,"movie":{"id":111803,"name":"Белый лотос","original_name":"The White Lotus","title":"Белый лотос","original_title":"The White Lotus","first_air_date":"2021-07-11","overview":"Группа состоятельных гостей…","vote_average":7.599,"poster_path":"/m50tjkb2PuvVmGHifRpVXCMswxn.jpg","backdrop_path":"/qVBIAcZkK5j6WRq7JehJcOMbdgb.jpg","number_of_seasons":3,"source":"tmdb"}}"#

    @Test func lampaSeries() {
        let info = TitleInfo.parse(torrentTitle: "[LAMPA] Белый лотос (1 сезон: 1-6 серии из 6) / The White Lotus / 2021",
                                   poster: "https://image.tmdb.org/t/p/w500//m50tjkb2PuvVmGHifRpVXCMswxn.jpg",
                                   data: Self.whiteLotusData)
        #expect(info.title == "Белый лотос")
        #expect(info.originalTitle == "The White Lotus")
        #expect(info.year == 2021)
        #expect(info.isSeries && info.seasons == 3)
        #expect(info.posterURL?.absoluteString == "https://image.tmdb.org/t/p/w342/m50tjkb2PuvVmGHifRpVXCMswxn.jpg")
        #expect(info.backdropURL?.absoluteString == "https://image.tmdb.org/t/p/w1280/qVBIAcZkK5j6WRq7JehJcOMbdgb.jpg")
        #expect(info.subtitle == "2021 · The White Lotus")
    }

    @Test func lampaFilmWithSameOriginalTitle() {
        let data = #"{"lampa":true,"movie":{"title":"На деревню дедушке 2","original_title":"На деревню дедушке 2","release_date":"2026-07-16","vote_average":5,"poster_path":"/7q.jpg"}}"#
        let info = TitleInfo.parse(torrentTitle: "[LAMPA] На деревню дедушке 2 (2026) TeleCine", poster: nil, data: data)
        #expect(info.title == "На деревню дедушке 2")
        #expect(info.originalTitle == nil)
        #expect(info.year == 2026)
        #expect(!info.isSeries)
    }

    @Test func plainTorrentNameFallback() {
        let info = TitleInfo.parse(torrentTitle: "[Rutracker] Пророк / Next (Ли Тамахори) [2007, BDRip 1080p]",
                                   poster: "http://image.tmdb.org/t/p/w500//ltF.jpg", data: nil)
        #expect(info.title == "Пророк")
        #expect(info.year == 2007)
        #expect(info.posterURL?.absoluteString == "https://image.tmdb.org/t/p/w500/ltF.jpg")
    }

    @Test func episodeLabels() {
        #expect(Torrent.episodeLabel("The.White.Lotus.S01E02.2160p.mkv") == "S1 · E2")
        #expect(Torrent.episodeLabel("Show - 2x05 - Title.mkv") == "S2 · E5")
        #expect(Torrent.episodeLabel("Movie.2160p.x265.mkv") == nil)
    }
}

// MARK: - Up Next

struct UpNextTests {
    let start = Date(timeIntervalSince1970: 1_800_000_000)

    func ep(_ hash: String, _ index: Int, at minutes: Double, position: Double, next: Int? = nil) -> PlaybackProgress {
        PlaybackProgress(source: .torrent(hash: hash, fileIndex: index), title: "Show.S01E0\(index).mkv",
                         position: position, duration: 3000, updatedAt: start.addingTimeInterval(minutes * 60),
                         deviceID: "mac", deviceName: "Mac",
                         next: next.map { NextEpisode(fileIndex: $0, title: "Show.S01E0\($0).mkv") })
    }

    @Test func nextEpisodeFollowsLibraryOrder() {
        let files = [
            TorrentFile(id: 3, path: "Show/Show.S01E10.mkv", length: 1),
            TorrentFile(id: 1, path: "Show/Show.S01E02.mkv", length: 1),
            TorrentFile(id: 4, path: "Show/Show.S01E02.srt", length: 1),
            TorrentFile(id: 2, path: "Show/Show.S01E09.mkv", length: 1),
        ]
        #expect(NextEpisode.after(files[1], in: files) == NextEpisode(fileIndex: 2, title: "Show.S01E09.mkv", path: "Show/Show.S01E09.mkv"))
        #expect(NextEpisode.after(files[3], in: files)?.fileIndex == 3)
        #expect(NextEpisode.after(files[0], in: files) == nil)  // last episode
        let film = TorrentFile(id: 0, path: "RoboCop.1987.mkv", length: 1)
        #expect(NextEpisode.after(film, in: [film, files[1]]) == nil)
    }

    @Test func oneCardPerShowNewestFirst() {
        let items = UpNext.items(from: [
            ep("a", 1, at: 0, position: 1000),
            ep("a", 2, at: 10, position: 1500),
            ep("b", 1, at: 5, position: 600),
        ])
        #expect(items.map(\.record.key) == ["torrent:a:2", "torrent:b:1"])
        #expect(items[0].keys.count == 2)
        #expect(!items[0].isNextEpisode)
    }

    @Test func finishedEpisodeOffersTheNext() {
        let items = UpNext.items(from: [ep("a", 1, at: 0, position: 2990, next: 2)])
        #expect(items.count == 1)
        #expect(items[0].isNextEpisode)
        #expect(items[0].source == .torrent(hash: "a", fileIndex: 2))
        #expect(items[0].fileName == "Show.S01E02.mkv")
        #expect(items[0].fraction == 0)
    }

    @Test func finishedShowsAndGlancesAreLeftOut() {
        // Last episode finished: no next, so the show drops off.
        #expect(UpNext.items(from: [ep("a", 6, at: 0, position: 2990)]).isEmpty)
        // A few seconds of a later episode doesn't hide the half-watched one.
        let items = UpNext.items(from: [ep("a", 1, at: 0, position: 1200), ep("a", 2, at: 5, position: 8)])
        #expect(items.map(\.record.key) == ["torrent:a:1"])
        // Removed cards stay removed.
        var gone = ep("b", 1, at: 0, position: 1200)
        gone.deleted = true
        #expect(UpNext.items(from: [gone]).isEmpty)
    }

    @Test func nextEpisodeSurvivesTheServerRoundTrip() throws {
        let r = ep("a", 1, at: 0, position: 2990, next: 2)
        let back = try ProgressCoding.decoder.decode(PlaybackProgress.self, from: ProgressCoding.encoder.encode(r))
        #expect(back.next == r.next)
    }
}

// MARK: - Track picks

struct TrackPickTests {
    let tracks: [(title: String?, language: String?)] = [
        ("Кравец", "ru"), ("LostFilm", "ru"), (nil, "en"), ("Original", "en"),
    ]

    @Test func sameNameWins() {
        #expect(TrackPick(title: "lostfilm ", language: "ru").bestMatch(in: tracks) == 1)
        // Renamed language tag in another release: the name still finds it.
        #expect(TrackPick(title: "LostFilm", language: "uk").bestMatch(in: tracks) == 1)
    }

    @Test func fallsBackToLanguage() {
        #expect(TrackPick(title: "HDRezka", language: "ru").bestMatch(in: tracks) == 0)
        #expect(TrackPick(title: nil, language: "en").bestMatch(in: tracks) == 2)
        #expect(TrackPick(title: "HDRezka", language: "fr").bestMatch(in: tracks) == nil)
        #expect(TrackPick.subtitlesOff.bestMatch(in: tracks) == nil)
    }

    @Test func rememberedPerShow() {
        func rec(_ hash: String, _ i: Int, _ minutes: Double, audio: TrackPick?, subs: TrackPick? = nil) -> PlaybackProgress {
            PlaybackProgress(source: .torrent(hash: hash, fileIndex: i), title: "e\(i)", position: 100, duration: 3000,
                             updatedAt: Date(timeIntervalSince1970: minutes * 60), deviceID: "d", deviceName: "d",
                             audio: audio, subtitles: subs)
        }
        let records = [
            rec("a", 1, 0, audio: TrackPick(title: "Кравец", language: "ru"), subs: .subtitlesOff),
            rec("a", 2, 10, audio: TrackPick(title: "LostFilm", language: "ru")),
            rec("a", 3, 20, audio: nil),
            rec("b", 1, 30, audio: TrackPick(title: "Other", language: "en")),
        ]
        let picks = TrackPick.remembered(for: .torrent(hash: "A", fileIndex: 4), in: records)
        #expect(picks.audio?.title == "LostFilm")
        #expect(picks.subtitles == .subtitlesOff)
        #expect(TrackPick.remembered(for: .torrent(hash: "c", fileIndex: 1), in: records).audio == nil)
    }

    @Test func picksSurviveTheServerRoundTrip() throws {
        let r = PlaybackProgress(source: .torrent(hash: "a", fileIndex: 1), title: "e1", position: 1, duration: 2,
                                 deviceID: "d", deviceName: "d", audio: TrackPick(title: "LostFilm", language: "ru"),
                                 subtitles: .subtitlesOff)
        let back = try ProgressCoding.decoder.decode(PlaybackProgress.self, from: ProgressCoding.encoder.encode(r))
        #expect(back.audio == r.audio && back.subtitles == r.subtitles)
        // Older records without picks still load.
        let old = #"{"key":"torrent:a:1","source":{"torrent":{"hash":"a","fileIndex":1}},"title":"x","position":1,"duration":2,"updatedAt":0,"deviceID":"d","deviceName":"d"}"#
        #expect(try ProgressCoding.decoder.decode(PlaybackProgress.self, from: Data(old.utf8)).audio == nil)
    }
}

// MARK: - Release names

struct ReleaseTests {
    @Test func qualityBadges() {
        #expect(Torrent.qualityBadges(in: ["[LAMPA] Белый лотос / 4K, HEVC, HDR10, Dolby Vision / Hybrid (2160p)"])
                == ["4K", "Dolby Vision", "HDR"])
        #expect(Torrent.qualityBadges(in: ["RoboCop.1987.BDREMUX.2160p.HDR.DVP8.mkv"]) == ["4K", "Dolby Vision", "HDR"])
        #expect(Torrent.qualityBadges(in: ["Movie.2160p.DV.HDR10+.Atmos.mkv"]) == ["4K", "Dolby Vision", "HDR10+", "Atmos"])
        #expect(Torrent.qualityBadges(in: ["Gravity.Falls.S01E08.WEB-DL.1080p.mkv"]) == ["HD"])
        #expect(Torrent.qualityBadges(in: ["Old.Movie.DVDRip.avi"]) == [])  // "DVD" isn't Dolby Vision
    }

    @Test func seasonsFromFolderNames() {
        #expect(Torrent.episodeLabel("Show/Season 2/Серия 04.avi") == "S2 · E4")
        #expect(Torrent.episodeLabel("Ханна Монтана/Сезон 3/05. Название.mkv") == "S3 · E5")
        #expect(Torrent.episodeLabel("Lost.S01.720p/Episode 7.mkv") == "S1 · E7")
        #expect(Torrent.episodeLabel("2 сезон/E03.mkv") == "S2 · E3")
        // The name's own number wins over the folder's.
        #expect(Torrent.episodeLabel("Season 2/Show.S03E01.mkv") == "S3 · E1")
        // No season anywhere, or nothing that's an episode: not an episode.
        #expect(Torrent.episodeLabel("Show/Серия 04.avi") == nil)
        #expect(Torrent.episodeLabel("Season 2/Making of.mkv") == nil)
        #expect(Torrent.episodeLabel("Movie.2021.1080p/Movie.2021.1080p.mkv") == nil)
    }

    @Test func nextEpisodeInSeasonFolders() {
        let files = [
            TorrentFile(id: 0, path: "Show/Season 1/Серия 01.avi", length: 1),
            TorrentFile(id: 1, path: "Show/Season 1/Серия 02.avi", length: 1),
            TorrentFile(id: 2, path: "Show/Season 2/Серия 01.avi", length: 1),
        ]
        #expect(NextEpisode.after(files[0], in: files)?.fileIndex == 1)
        let next = NextEpisode.after(files[1], in: files)
        #expect(next?.fileIndex == 2)
        #expect(next.flatMap { Torrent.episodeLabel($0.episodePath) } == "S2 · E1")
    }

    @Test func nextEpisodeDecodesWithoutPath() throws {
        let old = try JSONDecoder().decode(NextEpisode.self, from: Data(#"{"fileIndex":3,"title":"Show.S01E04.mkv"}"#.utf8))
        #expect(old.path == nil)
        #expect(old.episodePath == "Show.S01E04.mkv")
    }

    @Test func episodeNumbersSort() {
        let names = ["Show.S02E01.mkv", "Show.S01E10.mkv", "Show.S01E02.mkv"]
        #expect(names.compactMap(Torrent.episodeNumber).sorted().map(\.episode) == [2, 10, 1])
        #expect(Torrent.episodeLabel("Show.1x05.mkv") == "S1 · E5")
    }
}
