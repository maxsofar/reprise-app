import CFFmpeg
import Foundation

/// Builds CMAF-style fragmented MP4 for one track:
/// - the init segment (ftyp + moov) comes from FFmpeg's MP4 muxer, which knows how to write
///   every sample entry Apple needs (hvc1 + hvcC + dvvC, ec-3 + dec3, ...);
/// - media fragments (moof + mdat) are written here, so timestamps are fully under our control
///   and each segment can be produced independently, in any order.
enum FragmentedMP4 {
    struct Sample {
        var duration: UInt32
        var data: Data
        var isSync: Bool
        var compositionOffset: Int32
    }

    struct InitSegment {
        let data: Data
        /// Media timescale chosen by the muxer (ticks per second) for this track.
        let timescale: Int32
    }

    // MARK: Init segment

    static func makeInitSegment(source st: UnsafeMutablePointer<AVStream>, codecTag: UInt32,
                                dropDolbyVision: Bool, firstPackets: [DemuxedPacket]) throws -> InitSegment {
        try makeInitSegment(parameters: st.pointee.codecpar, timeBase: st.pointee.time_base, codecTag: codecTag,
                            dropDolbyVision: dropDolbyVision, firstPackets: firstPackets)
    }

    /// Same, from codec parameters (e.g. an encoder's) and the time base of `firstPackets`.
    static func makeInitSegment(parameters par: UnsafeMutablePointer<AVCodecParameters>, timeBase: AVRational,
                                codecTag: UInt32, dropDolbyVision: Bool,
                                firstPackets: [DemuxedPacket]) throws -> InitSegment {
        var ocPtr: UnsafeMutablePointer<AVFormatContext>?
        try check(avformat_alloc_output_context2(&ocPtr, nil, "mp4", nil), "avformat_alloc_output_context2")
        guard let oc = ocPtr else { throw RemuxError.muxing("no output context") }
        defer { avformat_free_context(oc) }

        guard let out = avformat_new_stream(oc, nil) else { throw RemuxError.muxing("no stream") }
        try check(avcodec_parameters_copy(out.pointee.codecpar, par), "avcodec_parameters_copy")
        if dropDolbyVision { cff_remove_dovi(out.pointee.codecpar) }
        out.pointee.codecpar.pointee.codec_tag = codecTag
        out.pointee.time_base = timeBase
        // dvcC/dvvC boxes are only written in "unofficial" mode.
        oc.pointee.strict_std_compliance = Int32(cff_compliance_unofficial())

        try check(avio_open_dyn_buf(&oc.pointee.pb), "avio_open_dyn_buf")
        var opts: OpaquePointer?
        // delay_moov: AC-3/E-AC-3 need a packet parsed before their config box can be written.
        av_dict_set(&opts, "movflags", "frag_custom+delay_moov+default_base_moof", 0)
        av_dict_set(&opts, "use_editlist", "0", 0)
        let headerResult = avformat_write_header(oc, &opts)
        av_dict_free(&opts)
        if headerResult < 0 { discardDynBuf(oc) }
        try check(headerResult, "avformat_write_header")

        let timescale = out.pointee.time_base.den
        let pkt = av_packet_alloc()!
        defer { var p: UnsafeMutablePointer<AVPacket>? = pkt; av_packet_free(&p) }

        // A few packets at timestamp 0 so the muxer can fill in codec config. Their sample data
        // ends up in a fragment we throw away.
        let feed = par.pointee.codec_type == AVMEDIA_TYPE_VIDEO
            ? Array(firstPackets.prefix(1)) : Array(firstPackets.prefix(4))
        for (i, p) in feed.enumerated() {
            try check(av_new_packet(pkt, Int32(p.data.count)), "av_new_packet")
            p.data.withUnsafeBytes { raw in
                _ = memcpy(pkt.pointee.data, raw.baseAddress!, p.data.count)
            }
            let step = max(p.duration, 1)
            pkt.pointee.pts = av_rescale_q(Int64(i) * step, timeBase, out.pointee.time_base)
            pkt.pointee.dts = pkt.pointee.pts
            pkt.pointee.duration = av_rescale_q(step, timeBase, out.pointee.time_base)
            pkt.pointee.stream_index = 0
            pkt.pointee.flags = p.isKey || i == 0 ? Int32(cff_pkt_flag_key()) : 0
            let r = av_write_frame(oc, pkt)
            av_packet_unref(pkt)
            if r < 0 { discardDynBuf(oc) }
            try check(r, "av_write_frame")
        }
        let flushResult = av_write_frame(oc, nil)
        if flushResult < 0 { discardDynBuf(oc) }
        try check(flushResult, "av_write_frame(flush)")

        var buf: UnsafeMutablePointer<UInt8>?
        let size = avio_close_dyn_buf(oc.pointee.pb, &buf)
        oc.pointee.pb = nil
        defer { av_free(buf) }
        guard let buf, size > 0 else { throw RemuxError.muxing("empty init segment") }
        let all = Data(bytes: buf, count: Int(size))

        // Keep everything before the first fragment: ftyp + moov.
        var initData = Data()
        for box in topLevelBoxes(all) {
            if box.type == "moof" || box.type == "mdat" { break }
            initData.append(all[box.range])
        }
        guard topLevelBoxes(initData).contains(where: { $0.type == "moov" }) else {
            throw RemuxError.muxing("muxer produced no moov")
        }
        return InitSegment(data: initData, timescale: timescale)
    }

    private static func discardDynBuf(_ oc: UnsafeMutablePointer<AVFormatContext>) {
        guard oc.pointee.pb != nil else { return }
        var buf: UnsafeMutablePointer<UInt8>?
        _ = avio_close_dyn_buf(oc.pointee.pb, &buf)
        av_free(buf)
        oc.pointee.pb = nil
    }

    struct Box {
        let type: String
        let range: Range<Int>
    }

    static func topLevelBoxes(_ data: Data) -> [Box] {
        var boxes: [Box] = []
        var offset = data.startIndex
        while offset + 8 <= data.endIndex {
            var size = Int(data.readUInt32(at: offset))
            let type = String(decoding: data[(offset + 4)..<(offset + 8)], as: UTF8.self)
            if size == 1, offset + 16 <= data.endIndex {
                size = Int(data.readUInt64(at: offset + 8))
            } else if size == 0 {
                size = data.endIndex - offset
            }
            guard size >= 8, offset + size <= data.endIndex else { break }
            boxes.append(Box(type: type, range: offset..<(offset + size)))
            offset += size
        }
        return boxes
    }

    // MARK: Media fragment

    /// moof + mdat for one track. `baseDecodeTime` and all durations are in the track timescale.
    static func makeFragment(sequence: UInt32, trackID: UInt32 = 1,
                             baseDecodeTime: UInt64, samples: [Sample]) -> Data {
        // trun: data-offset, duration, size, flags and (signed, version 1) composition offset.
        let trunFlags: UInt32 = 0x000001 | 0x000100 | 0x000200 | 0x000400 | 0x000800
        let trunSize = 12 + 4 + 4 + samples.count * 16
        let tfhdSize = 16 // fullbox + track_ID
        let tfdtSize = 20 // fullbox v1 + u64
        let trafSize = 8 + tfhdSize + tfdtSize + trunSize
        let mfhdSize = 16
        let moofSize = 8 + mfhdSize + trafSize
        let payloadSize = samples.reduce(0) { $0 + $1.data.count }

        var w = ByteWriter(capacity: moofSize + 8 + payloadSize)
        w.box("moof", size: moofSize)
        w.fullBox("mfhd", size: mfhdSize, version: 0, flags: 0)
        w.u32(sequence)
        w.box("traf", size: trafSize)
        w.fullBox("tfhd", size: tfhdSize, version: 0, flags: 0x020000) // default-base-is-moof
        w.u32(trackID)
        w.fullBox("tfdt", size: tfdtSize, version: 1, flags: 0)
        w.u64(baseDecodeTime)
        w.fullBox("trun", size: trunSize, version: 1, flags: trunFlags)
        w.u32(UInt32(samples.count))
        w.u32(UInt32(moofSize + 8)) // data offset: first byte after the mdat header
        for s in samples {
            w.u32(s.duration)
            w.u32(UInt32(s.data.count))
            // sync: depends on nothing; otherwise: depends on others + non-sync.
            w.u32(s.isSync ? 0x0200_0000 : 0x0101_0000)
            w.u32(UInt32(bitPattern: s.compositionOffset))
        }
        w.box("mdat", size: 8 + payloadSize)
        for s in samples { w.data.append(s.data) }
        return w.data
    }
}

// MARK: - Bytes

struct ByteWriter {
    var data: Data

    init(capacity: Int) {
        data = Data()
        data.reserveCapacity(capacity)
    }

    mutating func u32(_ v: UInt32) { withUnsafeBytes(of: v.bigEndian) { data.append(contentsOf: $0) } }
    mutating func u64(_ v: UInt64) { withUnsafeBytes(of: v.bigEndian) { data.append(contentsOf: $0) } }
    mutating func fourCC(_ s: String) { data.append(contentsOf: Array(s.utf8.prefix(4))) }

    mutating func box(_ type: String, size: Int) {
        u32(UInt32(size))
        fourCC(type)
    }

    mutating func fullBox(_ type: String, size: Int, version: UInt8, flags: UInt32) {
        box(type, size: size)
        u32(UInt32(version) << 24 | (flags & 0x00FF_FFFF))
    }
}

extension Data {
    func readUInt32(at offset: Int) -> UInt32 {
        self[offset..<(offset + 4)].reduce(0) { $0 << 8 | UInt32($1) }
    }

    func readUInt64(at offset: Int) -> UInt64 {
        self[offset..<(offset + 8)].reduce(0) { $0 << 8 | UInt64($1) }
    }
}
