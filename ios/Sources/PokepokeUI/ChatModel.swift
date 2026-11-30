import Foundation
import SwiftUI
import PokepokeKit

/// How the app gets replies.
public enum ConnectionMode: String, Codable, CaseIterable, Sendable {
    case offline, openAI
    public var label: String {
        switch self {
        case .offline: "离线演示"
        case .openAI: "OpenAI 兼容"
        }
    }
}

public struct PokepokeSettings: Codable, Equatable, Sendable {
    public var names = Names(user: "我", character: "TA")
    public var persona = ""
    public var mode = ConnectionMode.offline
    public var openAIBaseURL = "https://openrouter.ai/api/v1"
    public var openAIModel = ""
    public init() {}
}

/// The conversation, saved as JSON in Application Support after every finished change.
@MainActor
public final class ChatModel: ObservableObject {
    @Published public private(set) var entries: [ChatEntry] = []
    @Published public private(set) var replying = false
    @Published public var settings: PokepokeSettings { didSet { saveSettings() } }
    /// Entries that were on screen in an earlier run: shown in place, without the pop-in.
    public private(set) var restoredIds: Set<String> = []

    private var job: Task<Void, Never>?
    private var again = false
    private let historyURL: URL
    private let settingsURL: URL
    private lazy var offline = OfflineDemoConnector { [weak self] in
        MainActor.assumeIsolated { self?.settings.names } ?? Names(user: "我", character: "TA")
    }

    public init(directory: URL? = nil) {
        let dir = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("pokepoke", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        historyURL = dir.appendingPathComponent("history.json")
        settingsURL = dir.appendingPathComponent("settings.json")
        settings = (try? JSONDecoder().decode(PokepokeSettings.self, from: Data(contentsOf: settingsURL))) ?? PokepokeSettings()
        entries = ((try? JSONDecoder().decode([ChatEntry].self, from: Data(contentsOf: historyURL))) ?? []).filter { !$0.streaming }
        restoredIds = Set(entries.map(\.id))
    }

    /// The API key lives in the Keychain, never in the settings file.
    public var apiKey: String {
        get { Keychain.read("openai-key") ?? "" }
        set { Keychain.write("openai-key", newValue); objectWillChange.send() }
    }

    public func sendTouch(_ actions: [TouchAction]) {
        guard !actions.isEmpty else { return }
        let n = settings.names
        entries.append(ChatEntry(kind: .notice, text: actions.map { $0.notice(n) }.joined(separator: "\n"),
                                 atMillis: Self.now, promptText: actions.map { $0.toCharacter(n) }.joined(separator: "\n"), touches: actions))
        persist()
        requestReply()
    }

    public func sendText(_ text: String) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        entries.append(ChatEntry(kind: .user, text: t, atMillis: Self.now))
        persist()
        requestReply()
    }

    /// Deletes the whole conversation, on screen and on disk.
    public func clear() {
        job?.cancel()
        entries.removeAll()
        try? FileManager.default.removeItem(at: historyURL)
    }

    private func connector() -> ChatConnector {
        switch settings.mode {
        case .offline: offline
        case .openAI: OpenAIConnector(baseURL: settings.openAIBaseURL, apiKey: apiKey, model: settings.openAIModel)
        }
    }

    private func requestReply() {
        if job != nil { again = true; return }
        job = Task { [weak self] in
            guard let self else { return }
            repeat {
                self.again = false
                await self.replyOnce()
            } while self.again && !Task.isCancelled
            self.job = nil
        }
    }

    private func replyOnce() async {
        let request = ChatRequest(system: buildSystemPrompt(Persona(names: settings.names, prompt: settings.persona)), turns: buildTurns(entries))
        guard !request.turns.isEmpty else { return }
        let turn = TurnPayload.fromEntries(entries, deliveredUpTo: nil, requestId: "req_\(newId())", sessionId: mainSession, sentAtMillis: Self.now, names: settings.names)
        let reply = ChatEntry(kind: .character, text: "", atMillis: Self.now, streaming: true)
        entries.append(reply)
        replying = true
        defer { replying = false; persist() }
        func update(_ change: (inout ChatEntry) -> Bool) {
            guard let i = entries.firstIndex(where: { $0.id == reply.id }) else { return }
            if !change(&entries[i]) { entries.remove(at: i) }
        }
        do {
            let text = try await connector().reply(request: request, turn: turn) { delta in
                Task { @MainActor [weak self] in
                    guard let self, let i = self.entries.firstIndex(where: { $0.id == reply.id }) else { return }
                    self.entries[i].text += delta
                }
            }
            update { entry in
                guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
                entry.text = text; entry.streaming = false; return true
            }
        } catch is CancellationError {
            update { _ in false }
        } catch {
            update { _ in false }
            entries.append(ChatEntry(kind: .error, text: "没有收到回复：\(error.localizedDescription)", atMillis: Self.now))
        }
    }

    private func persist() {
        let snapshot = entries.filter { !$0.streaming }
        let url = historyURL
        Task.detached(priority: .utility) { try? JSONEncoder().encode(snapshot).write(to: url, options: .atomic) }
    }

    private func saveSettings() { try? JSONEncoder().encode(settings).write(to: settingsURL, options: .atomic) }

    static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

enum Keychain {
    static func read(_ key: String) -> String? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "pokepoke",
                                    kSecAttrAccount as String: key, kSecReturnData as String: true]
        var out: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func write(_ key: String, _ value: String) {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "pokepoke", kSecAttrAccount as String: key]
        SecItemDelete(base as CFDictionary)
        guard !value.isEmpty else { return }
        var add = base
        add[kSecValueData as String] = Data(value.utf8)
        SecItemAdd(add as CFDictionary, nil)
    }
}
