import AVKit
import PlayerCore
import PlayerShared
import SwiftUI

/// Full-screen playback: AVKit's own controls (scrubbing, audio and subtitle menus, PiP, AirPlay)
/// with HDR10 / Dolby Vision output on capable screens.
struct PlayerScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let request: PlayRequest

    @State private var controller: PlayerController?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let controller {
                PlayerContent(controller: controller, close: close)
            }
        }
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .onAppear {
            if controller == nil { controller = PlayerController(request: request, model: model) }
        }
        .task(id: controller.map(ObjectIdentifier.init)) { await controller?.start() }
        .onChange(of: controller?.nextRequest) { _, next in
            // Next episode: same screen, new player session.
            guard let next else { return }
            controller?.stop()
            controller = PlayerController(request: next, model: model)
        }
        .onDisappear { controller?.stop() }
        // iPadOS may end the app while it's in the background without warning.
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { controller?.saveNow() }
        }
    }

    private func close() {
        controller?.stop()
        dismiss()
    }
}

private struct PlayerContent: View {
    @Environment(AppModel.self) private var model
    let controller: PlayerController
    let close: () -> Void

    private var isFailed: Bool {
        if case .failed = controller.phase { true } else { false }
    }

    var body: some View {
        ZStack {
            PlayerViewController(controller: controller, title: model.playerTitle(for: controller.request).title,
                                 subtitle: model.playerTitle(for: controller.request).subtitle,
                                 isPlaying: controller.phase == .playing)
                .ignoresSafeArea()
                .opacity(isFailed ? 0 : 1)

            switch controller.phase {
            case .connecting:
                VStack(spacing: 12) {
                    LoadingBar(fraction: controller.loadFraction).frame(width: 260)
                    Text(controller.engineStatus ?? "Opening stream…").font(.headline)
                    if let status = controller.serverStatus, !status.isEmpty {
                        Text(status).font(.callout).foregroundStyle(.secondary)
                    }
                    Button("Cancel", action: close).padding(.top, 4)
                }
                .padding(28)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 18))
            case let .failed(message):
                FailureView(message: message, streamURL: controller.streamURL, close: close)
            case .playing:
                EmptyView()
            }
        }
        .environment(\.colorScheme, .dark)
        .overlay(alignment: .topLeading) {
            if controller.showMediaInfo, let info = controller.mediaInfo {
                MediaInfoBadge(info: info)
                    .padding(.top, 70)
                    .padding(.leading, 24)
                    .transition(.opacity)
                    .allowsHitTesting(false)
            }
        }
        .animation(.easeInOut, value: controller.showMediaInfo)
        .overlay(alignment: .bottomTrailing) {
            NextEpisodeCard(controller: controller)
                .padding(.trailing, 28)
                .padding(.bottom, 110)
        }
        .animation(.easeInOut, value: controller.nextPrompt == nil)
        .overlay(alignment: .topTrailing) {
            // AVKit's menu shows only languages; this one names every dub. Pause to reach it.
            if controller.isPaused, controller.phase == .playing {
                TrackMenuButton(controller: controller)
                    .padding(.top, 76)
                    .padding(.trailing, 24)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut, value: controller.isPaused)
        .overlay(alignment: .bottom) {
            if let notice = controller.resumeNotice {
                HStack(spacing: 14) {
                    Text(notice)
                    Button("Start Over") { controller.startOver() }
                    Button { controller.dismissResumeNotice() } label: { Image(systemName: "xmark") }
                }
                .padding(.horizontal, 18).padding(.vertical, 10)
                .background(.regularMaterial, in: Capsule())
                .padding(.bottom, 120)
                .environment(\.colorScheme, .dark)
                .task {
                    try? await Task.sleep(for: .seconds(8))
                    controller.dismissResumeNotice()
                }
            }
        }
    }
}

private struct FailureView: View {
    let message: String
    let streamURL: URL?
    let close: () -> Void
    @State private var copied = false

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "exclamationmark.triangle").font(.system(size: 38))
            Text(message).multilineTextAlignment(.center).frame(maxWidth: 520)
            HStack(spacing: 12) {
                if let streamURL {
                    if let infuse = URL(string: "infuse://x-callback-url/play?url=\(streamURL.absoluteString.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "")") {
                        Button("Open in Infuse") { UIApplication.shared.open(infuse) }
                    }
                    Button(copied ? "Copied" : "Copy Stream URL") {
                        UIPasteboard.general.string = streamURL.absoluteString
                        copied = true
                    }
                }
                Button("Close", action: close).buttonStyle(.borderedProminent)
            }
            .buttonStyle(.bordered)
        }
        .padding(32)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 18))
    }
}

/// AVPlayerViewController embedded full screen, with the system transport controls.
private struct PlayerViewController: UIViewControllerRepresentable {
    let controller: PlayerController
    private var player: AVPlayer { controller.player }
    let title: String
    let subtitle: String?
    /// Changes when the item becomes ready, so its metadata gets set.
    let isPlaying: Bool

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let vc = AVPlayerViewController()
        vc.player = player
        vc.allowsPictureInPicturePlayback = true
        vc.canStartPictureInPictureAutomaticallyFromInline = true
        vc.updatesNowPlayingInfoCenter = true
        vc.delegate = context.coordinator
        // In the player's own overlay, so picture subtitles sit between the video and the controls.
        if let overlay = vc.contentOverlayView {
            let host = UIHostingController(rootView: BitmapSubtitleOverlay(controller: controller).ignoresSafeArea())
            host.view.backgroundColor = .clear
            host.view.isUserInteractionEnabled = false
            host.view.frame = overlay.bounds
            host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            overlay.addSubview(host.view)
            context.coordinator.overlay = host
        }
        return vc
    }

    func updateUIViewController(_ vc: AVPlayerViewController, context: Context) {
        if vc.player !== player { vc.player = player }
        // Title and episode show in the controls' info panel and on the lock screen.
        if let item = player.currentItem, item.externalMetadata.isEmpty {
            item.externalMetadata = metadata
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    private var metadata: [AVMetadataItem] {
        var items = [Self.item(.commonIdentifierTitle, title)]
        if let subtitle { items.append(Self.item(.iTunesMetadataTrackSubTitle, subtitle)) }
        return items
    }

    private static func item(_ id: AVMetadataIdentifier, _ value: String) -> AVMetadataItem {
        let item = AVMutableMetadataItem()
        item.identifier = id
        item.value = value as NSString
        item.extendedLanguageTag = "und"
        return item
    }

    final class Coordinator: NSObject, AVPlayerViewControllerDelegate {
        var overlay: UIViewController?
        // Keep the player screen up while PiP runs, so playback can come back to it.
        nonisolated func playerViewControllerShouldAutomaticallyDismissAtPictureInPictureStart(_ playerViewController: AVPlayerViewController) -> Bool {
            false
        }
    }
}
