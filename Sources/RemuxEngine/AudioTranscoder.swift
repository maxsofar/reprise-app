import CFFmpeg
import Foundation

/// Converts one DTS or TrueHD track to AC-3, segment by segment.
///
/// The decoder and encoder carry state across consecutive segments, so ordinary playback is
/// gapless. When a segment doesn't follow the previous one (a seek), it starts over from that
/// segment's first packet; the AC-3 frames then begin wherever the source audio does.
/// Confined to the session's demux queue.
final class AudioTranscoder {
    private let t: UnsafeMutablePointer<CFFTranscoder>
    private var lastSegment: Int?
    /// AC-3 frames are always 1536 samples at 48 kHz.
    let timeBase = AVRational(num: 1, den: 48000)

    init(stream st: UnsafeMutablePointer<AVStream>) throws {
        var err: Int32 = 0
        guard let t = cff_transcoder_open(st.pointee.codecpar, st.pointee.time_base, &err) else {
            throw RemuxError.ffmpeg("cff_transcoder_open", err)
        }
        self.t = t
    }

    deinit { cff_transcoder_free(t) }

    var channels: Int32 { cff_transcoder_encoder(t).pointee.ch_layout.nb_channels }
    var sampleRate: Int32 { cff_transcoder_encoder(t).pointee.sample_rate }

    /// Encoder settings for the init segment's sample entry.
    func withCodecParameters<T>(_ body: (UnsafeMutablePointer<AVCodecParameters>) throws -> T) throws -> T {
        guard let par = avcodec_parameters_alloc() else { throw RemuxError.ffmpeg("avcodec_parameters_alloc", -1) }
        var p: UnsafeMutablePointer<AVCodecParameters>? = par
        defer { avcodec_parameters_free(&p) }
        try check(avcodec_parameters_from_context(par, cff_transcoder_encoder(t)), "avcodec_parameters_from_context")
        return try body(par)
    }

    /// AC-3 frames for one segment's source packets. Timestamps are in ``timeBase``.
    func encode(segment: Int, packets: [DemuxedPacket]) throws -> [DemuxedPacket] {
        if let last = lastSegment, last + 1 == segment {
            // Continue where the previous segment left off.
        } else if lastSegment != nil {
            try check(cff_transcoder_reset(t), "cff_transcoder_reset")
        }
        lastSegment = segment

        // The encoder dates its first frame 256 samples early (its startup delay), which would be
        // negative at the start of the file. Shift by that delay: 5 ms late, and never negative.
        let delay = Int64(cff_transcoder_encoder(t).pointee.initial_padding)
        var out: [DemuxedPacket] = []
        let pkt = av_packet_alloc()!
        defer { var p: UnsafeMutablePointer<AVPacket>? = pkt; av_packet_free(&p) }
        for source in packets {
            let r = source.data.withUnsafeBytes { raw in
                cff_transcoder_send(t, raw.bindMemory(to: UInt8.self).baseAddress, Int32(raw.count),
                                    source.pts, source.duration)
            }
            try check(r, "cff_transcoder_send")
            while true {
                let r = cff_transcoder_receive(t, pkt)
                if r == cff_eagain() { break }
                try check(r, "cff_transcoder_receive")
                out.append(DemuxedPacket(streamIndex: source.streamIndex, pts: pkt.pointee.pts + delay,
                                         duration: pkt.pointee.duration > 0 ? pkt.pointee.duration : 1536,
                                         isKey: true, data: Data(bytes: pkt.pointee.data, count: Int(pkt.pointee.size))))
                av_packet_unref(pkt)
            }
        }
        return out
    }
}
