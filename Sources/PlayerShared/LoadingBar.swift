import SwiftUI

/// The app icon as a progress bar: a pill track, a lavender gridded fill.
/// `fraction` nil: still waiting for numbers, so only a shimmer runs along the track.
public struct LoadingBar: View {
    let fraction: Double?
    public init(fraction: Double?) { self.fraction = fraction }

    private let lavender = Color(red: 0.62, green: 0.56, blue: 0.93)

    public var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 30)) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            let shown = fraction.map { min(max($0, 0.04), 1) } ?? 0.04
            let phase = (t / 1.8).truncatingRemainder(dividingBy: 1)
            GeometryReader { geo in
                let h = geo.size.height
                let width = geo.size.width
                let head = h + (width - h) * shown
                ZStack(alignment: .leading) {
                    // The track is cut into the panel: a deeper violet of the fill's own, shaded along the top edge, a faint lip below.
                    Capsule().fill(Color(red: 0.25, green: 0.21, blue: 0.45))
                    Capsule().strokeBorder(LinearGradient(colors: [Color(red: 0.13, green: 0.10, blue: 0.27).opacity(0.9), Color(red: 0.62, green: 0.56, blue: 0.93).opacity(0.3)], startPoint: .top, endPoint: .bottom), lineWidth: 1.5)
                    // The fill is a pane of glass resting in it: lit from above, its own shadow on the track.
                    Capsule()
                        .fill(LinearGradient(colors: [Color(red: 0.74, green: 0.69, blue: 0.98), lavender, Color(red: 0.50, green: 0.43, blue: 0.84)], startPoint: .top, endPoint: .bottom))
                        .overlay(Grid(cell: h / 4).stroke(.white.opacity(0.2), lineWidth: 0.6).clipShape(Capsule()))
                        .overlay(alignment: .top) {
                            Capsule().fill(LinearGradient(colors: [.white.opacity(0.5), .white.opacity(0)], startPoint: .top, endPoint: .bottom))
                                .frame(height: h * 0.45).padding(.horizontal, h * 0.2).padding(.top, 1.5)
                        }
                        .overlay(Capsule().strokeBorder(LinearGradient(colors: [.white.opacity(0.85), .white.opacity(0.15), .white.opacity(0.4)], startPoint: .top, endPoint: .bottom), lineWidth: 1))
                        .frame(width: head)
                        .shadow(color: .black.opacity(0.45), radius: 6, x: 2, y: 3)
                    // A soft highlight sweeping along: over the fill once there are numbers, over the whole track before.
                    let band = h * 4
                    LinearGradient(colors: [.clear, .white.opacity(fraction == nil ? 0.2 : 0.4), .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: band)
                        .offset(x: -band + phase * (width + band))
                        .frame(width: fraction == nil ? width : head, alignment: .leading)
                        .clipShape(Capsule())
                }
                .animation(.easeOut(duration: 0.6), value: fraction)
            }
        }
        .frame(height: 26)
        .accessibilityElement()
        .accessibilityLabel("Loading")
        .accessibilityValue(fraction.map { "\(Int($0 * 100)) percent" } ?? "")
    }

    private struct Grid: Shape {
        let cell: CGFloat
        func path(in rect: CGRect) -> Path {
            var p = Path()
            var x = rect.minX
            while x <= rect.maxX { p.move(to: CGPoint(x: x, y: rect.minY)); p.addLine(to: CGPoint(x: x, y: rect.maxY)); x += cell }
            var y = rect.minY
            while y <= rect.maxY { p.move(to: CGPoint(x: rect.minX, y: y)); p.addLine(to: CGPoint(x: rect.maxX, y: y)); y += cell }
            return p
        }
    }
}
