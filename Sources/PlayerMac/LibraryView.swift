import PlayerCore
import PlayerShared
import SwiftUI

enum SidebarItem: Hashable {
    case continueWatching
    case library
    case torrent(String)
}

struct LibraryView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openWindow) private var openWindow

    @State private var selection: SidebarItem? = .continueWatching
    @State private var showingAdd = false
    @State private var showingOpenURL = false

    var body: some View {
        NavigationSplitView {
            sidebar
                .navigationSplitViewColumnWidth(min: 240, ideal: 300)
        } detail: {
            detail
        }
        .toolbar {
            ToolbarItemGroup {
                Button { showingAdd = true } label: { Label("Add Torrent", systemImage: "plus") }
                    .disabled(!model.isConfigured)
                Button { Task { await model.refresh() } } label: { Label("Refresh", systemImage: "arrow.clockwise") }
                    .disabled(!model.isConfigured || model.isRefreshing)
            }
        }
        .sheet(isPresented: $showingAdd) { AddTorrentSheet() }
        .sheet(isPresented: $showingOpenURL) { OpenURLSheet { play($0) } }
        .onReceive(NotificationCenter.default.publisher(for: .showOpenURL)) { _ in showingOpenURL = true }
        .task { await model.refresh() }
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
                    SettingsLink { Label("Connect to server…", systemImage: "server.rack") }
                        .buttonStyle(.link)
                } else if model.torrents.isEmpty && !model.isRefreshing {
                    Text("No torrents").foregroundStyle(.secondary)
                }
                ForEach(model.torrents) { torrent in
                    TorrentRow(torrent: torrent)
                        .tag(SidebarItem.torrent(torrent.hash))
                        .contextMenu {
                            Button("Remove from TorrServer", role: .destructive) {
                                Task { await model.remove(torrent) }
                            }
                        }
                }
            }
        }
        .overlay {
            if model.isRefreshing && model.torrents.isEmpty { ProgressView() }
        }
    }

    // MARK: Detail

    @ViewBuilder private var detail: some View {
        switch selection {
        case let .torrent(hash):
            if let torrent = model.torrents.first(where: { $0.hash == hash }) {
                TorrentDetail(torrent: torrent, play: play)
                    .id(hash)
            } else {
                ContentUnavailableView("Torrent not found", systemImage: "questionmark.folder")
            }
        case .library:
            PosterGrid(torrents: model.torrents, minWidth: 150) { selection = .torrent($0.hash) }
                .navigationTitle("Library")
        default:
            ContinueWatchingView(play: play)
        }
    }

    private func play(_ request: PlayRequest) {
        openWindow(id: "player", value: request)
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
                        HStack { ProgressView().controlSize(.small); Text("Getting torrent info from peers…") }
                            .foregroundStyle(.secondary)
                    } else {
                        Text(all.isEmpty ? "No files reported yet." : "No video files.")
                            .foregroundStyle(.secondary)
                    }
                }
                ForEach(files) { file in
                    FileRow(file: file, progress: model.progress(for: source(file))) {
                        play(PlayRequest(source: source(file), fileName: file.name, collectionTitle: torrent.info.title))
                    }
                }
            } header: {
                HStack {
                    Text(files.count == 1 ? "1 file" : "\(files.count) files").textCase(nil)
                    Spacer()
                    Toggle("Show all files", isOn: $showAllFiles)
                        .toggleStyle(.checkbox)
                        .textCase(nil)
                }
            }
        }
        .navigationTitle(torrent.info.title)
        // `list` omits file stats for stored torrents; activating loads them from peers.
        .task { await model.loadDetails(for: torrent.hash) }
    }

    private func source(_ file: TorrentFile) -> MediaSource {
        .torrent(hash: torrent.hash, fileIndex: file.id)
    }
}

private struct FileRow: View {
    let file: TorrentFile
    let progress: PlaybackProgress?
    let play: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: file.isVideo ? "film" : "doc")
                .foregroundStyle(.secondary)
                .frame(width: 20)
            VStack(alignment: .leading, spacing: 3) {
                if let episode = Torrent.episodeLabel(file.name) {
                    Text(episode).font(.headline)
                }
                Text(file.name).lineLimit(1).truncationMode(.middle)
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
                    ProgressView(value: progress.fraction).controlSize(.mini)
                }
            }
            Spacer()
            if file.isVideo {
                Button(progress == nil ? "Play" : "Resume", action: play)
            }
        }
        .padding(.vertical, 3)
        .contentShape(Rectangle())
        .onTapGesture(count: 2) { if file.isVideo { play() } }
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
                                       description: Text("Videos you stop partway through show up here."))
            } else {
                List(model.continueWatching) { item in
                    let info = model.titleInfo(for: item)
                    HStack(spacing: 12) {
                        PosterImage(url: info?.posterURL, cornerRadius: 4).frame(width: 44)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(info?.title ?? item.collectionTitle ?? item.title).font(.headline).lineLimit(1)
                            Text([Torrent.episodeLabel(item.title), item.title].compactMap { $0 }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                            ProgressView(value: item.fraction).controlSize(.mini)
                            Text("\(formatTime(item.position)) of \(formatTime(item.duration)) · \(item.deviceName) · \(item.updatedAt.formatted(.relative(presentation: .named)))")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("Resume") {
                            play(PlayRequest(source: item.source, fileName: item.title, collectionTitle: item.collectionTitle))
                        }
                    }
                    .padding(.vertical, 3)
                    .contextMenu {
                        Button("Remove from Continue Watching") { Task { await model.forget(item) } }
                    }
                }
            }
        }
        .navigationTitle("Continue Watching")
        .navigationSubtitle(model.syncConfig == nil ? "" : model.syncState.description)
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
