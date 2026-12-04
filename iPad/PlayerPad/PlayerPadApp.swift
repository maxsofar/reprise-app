import AVFoundation
import PlayerShared
import SwiftUI

@main
struct PlayerPadApp: App {
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // Video apps play through the silent switch, and PiP needs the playback category.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
    }

    var body: some Scene {
        WindowGroup {
            LibraryView()
                .environment(model)
                .onChange(of: scenePhase) { _, phase in
                    // Catch up with what other devices did while the iPad was in the background.
                    if phase == .active { Task { await model.syncNow() } }
                }
        }
    }
}
