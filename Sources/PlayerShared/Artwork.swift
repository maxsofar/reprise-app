import PlayerCore
import SwiftUI

/// A 2:3 poster with a placeholder while it loads (or when there is none).
public struct PosterImage: View {
    let url: URL?
    let cornerRadius: CGFloat

    public init(url: URL?, cornerRadius: CGFloat = 8) {
        self.url = url
        self.cornerRadius = cornerRadius
    }

    public var body: some View {
        Color.secondary.opacity(0.15)
            .aspectRatio(2 / 3, contentMode: .fit)
            .overlay {
                AsyncImage(url: url, transaction: Transaction(animation: .easeOut(duration: 0.2))) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        Image(systemName: "film").font(.title2).foregroundStyle(.tertiary)
                    }
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
    }
}

/// Grid item: poster, title, year.
public struct PosterCard: View {
    let info: TitleInfo

    public init(info: TitleInfo) { self.info = info }

    public var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            PosterImage(url: info.posterURL)
                .shadow(color: .black.opacity(0.25), radius: 4, y: 2)
            Text(info.title)
                .font(.callout.weight(.medium))
                .lineLimit(2)
            if !info.subtitle.isEmpty {
                Text(info.subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
    }
}

/// Small poster + title for list rows.
public struct TitleRow: View {
    let info: TitleInfo
    let detail: String?

    public init(info: TitleInfo, detail: String? = nil) {
        self.info = info
        self.detail = detail
    }

    public var body: some View {
        HStack(spacing: 10) {
            PosterImage(url: info.posterURL, cornerRadius: 4).frame(width: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(info.title).lineLimit(2)
                let line = [info.subtitle, detail ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
                if !line.isEmpty {
                    Text(line).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
        }
        .padding(.vertical, 2)
    }
}

/// Top of a torrent's page: backdrop, poster, title, rating and description.
public struct TitleHeader: View {
    let info: TitleInfo

    public init(info: TitleInfo) { self.info = info }

    public var body: some View {
        HStack(alignment: .bottom, spacing: 20) {
            PosterImage(url: info.posterURL)
                .frame(width: 150)
                .shadow(color: .black.opacity(0.4), radius: 8, y: 4)
            VStack(alignment: .leading, spacing: 8) {
                Text(info.title).font(.largeTitle.bold()).lineLimit(2)
                HStack(spacing: 10) {
                    if let original = info.originalTitle { Text(original) }
                    if let year = info.year { Text(String(year)) }
                    if let seasons = info.seasons, info.isSeries {
                        Text(seasons == 1 ? "1 season" : "\(seasons) seasons")
                    }
                    if let rating = info.rating {
                        Label(String(format: "%.1f", rating), systemImage: "star.fill")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                if let overview = info.overview {
                    Text(overview).font(.callout).lineLimit(5)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            AsyncImage(url: info.backdropURL) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Color(white: 0.18)
            }
            .overlay(LinearGradient(colors: [.black.opacity(0.2), .black.opacity(0.85)], startPoint: .top, endPoint: .bottom))
            .clipped()
        }
        // Always over a dark backdrop, so always light text.
        .environment(\.colorScheme, .dark)
    }
}

extension AppModel {
    /// Artwork and title for a Continue Watching item, from the torrent it belongs to.
    public func titleInfo(for progress: PlaybackProgress) -> TitleInfo? {
        guard case let .torrent(hash, _) = progress.source else { return nil }
        return torrents.first { $0.hash == hash }?.info
    }

    public func titleInfo(for item: UpNextItem) -> TitleInfo? { titleInfo(for: item.record) }
}

extension UpNextItem {
    /// "S1 · E3 · file name", or just the file name for a film.
    public var episodeLine: String {
        [Torrent.episodeLabel(fileName), fileName].compactMap { $0 }.joined(separator: " · ")
    }

    /// "Up next · finished S1 · E2 on iPad, yesterday" or "12:04 of 58:31 · iPad · 2 hours ago".
    public var statusLine: String {
        let when = record.updatedAt.formatted(.relative(presentation: .named))
        if isNextEpisode {
            let finished = Torrent.episodeLabel(record.title).map { "finished \($0)" } ?? "finished the last one"
            return "Up next · \(finished) on \(record.deviceName), \(when)"
        }
        return "\(formatTime(record.position)) of \(formatTime(record.duration)) · \(record.deviceName) · \(when)"
    }
}

/// Every torrent as a poster; picking one opens its page.
public struct PosterGrid: View {
    let torrents: [Torrent]
    let minWidth: CGFloat
    let open: (Torrent) -> Void

    public init(torrents: [Torrent], minWidth: CGFloat = 150, open: @escaping (Torrent) -> Void) {
        self.torrents = torrents
        self.minWidth = minWidth
        self.open = open
    }

    public var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minWidth), spacing: 20, alignment: .top)], spacing: 24) {
                ForEach(torrents) { torrent in
                    Button { open(torrent) } label: { PosterCard(info: torrent.info) }
                        .buttonStyle(.plain)
                }
            }
            .padding(20)
        }
    }
}
