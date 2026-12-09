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
        HStack(spacing: 18) {
            AirPlayButton().frame(width: 22, height: 22)
            Button { NSApp.keyWindow?.toggleFullScreen(nil) } label: {
                Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: 15, weight: .medium))
            }
            .buttonStyle(.plain)
            .help("Full Screen")
        }
        .padding(.horizontal, 18).frame(height: 44)
        .glassPill(Capsule())
    }

    private var volume: some View {
        HStack(spacing: 10) {
            Slider(value: Binding(get: { Double(clock.volume) }, set: { clock.volume = Float($0) }), in: 0...1)
                .frame(width: 150)
            Image(systemName: clock.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                .font(.system(size: 15)).frame(width: 22)
        }
        .padding(.horizontal, 16).frame(height: 44)
        .glassPill(Capsule())
    }

    private var center: some View {
        HStack(spacing: 56) {
            roundButton("gobackward.10", size: 84) { clock.skip(-10) }
            roundButton(clock.isPlaying ? "pause.fill" : "play.fill", size: 126, icon: 46) { clock.togglePlay() }
            roundButton("goforward.10", size: 84) { clock.skip(10) }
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
                        Text(collection).font(.system(size: 15, weight: .semibold)).foregroundStyle(.white.opacity(0.85))
                    }
                    Text(controller.request.fileName).font(.system(size: 28, weight: .bold)).lineLimit(1)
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
                    .font(.system(size: 17, weight: .medium))
                    .padding(.horizontal, 18).frame(height: 44)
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
            Text(formatTime(shownPosition)).font(.system(size: 12, weight: .semibold).monospacedDigit())
                .foregroundStyle(.white.opacity(0.7)).frame(minWidth: 44, alignment: .leading)
            Slider(value: Binding(get: { min(shownPosition, max(clock.duration, 1)) }, set: { scrubValue = $0 }),
                   in: 0...max(clock.duration, 1)) { editing in
                if editing { scrubValue = clock.position; scrubbing = true }
                else { clock.seek(to: scrubValue); scrubbing = false; poke() }
            }
            .disabled(clock.duration <= 0)
            Text("-" + formatTime(max(0, clock.duration - shownPosition)))
                .font(.system(size: 12, weight: .semibold).monospacedDigit())
                .foregroundStyle(.white.opacity(0.7)).frame(minWidth: 44, alignment: .trailing)
        }
        .padding(.horizontal, 20).frame(height: 44)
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
            glassEffect(.regular.interactive(), in: shape)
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
