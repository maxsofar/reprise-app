import PlayerCore
import PlayerShared
import SwiftUI

/// Folders picked in the Files app (on this iPad, a USB drive, a network share) and the videos in them.
struct FilesView: View {
    @Binding var folders: [URL]
    let addFolder: () -> Void
    let openFile: () -> Void
    @State private var guesses: [URL: NameGuess] = [:]

    /// Rows lead with a picture once TMDB knows any of them.
    private var wide: Bool { guesses.values.contains { FileArtStore.shared.title(for: $0) != nil } }

    var body: some View {
        Group {
            if folders.isEmpty {
                ContentUnavailableView {
                    Label("No Folders", systemImage: "folder")
                } description: {
                    Text("Add a folder from this iPad, a USB drive or a server connected in the Files app, and its videos show up here.")
                } actions: {
                    Button("Add Folder…", action: addFolder).buttonStyle(.borderedProminent)
                    Button("Open a File…", action: openFile)
                }
            } else {
                List {
                    ForEach(folders, id: \.absoluteString) { folder in
                        NavigationLink(value: FolderRoute(url: folder)) {
                            FolderRow(url: folder, guess: guesses[folder], wide: wide)
                        }
                        .contextMenu {
                            Button("Remove", systemImage: "minus.circle", role: .destructive) { forget(folder) }
                        }
                        .swipeActions {
                            Button("Remove", role: .destructive) { forget(folder) }
                        }
                    }
                }
            }
        }
        .navigationTitle("Files")
        .task(id: folders) {
            guesses = await Task.detached { [folders] in
                Dictionary(uniqueKeysWithValues: folders.compactMap { f in
                    LocalAccess.open(f).flatMap { FileArtStore.guess(for: $0, isFolder: true) }.map { (f, $0) }
                })
            }.value
            await loadArt(guesses)
        }
        .navigationDestination(for: FolderRoute.self) { FolderView(url: $0.url) }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button(action: addFolder) { Label("Add Folder", systemImage: "folder.badge.plus") }
            }
        }
    }

    private func forget(_ folder: URL) {
        LocalAccess.forgetFolder(folder)
        folders = LocalAccess.folders
    }
}

struct FolderRoute: Hashable {
    let url: URL
}

private struct FolderView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.play) private var play
    let url: URL
    @State private var contents: (folders: [URL], videos: [URL])?
    @State private var missing = false
    @State private var guesses: [URL: NameGuess] = [:]

    private var wide: Bool { guesses.values.contains { FileArtStore.shared.title(for: $0) != nil } }

    var body: some View {
        Group {
            if missing {
                ContentUnavailableView("Not Available", systemImage: "externaldrive.badge.xmark",
                                       description: Text("The drive or server may be disconnected. Connect it in the Files app, then try again."))
            } else if let contents {
                if contents.folders.isEmpty && contents.videos.isEmpty {
                    ContentUnavailableView("No Videos", systemImage: "film")
                } else {
                    List {
                        ForEach(contents.folders, id: \.absoluteString) { folder in
                            NavigationLink(value: FolderRoute(url: folder)) {
                                FolderRow(url: folder, guess: guesses[folder], wide: wide)
                            }
                        }
                        ForEach(contents.videos, id: \.absoluteString) { video in
                            Button { play(.file(video)) } label: {
                                VideoRow(url: video, progress: progress(of: video), guess: guesses[video], wide: wide)
                            }
                            .tint(.primary)
                        }
                    }
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle(url.lastPathComponent)
        .task(id: url) { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        // The URL is a picked folder, or a folder inside one: either way LocalAccess opens it.
        guard let folder = LocalAccess.open(url) else { missing = true; return }
        missing = false
        let found = await Task.detached { LocalFiles.contents(of: folder) }.value
        contents = found
        // What TMDB says each name is; rows get pictures as the answers come.
        guesses = await Task.detached {
            var out: [URL: NameGuess] = [:]
            for f in found.folders { out[f] = FileArtStore.guess(for: f, isFolder: true) }
            for v in found.videos { out[v] = FileArtStore.guess(for: v, isFolder: false) }
            return out
        }.value
        await loadArt(guesses)
    }

    private func progress(of video: URL) -> PlaybackProgress? {
        let key = MediaSource.url(LocalAccess.address(of: video)).key
        return model.progressRecords.first { $0.key == key && !$0.deleted }
    }
}

/// Looks up every name at once, each file's episode picture too (a name shared by many files is
/// asked about once).
@MainActor
private func loadArt(_ guesses: [URL: NameGuess]) async {
    let tasks = guesses.map { url, guess in
        let path = url.path
        return Task { await FileArtStore.shared.load(guess, path: path) }
    }
    for task in tasks { await task.value }
}

/// The row's picture: TMDB's artwork for the name, else the item's icon; plain icons until any
/// row in the list has artwork ([wide]).
private struct Thumbnail: View {
    let url: URL
    let guess: NameGuess?
    let wide: Bool
    let systemImage: String

    var body: some View {
        if wide {
            ZStack {
                if let art = FileArtStore.shared.artwork(for: guess, path: url.path) {
                    Artwork(art)
                } else {
                    Rectangle().fill(.quaternary)
                    Image(systemName: systemImage).font(.title3).foregroundStyle(.secondary)
                }
            }
            .frame(width: 112, height: 63)
            .clipShape(RoundedRectangle(cornerRadius: 8))
        } else {
            Image(systemName: systemImage).foregroundStyle(.tint).frame(width: 24)
        }
    }
}

private struct FolderRow: View {
    let url: URL
    let guess: NameGuess?
    let wide: Bool

    var body: some View {
        HStack(spacing: 12) {
            Thumbnail(url: url, guess: guess, wide: wide, systemImage: "folder")
            VStack(alignment: .leading, spacing: 4) {
                Text(url.lastPathComponent)
                // The title TMDB matched, when the folder's name doesn't already say it.
                if let t = FileArtStore.shared.title(for: guess) {
                    let name = [Self.norm(url.lastPathComponent).hasPrefix(Self.norm(t.title)) ? nil : t.title, t.year.map(String.init)]
                        .compactMap { $0 }.joined(separator: " · ")
                    if !name.isEmpty { Text(name).font(.caption).foregroundStyle(.secondary) }
                }
            }
        }
    }

    static func norm(_ s: String) -> String { String(s.lowercased().filter { $0.isLetter || $0.isNumber }) }
}

private struct VideoRow: View {
    let url: URL
    let progress: PlaybackProgress?
    var guess: NameGuess? = nil
    var wide = false

    var body: some View {
        HStack(spacing: 12) {
            if wide {
                Thumbnail(url: url, guess: guess, wide: true, systemImage: "film")
            } else {
                Image(systemName: "film").foregroundStyle(.secondary).frame(width: 24)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(url.deletingPathExtension().lastPathComponent).foregroundStyle(.primary)
                if let progress, progress.duration > 0 {
                    if progress.isFinished {
                        Text("Watched").font(.caption).foregroundStyle(.secondary)
                    } else {
                        HStack(spacing: 8) {
                            ProgressView(value: progress.fraction).frame(width: 80)
                            Text(Self.left(progress.duration - progress.position)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
    }

    static func left(_ seconds: Double) -> String {
        let minutes = Int(seconds / 60)
        return minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m left" : "\(max(minutes, 1))m left"
    }
}
