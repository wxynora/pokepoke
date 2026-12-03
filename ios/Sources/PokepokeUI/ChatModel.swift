import Foundation
import SwiftUI
import PokepokeKit
#if canImport(Security)
import Security
#endif

/// The conversation: touch notices, typed lines and the character's replies, saved on the device after every finished
/// change. Mirrors Android's `ChatController`: one reply streams at a time (anything sent meanwhile is answered right
/// after), the custom backend only gets what is new, and MCP mode hands each send to the bridge.
@MainActor
public final class ChatModel: ObservableObject {
    @Published public private(set) var entries: [ChatEntry] = []
    @Published public private(set) var replying = false
    @Published public var settings: PokepokeSettings { didSet { saveSettings() } }
    /// The AI side's status for the dot; nil outside MCP mode.
    @Published public private(set) var bridgeState: BridgeState?
    /// Entries whose bridge event expired before the AI took it ("已超时未送达").
    @Published public private(set) var expiredEntries: Set<String> = []
    /// Entries that were on screen in an earlier run: shown in place, without the pop-in.
    public private(set) var restoredIds: Set<String> = []

    private let history: ChatHistoryStore
    private let settingsURL: URL
    private var job: Task<Void, Never>?
    private var again = false
    /// Last entry the custom backend has received; it keeps its own memory, so only newer items are sent.
    private var deliveredUpTo: String?
    /// Entry id → the bridge's event seq.
    private var bridgeSeqs: [String: Int] = [:]
    /// Receipts can arrive just before the POST response carrying its seq; keep them until the mapping exists.
    private var pendingBridgeReceipts: [BridgeNotice] = []
    private var bridgeTask: Task<Void, Never>?
    private var bridgeKey: String?
    private var sessionTask: Task<Void, Never>?
    private var sessionKey: String?
    private let currentNames = NamesBox()
    private lazy var offline = OfflineDemoConnector { [currentNames] in currentNames.value }

    public init(directory: URL? = nil) {
        let dir = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("pokepoke", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        history = ChatHistoryStore(directory: dir)
        settingsURL = dir.appendingPathComponent("settings.json")
        var loaded = (try? JSONDecoder().decode(PokepokeSettings.self, from: Data(contentsOf: settingsURL))) ?? PokepokeSettings()
        // Preview builds may have written secrets into the settings file: move them to the Keychain.
        for (value, account) in [(loaded.openAIKey, Secret.openAI), (loaded.backendToken, Secret.backend), (loaded.mcpToken, Secret.mcp)]
        where !value.isEmpty && Keychain.read(account) == nil {
            Keychain.write(account, value)
        }
        loaded.openAIKey = ""; loaded.backendToken = ""; loaded.mcpToken = ""
        settings = loaded
        entries = history.load()
        restoredIds = Set(entries.map(\.id))
        deliveredUpTo = entries.last?.id
        saveSettings()
        applySettings()
    }

    // MARK: secrets (Keychain, never in the settings file)

    enum Secret {
        static let openAI = "openai-key"
        static let backend = "backend-token"
        static let mcp = "mcp-token"
    }

    public var apiKey: String {
        get { Keychain.read(Secret.openAI) ?? "" }
        set { Keychain.write(Secret.openAI, newValue); objectWillChange.send() }
    }

    public var backendToken: String {
        get { Keychain.read(Secret.backend) ?? "" }
        set { Keychain.write(Secret.backend, newValue); objectWillChange.send() }
    }

    public var mcpToken: String {
        get { Keychain.read(Secret.mcp) ?? "" }
        set { Keychain.write(Secret.mcp, newValue); objectWillChange.send() }
    }

    private var backendConfig: BackendConfig {
        BackendConfig(baseURL: settings.backendURL, authHeader: settings.backendAuthHeader, token: backendToken)
    }

    private var sessionID: String {
        let id = settings.backendSessionID.trimmingCharacters(in: .whitespacesAndNewlines)
        return id.isEmpty ? mainSession : id
    }

    // MARK: sending

    public func sendTouch(_ actions: [TouchAction]) {
        guard !actions.isEmpty else { return }
        let n = settings.effectiveNames
        entries.append(ChatEntry(kind: .notice, text: actions.map { $0.notice(n) }.joined(separator: "\n"),
                                 atMillis: Self.now, promptText: actions.map { $0.toCharacter(n) }.joined(separator: "\n"), touches: actions))
        persist()
        dispatch(entries[entries.count - 1], fulfills: answerTouchRequest(actions))
    }

    public func sendText(_ text: String) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        entries.append(ChatEntry(kind: .user, text: t, atMillis: Self.now))
        persist()
        dispatch(entries[entries.count - 1], fulfills: nil)
    }

    // MARK: touch requests ("TA 想让你亲亲 TA 的…")

    /// Region names painted on the current photo; set by the touch page. Requests for other places are ignored.
    public var regions: [String] = []
    /// The character's open request, if any.
    @Published public private(set) var touchRequest: TouchRequest?
    /// The player has dismissed the request window ("知道了").
    @Published public private(set) var touchRequestSeen = false
    /// The last send missed the request: show its retry line ("好嘛").
    @Published public private(set) var touchRequestMissed = false
    /// A request answered by a send that hasn't reached the backend yet.
    private var pendingFulfills: String?
    private var offlineReplies = 0
    @Published public private(set) var selfTouches: [SelfTouch] = []
    private var recentSelfTouchIDs: [String] = []

    private func receiveSelfTouch(_ action: SelfTouch) {
        guard regions.contains(action.region), !recentSelfTouchIDs.contains(action.id) else { return }
        recentSelfTouchIDs.append(action.id)
        if recentSelfTouchIDs.count > 128 { recentSelfTouchIDs.removeFirst() }
        selfTouches.append(action)
    }

    func consumeSelfTouch(_ action: SelfTouch) {
        selfTouches.removeAll { $0.id == action.id }
    }

    private func appendCharacterReply(_ raw: String, fromBridge: Bool = false) {
        let (text, action) = extractSelfTouch(raw, bridgeRegions: fromBridge ? regions : nil)
        if let action { receiveSelfTouch(action) }
        if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            entries.append(ChatEntry(kind: .character, text: text, atMillis: Self.now))
        }
    }

    public func receiveTouchRequest(_ request: TouchRequest) {
        if !regions.isEmpty && !regions.contains(request.region) { return }
        touchRequest = request
        touchRequestSeen = false
        touchRequestMissed = false
    }

    public func dismissTouchRequest() {
        touchRequestSeen = true
        touchRequestMissed = false
    }

    public enum RequestAttempt { case none, answered, missed }

    /// While a request is open (and its window dismissed), every touch is checked at once, as in SumiTalk: the first
    /// matching contact is sent on its own, answering the request; a wrong one shows the character's retry line.
    /// Returns `.none` when there is no open request, so the touch is queued as usual.
    public func attemptTouchRequest(_ actions: [TouchAction]) -> RequestAttempt {
        guard let request = touchRequest, touchRequestSeen, !actions.isEmpty else { return .none }
        guard let match = actions.first(where: request.matches) else {
            touchRequestMissed = true
            return .missed
        }
        sendTouch([match])
        return .answered
    }

    /// Checks a send against the open request: returns its id when answered (and closes it), or flags a miss.
    private func answerTouchRequest(_ actions: [TouchAction]) -> String? {
        guard let request = touchRequest else { return nil }
        if request.isFulfilled(by: actions) {
            touchRequest = nil
            touchRequestMissed = false
            return request.requestId
        }
        touchRequestMissed = true
        return nil
    }

    /// The offline demo asks now and then, so the window can be tried without any service.
    private func maybeOfflineRequest() {
        offlineReplies += 1
        if offlineReplies % 4 == 2, let region = regions.first {
            receiveSelfTouch(SelfTouch(region: region, action: .pinch, intensity: .heavy, speed: .slow))
        }
        guard !regions.isEmpty, touchRequest == nil, offlineReplies % 4 == 0, let region = regions.randomElement() else { return }
        receiveTouchRequest(TouchRequest(region: region, action: TouchRequest.Action.allCases.randomElement() ?? .kiss,
                                         retryReply: "不是这里啦，是\(region)"))
    }

    /// MCP mode hands each send to the bridge (the AI answers when it's listening); the others ask for a reply now.
    private func dispatch(_ entry: ChatEntry, fulfills: String?) {
        if settings.mode == .mcpBridge {
            sendToBridge(entry, fulfills: fulfills)
        } else {
            if fulfills != nil { pendingFulfills = fulfills }
            requestReply()
        }
    }

    /// Deletes the whole conversation, on screen and on disk.
    public func clear() {
        job?.cancel()
        entries.removeAll()
        selfTouches.removeAll()
        recentSelfTouchIDs.removeAll()
        touchRequest = nil
        pendingFulfills = nil
        expiredEntries.removeAll()
        bridgeSeqs.removeAll()
        pendingBridgeReceipts.removeAll()
        deliveredUpTo = nil
        let store = history
        Task.detached(priority: .utility) { store.clear() }
    }

    // MARK: settings → streams

    /// Starts or stops the long-lived streams the current mode needs: the MCP bridge's `/app/stream`, and the custom
    /// backend's proactive-message stream (only when its `/ping` announces `session_stream`). Call after settings change.
    public func applySettings() {
        followBridge()
        followSession()
    }

    private func followSession() {
        let url = settings.backendURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = settings.mode == .customBackend && !url.isEmpty ? "\(url)|\(sessionID)|\(stableHash(backendToken))" : nil
        guard key != sessionKey else { return }
        sessionKey = key
        sessionTask?.cancel()
        sessionTask = nil
        guard key != nil else { return }
        let connector = CustomBackendConnector(backendConfig)
        let seqKey = stableHash("\(url)|\(sessionID)")
        let store = history
        sessionTask = Task { [weak self] in
            guard await connector.features()?.sessionStream == true else { return }
            await connector.followSession(afterSeq: store.sessionSeq(seqKey), onTouchRequest: { seq, request in
                await MainActor.run {
                    self?.receiveTouchRequest(request)
                    store.saveSessionSeq(seqKey, seq)
                }
            }, onSelfTouch: { seq, action in
                await MainActor.run {
                    self?.receiveSelfTouch(action)
                    store.saveSessionSeq(seqKey, seq)
                }
            }) { seq, text in
                await MainActor.run {
                    guard let self else { return }
                    self.appendCharacterReply(text)
                    self.deliveredUpTo = self.entries.last?.id
                    store.saveSessionSeq(seqKey, seq)
                    self.persist()
                }
            }
        }
    }

    // MARK: MCP bridge

    private func bridgeClient() -> McpBridgeClient { McpBridgeClient(baseURL: settings.mcpBridgeURL, token: mcpToken) }

    private func followBridge() {
        let url = settings.mcpBridgeURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = settings.mode == .mcpBridge && !url.isEmpty ? "\(url)|\(stableHash(mcpToken))" : nil
        guard key != bridgeKey else { return }
        bridgeKey = key
        bridgeTask?.cancel()
        bridgeTask = nil
        bridgeState = nil
        guard key != nil else { return }
        let noticeKey = stableHash(url)
        let client = bridgeClient()
        let store = history
        bridgeState = .offline
        bridgeTask = Task { [weak self] in
            await client.follow(
                afterID: store.bridgeNoticeID(noticeKey),
                onState: { state in await MainActor.run { self?.bridgeState = state } },
                onNotice: { notice in
                    await MainActor.run {
                        guard let self else { return }
                        switch notice {
                        case .reply(_, let text):
                            self.appendCharacterReply(text, fromBridge: true)
                            self.persist()
                        case .expired(_, let seq):
                            if let id = self.bridgeSeqs.first(where: { $0.value == seq })?.key {
                                self.expiredEntries.insert(id)
                            } else {
                                self.pendingBridgeReceipts.append(notice)
                            }
                        case .delivered:
                            break
                        case .touchRequest(_, let request):
                            self.receiveTouchRequest(request)
                        }
                        store.saveBridgeNoticeID(noticeKey, notice.id)
                    }
                }
            )
        }
    }

    private func applyPendingBridgeReceipts(entryID: String) {
        guard let seq = bridgeSeqs[entryID] else { return }
        let matching = pendingBridgeReceipts.filter { $0.seq == seq }
        if matching.contains(where: { if case .expired = $0 { return true }; return false }) { expiredEntries.insert(entryID) }
        pendingBridgeReceipts.removeAll { $0.seq == seq }
    }

    private func sendToBridge(_ entry: ChatEntry, fulfills: String?) {
        let turn = TurnPayload.fromEntries([entry], deliveredUpTo: nil, requestId: "req_\(newId())", sessionId: mainSession,
                                           sentAtMillis: entry.atMillis, names: settings.effectiveNames,
                                           regions: regions, fulfillsRequestId: fulfills)
        let client = bridgeClient()
        let touches = Self.bridgeTouches(turn)
        let touchesData = (try? JSONSerialization.data(withJSONObject: touches)) ?? Data("[]".utf8)
        Task {
            do {
                let accepted = try await client.send(requestID: turn.requestId, message: turn.message, text: turn.text,
                                                     touchesJSON: touchesData, sentAt: turn.sentAtMillis,
                                                     regions: turn.regions, fulfillsRequestID: turn.fulfillsRequestId)
                bridgeSeqs[entry.id] = accepted.seq
                applyPendingBridgeReceipts(entryID: entry.id)
                bridgeState = accepted.state
            } catch is CancellationError {
            } catch {
                entries.append(ChatEntry(kind: .error, text: "没送到桥接：\(error.localizedDescription)", atMillis: Self.now))
                persist()
            }
        }
    }

    /// Sends an expired entry again, timestamped now.
    public func resend(_ entryId: String) {
        guard let seq = bridgeSeqs[entryId] else { return }
        let client = bridgeClient()
        Task {
            do {
                let accepted = try await client.resend(seq: seq)
                bridgeSeqs[entryId] = accepted.seq
                expiredEntries.remove(entryId)
                applyPendingBridgeReceipts(entryID: entryId)
                bridgeState = accepted.state
            } catch is CancellationError {
            } catch {
                entries.append(ChatEntry(kind: .error, text: "重新发送失败：\(error.localizedDescription)", atMillis: Self.now))
                persist()
            }
        }
    }

    /// What the player sent since the character last answered, ready to paste into the AI client by hand.
    public func unansweredText() -> String {
        let lastReply = entries.lastIndex { $0.kind == .character } ?? -1
        let pending = Array(entries.dropFirst(lastReply + 1))
        return TurnPayload.fromEntries(pending, deliveredUpTo: nil, requestId: "copy", sessionId: mainSession,
                                       sentAtMillis: Self.now, names: settings.effectiveNames).message
    }

    private static func bridgeTouches(_ turn: TurnPayload) -> [[String: Any]] {
        turn.touches.map { t in
            ["id": t.action.id, "tool": t.action.tool.wireName, "gesture": t.action.gesture.rawValue,
             "from": t.action.from ?? NSNull(), "to": t.action.to ?? NSNull(), "prompt_text": t.promptText]
        }
    }

    // MARK: connection test

    /// Settings' “测试连接”: one line per stage.
    public func testConnection() async -> String {
        let names = settings.effectiveNames
        do {
            switch settings.mode {
            case .offline:
                return "这种方式不需要测试"
            case .openAI:
                return try await OpenAIConnector(baseURL: settings.openAIBaseURL, apiKey: apiKey, model: settings.openAIModel).diagnose()
            case .customBackend:
                let probe = TurnPayload(requestId: "ping_\(newId())", sessionId: sessionID, sentAtMillis: Self.now, names: names,
                                        items: [.text("（pokepoke 连接测试，不用记住）")])
                return await CustomBackendConnector(backendConfig).diagnose(probe: probe).joined(separator: "\n")
            case .mcpBridge:
                return try await bridgeClient().ping()
            }
        } catch {
            return "失败：\(error.localizedDescription)"
        }
    }

    // MARK: replies

    private func connector() -> ChatConnector {
        switch settings.mode {
        case .offline, .mcpBridge:
            return offline
        case .openAI:
            return OpenAIConnector(baseURL: settings.openAIBaseURL, apiKey: apiKey, model: settings.openAIModel)
        case .customBackend:
            return CustomBackendConnector(backendConfig, onSelfTouch: { [weak self] action in
                Task { @MainActor in self?.receiveSelfTouch(action) }
            }) { [weak self] request in
                Task { @MainActor in self?.receiveTouchRequest(request) }
            }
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
        let names = settings.effectiveNames
        let request = ChatRequest(system: buildSystemPrompt(Persona(names: names, prompt: settings.persona), regions: regions), turns: buildTurns(entries))
        guard !request.turns.isEmpty else { return }
        let sentUpTo = entries.last?.id
        let turn = TurnPayload.fromEntries(entries, deliveredUpTo: deliveredUpTo, requestId: "req_\(newId())", sessionId: sessionID,
                                           sentAtMillis: Self.now, names: names,
                                           regions: regions, fulfillsRequestId: pendingFulfills)
        if settings.mode == .customBackend && turn.items.isEmpty { return }
        let reply = ChatEntry(kind: .character, text: "", atMillis: Self.now, streaming: true)
        entries.append(reply)
        replying = true
        defer { replying = false; persist() }
        func update(_ change: (inout ChatEntry) -> Bool) {
            guard let i = entries.firstIndex(where: { $0.id == reply.id }) else { return }
            if !change(&entries[i]) { entries.remove(at: i) }
        }
        do {
            let mode = settings.mode
            let raw = try await connector().reply(request: request, turn: turn) { delta in
                Task { @MainActor [weak self] in
                    guard let self, let i = self.entries.firstIndex(where: { $0.id == reply.id }) else { return }
                    self.entries[i].text += delta
                }
            }
            if turn.fulfillsRequestId == pendingFulfills { pendingFulfills = nil }
            // Services without tools ask for touches with a 【请求】 line.
            let (body, action) = extractSelfTouch(raw)
            if let action { receiveSelfTouch(action) }
            let (text, asked) = mode == .openAI ? extractTouchRequest(body) : (body, nil)
            update { entry in
                guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
                entry.text = text; entry.streaming = false; return true
            }
            if let asked { receiveTouchRequest(asked) }
            if mode == .offline { maybeOfflineRequest() }
            deliveredUpTo = entries.contains { $0.id == reply.id } ? reply.id : sentUpTo
        } catch is CancellationError {
            update { _ in false }
        } catch {
            update { _ in false }
            entries.append(ChatEntry(kind: .error, text: "没有收到回复：\(error.localizedDescription)", atMillis: Self.now))
        }
    }

    // MARK: storage

    private func persist() {
        let snapshot = entries
        let store = history
        Task.detached(priority: .utility) { store.save(snapshot) }
    }

    private func saveSettings() {
        currentNames.value = settings.effectiveNames
        try? JSONEncoder().encode(settings).write(to: settingsURL, options: .atomic)
    }

    static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

/// The names the offline demo reads from its own (non-main) context.
private final class NamesBox: @unchecked Sendable {
    private let lock = NSLock()
    private var names = Names(user: "我", character: "TA")
    var value: Names {
        get { lock.withLock { names } }
        set { lock.withLock { names = newValue } }
    }
}

/// FNV-1a, so cursor keys stay the same across launches (Swift's `hashValue` is randomized per process).
private func stableHash(_ text: String) -> String {
    var hash: UInt64 = 0xcbf29ce484222325
    for byte in text.utf8 { hash = (hash ^ UInt64(byte)) &* 0x100000001b3 }
    return String(hash, radix: 16)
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
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }
}
