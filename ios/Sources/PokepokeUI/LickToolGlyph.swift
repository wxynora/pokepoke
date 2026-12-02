#if canImport(UIKit)
import SwiftUI

/// Fine line mouth and tongue at the same scale as the other touch tools.
struct LickToolGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: rect.minX + rect.width * x / 28, y: rect.minY + rect.height * y / 24)
        }
        var path = Path()
        path.move(to: p(8.5, 12))
        path.addQuadCurve(to: p(2.5, 7), control: p(4.2, 10.8))
        path.addCurve(to: p(14, 4.8), control1: p(8.5, 5.8), control2: p(9.7, 0.5))
        path.addCurve(to: p(25.5, 7), control1: p(18.5, 0.5), control2: p(20, 5.9))
        path.addQuadCurve(to: p(20.4, 11.9), control: p(23.7, 10.2))
        path.move(to: p(3, 7.2))
        path.addCurve(to: p(14, 8), control1: p(7.5, 8.5), control2: p(10, 6.7))
        path.addCurve(to: p(25, 7.2), control1: p(18.2, 6.7), control2: p(20.7, 8.5))

        path.move(to: p(8.5, 11.3))
        path.addCurve(to: p(14.9, 10.5), control1: p(8.5, 8.8), control2: p(12.7, 8.8))
        path.addCurve(to: p(20.3, 11.8), control1: p(17.4, 9), control2: p(20.4, 9.5))
        path.addLine(to: p(19.9, 16.6))
        path.addCurve(to: p(14.3, 22), control1: p(19.8, 19.9), control2: p(17.5, 22))
        path.addCurve(to: p(8.8, 16.8), control1: p(11.3, 22), control2: p(9.2, 19.9))
        path.closeSubpath()
        path.move(to: p(14.9, 10.6))
        path.addQuadCurve(to: p(14.4, 15.2), control: p(14.3, 12.9))
        return path
    }
}
#endif
