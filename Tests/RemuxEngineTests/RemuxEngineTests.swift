import AVFoundation
import Foundation
import CFFmpeg
import Testing
@testable import RemuxEngine

struct CodecStringTests {
    @Test func hevcMain10FromHvcC() {
        // general_profile_idc=2 (Main 10), compat flags 0x20000000, constraints 0x90, level 153.
        var hvcC = Data([1, 0x02, 0x20, 0x00, 0x00, 0x00, 0x90, 0, 0, 0, 0, 0, 153])
        hvcC.append(contentsOf: [0xF0, 0, 0xFC, 0xFD, 0xFA, 0xFA, 0, 0, 0x0F, 0])
        #expect(CodecStrings.hevc(hvcC) == "hvc1.2.4.L153.90")
    }

    @Test func av1FromAv1C() {
        // marker/version 0x81, profile 0 level 8 (4.0), main tier, 10-bit.
        #expect(CodecStrings.av1(Data([0x81, 0x08, 0x40, 0x00])) == "av01.0.08M.10")
    }

    @Test func dolbyVisionSupplementalCodecs() {
        #expect(CodecStrings.supplemental(.compatible(profile: 8, level: 6, compatibility: 1)) == "dvh1.08.06/db1p")
        #expect(CodecStrings.supplemental(.compatible(profile: 8, level: 9, compatibility: 4)) == "dvh1.08.09/db4h")
        #expect(CodecStrings.supplemental(.profile5(level: 6)) == nil)
    }

    /// MKVs without a Colour element report "unspecified"; Dolby Vision must still be labelled HDR,
    /// or AVFoundation rejects the stream with -12927 (The White Lotus WEB-DL).
    @Test func videoRangeFollowsDolbyVisionWhenUntagged() {
        var par = avcodec_parameters_alloc()
        defer { avcodec_parameters_free(&par) }
        par!.pointee.codec_id = AV_CODEC_ID_HEVC
        #expect(CodecStrings.videoRange(par!, dv: .none) == "SDR")
        #expect(CodecStrings.videoRange(par!, dv: .compatible(profile: 8, level: 6, compatibility: 1)) == "PQ")
        #expect(CodecStrings.videoRange(par!, dv: .compatible(profile: 8, level: 6, compatibility: 4)) == "HLG")
        #expect(CodecStrings.videoRange(par!, dv: .profile5(level: 6)) == "PQ")
        par!.pointee.color_trc = AVCOL_TRC_ARIB_STD_B67
        #expect(CodecStrings.videoRange(par!, dv: .none) == "HLG")
    }

    @Test func languageCodes() {
        #expect(Playlists.bcp47("rus") == "ru")
        #expect(Playlists.bcp47("eng") == "en")
        #expect(Playlists.bcp47("und") == nil)
    }

    @Test func byteRanges() {
        #expect(LocalHTTPServer.byteRange("bytes=0-1", length: 10) == 0..<2)
        #expect(LocalHTTPServer.byteRange("bytes=5-", length: 10) == 5..<10)
        #expect(LocalHTTPServer.byteRange("bytes=-3", length: 10) == 7..<10)
        #expect(LocalHTTPServer.byteRange("bytes=20-", length: 10) == nil)
    }

    @Test func fragmentLayout() {
        let samples = [
            FragmentedMP4.Sample(duration: 512, data: Data([1, 2, 3]), isSync: true, compositionOffset: 0),
            FragmentedMP4.Sample(duration: 512, data: Data([4, 5]), isSync: false, compositionOffset: -512),
        ]
        let frag = FragmentedMP4.makeFragment(sequence: 7, baseDecodeTime: 90_000, samples: samples)
        let boxes = FragmentedMP4.topLevelBoxes(frag)
        #expect(boxes.map(\.type) == ["moof", "mdat"])
        #expect(frag.suffix(5) == Data([1, 2, 3, 4, 5]))
        // trun data offset points at the first payload byte.
        let moofSize = boxes[0].range.count
        let trun = frag.range(of: Data("trun".utf8))!.lowerBound
        #expect(frag.readUInt32(at: trun + 8) == 2)
        #expect(Int(frag.readUInt32(at: trun + 12)) == moofSize + 8)
    }
}

/// End-to-end: MKV → HLS/fMP4 → AVFoundation.
@Suite(.serialized)
struct RemuxIntegrationTests {
    static let testMedia = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        .appendingPathComponent("scripts/testmedia")

    static var sampleMKV: URL { testMedia.appendingPathComponent("Test Show S01/S01E01 Pilot.mkv") }

    /// Optional real-world sample (Dolby Vision MKV): PLAYER_DV_SAMPLE=/path/file.mkv swift test
    static var dvSample: URL? {
        ProcessInfo.processInfo.environment["PLAYER_DV_SAMPLE"].map { $0.hasPrefix("http") ? URL(string: $0)! : URL(fileURLWithPath: $0) }
    }

    @Test(.enabled(if: FileManager.default.fileExists(atPath: sampleMKV.path)))
    func h264MKVPlaysThroughAVPlayer() async throws {
        try await playAndCheck(Self.sampleMKV, minDuration: 50)
    }

    /// Old video (XviD in AVI, MP3 sound) is converted to H.264 + AC-3, so AVPlayer can play it.
    /// PLAYER_OLD_SAMPLE=/path/or/url overrides the small generated sample.
    static var oldSample: URL {
        ProcessInfo.processInfo.environment["PLAYER_OLD_SAMPLE"].map { $0.hasPrefix("http") ? URL(string: $0)! : URL(fileURLWithPath: $0) }
            ?? testMedia.appendingPathComponent("xvid-mp3.avi")
    }

    @Test(.enabled(if: FileManager.default.fileExists(atPath: oldSample.path) || oldSample.scheme == "http"))
    func xvidAVIPlaysThroughAVPlayer() async throws {
        let summary = try await playAndCheck(Self.oldSample, minDuration: 25)
        #expect(summary.video.contains("H.264"), "\(summary.video)")
        #expect(summary.audioTracks.count == 1, "\(summary.audioTracks)")
    }

    @Test(.enabled(if: dvSample != nil))
    func dolbyVisionMKVPlaysThroughAVPlayer() async throws {
        let summary = try await playAndCheck(Self.dvSample!, minDuration: 30)
        print("DV sample:", summary.headline, summary.audioTracks)
        #expect(summary.dolbyVision?.hasPrefix("Dolby Vision 8") == true)
    }

    static var dtsTrueHDMKV: URL { testMedia.appendingPathComponent("dts-truehd.mkv") }

    /// DTS and TrueHD tracks become AC-3 renditions whose segments join exactly, and AVPlayer
    /// plays the result (scripts/testmedia/dts-truehd.mkv, see README).
    @Test(.enabled(if: FileManager.default.fileExists(atPath: dtsTrueHDMKV.path)))
    func trackLabelsMatchAVFoundationOptions() async throws {
        let session = try await RemuxSession.open(url: Self.dtsTrueHDMKV)
        defer { session.close() }
        let asset = AVURLAsset(url: session.playlistURL)
        let item = AVPlayerItem(asset: asset)
        let player = AVPlayer(playerItem: item)
        player.isMuted = true
        let deadline = Date().addingTimeInterval(30)
        while item.status == .unknown, Date() < deadline { try await Task.sleep(for: .milliseconds(100)) }
        #expect(item.status == .readyToPlay)

        // The player's menus pair the session's labels with AVFoundation's options by position.
        let loaded = try await asset.loadMediaSelectionGroup(for: .audible)
        let group = try #require(loaded)
        let labels = session.summary.audio
        #expect(labels.map(\.language) == ["en", "de"])  // file tags are ISO 639-2 ("deu")
        #expect(group.options.map { $0.locale?.language.languageCode?.identifier } == labels.map(\.language))
        #expect(labels.allSatisfy { $0.name.contains("Dolby Digital") })

        item.select(group.options[1], in: group)
        #expect(item.currentMediaSelection.selectedMediaOption(in: group) == group.options[1])
        player.pause()
    }

    @Test(.enabled(if: FileManager.default.fileExists(atPath: dtsTrueHDMKV.path)))
    func dtsAndTrueHDAreConvertedToAC3() async throws {
        let session = try await RemuxSession.open(url: Self.dtsTrueHDMKV)
        defer { session.close() }
        print(session.summary.audioTracks)
        #expect(session.summary.skippedAudio.isEmpty)
        #expect(session.summary.audioTracks.count == 2)
        #expect(session.summary.audioTracks.allSatisfy { $0.contains("→ Dolby Digital 5.1") })
        let master = try String(contentsOf: session.playlistURL, encoding: .utf8)
        #expect(master.contains("CODECS=\"avc1.") && master.contains(",ac-3\""))

        let base = session.playlistURL.deletingLastPathComponent()
        for track in ["a0", "a1"] {
            var expectedStart: UInt64?
            for i in 0..<5 {
                let (data, _) = try await URLSession.shared.data(from: base.appendingPathComponent("\(track)/seg\(i).m4s"))
                let (start, count) = Self.fragmentTiming(data)
                #expect(count > 0, "\(track) seg\(i) has no audio")
                if let expectedStart { #expect(start == expectedStart, "\(track) seg\(i) starts at \(start), expected \(expectedStart)") }
                expectedStart = start + UInt64(count) * 1536
            }
        }
        try await playAndCheck(Self.dtsTrueHDMKV, minDuration: 25)
    }

    /// tfdt base decode time and trun sample count of a single-track fragment.
    static func fragmentTiming(_ data: Data) -> (start: UInt64, count: Int) {
        let bytes = [UInt8](data)
        func find(_ type: String) -> Int? {
            let t = Array(type.utf8)
            return (0..<(bytes.count - 4)).first { bytes[$0..<$0 + 4].elementsEqual(t) }
        }
        func u32(_ o: Int) -> UInt64 { bytes[o..<o + 4].reduce(0) { $0 << 8 | UInt64($1) } }
        guard let tfdt = find("tfdt"), let trun = find("trun") else { return (0, 0) }
        return (u32(tfdt + 8) << 32 | u32(tfdt + 12), Int(u32(trun + 8)))
    }

    @discardableResult
    func playAndCheck(_ file: URL, minDuration: Double) async throws -> MediaSummary {
        let session = try await RemuxSession.open(url: file)
        defer { session.close() }
        let master = try String(contentsOf: session.playlistURL, encoding: .utf8)
        print(master)
        #expect(master.contains("#EXT-X-STREAM-INF"))
        #expect(session.summary.segmentCount > 1)

        // Segments must line up: every fragment's decode time continues from the previous.
        let base = session.playlistURL.deletingLastPathComponent()
        let (initData, _) = try await URLSession.shared.data(from: base.appendingPathComponent("v/init.mp4"))
        #expect(FragmentedMP4.topLevelBoxes(initData).map(\.type).contains("moov"))

        // PLAYER_DUMP_DIR=/path: write init + first segments as plain MP4 files for inspection.
        if let dir = ProcessInfo.processInfo.environment["PLAYER_DUMP_DIR"] {
            for track in ["v", "a0", "a1"] {
                guard let (ini, r) = try? await URLSession.shared.data(from: base.appendingPathComponent("\(track)/init.mp4")),
                      (r as? HTTPURLResponse)?.statusCode == 200 else { continue }
                var file = ini
                let from = ProcessInfo.processInfo.environment["PLAYER_DUMP_FROM"].flatMap(Int.init) ?? 0
                for i in from..<from + 4 {
                    file.append(try await URLSession.shared.data(from: base.appendingPathComponent("\(track)/seg\(i).m4s")).0)
                }
                try file.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(track).mp4"))
            }
        }

        let asset = AVURLAsset(url: session.playlistURL)
        let item = AVPlayerItem(asset: asset)
        let player = AVPlayer(playerItem: item)
        player.isMuted = true

        let deadline = Date().addingTimeInterval(60)
        while item.status == .unknown, Date() < deadline { try await Task.sleep(for: .milliseconds(100)) }
        if let error = item.error { Issue.record("AVPlayerItem failed: \(error) \((error as NSError).userInfo)") }
        #expect(item.status == .readyToPlay)
        let duration = item.duration.seconds
        #expect(duration >= minDuration, "duration \(duration)")

        // Play from the start, then seek into a later segment and play again.
        player.play()
        try await Task.sleep(for: .seconds(3))
        let t1 = player.currentTime().seconds
        #expect(t1 > 1, "playback didn't advance: \(t1)")

        let target = duration * 0.6
        // Frame-accurate, as the app seeks.
        _ = await player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        player.play()
        try await Task.sleep(for: .seconds(3))
        let t2 = player.currentTime().seconds
        #expect(t2 > target + 1, "after seek to \(target) time is \(t2)")
        #expect(item.status == .readyToPlay)
        if let log = item.errorLog() { for e in log.events { print("HLS error log:", e.errorStatusCode, e.errorComment ?? "") } }
        // Show the subtitle cues of the segment we seeked into.
        let seekSegment = Int(target / 4)
        for n in session.summary.subtitleTracks.indices {
            if let vtt = try? String(contentsOf: base.appendingPathComponent("s\(n)/seg\(seekSegment).vtt"), encoding: .utf8) {
                print("s\(n) seg\(seekSegment):", vtt.split(separator: "\n").dropFirst(2).prefix(6).joined(separator: " | "))
            }
        }
        player.pause()
        return session.summary
    }
}

// MARK: - Subtitles

struct WebVTTTests {
    @Test func srtKeepsBasicStylingAndEscapes() {
        let text = WebVTT.text(from: Data("Hello <i>world</i> & <font color=\"#ff0\">friends</font>".utf8), codec: AV_CODEC_ID_SUBRIP)
        #expect(text == "Hello <i>world</i> &amp; friends")
    }

    @Test func srtDropsOverridesAndArrows() {
        #expect(WebVTT.text(from: Data("{\\an8}Top line\r\n2 --> 3".utf8), codec: AV_CODEC_ID_SUBRIP) == "Top line\n2 --&gt; 3")
        #expect(WebVTT.text(from: Data("  \r\n ".utf8), codec: AV_CODEC_ID_SUBRIP) == nil)
    }

    @Test func assDialogue() {
        let event = "0,0,Default,,0,0,0,,{\\i1}Привет{\\i0}\\Nмир{\\b1} <3"
        #expect(WebVTT.text(from: Data(event.utf8), codec: AV_CODEC_ID_ASS) == "<i>Привет</i>\nмир<b> &lt;3</b>")
    }

    @Test func assDrawingsAreSkipped() {
        let event = "1,0,Default,,0,0,0,,{\\p1}m 0 0 l 100 0 100 100{\\p0}"
        #expect(WebVTT.text(from: Data(event.utf8), codec: AV_CODEC_ID_ASS) == nil)
    }

    @Test func segmentFormat() {
        let vtt = WebVTT.segment([.init(start: 3725.5, end: 3727, text: "Hi")])
        #expect(vtt.hasPrefix("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n"))
        #expect(vtt.contains("01:02:05.500 --> 01:02:07.000\nHi\n"))
    }
}

/// Collects subtitle text AVPlayer renders, with the item time it was shown at.
final class LegibleCollector: NSObject, AVPlayerItemLegibleOutputPushDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var _seen: [(time: Double, text: String)] = []
    var seen: [(time: Double, text: String)] { lock.withLock { _seen } }

    func legibleOutput(_ output: AVPlayerItemLegibleOutput, didOutputAttributedStrings strings: [NSAttributedString],
                       nativeSampleBuffers nativeSamples: [Any], forItemTime itemTime: CMTime) {
        let text = strings.map(\.string).joined(separator: "\n")
        guard !text.isEmpty else { return }
        lock.withLock { _seen.append((itemTime.seconds, text)) }
    }
}

@Suite(.serialized)
struct SubtitleIntegrationTests {
    static var file: URL { RemuxIntegrationTests.testMedia.appendingPathComponent("Test Show S01/S01E03 Subtitles.mkv") }

    @Test(.enabled(if: FileManager.default.fileExists(atPath: file.path)))
    func subtitlesReachAVPlayer() async throws {
        let session = try await RemuxSession.open(url: Self.file)
        defer { session.close() }
        let master = try String(contentsOf: session.playlistURL, encoding: .utf8)
        #expect(master.contains("TYPE=SUBTITLES"))
        #expect(master.contains("SUBTITLES=\"subs\""))
        #expect(session.summary.subtitleTracks.count == 2)

        let base = session.playlistURL.deletingLastPathComponent()
        let vtt = try String(contentsOf: base.appendingPathComponent("s0/seg0.vtt"), encoding: .utf8)
        #expect(vtt.contains("00:00:01.000 --> 00:00:03.500\nHello <i>world</i> &amp; friends"))

        let asset = AVURLAsset(url: session.playlistURL)
        let item = AVPlayerItem(asset: asset)
        let collector = LegibleCollector()
        let output = AVPlayerItemLegibleOutput()
        output.setDelegate(collector, queue: .main)
        item.add(output)
        let player = AVPlayer(playerItem: item)
        player.isMuted = true

        let group = try #require(try await asset.loadMediaSelectionGroup(for: .legible))
        print("legible options:", group.options.map(\.displayName))
        #expect(group.options.count >= 2)
        let english = try #require(group.options.first { $0.extendedLanguageTag == "en" })
        item.select(english, in: group)

        let deadline = Date().addingTimeInterval(30)
        while item.status == .unknown, Date() < deadline { try await Task.sleep(for: .milliseconds(100)) }
        #expect(item.status == .readyToPlay)

        player.play()
        try await Task.sleep(for: .seconds(4))
        _ = await player.seek(to: CMTime(seconds: 36, preferredTimescale: 600))
        player.play()
        try await Task.sleep(for: .seconds(3))
        player.pause()

        let seen = collector.seen
        print("subtitles seen:", seen)
        let hello = seen.first { $0.text.contains("Hello world") }
        #expect(hello != nil)
        #expect(hello.map { abs($0.time - 1.0) < 0.6 } == true, "first cue shown at \(String(describing: hello?.time))")
        let after = seen.first { $0.text.contains("After the seek") }
        #expect(after.map { abs($0.time - 37.0) < 0.6 } == true, "cue after seek shown at \(String(describing: after?.time))")
    }
}
