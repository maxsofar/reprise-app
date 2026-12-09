import PlayerCore
import SwiftUI

/// Home: what you're watching, big; then everything else as shelves of artwork.
public struct HomeView: View {
    @Environment(AppModel.self) private var model

    public init() {}

    #if os(macOS)
    private static let noBannerTop: CGFloat = 84
    #else
    private static let noBannerTop: CGFloat = 130
    #endif

    public var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 36) {
                HeroCarousel()
                if !model.upNext.isEmpty {
                    Shelf("Continue Watching") {
                        ForEach(model.upNext) { ContinueCard(item: $0) }
                    }
                }
                if !model.titles.isEmpty {
                    Shelf("Recently Added") {
                        ForEach(model.titles.prefix(20)) { PosterTile(torrent: $0) }
                    }
                }
                if !model.shows.isEmpty {
                    Shelf("Shows") { ForEach(model.shows) { PosterTile(torrent: $0) } }
                }
                if !model.movies.isEmpty {
                    Shelf("Movies") { ForEach(model.movies) { PosterTile(torrent: $0) } }
                }
                if model.torrents.isEmpty && model.upNext.isEmpty && !model.isRefreshing {
                    EmptyLibrary()
                }
            }
            .padding(.bottom, 48)
            // Without a banner the first row would sit under the toolbar.
            .padding(.top, model.carousel.isEmpty ? Self.noBannerTop : 0)
        }
        .scrollIndicators(.never)
        .ignoresSafeArea(edges: .top)
        .background(Palette.background, ignoresSafeAreaEdges: .all)
        .toolbarScrim()
    }
}

/// The titles across the top of Home, turning by themselves every ten seconds (not while the
/// pointer is over them). Arrows on hover, dots below, and a swipe (touch, or two fingers on a
/// trackpad) moves between them.
struct HeroCarousel: View {
    @Environment(AppModel.self) private var model
    @State private var index = 0
    @State private var hovering = false
    @State private var tick = 0
    /// Which way the last step went, so the picture slides in from that side.
    @State private var forward = true

    var body: some View {
        let list = model.carousel
        if !list.isEmpty {
            let i = min(index, list.count - 1)
            let current = list[i]
            HeroBanner(torrent: current, forward: forward)
            .overlay(alignment: .leading) {
                if hovering && list.count > 1 { ShelfArrow(systemImage: "chevron.left") { step(-1, of: list.count) }.padding(.leading, 12) }
            }
            .overlay(alignment: .trailing) {
                if hovering && list.count > 1 { ShelfArrow(systemImage: "chevron.right") { step(1, of: list.count) }.padding(.trailing, 12) }
            }
            .overlay(alignment: .bottom) {
                if list.count > 1 {
                    HStack(spacing: 9) {
                        ForEach(list.indices, id: \.self) { n in
                            Circle().fill(.white.opacity(n == i ? 1 : 0.4)).frame(width: 6, height: 6)
                                .contentShape(Rectangle().inset(by: -6))
                                .onTapGesture { move(to: n) }
                        }
                    }
                    .padding(.bottom, 8)
                }
            }
            .animation(.easeInOut(duration: 0.2), value: hovering)
            .onHover { hovering = $0 }
            .simultaneousGesture(
                DragGesture(minimumDistance: 28).onEnded { drag in
                    guard abs(drag.translation.width) > abs(drag.translation.height) * 1.5 else { return }
                    step(drag.translation.width < 0 ? 1 : -1, of: list.count)
                }
            )
            #if canImport(AppKit)
            .background(TrackpadSwipe { step($0, of: list.count) })
            #endif
            .task(id: "\(index)-\(tick)-\(hovering)-\(list.count)") {
                guard list.count > 1, !hovering else { return }
                try? await Task.sleep(for: .seconds(10))
                if !Task.isCancelled { step(1, of: list.count) }
            }
        }
    }

    private func step(_ direction: Int, of count: Int) {
        guard count > 1 else { return }
        move(to: (min(index, count - 1) + direction + count) % count, forward: direction > 0)
    }

    /// The direction is set first and the title a moment later, so the picture leaving is told
    /// the way to go as well as the one arriving.
    private func move(to target: Int, forward ahead: Bool? = nil) {
        forward = ahead ?? (target > index)
        tick += 1
        Task { @MainActor in index = target }
    }
}

#if canImport(AppKit)
import AppKit

/// Two fingers swiped sideways across the view on a trackpad: calls [onSwipe] once per swipe
/// (-1 for back, 1 for forward). Vertical scrolling passes through untouched.
private struct TrackpadSwipe: NSViewRepresentable {
    let onSwipe: (Int) -> Void

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        context.coordinator.view = view
        context.coordinator.monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak coordinator = context.coordinator] event in
            coordinator?.handle(event) ?? event
        }
        return view
    }

    func updateNSView(_ view: NSView, context: Context) { context.coordinator.onSwipe = onSwipe }
    func makeCoordinator() -> Coordinator { Coordinator(onSwipe: onSwipe) }
    static func dismantleNSView(_ view: NSView, coordinator: Coordinator) {
        if let monitor = coordinator.monitor { NSEvent.removeMonitor(monitor) }
    }

    final class Coordinator {
        var onSwipe: (Int) -> Void
        weak var view: NSView?
        var monitor: Any?
        private var travelled: CGFloat = 0
        private var fired = false
        init(onSwipe: @escaping (Int) -> Void) { self.onSwipe = onSwipe }

        func handle(_ event: NSEvent) -> NSEvent? {
            guard let view, let window = view.window, event.window === window else { return event }
            let point = view.convert(event.locationInWindow, from: nil)
            guard view.bounds.contains(point), event.hasPreciseScrollingDeltas else { return event }
            if event.phase == .began { travelled = 0; fired = false }
            guard abs(event.scrollingDeltaX) > abs(event.scrollingDeltaY) else { return event }
            if !fired {
                travelled += event.scrollingDeltaX
                if abs(travelled) > 60 {
                    fired = true
                    onSwipe(travelled < 0 ? 1 : -1)
                }
            }
            return nil
        }
    }
}
#endif

/// The featured title across the top of Home.
struct HeroBanner: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let torrent: Torrent
    var forward = true

    var body: some View {
        let slide: CGFloat = forward ? 14 : -14
        ZStack(alignment: .bottomLeading) {
            // Only the picture slides and fades; the scrims over it stay put, as if part of the image.
            // The words come in well after it, as on the TV.
            backdrop(slide: slide)
            details
                .id("info-\(torrent.hash)")
                .transition(.asymmetric(
                    insertion: .opacity.combined(with: .offset(y: 10)).animation(.easeOut(duration: 0.5).delay(0.95)),
                    removal: .opacity.animation(.easeOut(duration: 0.15))))
        }
        .animation(.easeInOut(duration: 0.55), value: torrent.hash)
        .containerRelativeFrame(.vertical) { height, _ in min(max(height * 0.68, 380), 620) }
        .clipped()
        .environment(\.colorScheme, .dark)
    }

    private func backdrop(slide: CGFloat) -> some View {
        ZStack {
            // Fade into the page at the bottom; on the Mac it carries on under the sidebar.
            ZStack {
                Palette.background
                ZStack {
                    // A little larger than its frame, so the slight drift never shows an edge. The new
                    // picture dissolves in over the old one, which goes only once it has covered it.
                    Artwork(torrent.info.backdropURL)
                        .scaleEffect(1.06)
                        .id("bg-\(torrent.hash)")
                        .transition(.asymmetric(
                            insertion: .offset(x: slide).combined(with: .opacity),
                            removal: .opacity.animation(.linear(duration: 0.05).delay(0.55))))
                }
                .clipped()
                LinearGradient(stops: [
                    .init(color: .clear, location: 0.3),
                    .init(color: Palette.background.opacity(0.75), location: 0.78),
                    .init(color: Palette.background, location: 1),
                ], startPoint: .top, endPoint: .bottom)
            }
            .extendsUnderSidebar()
            LinearGradient(colors: [Palette.background.opacity(0.8), .clear], startPoint: .leading, endPoint: .init(x: 0.65, y: 0.5))
        }
    }

    private var details: some View {
        let info = torrent.info
        let action = model.mainAction(for: torrent)
        let watching = model.upNext(for: torrent) != nil
        return VStack(alignment: .leading, spacing: 12) {
            Text(watching ? "CONTINUE WATCHING" : "NEW IN YOUR LIBRARY")
                .font(.caption.weight(.semibold)).tracking(1.5)
                .foregroundStyle(.white.opacity(0.7))
            Text(info.title)
                .font(.system(size: 46, weight: .bold))
                .lineLimit(2)
                .minimumScaleFactor(0.6)
            MetaLine(info: info, badges: torrent.qualityBadges)
            if let overview = info.overview {
                Text(overview)
                    .font(.callout)
                    .foregroundStyle(.white.opacity(0.75))
                    .lineLimit(3)
                    .frame(maxWidth: 560, alignment: .leading)
            }
            HStack(spacing: 12) {
                if let action {
                    Button { play(action.request) } label: {
                        Label(action.detail.map { "\(action.title) \($0)" } ?? action.title, systemImage: action.systemImage)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                }
                NavigationLink(value: TitleRoute(hash: torrent.hash)) {
                    Label(action == nil ? "Open" : "Details", systemImage: "info.circle")
                }
                .buttonStyle(SecondaryButtonStyle())
            }
            .padding(.top, 6)
        }
        .padding(.horizontal, Layout.gutter)
        .padding(.bottom, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
    }
}

/// "The White Lotus · 2021 · 3 seasons · ★ 7.6  [4K] [DOLBY VISION]"
struct MetaLine: View {
    let info: TitleInfo
    let badges: [String]

    var body: some View {
        HStack(spacing: 10) {
            let parts = [
                info.originalTitle,
                info.year.map(String.init),
                info.isSeries ? info.seasons.map { $0 == 1 ? "1 season" : "\($0) seasons" } : nil,
            ].compactMap { $0 }
            if !parts.isEmpty { Text(parts.joined(separator: " · ")) }
            if let rating = info.rating {
                Label(String(format: "%.1f", rating), systemImage: "star.fill").labelStyle(.titleAndIcon)
            }
            ForEach(badges, id: \.self) { QualityBadge($0) }
        }
        .font(.subheadline)
        .foregroundStyle(.white.opacity(0.75))
        .lineLimit(1)
    }
}

/// A titled, horizontally scrolling row. With a pointer over it, arrows at either end page
/// through it, like the TV app's rows.
struct Shelf<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content

    @State private var position = ScrollPosition()
    @State private var geometry: ScrollGeometry?
    @State private var hovering = false
    /// How far the Mac's sidebar covers this row: cards start after it but scroll under it.
    @Environment(\.sidebarCover) private var coveredLeading

    init(_ title: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title)
                .font(.title2.weight(.bold))
                .padding(.horizontal, Layout.gutter)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 20) { content }
                    .padding(.horizontal, Layout.gutter)
                    .padding(.vertical, 8)
            }
            .scrollIndicators(.never)
            .scrollClipDisabled()
            #if os(macOS)
            // Cards slide on under the Mac's glass sidebar; the arrows stay beside it. (The
            // iPad's sidebar width isn't known here, so its rows stay beside the sidebar.)
            .contentMargins(.leading, coveredLeading, for: .scrollContent)
            .ignoresSafeArea(.container, edges: .leading)
            #endif
            .scrollPosition($position)
            .onScrollGeometryChange(for: ScrollGeometry.self, of: { $0 }) { _, g in geometry = g }
            .overlay(alignment: .leading) {
                if hovering, canPage(-1) {
                    ShelfArrow(systemImage: "chevron.left") { page(-1) }
                        .padding(.leading, 6)
                }
            }
            .overlay(alignment: .trailing) {
                if hovering, canPage(1) {
                    ShelfArrow(systemImage: "chevron.right") { page(1) }
                        .padding(.trailing, 6)
                }
            }
            .animation(.easeOut(duration: 0.18), value: hovering)
        }
        .onHover { hovering = $0 }
    }

    /// Offsets the row can scroll between.
    private var range: ClosedRange<CGFloat>? {
        guard let g = geometry else { return nil }
        let lower = -g.contentInsets.leading
        let upper = max(lower, g.contentSize.width + g.contentInsets.trailing - g.containerSize.width)
        return lower...upper
    }

    private func canPage(_ direction: CGFloat) -> Bool {
        guard let g = geometry, let r = range else { return false }
        return direction < 0 ? g.contentOffset.x > r.lowerBound + 1 : g.contentOffset.x < r.upperBound - 1
    }

    /// Most of a screenful, so the last card stays in view as a landmark.
    private func page(_ direction: CGFloat) {
        guard let g = geometry, let r = range else { return }
        let visible = g.containerSize.width - g.contentInsets.leading - g.contentInsets.trailing
        let x = min(max(g.contentOffset.x + direction * visible * 0.8, r.lowerBound), r.upperBound)
        withAnimation(.smooth(duration: 0.45)) { position.scrollTo(x: x) }
    }
}

/// The tall glass pill at a row's end.
private struct ShelfArrow: View {
    let systemImage: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 30, height: 60)
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .glassCapsule()
        .offset(y: -14)  // centre on the artwork, not the captions under it
        .transition(.opacity)
    }
}

/// A Continue Watching card: the show's backdrop, how far along, and a play button's worth of
/// information. Pressing it plays.
struct ContinueCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let item: UpNextItem

    #if os(macOS)
    private let width: CGFloat = 300
    #else
    private let width: CGFloat = 320
    #endif

    /// A file on this device, as the card's record saved it ("file:///…/Show.S01E02.mkv").
    private var filePath: String? {
        guard case let .url(string) = item.record.source, let url = URL(string: string), url.isFileURL else { return nil }
        return url.path
    }

    var body: some View {
        let info = model.titleInfo(for: item)
        // A show's card shows the episode's own picture, as the show's page does.
        let number = info?.isSeries == true ? Torrent.episodeNumber(model.episodePath(for: item)) : nil
        let still = number.flatMap { n in TitleExtrasStore.shared.episode(id: info?.tmdbId, season: n.season, episode: n.episode)?.stillURL }
        // A local file has no torrent to take artwork from: what TMDB says its name is instead.
        let art = FileArtStore.shared
        // Anything else this server doesn't have (a catalog title watched on another device): its saved name.
        let named = [item.record.collectionTitle, item.fileName].compactMap { $0 }.joined(separator: "/")
        let path = info == nil ? (filePath ?? named) : nil
        let guess = path.flatMap { FileArt.guess(path: ($0 as NSString).pathComponents, isFile: true) }
        Button { play(model.playRequest(for: item)) } label: {
            VStack(alignment: .leading, spacing: 8) {
                ZStack(alignment: .bottomLeading) {
                    Artwork(still ?? info?.cardBackdropURL ?? info?.posterURL ?? art.artwork(for: guess, path: path))
                    LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
                    VStack(alignment: .leading, spacing: 7) {
                        Image(systemName: "play.fill")
                            .font(.system(size: 13, weight: .bold))
                            .foregroundStyle(.black)
                            .frame(width: 30, height: 30)
                            .background(Circle().fill(.white))
                        if !item.isNextEpisode { ThinProgress(item.fraction) }
                    }
                    .padding(12)
                }
                .frame(width: width, height: width * 9 / 16)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.hairline))

                Text(info?.title ?? art.title(for: guess)?.title ?? item.record.collectionTitle ?? item.fileName)
                    .font(.headline)
                    .lineLimit(1)
                Text(item.cardLine(path: model.episodePath(for: item)))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(CardButtonStyle())
        .task(id: guess) { if let guess { await art.load(guess, path: path) } }
        .task(id: number?.season) {
            if let id = info?.tmdbId, let number { await TitleExtrasStore.shared.loadSeason(id: id, season: number.season) }
        }
        .contextMenu {
            Button("Remove from Continue Watching", systemImage: "xmark.circle") {
                Task { await model.forget(item) }
            }
        }
    }
}

/// A poster that opens the title's page.
struct PosterTile: View {
    let torrent: Torrent
    var width: CGFloat? = 150

    var body: some View {
        NavigationLink(value: TitleRoute(hash: torrent.hash)) {
            VStack(alignment: .leading, spacing: 8) {
                Artwork(torrent.info.posterURL)
                    .aspectRatio(2 / 3, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(Palette.hairline))
                VStack(alignment: .leading, spacing: 2) {
                    Text(torrent.info.title).font(.callout.weight(.semibold)).lineLimit(1)
                    Text([torrent.info.year.map(String.init), torrent.qualityBadges.first].compactMap { $0 }.joined(separator: " · "))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(CardButtonStyle())
    }
}

struct EmptyLibrary: View {
    var body: some View {
        ContentUnavailableView {
            Label("Nothing here yet", systemImage: "film.stack")
        } description: {
            Text("Add torrents from Lampa or TorrServer's web page, or add a folder to the library in Files, and they'll show up here with their artwork.")
        }
        .padding(.top, 80)
    }
}
