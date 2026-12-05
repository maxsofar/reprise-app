import PlayerCore
import SwiftUI

/// A title's page: the artwork big, the one button to press, then its episodes or videos.
public struct TitleView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    @Environment(\.dismiss) private var dismiss
    let torrent: Torrent

    @State private var season: Int?
    @State private var showAllFiles = false
    @State private var confirmingRemove = false

    public init(torrent: Torrent) { self.torrent = torrent }

    public var body: some View {
        let videos = model.orderedVideos(torrent)
        let seasons = Self.seasons(videos)
        let shownSeason = season ?? defaultSeason(videos: videos, seasons: seasons)

        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                TitleHeader(torrent: torrent)

                VStack(alignment: .leading, spacing: 18) {
                    if videos.isEmpty {
                        loadingOrEmpty
                    } else {
                        if seasons.count > 1 {
                            SeasonPicker(seasons: seasons, selection: shownSeason) { season = $0 }
                        } else {
                            Text(torrent.isShow ? "Episodes" : videos.count > 1 ? "Videos" : "Video")
                                .font(.title2.weight(.bold))
                        }
                        LazyVStack(spacing: 2) {
                            ForEach(videos.filter { seasons.count <= 1 || Self.season(of: $0) == shownSeason }) { file in
                                EpisodeRow(torrent: torrent, file: file, isUpNext: isUpNext(file))
                            }
                        }
                    }

                    ReleaseFooter(torrent: torrent, showAllFiles: $showAllFiles, confirmingRemove: $confirmingRemove)
                        .padding(.top, 24)
                }
                .padding(.horizontal, Layout.gutter)
                .padding(.top, 8)
                .padding(.bottom, 48)
            }
        }
        .scrollIndicators(.never)
        .ignoresSafeArea(edges: .top)
        .background(Palette.background, ignoresSafeAreaEdges: .all)
        .toolbarScrim()
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #else
        .toolbarBackground(.hidden, for: .windowToolbar)
        .navigationTitle("")
        #endif
        .confirmationDialog("Remove “\(torrent.info.title)” from TorrServer?", isPresented: $confirmingRemove) {
            Button("Remove", role: .destructive) {
                Task {
                    await model.remove(torrent)
                    dismiss()
                }
            }
        } message: {
            Text("The torrent and its cached data are deleted from the server. Watch progress is kept.")
        }
        // `list` omits files for stored torrents; activating loads them from peers.
        .task(id: torrent.hash) { await model.loadDetails(for: torrent.hash) }
    }

    @ViewBuilder private var loadingOrEmpty: some View {
        if model.loadingDetails.contains(torrent.hash) || model.files(for: torrent).isEmpty {
            HStack(spacing: 10) {
                ProgressView().controlSize(.small)
                Text("Getting the file list from peers…")
            }
            .foregroundStyle(.secondary)
            .padding(.vertical, 20)
        } else {
            Text("No video files in this torrent.")
                .foregroundStyle(.secondary)
                .padding(.vertical, 20)
        }
    }

    private func isUpNext(_ file: TorrentFile) -> Bool {
        guard let item = model.upNext(for: torrent), case let .torrent(_, index) = item.source else { return false }
        return index == file.id
    }

    /// The season of what's up next, else the first.
    private func defaultSeason(videos: [TorrentFile], seasons: [Int]) -> Int? {
        if let item = model.upNext(for: torrent), case let s = Torrent.episodeNumber(model.episodePath(for: item))?.season ?? Self.extras,
           seasons.contains(s) {
            return s
        }
        return seasons.first
    }

    /// The tab for videos without a season number (shorts, featurettes), after the seasons.
    static let extras = -1

    static func season(of file: TorrentFile) -> Int { Torrent.episodeNumber(file.path)?.season ?? extras }

    /// Tabs to split a release into: only with two or more seasons; anything unnumbered goes last
    /// under Extras.
    static func seasons(_ videos: [TorrentFile]) -> [Int] {
        let numbered = Set(videos.compactMap { Torrent.episodeNumber($0.path)?.season }).sorted()
        guard numbered.count > 1 else { return [] }
        return videos.contains { Torrent.episodeNumber($0.path) == nil } ? numbered + [extras] : numbered
    }

    static func seasonName(_ s: Int) -> String {
        switch s {
        case extras: "Extras"
        case 0: "Specials"
        default: "Season \(s)"
        }
    }
}

/// Full-bleed backdrop with the poster, title, facts and main action over its lower part.
private struct TitleHeader: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent

    var body: some View {
        let info = torrent.info
        let action = model.mainAction(for: torrent)
        ZStack(alignment: .bottomLeading) {
            ZStack {
                Artwork(info.backdropURL ?? info.posterURL)
                    .blur(radius: info.backdropURL == nil ? 40 : 0)
                LinearGradient(stops: [
                    .init(color: .clear, location: 0.25),
                    .init(color: Palette.background.opacity(0.85), location: 0.8),
                    .init(color: Palette.background, location: 1),
                ], startPoint: .top, endPoint: .bottom)
            }
            .clipped()
            .extendsUnderSidebar()
            LinearGradient(colors: [Palette.background.opacity(0.7), .clear], startPoint: .leading, endPoint: .init(x: 0.7, y: 0.5))

            HStack(alignment: .bottom, spacing: 26) {
                Artwork(info.posterURL)
                    .aspectRatio(2 / 3, contentMode: .fit)
                    .frame(width: 170)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.hairline))
                    .shadow(color: .black.opacity(0.5), radius: 20, y: 10)

                VStack(alignment: .leading, spacing: 12) {
                    Text(info.title)
                        .font(.system(size: 40, weight: .bold))
                        .lineLimit(2)
                        .minimumScaleFactor(0.6)
                    MetaLine(info: info, badges: torrent.qualityBadges)
                    if let overview = info.overview {
                        Text(overview)
                            .font(.callout)
                            .foregroundStyle(.white.opacity(0.78))
                            .lineLimit(4)
                            .frame(maxWidth: 620, alignment: .leading)
                    }
                    if let action {
                        Button { play(action.request) } label: {
                            Label(action.detail.map { "\(action.title) \($0)" } ?? action.title, systemImage: action.systemImage)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .padding(.top, 6)
                    }
                }
            }
            .padding(.horizontal, Layout.gutter)
            .padding(.bottom, 24)
        }
        .frame(maxWidth: .infinity)
        .containerRelativeFrame(.vertical) { height, _ in min(max(height * 0.62, 400), 600) }
        .environment(\.colorScheme, .dark)
    }
}

/// Season chips, like the tabs on a box set.
private struct SeasonPicker: View {
    let seasons: [Int]
    let selection: Int?
    let select: (Int) -> Void

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(seasons, id: \.self) { s in
                    let on = s == selection
                    Button { select(s) } label: {
                        Text(TitleView.seasonName(s))
                            .font(.headline)
                            .foregroundStyle(on ? .black : .white)
                            .padding(.horizontal, 16).padding(.vertical, 8)
                            .background(Capsule().fill(on ? .white : Palette.raised))
                            .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .scrollIndicators(.never)
    }
}

/// One episode or video: number, name, where you are in it, and play on hover.
private struct EpisodeRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    let file: TorrentFile
    let isUpNext: Bool

    @State private var hovering = false

    var body: some View {
        let source = MediaSource.torrent(hash: torrent.hash, fileIndex: file.id)
        let state = model.watchState(source)
        let number = Torrent.episodeNumber(file.path)

        Button { play(model.playRequest(torrent: torrent, file: file)) } label: {
            HStack(spacing: 18) {
                ZStack {
                    if hovering {
                        Image(systemName: "play.fill").font(.system(size: 16, weight: .bold))
                    } else {
                        Text(number.map { "\($0.episode)" } ?? "•")
                            .font(.system(size: 20, weight: .semibold, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 36)

                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 8) {
                        Text(number.map { "Episode \($0.episode)" } ?? cleanName)
                            .font(.headline)
                            .lineLimit(1)
                        if isUpNext, case .unwatched = state { Tag("Up Next") }
                        if state == .watched {
                            Image(systemName: "checkmark.circle.fill").foregroundStyle(.secondary)
                        }
                    }
                    Text(file.name)
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    if case let .inProgress(p) = state {
                        HStack(spacing: 10) {
                            ThinProgress(p.fraction).frame(width: 160)
                            Text(timeLeft(p.duration - p.position))
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .padding(.top, 2)
                    }
                }

                Spacer(minLength: 12)

                Text(ByteCountFormatter.string(fromByteCount: file.length, countStyle: .file))
                    .font(.caption)
                    .monospacedDigit()
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(RoundedRectangle(cornerRadius: 10).fill(hovering ? Palette.hover : .clear))
            .contentShape(RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .contextMenu {
            if state != .unwatched, let record = model.progressRecords.first(where: { $0.key == source.key }) {
                Button("Clear Progress", systemImage: "arrow.counterclockwise") {
                    Task { await model.forget(record) }
                }
            }
        }
    }

    /// The file name without extension and dots, for films and extras.
    private var cleanName: String {
        ((file.name as NSString).deletingPathExtension).replacingOccurrences(of: ".", with: " ")
    }
}

private struct Tag: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text)
            .font(.caption2.weight(.bold))
            .textCase(.uppercase)
            .foregroundStyle(.black)
            .padding(.horizontal, 6).padding(.vertical, 2)
            .background(Capsule().fill(.white.opacity(0.85)))
    }
}

/// The release itself: name, size, every file, and removing it from the server.
private struct ReleaseFooter: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    @Binding var showAllFiles: Bool
    @Binding var confirmingRemove: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Divider().overlay(Palette.hairline)
            Text("Release").font(.headline).foregroundStyle(.secondary).padding(.top, 8)
            Text(torrent.title)
                .font(.callout)
                .textSelection(.enabled)
            HStack(spacing: 14) {
                if let size = torrent.torrentSize, size > 0 {
                    Text(ByteCountFormatter.string(fromByteCount: size, countStyle: .file))
                }
                let count = model.files(for: torrent).count
                if count > 0 { Text(count == 1 ? "1 file" : "\(count) files") }
            }
            .font(.caption)
            .foregroundStyle(.secondary)

            HStack(spacing: 16) {
                Button(showAllFiles ? "Hide Files" : "Show All Files") {
                    withAnimation(.easeInOut(duration: 0.2)) { showAllFiles.toggle() }
                }
                Button("Remove from TorrServer…", role: .destructive) { confirmingRemove = true }
                    .foregroundStyle(.red.opacity(0.9))
            }
            .buttonStyle(.plain)
            .font(.callout.weight(.medium))
            .padding(.top, 4)

            if showAllFiles {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(model.files(for: torrent)) { file in
                        HStack {
                            Image(systemName: file.isVideo ? "film" : "doc").foregroundStyle(.tertiary).frame(width: 18)
                            Text(file.path).lineLimit(1).truncationMode(.middle)
                            Spacer()
                            Text(ByteCountFormatter.string(fromByteCount: file.length, countStyle: .file))
                                .foregroundStyle(.tertiary)
                        }
                        .font(.caption)
                    }
                }
                .padding(.top, 6)
            }
        }
    }
}
