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
    /// How much of the start-up buffer the server has, 0...1; nil until it reports.
    public private(set) var loadFraction: Double?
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

    /// For a file on this device: the video after it in its folder.
    private var nextFile: URL?

    private func findNextFile(after file: URL) {
        Task.detached(priority: .utility) { [weak self] in
            guard let found = LocalFiles.next(after: file) else { return }
            await MainActor.run {
                self?.nextFile = found
                self?.next = NextEpisode(fileIndex: 0, title: found.lastPathComponent, path: found.path)
            }
        }
    }

    public func start() async {
        guard !started else { return }
        started = true

        let url: URL
        var headers: [String: String] = [:]
        switch request.source {
        case let .torrent(hash, fileIndex) where LibraryFolders.isHash(hash):
            // A file from a library folder: its own address, if the folder can be reached.
            guard let address = LibraryFolders.shared.address(hash: hash, fileID: fileIndex),
                  let parsed = URL(string: address), let local = LocalAccess.open(parsed) else {
                phase = .failed("“\(request.fileName)” isn't available. Its drive or network share may be disconnected, " +
                                "or the file was moved.")
                return
            }
            url = local
            if next == nil { findNextEpisode(hash: hash, fileIndex: fileIndex) }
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
            if parsed.isFileURL {
                // A file on this device: readable again (iPad), and the next video in its folder.
                guard let local = LocalAccess.open(parsed) else {
                    phase = .failed("“\(request.fileName)” isn't available. Its drive or network share may be disconnected, " +
                                    "or the file was moved.")
                    return
                }
                url = local
                if next == nil { findNextFile(after: local) }
            } else {
                url = parsed
            }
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

    // MARK: Audio and subtitle tracks

    /// One entry of the Audio or Subtitles menu. `id` is the track's position among AVFoundation's
    /// options, which follows the playlist's renditions.
    public struct TrackItem: Identifiable, Hashable, Sendable {
        public let id: Int
        public let name: String
        let title: String?
        let language: String?
        let isForced: Bool
    }

    public private(set) var audioTracks: [TrackItem] = []
    public private(set) var subtitleTracks: [TrackItem] = []
    public private(set) var selectedAudio: Int?
    /// Nil: subtitles off.
    public private(set) var selectedSubtitle: Int?
    public private(set) var isPaused = false

    /// The picture subtitle on screen now, and the video's size to place it by.
    public private(set) var subtitlePicture: BitmapSubtitleEvent?
    public private(set) var videoSize: CGSize = .zero
    /// The chosen picture track (PGS, VobSub): these are listed after AVFoundation's own.
    private var pictureTrack: Int?
    private var textSubtitleCount = 0
    private var pictureTask: Task<Void, Never>?

    private var audioGroup: AVMediaSelectionGroup?
    private var legibleGroup: AVMediaSelectionGroup?
    /// Chosen in this show (now or in an earlier episode); saved with the progress.
    private var audioPick: TrackPick?
    private var subtitlePick: TrackPick?
    private var selectionObserver: NSObjectProtocol?

    /// Builds the menus, then picks tracks: the show's remembered choice, else the language
    /// setting, else AVPlayer's own (the file's default audio, forced subtitles only).
    private func setUpTracks(item: AVPlayerItem) {
        let asset = item.asset
        Task {
            audioGroup = try? await asset.loadMediaSelectionGroup(for: .audible)
            legibleGroup = try? await asset.loadMediaSelectionGroup(for: .legible)
            guard !stopped else { return }
            audioTracks = Self.items(audioGroup, labels: mediaInfo?.audio)
            subtitleTracks = Self.items(legibleGroup, labels: mediaInfo?.subtitles)
            textSubtitleCount = subtitleTracks.count
            subtitleTracks += (mediaInfo?.bitmapSubtitles ?? []).enumerated().map { i, l in
                TrackItem(id: textSubtitleCount + i, name: l.name, title: l.title, language: l.language, isForced: l.isForced)
            }

            let remembered = TrackPick.remembered(for: request.source, in: model.progressRecords)
            audioPick = remembered.audio
            subtitlePick = remembered.subtitles

            let audioKeys = audioTracks.map { (title: $0.title, language: $0.language) }
            if let i = audioPick?.bestMatch(in: audioKeys)
                ?? model.audioLanguage.flatMap({ lang in audioTracks.firstIndex { $0.language == lang } }) {
                select(audio: i)
            }
            let full = subtitleTracks.filter { !$0.isForced }
            if subtitlePick?.off == true {
                select(subtitle: nil)
            } else if let i = subtitlePick?.bestMatch(in: subtitleTracks.map { (title: $0.title, language: $0.language) })
                        ?? model.subtitleLanguage.flatMap({ lang in (full.first { $0.language == lang } ?? subtitleTracks.first { $0.language == lang })?.id }) {
                select(subtitle: i)
            }
            readSelection(of: item)
            selectionObserver = NotificationCenter.default.addObserver(
                forName: AVPlayerItem.mediaSelectionDidChangeNotification, object: item, queue: .main
            ) { [weak self] _ in
                MainActor.assumeIsolated { self?.selectionChanged(item: item) }
            }
        }
    }

    private static func items(_ group: AVMediaSelectionGroup?, labels: [TrackLabel]?) -> [TrackItem] {
        guard let group else { return [] }
        let options = group.options
        if let labels, labels.count == options.count {
            return labels.enumerated().map { i, l in
                TrackItem(id: i, name: l.name, title: l.title, language: l.language, isForced: l.isForced)
            }
        }
        // Not remuxed (MP4/MOV): what AVFoundation knows.
        return options.enumerated().map { i, o in
            TrackItem(id: i, name: o.displayName, title: nil,
                      language: o.locale?.language.languageCode?.identifier,
                      isForced: o.hasMediaCharacteristic(.containsOnlyForcedSubtitles))
        }
    }

    private func select(audio i: Int) {
        guard let group = audioGroup, group.options.indices.contains(i) else { return }
        player.currentItem?.select(group.options[i], in: group)
        selectedAudio = i
    }

    private func select(subtitle i: Int?) {
        show(pictureTrack: i.flatMap { $0 >= textSubtitleCount ? $0 - textSubtitleCount : nil })
        selectedSubtitle = i
        // A picture track turns AVFoundation's own subtitles off.
        if let group = legibleGroup {
            player.currentItem?.select(i.flatMap { group.options.indices.contains($0) ? group.options[$0] : nil }, in: group)
        }
    }

    private func show(pictureTrack track: Int?) {
        guard track != pictureTrack else { return }
        pictureTrack = track
        pictureTask?.cancel()
        subtitlePicture = nil
        remux?.showBitmapTrack(track)
        guard track != nil else { return }
        pictureTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, let remux = self.remux else { return }
                let now = self.player.currentTime().seconds
                let picture = now.isFinite ? remux.bitmapSubtitle(at: now) : nil
                if picture?.time != self.subtitlePicture?.time {
                    self.videoSize = self.player.currentItem?.presentationSize ?? .zero
                    self.subtitlePicture = picture
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
    }

    private func readSelection(of item: AVPlayerItem) {
        let selection = item.currentMediaSelection
        if let group = audioGroup {
            selectedAudio = selection.selectedMediaOption(in: group).flatMap { group.options.firstIndex(of: $0) }
        }
        if let group = legibleGroup {
            if let text = selection.selectedMediaOption(in: group).flatMap({ group.options.firstIndex(of: $0) }) {
                show(pictureTrack: nil)
                selectedSubtitle = text
            } else {
                selectedSubtitle = pictureTrack.map { textSubtitleCount + $0 }
            }
        }
    }

    /// Changes made in AVKit's own menu count as choices too.
    private func selectionChanged(item: AVPlayerItem) {
        let audio = selectedAudio, subtitle = selectedSubtitle
        readSelection(of: item)
        if selectedAudio != audio, let i = selectedAudio { audioPick = pick(audioTracks[i]) }
        if selectedSubtitle != subtitle {
            if let i = selectedSubtitle {
                // AVPlayer switches forced subtitles on by itself; that isn't a choice.
                if !subtitleTracks[i].isForced { subtitlePick = pick(subtitleTracks[i]) }
            } else {
                subtitlePick = .subtitlesOff
            }
        }
    }

    private func pick(_ t: TrackItem) -> TrackPick { TrackPick(title: t.title, language: t.language) }

    /// From our Audio menu: remembered for the rest of the show.
    public func chooseAudio(_ i: Int) {
        guard audioTracks.indices.contains(i) else { return }
        select(audio: i)
        audioPick = pick(audioTracks[i])
        saveProgress(force: true)
    }

    /// From our Subtitles menu; nil turns them off. Remembered for the rest of the show.
    public func chooseSubtitle(_ i: Int?) {
        if let i, !subtitleTracks.indices.contains(i) { return }
        select(subtitle: i)
        subtitlePick = i.map { pick(subtitleTracks[$0]) } ?? .subtitlesOff
        saveProgress(force: true)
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
        guard let next, nextRequest == nil else { return }
        if let nextFile {
            cancelCountdown()
            nextPrompt = nil
            saveProgress(force: true)
            nextRequest = PlayRequest(source: .url(LocalAccess.address(of: nextFile)), fileName: nextFile.lastPathComponent,
                                      collectionTitle: request.collectionTitle)
            return
        }
        guard case let .torrent(hash, _) = request.source else { return }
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
        pictureTask?.cancel()
        remux?.close()
        remux = nil
        player.pause()
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        if let promptObserver { player.removeTimeObserver(promptObserver) }
        promptObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        if let selectionObserver { NotificationCenter.default.removeObserver(selectionObserver) }
        selectionObserver = nil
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

    /// Jumps back or ahead, as the arrow keys do.
    public func skip(by seconds: Double) {
        guard let item = player.currentItem else { return }
        var target = max(0, player.currentTime().seconds + seconds)
        let duration = item.duration.seconds
        if duration.isFinite { target = min(target, duration) }
        let slack = CMTime(seconds: 1, preferredTimescale: 600)
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: slack, toleranceAfter: slack)
    }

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
            loadFraction = nil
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
            setUpTracks(item: item)
            player.play()
        case .failed:
            statusTask?.cancel()
            phase = .failed(describe(item.error))
        default:
            break
        }
    }

    private func timeControlChanged() {
        isPaused = player.timeControlStatus == .paused
        if isPaused { saveProgress(force: true) }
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
                                        // Continue Watching offers a torrent's next episode; a folder's isn't one it can find.
                                        next: nextFile == nil ? next : nil, audio: audioPick, subtitles: subtitlePick)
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
                    if let pre = torrent.preloadedBytes, let size = torrent.preloadSize, size > 0 {
                        self?.loadFraction = min(1, Double(pre) / Double(size))
                    }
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
