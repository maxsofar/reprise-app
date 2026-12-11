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
            let shown = fraction.map { min(max($0, 0.04), 1) } ?? 0
            let phase = (t / 1.8).truncatingRemainder(dividingBy: 1)
            GeometryReader { geo in
                let h = geo.size.height
                let width = geo.size.width
                let head = h + (width - h) * shown
                // No numbers from the server yet: no invented progress, a short pane just glides along the track.
                let sw = max(h * 3, width * 0.3)
                let ease = phase * phase * (3 - 2 * phase)
                let fillWidth = fraction == nil ? sw : head
                let fillX = fraction == nil ? -sw + ease * (width + sw) : 0
                ZStack(alignment: .leading) {
                    // The track: pale violet with the grid, cut into the surface (shaded along its top edge).
                    Capsule().fill(Color(red: 0.79, green: 0.75, blue: 0.96))
                        .overlay(Grid(cell: h / 4).stroke(Color(red: 0.5, green: 0.43, blue: 0.82).opacity(0.32), lineWidth: 0.7).clipShape(Capsule()))
                        .overlay(Capsule().strokeBorder(LinearGradient(colors: [Color(red: 0.38, green: 0.31, blue: 0.7).opacity(0.75), .clear], startPoint: .top, endPoint: .center), lineWidth: 3))
                        .overlay(Capsule().strokeBorder(LinearGradient(colors: [.clear, .white.opacity(0.55)], startPoint: .center, endPoint: .bottom), lineWidth: 1))
                        .clipShape(Capsule())
                    // The fill: a deeper violet pane lying on it, the grid showing through, a shadow beneath.
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(LinearGradient(colors: [Color(red: 0.55, green: 0.48, blue: 0.87), Color(red: 0.62, green: 0.56, blue: 0.92)], startPoint: .top, endPoint: .bottom).opacity(0.93))
                            .overlay(Grid(cell: h / 4).stroke(.white.opacity(0.2), lineWidth: 0.7).clipShape(Capsule()))
                            .overlay(Capsule().strokeBorder(LinearGradient(colors: [Color(red: 0.36, green: 0.29, blue: 0.68).opacity(0.7), .clear], startPoint: .top, endPoint: .init(x: 0.5, y: 0.3)), lineWidth: 3).clipShape(Capsule()))
                            .overlay(Capsule().strokeBorder(LinearGradient(colors: [.white.opacity(0.45), .white.opacity(0.1), .white.opacity(0.5)], startPoint: .top, endPoint: .bottom), lineWidth: 1))
                            .frame(width: fillWidth)
                            .shadow(color: Color(red: 0.2, green: 0.15, blue: 0.45).opacity(0.4), radius: 5, x: 1, y: 3)
                            .offset(x: fillX)
                    }
                    .frame(width: width, alignment: .leading)
                    .mask { if fraction == nil { Capsule() } else { Rectangle().padding(-30) } }
                    // A soft highlight sweeping along the fill once there are numbers.
                    if fraction != nil {
                        let band = h * 4
                        LinearGradient(colors: [.clear, .white.opacity(0.4), .clear], startPoint: .leading, endPoint: .trailing)
                            .frame(width: band)
                            .offset(x: -band + phase * (width + band))
                            .frame(width: head, alignment: .leading)
                            .clipShape(Capsule())
                    }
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
