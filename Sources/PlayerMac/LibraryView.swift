import PlayerCore
import PlayerShared
import SwiftUI

/// The library: a sidebar like the TV app's, with artwork-first pages beside it.
struct LibraryView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openWindow) private var openWindow
    @Environment(\.openSettings) private var openSettings

    @SceneStorage("section") private var section = LibrarySection.home
    @AppStorage("showsSidebar") private var showsSidebar = true
    @State private var path = NavigationPath()
    @State private var query = ""
    @State private var showingAdd = false
    @State private var showingOpenURL = false
    @State private var showingOpenFile = false
    @State private var sidebarWidth: CGFloat = 0

    private var columns: Binding<NavigationSplitViewVisibility> {
        Binding(get: { showsSidebar ? .all : .detailOnly },
                set: { showsSidebar = $0 != .detailOnly })
    }

    private var selection: Binding<LibrarySection?> {
        Binding(get: { section }, set: { if let s = $0 { section = s } })
    }

    var body: some View {
        NavigationSplitView(columnVisibility: columns) {
            List(selection: selection) {
                row(.search)
                row(.home)
                Section("Library") {
                    row(.shows)
                    row(.movies)
                }
            }
            .environment(\.sidebarRowSize, .large)
            .safeAreaPadding(.top, 14)
            .navigationSplitViewColumnWidth(min: 200, ideal: 230, max: 300)
            .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { sidebarWidth = $0 }
        } detail: {
            NavigationStack(path: $path) {
                root
                    .titleDestinations()
                    .libraryChrome()
            }
            .environment(\.sidebarCover, showsSidebar ? sidebarWidth : 0)
        }
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                StatusWarning { openSettings() }
                Button { showingAdd = true } label: { Label("Add Torrent", systemImage: "plus") }
                    .disabled(!model.isConfigured)
                Button { Task { await model.refresh() } } label: { Label("Refresh", systemImage: "arrow.clockwise") }
                    .disabled(!model.isConfigured || model.isRefreshing)
            }
        }
        .onChange(of: section) { path = NavigationPath() }
        .environment(\.play, PlayAction { openWindow(id: "player", value: $0) })
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showingAdd) { AddTorrentSheet() }
        .sheet(isPresented: $showingOpenURL) { OpenURLSheet { openWindow(id: "player", value: $0) } }
        .onReceive(NotificationCenter.default.publisher(for: .showOpenURL)) { _ in showingOpenURL = true }
        .onReceive(NotificationCenter.default.publisher(for: .showOpenFile)) { _ in showingOpenFile = true }
        // From Finder, including the file the app was launched to open.
        .onReceive(NotificationCenter.default.publisher(for: .openFiles)) { _ in openFiles(OpenFiles.take()) }
        .onAppear { openFiles(OpenFiles.take()) }
        .fileImporter(isPresented: $showingOpenFile, allowedContentTypes: VideoTypes.all) { result in
            if case let .success(url) = result { openFiles([url]) }
        }
        .task { await model.refresh() }
        .overlay(alignment: .bottom) {
            if let error = model.errorMessage {
                ErrorBanner(message: error) { model.errorMessage = nil }
                    .padding()
            }
        }
    }

    /// Each video in its own player window.
    private func openFiles(_ urls: [URL]) {
        for url in urls where LocalFiles.isVideo(url) {
            openWindow(id: "player", value: PlayRequest.file(url))
        }
    }

    private static let order: [LibrarySection] = [.search, .home, .shows, .movies]

    /// A sidebar row; ⌘1–⌘4 in the order they appear.
    private func row(_ s: LibrarySection) -> some View {
        Label(s.title, systemImage: s.systemImage)
            .tag(s)
            .background {
                Button("") { section = s }
                    .keyboardShortcut(KeyEquivalent(Character("\(Self.order.firstIndex(of: s)! + 1)")), modifiers: .command)
                    .hidden()
            }
    }

    @ViewBuilder private var root: some View {
        switch section {
        case .shows: BrowseView(kind: .shows)
        case .movies: BrowseView(kind: .movies)
        case .files:
            // The Mac opens files from Finder and File > Open; there's no Files page.
            BrowseView(kind: .movies)
        case .search:
            SearchView(query: query)
                .searchable(text: $query, placement: .toolbar, prompt: "Shows and movies")
        case .home:
            if model.isConfigured || !model.torrents.isEmpty {
                HomeView()
            } else {
                ContentUnavailableView {
                    Label("Connect to TorrServer", systemImage: "server.rack")
                } description: {
                    Text("Point Player at your TorrServer and your library shows up here.")
                } actions: {
                    SettingsLink { Text("Open Settings…") }
                }
            }
        }
    }
}

private extension View {
    /// Pages run under the toolbar, with no window title on top of the artwork.
    func libraryChrome() -> some View {
        toolbarBackground(.hidden, for: .windowToolbar)
            .navigationTitle("")
    }
}

// MARK: - Sheets

private struct AddTorrentSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var adding = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Add to TorrServer").font(.headline)
            TextField("Magnet link, info hash or .torrent URL", text: $link, axis: .vertical)
                .lineLimit(3...6)
                .textFieldStyle(.roundedBorder)
                .frame(width: 460)
            HStack {
                if adding { ProgressView().controlSize(.small); Text("Adding…").foregroundStyle(.secondary) }
                Spacer()
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Add") {
                    adding = true
                    Task {
                        await model.add(link: link.trimmingCharacters(in: .whitespacesAndNewlines))
                        dismiss()
                    }
                }
                .keyboardShortcut(.defaultAction)
                .disabled(link.trimmingCharacters(in: .whitespaces).isEmpty || adding)
            }
        }
        .padding(20)
    }
}

private struct OpenURLSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    let open: (PlayRequest) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Open Stream URL").font(.headline)
            TextField("http://server/stream/movie.mkv", text: $text)
                .textFieldStyle(.roundedBorder)
                .frame(width: 460)
            HStack {
                Spacer()
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Play") {
                    let url = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    let name = URL(string: url)?.lastPathComponent ?? url
                    open(PlayRequest(source: .url(url), fileName: name.isEmpty ? url : name))
                    dismiss()
                }
                .keyboardShortcut(.defaultAction)
                .disabled(URL(string: text.trimmingCharacters(in: .whitespaces))?.scheme == nil)
            }
        }
        .padding(20)
    }
}

struct ErrorBanner: View {
    let message: String
    let dismiss: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.yellow)
            Text(message).lineLimit(3)
            Spacer()
            Button(action: dismiss) { Image(systemName: "xmark") }.buttonStyle(.borderless)
        }
        .padding(12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
        .frame(maxWidth: 560)
    }
}
