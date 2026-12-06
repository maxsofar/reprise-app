import AppKit
import PlayerShared
import SwiftUI

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        // Needed when launched as a bare executable (`swift run`) rather than from the .app bundle.
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    /// Files opened with Player from Finder ("Open With", or dropped on its Dock icon).
    func application(_ application: NSApplication, open urls: [URL]) {
        OpenFiles.request(urls.filter(\.isFileURL))
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        // Catch up with what other devices did while this Mac was asleep or in the background.
        Task { await AppModel.shared.syncNow() }
    }
}

@main
struct PlayerMacApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var model = AppModel.shared

    var body: some Scene {
        WindowGroup("Reprise", id: "library") {
            LibraryView()
                .environment(model)
                .frame(minWidth: 820, minHeight: 500)
        }
        .commands {
            SidebarCommands()
            CommandGroup(after: .sidebar) {
                Button("Refresh Library") { Task { await AppModel.shared.refresh() } }
                    .keyboardShortcut("r", modifiers: [.command])
            }
            CommandGroup(after: .newItem) {
                OpenFileCommand()
                OpenURLCommand()
            }
            CommandMenu("Tracks") {
                TrackCommands()
            }
        }

        WindowGroup("Now Playing", id: "player", for: PlayRequest.self) { $request in
            if let request {
                PlayerWindow(request: request)
                    .environment(model)
            }
        }
        .defaultSize(width: 1280, height: 720)
        .windowToolbarStyle(.unifiedCompact)

        Settings {
            SettingsView()
                .environment(model)
        }
    }
}

/// Audio and subtitle tracks of the focused player window, by full name.
private struct TrackCommands: View {
    @FocusedValue(\.player) private var player

    var body: some View {
        if let player, !player.audioTracks.isEmpty || !player.subtitleTracks.isEmpty {
            TrackMenuContent(controller: player)
        } else {
            Text("No video playing")
        }
    }
}

private struct OpenFileCommand: View {
    var body: some View {
        Button("Open…") {
            NotificationCenter.default.post(name: .showOpenFile, object: nil)
        }
        .keyboardShortcut("o", modifiers: [.command])
    }
}

/// Files Finder asked us to open, held until the library window is there to open them (the app
/// may be launching because of them).
@MainActor enum OpenFiles {
    static var pending: [URL] = []

    static func request(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        pending += urls
        NotificationCenter.default.post(name: .openFiles, object: nil)
    }

    static func take() -> [URL] {
        defer { pending = [] }
        return pending
    }
}

private struct OpenURLCommand: View {
    var body: some View {
        Button("Open Stream URL…") {
            NotificationCenter.default.post(name: .showOpenURL, object: nil)
        }
        .keyboardShortcut("u", modifiers: [.command])
    }
}

extension Notification.Name {
    static let showOpenURL = Notification.Name("Player.showOpenURL")
    static let showOpenFile = Notification.Name("Player.showOpenFile")
    static let openFiles = Notification.Name("Player.openFiles")
}
