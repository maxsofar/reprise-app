import CFFmpeg
import Foundation

/// What the engine found in the file, for the player UI.
/// A track as the player's menus show it, in the order of the playlist's renditions (which is
/// the order of AVFoundation's media selection options).
public struct TrackLabel: Hashable, Sendable {
    /// The menu entry, e.g. "LostFilm · Russian (Dolby Digital 5.1)". Unique within its kind.
    public let name: String
    /// The track's own name in the file, e.g. "LostFilm".
    public let title: String?
    /// BCP 47 / ISO 639-1, e.g. "ru".
    public let language: String?
    public let isForced: Bool
}

public struct MediaSummary: Sendable {
    public let video: String
    public let resolution: String
    public let dynamicRange: String
    public let dolbyVision: String?
    public let audioTracks: [String]
    public let skippedAudio: [String]
    public let subtitleTracks: [String]
    public let skippedSubtitles: [String]
    public let duration: Double
    public let segmentCount: Int
    public var audio: [TrackLabel] = []
    public var subtitles: [TrackLabel] = []
    /// Picture subtitles (PGS, VobSub): not in the playlist; see ``RemuxSession/bitmapEvents(track:)``.
    public var bitmapSubtitles: [TrackLabel] = []

    public var headline: String {
        ([video, resolution, dolbyVision ?? dynamicRange]).joined(separator: " · ")
    }
}

/// Plays a non-MP4 file (typically MKV) through AVPlayer by serving it as HLS with fragmented
/// MP4 segments from localhost. Video is copied, never re-encoded, so HDR10 and Dolby Vision
/// reach the system decoders untouched. Audio is copied too (Atmos included), except DTS and
/// TrueHD, which Apple can't decode: those are converted to AC-3.
public final class RemuxSession: @unchecked Sendable {
    public private(set) var playlistURL = URL(string: "about:blank")!
    public private(set) var summary = MediaSummary(video: "", resolution: "", dynamicRange: "", dolbyVision: nil,
                                                   audioTracks: [], skippedAudio: [], subtitleTracks: [],
                                                   skippedSubtitles: [], duration: 0, segmentCount: 0)

    private let queue = DispatchQueue(label: "player.remux.demux", qos: .userInitiated)
    private let abort = Demuxer.AbortFlag()
    private var demuxer: Demuxer!
    private var server: LocalHTTPServer!
    private var store: SegmentStore!
    private let token = UUID().uuidString

    // Fixed after `open`; read from the HTTP handler.
    private var masterPlaylist = ""
    private var mediaPlaylist = ""
    private var subtitlePlaylist = ""
    private var subtitleTracks: [Int: TrackInfo] = [:]
    private var videoInit: FragmentedMP4.InitSegment!
    private var audioInits: [Int: FragmentedMP4.InitSegment] = [:]
    private var audioTracks: [Int: TrackInfo] = [:]
    private var transcoders: [Int: AudioTranscoder] = [:]
    /// Set for video Apple can't decode: its packets leave here as H.264.
    private var videoTranscoder: VideoTranscoder?
    private var videoFrameDuration: Int64 = 1
    /// Picture subtitle packets of the segments built lately (demux queue only). Every track's are
    /// kept, so switching tracks works for what is already buffered.
    private var bitmapPackets: [Int: [DemuxedPacket]] = [:]
    private var bitmapDecoder: (stream: Int32, decoder: BitmapSubtitleDecoder)?
    private var bitmapDecoded: [Int: [BitmapSubtitleEvent]] = [:]
    private let shownLock = NSLock()
    private var shownEvents: [BitmapSubtitleEvent] = []

    /// Opens the stream, reads its index and first segment, and starts the local server.
    public static func open(url: URL, headers: [String: String] = [:]) async throws -> RemuxSession {
        let session = RemuxSession()
        try await session.run { try session.prepareSync(url: url, headers: headers) }
        session.store = SegmentStore(count: session.demuxer.segments.count) { [weak session] i in
            guard let session else { throw CancellationError() }
            return try await session.run { try session.buildSegmentSync(i) }
        }
        session.server = try LocalHTTPServer { [weak session] request in
            await session?.handle(request) ?? .notFound
        }
        let port = try await session.server.start()
        session.playlistURL = URL(string: "http://127.0.0.1:\(port)/\(session.token)/master.m3u8")!
        return session
    }

    private init() {}

    public func close() {
        abort.value = true
        server?.stop()
    }

    deinit {
        close()
        var p: UnsafeMutablePointer<AVCodecParameters>? = transcodedParameters
        avcodec_parameters_free(&p)
    }

    // MARK: Demux queue

    private func run<T>(_ work: @escaping () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<T, Error>) in
            let box = UncheckedBox(work)
            queue.async { cont.resume(with: Result { try box.value() }) }
        }
    }

    private func prepareSync(url: URL, headers: [String: String]) throws {
        let d = try Demuxer(url: url.isFileURL ? url.path : url.absoluteString, headers: headers, abort: abort)
        demuxer = d
        let vst = d.stream(d.video.streamIndex)
        var par = vst.pointee.codecpar!
        var dv = DolbyVisionMode.detect(par)
        var videoCodec = d.video.codecID
        if d.video.transcode {
            // The H.264 we'll produce is what the playlist and the init segment describe.
            let vt = try VideoTranscoder(stream: vst)
            videoTranscoder = vt
            try vt.withCodecParameters { encoded in
                let copy = avcodec_parameters_alloc()!
                avcodec_parameters_copy(copy, encoded)
                transcodedParameters = copy
            }
            par = transcodedParameters!
            dv = .none
            videoCodec = AV_CODEC_ID_H264
        }

        let fr = vst.pointee.avg_frame_rate.num > 0 ? vst.pointee.avg_frame_rate : vst.pointee.r_frame_rate
        let frameRate = fr.num > 0 && fr.den > 0 ? Double(fr.num) / Double(fr.den) : nil

        // The first segment provides packets for every track's codec config.
        var first = try d.readSegment(0)
        if let vt = videoTranscoder {
            let converted = try vt.convert(segmentStart: d.segments[0].start,
                                           packets: first.filter { $0.streamIndex == d.video.streamIndex })
            first = first.filter { $0.streamIndex != d.video.streamIndex } + converted
        }
        let vPackets = first.filter { $0.streamIndex == d.video.streamIndex }
        guard !vPackets.isEmpty else { throw RemuxError.muxing("first segment has no video") }

        var dropDV = false
        if case .baseLayerOnly = dv { dropDV = true }
        videoInit = try FragmentedMP4.makeInitSegment(
            parameters: par, timeBase: d.video.timeBase, codecTag: CodecStrings.videoTag(videoCodec, dv: dv),
            dropDolbyVision: dropDV, firstPackets: vPackets)
        let ts = AVRational(num: 1, den: videoInit.timescale)
        videoFrameDuration = fr.num > 0 ? max(1, av_rescale_q(1, AVRational(num: fr.den, den: fr.num), ts)) : 1

        var renditions: [(index: Int, track: TrackInfo)] = []
        var unplayable = d.skippedAudio
        for (i, t) in d.audio.enumerated() {
            let pk = first.filter { $0.streamIndex == t.streamIndex }
            if t.transcode {
                // DTS / TrueHD: the init segment describes the AC-3 we'll produce.
                guard !pk.isEmpty,
                      let tc = try? AudioTranscoder(stream: d.stream(t.streamIndex)),
                      let encoded = try? tc.encode(segment: 0, packets: pk), !encoded.isEmpty,
                      let initSeg = try? tc.withCodecParameters({ par in
                          try FragmentedMP4.makeInitSegment(
                              parameters: par, timeBase: tc.timeBase, codecTag: CodecStrings.audioTag(AV_CODEC_ID_AC3),
                              dropDolbyVision: false, firstPackets: encoded)
                      })
                else {
                    unplayable.append([t.language, t.title, t.codecName.uppercased()].compactMap { $0 }.joined(separator: " · "))
                    continue
                }
                let rendition = t.convertedToAC3(channels: tc.channels, sampleRate: tc.sampleRate, timeBase: tc.timeBase)
                transcoders[i] = tc
                audioInits[i] = initSeg
                audioTracks[i] = rendition
                renditions.append((i, rendition))
                continue
            }
            guard !pk.isEmpty,
                  let initSeg = try? FragmentedMP4.makeInitSegment(
                      source: d.stream(t.streamIndex), codecTag: CodecStrings.audioTag(t.codecID),
                      dropDolbyVision: false, firstPackets: pk)
            else { continue }
            audioInits[i] = initSeg
            audioTracks[i] = t
            renditions.append((i, t))
        }

        let subtitleRenditions = d.subtitles.enumerated().map { (index: $0.offset, track: $0.element) }
        for (i, t) in subtitleRenditions { subtitleTracks[i] = t }

        masterPlaylist = Playlists.master(video: d.video, par: par, dv: dv, frameRate: frameRate,
                                          bitRate: videoTranscoder == nil ? d.ctx.pointee.bit_rate : par.pointee.bit_rate * 2 + 400_000, audio: renditions,
                                          subtitles: subtitleRenditions)
        mediaPlaylist = Playlists.media(segments: d.segments)
        subtitlePlaylist = Playlists.media(segments: d.segments, subtitles: true)

        keepBitmapPackets(segment: 0, packets: first)
        let fragments = try makeFragments(segment: 0, packets: first)
        firstSegment = fragments

        let p = par.pointee
        let height = p.height
        let resolution = height >= 2000 ? "4K" : height >= 1000 ? "1080p" : height >= 700 ? "720p" : "\(p.width)×\(height)"
        summary = MediaSummary(
            video: d.video.codecName.uppercased() + (d.video.profileName.map { " \($0)" } ?? "") + (d.video.transcode ? " → H.264" : ""),
            resolution: resolution,
            dynamicRange: CodecStrings.videoRange(par, dv: dv).replacingOccurrences(of: "PQ", with: "HDR10"),
            dolbyVision: dv.label,
            audioTracks: renditions.map { Playlists.audioName($0.track) },
            skippedAudio: unplayable,
            subtitleTracks: subtitleRenditions.map { Playlists.subtitleName($0.track) },
            skippedSubtitles: d.skippedSubtitles,
            duration: d.segments.reduce(0) { $0 + $1.duration },
            segmentCount: d.segments.count,
            audio: Playlists.labels(renditions.map(\.track), name: Playlists.audioName),
            subtitles: Playlists.labels(subtitleRenditions.map(\.track), name: Playlists.subtitleName))
        summary.bitmapSubtitles = Playlists.labels(d.bitmapSubtitles, name: Playlists.subtitleName)
    }

    private var firstSegment: [String: Data]?
    /// The H.264 settings of converted video, kept for the playlist (freed with the session).
    private var transcodedParameters: UnsafeMutablePointer<AVCodecParameters>?

    private func buildSegmentSync(_ i: Int) throws -> [String: Data] {
        if i == 0, let cached = firstSegment {
            firstSegment = nil
            return cached
        }
        var packets = try demuxer.readSegment(i)
        if let vt = videoTranscoder {
            let converted = try vt.convert(segmentStart: demuxer.segments[i].start,
                                           packets: packets.filter { $0.streamIndex == demuxer.video.streamIndex })
            packets = packets.filter { $0.streamIndex != demuxer.video.streamIndex } + converted
        }
        keepBitmapPackets(segment: i, packets: packets)
        return try makeFragments(segment: i, packets: packets)
    }

    // MARK: Picture subtitles

    /// Segments of picture subtitle packets kept: a few minutes, well past what the player buffers.
    private static let bitmapSegmentsKept = 60

    private func keepBitmapPackets(segment i: Int, packets: [DemuxedPacket]) {
        let indices = Set(demuxer.bitmapSubtitles.map(\.streamIndex))
        guard !indices.isEmpty else { return }
        bitmapPackets[i] = packets.filter { indices.contains($0.streamIndex) }
        decodeBitmapSegment(i)
        while bitmapPackets.count > Self.bitmapSegmentsKept,
              let farthest = bitmapPackets.keys.max(by: { abs($0 - i) < abs($1 - i) }) {
            bitmapPackets[farthest] = nil
            bitmapDecoded[farthest] = nil
        }
        if bitmapDecoder != nil { publishBitmapEvents() }
    }

    /// Shows picture track `track` (its position in ``MediaSummary/bitmapSubtitles``), or none.
    /// What is already buffered is decoded right away; the rest as it is read.
    public func showBitmapTrack(_ track: Int?) {
        shownLock.withLock { shownEvents = [] }
        queue.async { [self] in
            bitmapDecoder = nil
            bitmapDecoded = [:]
            guard let track, demuxer.bitmapSubtitles.indices.contains(track) else { return }
            let info = demuxer.bitmapSubtitles[track]
            guard let decoder = BitmapSubtitleDecoder(stream: demuxer.stream(info.streamIndex)) else { return }
            bitmapDecoder = (info.streamIndex, decoder)
            for i in bitmapPackets.keys.sorted() { decodeBitmapSegment(i) }
            publishBitmapEvents()
        }
    }

    /// What the shown track has on screen at `time` seconds; nil for nothing.
    public func bitmapSubtitle(at time: Double) -> BitmapSubtitleEvent? {
        shownLock.withLock {
            // A display set stays until the next one; the cap covers a clearing one that was skipped over.
            guard let event = shownEvents.last(where: { $0.time <= time }),
                  !event.pictures.isEmpty, time - event.time < 15 else { return nil }
            return event
        }
    }

    private func decodeBitmapSegment(_ i: Int) {
        guard let (stream, decoder) = bitmapDecoder else { return }
        bitmapDecoded[i] = bitmapPackets[i, default: []].filter { $0.streamIndex == stream }.compactMap { decoder.decode($0) }
    }

    private func publishBitmapEvents() {
        let events = bitmapDecoded.values.flatMap { $0 }.sorted { $0.time < $1.time }
        shownLock.withLock { shownEvents = events }
    }

    // MARK: Packets → fragments

    private func makeFragments(segment i: Int, packets: [DemuxedPacket]) throws -> [String: Data] {
        let d = demuxer!
        var out: [String: Data] = [:]
        let seq = UInt32(i + 1)

        // Video. Matroska only stores presentation times, so decode times are rebuilt: within a
        // segment (decode order, starting at a keyframe) the k-th decode time is the k-th
        // smallest presentation time. That is continuous across segments, and composition
        // offsets may go negative (trun version 1), which is valid.
        let vts = AVRational(num: 1, den: videoInit.timescale)
        let vp = packets.filter { $0.streamIndex == d.video.streamIndex }
        let pts = vp.map { av_rescale_q($0.pts, d.video.timeBase, vts) }
        let sorted = pts.sorted()
        var vSamples: [FragmentedMP4.Sample] = []
        vSamples.reserveCapacity(vp.count)
        for k in vp.indices {
            let dts = sorted[k]
            let dur = k + 1 < sorted.count ? sorted[k + 1] - dts : videoFrameDuration
            vSamples.append(.init(duration: UInt32(clamping: max(dur, 1)), data: vp[k].data,
                                  isSync: vp[k].isKey, compositionOffset: Int32(clamping: pts[k] - dts)))
        }
        out["v"] = FragmentedMP4.makeFragment(sequence: seq, baseDecodeTime: UInt64(max(0, sorted.first ?? 0)),
                                              samples: vSamples)

        // Audio. Container timestamps are rounded to milliseconds; snap each segment's start to
        // the codec's frame grid and use exact frame durations so there are no gaps or overlaps.
        for (index, t) in audioTracks {
            guard let initSeg = audioInits[index] else { continue }
            let ats = AVRational(num: 1, den: initSeg.timescale)
            let ap = packets.filter { $0.streamIndex == t.streamIndex }
            if let tc = transcoders[index] {
                // Converted audio: AC-3 frames already form one continuous timeline.
                let encoded = try tc.encode(segment: i, packets: ap)
                let base = encoded.first.map { av_rescale_q($0.pts, tc.timeBase, ats) } ?? 0
                let samples = encoded.map {
                    FragmentedMP4.Sample(duration: UInt32(clamping: av_rescale_q($0.duration, tc.timeBase, ats)),
                                         data: $0.data, isSync: true, compositionOffset: 0)
                }
                out["a\(index)"] = FragmentedMP4.makeFragment(sequence: seq, baseDecodeTime: UInt64(max(0, base)), samples: samples)
                continue
            }
            let st = d.stream(t.streamIndex)
            let origin = av_rescale_q(st.pointee.start_time == cff_nopts() ? 0 : st.pointee.start_time, t.timeBase, ats)
            var base: Int64 = 0
            if let firstPts = ap.first?.pts {
                let p = av_rescale_q(firstPts, t.timeBase, ats)
                if t.frameSize > 0 {
                    let fs = Int64(t.frameSize)
                    base = origin + ((p - origin) * 2 + fs) / (2 * fs) * fs
                } else {
                    base = p
                }
            }
            let samples = ap.map { pkt in
                let dur = t.frameSize > 0 ? Int64(t.frameSize) : av_rescale_q(max(pkt.duration, 1), t.timeBase, ats)
                return FragmentedMP4.Sample(duration: UInt32(clamping: dur), data: pkt.data, isSync: true, compositionOffset: 0)
            }
            out["a\(index)"] = FragmentedMP4.makeFragment(sequence: seq, baseDecodeTime: UInt64(max(0, base)), samples: samples)
        }

        // Subtitles: one WebVTT file per segment, cues assigned by start time.
        for (index, t) in subtitleTracks {
            let unit = Double(t.timeBase.num) / Double(t.timeBase.den)
            let cues: [WebVTT.Cue] = packets.filter { $0.streamIndex == t.streamIndex }.compactMap { pkt in
                guard let text = WebVTT.text(from: pkt.data, codec: t.codecID) else { return nil }
                let start = Double(pkt.pts) * unit
                let end = pkt.duration > 0 ? start + Double(pkt.duration) * unit : start + 3
                return WebVTT.Cue(start: start, end: end, text: text)
            }
            out["s\(index)"] = Data(WebVTT.segment(cues).utf8)
        }
        return out
    }

    // MARK: HTTP

    private func handle(_ request: LocalHTTPServer.Request) async -> LocalHTTPServer.Response {
        let parts = request.path.split(separator: "/").map(String.init)
        guard parts.first == token else { return .notFound }
        let rest = Array(parts.dropFirst())

        switch rest.count {
        case 1 where rest[0] == "master.m3u8":
            return .init(status: 200, contentType: "application/vnd.apple.mpegurl", body: Data(masterPlaylist.utf8))
        case 2:
            let track = rest[0], file = rest[1]
            if track.hasPrefix("s"), let n = Int(track.dropFirst()), subtitleTracks[n] != nil {
                if file == "index.m3u8" {
                    return .init(status: 200, contentType: "application/vnd.apple.mpegurl", body: Data(subtitlePlaylist.utf8))
                }
                if file.hasPrefix("seg"), file.hasSuffix(".vtt"), let i = Int(file.dropFirst(3).dropLast(4)) {
                    do {
                        let data = try await store.fragment(segment: i, track: track)
                        return .init(status: 200, contentType: "text/vtt; charset=utf-8", body: data)
                    } catch {
                        return .init(status: 500, contentType: "text/plain", body: Data(error.localizedDescription.utf8))
                    }
                }
                return .notFound
            }
            guard track == "v" || (track.hasPrefix("a") && Int(track.dropFirst()).map { audioInits[$0] != nil } == true) else {
                return .notFound
            }
            if file == "index.m3u8" {
                return .init(status: 200, contentType: "application/vnd.apple.mpegurl", body: Data(mediaPlaylist.utf8))
            }
            if file == "init.mp4" {
                let data = track == "v" ? videoInit.data : audioInits[Int(track.dropFirst())!]!.data
                return .init(status: 200, contentType: "video/mp4", body: data)
            }
            if file.hasPrefix("seg"), file.hasSuffix(".m4s"), let i = Int(file.dropFirst(3).dropLast(4)) {
                do {
                    let data = try await store.fragment(segment: i, track: track)
                    return .init(status: 200, contentType: "video/mp4", body: data)
                } catch {
                    return .init(status: 500, contentType: "text/plain", body: Data(error.localizedDescription.utf8))
                }
            }
            return .notFound
        default:
            return .notFound
        }
    }
}

/// Moves a non-Sendable closure onto the demux queue; only ever run there.
private final class UncheckedBox<T>: @unchecked Sendable {
    let value: T
    init(_ value: T) { self.value = value }
}

/// Builds each segment once, shares it between the video and audio requests, prefetches the
/// next one (keeping TorrServer downloading ahead), and keeps a small window in memory.
actor SegmentStore {
    private let count: Int
    private let build: @Sendable (Int) async throws -> [String: Data]
    private var tasks: [Int: Task<[String: Data], Error>] = [:]

    init(count: Int, build: @escaping @Sendable (Int) async throws -> [String: Data]) {
        self.count = count
        self.build = build
    }

    func fragment(segment i: Int, track: String) async throws -> Data {
        guard i >= 0, i < count else { throw RemuxError.segmentOutOfRange(i) }
        let task = task(for: i)
        do {
            let fragments = try await task.value
            if i + 1 < count { _ = self.task(for: i + 1) }
            trim(around: i)
            guard let data = fragments[track] else { throw RemuxError.muxing("no \(track) in segment \(i)") }
            return data
        } catch {
            tasks[i] = nil
            throw error
        }
    }

    private func task(for i: Int) -> Task<[String: Data], Error> {
        if let t = tasks[i] { return t }
        let build = self.build
        let t = Task { try await build(i) }
        tasks[i] = t
        return t
    }

    private func trim(around i: Int) {
        for key in tasks.keys where key < i - 2 || key > i + 3 {
            tasks[key] = nil
        }
    }
}
