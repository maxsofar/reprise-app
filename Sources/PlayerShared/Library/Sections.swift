import PlayerCore
import SwiftUI

/// The library's top-level places, as a floating bar or a sidebar.
public enum LibrarySection: String, CaseIterable, Hashable, Sendable {
    case home, shows, movies, files, search

    public var title: String {
        switch self {
        case .home: "Home"
        case .shows: "Shows"
        case .movies: "Movies"
        case .files: "Files"
        case .search: "Search"
        }
    }

    public var systemImage: String {
        switch self {
        case .home: "house"
        case .shows: "tv"
        case .movies: "film"
        case .files: "folder"
        case .search: "magnifyingglass"
        }
    }
}

extension View {
    /// Pushing a title's page from any library screen.
    public func titleDestinations() -> some View {
        navigationDestination(for: TitleRoute.self) { route in
            TitleDestination(hash: route.hash)
        }
    }
}

private struct TitleDestination: View {
    @Environment(AppModel.self) private var model
    let hash: String

    var body: some View {
        if let torrent = model.torrent(hash: hash) {
            TitleView(torrent: torrent).id(hash)
        } else {
            ContentUnavailableView("Not on the server any more", systemImage: "questionmark.folder")
        }
    }
}

/// Library search: titles in any language, and the release names behind them.
public struct SearchView: View {
    @Environment(AppModel.self) private var model
    let query: String

    public init(query: String) { self.query = query }

    public var body: some View {
        let q = query.trimmingCharacters(in: .whitespaces)
        let results = q.isEmpty ? [] : model.torrents.filter { Self.matches($0, q) }
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                if q.isEmpty {
                    ContentUnavailableView("Search your library", systemImage: "magnifyingglass",
                                           description: Text("Find shows and movies by title, original title or release name."))
                        .frame(maxWidth: .infinity)
                        .padding(.top, 80)
                } else if results.isEmpty {
                    ContentUnavailableView.search(text: q).frame(maxWidth: .infinity).padding(.top, 80)
                } else {
                    Text(results.count == 1 ? "1 result" : "\(results.count) results")
                        .font(.headline)
                        .foregroundStyle(.secondary)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150, maximum: 190), spacing: 22, alignment: .top)],
                              alignment: .leading, spacing: 28) {
                        ForEach(results) { PosterTile(torrent: $0, width: nil) }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, Layout.gutter)
            .padding(.vertical, 28)
        }
        .scrollIndicators(.never)
        .background(Palette.background)
    }

    static func matches(_ torrent: Torrent, _ query: String) -> Bool {
        [torrent.info.title, torrent.info.originalTitle, torrent.title].contains {
            $0?.range(of: query, options: [.caseInsensitive, .diacriticInsensitive]) != nil
        }
    }
}

/// A warning in the toolbar, only while the server or sync has a problem.
public struct StatusWarning: View {
    @Environment(AppModel.self) private var model
    let openSettings: () -> Void
    @State private var showing = false

    public init(openSettings: @escaping () -> Void) { self.openSettings = openSettings }

    private var problems: [String] {
        var list: [String] = []
        if !model.isConfigured { list.append("Not connected to TorrServer.") }
        else if let error = model.errorMessage { list.append(error) }
        if case let .failed(message) = model.syncState { list.append("Sync is offline: \(message)") }
        return list
    }

    public var body: some View {
        if !problems.isEmpty {
            Button { showing = true } label: {
                Label("Connection Problem", systemImage: "exclamationmark.triangle.fill")
                    .foregroundStyle(.yellow)
            }
            .help("Connection problem")
            .popover(isPresented: $showing) {
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(problems, id: \.self) { Text($0).fixedSize(horizontal: false, vertical: true) }
                    Button("Open Settings") {
                        showing = false
                        openSettings()
                    }
                }
                .padding(16)
                .frame(width: 300, alignment: .leading)
            }
        }
    }
}
