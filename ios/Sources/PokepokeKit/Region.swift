import Foundation

/// A named, painted part of the touch image ("left cheek", "hand" …).
public struct TouchRegion: Hashable, Codable, Sendable {
    public var name: String
    public var shape: TouchShape
    public init(name: String, shape: TouchShape) { self.name = name; self.shape = shape }
}

public enum TouchShape: Hashable, Codable, Sendable {
    case rectangle(Box)
    case paint([TouchStroke])

    public func contains(_ p: Point) -> Bool {
        switch self {
        case .rectangle(let b): b.contains(p)
        case .paint(let strokes): strokes.contains { $0.contains(p) }
        }
    }

    /// Rough centre (normalized image coordinates), used for the on-image label.
    public var labelPoint: Point {
        switch self {
        case .rectangle(let b): return b.center
        case .paint(let strokes):
            let pts = strokes.flatMap(\.points)
            guard !pts.isEmpty else { return Point(0.5, 0.5) }
            let n = Double(pts.count)
            return Point(pts.map(\.x).reduce(0, +) / n, pts.map(\.y).reduce(0, +) / n)
        }
    }
}

/// One brush stroke. Points and radius are fractions of the displayed image size, so the brush is an ellipse in normalized space.
public struct TouchStroke: Hashable, Codable, Sendable {
    public var points: [Point]
    public var radius: Point
    public init(points: [Point], radius: Point) { self.points = points; self.radius = radius }

    public func contains(_ p: Point) -> Bool {
        guard let first = points.first else { return false }
        func rel(_ s: Point) -> Point { Point((p.x - s.x) / radius.x, (p.y - s.y) / radius.y) }
        var prev = rel(first)
        if prev.distanceSquared <= 1 { return true }
        for s in points.dropFirst() {
            let cur = rel(s)
            let seg = cur - prev
            let len2 = seg.distanceSquared
            if len2 > 0 {
                let t = min(max(-(prev.x * seg.x + prev.y * seg.y) / len2, 0), 1)
                if (prev + seg * t).distanceSquared <= 1 { return true }
            }
            prev = cur
        }
        return false
    }
}

extension Array where Element == TouchRegion {
    /// The topmost (last painted) region under a point, if any.
    public func regionName(at p: Point) -> String? { last { $0.shape.contains(p) }?.name }
}
