import PlayerCore
import SwiftUI

/// A title's page, laid out like Apple's TV app: the artwork big with the logo, facts and the one
/// button to press, then episodes, related titles, cast, and the cards about it.
public struct TitleView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    @Environment(\.dismiss) private var dismiss
    let torrent: Torrent

    @State private var showAllFiles = false
    @State private var removing: Torrent?

    public init(torrent: Torrent) { self.torrent = torrent }

    private var guess: NameGuess? { FileArt.guess(torrent.title) }
    /// Lampa's TMDB id, else what TMDB says the release's name is.
    private var tmdbId: Int? { torrent.info.tmdbId ?? FileArtStore.shared.title(for: guess)?.id }
    private var isShow: Bool { torrent.isShow }

    public var body: some View {
        let videos = model.orderedVideos(group: torrent)
        let seasons = Self.seasons(videos.map(\.file))
        let extras = TitleExtrasStore.shared.extras(id: tmdbId)

        ScrollView {
            VStack(alignment: .leading, spacing: 34) {
                TitleHero(torrent: torrent, extras: extras)

                if videos.isEmpty {
                    loadingOrEmpty.padding(.horizontal, Layout.gutter)
                } else {
                    EpisodesRow(torrent: torrent, videos: videos, seasons: seasons, tmdbId: tmdbId, upNextFile: upNextFile)
                }

                if let extras, !extras.related.isEmpty {
                    Shelf("Related") {
                        ForEach(extras.related, id: \.id) { RelatedCard(title: $0) }
                    }
                }

                if let extras, !extras.cast.isEmpty {
                    Shelf("Cast & Crew") {
                        ForEach(extras.cast) { CastCard(member: $0) }
                    }
                }

                InfoCards(torrent: torrent, extras: extras, videoCount: videos.count)
                    .padding(.horizontal, Layout.gutter)

                ReleaseFooter(releases: model.releases(of: torrent), showAllFiles: $showAllFiles, removing: $removing)
                    .padding(.horizontal, Layout.gutter)
            }
            .padding(.bottom, 56)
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
        .confirmationDialog("Remove from TorrServer?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            presenting: removing) { release in
            Button("Remove", role: .destructive) {
                Task {
                    let last = model.releases(of: torrent).count <= 1
                    await model.remove(release)
                    if last { dismiss() }
                }
            }
        } message: { release in
            Text("“\(release.title)” and its cached data are deleted from the server. Watch progress is kept.")
        }
        // `list` omits files for stored torrents; activating loads them from peers.
        .task(id: torrent.hash) {
            for release in model.releases(of: torrent) { await model.loadDetails(for: release.hash) }
        }
        .task(id: torrent.hash) {
            if torrent.info.tmdbId == nil, let guess { await FileArtStore.shared.load(guess) }
            guard let id = tmdbId else { return }
            await TitleExtrasStore.shared.load(id: id, isSeries: isShow)
        }
        .task(id: "\(tmdbId ?? 0):\(videos.count)") {
            guard isShow, let id = tmdbId else { return }
            for s in Set(videos.compactMap { Torrent.episodeNumber($0.file.path)?.season }).sorted() {
                await TitleExtrasStore.shared.loadSeason(id: id, season: s)
            }
        }
    }

    @ViewBuilder private var loadingOrEmpty: some View {
        if model.releases(of: torrent).contains(where: { model.loadingDetails.contains($0.hash) }) || model.files(for: torrent).isEmpty {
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

    /// The `ReleaseFile.id` of what's up next.
    private var upNextFile: String? {
        guard let item = model.upNext(for: torrent), case let .torrent(hash, index) = item.source else { return nil }
        return "\(hash.lowercased()):\(index)"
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

// MARK: Hero

/// Full-bleed backdrop; over its lower left the logo, facts, overview and the main action.
private struct TitleHero: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    let extras: TMDBExtras?

    @State private var expanded = false

    var body: some View {
        let info = torrent.info
        let action = model.mainAction(for: torrent)
        ZStack(alignment: .bottomLeading) {
            ZStack {
                Artwork(info.backdropURL ?? info.posterURL)
                    .blur(radius: info.backdropURL == nil ? 40 : 0)
                LinearGradient(stops: [
                    .init(color: .clear, location: 0.3),
                    .init(color: Palette.background.opacity(0.9), location: 0.85),
                    .init(color: Palette.background, location: 1),
                ], startPoint: .top, endPoint: .bottom)
            }
            .clipped()
            .extendsUnderSidebar()
            LinearGradient(colors: [Palette.background.opacity(0.75), .clear], startPoint: .leading, endPoint: .init(x: 0.75, y: 0.5))

            VStack(alignment: .leading, spacing: 14) {
                titleArt(info)
                if !kindLine.isEmpty {
                    HStack(spacing: 8) {
                        Text(kindLine).font(.subheadline.weight(.semibold))
                        if let age = extras?.ageRating { QualityBadge(age) }
                    }
                    .foregroundStyle(.white.opacity(0.85))
                }
                if let overview = info.overview {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(overview)
                            .font(.callout)
                            .foregroundStyle(.white.opacity(0.85))
                            .lineLimit(expanded ? nil : 3)
                        if overview.count > 150 {
                            Button(expanded ? "LESS" : "MORE") { withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() } }
                                .buttonStyle(.plain)
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white)
                        }
                    }
                    .frame(maxWidth: 560, alignment: .leading)
                }
                facts
                HStack(spacing: 12) {
                    if let action {
                        Button { play(action.request) } label: {
                            Label(action.detail.map { "\(action.title) \($0)" } ?? action.title, systemImage: action.systemImage)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                    }
                }
                .padding(.top, 4)
                if let cast = extras?.cast.prefix(3), !cast.isEmpty {
                    (Text("Starring ").foregroundStyle(.white.opacity(0.6))
                        + Text(cast.map(\.name).joined(separator: ", ")).foregroundStyle(.white.opacity(0.9)))
                        .font(.footnote)
                        .lineLimit(2)
                        .frame(maxWidth: 560, alignment: .leading)
                }
            }
            .padding(.horizontal, Layout.gutter)
            .padding(.bottom, 28)
        }
        .frame(maxWidth: .infinity)
        .containerRelativeFrame(.vertical) { height, _ in min(max(height * 0.72, 460), 700) }
        .environment(\.colorScheme, .dark)
    }

    /// The logo where TMDB has one; the name in big type where not.
    @ViewBuilder private func titleArt(_ info: TitleInfo) -> some View {
        if let logo = extras?.logo {
            AsyncImage(url: logo.url) { phase in
                if let image = phase.image { image.resizable().scaledToFit() } else { Color.clear }
            }
            .aspectRatio(logo.aspectRatio, contentMode: .fit)
            .frame(maxWidth: 380, maxHeight: 130, alignment: .leading)
            .shadow(color: .black.opacity(0.4), radius: 10)
            .accessibilityLabel(info.title)
        } else {
            Text(info.title)
                .font(.system(size: 42, weight: .bold))
                .lineLimit(2)
                .minimumScaleFactor(0.6)
                .shadow(color: .black.opacity(0.4), radius: 8)
        }
    }

    /// "TV Show · Drama · Comedy".
    private var kindLine: String {
        ([torrent.isShow ? "TV Show" : "Movie"] + (extras?.genres.prefix(2) ?? [])).joined(separator: " · ")
    }

    /// "2021 · 3 seasons · 1h 12m" and what the release is: 4K, Dolby Vision, Atmos.
    private var facts: some View {
        let info = torrent.info
        let parts = [
            info.year.map(String.init),
            info.isSeries ? info.seasons.map { $0 == 1 ? "1 season" : "\($0) seasons" } : nil,
            extras?.runtime.map(Self.duration),
        ].compactMap { $0 }
        return HStack(spacing: 10) {
            if !parts.isEmpty { Text(parts.joined(separator: " · ")) }
            if let rating = info.rating {
                Label(String(format: "%.1f", rating), systemImage: "star.fill")
            }
            ForEach(torrent.qualityBadges, id: \.self) { QualityBadge($0) }
        }
        .font(.subheadline)
        .foregroundStyle(.white.opacity(0.7))
        .lineLimit(1)
    }

    static func duration(_ minutes: Int) -> String {
        minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes)m"
    }
}

// MARK: Episodes

/// The episodes, and under them any extras (featurettes, shorts) as their own row, "Bonus Content".
private struct EpisodesRow: View {
    let torrent: Torrent
    let videos: [ReleaseFile]
    let seasons: [Int]
    let tmdbId: Int?
    let upNextFile: String?

    var body: some View {
        let numbered = videos.filter { Torrent.episodeNumber($0.file.path) != nil }
        let split = torrent.isShow && !numbered.isEmpty && numbered.count < videos.count
        let main = split ? numbered : videos
        VStack(alignment: .leading, spacing: 34) {
            EpisodeStrip(torrent: torrent, videos: main, seasons: seasons.filter { $0 != TitleView.extras },
                         tmdbId: tmdbId, upNextFile: upNextFile,
                         heading: torrent.isShow ? "Episodes" : videos.count > 1 ? "Videos" : "Video")
            if split {
                EpisodeStrip(torrent: torrent, videos: videos.filter { Torrent.episodeNumber($0.file.path) == nil },
                             seasons: [], tmdbId: tmdbId, upNextFile: upNextFile, heading: "Bonus Content")
            }
        }
    }
}

/// One row of episode cards that runs on through the seasons. The header's picker shows the season in
/// view and jumps to another.
private struct EpisodeStrip: View {
    let torrent: Torrent
    let videos: [ReleaseFile]
    let seasons: [Int]
    let tmdbId: Int?
    let upNextFile: String?
    let heading: String

    /// The first episode in view.
    @State private var position: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            header
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 18) {
                    ForEach(videos) { file in
                        EpisodeCard(torrent: file.torrent, file: file.file, tmdbId: tmdbId, isUpNext: upNextFile == file.id)
                            .id(file.id)
                    }
                }
                .scrollTargetLayout()
                .padding(.vertical, 8)
            }
            .contentMargins(.horizontal, Layout.gutter, for: .scrollContent)
            .scrollPosition(id: $position, anchor: .leading)
            .scrollIndicators(.never)
            .scrollClipDisabled()
            // A lazy row sizes itself from what it has built so far; the cards' height is fixed here.
            .frame(height: EpisodeCard.height + 16)
        }
    }

    private func jump(to season: Int) {
        if let first = videos.first(where: { TitleView.season(of: $0.file) == season }) {
            withAnimation(.smooth) { position = first.id }
        }
    }

    /// The season of the episode at the row's left edge.
    private var currentSeason: Int? {
        let visible = videos.first { $0.id == position } ?? videos.first
        return visible.map { TitleView.season(of: $0.file) }
    }

    @ViewBuilder private var header: some View {
        HStack(spacing: 12) {
            if seasons.count > 1, let current = currentSeason {
                Menu {
                    Picker("Season", selection: Binding(get: { current }, set: { jump(to: $0) })) {
                        ForEach(seasons, id: \.self) { Text(TitleView.seasonName($0)).tag($0) }
                    }
                } label: {
                    HStack(spacing: 8) {
                        Text(TitleView.seasonName(current)).font(.title2.weight(.bold))
                        Image(systemName: "chevron.up.chevron.down").font(.system(size: 15, weight: .semibold)).foregroundStyle(.secondary)
                    }
                    .foregroundStyle(.white)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                #if os(macOS)
                .menuIndicator(.hidden)
                #endif
            } else {
                Text(heading).font(.title2.weight(.bold))
            }
        }
        .padding(.horizontal, Layout.gutter)
    }
}

/// One episode or video, as a card: its frame, "EPISODE 3", name, plot, length, and where you are in it.
private struct EpisodeCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    let file: TorrentFile
    let tmdbId: Int?
    let isUpNext: Bool

    private let width: CGFloat = 300
    /// Frame, caption, name, three lines of plot and the detail line.
    static let height: CGFloat = 300 * 9 / 16 + 128

    var body: some View {
        let source = MediaSource.torrent(hash: torrent.hash, fileIndex: file.id)
        let state = model.watchState(source)
        let number = Torrent.episodeNumber(file.path)
        let tmdb = number.flatMap { TitleExtrasStore.shared.episode(id: tmdbId, season: $0.season, episode: $0.episode) }

        Button { play(model.playRequest(torrent: torrent, file: file)) } label: {
            VStack(alignment: .leading, spacing: 6) {
                ZStack(alignment: .bottom) {
                    Artwork(tmdb?.stillURL ?? torrent.info.cardBackdropURL ?? torrent.info.posterURL)
                        .frame(width: width, height: width * 9 / 16)
                    if case let .inProgress(p) = state {
                        ThinProgress(p.fraction).padding(10)
                    }
                    if state == .watched {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.title3)
                            .foregroundStyle(.white)
                            .shadow(radius: 4)
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                            .padding(10)
                    }
                }
                .frame(width: width)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.hairline))

                HStack(spacing: 6) {
                    Text(number.map { "EPISODE \($0.episode)" } ?? "VIDEO")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    if isUpNext, state == .unwatched { Tag("Up Next") }
                }
                .padding(.top, 4)
                Text(tmdb?.name ?? cleanName)
                    .font(.headline)
                    .foregroundStyle(.white)
                    .lineLimit(1)
                if let overview = tmdb?.overview {
                    Text(overview)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(3)
                        .multilineTextAlignment(.leading)
                }
                Text(detail(state: state, tmdb: tmdb))
                    .font(.caption)
                    .foregroundStyle(.tertiary)
                    .lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(CardButtonStyle())
        .contextMenu {
            if state != .unwatched, let record = model.progressRecords.first(where: { $0.key == source.key }) {
                Button("Clear Progress", systemImage: "arrow.counterclockwise") {
                    Task { await model.forget(record) }
                }
            }
        }
    }

    /// "32 min left", or "52m · 2021", else the file's size.
    private func detail(state: WatchState, tmdb: TMDBEpisode?) -> String {
        if case let .inProgress(p) = state { return timeLeft(p.duration - p.position) }
        let parts = [tmdb?.runtime.map(TitleHero.duration), tmdb?.airDate.map { String($0.prefix(4)) }].compactMap { $0 }
        return parts.isEmpty
            ? ByteCountFormatter.string(fromByteCount: file.length, countStyle: .file)
            : parts.joined(separator: " · ")
    }

    /// The file name without extension and dots, for films and extras.
    private var cleanName: String {
        ((file.name as NSString).deletingPathExtension).replacingOccurrences(of: ".", with: " ")
    }
}

// MARK: Related and cast

private struct RelatedCard: View {
    let title: TMDBTitle

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Artwork(title.backdropURL ?? title.posterURL)
                .frame(width: 260, height: 260 * 9 / 16)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.hairline))
            Text(title.title).font(.subheadline.weight(.semibold)).lineLimit(1)
            Text([title.isSeries ? "TV Show" : "Movie", title.year.map(String.init)].compactMap { $0 }.joined(separator: " · "))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .frame(width: 260, alignment: .leading)
    }
}

private struct CastCard: View {
    let member: CastMember

    var body: some View {
        VStack(spacing: 6) {
            Circle()
                .fill(Palette.raised)
                .overlay {
                    if let url = member.photoURL {
                        AsyncImage(url: url) { phase in
                            if let image = phase.image { image.resizable().scaledToFill() }
                        }
                    } else {
                        Image(systemName: "person.fill").font(.title).foregroundStyle(.tertiary)
                    }
                }
                .clipShape(Circle())
                .frame(width: 104, height: 104)
            Text(member.name)
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
            if let character = member.character {
                Text(character).font(.caption).foregroundStyle(.secondary).lineLimit(2).multilineTextAlignment(.center)
            }
        }
        .frame(width: 124)
    }
}

// MARK: Cards

/// "How to Watch" and "About", then Information, Languages and what the release offers.
private struct InfoCards: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    let extras: TMDBExtras?
    let videoCount: Int

    var body: some View {
        let info = torrent.info
        VStack(alignment: .leading, spacing: 28) {
            HStack(alignment: .top, spacing: 18) {
                howToWatch.frame(width: 300)
                about
            }

            let rows: [(String, String)] = [
                (torrent.isShow ? "Network" : "Studio", extras?.studios.joined(separator: ", ") ?? ""),
                (torrent.isShow ? "Created by" : "Directed by", extras?.creators.joined(separator: ", ") ?? ""),
                ("Released", info.year.map(String.init) ?? ""),
                ("Run Time", extras?.runtime.map(TitleHero.duration) ?? ""),
                ("Rated", extras?.ageRating ?? ""),
            ].filter { !$0.1.isEmpty }
            if !rows.isEmpty || !(extras?.spokenLanguages.isEmpty ?? true) {
                Text("Information").font(.title3.weight(.bold)).padding(.bottom, -14)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 220), spacing: 24, alignment: .top)], alignment: .leading, spacing: 18) {
                    ForEach(rows, id: \.0) { row in
                        column(row.0, row.1)
                    }
                    if let languages = extras?.spokenLanguages, !languages.isEmpty {
                        column("Languages", languages.joined(separator: ", "))
                    }
                    if !torrent.qualityBadges.isEmpty {
                        column("Video & Sound", torrent.qualityBadges.joined(separator: ", "))
                    }
                }
            }
        }
    }

    private func column(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            Text(value).font(.callout).foregroundStyle(.white.opacity(0.9))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var howToWatch: some View {
        card("How to Watch") {
            let action = model.mainAction(for: torrent)
            Text("In your library")
                .font(.headline)
            Text([ByteCountFormatter.string(fromByteCount: model.releases(of: torrent).reduce(0) { $0 + ($1.torrentSize ?? 0) }, countStyle: .file),
                  videoCount == 1 ? "1 video" : "\(videoCount) videos"].joined(separator: " · "))
                .font(.callout)
                .foregroundStyle(.secondary)
            if let action {
                Button { play(action.request) } label: {
                    Label(action.title, systemImage: action.systemImage)
                }
                .buttonStyle(SecondaryButtonStyle())
                .padding(.top, 6)
            }
        }
    }

    private var about: some View {
        card("About") {
            Text(torrent.info.title).font(.headline)
            if let genres = extras?.genres, !genres.isEmpty {
                Text(genres.joined(separator: " · ")).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            }
            if let overview = torrent.info.overview {
                Text(overview).font(.callout).foregroundStyle(.white.opacity(0.8))
            }
        }
    }

    private func card<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.caption.weight(.bold)).textCase(.uppercase).tracking(0.5).foregroundStyle(.secondary)
            content()
        }
        .frame(maxWidth: .infinity, minHeight: 170, alignment: .topLeading)
        .padding(20)
        .background(RoundedRectangle(cornerRadius: 16).fill(Palette.raised))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(Palette.hairline))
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

/// The releases themselves: name, size, every file, and removing one from the server.
private struct ReleaseFooter: View {
    @Environment(AppModel.self) private var model
    let releases: [Torrent]
    @Binding var showAllFiles: Bool
    @Binding var removing: Torrent?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Divider().overlay(Palette.hairline)
            Text(releases.count > 1 ? "Releases" : "Release").font(.headline).foregroundStyle(.secondary).padding(.top, 8)
            ForEach(releases) { release in
                VStack(alignment: .leading, spacing: 6) {
                    Text(release.title)
                        .font(.callout)
                        .textSelection(.enabled)
                    HStack(spacing: 14) {
                        if let size = release.torrentSize, size > 0 {
                            Text(ByteCountFormatter.string(fromByteCount: size, countStyle: .file))
                        }
                        let count = model.files(for: release).count
                        if count > 0 { Text(count == 1 ? "1 file" : "\(count) files") }
                        Button("Remove from TorrServer…", role: .destructive) { removing = release }
                            .buttonStyle(.plain)
                            .foregroundStyle(.red.opacity(0.9))
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                .padding(.bottom, 6)
            }

            Button(showAllFiles ? "Hide Files" : "Show All Files") {
                withAnimation(.easeInOut(duration: 0.2)) { showAllFiles.toggle() }
            }
            .buttonStyle(.plain)
            .font(.callout.weight(.medium))
            .padding(.top, 4)

            if showAllFiles {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(releases) { release in
                        ForEach(model.files(for: release)) { file in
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
                }
                .padding(.top, 6)
            }
        }
    }
}
