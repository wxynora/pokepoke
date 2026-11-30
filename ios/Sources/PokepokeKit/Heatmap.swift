import Foundation

/// One recorded touch on an image (normalized point), kept on the device only.
public struct HeatMark: Hashable, Codable, Sendable {
    public var point: Point
    public var tool: String
    public var gesture: String
    public var atMillis: Int64
    public init(point: Point, tool: String, gesture: String, atMillis: Int64) {
        self.point = point; self.tool = tool; self.gesture = gesture; self.atMillis = atMillis
    }
}

public let maxHeatMarks = 4000

extension Array where Element == HeatMark {
    /// Touch counts per named region, most touched first. Touches outside every region are left out.
    public func regionRanking(_ regions: [TouchRegion]) -> [(name: String, count: Int)] {
        var counts: [String: Int] = [:]
        var order: [String] = []
        for m in self {
            guard let name = regions.regionName(at: m.point) else { continue }
            if counts[name] == nil { order.append(name) }
            counts[name, default: 0] += 1
        }
        return order.map { ($0, counts[$0]!) }.sorted { $0.count > $1.count }
    }

    /// Density grid over the image (Gaussian splats), normalised so the hottest cell is 1.
    public func heatGrid(columns: Int, rows: Int) -> [Double] {
        var grid = [Double](repeating: 0, count: columns * rows)
        guard !isEmpty else { return grid }
        let sigma = 3.2, reach = 9
        for m in self {
            let cx = m.point.x * Double(columns), cy = m.point.y * Double(rows)
            let ci = Int(cx), cj = Int(cy)
            for j in Swift.max(0, cj - reach)...Swift.max(0, Swift.min(rows - 1, cj + reach)) where j < rows {
                for i in Swift.max(0, ci - reach)...Swift.max(0, Swift.min(columns - 1, ci + reach)) where i < columns {
                    let dx = Double(i) + 0.5 - cx, dy = Double(j) + 0.5 - cy
                    grid[j * columns + i] += exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))
                }
            }
        }
        if let peak = grid.max(), peak > 0 { grid = grid.map { $0 / peak } }
        return grid
    }
}
