import AppKit
import AVFoundation
import AVKit
import PlayerCore
import PlayerShared
import RemuxEngine
import SwiftUI

// MARK: - Views

struct PlayerWindow: View {
    @Environment(AppModel.self) private var model
    let request: PlayRequest

    @State private var controller: PlayerController?

    /// What's playing now: the request, or the episode the player moved on to.
    private var current: PlayRequest { controller?.request ?? request }

    var body: some View {
        ZStack {
            Color.black
            if let controller {
                PlayerContent(controller: controller)
            }
        }
        .navigationTitle(model.playerTitle(for: current).title)
        .navigationSubtitle(model.playerTitle(for: current).subtitle ?? "")
        .onAppear {
            if controller == nil { controller = PlayerController(request: request, model: model) }
        }
        .task(id: controller.map(ObjectIdentifier.init)) { await controller?.start() }
        .onChange(of: controller?.nextRequest) { _, next in
            // Next episode: same window, new player session.
            guard let next else { return }
            controller?.stop()
            controller = PlayerController(request: next, model: model)
        }
        .onDisappear { controller?.stop() }
        .focusedSceneValue(\.player, controller)
    }
}

private struct PlayerContent: View {
    let controller: PlayerController

    private var isFailed: Bool {
        if case .failed = controller.phase { true } else { false }
    }

    var body: some View {
        ZStack {
            AVPlayerViewRepresentable(controller: controller)
                // Hide the empty transport bar behind the error message.
                .opacity(isFailed ? 0 : 1)

            switch controller.phase {
            case .connecting:
                VStack(spacing: 10) {
                    LoadingBar(fraction: controller.loadFraction).frame(width: 260)
                    Text(controller.engineStatus ?? "Opening stream…").font(.headline)
                    if let status = controller.serverStatus, !status.isEmpty {
                        Text(status).font(.callout).foregroundStyle(.secondary)
                    }
                }
                .padding(24)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
            case let .failed(message):
                FailureView(message: message, streamURL: controller.streamURL)
            case .playing:
                EmptyView()
            }
        }
        .overlay(alignment: .topLeading) {
            if controller.showMediaInfo, let info = controller.mediaInfo {
                MediaInfoBadge(info: info)
                    .padding(16)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut, value: controller.showMediaInfo)
        .overlay(alignment: .bottomTrailing) {
            NextEpisodeCard(controller: controller)
                .padding(.trailing, 20)
                .padding(.bottom, 80)
        }
        .animation(.easeInOut, value: controller.nextPrompt == nil)
        .overlay(alignment: .topTrailing) {
            if controller.isPaused, controller.phase == .playing {
                HStack(spacing: 8) {
                    TrackMenuButton(controller: controller)
                    FullScreenButton()
                }
                    .padding(16)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut, value: controller.isPaused)
        .overlay(alignment: .top) {
            if let notice = controller.resumeNotice {
                HStack(spacing: 12) {
                    Text(notice)
                    Button("Start Over") { controller.startOver() }
                    Button { controller.dismissResumeNotice() } label: { Image(systemName: "xmark") }
                        .buttonStyle(.borderless)
                }
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .padding(.top, 12)
                .task {
                    try? await Task.sleep(for: .seconds(8))
                    controller.dismissResumeNotice()
                }
            }
        }
    }
}

/// The window's full screen rather than the player view's own, which would leave the buttons and cards
/// drawn over the video behind.
private struct FullScreenButton: View {
    var body: some View {
        Button { NSApp.keyWindow?.toggleFullScreen(nil) } label: {
            Image(systemName: "arrow.up.left.and.arrow.down.right")
                .padding(.horizontal, 10).padding(.vertical, 7)
                .background(.regularMaterial, in: Capsule())
        }
        .buttonStyle(.plain)
        .help("Full Screen (or double-click the video)")
        .environment(\.colorScheme, .dark)
    }
}

private struct FailureView: View {
    let message: String
    let streamURL: URL?

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: "exclamationmark.triangle").font(.system(size: 34))
            Text(message).multilineTextAlignment(.center).frame(maxWidth: 480)
            if let streamURL {
                HStack {
                    ForEach(ExternalPlayer.installed, id: \.bundleID) { app in
                        Button("Open in \(app.name)") { app.open(streamURL) }
                    }
                    Button("Copy Stream URL") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(streamURL.absoluteString, forType: .string)
                    }
                }
            }
        }
        .padding(28)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
    }
}

/// Fallback when neither engine can play a file: hand the stream to a player that can.
struct ExternalPlayer {
    let name: String
    let bundleID: String

    static let known = [
        ExternalPlayer(name: "IINA", bundleID: "com.colliderli.iina"),
        ExternalPlayer(name: "VLC", bundleID: "org.videolan.vlc"),
        ExternalPlayer(name: "Infuse", bundleID: "com.firecore.infuse"),
    ]

    @MainActor static var installed: [ExternalPlayer] {
        known.filter { NSWorkspace.shared.urlForApplication(withBundleIdentifier: $0.bundleID) != nil }
    }

    @MainActor func open(_ url: URL) {
        guard let appURL = NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundleID) else { return }
        NSWorkspace.shared.open([url], withApplicationAt: appURL, configuration: NSWorkspace.OpenConfiguration())
    }
}

/// AVKit's native view: system controls, full screen, PiP, and HDR/EDR output on capable displays.
struct AVPlayerViewRepresentable: NSViewRepresentable {
    let controller: PlayerController
    private var player: AVPlayer { controller.player }

    func makeNSView(context: Context) -> AVPlayerView {
        let view = AVPlayerView()
        view.player = player
        view.controlsStyle = .floating
        // Full screen is the window's: see FullScreenButton.
        view.showsFullScreenToggleButton = false
        let doubleClick = NSClickGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.toggleFullScreen(_:)))
        doubleClick.numberOfClicksRequired = 2
        doubleClick.delaysPrimaryMouseButtonEvents = false
        doubleClick.delegate = context.coordinator
        view.addGestureRecognizer(doubleClick)
        context.coordinator.controller = controller
        context.coordinator.takeArrowKeys(of: view)
        view.allowsPictureInPicturePlayback = true
        // In the player view's own overlay, so picture subtitles stay with the video in full screen.
        if let overlay = view.contentOverlayView {
            let host = NSHostingView(rootView: BitmapSubtitleOverlay(controller: controller))
            host.sizingOptions = []
            host.frame = overlay.bounds
            host.autoresizingMask = [.width, .height]
            overlay.addSubview(host)
        }
        return view
    }

    func updateNSView(_ view: AVPlayerView, context: Context) {
        if view.player !== player { view.player = player }
        context.coordinator.controller = controller
    }

    static func dismantleNSView(_ view: AVPlayerView, coordinator: Coordinator) {
        coordinator.releaseKeys()
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    @MainActor final class Coordinator: NSObject, NSGestureRecognizerDelegate {
        weak var controller: PlayerController?
        private var keys: Any?

        /// Left and right skip ten seconds; the player view would step a single frame.
        func takeArrowKeys(of view: NSView) {
            keys = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self, weak view] event in
                // 123 and 124 are the left and right arrows.
                guard let self, let window = view?.window, event.window === window,
                      event.keyCode == 123 || event.keyCode == 124,
                      event.modifierFlags.isDisjoint(with: [.command, .option, .control, .shift]) else { return event }
                controller?.skip(by: event.keyCode == 123 ? -10 : 10)
                return nil
            }
        }

        func releaseKeys() {
            if let keys { NSEvent.removeMonitor(keys) }
            keys = nil
        }

        @objc func toggleFullScreen(_ recognizer: NSGestureRecognizer) {
            recognizer.view?.window?.toggleFullScreen(nil)
        }

        /// Double-clicking the playback controls isn't double-clicking the video.
        func gestureRecognizer(_ recognizer: NSGestureRecognizer, shouldAttemptToRecognizeWith event: NSEvent) -> Bool {
            guard let player = recognizer.view, let parent = player.superview else { return true }
            var view = player.hitTest(parent.convert(event.locationInWindow, from: nil))
            while let current = view, current !== player {
                if current is NSControl || current is NSVisualEffectView { return false }
                view = current.superview
            }
            return true
        }
    }
}
