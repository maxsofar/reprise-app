import AppKit
import PlayerShared
import SwiftUI

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        // Needed when launched as a bare executable (`swift run`) rather than from the .app bundle.
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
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
        WindowGroup("Player", id: "library") {
            LibraryView()
                .environment(model)
                .frame(minWidth: 820, minHeight: 500)
        }
        .commands {
            CommandGroup(after: .newItem) {
                OpenURLCommand()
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
}
