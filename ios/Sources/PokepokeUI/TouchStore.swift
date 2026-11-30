import Foundation
import SwiftUI
import PokepokeKit

/// The touch image, its painted regions and the heat marks, kept on the device only.
@MainActor
public final class TouchStore: ObservableObject {
    @Published public private(set) var imageData: Data?
    @Published public var regions: [TouchRegion] = [] { didSet { save(regions, "regions.json") } }
    @Published public private(set) var marks: [HeatMark] = []

    private let dir: URL

    public init(directory: URL? = nil) {
        dir = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("pokepoke", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        imageData = try? Data(contentsOf: dir.appendingPathComponent("image"))
        regions = load("regions.json") ?? []
        marks = load("marks.json") ?? []
    }

    public func setImage(_ data: Data) {
        imageData = data
        try? data.write(to: dir.appendingPathComponent("image"), options: .atomic)
        regions = []
        marks = []
        save(marks, "marks.json")
    }

    public func record(_ point: Point, tool: TouchTool, gesture: TouchGesture) {
        marks.append(HeatMark(point: point, tool: tool.rawValue, gesture: gesture.rawValue, atMillis: Int64(Date().timeIntervalSince1970 * 1000)))
        if marks.count > maxHeatMarks { marks.removeFirst(marks.count - maxHeatMarks) }
        save(marks, "marks.json")
    }

    private func load<T: Decodable>(_ name: String) -> T? {
        (try? Data(contentsOf: dir.appendingPathComponent(name))).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }

    private func save<T: Encodable>(_ value: T, _ name: String) {
        try? JSONEncoder().encode(value).write(to: dir.appendingPathComponent(name), options: .atomic)
    }
}

let regionPalette: [Color] = [
    Color(red: 0.97, green: 0.66, blue: 0.78), Color(red: 0.62, green: 0.79, blue: 1.0), Color(red: 1.0, green: 0.84, blue: 0.54),
    Color(red: 0.66, green: 0.90, blue: 0.76), Color(red: 0.82, green: 0.70, blue: 1.0), Color(red: 1.0, green: 0.69, blue: 0.60),
]

func regionColor(_ index: Int) -> Color { regionPalette[((index % regionPalette.count) + regionPalette.count) % regionPalette.count] }
