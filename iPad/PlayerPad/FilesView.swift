import PlayerCore
import PlayerShared
import SwiftUI

/// Folders picked in the Files app (on this iPad, a USB drive, a network share) and the videos in them.
struct FilesView: View {
    @Binding var folders: [URL]
    let addFolder: () -> Void
    let openFile: () -> Void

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
                            Label(folder.lastPathComponent, systemImage: "folder")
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
                                Label(folder.lastPathComponent, systemImage: "folder")
                            }
                        }
                        ForEach(contents.videos, id: \.absoluteString) { video in
                            Button { play(.file(video)) } label: { VideoRow(url: video, progress: progress(of: video)) }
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
        contents = await Task.detached { LocalFiles.contents(of: folder) }.value
    }

    private func progress(of video: URL) -> PlaybackProgress? {
        let key = MediaSource.url(LocalAccess.address(of: video)).key
        return model.progressRecords.first { $0.key == key && !$0.deleted }
    }
}

private struct VideoRow: View {
    let url: URL
    let progress: PlaybackProgress?

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "film").foregroundStyle(.secondary).frame(width: 24)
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
