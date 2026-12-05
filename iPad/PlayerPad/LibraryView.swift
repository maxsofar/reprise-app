import PlayerCore
import PlayerShared
import SwiftUI

extension PlayRequest: @retroactive Identifiable {
    public var id: String { source.key }
}

/// A floating tab bar across the top that opens into a sidebar, like the TV app.
struct LibraryView: View {
    @Environment(AppModel.self) private var model

    @SceneStorage("section") private var section = LibrarySection.home
    @State private var query = ""
    @State private var playing: PlayRequest?
    @State private var showingSettings = false
    @State private var showingAdd = false
    @State private var showingOpenURL = false
    /// What the file picker is choosing, while it's open.
    @State private var picking = false
    /// Kept after the picker closes: it reports what was chosen after it's dismissed.
    @State private var pickMode = Pick.file
    @State private var folders = LocalAccess.folders

    private enum Pick { case file, folder }

    var body: some View {
        TabView(selection: $section) {
            Tab(LibrarySection.home.title, systemImage: LibrarySection.home.systemImage, value: .home) {
                stack { home }
            }
            Tab(LibrarySection.shows.title, systemImage: LibrarySection.shows.systemImage, value: .shows) {
                stack { BrowseView(kind: .shows) }
            }
            Tab(LibrarySection.movies.title, systemImage: LibrarySection.movies.systemImage, value: .movies) {
                stack { BrowseView(kind: .movies) }
            }
            Tab(LibrarySection.files.title, systemImage: LibrarySection.files.systemImage, value: .files) {
                stack { FilesView(folders: $folders, addFolder: { pick(.folder) }, openFile: { pick(.file) }) }
            }
            Tab(value: .search, role: .search) {
                stack { SearchView(query: query) }
                    .searchable(text: $query, prompt: "Shows and movies")
            }
        }
        .tabViewStyle(.sidebarAdaptable)
        .environment(\.play, PlayAction { playing = $0 })
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showingSettings) { SettingsView().preferredColorScheme(nil) }
        .sheet(isPresented: $showingAdd) { AddTorrentSheet() }
        .sheet(isPresented: $showingOpenURL) { OpenURLSheet { playing = $0 } }
        // One picker for both: two fileImporters in one view tree don't open.
        .fileImporter(isPresented: $picking, allowedContentTypes: pickMode == .folder ? [.folder] : VideoTypes.all) { result in
            guard case let .success(url) = result else { return }
            if pickMode == .folder {
                LocalAccess.remember(url, asFolder: true)
                folders = LocalAccess.folders
            } else {
                LocalAccess.remember(url)
                playing = .file(url)
            }
        }
        .onOpenURL { url in
            // A video shared or opened from the Files app.
            guard url.isFileURL else { return }
            LocalAccess.remember(url)
            playing = .file(url)
        }
        .fullScreenCover(item: $playing) { request in
            PlayerScreen(request: request)
        }
        .task {
            if model.isConfigured { await model.refresh() } else { showingSettings = true }
        }
        .overlay(alignment: .bottom) {
            if let error = model.errorMessage {
                ErrorBanner(message: error) { model.errorMessage = nil }
                    .padding()
            }
        }
    }

    private func pick(_ mode: Pick) {
        pickMode = mode
        picking = true
    }

    /// Each tab keeps its own place, with the same toolbar.
    private func stack(@ViewBuilder _ content: () -> some View) -> some View {
        NavigationStack {
            content()
                .titleDestinations()
                .toolbarBackground(.hidden, for: .navigationBar)
                .toolbar {
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        StatusWarning { showingSettings = true }
                        Menu {
                            Button { showingAdd = true } label: { Label("Add Torrent", systemImage: "plus") }
                                .disabled(!model.isConfigured)
                            Button { showingOpenURL = true } label: { Label("Open Stream URL", systemImage: "link") }
                            Button { pick(.file) } label: { Label("Open File…", systemImage: "doc") }
                        } label: {
                            Label("Add", systemImage: "plus")
                        }
                        Button { showingSettings = true } label: { Label("Settings", systemImage: "gear") }
                    }
                }
        }
        .refreshable { await model.refresh() }
    }

    @ViewBuilder private var home: some View {
        if model.isConfigured || !model.torrents.isEmpty {
            HomeView()
        } else {
            ContentUnavailableView {
                Label("Connect to TorrServer", systemImage: "server.rack")
            } description: {
                Text("Point Player at your TorrServer and your library shows up here.")
            } actions: {
                Button("Open Settings") { showingSettings = true }
            }
        }
    }
}

// MARK: - Sheets

private struct AddTorrentSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var adding = false

    var body: some View {
        NavigationStack {
            Form {
                TextField("Magnet link, info hash or .torrent URL", text: $link, axis: .vertical)
                    .lineLimit(3...6)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                if adding { HStack { ProgressView(); Text("Adding…").foregroundStyle(.secondary) } }
            }
            .navigationTitle("Add to TorrServer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        adding = true
                        Task {
                            await model.add(link: link.trimmingCharacters(in: .whitespacesAndNewlines))
                            dismiss()
                        }
                    }
                    .disabled(link.trimmingCharacters(in: .whitespaces).isEmpty || adding)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

private struct OpenURLSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    let open: (PlayRequest) -> Void

    var body: some View {
        NavigationStack {
            Form {
                TextField("http://server/stream/movie.mkv", text: $text)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            .navigationTitle("Open Stream URL")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Play") {
                        let url = text.trimmingCharacters(in: .whitespacesAndNewlines)
                        let name = URL(string: url)?.lastPathComponent ?? url
                        dismiss()
                        open(PlayRequest(source: .url(url), fileName: name.isEmpty ? url : name))
                    }
                    .disabled(URL(string: text.trimmingCharacters(in: .whitespaces))?.scheme == nil)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

struct ErrorBanner: View {
    let message: String
    let dismiss: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.yellow)
            Text(message).lineLimit(4)
            Spacer()
            Button(action: dismiss) { Image(systemName: "xmark") }.buttonStyle(.borderless)
        }
        .padding(14)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
        .frame(maxWidth: 600)
    }
}
