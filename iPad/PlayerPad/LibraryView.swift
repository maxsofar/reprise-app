import PlayerCore
import PlayerShared
import SwiftUI

enum SidebarItem: Hashable {
    case continueWatching
    case library
    case torrent(String)
}

extension PlayRequest: @retroactive Identifiable {
    public var id: String { source.key }
}

struct LibraryView: View {
    @Environment(AppModel.self) private var model

    @State private var selection: SidebarItem? = .continueWatching
    @State private var playing: PlayRequest?
    @State private var showingSettings = false
    @State private var showingAdd = false
    @State private var showingOpenURL = false

    var body: some View {
        NavigationSplitView {
            sidebar
                .navigationTitle("Player")
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { showingSettings = true } label: { Label("Settings", systemImage: "gear") }
                    }
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Menu {
                            Button { showingAdd = true } label: { Label("Add Torrent", systemImage: "plus") }
                                .disabled(!model.isConfigured)
                            Button { showingOpenURL = true } label: { Label("Open Stream URL", systemImage: "link") }
                        } label: {
                            Label("Add", systemImage: "plus")
                        }
                    }
                }
        } detail: {
            NavigationStack { detail }
        }
        .sheet(isPresented: $showingSettings) { SettingsView() }
        .sheet(isPresented: $showingAdd) { AddTorrentSheet() }
        .sheet(isPresented: $showingOpenURL) { OpenURLSheet { playing = $0 } }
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

    // MARK: Sidebar

    private var sidebar: some View {
        List(selection: $selection) {
            Label("Continue Watching", systemImage: "play.circle")
                .tag(SidebarItem.continueWatching)
            Label("Library", systemImage: "square.grid.2x2")
                .tag(SidebarItem.library)

            Section("TorrServer") {
                if !model.isConfigured {
                    Button { showingSettings = true } label: { Label("Connect to server…", systemImage: "server.rack") }
                } else if model.torrents.isEmpty && !model.isRefreshing {
                    Text("No torrents").foregroundStyle(.secondary)
                }
                ForEach(model.torrents) { torrent in
                    TorrentRow(torrent: torrent)
                        .tag(SidebarItem.torrent(torrent.hash))
                        .swipeActions {
                            Button("Remove", role: .destructive) { Task { await model.remove(torrent) } }
                        }
                        .contextMenu {
                            Button("Remove from TorrServer", systemImage: "trash", role: .destructive) {
                                Task { await model.remove(torrent) }
                            }
                        }
                }
            }
        }
        .refreshable { await model.refresh() }
        .overlay {
            if model.isRefreshing && model.torrents.isEmpty { ProgressView() }
        }
    }

    // MARK: Detail

    @ViewBuilder private var detail: some View {
        switch selection {
        case let .torrent(hash):
            if let torrent = model.torrents.first(where: { $0.hash == hash }) {
                TorrentDetail(torrent: torrent) { playing = $0 }
                    .id(hash)
            } else {
                ContentUnavailableView("Torrent not found", systemImage: "questionmark.folder")
            }
        case .library:
            PosterGrid(torrents: model.torrents, minWidth: 170) { selection = .torrent($0.hash) }
                .navigationTitle("Library")
        default:
            ContinueWatchingView { playing = $0 }
        }
    }
}

// MARK: - Rows & detail views

private struct TorrentRow: View {
    let torrent: Torrent

    var body: some View {
        TitleRow(info: torrent.info, detail: torrent.torrentSize.flatMap {
            $0 > 0 ? ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) : nil
        })
    }
}

private struct TorrentDetail: View {
    @Environment(AppModel.self) private var model
    let torrent: Torrent
    let play: (PlayRequest) -> Void

    @State private var showAllFiles = false

    var body: some View {
        let all = model.files(for: torrent)
        let files = showAllFiles ? all : all.filter(\.isVideo)

        List {
            Section {
                TitleHeader(info: torrent.info)
                    .listRowInsets(EdgeInsets())
            }
            Section {
                if files.isEmpty {
                    if model.loadingDetails.contains(torrent.hash) {
                        HStack { ProgressView(); Text("Getting torrent info from peers…") }
                            .foregroundStyle(.secondary)
                    } else {
                        Text(all.isEmpty ? "No files reported yet." : "No video files.")
                            .foregroundStyle(.secondary)
                    }
                }
                ForEach(files) { file in
                    let source = MediaSource.torrent(hash: torrent.hash, fileIndex: file.id)
                    FileRow(file: file, progress: model.progress(for: source)) {
                        play(PlayRequest(source: source, fileName: file.name, collectionTitle: torrent.info.title))
                    }
                }
            } header: {
                Toggle("Show all files", isOn: $showAllFiles)
                    .font(.footnote)
                    .textCase(nil)
            }
        }
        .navigationTitle(torrent.info.title)
        .navigationBarTitleDisplayMode(.inline)
        // `list` omits file stats for stored torrents; activating loads them from peers.
        .task { await model.loadDetails(for: torrent.hash) }
    }
}

private struct FileRow: View {
    let file: TorrentFile
    let progress: PlaybackProgress?
    let play: () -> Void

    var body: some View {
        Button(action: play) {
            HStack(spacing: 14) {
                Image(systemName: file.isVideo ? "film" : "doc")
                    .font(.title3)
                    .foregroundStyle(.secondary)
                    .frame(width: 28)
                VStack(alignment: .leading, spacing: 4) {
                    if let episode = Torrent.episodeLabel(file.name) {
                        Text(episode).font(.headline)
                    }
                    Text(file.name).lineLimit(2).truncationMode(.middle)
                    HStack(spacing: 8) {
                        Text(file.fileExtension.uppercased())
                        Text(ByteCountFormatter.string(fromByteCount: file.length, countStyle: .file))
                        if let progress {
                            Text("\(formatTime(progress.position)) of \(formatTime(progress.duration)) · \(progress.deviceName)")
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    if let progress {
                        ProgressView(value: progress.fraction)
                    }
                }
                Spacer()
                if file.isVideo {
                    Image(systemName: progress == nil ? "play.fill" : "play.circle.fill")
                        .font(.title2)
                        .foregroundStyle(.tint)
                }
            }
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!file.isVideo)
    }
}

private struct ContinueWatchingView: View {
    @Environment(AppModel.self) private var model
    let play: (PlayRequest) -> Void

    var body: some View {
        Group {
            if model.continueWatching.isEmpty {
                ContentUnavailableView("Nothing in progress",
                                       systemImage: "play.circle",
                                       description: Text("Videos you stop partway through, on any device, show up here."))
            } else {
                List(model.continueWatching) { item in
                    Button {
                        play(PlayRequest(source: item.source, fileName: item.title, collectionTitle: item.collectionTitle))
                    } label: {
                        let info = model.titleInfo(for: item)
                        HStack(spacing: 14) {
                            PosterImage(url: info?.posterURL, cornerRadius: 6).frame(width: 60)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(info?.title ?? item.collectionTitle ?? item.title).font(.headline).lineLimit(1)
                                Text([Torrent.episodeLabel(item.title), item.title].compactMap { $0 }.joined(separator: " · "))
                                    .font(.caption).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                                ProgressView(value: item.fraction)
                                Text("\(formatTime(item.position)) of \(formatTime(item.duration)) · \(item.deviceName) · \(item.updatedAt.formatted(.relative(presentation: .named)))")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Image(systemName: "play.circle.fill").font(.title).foregroundStyle(.tint)
                        }
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .swipeActions {
                        Button("Remove", role: .destructive) { Task { await model.forget(item) } }
                    }
                    .contextMenu {
                        Button("Remove from Continue Watching", systemImage: "trash", role: .destructive) {
                            Task { await model.forget(item) }
                        }
                    }
                }
                .refreshable { await model.syncNow() }
            }
        }
        .navigationTitle("Continue Watching")
        .toolbar {
            if model.syncConfig != nil {
                ToolbarItem(placement: .status) {
                    Text(model.syncState.description).font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .task { await model.refreshContinueWatching() }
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
