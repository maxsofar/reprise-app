import CFFmpeg
import Foundation

/// Dolby Vision handling decided per file.
enum DolbyVisionMode: Equatable {
    case none
    /// Profile 8.x: HDR10/HLG-compatible base layer + RPU. Sample entry hvc1 + dvvC,
    /// advertised with SUPPLEMENTAL-CODECS so non-DV displays still get HDR10.
    case compatible(profile: Int, level: Int, compatibility: Int)
    /// Profile 5: no compatible base layer. Sample entry must be dvh1.
    case profile5(level: Int)
    /// Profile 7 (UHD Blu-ray dual layer): Apple can't decode it; play the HDR10 base layer.
    case baseLayerOnly(profile: Int)

    static func detect(_ par: UnsafeMutablePointer<AVCodecParameters>) -> DolbyVisionMode {
        guard par.pointee.codec_id == AV_CODEC_ID_HEVC, let c = cff_dovi_config(par)?.pointee else { return .none }
        let profile = Int(c.dv_profile), level = Int(c.dv_level), compat = Int(c.dv_bl_signal_compatibility_id)
        switch profile {
        case 5: return .profile5(level: level)
        case 8: return .compatible(profile: 8, level: level, compatibility: compat)
        case 7: return .baseLayerOnly(profile: 7)
        default: return .baseLayerOnly(profile: profile)
        }
    }

    var label: String? {
        switch self {
        case .none: nil
        case let .compatible(p, _, c): "Dolby Vision \(p).\(c)"
        case .profile5: "Dolby Vision 5"
        case let .baseLayerOnly(p): "Dolby Vision \(p) (playing HDR10 base layer)"
        }
    }
}

enum CodecStrings {
    static func videoTag(_ codec: AVCodecID, dv: DolbyVisionMode) -> UInt32 {
        switch codec {
        case AV_CODEC_ID_HEVC:
            if case .profile5 = dv { return cff_tag(0x64, 0x76, 0x68, 0x31) } // dvh1
            return cff_tag(0x68, 0x76, 0x63, 0x31) // hvc1 (parameter sets in hvcC, as Apple requires)
        case AV_CODEC_ID_H264: return cff_tag(0x61, 0x76, 0x63, 0x31) // avc1
        case AV_CODEC_ID_AV1: return cff_tag(0x61, 0x76, 0x30, 0x31) // av01
        default: return 0
        }
    }

    static func audioTag(_ codec: AVCodecID) -> UInt32 {
        switch codec {
        case AV_CODEC_ID_AC3: return cff_tag(0x61, 0x63, 0x2D, 0x33) // ac-3
        case AV_CODEC_ID_EAC3: return cff_tag(0x65, 0x63, 0x2D, 0x33) // ec-3
        case AV_CODEC_ID_AAC: return cff_tag(0x6D, 0x70, 0x34, 0x61) // mp4a
        case AV_CODEC_ID_FLAC: return cff_tag(0x66, 0x4C, 0x61, 0x43) // fLaC
        case AV_CODEC_ID_ALAC: return cff_tag(0x61, 0x6C, 0x61, 0x63) // alac
        default: return 0
        }
    }

    /// RFC 6381 codec string for the video sample entry, from the codec config record.
    static func video(_ par: UnsafeMutablePointer<AVCodecParameters>, dv: DolbyVisionMode) -> String {
        let p = par.pointee
        let extra = p.extradata.map { Data(bytes: $0, count: Int(p.extradata_size)) } ?? Data()
        switch p.codec_id {
        case AV_CODEC_ID_HEVC:
            if case let .profile5(level) = dv { return String(format: "dvh1.05.%02d", level) }
            return hevc(extra) ?? "hvc1.2.4.L153.B0"
        case AV_CODEC_ID_H264:
            if extra.count >= 4, extra[extra.startIndex] == 1 {
                let b = Array(extra.prefix(4))
                return String(format: "avc1.%02X%02X%02X", b[1], b[2], b[3])
            }
            return "avc1.640028"
        case AV_CODEC_ID_AV1:
            return av1(extra) ?? "av01.0.08M.10"
        default:
            return String(cString: avcodec_get_name(p.codec_id))
        }
    }

    /// hvcC → "hvc1.<space><profile>.<compat reversed>.<tier><level>.<constraints>".
    static func hevc(_ hvcC: Data) -> String? {
        let b = Array(hvcC)
        guard b.count >= 13, b[0] == 1 else { return nil }
        let space = ["", "A", "B", "C"][Int(b[1] >> 6)]
        let tier = (b[1] >> 5) & 1 == 1 ? "H" : "L"
        let profile = b[1] & 0x1F
        let compat = UInt32(b[2]) << 24 | UInt32(b[3]) << 16 | UInt32(b[4]) << 8 | UInt32(b[5])
        var reversed: UInt32 = 0
        for i in 0..<32 where compat & (1 << i) != 0 { reversed |= 1 << (31 - i) }
        var constraints = Array(b[6...11])
        while let last = constraints.last, last == 0 { constraints.removeLast() }
        var s = "hvc1.\(space)\(profile).\(String(reversed, radix: 16, uppercase: true)).\(tier)\(b[12])"
        for c in constraints { s += "." + String(c, radix: 16, uppercase: true) }
        return s
    }

    static func av1(_ av1C: Data) -> String? {
        let b = Array(av1C)
        guard b.count >= 4, b[0] & 0x7F == 1 else { return nil }
        let profile = b[1] >> 5
        let level = b[1] & 0x1F
        let tier = (b[2] >> 7) & 1 == 1 ? "H" : "M"
        let highBitDepth = (b[2] >> 6) & 1 == 1
        let twelveBit = (b[2] >> 5) & 1 == 1
        let depth = highBitDepth ? (twelveBit ? 12 : 10) : 8
        return String(format: "av01.%d.%02d%@.%02d", profile, level, tier, depth)
    }

    static func audio(_ t: TrackInfo) -> String {
        switch t.codecID {
        case AV_CODEC_ID_AC3: return "ac-3"
        case AV_CODEC_ID_EAC3: return "ec-3"
        case AV_CODEC_ID_FLAC: return "fLaC"
        case AV_CODEC_ID_ALAC: return "alac"
        case AV_CODEC_ID_AAC:
            switch t.profile {
            case 4: return "mp4a.40.5" // HE-AAC
            case 28: return "mp4a.40.29" // HE-AACv2
            default: return "mp4a.40.2"
            }
        default: return t.codecName
        }
    }

    static func supplemental(_ dv: DolbyVisionMode) -> String? {
        guard case let .compatible(profile, level, compat) = dv else { return nil }
        let brand: String
        switch compat {
        case 1: brand = "db1p" // HDR10
        case 2: brand = "db2g" // SDR
        case 4: brand = "db4h" // HLG
        default: return nil
        }
        return String(format: "dvh1.%02d.%02d/%@", profile, level, brand)
    }

    static func videoRange(_ par: UnsafeMutablePointer<AVCodecParameters>, dv: DolbyVisionMode) -> String {
        switch par.pointee.color_trc {
        case AVCOL_TRC_SMPTE2084: return "PQ"
        case AVCOL_TRC_ARIB_STD_B67: return "HLG"
        default: break
        }
        // Many MKVs carry no Colour element, so the container reports "unspecified" even for HDR.
        // Dolby Vision says what the base layer is; a range that contradicts SUPPLEMENTAL-CODECS
        // makes AVFoundation reject the whole stream (CoreMediaErrorDomain -12927).
        switch dv {
        case .profile5: return "PQ"
        case let .compatible(_, _, compat): return compat == 4 ? "HLG" : compat == 2 ? "SDR" : "PQ"
        case .baseLayerOnly: return "PQ" // profile 7 base layers are HDR10
        case .none: break
        }
        return "SDR"
    }

    static func isAtmos(_ t: TrackInfo) -> Bool {
        t.codecID == AV_CODEC_ID_EAC3 && (t.profileName?.contains("Atmos") ?? false)
    }
}

/// Playlist text for the session. Paths are relative to the master playlist.
enum Playlists {
    static func master(video: TrackInfo, par: UnsafeMutablePointer<AVCodecParameters>, dv: DolbyVisionMode,
                       frameRate: Double?, bitRate: Int64, audio: [(index: Int, track: TrackInfo)],
                       subtitles: [(index: Int, track: TrackInfo)] = []) -> String {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-INDEPENDENT-SEGMENTS"]

        let defaultAudio = audio.first(where: { $0.track.isDefault })?.index ?? audio.first?.index
        let audioNames = uniqueNames(audio.map { audioName($0.track) })
        for ((index, t), name) in zip(audio, audioNames) {
            var attrs = [
                "TYPE=AUDIO", "GROUP-ID=\"audio\"", "NAME=\"\(escape(name))\"",
                "DEFAULT=\(index == defaultAudio ? "YES" : "NO")", "AUTOSELECT=YES",
                "URI=\"a\(index)/index.m3u8\"",
            ]
            if let lang = t.language.flatMap(bcp47) { attrs.insert("LANGUAGE=\"\(lang)\"", at: 3) }
            if t.channels > 0 {
                attrs.append("CHANNELS=\"\(CodecStrings.isAtmos(t) ? "16/JOC" : String(t.channels))\"")
            }
            lines.append("#EXT-X-MEDIA:" + attrs.joined(separator: ","))
        }

        let subtitleNames = uniqueNames(subtitles.map { subtitleName($0.track) })
        for ((index, t), name) in zip(subtitles, subtitleNames) {
            var attrs = [
                "TYPE=SUBTITLES", "GROUP-ID=\"subs\"", "NAME=\"\(escape(name))\"",
                "DEFAULT=NO", "AUTOSELECT=YES", "FORCED=\(t.isForced ? "YES" : "NO")",
                "URI=\"s\(index)/index.m3u8\"",
            ]
            if let lang = t.language.flatMap(bcp47) { attrs.insert("LANGUAGE=\"\(lang)\"", at: 3) }
            lines.append("#EXT-X-MEDIA:" + attrs.joined(separator: ","))
        }

        var codecs = [CodecStrings.video(par, dv: dv)]
        for c in audio.map({ CodecStrings.audio($0.track) }) where !codecs.contains(c) { codecs.append(c) }
        var attrs = [
            "BANDWIDTH=\(max(bitRate, 1_000_000))",
            "CODECS=\"\(codecs.joined(separator: ","))\"",
            "RESOLUTION=\(par.pointee.width)x\(par.pointee.height)",
            "VIDEO-RANGE=\(CodecStrings.videoRange(par, dv: dv))",
        ]
        if let fr = frameRate, fr > 0 { attrs.append(String(format: "FRAME-RATE=%.3f", fr)) }
        if let sup = CodecStrings.supplemental(dv) { attrs.append("SUPPLEMENTAL-CODECS=\"\(sup)\"") }
        if !audio.isEmpty { attrs.append("AUDIO=\"audio\"") }
        if !subtitles.isEmpty { attrs.append("SUBTITLES=\"subs\"") }
        lines.append("#EXT-X-STREAM-INF:" + attrs.joined(separator: ","))
        lines.append("v/index.m3u8")
        return lines.joined(separator: "\n") + "\n"
    }

    /// fMP4 media playlist (video/audio), or WebVTT when `subtitles` is set. Subtitle
    /// segments share the video segment boundaries.
    static func media(segments: [SegmentPlan], subtitles: Bool = false) -> String {
        let target = Int((segments.map(\.duration).max() ?? 4).rounded(.up))
        var lines = [
            "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:\(target)",
            "#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-INDEPENDENT-SEGMENTS",
        ]
        if !subtitles { lines.append("#EXT-X-MAP:URI=\"init.mp4\"") }
        for (i, s) in segments.enumerated() {
            lines.append(String(format: "#EXTINF:%.5f,", s.duration))
            lines.append(subtitles ? "seg\(i).vtt" : "seg\(i).m4s")
        }
        lines.append("#EXT-X-ENDLIST")
        return lines.joined(separator: "\n") + "\n"
    }

    /// Rendition names must differ: "Russian (AC-3)", "Russian (AC-3) (2)".
    static func uniqueNames(_ names: [String]) -> [String] {
        var used = Set<String>()
        return names.map { base in
            var name = base, n = 2
            while used.contains(name) { name = "\(base) (\(n))"; n += 1 }
            used.insert(name)
            return name
        }
    }

    static func labels(_ tracks: [TrackInfo], name: (TrackInfo) -> String) -> [TrackLabel] {
        zip(tracks, uniqueNames(tracks.map(name))).map { t, n in
            TrackLabel(name: n, title: t.title, language: t.language.flatMap(bcp47), isForced: t.isForced)
        }
    }

    static func audioName(_ t: TrackInfo) -> String {
        let lang = t.language.flatMap { Locale.current.localizedString(forLanguageCode: bcp47($0) ?? $0) }
        var codec: String
        switch t.codecID {
        case AV_CODEC_ID_AC3: codec = "Dolby Digital"
        case AV_CODEC_ID_EAC3: codec = CodecStrings.isAtmos(t) ? "Dolby Atmos" : "Dolby Digital Plus"
        default: codec = t.codecName.uppercased()
        }
        if t.channels == 6 { codec += " 5.1" } else if t.channels == 8 { codec += " 7.1" } else if t.channels == 2 { codec += " Stereo" }
        if let source = t.sourceFormat { codec = "\(source) → \(codec)" }
        let parts = [t.title, lang].compactMap { $0 }
        return parts.isEmpty ? codec : "\(parts.joined(separator: " · ")) (\(codec))"
    }

    static func subtitleName(_ t: TrackInfo) -> String {
        let lang = t.language.flatMap { Locale.current.localizedString(forLanguageCode: bcp47($0) ?? $0) }
        var parts = [lang, t.title].compactMap { $0 }
        if parts.isEmpty { parts = ["Subtitles"] }
        if t.isForced, !(t.title?.localizedCaseInsensitiveContains("forced") ?? false) { parts.append("Forced") }
        return parts.joined(separator: " · ")
    }

    /// MKV uses ISO 639-2 ("rus"); HLS wants BCP 47 ("ru").
    static func bcp47(_ code: String) -> String? {
        let canonical = Locale.canonicalLanguageIdentifier(from: code)
        return canonical.isEmpty || canonical == "und" ? nil : canonical
    }

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "\"", with: "'").replacingOccurrences(of: "\n", with: " ")
    }
}
