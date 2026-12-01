import Foundation
import SwiftUI
import PokepokeKit

/// One saved touch image. `path` is relative to the app's private touch directory.
public struct TouchImage: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var path: String
    public init(id: String, path: String) { self.id = id; self.path = path }
}

/// Multi-image touch store. Every image has independent painted regions and heat marks and survives relaunches.
@MainActor
public final class TouchStore: ObservableObject {
    @Published public private(set) var images: [TouchImage] = []
    @Published public private(set) var currentID: String?
    @Published public private(set) var imageData: Data?
    @Published public var regions: [TouchRegion] = [] { didSet { saveCurrent(regions, name: "regions.json") } }
    @Published public private(set) var marks: [HeatMark] = []

    private let directory: URL
    private let imagesDirectory: URL
    private var isLoading = false

    public init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("pokepoke", isDirectory: true)
        self.directory = base
        self.imagesDirectory = base.appendingPathComponent("touch-images", isDirectory: true)
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: imagesDirectory, withIntermediateDirectories: true)

        let manifestURL = base.appendingPathComponent("touch-images.json")
        var loaded = (try? Data(contentsOf: manifestURL)).flatMap { try? JSONDecoder().decode([TouchImage].self, from: $0) } ?? []
        loaded = loaded.filter { FileManager.default.fileExists(atPath: imagesDirectory.appendingPathComponent($0.path).path) }

        // Migrate the first preview's single `image`/regions/marks files into the new manifest without discarding it.
        let legacyImage = base.appendingPathComponent("image")
        if loaded.isEmpty, let data = try? Data(contentsOf: legacyImage), !data.isEmpty {
            let item = TouchImage(id: "img-\(newId())", path: "img-legacy.png")
            try? data.write(to: imagesDirectory.appendingPathComponent(item.path), options: .atomic)
            loaded = [item]
            saveManifest(loaded)
            if let oldRegions = try? Data(contentsOf: base.appendingPathComponent("regions.json")) {
                try? oldRegions.write(to: imageMetadataURL(item, name: "regions.json"), options: .atomic)
            }
            if let oldMarks = try? Data(contentsOf: base.appendingPathComponent("marks.json")) {
                try? oldMarks.write(to: imageMetadataURL(item, name: "marks.json"), options: .atomic)
            }
        }

        images = loaded
        let savedID = (try? String(contentsOf: base.appendingPathComponent("current-image"), encoding: .utf8))?.trimmingCharacters(in: .whitespacesAndNewlines)
        currentID = loaded.first(where: { $0.id == savedID })?.id ?? loaded.first?.id
        loadCurrent()
    }

    public var currentImage: TouchImage? { images.first { $0.id == currentID } }

    public func imageData(for image: TouchImage) -> Data? {
        try? Data(contentsOf: imagesDirectory.appendingPathComponent(image.path))
    }

    public func select(_ id: String) {
        guard images.contains(where: { $0.id == id }) else { return }
        currentID = id
        try? id.data(using: .utf8)?.write(to: directory.appendingPathComponent("current-image"), options: .atomic)
        loadCurrent()
    }

    /// Backwards-compatible name used by the first SwiftUI view: it now adds an image instead of replacing the store.
    @discardableResult
    public func setImage(_ data: Data) -> TouchImage { addImage(data) }

    @discardableResult
    public func addImage(_ data: Data) -> TouchImage {
        let item = TouchImage(id: "img-\(newId())", path: "\(newId()).jpg")
        do {
            try data.write(to: imagesDirectory.appendingPathComponent(item.path), options: .atomic)
            images.append(item)
            saveManifest(images)
            select(item.id)
        } catch {
            // Keep the public API non-throwing like Android's UI callback; the caller can show a generic error if
            // desired by checking that currentID did not change.
        }
        return item
    }

    public func deleteImage(_ id: String) {
        guard let item = images.first(where: { $0.id == id }) else { return }
        try? FileManager.default.removeItem(at: imagesDirectory.appendingPathComponent(item.path))
        try? FileManager.default.removeItem(at: imageMetadataURL(item, name: "regions.json"))
        try? FileManager.default.removeItem(at: imageMetadataURL(item, name: "marks.json"))
        images.removeAll { $0.id == id }
        saveManifest(images)
        if currentID == id { currentID = images.first?.id }
        if let currentID { try? currentID.data(using: .utf8)?.write(to: directory.appendingPathComponent("current-image"), options: .atomic) }
        loadCurrent()
    }

    public func clearMarks() {
        marks.removeAll()
        saveCurrent(marks, name: "marks.json")
    }

    public func record(_ point: Point, tool: TouchTool, gesture: TouchGesture) {
        guard currentID != nil else { return }
        marks.append(HeatMark(point: point.bounded, tool: tool.rawValue, gesture: gesture.rawValue, atMillis: Self.now))
        if marks.count > maxHeatMarks { marks.removeFirst(marks.count - maxHeatMarks) }
        saveCurrent(marks, name: "marks.json")
    }

    public func record(_ marks: [HeatMark]) {
        guard currentID != nil else { return }
        let valid = marks.filter { $0.point.x >= 0 && $0.point.x <= 1 && $0.point.y >= 0 && $0.point.y <= 1 }
        guard !valid.isEmpty else { return }
        self.marks.append(contentsOf: valid)
        if self.marks.count > maxHeatMarks { self.marks.removeFirst(self.marks.count - maxHeatMarks) }
        saveCurrent(self.marks, name: "marks.json")
    }

    private func loadCurrent() {
        isLoading = true
        defer { isLoading = false }
        guard let item = currentImage else {
            imageData = nil; regions = []; marks = []; return
        }
        imageData = imageData(for: item)
        regions = load(item, name: "regions.json") ?? []
        marks = load(item, name: "marks.json") ?? []
    }

    private func imageMetadataURL(_ item: TouchImage, name: String) -> URL {
        directory.appendingPathComponent("touch-\(item.id)-\(name)")
    }

    private func load<T: Decodable>(_ item: TouchImage, name: String) -> T? {
        guard let data = try? Data(contentsOf: imageMetadataURL(item, name: name)) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    private func saveCurrent<T: Encodable>(_ value: T, name: String) {
        guard !isLoading, let item = currentImage,
              let data = try? JSONEncoder().encode(value) else { return }
        try? data.write(to: imageMetadataURL(item, name: name), options: .atomic)
    }

    private func saveManifest(_ value: [TouchImage]) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        try? data.write(to: directory.appendingPathComponent("touch-images.json"), options: .atomic)
    }

    private static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

let regionPalette: [Color] = [
    Color(red: 0.97, green: 0.66, blue: 0.78), Color(red: 0.62, green: 0.79, blue: 1.0), Color(red: 1.0, green: 0.84, blue: 0.54),
    Color(red: 0.66, green: 0.90, blue: 0.76), Color(red: 0.82, green: 0.70, blue: 1.0), Color(red: 1.0, green: 0.69, blue: 0.60)
]

func regionColor(_ index: Int) -> Color { regionPalette[((index % regionPalette.count) + regionPalette.count) % regionPalette.count] }
