import Foundation

/// A 2D point. Image points are normalized: (0, 0) is the image's top-left, (1, 1) its bottom-right.
public struct Point: Hashable, Codable, Sendable {
    public var x: Double
    public var y: Double
    public init(_ x: Double, _ y: Double) { self.x = x; self.y = y }

    public static let zero = Point(0, 0)
    public static func + (a: Point, b: Point) -> Point { Point(a.x + b.x, a.y + b.y) }
    public static func - (a: Point, b: Point) -> Point { Point(a.x - b.x, a.y - b.y) }
    public static func * (a: Point, k: Double) -> Point { Point(a.x * k, a.y * k) }
    public var distanceSquared: Double { x * x + y * y }
    public var distance: Double { distanceSquared.squareRoot() }
    public var bounded: Point { Point(min(max(x, 0), 1), min(max(y, 0), 1)) }
}

/// An axis-aligned box.
public struct Box: Hashable, Codable, Sendable {
    public var left, top, right, bottom: Double
    public init(left: Double, top: Double, right: Double, bottom: Double) {
        self.left = left; self.top = top; self.right = right; self.bottom = bottom
    }
    public var width: Double { right - left }
    public var height: Double { bottom - top }
    public var center: Point { Point((left + right) / 2, (top + bottom) / 2) }
    public func contains(_ p: Point) -> Bool { p.x >= left && p.x <= right && p.y >= top && p.y <= bottom }
    /// Screen point -> normalized point inside this box.
    public func normalize(_ p: Point) -> Point { Point((p.x - left) / width, (p.y - top) / height) }
    /// Normalized point -> screen point inside this box.
    public func denormalize(_ p: Point) -> Point { Point(left + p.x * width, top + p.y * height) }

    /// Where an image of the given size lands when it covers (center-crops into) a surface.
    public static func cover(surfaceWidth: Double, surfaceHeight: Double, imageWidth: Double?, imageHeight: Double?) -> Box {
        guard let iw = imageWidth, let ih = imageHeight, iw > 0, ih > 0 else {
            return Box(left: 0, top: 0, right: surfaceWidth, bottom: surfaceHeight)
        }
        let scale = max(surfaceWidth / iw, surfaceHeight / ih)
        let w = iw * scale, h = ih * scale
        let l = (surfaceWidth - w) / 2, t = (surfaceHeight - h) / 2
        return Box(left: l, top: t, right: l + w, bottom: t + h)
    }
}
