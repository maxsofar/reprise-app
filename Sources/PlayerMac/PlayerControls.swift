import AppKit
import AVFoundation
import AVKit
import PlayerShared
import SwiftUI

/// The playing position and state, as the controls show them.
@MainActor @Observable
final class PlaybackClock {
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var isPlaying = false
    var volume: Float { didSet { player.volume = volume } }
    var rate: Float = 1

    @ObservationIgnored private let player: AVPlayer
    @ObservationIgnored nonisolated(unsafe) private var timeObserver: Any?
    @ObservationIgnored private var statusObserver: NSKeyValueObservation?

    init(player: AVPlayer) {
        self.player = player
        volume = player.volume
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.25, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        }
        statusObserver = player.observe(\.timeControlStatus, options: [.initial, .new]) { [weak self] _, _ in
            Task { @MainActor in self?.refresh() }
        }
    }

    deinit {
        if let timeObserver { player.removeTimeObserver(timeObserver) }
    }

    private func refresh() {
        let t = player.currentTime().seconds
        if t.isFinite { position = t }
        let d = player.currentItem?.duration.seconds ?? 0
        duration = d.isFinite ? d : 0
        isPlaying = player.timeControlStatus != .paused
    }

    func togglePlay() {
        if player.timeControlStatus == .paused {
            player.defaultRate = rate
            player.play()
        } else {
            player.pause()
        }
    }

    func skip(_ seconds: Double) {
        let target = max(0, position + seconds)
        seek(to: duration > 0 ? min(target, duration) : target)
    }

    func seek(to seconds: Double) {
        position = seconds
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600))
    }

    func setRate(_ r: Float) {
        rate = r
        player.defaultRate = r
        if isPlaying { player.rate = r }
    }
}

/// The player's controls, as on the iPad: glass pills at the corners, play and skip in the middle,
/// the title and the scrubber along the bottom. They fade out while playing and come back when the pointer moves.
struct MacControls: View {
    let controller: PlayerController
    @State private var clock: PlaybackClock
    @State private var visible = true
    @State private var hideTask: Task<Void, Never>?
    @State private var scrubbing = false
    @State private var scrubValue: Double = 0
    @FocusState private var focused: Bool

    init(controller: PlayerController) {
        self.controller = controller
        _clock = State(initialValue: PlaybackClock(player: controller.player))
    }

    private var shown: Bool { visible || !clock.isPlaying }
    private var hasTracks: Bool { controller.audioTracks.count > 1 || !controller.subtitleTracks.isEmpty }

    var body: some View {
        ZStack {
            // The picture: a click plays or pauses, two enter or leave full screen.
            Color.clear
                .contentShape(Rectangle())
                .onTapGesture(count: 2) { NSApp.keyWindow?.toggleFullScreen(nil) }
                .onTapGesture { clock.togglePlay() }

            // A little dark behind the controls, so they read over a bright picture.
            ZStack {
                Color.black.opacity(0.22)
                LinearGradient(colors: [.black.opacity(0.5), .clear], startPoint: .top, endPoint: .init(x: 0.5, y: 0.3))
                LinearGradient(colors: [.clear, .black.opacity(0.6)], startPoint: .init(x: 0.5, y: 0.6), endPoint: .bottom)
            }
            .allowsHitTesting(false)
            .opacity(shown ? 1 : 0)
            .animation(.easeInOut(duration: 0.25), value: shown)

            VStack(spacing: 0) {
                HStack(alignment: .top) {
                    topLeading
                    Spacer()
                    volume
                }
                Spacer()
                center
                Spacer()
                bottom
            }
            .padding(20)
            .opacity(shown ? 1 : 0)
            .allowsHitTesting(shown)
            .animation(.easeInOut(duration: 0.25), value: shown)
        }
        .environment(\.colorScheme, .dark)
        .focusable()
        .focused($focused)
        .focusEffectDisabled()
        .onAppear { focused = true; poke() }
        .onContinuousHover { phase in if case .active = phase { poke() } }
        .onChange(of: clock.isPlaying) { _, _ in poke() }
        .onKeyPress(.space) { clock.togglePlay(); poke(); return .handled }
        .onKeyPress(.leftArrow) { clock.skip(-10); poke(); return .handled }
        .onKeyPress(.rightArrow) { clock.skip(10); poke(); return .handled }
        .onKeyPress(.upArrow) { clock.volume = min(1, clock.volume + 0.1); poke(); return .handled }
        .onKeyPress(.downArrow) { clock.volume = max(0, clock.volume - 0.1); poke(); return .handled }
        .onKeyPress("f") { NSApp.keyWindow?.toggleFullScreen(nil); return .handled }
    }

    /// Shows the controls and hides them again a few seconds after the pointer stops.
    private func poke() {
        visible = true
        hideTask?.cancel()
        guard clock.isPlaying else { return }
        hideTask = Task {
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled, !scrubbing else { return }
            visible = false
            NSCursor.setHiddenUntilMouseMoves(true)
        }
    }

    private var topLeading: some View {
        HStack(spacing: 14) {
            Button { PiPPanel.shared.enter(player: controller.player, from: NSApp.keyWindow) } label: {
                Image(systemName: "pip.enter").font(.system(size: 13, weight: .medium))
            }
            .buttonStyle(.plain)
            .help("Picture in Picture")
            AirPlayButton().frame(width: 18, height: 18)
            Button { NSApp.keyWindow?.toggleFullScreen(nil) } label: {
                Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: 12, weight: .medium))
            }
            .buttonStyle(.plain)
            .help("Full Screen")
        }
        .padding(.horizontal, 14).frame(height: 34)
        .glassPill(Capsule())
    }

    private var volume: some View {
        HStack(spacing: 10) {
            Slider(value: Binding(get: { Double(clock.volume) }, set: { clock.volume = Float($0) }), in: 0...1)
                .tint(.white)
                .frame(width: 110).controlSize(.small)
            Image(systemName: clock.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                .font(.system(size: 12)).frame(width: 18)
        }
        .padding(.horizontal, 14).frame(height: 34)
        .glassPill(Capsule())
    }

    private var center: some View {
        HStack(spacing: 40) {
            roundButton("gobackward.10", size: 60, icon: 22) { clock.skip(-10) }
            roundButton(clock.isPlaying ? "pause.fill" : "play.fill", size: 88, icon: 32) { clock.togglePlay() }
            roundButton("goforward.10", size: 60, icon: 22) { clock.skip(10) }
        }
    }

    private func roundButton(_ name: String, size: CGFloat, icon: CGFloat = 30, action: @escaping () -> Void) -> some View {
        Button { action(); poke() } label: {
            Image(systemName: name).font(.system(size: icon, weight: .semibold))
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .glassPill(Circle())
    }

    private var bottom: some View {
        VStack(spacing: 14) {
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 2) {
                    if let collection = controller.request.collectionTitle, !collection.isEmpty {
                        Text(collection).font(.system(size: 12, weight: .semibold)).foregroundStyle(.white.opacity(0.85))
                    }
                    Text(controller.request.fileName).font(.system(size: 20, weight: .bold)).lineLimit(1)
                }
                Spacer()
                do {
                    HStack(spacing: 20) {
                        if !controller.subtitleTracks.isEmpty {
                            Menu { subtitleMenu } label: { Image(systemName: "captions.bubble") }
                        }
                        if controller.audioTracks.count > 1 {
                            Menu { audioMenu } label: { Image(systemName: "waveform") }
                        }
                        Menu { speedMenu } label: { Image(systemName: "gauge.with.dots.needle.67percent") }
                    }
                    .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden)
                    .font(.system(size: 13, weight: .medium))
                    .padding(.horizontal, 14).frame(height: 34)
                    .glassPill(Capsule())
                    .fixedSize()
                }
            }
            scrubber
        }
    }

    private var scrubber: some View {
        let shownPosition = scrubbing ? scrubValue : clock.position
        return HStack(spacing: 12) {
            Text(formatTime(shownPosition)).font(.system(size: 11, weight: .semibold).monospacedDigit())
                .foregroundStyle(.white.opacity(0.7)).frame(minWidth: 44, alignment: .leading)
            Slider(value: Binding(get: { min(shownPosition, max(clock.duration, 1)) }, set: { scrubValue = $0 }),
                   in: 0...max(clock.duration, 1)) { editing in
                if editing { scrubValue = clock.position; scrubbing = true }
                else { clock.seek(to: scrubValue); scrubbing = false; poke() }
            }
            .tint(.white)
            .disabled(clock.duration <= 0)
            Text("-" + formatTime(max(0, clock.duration - shownPosition)))
                .font(.system(size: 11, weight: .semibold).monospacedDigit())
                .foregroundStyle(.white.opacity(0.7)).frame(minWidth: 44, alignment: .trailing)
        }
        .padding(.horizontal, 16).frame(height: 34).controlSize(.small)
        .glassPill(Capsule())
    }

    @ViewBuilder private var subtitleMenu: some View {
        Toggle("Off", isOn: Binding(get: { controller.selectedSubtitle == nil },
                                    set: { if $0 { controller.chooseSubtitle(nil) } }))
        ForEach(controller.subtitleTracks) { track in
            Toggle(track.name, isOn: Binding(get: { controller.selectedSubtitle == track.id },
                                             set: { if $0 { controller.chooseSubtitle(track.id) } }))
        }
    }

    @ViewBuilder private var audioMenu: some View {
        ForEach(controller.audioTracks) { track in
            Toggle(track.name, isOn: Binding(get: { controller.selectedAudio == track.id },
                                             set: { if $0 { controller.chooseAudio(track.id) } }))
        }
    }

    @ViewBuilder private var speedMenu: some View {
        ForEach([0.5, 0.75, 1.0, 1.25, 1.5, 2.0] as [Float], id: \.self) { r in
            Toggle(r == 1 ? "Normal" : "\(r.formatted())×", isOn: Binding(get: { clock.rate == r }, set: { if $0 { clock.setRate(r) } }))
        }
    }
}

private extension View {
    /// Liquid Glass where the system has it, frosted material before that.
    @ViewBuilder func glassPill<S: InsettableShape>(_ shape: S) -> some View {
        if #available(macOS 26, *) {
            glassEffect(.clear.interactive(), in: shape)
        } else {
            background(.ultraThinMaterial, in: shape).overlay(shape.strokeBorder(.white.opacity(0.1)))
        }
    }
}

/// The system's AirPlay button.
struct AirPlayButton: NSViewRepresentable {
    func makeNSView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.isRoutePickerButtonBordered = false
        view.setRoutePickerButtonColor(.white, for: .normal)
        return view
    }

    func updateNSView(_ view: AVRoutePickerView, context: Context) {}
}

/// Picture in picture: the video in a small window that floats over everything while the player's window waits in the Dock.
/// (The system's own picture in picture is only offered by AVKit's built-in controls, which these replace.)
@MainActor
final class PiPPanel {
    static let shared = PiPPanel()
    private var panel: NSPanel?
    private weak var host: NSWindow?
    private var closeObserver: NSObjectProtocol?

    func enter(player: AVPlayer, from window: NSWindow?) {
        guard panel == nil else { return }
        host = window
        let size = player.currentItem?.presentationSize ?? .zero
        let aspect = size.width > 0 && size.height > 0 ? size : CGSize(width: 16, height: 9)
        let width: CGFloat = 480
        let frame = NSRect(x: 0, y: 0, width: width, height: (width * aspect.height / aspect.width).rounded())
        let p = PiPWindow(contentRect: frame, styleMask: [.borderless, .resizable, .nonactivatingPanel], backing: .buffered, defer: false)
        p.isFloatingPanel = true
        p.level = .floating
        p.hidesOnDeactivate = false
        p.hasShadow = true
        p.isMovableByWindowBackground = true
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        p.contentAspectRatio = aspect
        p.minSize = NSSize(width: 240, height: 135)
        let view = NSHostingView(rootView: PiPContent(player: player, restore: { [weak self] in self?.restore() },
                                                      close: { [weak self] in player.pause(); self?.restore() }))
        view.wantsLayer = true
        view.layer?.cornerRadius = 12
        view.layer?.masksToBounds = true
        p.contentView = view
        if let screen = (window?.screen ?? NSScreen.main)?.visibleFrame {
            p.setFrameOrigin(NSPoint(x: screen.maxX - frame.width - 24, y: screen.minY + 24))
        }
        p.orderFrontRegardless()
        panel = p
        closeObserver = NotificationCenter.default.addObserver(forName: NSWindow.willCloseNotification, object: window, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.dismiss() }
        }
        window?.miniaturize(nil)
    }

    /// Back to the player's window.
    func restore() {
        let window = host
        dismiss()
        window?.deminiaturize(nil)
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func dismiss() {
        if let closeObserver { NotificationCenter.default.removeObserver(closeObserver) }
        closeObserver = nil
        panel?.orderOut(nil)
        panel = nil
    }
}

private final class PiPWindow: NSPanel {
    override var canBecomeKey: Bool { true }
}

private struct PiPContent: View {
    let player: AVPlayer
    let restore: () -> Void
    let close: () -> Void
    @State private var hovering = false
    @State private var playing = true

    var body: some View {
        ZStack {
            AVPlayerViewRepresentable(player: player)
            if hovering {
                LinearGradient(colors: [.black.opacity(0.5), .clear, .black.opacity(0.5)], startPoint: .top, endPoint: .bottom)
                    .allowsHitTesting(false)
                VStack {
                    HStack {
                        button("xmark", close)
                        Spacer()
                        button("arrow.up.left.and.arrow.down.right", restore)
                    }
                    Spacer()
                    button(playing ? "pause.fill" : "play.fill", size: 22) {
                        if player.timeControlStatus == .paused { player.play() } else { player.pause() }
                    }
                    Spacer()
                }
                .padding(10)
            }
        }
        .onHover { hovering = $0 }
        .animation(.easeInOut(duration: 0.15), value: hovering)
        .onReceive(player.publisher(for: \.timeControlStatus)) { playing = $0 != .paused }
        .environment(\.colorScheme, .dark)
    }

    private func button(_ name: String, size: CGFloat = 13, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: name).font(.system(size: size, weight: .semibold)).foregroundStyle(.white)
                .frame(width: size + 18, height: size + 18).background(.black.opacity(0.45), in: Circle())
        }
        .buttonStyle(.plain)
    }
}
