import CFFmpeg
import Foundation

/// Converts a video track Apple can't decode (MPEG-4 ASP such as XviD/DivX, MS-MPEG4, WMV,
/// MPEG-1/2) to H.264, segment by segment: FFmpeg decodes it in software and VideoToolbox
/// encodes the pictures. Every segment is converted on its own, starting from the keyframe it
/// begins with, so a seek is just another segment. Confined to the session's demux queue.
final class VideoTranscoder {
    private let t: UnsafeMutablePointer<CFFVideoTranscoder>
    let timeBase: AVRational

    /// Video formats converted, by FFmpeg codec id.
    static let codecs: Set<UInt32> = [
        AV_CODEC_ID_MPEG4.rawValue, AV_CODEC_ID_MSMPEG4V1.rawValue, AV_CODEC_ID_MSMPEG4V2.rawValue,
        AV_CODEC_ID_MSMPEG4V3.rawValue, AV_CODEC_ID_H263.rawValue, AV_CODEC_ID_MPEG1VIDEO.rawValue,
        AV_CODEC_ID_MPEG2VIDEO.rawValue, AV_CODEC_ID_WMV1.rawValue, AV_CODEC_ID_WMV2.rawValue,
        AV_CODEC_ID_WMV3.rawValue, AV_CODEC_ID_VC1.rawValue,
    ]

    static func canConvert(_ codec: AVCodecID) -> Bool {
        codecs.contains(codec.rawValue) && avcodec_find_decoder(codec) != nil
            && avcodec_find_encoder_by_name("h264_videotoolbox") != nil
    }

    init(stream st: UnsafeMutablePointer<AVStream>) throws {
        var err: Int32 = 0
        let fps = st.pointee.avg_frame_rate.num > 0 ? st.pointee.avg_frame_rate : st.pointee.r_frame_rate
        guard let t = cff_vtranscoder_open(st.pointee.codecpar, st.pointee.time_base, fps, &err) else {
            throw RemuxError.ffmpeg("cff_vtranscoder_open", err)
        }
        self.t = t
        timeBase = st.pointee.time_base
    }

    deinit { cff_vtranscoder_free(t) }

    /// SPS/PPS the encoder wrote in its first keyframe. The init segment carries them (avcC), so
    /// every later segment has to use the same ones.
    private var parameterSets: [Data]?

    /// VideoToolbox's packets are Annex B (start codes, parameter sets in front of keyframes); MP4
    /// wants each NAL unit behind its 4-byte length, with the parameter sets in the sample entry.
    static func lengthPrefixed(_ b: UnsafeBufferPointer<UInt8>) -> (sample: Data, parameterSets: [Data]) {
        var starts: [(code: Int, nal: Int)] = []
        var i = 0
        while i + 3 <= b.count {
            if b[i] == 0, b[i + 1] == 0, b[i + 2] == 1 {
                starts.append((i, i + 3))
                i += 3
            } else {
                i += 1
            }
        }
        var sample = Data()
        var sets: [Data] = []
        for (k, s) in starts.enumerated() {
            var end = k + 1 < starts.count ? starts[k + 1].code : b.count
            // A 4-byte start code leaves a zero at the end of the NAL unit before it.
            if k + 1 < starts.count, end > s.nal, b[end - 1] == 0 { end -= 1 }
            guard end > s.nal else { continue }
            let nal = Data(UnsafeBufferPointer(rebasing: b[s.nal..<end]))
            switch nal[nal.startIndex] & 0x1F {
            case 7, 8: sets.append(nal) // SPS, PPS
            case 9: break // access unit delimiter
            default:
                var length = UInt32(nal.count).bigEndian
                sample.append(Data(bytes: &length, count: 4))
                sample.append(nal)
            }
        }
        return (sample, sets)
    }

    /// The H.264 settings (size, avcC) for the init segment and the playlist; valid inside `body` only.
    func withCodecParameters<T>(_ body: (UnsafeMutablePointer<AVCodecParameters>) throws -> T) throws -> T {
        guard let par = avcodec_parameters_alloc() else { throw RemuxError.ffmpeg("avcodec_parameters_alloc", -1) }
        var p: UnsafeMutablePointer<AVCodecParameters>? = par
        defer { avcodec_parameters_free(&p) }
        try check(avcodec_parameters_from_context(par, cff_vtranscoder_encoder(t)), "avcodec_parameters_from_context")
        return try body(par)
    }

    /// H.264 frames for the video packets of one segment, in the source time base. Other packets are
    /// not touched.
    func convert(segmentStart: Int64, packets: [DemuxedPacket]) throws -> [DemuxedPacket] {
        let first = packets.first?.streamIndex ?? 0
        try check(cff_vtranscoder_begin(t, segmentStart), "cff_vtranscoder_begin")
        let pkt = av_packet_alloc()!
        defer { var p: UnsafeMutablePointer<AVPacket>? = pkt; av_packet_free(&p) }
        var out: [DemuxedPacket] = []

        func collect() throws {
            while true {
                let r = cff_vtranscoder_receive(t, pkt)
                if r == cff_eagain() || r == cff_eof() { return }
                try check(r, "cff_vtranscoder_receive")
                let pts = pkt.pointee.pts
                let (sample, sets) = Self.lengthPrefixed(UnsafeBufferPointer(start: pkt.pointee.data, count: Int(pkt.pointee.size)))
                if !sets.isEmpty {
                    if let known = parameterSets, known != sets { throw RemuxError.muxing("the encoder changed its H.264 parameter sets") }
                    parameterSets = sets
                }
                out.append(DemuxedPacket(streamIndex: first, pts: pts, duration: max(pkt.pointee.duration, 1),
                                         isKey: pkt.pointee.flags & cff_pkt_flag_key() != 0, data: sample))
                av_packet_unref(pkt)
            }
        }

        for source in packets {
            let r = source.data.withUnsafeBytes { raw in
                cff_vtranscoder_send(t, raw.bindMemory(to: UInt8.self).baseAddress, Int32(raw.count),
                                     source.pts, source.pts, source.duration, source.isKey ? 1 : 0)
            }
            try check(r, "cff_vtranscoder_send")
            try collect()
        }
        try check(cff_vtranscoder_finish(t), "cff_vtranscoder_finish")
        try collect()
        return out
    }
}
