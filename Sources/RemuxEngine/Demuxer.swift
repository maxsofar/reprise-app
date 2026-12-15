import CFFmpeg
import Foundation

public enum RemuxError: LocalizedError, Sendable {
    case ffmpeg(String, Int32)
    case noVideo
    case unsupportedVideo(String)
    case noKeyframeIndex
    case segmentOutOfRange(Int)
    case muxing(String)

    public var errorDescription: String? {
        switch self {
        case let .ffmpeg(call, code):
            var buf = [CChar](repeating: 0, count: 256)
            return "\(call) failed: \(String(cString: cff_err2str(code, &buf, buf.count)))"
        case .noVideo: return "The file has no video track."
        case let .unsupportedVideo(codec): return "\(codec) video can't be played by the Apple engine."
        case .noKeyframeIndex: return "The file has no keyframe index (MKV Cues), so it can't be segmented for seeking."
        case let .segmentOutOfRange(i): return "Segment \(i) doesn't exist."
        case let .muxing(detail): return "Couldn't build MP4 fragment: \(detail)"
        }
    }
}

func check(_ code: Int32, _ call: String) throws {
    if code < 0 { throw RemuxError.ffmpeg(call, code) }
}

/// One compressed frame copied out of FFmpeg. Timestamps are in the source stream's time base.
struct DemuxedPacket {
    let streamIndex: Int32
    let pts: Int64
    let duration: Int64
    let isKey: Bool
    let data: Data
}

/// A track that will be played. Video is always present; audio and subtitle tracks are
/// optional renditions.
struct TrackInfo {
    enum Kind { case video, audio, subtitle }

    let streamIndex: Int32
    let kind: Kind
    let codecID: AVCodecID
    let codecName: String
    let profileName: String?
    let profile: Int32
    let timeBase: AVRational
    let language: String?
    let title: String?
    let isDefault: Bool
    let isForced: Bool
    let channels: Int32
    let sampleRate: Int32
    /// Audio samples per packet, when constant (AC-3/E-AC-3/AAC).
    let frameSize: Int32
    /// Audio Apple can't decode (DTS, TrueHD): converted to AC-3 by ``AudioTranscoder``.
    var transcode = false
    /// For converted tracks, what the file actually contains ("DTS-HD MA", "TrueHD").
    var sourceFormat: String?

    /// The AC-3 rendition a converted track becomes.
    func convertedToAC3(channels: Int32, sampleRate: Int32, timeBase: AVRational) -> TrackInfo {
        var t = TrackInfo(streamIndex: streamIndex, kind: kind, codecID: AV_CODEC_ID_AC3, codecName: "ac3",
                          profileName: nil, profile: 0, timeBase: timeBase, language: language, title: title,
                          isDefault: isDefault, isForced: isForced, channels: channels, sampleRate: sampleRate,
                          frameSize: 1536)
        t.transcode = true
        t.sourceFormat = profileName ?? (codecID == AV_CODEC_ID_TRUEHD ? "TrueHD" : codecName.uppercased())
        return t
    }
}

/// One HLS segment: from a keyframe (inclusive) to the next segment's keyframe (exclusive),
/// in the video stream's time base.
struct SegmentPlan {
    let start: Int64
    let end: Int64
    let duration: Double
}

/// Wraps one libavformat input. NOT thread-safe: the owning session confines it to one queue.
final class Demuxer {
    let ctx: UnsafeMutablePointer<AVFormatContext>
    /// Kept alive for the interrupt callback, which holds an unretained pointer to it.
    private let abort: AbortFlag
    let video: TrackInfo
    let audio: [TrackInfo]
    /// Text subtitle tracks (converted to WebVTT).
    let subtitles: [TrackInfo]
    /// Audio tracks that can't be played even after conversion, reported to the UI.
    let skippedAudio: [String]
    /// Picture subtitles (PGS, VobSub): no WebVTT for them; decoded and drawn over the video.
    let bitmapSubtitles: [TrackInfo]
    /// Subtitle formats that can't be shown.
    let skippedSubtitles: [String]
    private(set) var segments: [SegmentPlan] = []

    /// Segment the read position sits at the start of, plus packets already read past it.
    private var nextSequential: Int?
    private var carry: [DemuxedPacket] = []
    private var lastAudioPts: [Int32: Int64] = [:]

    static let supportedVideo: Set<UInt32> = [AV_CODEC_ID_H264.rawValue, AV_CODEC_ID_HEVC.rawValue, AV_CODEC_ID_AV1.rawValue]
    static let bitmapSubtitleCodecs: Set<UInt32> = [
        AV_CODEC_ID_HDMV_PGS_SUBTITLE.rawValue, AV_CODEC_ID_DVD_SUBTITLE.rawValue,
    ]
    static let supportedSubtitles: Set<UInt32> = [
        AV_CODEC_ID_SUBRIP.rawValue, AV_CODEC_ID_TEXT.rawValue, AV_CODEC_ID_ASS.rawValue,
        AV_CODEC_ID_SSA.rawValue, AV_CODEC_ID_WEBVTT.rawValue, AV_CODEC_ID_MOV_TEXT.rawValue,
    ]
    static let supportedAudio: Set<UInt32> = [
        AV_CODEC_ID_AAC.rawValue, AV_CODEC_ID_AC3.rawValue, AV_CODEC_ID_EAC3.rawValue,
        AV_CODEC_ID_FLAC.rawValue, AV_CODEC_ID_ALAC.rawValue,
    ]
    /// Apple has no decoder for these; they're converted to AC-3 on the fly.
    static let transcodedAudio: Set<UInt32> = [
        AV_CODEC_ID_DTS.rawValue, AV_CODEC_ID_TRUEHD.rawValue, AV_CODEC_ID_MLP.rawValue,
        // The sound of old files (AVI): AVPlayer doesn't take MP3 or WMA in fragmented MP4.
        AV_CODEC_ID_MP3.rawValue, AV_CODEC_ID_MP2.rawValue, AV_CODEC_ID_WMAV1.rawValue, AV_CODEC_ID_WMAV2.rawValue,
    ]

    /// Set from any thread to abort blocking network reads (window closed).
    final class AbortFlag: @unchecked Sendable {
        private let lock = NSLock()
        private var _value = false
        var value: Bool {
            get { lock.withLock { _value } }
            set { lock.withLock { _value = newValue } }
        }
    }

    init(url: String, headers: [String: String], abort: AbortFlag, targetSegmentSeconds: Double = 4) throws {
        guard let allocated = avformat_alloc_context() else { throw RemuxError.ffmpeg("avformat_alloc_context", -1) }
        allocated.pointee.interrupt_callback = AVIOInterruptCB(
            callback: { opaque in
                guard let opaque else { return 0 }
                return Unmanaged<AbortFlag>.fromOpaque(opaque).takeUnretainedValue().value ? 1 : 0
            },
            opaque: Unmanaged.passUnretained(abort).toOpaque()
        )
        self.abort = abort

        var opts: OpaquePointer?
        if !headers.isEmpty {
            let lines = headers.map { "\($0.key): \($0.value)\r\n" }.joined()
            av_dict_set(&opts, "headers", lines, 0)
        }
        // Torrent-backed HTTP: slow first bytes, occasional stalls. Be patient and reconnect.
        av_dict_set(&opts, "rw_timeout", "90000000", 0)
        av_dict_set(&opts, "reconnect", "1", 0)
        av_dict_set(&opts, "reconnect_on_network_error", "1", 0)
        av_dict_set(&opts, "reconnect_delay_max", "15", 0)
        av_dict_set(&opts, "multiple_requests", "1", 0)

        // On failure avformat_open_input frees the context itself.
        var ctxPtr: UnsafeMutablePointer<AVFormatContext>? = allocated
        let openResult = avformat_open_input(&ctxPtr, url, nil, &opts)
        av_dict_free(&opts)
        try check(openResult, "avformat_open_input")
        guard let ctx = ctxPtr else { throw RemuxError.ffmpeg("avformat_open_input", -1) }
        self.ctx = ctx

        do {
            try check(avformat_find_stream_info(ctx, nil), "avformat_find_stream_info")

            var video: TrackInfo?
            var audio: [TrackInfo] = []
            var subtitles: [TrackInfo] = []
            var skipped: [String] = []
            var skippedSubs: [String] = []
            var bitmaps: [TrackInfo] = []
            for i in 0..<Int(ctx.pointee.nb_streams) {
                guard let st = ctx.pointee.streams[i] else { continue }
                let par = st.pointee.codecpar.pointee
                if par.codec_type == AVMEDIA_TYPE_VIDEO, video == nil,
                   st.pointee.disposition & cff_disposition_attached_pic() == 0 {
                    var info = Self.trackInfo(st, kind: .video)
                    if !Self.supportedVideo.contains(par.codec_id.rawValue) {
                        // Old formats Apple has no decoder for are converted to H.264.
                        guard VideoTranscoder.canConvert(par.codec_id) else {
                            throw RemuxError.unsupportedVideo(info.codecName.uppercased())
                        }
                        info.transcode = true
                    }
                    video = info
                } else if par.codec_type == AVMEDIA_TYPE_AUDIO {
                    var info = Self.trackInfo(st, kind: .audio)
                    if Self.supportedAudio.contains(par.codec_id.rawValue) {
                        audio.append(info)
                    } else if Self.transcodedAudio.contains(par.codec_id.rawValue), avcodec_find_decoder(par.codec_id) != nil {
                        info.transcode = true
                        audio.append(info)
                    } else {
                        skipped.append([info.language, info.title, info.codecName.uppercased()].compactMap { $0 }.joined(separator: " · "))
                    }
                } else if par.codec_type == AVMEDIA_TYPE_SUBTITLE {
                    let info = Self.trackInfo(st, kind: .subtitle)
                    if Self.supportedSubtitles.contains(par.codec_id.rawValue) {
                        subtitles.append(info)
                    } else if Self.bitmapSubtitleCodecs.contains(par.codec_id.rawValue), avcodec_find_decoder(par.codec_id) != nil {
                        bitmaps.append(info)
                    } else {
                        skippedSubs.append([info.language, info.title, info.codecName.uppercased()].compactMap { $0 }.joined(separator: " · "))
                    }
                }
            }
            guard let video else { throw RemuxError.noVideo }
            self.video = video
            self.audio = audio
            self.skippedAudio = skipped
            self.subtitles = subtitles
            self.bitmapSubtitles = bitmaps
            self.skippedSubtitles = skippedSubs
            self.segments = try planSegments(targetSeconds: targetSegmentSeconds)
        } catch {
            var p: UnsafeMutablePointer<AVFormatContext>? = ctx
            avformat_close_input(&p)
            throw error
        }
    }

    deinit {
        var p: UnsafeMutablePointer<AVFormatContext>? = ctx
        avformat_close_input(&p)
    }

    func stream(_ index: Int32) -> UnsafeMutablePointer<AVStream> {
        ctx.pointee.streams[Int(index)]!
    }

    // MARK: Track info

    private static func trackInfo(_ st: UnsafeMutablePointer<AVStream>, kind: TrackInfo.Kind) -> TrackInfo {
        let par = st.pointee.codecpar.pointee
        func tag(_ key: String) -> String? {
            guard let e = av_dict_get(st.pointee.metadata, key, nil, 0), let v = e.pointee.value else { return nil }
            let s = String(cString: v)
            return s.isEmpty ? nil : s
        }
        var frameSize = par.frame_size
        if frameSize <= 0 {
            switch par.codec_id {
            case AV_CODEC_ID_AC3, AV_CODEC_ID_EAC3: frameSize = 1536
            case AV_CODEC_ID_AAC: frameSize = 1024
            default: frameSize = 0
            }
        }
        let lang = tag("language").flatMap { $0 == "und" ? nil : $0 }
        return TrackInfo(
            streamIndex: st.pointee.index,
            kind: kind,
            codecID: par.codec_id,
            codecName: String(cString: avcodec_get_name(par.codec_id)),
            profileName: avcodec_profile_name(par.codec_id, par.profile).map { String(cString: $0) },
            profile: par.profile,
            timeBase: st.pointee.time_base,
            language: lang,
            title: tag("title"),
            isDefault: st.pointee.disposition & cff_disposition_default() != 0,
            isForced: st.pointee.disposition & cff_disposition_forced() != 0,
            channels: par.ch_layout.nb_channels,
            sampleRate: par.sample_rate,
            frameSize: frameSize
        )
    }

    // MARK: Segment plan

    /// Cuts the timeline at keyframes from the container's index, aiming for `targetSeconds`.
    private func planSegments(targetSeconds: Double) throws -> [SegmentPlan] {
        let st = stream(video.streamIndex)
        let tb = video.timeBase
        let startTime = st.pointee.start_time == cff_nopts() ? 0 : st.pointee.start_time

        // Matroska reads Cues lazily, on the first seek.
        _ = av_seek_frame(ctx, video.streamIndex, startTime, cff_seek_backward())

        var keys: [Int64] = []
        let count = avformat_index_get_entries_count(st)
        for i in 0..<count {
            if let e = avformat_index_get_entry(st, i), e.pointee.flags & AVINDEX_KEYFRAME != 0 {
                keys.append(e.pointee.timestamp)
            }
        }
        keys = Array(Set(keys)).sorted()
        guard keys.count >= 2 else { throw RemuxError.noKeyframeIndex }

        let total: Int64
        if st.pointee.duration > 0, st.pointee.duration != cff_nopts() {
            total = st.pointee.duration
        } else {
            total = av_rescale_q(ctx.pointee.duration, cff_time_base_q(), tb)
        }
        let streamEnd = max(startTime + total, keys.last! + 1)
        let target = Int64(targetSeconds * Double(tb.den) / Double(tb.num))

        var cuts: [Int64] = [keys[0]]
        for k in keys.dropFirst() where k - cuts.last! >= target {
            cuts.append(k)
        }
        // Avoid a uselessly short final segment.
        if cuts.count > 1, streamEnd - cuts.last! < target / 3 { cuts.removeLast() }

        let seconds = Double(tb.num) / Double(tb.den)
        return cuts.enumerated().map { i, start in
            let end = i + 1 < cuts.count ? cuts[i + 1] : streamEnd
            return SegmentPlan(start: start, end: end, duration: Double(end - start) * seconds)
        }
    }

    // MARK: Reading

    /// Reads every packet of segment `index` for the video track and all audio tracks.
    /// Video is in decode order from the segment's keyframe up to (excluding) the next
    /// segment's keyframe; audio is assigned by timestamp.
    func readSegment(_ index: Int) throws -> [DemuxedPacket] {
        guard segments.indices.contains(index) else { throw RemuxError.segmentOutOfRange(index) }
        let seg = segments[index]
        let isLast = index == segments.count - 1
        let audioIndices = Set(audio.map(\.streamIndex))
        let subtitleIndices = Set((subtitles + bitmapSubtitles).map(\.streamIndex))
        let audioTB = Dictionary(uniqueKeysWithValues: (audio + subtitles + bitmapSubtitles).map { ($0.streamIndex, $0.timeBase) })

        // Audio cut-off in each audio stream's own time base.
        func inAudioTB(_ v: Int64, _ s: Int32) -> Int64 { av_rescale_q(v, video.timeBase, audioTB[s]!) }

        var pending: [DemuxedPacket]
        var videoStarted: Bool
        if nextSequential == index {
            pending = carry
            videoStarted = true
        } else {
            try check(av_seek_frame(ctx, video.streamIndex, seg.start, cff_seek_backward()), "av_seek_frame")
            pending = []
            videoStarted = false
        }
        carry = []

        var out: [DemuxedPacket] = []
        var next: [DemuxedPacket] = []
        var videoDone = false
        var audioDone = Set<Int32>()
        var readAfterVideoDone = 0

        func route(_ p: DemuxedPacket) {
            if p.streamIndex == video.streamIndex {
                if videoDone { next.append(p); return }
                if !videoStarted {
                    // After a seek, skip anything before the segment's keyframe.
                    guard p.isKey, p.pts >= seg.start else { return }
                    videoStarted = true
                }
                if !isLast, p.isKey, p.pts >= seg.end {
                    videoDone = true
                    next.append(p)
                } else {
                    out.append(p)
                }
            } else if audioIndices.contains(p.streamIndex) {
                if p.pts < inAudioTB(seg.start, p.streamIndex) { return }
                if !isLast, p.pts >= inAudioTB(seg.end, p.streamIndex) {
                    audioDone.insert(p.streamIndex)
                    next.append(p)
                } else {
                    out.append(p)
                }
            } else if subtitleIndices.contains(p.streamIndex) {
                // Sparse: assigned by start time, never waited for.
                if p.pts < inAudioTB(seg.start, p.streamIndex) { return }
                if !isLast, p.pts >= inAudioTB(seg.end, p.streamIndex) {
                    next.append(p)
                } else {
                    out.append(p)
                }
            }
        }

        pending.forEach(route)

        let pkt = av_packet_alloc()!
        defer { var p: UnsafeMutablePointer<AVPacket>? = pkt; av_packet_free(&p) }

        while true {
            if videoDone {
                if audioDone.count == audioIndices.count { break }
                readAfterVideoDone += 1
                // Interleaving skew is small; don't read far into the next segment.
                if readAfterVideoDone > 400 { break }
            }
            let r = av_read_frame(ctx, pkt)
            if r == cff_eof() { break }
            try check(r, "av_read_frame")
            defer { av_packet_unref(pkt) }

            let s = pkt.pointee.stream_index
            guard s == video.streamIndex || audioIndices.contains(s) || subtitleIndices.contains(s) else { continue }
            var pts = pkt.pointee.pts
            if pts == cff_nopts() { pts = pkt.pointee.dts }
            if pts == cff_nopts() {
                // Laced audio: only the first frame of a block carries a timestamp.
                guard let last = lastAudioPts[s] else { continue }
                pts = last + max(pkt.pointee.duration, 1)
            }
            if audioIndices.contains(s) { lastAudioPts[s] = pts }

            route(DemuxedPacket(
                streamIndex: s,
                pts: pts,
                duration: pkt.pointee.duration,
                isKey: pkt.pointee.flags & cff_pkt_flag_key() != 0,
                data: Data(bytes: pkt.pointee.data, count: Int(pkt.pointee.size))
            ))
        }

        carry = next
        nextSequential = isLast ? nil : index + 1
        return out
    }
}
