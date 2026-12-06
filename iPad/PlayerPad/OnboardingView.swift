import PlayerCore
import PlayerShared
import SwiftUI

/// First run: welcome, find the library on the network, sign in for sync, done. Each page has its own colour;
/// the way forward is always one big button. Mirrors the TV's tour.
struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @AppStorage("onboardingDone") private var done = false
    @AppStorage("onboardingStep") private var savedStep = 0

    @State private var step = 0
    @State private var back = false

    private static let steps = 4

    var body: some View {
        ZStack {
            Color(red: 0.07, green: 0.07, blue: 0.10).ignoresSafeArea()
            Group {
                switch step {
                case 0: Welcome { go(1) }
                case 1: FindLibrary(next: { go(2) }, manual: { finish() }, skip: { go(2) })
                case 2: SyncStep { go(3) }
                default: AllSet { finish() }
                }
            }
            .id(step)
            .transition(.asymmetric(
                insertion: .opacity.combined(with: .offset(x: back ? -40 : 40)),
                removal: .opacity.combined(with: .offset(x: back ? 40 : -40))))
            VStack {
                HStack {
                    if step > 0 {
                        Button { go(step - 1) } label: {
                            Label("Back", systemImage: "chevron.left").labelStyle(.titleAndIcon)
                        }
                        .foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(.horizontal, 28).padding(.top, 20)
                Spacer()
                HStack(spacing: 8) {
                    ForEach(0..<Self.steps, id: \.self) { i in
                        Capsule()
                            .fill(i == step ? Color.white : Color.white.opacity(0.28))
                            .frame(width: i == step ? 22 : 8, height: 8)
                    }
                }
                .padding(.bottom, 32)
                .animation(.smooth, value: step)
            }
        }
        .preferredColorScheme(.dark)
        .onAppear { step = min(max(savedStep, 0), Self.steps - 1) }
    }

    private func go(_ to: Int) {
        back = to < step
        withAnimation(.smooth(duration: 0.35)) { step = to }
        savedStep = to
    }

    /// Leaves the tour. Without a library yet, the library screen opens Settings so one can be typed in.
    private func finish() {
        withAnimation(.smooth(duration: 0.35)) { done = true }
    }
}

// MARK: - Pages

private struct Welcome: View {
    let next: () -> Void
    var body: some View {
        Page(tint: .purple, mark: "Mark", title: "Welcome to Reprise",
             message: "Your own films and shows, in a beautiful library: pick up where you left off on any screen.") {
            PrimaryButton("Get Started", action: next)
        }
    }
}

private struct FindLibrary: View {
    @Environment(AppModel.self) private var model
    let next: () -> Void
    let manual: () -> Void
    let skip: () -> Void

    @State private var connected: String?
    @State private var connecting = false
    @State private var failure: String?

    private var servers: [DiscoveredServer] { model.discovered.filter { $0.kind == .torrServer } }

    var body: some View {
        Group {
            if let connected {
                Page(tint: .green, symbol: "checkmark", title: "Connected",
                     message: "Found your TorrServer\(connected.isEmpty ? "" : " (\(connected))"). Your library is on its way.") {
                    PrimaryButton("Continue", action: next)
                }
            } else if model.isScanning || connecting {
                Page(tint: .blue, symbol: "list.bullet", title: connecting ? "Connecting" : "Looking for your library",
                     message: "Searching this network for TorrServer.", busy: true) {
                    SecondaryButton("Skip", action: skip)
                }
            } else if !servers.isEmpty {
                Page(tint: .blue, symbol: "list.bullet", title: "Found TorrServer",
                     message: "Is this your library?", detail: failure) {
                    ForEach(Array(servers.prefix(3).enumerated()), id: \.element.id) { i, s in
                        if i == 0 { PrimaryButton(s.address) { connect(s.address) } }
                        else { SecondaryButton(s.address) { connect(s.address) } }
                    }
                    SecondaryButton("Enter Manually", action: manual)
                    SecondaryButton("Skip", action: skip)
                }
            } else {
                Page(tint: .orange, symbol: "exclamationmark.triangle.fill", title: "No TorrServer found",
                     message: "Make sure it's running and this iPad is on the same network, or type its address yourself.", detail: failure) {
                    PrimaryButton("Search Again", icon: "arrow.clockwise") { search() }
                    SecondaryButton("Enter Manually", action: manual)
                    SecondaryButton("Skip", action: skip)
                }
            }
        }
        .task {
            if model.isConfigured { connected = model.serverVersion ?? "" } else { await searchNow() }
        }
    }

    private func search() { Task { await searchNow() } }

    private func searchNow() async {
        failure = nil
        let found = await model.scanNetwork().filter { $0.kind == .torrServer }
        if found.count == 1 { connect(found[0].address) }
    }

    private func connect(_ address: String) {
        connecting = true
        failure = nil
        Task {
            do { connected = try await model.updateServer(address: address, username: "", password: "") }
            catch { failure = error.localizedDescription + AppModel.localNetworkHint(error) }
            connecting = false
        }
    }
}

private struct SyncStep: View {
    @Environment(AppModel.self) private var model
    let next: () -> Void

    @State private var code: GoogleSignIn.DeviceCode?
    @State private var signingIn: Task<Void, Never>?
    @State private var failure: String?
    @State private var copied = false

    var body: some View {
        if model.driveSignedIn {
            Page(tint: .green, symbol: "checkmark", title: "Sync is on",
                 message: "Signed in\(model.driveEmail.isEmpty ? "" : " as \(model.driveEmail)"). Where you stop is kept for all your devices.") {
                PrimaryButton("Continue", action: next)
            }
        } else if let code {
            Page(tint: .green, symbol: "arrow.triangle.2.circlepath", title: "Sign in with Google",
                 message: "Go to \(code.url.host()?.replacingOccurrences(of: "www.", with: "") ?? "google.com")\(code.url.path()) on this or another device and enter:") {
                Text(code.userCode)
                    .font(.system(size: 44, weight: .semibold, design: .monospaced))
                    .tracking(4)
                    .textSelection(.enabled)
                    .padding(.vertical, 6)
                HStack(spacing: 12) {
                    SecondaryButton(copied ? "Copied" : "Copy Code") { UIPasteboard.general.string = code.userCode; copied = true }
                    Link(destination: code.url) { ButtonLabel("Open Sign-In Page", primary: true) }
                }
                SecondaryButton("Cancel") { signingIn?.cancel() }
            }
        } else if model.googleSignIn.configured {
            Page(tint: .green, symbol: "arrow.triangle.2.circlepath", title: "Keep your place everywhere",
                 message: "Sign in with Google and your progress follows you between this iPad, your Mac and TV. Only a small \"Reprise Sync\" folder is used.",
                 detail: failure) {
                PrimaryButton("Sign In with Google") { signIn() }
                SecondaryButton("Not Now", action: next)
            }
        } else {
            Page(tint: .green, symbol: "arrow.triangle.2.circlepath", title: "Keep your place everywhere",
                 message: "Sync through Google Drive isn't available in this build. You can set up a sync server or folder in Settings later.") {
                PrimaryButton("Continue", action: next)
            }
        }
    }

    private func signIn() {
        failure = nil
        signingIn = Task {
            defer { code = nil; signingIn = nil; copied = false }
            do {
                let fresh = try await model.googleSignIn.start()
                code = fresh
                try await model.finishDriveSignIn(fresh)
            } catch is CancellationError {
            } catch {
                failure = error.localizedDescription
            }
        }
    }
}

private struct AllSet: View {
    let done: () -> Void
    var body: some View {
        Page(tint: .purple, symbol: "checkmark", title: "You're all set",
             message: "Add films and shows through TorrServer and they appear in your library.") {
            PrimaryButton("Start Watching", action: done)
        }
    }
}

// MARK: - Pieces

private enum Tint {
    case purple, blue, green, orange
    var colors: [Color] {
        switch self {
        case .purple: [Color(red: 0.62, green: 0.55, blue: 0.95), Color(red: 0.42, green: 0.36, blue: 0.82)]
        case .blue: [Color(red: 0.40, green: 0.68, blue: 1.0), Color(red: 0.22, green: 0.45, blue: 0.90)]
        case .green: [Color(red: 0.42, green: 0.85, blue: 0.58), Color(red: 0.20, green: 0.62, blue: 0.40)]
        case .orange: [Color(red: 1.0, green: 0.72, blue: 0.35), Color(red: 0.92, green: 0.50, blue: 0.20)]
        }
    }
}

/// One tour page: a glowing tile (or the app icon), a title, a line of text and the buttons.
private struct Page<Buttons: View>: View {
    let tint: Tint
    var symbol: String?
    var mark: String?
    let title: String
    let message: String
    var detail: String?
    var busy = false
    @ViewBuilder let buttons: Buttons

    init(tint: Tint, symbol: String? = nil, mark: String? = nil, title: String, message: String,
         detail: String? = nil, busy: Bool = false, @ViewBuilder buttons: () -> Buttons) {
        self.tint = tint; self.symbol = symbol; self.mark = mark; self.title = title
        self.message = message; self.detail = detail; self.busy = busy; self.buttons = buttons()
    }

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                Circle().fill(tint.colors[0].opacity(0.35)).frame(width: 300, height: 300).blur(radius: 70)
                if let mark {
                    Image(mark).resizable().scaledToFit().frame(width: 150, height: 150)
                        .shadow(color: .black.opacity(0.35), radius: 24, y: 12)
                } else if let symbol {
                    RoundedRectangle(cornerRadius: 34, style: .continuous)
                        .fill(LinearGradient(colors: tint.colors, startPoint: .top, endPoint: .bottom))
                        .frame(width: 128, height: 128)
                        .overlay(Image(systemName: symbol).font(.system(size: 54, weight: .semibold)).foregroundStyle(.white))
                        .shadow(color: tint.colors[1].opacity(0.5), radius: 24, y: 12)
                }
            }
            .frame(height: 180)
            .padding(.bottom, 28)
            Text(title).font(.system(size: 36, weight: .bold)).multilineTextAlignment(.center)
            Text(message)
                .font(.title3).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .frame(maxWidth: 520).padding(.top, 12)
            if let detail {
                Text(detail).font(.callout).foregroundStyle(.red).multilineTextAlignment(.center)
                    .frame(maxWidth: 520).padding(.top, 10)
            }
            if busy { ProgressView().controlSize(.large).padding(.top, 26) }
            VStack(spacing: 12) { buttons }
                .padding(.top, 34)
        }
        .padding(.horizontal, 40)
    }
}

private struct ButtonLabel: View {
    let title: String
    let primary: Bool
    var icon: String?
    init(_ title: String, primary: Bool = false, icon: String? = nil) { self.title = title; self.primary = primary; self.icon = icon }
    var body: some View {
        HStack(spacing: 8) {
            if let icon { Image(systemName: icon) }
            Text(title)
        }
        .font(.headline)
        .foregroundStyle(primary ? Color.black : Color.white)
        .frame(minWidth: 240).padding(.vertical, 15).padding(.horizontal, 24)
        .background(primary ? AnyShapeStyle(Color.white) : AnyShapeStyle(Color.white.opacity(0.14)), in: Capsule())
    }
}

private struct PrimaryButton: View {
    let title: String
    var icon: String?
    let action: () -> Void
    init(_ title: String, icon: String? = nil, action: @escaping () -> Void) { self.title = title; self.icon = icon; self.action = action }
    var body: some View { Button(action: action) { ButtonLabel(title, primary: true, icon: icon) }.buttonStyle(.plain) }
}

private struct SecondaryButton: View {
    let title: String
    let action: () -> Void
    init(_ title: String, action: @escaping () -> Void) { self.title = title; self.action = action }
    var body: some View { Button(action: action) { ButtonLabel(title) }.buttonStyle(.plain) }
}
