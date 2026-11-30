import SwiftUI
import PokepokeKit

/// The warm frosted-glass look shared by panels, chips and the input row.
enum Glass {
    static let wash = LinearGradient(colors: [Color(red: 0.36, green: 0.32, blue: 0.31).opacity(0.62),
                                              Color(red: 0.22, green: 0.19, blue: 0.19).opacity(0.72)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing)
    static let hairline = Color(red: 0.965, green: 0.89, blue: 0.855).opacity(0.6)
    static let accent = Color(red: 0.97, green: 0.66, blue: 0.78)
}

struct GlassFrame: ViewModifier {
    var radius: CGFloat = 22
    func body(content: Content) -> some View {
        content
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .background(Glass.wash, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(Glass.hairline, lineWidth: 0.6))
            .overlay(alignment: .topTrailing) { Spark().fill(Glass.hairline).frame(width: 9, height: 9).offset(x: -10, y: 8) }
            .overlay(alignment: .bottomLeading) { Spark().fill(Glass.hairline.opacity(0.7)).frame(width: 6, height: 6).offset(x: 10, y: -8) }
    }
}

extension View {
    func glassFrame(radius: CGFloat = 22) -> some View { modifier(GlassFrame(radius: radius)) }
}

/// A soft four-point star.
struct Spark: Shape {
    func path(in r: CGRect) -> Path {
        let c = CGPoint(x: r.midX, y: r.midY), rad = min(r.width, r.height) / 2, k = rad * 0.28
        var p = Path()
        p.move(to: CGPoint(x: c.x, y: c.y - rad))
        p.addQuadCurve(to: CGPoint(x: c.x + rad, y: c.y), control: CGPoint(x: c.x + k, y: c.y - k))
        p.addQuadCurve(to: CGPoint(x: c.x, y: c.y + rad), control: CGPoint(x: c.x + k, y: c.y + k))
        p.addQuadCurve(to: CGPoint(x: c.x - rad, y: c.y), control: CGPoint(x: c.x - k, y: c.y + k))
        p.addQuadCurve(to: CGPoint(x: c.x, y: c.y - rad), control: CGPoint(x: c.x - k, y: c.y - k))
        return p
    }
}

/// Shrinks a little while pressed and springs back.
struct PressScale: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.93 : 1)
            .animation(.spring(response: 0.28, dampingFraction: 0.45), value: configuration.isPressed)
    }
}

extension PokepokeKit.TouchTool {
    var symbol: String {
        switch self {
        case .hand: "hand.point.up.left"
        case .feather: "leaf"
        case .softWhip: "scribble"
        case .pinch: "hand.pinch"
        }
    }
}
