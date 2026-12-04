import CFFmpeg
import Foundation

/// Text subtitles from the container → WebVTT segments for HLS subtitle renditions.
enum WebVTT {
    struct Cue: Equatable {
        var start: Double
        var end: Double
        var text: String
    }

    /// One HLS WebVTT segment. Cue times are absolute media time; the timestamp map ties them
    /// to the fragmented MP4 timeline, which also starts at media time 0.
    static func segment(_ cues: [Cue]) -> String {
        var out = "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n"
        for cue in cues.sorted(by: { $0.start < $1.start }) {
            out += "\n\(timestamp(cue.start)) --> \(timestamp(cue.end))\n\(cue.text)\n"
        }
        return out
    }

    static func timestamp(_ seconds: Double) -> String {
        let ms = Int((max(0, seconds) * 1000).rounded())
        return String(format: "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /// Cue text from one subtitle packet, or nil if there's nothing to show.
    static func text(from data: Data, codec: AVCodecID) -> String? {
        var raw = String(decoding: data, as: UTF8.self)
        if raw.hasSuffix("\0") { raw.removeLast() }
        let text: String
        switch codec {
        case AV_CODEC_ID_ASS, AV_CODEC_ID_SSA:
            guard let t = assDialogueText(raw) else { return nil }
            text = t
        case AV_CODEC_ID_MOV_TEXT:
            // 16-bit length prefix, then UTF-8 text (style boxes ignored).
            guard data.count >= 2 else { return nil }
            let len = Int(data[data.startIndex]) << 8 | Int(data[data.startIndex + 1])
            text = escape(String(decoding: data.dropFirst(2).prefix(len), as: UTF8.self))
        case AV_CODEC_ID_WEBVTT:
            text = raw
        default: // SubRip / plain text
            text = srtToVTT(raw)
        }
        let trimmed = text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .split(separator: "\n", omittingEmptySubsequences: true)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
            .joined(separator: "\n")
            // A blank line or "-->" inside cue text would break the WebVTT file.
            .replacingOccurrences(of: "-->", with: "→")
        return trimmed.isEmpty ? nil : trimmed
    }

    // MARK: SubRip

    /// Keeps <i>, <b>, <u>; drops other tags (<font>, ...) and {\an8}-style overrides.
    static func srtToVTT(_ s: String) -> String {
        let noOverrides = s.replacingOccurrences(of: #"\{\\[^}]*\}"#, with: "", options: .regularExpression)
        var out = ""
        var rest = Substring(noOverrides)
        let tag = /<\s*(\/?)\s*([a-zA-Z]+)[^>]*>/
        while let m = rest.firstMatch(of: tag) {
            out += escape(String(rest[rest.startIndex..<m.range.lowerBound]))
            let name = m.output.2.lowercased()
            if ["i", "b", "u"].contains(name) { out += "<\(m.output.1)\(name)>" }
            rest = rest[m.range.upperBound...]
        }
        out += escape(String(rest))
        return out
    }

    // MARK: ASS / SSA

    /// Matroska stores ASS events as "ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text".
    static func assDialogueText(_ s: String) -> String? {
        let fields = s.split(separator: ",", maxSplits: 8, omittingEmptySubsequences: false)
        guard fields.count == 9 else { return nil }
        var text = String(fields[8])
        // Vector drawings ({\p1}...) aren't text.
        if text.range(of: #"\{[^}]*\\p[1-9]"#, options: .regularExpression) != nil { return nil }

        // Translate the common styling overrides to WebVTT tags, then drop the rest.
        var out = ""
        var italic = false, bold = false, underline = false
        var rest = Substring(text)
        let block = /\{([^}]*)\}/
        while let m = rest.firstMatch(of: block) {
            out += escapeASS(String(rest[rest.startIndex..<m.range.lowerBound]))
            let codes = String(m.output.1)
            func toggle(_ code: String, _ state: inout Bool, _ tag: String) {
                if codes.contains("\\\(code)1"), !state { out += "<\(tag)>"; state = true }
                if codes.contains("\\\(code)0"), state { out += "</\(tag)>"; state = false }
            }
            toggle("i", &italic, "i")
            toggle("b", &bold, "b")
            toggle("u", &underline, "u")
            rest = rest[m.range.upperBound...]
        }
        out += escapeASS(String(rest))
        if underline { out += "</u>" }
        if bold { out += "</b>" }
        if italic { out += "</i>" }
        text = out
        return text
    }

    private static func escapeASS(_ s: String) -> String {
        escape(s)
            .replacingOccurrences(of: "\\N", with: "\n")
            .replacingOccurrences(of: "\\n", with: "\n")
            .replacingOccurrences(of: "\\h", with: " ")
    }

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }
}
