import PlayerCore
import SwiftUI
#if canImport(AppKit)
import AppKit
#elseif canImport(UIKit)
import UIKit
#endif

/// Google Drive sync's rows in Settings: sign in with a code at google.com/device (on this device
/// or another), then sync through a "Reprise Sync" folder in Drive, like the TV does.
public struct DriveSyncRows: View {
    @Environment(AppModel.self) private var model
    @State private var code: GoogleSignIn.DeviceCode?
    @State private var signingIn: Task<Void, Never>?
    @State private var failure: String?
    @State private var copied = false

    public init() {}

    public var body: some View {
        if !model.googleSignIn.configured {
            Text("Google Drive isn't available in this copy of the app: it was built without a Google client ID.")
                .foregroundStyle(.secondary)
        } else if let code {
            VStack(alignment: .leading, spacing: 10) {
                Text("Go to **\(code.url.host().map { $0.replacingOccurrences(of: "www.", with: "") } ?? "google.com")\(code.url.path())** on this or another device and enter:")
                HStack(spacing: 12) {
                    Text(code.userCode)
                        .font(.system(.title, design: .monospaced).weight(.semibold))
                        .textSelection(.enabled)
                    Button(copied ? "Copied" : "Copy") { copy(code.userCode) }
                }
                .separateRowButtons()
                Text("Then choose your Google account and allow access. This moves on by itself.")
                    .font(.callout).foregroundStyle(.secondary)
                HStack {
                    Link("Open Sign-In Page", destination: code.url)
                    Spacer()
                    Button("Cancel", role: .cancel) { cancel() }
                }
                .separateRowButtons()
            }
            .padding(.vertical, 4)
        } else if model.driveSignedIn {
            LabeledContent("Signed in as", value: model.driveEmail.isEmpty ? "Google account" : model.driveEmail)
            HStack {
                statusLabel
                Spacer()
                if model.syncKind == .drive {
                    Button("Sync Now") { Task { await model.syncNow() } }
                } else {
                    Button("Use Google Drive") { Task { await model.useDrive() } }
                }
                Button("Sign Out") { Task { await model.signOutOfDrive() } }
            }
            .separateRowButtons()
        } else {
            HStack {
                if signingIn != nil {
                    ProgressView().controlSize(.small)
                } else if let failure {
                    Label(failure, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red).lineLimit(3)
                }
                Spacer()
                Button("Sign In with Google") { signIn() }
                    .disabled(signingIn != nil)
            }
            .separateRowButtons()
        }
    }

    public static let footer = "Progress is kept in a \"Reprise Sync\" folder in your Google Drive; no server needed. "
        + "The app can see only what it made there, not the rest of your Drive. Sign in with the same account "
        + "on your other devices. Their changes show up within a minute or so."

    @ViewBuilder private var statusLabel: some View {
        if let failure {
            Label(failure, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red).lineLimit(3)
        } else if model.syncKind == .drive {
            switch model.syncState {
            case .synced: Label(model.syncState.description, systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            case .failed: Label(model.syncState.description, systemImage: "wifi.exclamationmark").foregroundStyle(.orange).lineLimit(3)
            default: Text(model.syncState.description).foregroundStyle(.secondary)
            }
        } else {
            Text("Not in use").foregroundStyle(.secondary)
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

    private func cancel() {
        signingIn?.cancel()
    }

    private func copy(_ text: String) {
        #if canImport(AppKit)
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        #elseif canImport(UIKit)
        UIPasteboard.general.string = text
        #endif
        copied = true
    }
}

extension View {
    /// In an iOS form, a row's buttons all fire on any tap unless they're borderless; the Mac's are fine as they are.
    @ViewBuilder func separateRowButtons() -> some View {
        #if os(iOS)
        buttonStyle(.borderless)
        #else
        self
        #endif
    }
}
