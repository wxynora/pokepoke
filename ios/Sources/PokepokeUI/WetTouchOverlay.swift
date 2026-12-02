#if canImport(UIKit)
import SwiftUI
import UIKit

/// Texture aligned to the contact path. Runoff starts at several points on longer strokes.
struct WetTouchStroke: Identifiable {
    static let lifetime: TimeInterval = 17.5
    let id = UUID()
    let released: Date
    fileprivate let ribbon: WetRibbon
    fileprivate let runoffs: [WetRunoff]

    init(points: [CGPoint], released: Date = Date()) {
        self.released = released
        let ribbon = WetRibbon(points)
        self.ribbon = ribbon
        let sites: [CGFloat]
        switch ribbon.length {
        case ..<34: sites = []
        case ..<68: sites = [0.55]
        case ..<102: sites = [0.28, 0.62]
        default: sites = [0.231, 0.55, 0.757]
        }
        runoffs = sites.enumerated().map { index, fraction in
            let origin = ribbon.point(at: fraction)
            let central = index == sites.count / 2
            let fall = min(55, max(8, ribbon.length * (central ? 0.34 : index == 0 ? 0.17 : 0.23)))
            let drift = fall * (central ? 0.08 : -0.09)
            let points = (0...14).map { index -> CGPoint in
                let t = CGFloat(index) / 14
                return CGPoint(x: origin.x + drift * t * t, y: origin.y + 0.5 + fall * t)
            }
            return WetRunoff(
                ribbon: WetRibbon(points), delay: central ? 0.17 : 0.33 + Double(index) * 0.18,
                travel: central ? 1.55 : 1.24 + Double(index) * 0.10, opacity: central ? 0.94 : 0.76
            )
        }
    }
}

private struct WetRunoff {
    let ribbon: WetRibbon
    let delay, travel: Double
    let opacity: CGFloat
}

private struct WetRibbon {
    let points: [CGPoint]
    let distances: [CGFloat]
    var length: CGFloat { distances.last ?? 0 }

    init(_ points: [CGPoint]) {
        var unique: [CGPoint] = []
        var distances: [CGFloat] = []
        for point in points {
            if let last = unique.last {
                let step = hypot(point.x - last.x, point.y - last.y)
                if step < 0.1 { continue }
                distances.append((distances.last ?? 0) + step)
            } else {
                distances.append(0)
            }
            unique.append(point)
        }
        self.points = unique
        self.distances = distances
    }

    func point(at fraction: CGFloat) -> CGPoint {
        guard points.count > 1 else { return points.first ?? .zero }
        let distance = length * fraction
        if distance <= 0 { return points[0] }
        var end = distances.count - 1
        var start = 1
        while start < end {
            let middle = (start + end) / 2
            if distances[middle] < distance { start = middle + 1 }
            else { end = middle }
        }
        let blend = (distance - distances[end - 1]) / (distances[end] - distances[end - 1])
        let a = points[end - 1], b = points[end]
        return CGPoint(x: a.x + (b.x - a.x) * blend, y: a.y + (b.y - a.y) * blend)
    }
}

struct WetTouchOverlay: View {
    let active: [CGPoint]
    let strokes: [WetTouchStroke]

    private static let strips: [CGImage] = {
        guard let url = Bundle.module.url(forResource: "touch_wet_material", withExtension: "png"),
              let image = UIImage(contentsOfFile: url.path)?.cgImage else { return [] }
        let count = 48
        return (0..<count).compactMap { index in
            let y = image.height * index / count, end = image.height * (index + 1) / count
            return image.cropping(to: CGRect(x: 0, y: y, width: image.width, height: end - y))
        }
    }()

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: strokes.isEmpty)) { timeline in
            Canvas { context, _ in
                context.withCGContext { canvas in
                    for stroke in strokes {
                        let age = max(0, timeline.date.timeIntervalSince(stroke.released))
                        let t = CGFloat(min(1, age / WetTouchStroke.lifetime))
                        let wetness = 1 - t * t * (3 - 2 * t)
                        draw(stroke.ribbon, on: canvas, opacity: wetness)
                        for runoff in stroke.runoffs where age > runoff.delay {
                            let progress = CGFloat(min(1, (age - runoff.delay) / runoff.travel))
                            draw(runoff.ribbon, on: canvas, opacity: wetness * runoff.opacity, flowing: true,
                                 growth: progress * progress * (1.5 - 0.5 * progress))
                        }
                    }
                    draw(WetRibbon(active), on: canvas, opacity: 1)
                }
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func draw(_ ribbon: WetRibbon, on canvas: CGContext, opacity: CGFloat, flowing: Bool = false, growth: CGFloat = 1) {
        guard opacity > 0.005, let start = ribbon.points.first else { return }
        canvas.saveGState()
        defer { canvas.restoreGState() }
        canvas.setAlpha(opacity)
        if ribbon.length < 1 {
            canvas.setFillColor(UIColor.white.withAlphaComponent(0.32).cgColor)
            canvas.fillEllipse(in: CGRect(x: start.x - 1.1, y: start.y - 0.8, width: 2.2, height: 1.6))
            return
        }
        let count = min(104, max(4, Int(ribbon.length * growth / 2.8)))
        var a = start
        for index in 0..<count {
            let fraction = CGFloat(index + 1) / CGFloat(count)
            let b = ribbon.point(at: fraction * growth)
            let distance = hypot(b.x - a.x, b.y - a.y)
            defer { a = b }
            guard distance > 0.01, !Self.strips.isEmpty else { continue }
            let texture = Self.strips[min(Self.strips.count - 1, index * Self.strips.count / count)]
            let t = (CGFloat(index) + 0.5) / CGFloat(count)
            let edge = max(0.14, min(1, t * 8, (1 - t) * 8))
            let undulation = 0.88 + 0.14 * sin(16 * t) + 0.09 * sin(32 * t + 0.8)
            let width = (flowing ? 5.1 : 5.9) * edge * undulation
            canvas.saveGState()
            canvas.translateBy(x: a.x, y: a.y)
            canvas.rotate(by: atan2(b.y - a.y, b.x - a.x) - .pi / 2)
            canvas.draw(texture, in: CGRect(x: -width / 2, y: -0.07, width: width, height: distance + 0.14))
            canvas.restoreGState()
        }
    }
}
#endif
