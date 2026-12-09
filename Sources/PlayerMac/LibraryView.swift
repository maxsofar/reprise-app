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
    @State private var showingOpenURL = false
    @State private var showingOpenFile = false
    @State private var sidebarWidth: CGFloat = 0
    @State private var folders = LocalAccess.folders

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
                    row(.files)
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
            }
        }
        .onChange(of: section) { path = NavigationPath() }
        .environment(\.play, PlayAction { openWindow(id: "player", value: $0) })
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showingOpenURL) { OpenURLSheet { openWindow(id: "player", value: $0) } }
        .onReceive(NotificationCenter.default.publisher(for: .showOpenURL)) { _ in showingOpenURL = true }
        .onReceive(NotificationCenter.default.publisher(for: .showOpenFile)) { _ in showingOpenFile = true }
        // From Finder, including the file the app was launched to open.
        .onReceive(NotificationCenter.default.publisher(for: .openFiles)) { _ in openFiles(OpenFiles.take()) }
        .onAppear { openFiles(OpenFiles.take()) }
        .fileImporter(isPresented: $showingOpenFile, allowedContentTypes: VideoTypes.all) { result in
            if case let .success(url) = result { openFiles([url]) }
        }
        .task { model.startLibraryFolders(); await model.refresh() }
        // New things added from Lampa or TorrServer show up on coming back to the app.
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            Task { await model.refresh() }
        }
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

    /// A panel rather than a second `fileImporter`: SwiftUI honours only one on a view.
    private func addFolder() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.allowsMultipleSelection = true
        panel.prompt = "Add"
        panel.begin { response in
            guard response == .OK else { return }
            for url in panel.urls { LocalAccess.remember(url, asFolder: true) }
            folders = LocalAccess.folders
        }
    }

    private static let order: [LibrarySection] = [.search, .home, .shows, .movies, .files]

    /// A sidebar row; ⌘1–⌘5 in the order they appear.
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
            FilesView(folders: $folders, addFolder: addFolder) { showingOpenFile = true }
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
