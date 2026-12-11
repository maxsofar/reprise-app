import SwiftUI

/// The app icon as a progress bar: a pill track, a lavender gridded fill.
/// `fraction` nil: still waiting for numbers, so it breathes.
public struct LoadingBar: View {
    let fraction: Double?
    public init(fraction: Double?) { self.fraction = fraction }

    private let lavender = Color(red: 0.62, green: 0.56, blue: 0.93)

    public var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 30)) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            let shown = fraction.map { min(max($0, 0.04), 1) } ?? (0.12 + 0.1 * (sin(t * 2.2) + 1) / 2)
            GeometryReader { geo in
                let h = geo.size.height
                let width = geo.size.width
                let head = h + (width - h) * shown
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.12))
                    Capsule().strokeBorder(.white.opacity(0.1))
                    Capsule().fill(lavender)
                        .overlay(Grid(cell: h / 4).stroke(.white.opacity(0.22), lineWidth: 0.6).clipShape(Capsule()))
                        .overlay(Capsule().strokeBorder(.white.opacity(0.35), lineWidth: 0.8))
                        .frame(width: head)
                }
                .animation(.easeOut(duration: 0.6), value: fraction)
            }
        }
        .frame(height: 22)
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
