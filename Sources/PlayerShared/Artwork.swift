import PlayerCore
import SwiftUI

extension AppModel {
    /// Artwork and title for a Continue Watching item, from the torrent it belongs to.
    public func titleInfo(for progress: PlaybackProgress) -> TitleInfo? {
        guard case let .torrent(hash, _) = progress.source else { return nil }
        return torrents.first { $0.hash == hash }?.info
    }

    public func titleInfo(for item: UpNextItem) -> TitleInfo? { titleInfo(for: item.record) }
}
