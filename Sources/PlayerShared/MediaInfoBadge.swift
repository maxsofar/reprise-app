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
                info.subtitleTracks.isEmpty ? nil : "\(info.subtitleTracks.count) subtitle",
            ].compactMap { $0 }
            if !tracks.isEmpty {
                Text(tracks.joined(separator: " · ") + " tracks · choose in the player's menus")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            let skipped = info.skippedAudio + info.skippedSubtitles
            if !skipped.isEmpty {
                Text("Not supported yet: " + skipped.joined(separator: ", "))
                    .font(.caption)
                    .foregroundStyle(.orange)
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 8)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
    }
}
