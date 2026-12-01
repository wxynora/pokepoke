import Foundation

/// Crash-safe local history and the small sequence cursors used by the two streaming protocols.
/// The file format intentionally mirrors Android's `files/chat/history.json` as closely as a platform store can.
public final class ChatHistoryStore: @unchecked Sendable {
    private let directory: URL
    private let historyURL: URL
    private let metadataURL: URL
    private let lock = NSLock()
    private var metadata: [String: Int] = [:]

    public init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("pokepoke", isDirectory: true)
        self.directory = base
        self.historyURL = base.appendingPathComponent("history.json")
        self.metadataURL = base.appendingPathComponent("chat-meta.json")
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        if let data = try? Data(contentsOf: metadataURL),
           let values = try? JSONDecoder().decode([String: Int].self, from: data) {
            metadata = values
        }
    }

    public var fileURL: URL { historyURL }

    public func load() -> [ChatEntry] {
        lock.lock(); defer { lock.unlock() }
        guard let data = try? Data(contentsOf: historyURL),
              let values = try? JSONDecoder().decode([ChatEntry].self, from: data) else { return [] }
        return values.filter { !$0.streaming && !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }

    public func save(_ entries: [ChatEntry]) {
        lock.lock(); defer { lock.unlock() }
        let values = entries
            .filter { !$0.streaming && !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            .suffix(Self.maxEntries)
        guard let data = try? JSONEncoder().encode(Array(values)) else { return }
        let temp = historyURL.deletingLastPathComponent().appendingPathComponent("history.json.tmp")
        do {
            try data.write(to: temp, options: .atomic)
            if FileManager.default.fileExists(atPath: historyURL.path) {
                _ = try? FileManager.default.replaceItemAt(historyURL, withItemAt: temp)
            } else {
                try FileManager.default.moveItem(at: temp, to: historyURL)
            }
        } catch {
            try? FileManager.default.removeItem(at: temp)
            // A best-effort fallback is preferable to silently losing a conversation on file-system providers that
            // do not implement replaceItemAt.
            try? data.write(to: historyURL, options: .atomic)
        }
    }

    public func clear() {
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.removeItem(at: historyURL)
    }

    public func sessionSeq(_ key: String) -> Int {
        lock.lock(); defer { lock.unlock() }
        return metadata["session_seq_\(key)", default: 0]
    }

    public func saveSessionSeq(_ key: String, _ seq: Int) {
        saveMetadata("session_seq_\(key)", value: seq)
    }

    public func bridgeNoticeID(_ key: String) -> Int {
        lock.lock(); defer { lock.unlock() }
        return metadata["bridge_notice_\(key)", default: 0]
    }

    public func saveBridgeNoticeID(_ key: String, _ id: Int) {
        saveMetadata("bridge_notice_\(key)", value: id)
    }

    private func saveMetadata(_ key: String, value: Int) {
        lock.lock(); defer { lock.unlock() }
        metadata[key] = value
        guard let data = try? JSONEncoder().encode(metadata) else { return }
        let temp = metadataURL.deletingLastPathComponent().appendingPathComponent("chat-meta.json.tmp")
        try? data.write(to: temp, options: .atomic)
        if FileManager.default.fileExists(atPath: metadataURL.path) {
            _ = try? FileManager.default.replaceItemAt(metadataURL, withItemAt: temp)
        } else {
            try? FileManager.default.moveItem(at: temp, to: metadataURL)
        }
    }

    private static let maxEntries = 2_000
}
