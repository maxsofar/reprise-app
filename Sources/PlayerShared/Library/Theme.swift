import PlayerCore
import SwiftUI

/// The library's look: dark and artwork-first, like a cinema lobby rather than a file browser.
public enum Palette {
    public static let background = Color(red: 0.047, green: 0.051, blue: 0.063)
    public static let raised = Color.white.opacity(0.06)
    public static let hover = Color.white.opacity(0.09)
    public static let hairline = Color.white.opacity(0.08)
}

/// Gutters, so every screen lines up on the same left edge.
public enum Layout {
    #if os(macOS)
    public static let gutter: CGFloat = 36
    #else
    public static let gutter: CGFloat = 28
    #endif
}

// MARK: Environment

/// How a screen starts playback: a new window on the Mac, full screen on the iPad.
public struct PlayAction {
    let action: (PlayRequest) -> Void
    public init(_ action: @escaping (PlayRequest) -> Void) { self.action = action }
    public func callAsFunction(_ request: PlayRequest) { action(request) }
}

extension EnvironmentValues {
    @Entry public var play = PlayAction { _ in }
    /// Width of the Mac's glass sidebar where it lies over the page; rows scroll on under it.
    @Entry public var sidebarCover: CGFloat = 0
}

/// Navigation to a title's page.
public struct TitleRoute: Hashable, Sendable {
    public let hash: String
    public init(hash: String) { self.hash = hash }
}

// MARK: Buttons

/// White pill: the one thing to press on a screen.
public struct PrimaryButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(.black)
            .padding(.horizontal, 22).padding(.vertical, 11)
            .background(Capsule().fill(.white.opacity(configuration.isPressed ? 0.75 : 1)))
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
            .contentShape(Capsule())
    }
}

/// Frosted pill for everything else on a header.
public struct SecondaryButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(.white)
            .padding(.horizontal, 18).padding(.vertical, 11)
            .background(.ultraThinMaterial, in: Capsule())
            .overlay(Capsule().strokeBorder(Palette.hairline))
            .opacity(configuration.isPressed ? 0.7 : 1)
            .contentShape(Capsule())
    }
}

/// Artwork cards: lift under the pointer, sink when pressed.
public struct CardButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        CardBody(configuration: configuration)
    }

    private struct CardBody: View {
        let configuration: Configuration
        @State private var hovering = false

        var body: some View {
            configuration.label
                .scaleEffect(configuration.isPressed ? 0.97 : hovering ? 1.035 : 1)
                .shadow(color: .black.opacity(hovering ? 0.5 : 0), radius: 14, y: 8)
                .animation(.spring(response: 0.3, dampingFraction: 0.75), value: hovering)
                .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
                .onHover { hovering = $0 }
                .contentShape(Rectangle())
        }
    }
}

// MARK: Small pieces

/// "4K", "Dolby Vision": outlined, small caps, like the labels on a disc case.
public struct QualityBadge: View {
    let text: String
    public init(_ text: String) { self.text = text }

    public var body: some View {
        Text(text)
            .font(.caption2.weight(.bold))
            .textCase(.uppercase)
            .tracking(0.4)
            .foregroundStyle(.secondary)
            .padding(.horizontal, 6).padding(.vertical, 2.5)
            .overlay(RoundedRectangle(cornerRadius: 4).strokeBorder(.secondary.opacity(0.6), lineWidth: 1))
    }
}

/// A slim progress track that reads on top of artwork.
public struct ThinProgress: View {
    let value: Double
    public init(_ value: Double) { self.value = value }

    public var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.25))
                Capsule().fill(.white).frame(width: max(4, geo.size.width * min(max(value, 0), 1)))
            }
        }
        .frame(height: 4)
    }
}

/// A backdrop or poster that fills its frame, with a soft placeholder while it loads.
public struct Artwork: View {
    let url: URL?
    public init(_ url: URL?) { self.url = url }

    public var body: some View {
        Rectangle()
            .fill(LinearGradient(colors: [Color(white: 0.16), Color(white: 0.09)], startPoint: .top, endPoint: .bottom))
            .overlay {
                AsyncImage(url: url, transaction: Transaction(animation: .easeOut(duration: 0.25))) { phase in
                    if let image = phase.image { image.resizable().scaledToFill() }
                }
            }
            .clipped()
    }
}

/// "1 h 12 min left", "32 min left".
public func timeLeft(_ seconds: Double) -> String {
    let minutes = max(1, Int((seconds / 60).rounded()))
    return minutes >= 60 ? "\(minutes / 60) h \(minutes % 60) min left" : "\(minutes) min left"
}

extension TitleInfo {
    /// Backdrop at card size: TMDB serves w780 as well as w1280.
    public var cardBackdropURL: URL? {
        backdropURL.flatMap { URL(string: $0.absoluteString.replacingOccurrences(of: "/w1280/", with: "/w780/")) }
    }
}

extension View {
    /// A soft dark band behind the window's toolbar, so its buttons stay legible over artwork.
    public func toolbarScrim() -> some View {
        overlay(alignment: .top) {
            LinearGradient(colors: [.black.opacity(0.55), .clear], startPoint: .top, endPoint: .bottom)
                .frame(height: 90)
                .ignoresSafeArea()
                .allowsHitTesting(false)
        }
    }
}

extension View {
    /// Lets header artwork carry on, mirrored and blurred, under the Mac's glass sidebar.
    @ViewBuilder public func extendsUnderSidebar() -> some View {
        if #available(macOS 26, iOS 26, *) {
            backgroundExtensionEffect()
        } else {
            self
        }
    }

    /// Liquid Glass in a capsule where the system has it, frosted material before that.
    @ViewBuilder public func glassCapsule() -> some View {
        if #available(macOS 26, iOS 26, *) {
            glassEffect(.regular.interactive(), in: Capsule())
        } else {
            background(.ultraThinMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(.white.opacity(0.1)))
        }
    }
}

