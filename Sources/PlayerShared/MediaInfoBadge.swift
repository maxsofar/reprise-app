import RemuxEngine
import SwiftUI

/// What the remux engine found in the file, shown briefly when playback starts.
public struct MediaInfoBadge: View {
    let info: MediaSummary

    public init(info: MediaSummary) { self.info = info }

    public var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(info.headline).font(.callout.weight(.semibold))
            let tracks = [
                info.audioTracks.isEmpty ? nil : "\(info.audioTracks.count) audio",
                info.subtitleTracks.isEmpty && info.bitmapSubtitles.isEmpty
                    ? nil : "\(info.subtitleTracks.count + info.bitmapSubtitles.count) subtitle",
            ].compactMap { $0 }
            if !tracks.isEmpty {
                Text(tracks.joined(separator: " · ") + " tracks · choose in the player's menus")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            // Grouped by format: a Blu-ray remux can carry dozens of image-subtitle tracks, and naming each one
            // filled the screen.
            let skipped = Self.summary(info.skippedAudio, noun: "audio") + Self.summary(info.skippedSubtitles, noun: "subtitle")
            if !skipped.isEmpty {
                Text("Not supported yet: " + skipped.joined(separator: ", "))
                    .font(.caption)
                    .foregroundStyle(.orange)
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 8)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
    }

    /// "35 PGS subtitle tracks": the entries are "language · title · CODEC", so count them by their codec.
    private static func summary(_ tracks: [String], noun: String) -> [String] {
        var counts: [(codec: String, n: Int)] = []
        for track in tracks {
            let raw = track.components(separatedBy: " · ").last ?? track
            let codec = raw.replacingOccurrences(of: "HDMV_", with: "").replacingOccurrences(of: "_SUBTITLE", with: "")
            if let i = counts.firstIndex(where: { $0.codec == codec }) { counts[i].n += 1 } else { counts.append((codec, 1)) }
        }
        return counts.map { "\($0.n) \($0.codec) \(noun) track\($0.n == 1 ? "" : "s")" }
    }
}
