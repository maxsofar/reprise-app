import PlayerCore
import PlayerShared
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var status: Status = .idle
    @State private var syncAddress = ""
    @State private var syncToken = ""
    @State private var syncTest: Status = .idle

    enum Status: Equatable {
        case idle, testing, ok(String), failed(String)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Address", text: $address, prompt: Text("192.168.1.10:8090"))
                        .keyboardType(.URL)
                    TextField("Username", text: $username, prompt: Text("optional"))
                    SecureField("Password", text: $password, prompt: Text("optional"))
                    ServerFinderRow(kind: .torrServer, current: address, onScan: scan) { pick($0) }
                    HStack {
                        statusView
                        Spacer()
                        Button("Connect") { connect() }
                            .disabled(address.isEmpty || status == .testing)
                    }
                } header: {
                    Text("TorrServer")
                } footer: {
                    Text("Port 8090 is assumed when none is given. Username and password are only needed if the server runs with --httpauth.")
                }

                Section {
                    TextField("Address", text: $syncAddress, prompt: Text("192.168.1.10:8095"))
                        .keyboardType(.URL)
                    SecureField("Access token", text: $syncToken, prompt: Text("optional"))
                    ServerFinderRow(kind: .sync, current: syncAddress, onScan: scan) { pick($0) }
                    HStack {
                        switch syncTest {
                        case .testing: ProgressView()
                        case let .failed(message):
                            Label(message, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red).lineLimit(2)
                        default:
                            Label(model.syncState.description, systemImage: syncIcon)
                                .foregroundStyle(syncColor)
                                .lineLimit(2)
                        }
                        Spacer()
                        Button("Sync Now") { Task { await model.syncNow() } }
                            .buttonStyle(.borderless)
                            .disabled(model.syncConfig == nil)
                        Button("Save") { saveSync() }
                            .buttonStyle(.borderless)
                            .disabled(syncTest == .testing)
                    }
                } header: {
                    Text("Progress sync")
                } footer: {
                    Text("The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given. Leave the address empty to keep progress on this iPad only.")
                }

                Section {
                    Picker("Audio", selection: Binding(get: { model.audioLanguage }, set: { model.audioLanguage = $0 })) {
                        Text("Automatic").tag(String?.none)
                        Divider()
                        ForEach(Languages.codes, id: \.self) { Text(Languages.name($0)).tag(String?.some($0)) }
                    }
                    Picker("Subtitles", selection: Binding(get: { model.subtitleLanguage }, set: { model.subtitleLanguage = $0 })) {
                        Text("Off").tag(String?.none)
                        Divider()
                        ForEach(Languages.codes, id: \.self) { Text(Languages.name($0)).tag(String?.some($0)) }
                    }
                } header: {
                    Text("Languages")
                } footer: {
                    Text("Used when a file has a track in that language. Automatic plays the file's default audio.")
                }

                Section("This device") {
                    LabeledContent("Name", value: model.deviceName)
                }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
        .onAppear {
            address = model.serverAddress
            username = model.username
            syncAddress = model.syncAddress
        }
        .task {
            // Nothing set up yet: look for the servers right away.
            if model.serverAddress.isEmpty || model.syncAddress.isEmpty, !model.hasScanned { await findServers() }
        }
    }

    @ViewBuilder private var statusView: some View {
        switch status {
        case .idle:
            if let version = model.serverVersion {
                Label("Connected · \(version)", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            }
        case .testing:
            ProgressView()
        case let .ok(version):
            Label("Connected · \(version)", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
        case let .failed(message):
            Label(message, systemImage: "exclamationmark.triangle.fill")
                .foregroundStyle(.red)
                .lineLimit(3)
        }
    }

    private var syncIcon: String {
        switch model.syncState {
        case .off: "icloud.slash"
        case .syncing: "arrow.triangle.2.circlepath"
        case .synced: "checkmark.circle.fill"
        case .failed: "wifi.exclamationmark"
        }
    }

    private var syncColor: Color {
        switch model.syncState {
        case .synced: .green
        case .failed: .orange
        default: .secondary
        }
    }

    private func scan() { Task { await findServers() } }

    /// Scans, then fills any empty address that has exactly one match and connects to it.
    private func findServers() async {
        let found = await model.scanNetwork()
        let torr = found.filter { $0.kind == .torrServer }
        let sync = found.filter { $0.kind == .sync }
        if address.isEmpty, torr.count == 1 { pick(torr[0]) }
        if syncAddress.isEmpty, sync.count == 1 { pick(sync[0]) }
    }

    private func pick(_ server: DiscoveredServer) {
        switch server.kind {
        case .torrServer:
            address = server.address
            connect()
        case .sync:
            syncAddress = server.address
            saveSync()
        }
    }

    private func saveSync() {
        syncTest = .testing
        Task {
            do {
                try await model.updateSync(address: syncAddress, token: syncToken)
                syncTest = .idle
            } catch {
                syncTest = .failed(error.localizedDescription + AppModel.localNetworkHint(error))
            }
        }
    }

    private func connect() {
        status = .testing
        Task {
            do {
                let version = try await model.updateServer(address: address, username: username, password: password)
                status = .ok(version)
            } catch {
                status = .failed(error.localizedDescription + AppModel.localNetworkHint(error))
            }
        }
    }
}
