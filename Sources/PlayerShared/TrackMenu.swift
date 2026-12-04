import SwiftUI

/// Audio and Subtitles choices with every track's full name ("LostFilm · Russian (Dolby
/// Digital 5.1)"); AVKit's own menu shows only the language, so several dubs look the same.
public struct TrackMenuContent: View {
    let controller: PlayerController

    public init(controller: PlayerController) { self.controller = controller }

    public var body: some View {
        Section("Audio") {
            ForEach(controller.audioTracks) { track in
                Toggle(track.name, isOn: Binding(get: { controller.selectedAudio == track.id },
                                                 set: { if $0 { controller.chooseAudio(track.id) } }))
            }
        }
        Section("Subtitles") {
            Toggle("Off", isOn: Binding(get: { controller.selectedSubtitle == nil },
                                        set: { if $0 { controller.chooseSubtitle(nil) } }))
            ForEach(controller.subtitleTracks) { track in
                Toggle(track.name, isOn: Binding(get: { controller.selectedSubtitle == track.id },
                                                 set: { if $0 { controller.chooseSubtitle(track.id) } }))
            }
        }
    }
}

/// The button for that menu, shown over the video while paused.
public struct TrackMenuButton: View {
    let controller: PlayerController

    public init(controller: PlayerController) { self.controller = controller }

    public var body: some View {
        if controller.audioTracks.count > 1 || !controller.subtitleTracks.isEmpty {
            Menu {
                TrackMenuContent(controller: controller)
            } label: {
                Label("Audio & Subtitles", systemImage: "captions.bubble")
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .background(.regularMaterial, in: Capsule())
            }
            .menuStyle(.button)
            .buttonStyle(.plain)
            .fixedSize()
            .environment(\.colorScheme, .dark)
        }
    }
}

/// Lets the Mac menu bar reach the player in the focused window.
public struct FocusedPlayerKey: FocusedValueKey {
    public typealias Value = PlayerController
}

extension FocusedValues {
    public var player: PlayerController? {
        get { self[FocusedPlayerKey.self] }
        set { self[FocusedPlayerKey.self] = newValue }
    }
}
