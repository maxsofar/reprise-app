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
    /// The kind whose settings are showing; it's in use once saved.
    @State private var syncKind: SyncKind = .off
    @State private var folderAddress = ""
    @State private var folderUser = ""
    @State private var folderPassword = ""

    enum Status: Equatable {
        case idle, testing, ok(String), failed(String)
    }

    /// The pages in the sidebar, each with its own colour like the TV's Settings.
    private enum Page: String, CaseIterable, Identifiable {
        case library, sync, languages, about
        var id: String { rawValue }
        var title: String {
            switch self {
            case .library: "Library"
            case .sync: "Progress Sync"
            case .languages: "Languages"
            case .about: "About"
            }
        }
        var symbol: String {
            switch self {
            case .library: "externaldrive.connected.to.line.below.fill"
            case .sync: "icloud.fill"
            case .languages: "globe"
            case .about: "info.circle.fill"
            }
        }
        var tint: Color {
            switch self {
            case .library: Color(red: 0.22, green: 0.50, blue: 0.95)
            case .sync: Color(red: 0.20, green: 0.68, blue: 0.42)
            case .languages: Color(red: 0.95, green: 0.55, blue: 0.20)
            case .about: Color(red: 0.55, green: 0.50, blue: 0.85)
            }
        }
    }

    @State private var page: Page? = .library

    var body: some View {
        NavigationSplitView {
            List(Page.allCases, selection: $page) { p in
                Label {
                    Text(p.title)
                } icon: {
                    Image(systemName: p.symbol)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 30, height: 30)
                        .background(p.tint.gradient, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                }
                .tag(p)
            }
            .navigationTitle("Settings")
            .navigationSplitViewColumnWidth(min: 230, ideal: 260, max: 300)
        } detail: {
            NavigationStack {
                Form {
                    switch page ?? .library {
                    case .library: libraryPage
                    case .sync: syncPage
                    case .languages: languagesPage
                    case .about: aboutPage
                    }
                }
                .formStyle(.grouped)
                .navigationTitle((page ?? .library).title)
                .navigationBarTitleDisplayMode(.large)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                }
            }
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .presentationSizing(.page)
        .onAppear {
            address = model.serverAddress
            username = model.username
            syncAddress = model.syncAddress
            syncKind = model.syncKind
            folderAddress = model.folderAddress
            folderUser = model.folderUser
        }
        .task {
            // Nothing set up yet: look for the servers right away.
            if model.serverAddress.isEmpty || model.syncAddress.isEmpty, !model.hasScanned { await findServers() }
        }
    }

    // MARK: Pages

    @ViewBuilder private var libraryPage: some View {
        Section {
            LabeledContent("Address") {
                TextField("Address", text: $address, prompt: Text("192.168.1.10:8090"))
                    .keyboardType(.URL).multilineTextAlignment(.trailing)
            }
            LabeledContent("Username") {
                TextField("Username", text: $username, prompt: Text("Optional")).multilineTextAlignment(.trailing)
            }
            LabeledContent("Password") {
                SecureField("Password", text: $password, prompt: Text("Optional")).multilineTextAlignment(.trailing)
            }
        } header: {
            Text("TorrServer")
        } footer: {
            Text("Port 8090 is assumed when none is given. Username and password are only needed if the server runs with --httpauth.")
        }

        Section {
            ServerFinderRow(kind: .torrServer, current: address, onScan: scan) { pick($0) }
        } header: {
            Text("On your network")
        }

        Section {
            HStack {
                statusView
                Spacer()
                // Prominent only while there is something to connect to.
                if connectNeeded {
                    Button("Connect") { connect() }
                        .buttonStyle(.borderedProminent)
                        .disabled(address.isEmpty || status == .testing)
                } else {
                    Button("Reconnect") { connect() }
                        .buttonStyle(.bordered)
                        .disabled(status == .testing)
                }
            }
        }
    }

    @ViewBuilder private var syncPage: some View {
        Section {
            Picker("Sync with", selection: Binding(get: { syncKind }, set: { choose($0) })) {
                Text("Off").tag(SyncKind.off)
                Text("Sync server").tag(SyncKind.server)
                Text("Google Drive").tag(SyncKind.drive)
                Text("WebDAV").tag(SyncKind.folder)
            }
            .pickerStyle(.segmented)
        } footer: {
            switch syncKind {
            case .off:
                Text("Progress stays on this iPad. To share it with your other devices, choose Google Drive, a sync server, or a folder in your cloud storage.")
            case .server:
                Text("The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given.")
            case .folder:
                Text("A folder in your own cloud storage, over WebDAV: Nextcloud, ownCloud, Yandex Disk, Koofr, a NAS. It's made if it isn't there, and each device keeps one small file in it. Use an app password where the service offers them. Other devices' changes show up within a minute or so.")
            case .drive:
                Text(DriveSyncRows.footer)
            }
        }

        switch syncKind {
        case .off:
            EmptyView()
        case .server:
            Section("Sync server") {
                LabeledContent("Address") {
                    TextField("Address", text: $syncAddress, prompt: Text("192.168.1.10:8095"))
                        .keyboardType(.URL).multilineTextAlignment(.trailing)
                }
                LabeledContent("Access token") {
                    SecureField("Access token", text: $syncToken, prompt: Text("Optional")).multilineTextAlignment(.trailing)
                }
            }
            Section("On your network") {
                ServerFinderRow(kind: .sync, current: syncAddress, onScan: scan) { pick($0) }
            }
        case .folder:
            Section("WebDAV folder") {
                LabeledContent("Folder") {
                    TextField("Folder", text: $folderAddress, prompt: Text("https://cloud.example.com/…/Player"))
                        .keyboardType(.URL).multilineTextAlignment(.trailing)
                }
                LabeledContent("User name") {
                    TextField("User name", text: $folderUser).multilineTextAlignment(.trailing)
                }
                LabeledContent("Password") {
                    SecureField("Password", text: $folderPassword, prompt: Text("Unchanged if empty")).multilineTextAlignment(.trailing)
                }
            }
        case .drive:
            Section("Google Drive") { DriveSyncRows() }
        }

        // Google Drive has its own buttons.
        if syncKind == .server || syncKind == .folder {
            Section {
                HStack {
                    switch syncTest {
                    case .testing: ProgressView()
                    case let .failed(message):
                        Label(message, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red).lineLimit(3)
                    default:
                        if model.syncKind == syncKind {
                            Label(model.syncState.description, systemImage: syncIcon).foregroundStyle(syncColor).lineLimit(2)
                        } else {
                            Text("Not in use yet: Save to switch to it").foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    Button("Sync Now") { Task { await model.syncNow() } }
                        .buttonStyle(.bordered)
                        .disabled(model.syncKind != syncKind || !model.syncOn)
                    if syncChanged {
                        Button("Save") { syncKind == .folder ? saveFolder() : saveSync() }
                            .buttonStyle(.borderedProminent)
                            .disabled(syncTest == .testing)
                    }
                }
            }
        }
    }

    @ViewBuilder private var languagesPage: some View {
        Section {
            Picker("Titles and descriptions", selection: Binding(get: { model.contentLanguage }, set: { model.contentLanguage = $0 })) {
                Text("Automatic").tag(String?.none)
                Divider()
                ForEach(Languages.codes, id: \.self) { Text(Languages.name($0)).tag(String?.some($0)) }
            }
        } header: {
            Text("Library")
        } footer: {
            Text("Titles and descriptions come from TMDB in the language you choose (Automatic follows this iPad).")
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
            Text("Playback")
        } footer: {
            Text("Used when a file has a track in that language. Automatic plays the file's default audio.")
        }
    }

    @ViewBuilder private var aboutPage: some View {
        Section("This device") {
            LabeledContent("Name", value: model.deviceName)
        }
        Section("About") {
            TMDBCredit()
            FFmpegCredit()
        }
    }

    /// The fields differ from what is connected, or the last attempt failed.
    private var connectNeeded: Bool {
        if case .failed = status { return true }
        return model.serverVersion == nil || address != model.serverAddress
            || username != model.username || password != model.currentPassword
    }

    /// Nothing to save when this kind is already in use with the same details.
    private var syncChanged: Bool {
        guard model.syncKind == syncKind else { return true }
        switch syncKind {
        case .server: return syncAddress != model.syncAddress || syncToken != model.currentSyncToken
        case .folder: return folderAddress != model.folderAddress || folderUser != model.folderUser || !folderPassword.isEmpty
        default: return false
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
        if syncAddress.isEmpty, model.syncKind == .off, sync.count == 1 { pick(sync[0]) }
    }

    private func pick(_ server: DiscoveredServer) {
        switch server.kind {
        case .torrServer:
            address = server.address
            connect()
        case .sync:
            syncKind = .server
            syncAddress = server.address
            saveSync()
        }
    }

    private func choose(_ kind: SyncKind) {
        syncKind = kind
        syncTest = .idle
        if kind == .off { Task { await model.turnSyncOff() } }
    }

    private func saveFolder() {
        syncTest = .testing
        Task {
            do {
                try await model.updateSyncFolder(address: folderAddress, user: folderUser,
                                                 password: folderPassword.isEmpty ? model.currentFolderPassword : folderPassword)
                syncTest = .idle
            } catch {
                syncTest = .failed(error.localizedDescription + AppModel.localNetworkHint(error))
            }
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
