import PlayerCore
import SwiftUI

/// "Next episode" card shown over the end of an episode, with the countdown to playing it.
public struct NextEpisodeCard: View {
    let controller: PlayerController

    public init(controller: PlayerController) { self.controller = controller }

    public var body: some View {
        if let prompt = controller.nextPrompt, let next = controller.next {
            VStack(alignment: .leading, spacing: 10) {
                Text(heading(prompt)).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                Text(Torrent.episodeLabel(next.episodePath) ?? "Next episode").font(.title3.bold())
                Text(next.title).font(.caption).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                HStack(spacing: 10) {
                    Button { controller.playNext() } label: {
                        Label("Play Now", systemImage: "play.fill").frame(minWidth: 100)
                    }
                    .buttonStyle(.borderedProminent)
                    .keyboardShortcut(.defaultAction)
                    if case .countdown = prompt {
                        Button("Watch Credits") { controller.dismissNextPrompt() }
                            .buttonStyle(.bordered)
                    }
                }
                .padding(.top, 2)
            }
            .padding(16)
            .frame(width: 300, alignment: .leading)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
            .environment(\.colorScheme, .dark)
            .transition(.move(edge: .trailing).combined(with: .opacity))
        }
    }

    private func heading(_ prompt: PlayerController.NextPrompt) -> String {
        switch prompt {
        case let .countdown(n): "NEXT EPISODE IN \(n)"
        case .waiting: "NEXT EPISODE"
        }
    }
}
