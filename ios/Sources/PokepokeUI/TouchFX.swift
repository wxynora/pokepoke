#if canImport(UIKit)
import SwiftUI
import UIKit
import PokepokeKit

/// Transient visual marks are intentionally not persisted; Android also lets them fade over one interaction session.
struct TouchSkinMark: Identifiable {
    let id = UUID()
    let points: [CGPoint] // normalized image coordinates
    let blush: Bool
    let strength: CGFloat
    let born: Date
    let angle: Angle
    var selfPinch = false
}

struct TouchParticle: Identifiable {
    let id = UUID()
    let origin: CGPoint // normalized image coordinates
    let born: Date
    let color: Color
    let count: Int
}

private let skinLife: TimeInterval = 45

func makeBlushMark(at point: CGPoint, bounds: Box, regions: [TouchRegion], strength: CGFloat, selfPinch: Bool = false) -> TouchSkinMark? {
    let normalized = Point((Double(point.x) - bounds.left) / bounds.width, (Double(point.y) - bounds.top) / bounds.height).bounded
    guard regions.contains(where: { $0.shape.contains(normalized) }) else { return nil }
    return TouchSkinMark(points: [CGPoint(x: CGFloat(normalized.x), y: CGFloat(normalized.y))], blush: true, strength: strength, born: Date(), angle: .degrees(Double.random(in: -25...25)), selfPinch: selfPinch)
}

func makeWhipMark(path: [CGPoint], bounds: Box, regions: [TouchRegion], strength: CGFloat) -> TouchSkinMark? {
    guard !path.isEmpty, bounds.width > 0, bounds.height > 0 else { return nil }
    let source = path.count > 1 ? path : lashStreak(at: path[0], length: 60 + 22 * strength, angle: -28)
    let normalized = source.map { CGPoint(x: CGFloat((Double($0.x) - bounds.left) / bounds.width), y: CGFloat((Double($0.y) - bounds.top) / bounds.height)) }
        .filter { point in
            let p = Point(Double(point.x), Double(point.y))
            return regions.contains(where: { $0.shape.contains(p) })
        }
    guard !normalized.isEmpty else { return nil }
    return TouchSkinMark(points: normalized, blush: false, strength: strength, born: Date(), angle: .zero)
}

private func lashStreak(at hit: CGPoint, length: CGFloat, angle: Double) -> [CGPoint] {
    let radians = angle * .pi / 180
    let dx = CGFloat(cos(radians)) * length / 2
    let dy = CGFloat(sin(radians)) * length / 2
    let start = CGPoint(x: hit.x - dx, y: hit.y - dy)
    let end = CGPoint(x: hit.x + dx, y: hit.y + dy)
    let bend = CGPoint(x: -dy * 0.13, y: dx * 0.13)
    return (0...10).map { index in
        let t = CGFloat(index) / 10
        let curve = CGPoint(x: bend.x * 4 * t * (1 - t), y: bend.y * 4 * t * (1 - t))
        return CGPoint(x: start.x + (end.x - start.x) * t + curve.x, y: start.y + (end.y - start.y) * t + curve.y)
    }
}

struct SelfTouchPlayback {
    let region: TouchRegion
    let anchor: CGPoint
    let motion: SelfTouchMotion
    let startedAt: Date

    func render(image: UIImage, box: Box, size: CGSize) -> some View {
        TimelineView(.animation(minimumInterval: 1.0 / 60)) { timeline in
            let pose = motion.sample(at: timeline.date.timeIntervalSince(startedAt))
            let finger = CGPoint(x: anchor.x + CGFloat(pose.offset.x), y: anchor.y + CGFloat(pose.offset.y))
            JellyImage(image: image, bounds: box, regions: [region], anchor: anchor, finger: finger,
                       strength: CGFloat(pose.strength), squeeze: CGFloat(pose.squeeze), actionRadius: CGFloat(motion.radius))
                .frame(width: size.width, height: size.height)
        }
    }
}

/// A grid/triangle renderer. Each small image triangle gets an affine source→destination transform, so the painted
/// region visibly squishes and follows the finger while the rest of the photo stays still.
struct JellyImage: View, Animatable {
    let image: UIImage
    let bounds: Box
    let regions: [TouchRegion]
    let anchor: CGPoint?
    var finger: CGPoint?
    var strength: CGFloat
    let squeeze: CGFloat
    var actionRadius: CGFloat? = nil

    var animatableData: AnimatablePair<CGFloat, AnimatablePair<CGFloat, CGFloat>> {
        get { AnimatablePair(strength, AnimatablePair(finger?.x ?? 0, finger?.y ?? 0)) }
        set {
            strength = newValue.first
            if finger != nil { finger = CGPoint(x: newValue.second.first, y: newValue.second.second) }
        }
    }

    var body: some View {
        Canvas { context, size in
            let resolved = context.resolve(Image(uiImage: image))
            drawJelly(context: &context, image: resolved, size: size, bounds: bounds, regions: regions, anchor: anchor, finger: finger, strength: strength, squeeze: squeeze, actionRadius: actionRadius)
        }
        .contentShape(Rectangle())
    }
}

private func drawJelly(
    context: inout GraphicsContext,
    image: GraphicsContext.ResolvedImage,
    size: CGSize,
    bounds: Box,
    regions: [TouchRegion],
    anchor: CGPoint?,
    finger: CGPoint?,
    strength: CGFloat,
    squeeze: CGFloat,
    actionRadius: CGFloat?
) {
    guard let anchor, let finger, strength > 0, bounds.width > 0, bounds.height > 0 else {
        context.draw(image, in: CGRect(x: CGFloat(bounds.left), y: CGFloat(bounds.top), width: CGFloat(bounds.width), height: CGFloat(bounds.height)))
        return
    }
    let columns = actionRadius == nil ? 18 : 32
    let rows = max(10, Int(CGFloat(columns) * CGFloat(bounds.height / bounds.width)))
    let radius = actionRadius ?? max(80, min(size.width, size.height) * 0.24)
    func vertex(_ i: Int, _ j: Int) -> CGPoint {
        CGPoint(x: CGFloat(bounds.left) + CGFloat(i) / CGFloat(columns) * CGFloat(bounds.width), y: CGFloat(bounds.top) + CGFloat(j) / CGFloat(rows) * CGFloat(bounds.height))
    }
    func displaced(_ point: CGPoint) -> CGPoint {
        let dx = point.x - anchor.x, dy = point.y - anchor.y
        let distance = hypot(dx, dy)
        guard distance < radius else { return point }
        let radial = 1 - distance / radius
        let falloff = radial * radial * (3 - 2 * radial)
        let normalized = Point((Double(point.x) - bounds.left) / bounds.width, (Double(point.y) - bounds.top) / bounds.height)
        let inside = regions.contains(where: { $0.shape.contains(normalized) })
        let weight = inside ? 1 : falloff * (actionRadius == nil ? 0.18 : 0.05)
        return CGPoint(
            x: point.x + (finger.x - anchor.x) * falloff * weight * strength * 0.52 - dx * squeeze * falloff * weight * strength,
            y: point.y + (finger.y - anchor.y) * falloff * weight * strength * 0.52 - dy * squeeze * falloff * weight * strength
        )
    }
    let imageRect = CGRect(x: bounds.left, y: bounds.top, width: bounds.width, height: bounds.height)
    context.draw(image, in: imageRect)
    var source = (0...columns).map { vertex($0, 0) }
    var destination = source.map(displaced)
    for j in 0..<rows {
        let next = (0...columns).map { vertex($0, j + 1) }
        let nextDestination = next.map(displaced)
        for i in 0..<columns {
            let s00 = source[i], s10 = source[i + 1], s01 = next[i], s11 = next[i + 1]
            let d00 = destination[i], d10 = destination[i + 1], d01 = nextDestination[i], d11 = nextDestination[i + 1]
            guard s00 != d00 || s10 != d10 || s01 != d01 || s11 != d11 else { continue }
            drawTriangle(context: &context, image: image, source: [s00, s10, s11], destination: [d00, d10, d11], bounds: imageRect)
            drawTriangle(context: &context, image: image, source: [s00, s11, s01], destination: [d00, d11, d01], bounds: imageRect)
        }
        source = next
        destination = nextDestination
    }
}

private func drawTriangle(context: inout GraphicsContext, image: GraphicsContext.ResolvedImage, source: [CGPoint], destination: [CGPoint], bounds: CGRect) {
    guard source.count == 3, destination.count == 3 else { return }
    var path = Path(); path.move(to: destination[0]); path.addLine(to: destination[1]); path.addLine(to: destination[2]); path.closeSubpath()
    let transform = affine(from: source, to: destination)
    context.drawLayer { layer in
        layer.clip(to: path)
        layer.concatenate(transform)
        layer.draw(image, in: bounds)
    }
}

private func affine(from source: [CGPoint], to destination: [CGPoint]) -> CGAffineTransform {
    let x1 = source[0].x, y1 = source[0].y, x2 = source[1].x, y2 = source[1].y, x3 = source[2].x, y3 = source[2].y
    let dx1 = destination[0].x, dy1 = destination[0].y, dx2 = destination[1].x, dy2 = destination[1].y, dx3 = destination[2].x, dy3 = destination[2].y
    let det = x1 * (y2 - y3) + x2 * (y3 - y1) + x3 * (y1 - y2)
    guard abs(det) > 0.0001 else { return .identity }
    let a = (dx1 * (y2 - y3) + dx2 * (y3 - y1) + dx3 * (y1 - y2)) / det
    let c = (dx1 * (x3 - x2) + dx2 * (x1 - x3) + dx3 * (x2 - x1)) / det
    let tx = (dx1 * (x2 * y3 - x3 * y2) + dx2 * (x3 * y1 - x1 * y3) + dx3 * (x1 * y2 - x2 * y1)) / det
    let b = (dy1 * (y2 - y3) + dy2 * (y3 - y1) + dy3 * (y1 - y2)) / det
    let d = (dy1 * (x3 - x2) + dy2 * (x1 - x3) + dy3 * (x2 - x1)) / det
    let ty = (dy1 * (x2 * y3 - x3 * y2) + dy2 * (x3 * y1 - x1 * y3) + dy3 * (x1 * y2 - x2 * y1)) / det
    return CGAffineTransform(a: a, b: b, c: c, d: d, tx: tx, ty: ty)
}

struct TouchEffectsOverlay: View {
    let bounds: Box
    let marks: [TouchSkinMark]
    let particles: [TouchParticle]
    let kisses: [CGPoint]

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0)) { timeline in
            Canvas { context, _ in
                drawMarks(context: &context, date: timeline.date)
                drawParticles(context: &context, date: timeline.date)
                drawKisses(context: &context)
            }
            .allowsHitTesting(false)
        }
    }

    private func drawMarks(context: inout GraphicsContext, date: Date) {
        for mark in marks {
            let age = date.timeIntervalSince(mark.born)
            guard age >= 0, age < skinLife else { continue }
            let bloom = min(1, age / 0.28)
            let life = max(0, 1 - age / skinLife)
            let alpha = CGFloat(bloom * bloom * (3 - 2 * bloom)) * CGFloat(life * life * (3 - 2 * life))
            guard alpha > 0 else { continue }
            context.blendMode = .multiply
            if mark.blush, let p = mark.points.first {
                let center = bounds.screenPoint(Point(Double(p.x), Double(p.y)))
                let radius = mark.selfPinch ? 22 + 6 * mark.strength : 17 + 5 * mark.strength
                let rect = CGRect(x: center.x - radius, y: center.y - radius * 0.75, width: radius * 2, height: radius * 1.5)
                context.fill(Path(ellipseIn: rect), with: .radialGradient(Gradient(colors: [Color(red: 0.78, green: 0.12, blue: 0.25).opacity(Double(min(0.60, 0.42 * alpha * mark.strength))), Color.clear]), center: center, startRadius: 0, endRadius: radius))
                if mark.selfPinch {
                    context.blendMode = .normal
                    let tint = Color(red: 0.79, green: 0.46, blue: 0.53).opacity(Double(0.18 * alpha * mark.strength))
                    context.fill(Path(ellipseIn: rect), with: .radialGradient(
                        Gradient(colors: [tint, .clear]), center: center, startRadius: 0, endRadius: radius
                    ))
                }
            } else {
                var path = Path()
                for (index, point) in mark.points.enumerated() {
                    let screen = bounds.screenPoint(Point(Double(point.x), Double(point.y)))
                    if index == 0 { path.move(to: screen) } else { path.addLine(to: screen) }
                }
                context.stroke(path, with: .color(Color(red: 0.65, green: 0.03, blue: 0.15).opacity(Double(0.58 * alpha))), style: StrokeStyle(lineWidth: CGFloat(4 + 2 * mark.strength), lineCap: .round, lineJoin: .round))
                context.stroke(path, with: .color(Color(red: 0.82, green: 0.18, blue: 0.28).opacity(Double(0.3 * alpha))), style: StrokeStyle(lineWidth: CGFloat(13 + 4 * mark.strength), lineCap: .round, lineJoin: .round))
            }
        }
        context.blendMode = .normal
    }

    private func drawParticles(context: inout GraphicsContext, date: Date) {
        for particle in particles {
            let t = date.timeIntervalSince(particle.born) / 0.8
            guard t >= 0, t < 1 else { continue }
            let origin = bounds.screenPoint(Point(Double(particle.origin.x), Double(particle.origin.y)))
            for index in 0..<particle.count {
                let angle = CGFloat(index) / CGFloat(max(1, particle.count)) * .pi * 2
                let distance = CGFloat(8 + 44 * easeOut(CGFloat(t)))
                let point = CGPoint(x: origin.x + cos(angle) * distance, y: origin.y + sin(angle) * distance)
                let size = CGFloat(3.5 * (1 - t))
                context.fill(Path(ellipseIn: CGRect(x: point.x - size, y: point.y - size, width: size * 2, height: size * 2)), with: .color(particle.color.opacity(1 - t)))
            }
        }
    }

    private func drawKisses(context: inout GraphicsContext) {
        for point in kisses {
            let center = bounds.screenPoint(Point(Double(point.x), Double(point.y)))
            let width: CGFloat = 23
            var lips = Path()
            lips.move(to: CGPoint(x: center.x - width, y: center.y))
            lips.addCurve(to: CGPoint(x: center.x, y: center.y - 3), control1: CGPoint(x: center.x - 13, y: center.y - 10), control2: CGPoint(x: center.x - 5, y: center.y - 8))
            lips.addCurve(to: CGPoint(x: center.x + width, y: center.y), control1: CGPoint(x: center.x + 5, y: center.y - 8), control2: CGPoint(x: center.x + 13, y: center.y - 10))
            lips.addCurve(to: CGPoint(x: center.x, y: center.y + 5), control1: CGPoint(x: center.x + 12, y: center.y + 9), control2: CGPoint(x: center.x - 12, y: center.y + 9))
            lips.closeSubpath()
            context.fill(lips, with: .color(Color(red: 0.95, green: 0.35, blue: 0.53).opacity(0.62)))
            context.stroke(lips, with: .color(Color.white.opacity(0.58)), style: StrokeStyle(lineWidth: 0.8))
            let spark = Spark().path(in: CGRect(x: center.x + 18, y: center.y - 21, width: 10, height: 10))
            context.fill(spark, with: .color(Color.white.opacity(0.86)))
        }
    }

    private func easeOut(_ x: CGFloat) -> CGFloat { 1 - (1 - x) * (1 - x) }
}

private extension Box {
    func screenPoint(_ point: Point) -> CGPoint { CGPoint(x: CGFloat(left + point.x * width), y: CGFloat(top + point.y * height)) }
}
#endif
