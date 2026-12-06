import AVFoundation
import PlayerShared
import SwiftUI

@main
struct PlayerPadApp: App {
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("onboardingDone") private var onboardingDone = false

    init() {
        // Video apps play through the silent switch, and PiP needs the playback category.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
    }

    var body: some Scene {
        WindowGroup {
            ZStack {
                LibraryView()
                if !onboardingDone {
                    OnboardingView().transition(.opacity)
                }
            }
            .environment(model)
            .task {
                // Someone who already set the app up before there was a tour doesn't need it.
                if model.isConfigured { onboardingDone = true }
            }
                .onChange(of: scenePhase) { _, phase in
                    // Catch up with what other devices did while the iPad was in the background.
                    if phase == .active { Task { await model.syncNow() } }
                }
        }
    }
}
