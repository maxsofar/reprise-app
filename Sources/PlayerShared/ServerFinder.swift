import PlayerCore
import SwiftUI

/// Settings row under an address field: finds servers of one kind on the local network and
/// fills the field when one is picked.
public struct ServerFinderRow: View {
    @Environment(AppModel.self) private var model
    let kind: DiscoveredServer.Kind
    let current: String
    let onScan: () -> Void
    let onPick: (DiscoveredServer) -> Void

    public init(kind: DiscoveredServer.Kind, current: String,
                onScan: @escaping () -> Void, onPick: @escaping (DiscoveredServer) -> Void) {
        self.kind = kind
        self.current = current
        self.onScan = onScan
        self.onPick = onPick
    }

    private var found: [DiscoveredServer] { model.discovered.filter { $0.kind == kind } }

    public var body: some View {
        ForEach(found) { server in
            let chosen = server.address == current
            Button { onPick(server) } label: {
                HStack {
                    Image(systemName: chosen ? "checkmark.circle.fill" : "network")
                        .foregroundStyle(chosen ? Color.green : Color.accentColor)
                    Text(server.address)
                    Text(server.detail).foregroundStyle(.secondary)
                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(chosen)
        }
        HStack {
            if model.isScanning {
                ProgressView().controlSize(.small)
                Text("Searching the network…").foregroundStyle(.secondary)
            } else if model.hasScanned && found.isEmpty {
                Text(kind == .torrServer ? "No TorrServer found on port 8090." : "No sync server found on port 8095.")
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Button("Find on Network", systemImage: "magnifyingglass", action: onScan)
                .buttonStyle(.borderless)
                .disabled(model.isScanning)
        }
    }
}
