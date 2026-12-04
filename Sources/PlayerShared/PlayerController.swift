import AVFoundation
import Foundation
import Observation
import PlayerCore
import RemuxEngine

/// Drives one playback session: builds the stream URL, resumes from saved progress, saves
/// progress while playing, and reports server-side buffering while the stream warms up.
@MainActor @Observable
public final class PlayerController {
    public enum Phase: Equatable {
        case connecting
        case playing
        case failed(String)
    }

    public let request: PlayRequest
    public let player = AVPlayer()
    private let model: AppModel

    public private(set) var phase: Phase = .connecting
    public private(set) var serverStatus: String?
    public private(set) var resumeNotice: String?
    public private(set) var streamURL: URL?
    /// Set while the remux engine prepares the file, and describing what it found.
    public private(set) var engineStatus: String?
    public private(set) var mediaInfo: MediaSummary?
    public private(set) var showMediaInfo = false

    /// Containers AVPlayer opens directly; everything else goes through the remux engine.
    public static let nativeContainers: Set<String> = ["mp4", "m4v", "mov"]
    private var remux: RemuxSession?
    private var stopped = false

    private var observations: [NSKeyValueObservation] = []
    private var timeObserver: Any?
    private var statusTask: Task<Void, Never>?
    private var lastSave = Date.distantPast
    private var pendingResume: PlaybackProgress?
    private var started = false

    /// How often progress is written while playing. Pauses and closing always write.
    private let saveInterval: TimeInterval = 10

    /// The episode after this one, saved with the progress. Looked up once playing when the
    /// request didn't know it (started from Continue Watching before the file list was loaded).
    public private(set) var next: NextEpisode?

    /// The "Next episode" card near the end of an episode.
    public enum NextPrompt: Equatable {
        /// Plays the next episode when this reaches 0. Counts down only while playing.
        case countdown(Int)
        /// Shown at the very end after the countdown was dismissed: waits for a press.
        case waiting
    }
    public private(set) var nextPrompt: NextPrompt?
    /// Set when it's time to switch to the next episode; the player view swaps to it.
    public private(set) var nextRequest: PlayRequest?
    private var nextPromptDismissed = false
    private var countdownTask: Task<Void, Never>?
    private var endObserver: NSObjectProtocol?
    private var promptObserver: Any?
    /// Seconds the countdown runs before the next episode starts.
    public static let nextCountdown = 10

    public init(request: PlayRequest, model: AppModel) {
        self.request = request
        self.model = model
        self.next = request.next
    }

    private func findNextEpisode(hash: String, fileIndex: Int) {
        Task { [weak self, model] in
            if model.details[hash] == nil { await model.loadDetails(for: hash) }
            guard let torrent = model.details[hash] else { return }
            let files = model.files(for: torrent)
            guard let file = files.first(where: { $0.id == fileIndex }) else { return }
            self?.next = NextEpisode.after(file, in: files)
        }
    }

    public func start() async {
        guard !started else { return }
        started = true

        let url: URL
        var headers: [String: String] = [:]
        switch request.source {
        case let .torrent(hash, fileIndex):
            guard let client = model.client else {
                phase = .failed("No TorrServer configured. Set the server address in Settings.")
                return
            }
            url = client.streamURL(hash: hash, file: TorrentFile(id: fileIndex, path: request.fileName, length: 0))
            headers = client.streamHeaders
            pollServerStatus(client: client, hash: hash)
            if next == nil { findNextEpisode(hash: hash, fileIndex: fileIndex) }
        case let .url(string):
            guard let parsed = URL(string: string) else {
                phase = .failed("Invalid URL: \(string)")
                return
            }
            url = parsed
        }
        streamURL = url

        await model.syncBeforePlay()
        pendingResume = (try? await model.store.progress(for: request.source.key)).flatMap { $0.isResumable ? $0 : nil }

        let playURL: URL
        let ext = (request.fileName as NSString).pathExtension.lowercased()
        if Self.nativeContainers.contains(ext) {
            playURL = url
        } else {
            // MKV etc.: repackage to HLS/fMP4 on the fly (copying, not re-encoding) so AVPlayer
            // gets native HDR10 / Dolby Vision / Atmos.
            engineStatus = "Reading the file's index…"
            do {
                let session = try await RemuxSession.open(url: url, headers: headers)
                guard !stopped else { session.close(); return }
                remux = session
                mediaInfo = session.summary
                engineStatus = nil
                playURL = session.playlistURL
            } catch {
                statusTask?.cancel()
                engineStatus = nil
                if !stopped { phase = .failed("Couldn't prepare this file: \(error.localizedDescription)") }
                return
            }
        }

        // AVURLAssetHTTPHeaderFieldsKey is not public API but is the standard way to send auth
        // headers with AVPlayer's HTTP requests. The local remux server needs none.
        let sendHeaders = playURL == url && !headers.isEmpty
        let asset = AVURLAsset(url: playURL, options: sendHeaders ? ["AVURLAssetHTTPHeaderFieldsKey": headers] : nil)
        let item = AVPlayerItem(asset: asset)
        // Torrent-backed streams stall more than CDNs; buffer further ahead.
        item.preferredForwardBufferDuration = 60

        observations.append(item.observe(\.status, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.itemStatusChanged() }
        })
        observations.append(player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.timeControlChanged() }
        })
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 5, preferredTimescale: 600),
                                                      queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.saveProgress(force: false) }
        }

        promptObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 1, preferredTimescale: 600),
                                                        queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.updateNextPrompt() }
        }
        endObserver = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification,
                                                             object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.reachedEnd() }
        }

        player.replaceCurrentItem(with: item)
    }

    // MARK: Next episode

    /// The card shows for the last 2% of an episode: 30 s for a short one, at most a minute.
    private func updateNextPrompt() {
        guard next != nil, phase == .playing, let item = player.currentItem else { return }
        let duration = item.duration.seconds, position = player.currentTime().seconds
        guard duration.isFinite, duration > 120, position.isFinite else { return }
        let lead = min(max(duration * 0.02, 30), 60)
        let remaining = duration - position
        if remaining <= lead {
            if nextPrompt == nil, !nextPromptDismissed { startCountdown() }
        } else if remaining > lead + 5 {
            // Seeked back out of the credits: start fresh next time.
            cancelCountdown()
            nextPrompt = nil
            nextPromptDismissed = false
        }
    }

    private func startCountdown() {
        nextPrompt = .countdown(Self.nextCountdown)
        countdownTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard let self, !Task.isCancelled, case let .countdown(n) = self.nextPrompt else { return }
                guard self.player.timeControlStatus == .playing else { continue }
                if n <= 1 { self.playNext(); return }
                self.nextPrompt = .countdown(n - 1)
            }
        }
    }

    private func cancelCountdown() {
        countdownTask?.cancel()
        countdownTask = nil
    }

    private func reachedEnd() {
        guard next != nil else { return }
        if nextPromptDismissed {
            cancelCountdown()
            nextPrompt = .waiting
        } else {
            playNext()
        }
    }

    /// "Watch Credits": hides the card; it comes back, without a countdown, when the episode ends.
    public func dismissNextPrompt() {
        cancelCountdown()
        nextPrompt = nil
        nextPromptDismissed = true
    }

    public func playNext() {
        guard let next, case let .torrent(hash, _) = request.source, nextRequest == nil else { return }
        cancelCountdown()
        nextPrompt = nil
        saveProgress(force: true)
        nextRequest = PlayRequest(source: .torrent(hash: hash, fileIndex: next.fileIndex), fileName: next.title,
                                  collectionTitle: request.collectionTitle)
    }

    /// Call when the player closes.
    public func stop() {
        stopped = true
        saveProgress(force: true)
        statusTask?.cancel()
        remux?.close()
        remux = nil
        player.pause()
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        if let promptObserver { player.removeTimeObserver(promptObserver) }
        promptObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        cancelCountdown()
        observations.forEach { $0.invalidate() }
        observations = []
        player.replaceCurrentItem(with: nil)
    }

    public func startOver() {
        resumeNotice = nil
        player.seek(to: .zero)
        player.play()
    }

    public func dismissResumeNotice() { resumeNotice = nil }

    /// Writes the current position right away, e.g. when the app moves to the background.
    public func saveNow() { saveProgress(force: true) }

    // MARK: Observers

    private func itemStatusChanged() {
        guard let item = player.currentItem else { return }
        switch item.status {
        case .readyToPlay where phase == .connecting:
            phase = .playing
            statusTask?.cancel()
            serverStatus = nil
            if mediaInfo != nil {
                showMediaInfo = true
                Task { [weak self] in
                    try? await Task.sleep(for: .seconds(6))
                    self?.showMediaInfo = false
                }
            }
            if let resume = pendingResume {
                player.seek(to: CMTime(seconds: resume.resumePosition, preferredTimescale: 600),
                            toleranceBefore: .zero, toleranceAfter: .positiveInfinity)
                let from = resume.deviceID == model.deviceID ? "" : " (watched on \(resume.deviceName))"
                resumeNotice = "Resumed at \(formatTime(resume.position))\(from)"
                pendingResume = nil
            }
            player.play()
        case .failed:
            statusTask?.cancel()
            phase = .failed(describe(item.error))
        default:
            break
        }
    }

    private func timeControlChanged() {
        if player.timeControlStatus == .paused { saveProgress(force: true) }
    }

    // MARK: Progress

    private func saveProgress(force: Bool) {
        guard phase == .playing, let item = player.currentItem else { return }
        guard force || Date().timeIntervalSince(lastSave) >= saveInterval else { return }
        let position = player.currentTime().seconds
        let duration = item.duration.seconds
        guard position.isFinite, duration.isFinite, duration > 0, position > 0 else { return }
        lastSave = Date()

        let progress = PlaybackProgress(source: request.source, title: request.fileName,
                                        collectionTitle: request.collectionTitle,
                                        position: position, duration: duration,
                                        deviceID: model.deviceID, deviceName: model.deviceName,
                                        next: next)
        let store = model.store
        Task {
            try? await store.save(progress)
            await model.refreshContinueWatching()
        }
    }

    // MARK: Server status while buffering

    private func pollServerStatus(client: TorrServerClient, hash: String) {
        statusTask = Task { [weak self] in
            while !Task.isCancelled {
                if let torrent = try? await client.get(hash: hash) {
                    self?.serverStatus = Self.describe(torrent)
                }
                try? await Task.sleep(for: .seconds(1.5))
            }
        }
    }

    private static func describe(_ t: Torrent) -> String {
        var parts: [String] = []
        if let state = t.statString, !state.isEmpty { parts.append(state) }
        if let preloaded = t.preloadedBytes, let target = t.preloadSize, target > 0 {
            parts.append("buffered \(ByteCountFormatter.string(fromByteCount: preloaded, countStyle: .file)) of \(ByteCountFormatter.string(fromByteCount: target, countStyle: .file))")
        }
        if let speed = t.downloadSpeed, speed > 0 {
            parts.append("\(ByteCountFormatter.string(fromByteCount: Int64(speed), countStyle: .file))/s")
        }
        if let peers = t.activePeers {
            parts.append("\(peers) peers" + (t.connectedSeeders.map { ", \($0) seeds" } ?? ""))
        }
        return parts.joined(separator: " · ")
    }

    private func describe(_ error: Error?) -> String {
        let detail = (error as NSError?)?.localizedFailureReason ?? error?.localizedDescription ?? "Unknown error"
        // AVFoundation's message is usually generic ("cannot be opened"); the codes underneath and
        // the item's error log say what actually went wrong.
        var chain: [String] = []
        var next = error as NSError?
        while let e = next {
            chain.append("\(e.domain) \(e.code)")
            next = e.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        var lines = ["Playback failed: \(detail)"]
        if !chain.isEmpty { lines.append(chain.joined(separator: " ← ")) }
        if let event = player.currentItem?.errorLog()?.events.last {
            var log = "\(event.errorDomain) \(event.errorStatusCode)"
            if let comment = event.errorComment { log += ": \(comment)" }
            if let uri = event.uri { log += " (\(URL(string: uri)?.lastPathComponent ?? uri))" }
            lines.append(log)
        }
        let message = lines.joined(separator: "\n")
        print("[Player] \(message)")
        return message
    }
}

/// "1:02:03" or "2:03".
public func formatTime(_ seconds: Double) -> String {
    guard seconds.isFinite, seconds >= 0 else { return "--:--" }
    let s = Int(seconds)
    return s >= 3600
        ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        : String(format: "%d:%02d", s / 60, s % 60)
}
