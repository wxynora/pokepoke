import Foundation

/// One line in the visible conversation.
public struct ChatEntry: Hashable, Codable, Sendable, Identifiable {
    public enum Kind: String, Codable, Sendable { case notice, user, character, error }
    public var id: String
    public var kind: Kind
    public var text: String
    public var atMillis: Int64
    public var streaming: Bool
    /// For touch notices: what the character receives (second person). The visible `text` is third person.
    public var promptText: String?
    /// For touch notices: the structured actions behind the text.
    public var touches: [TouchAction]

    public init(id: String = newId(), kind: Kind, text: String, atMillis: Int64, streaming: Bool = false, promptText: String? = nil, touches: [TouchAction] = []) {
        self.id = id; self.kind = kind; self.text = text; self.atMillis = atMillis
        self.streaming = streaming; self.promptText = promptText; self.touches = touches
    }

    private enum CodingKeys: String, CodingKey { case id, kind, text, atMillis, at, streaming, promptText, prompt, touches }

    /// Older Android/iOS history used `at` and omitted the optional fields. Keep those files readable.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? newId()
        kind = try c.decodeIfPresent(Kind.self, forKey: .kind) ?? .error
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        atMillis = try c.decodeIfPresent(Int64.self, forKey: .atMillis) ?? (try c.decodeIfPresent(Int64.self, forKey: .at)) ?? 0
        streaming = try c.decodeIfPresent(Bool.self, forKey: .streaming) ?? false
        promptText = try c.decodeIfPresent(String.self, forKey: .promptText) ?? (try c.decodeIfPresent(String.self, forKey: .prompt))
        touches = try c.decodeIfPresent([TouchAction].self, forKey: .touches) ?? []
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(kind, forKey: .kind)
        try c.encode(text, forKey: .text)
        try c.encode(atMillis, forKey: .atMillis)
        try c.encode(streaming, forKey: .streaming)
        try c.encodeIfPresent(promptText, forKey: .promptText)
        if !touches.isEmpty { try c.encode(touches, forKey: .touches) }
    }
}

public struct Persona: Hashable, Codable, Sendable {
    public var names: Names
    public var prompt: String
    public init(names: Names, prompt: String) { self.names = names; self.prompt = prompt }
}

public enum TurnRole: String, Codable, Sendable { case user, assistant }

public struct ChatTurn: Hashable, Codable, Sendable {
    public var role: TurnRole
    public var text: String
    public init(role: TurnRole, text: String) { self.role = role; self.text = text }
}

public struct ChatRequest: Hashable, Sendable {
    public var system: String
    public var turns: [ChatTurn]
    public init(system: String, turns: [ChatTurn]) { self.system = system; self.turns = turns }
}

/// Something that answers as the character.
public protocol ChatConnector: Sendable {
    /// Streams text through `onDelta` and returns the full reply. `request` is the recent conversation (for services
    /// that keep no memory); `turn` is only what is new since the last reply (for backends with their own memory).
    func reply(request: ChatRequest, turn: TurnPayload, onDelta: @escaping @Sendable (String) -> Void) async throws -> String
}

/// Default session: the backend's main conversation.
public let mainSession = "main"
/// Android names this constant `MAIN_SESSION`; keep the alias for protocol parity.
public let MAIN_SESSION = mainSession

/// One new thing the player did since the last reply, in order.
public enum TurnItem: Hashable, Sendable {
    case touch(action: TouchAction, promptText: String, noticeText: String)
    case text(String)
}

/// What is new in this send. `message` is one ready-made user message: touch lines prefixed 【触碰】, typed lines as written.
public struct TurnPayload: Hashable, Sendable {
    public var requestId: String
    public var sessionId: String
    public var sentAtMillis: Int64
    public var names: Names
    public var items: [TurnItem]
    /// Names of the regions painted on the current photo: the places the character may ask to be touched.
    public var regions: [String]
    /// Set when this send answers the character's touch request.
    public var fulfillsRequestId: String?

    public init(requestId: String, sessionId: String, sentAtMillis: Int64, names: Names, items: [TurnItem],
                regions: [String] = [], fulfillsRequestId: String? = nil) {
        self.requestId = requestId; self.sessionId = sessionId; self.sentAtMillis = sentAtMillis; self.names = names; self.items = items
        self.regions = regions; self.fulfillsRequestId = fulfillsRequestId
    }

    public var touches: [(action: TouchAction, promptText: String, noticeText: String)] {
        items.compactMap { item in
            if case .touch(let action, let prompt, let notice) = item { return (action, prompt, notice) }
            return nil
        }
    }

    public var message: String {
        items.map {
            switch $0 {
            case .touch(_, let prompt, _): "【触碰】\(prompt)"
            case .text(let t): t
            }
        }.joined(separator: "\n")
    }

    /// Typed text only, or nil when this send is touches alone.
    public var text: String? {
        let t = items.compactMap { if case .text(let s) = $0 { s } else { nil } }.joined(separator: "\n")
        return t.isEmpty ? nil : t
    }

    /// The items after the entry `deliveredUpTo` (all when nil): what the backend hasn't seen yet.
    public static func fromEntries(_ entries: [ChatEntry], deliveredUpTo: String?, requestId: String, sessionId: String, sentAtMillis: Int64, names: Names,
                                   regions: [String] = [], fulfillsRequestId: String? = nil) -> TurnPayload {
        var start = 0
        if let id = deliveredUpTo { start = (entries.firstIndex { $0.id == id } ?? -1) + 1 }
        let items: [TurnItem] = entries.dropFirst(max(start, 0)).flatMap { entry -> [TurnItem] in
            switch entry.kind {
            case .user: return [.text(entry.text)]
            case .notice:
                if !entry.touches.isEmpty {
                    return entry.touches.map { .touch(action: $0, promptText: $0.toCharacter(names), noticeText: $0.notice(names)) }
                }
                return (entry.promptText ?? entry.text).split(separator: "\n").map(String.init)
                    .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
                    .map { .touch(action: TouchAction(gesture: .tap), promptText: $0, noticeText: $0) }
            default: return []
            }
        }
        return TurnPayload(requestId: requestId, sessionId: sessionId, sentAtMillis: sentAtMillis, names: names, items: items,
                           regions: regions, fulfillsRequestId: fulfillsRequestId)
    }
}

public func buildSystemPrompt(_ persona: Persona, regions: [String] = []) -> String {
    let n = persona.names
    let trimmed = persona.prompt.trimmingCharacters(in: .whitespacesAndNewlines)
    let base = trimmed.isEmpty ? "你是\(n.character)，正在和\(n.user)聊天。" : trimmed
    return """
    \(base)

    你在扮演「\(n.character)」，对方叫「\(n.user)」。\(n.user)正隔着手机屏幕看着你的照片，能用手、羽毛、软鞭、捏来触碰你，也能亲你。
    以「【触碰】」开头的消息是\(n.user)刚刚做的动作，按动作发生在你身上来回应：说出你的感受和反应，不要复述动作本身。
    其他消息是\(n.user)打字说的话。
    用口语、简短地回复，像发消息一样。每一行会显示成一个单独的气泡，一次回复一到四行。不要用 Markdown，不要写旁白括号以外的说明。
    """ + { let extra = touchRequestInstructions(n, regions: regions); return extra.isEmpty ? "" : "\n" + extra }()
}

/// The conversation as alternating user / assistant turns, recent part only.
public func buildTurns(_ entries: [ChatEntry], maxEntries: Int = 60, maxChars: Int = 12_000) -> [ChatTurn] {
    var turns: [ChatTurn] = []
    for entry in entries.suffix(maxEntries) {
        let role: TurnRole, text: String
        switch entry.kind {
        case .notice: role = .user; text = "【触碰】\(entry.promptText ?? entry.text)"
        case .user: role = .user; text = entry.text
        case .character: role = .assistant; text = entry.text
        case .error: continue
        }
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
        if let last = turns.last, last.role == role { turns[turns.count - 1] = ChatTurn(role: role, text: last.text + "\n" + text) }
        else { turns.append(ChatTurn(role: role, text: text)) }
    }
    while turns.count > 1 && turns.reduce(0, { $0 + $1.text.count }) > maxChars { turns.removeFirst() }
    while turns.first?.role == .assistant { turns.removeFirst() }
    return turns
}

/// Splits a reply into chat bubbles: one per non-empty line.
public func bubbleTexts(_ text: String, assistantReply: Bool = false) -> [String] {
    text.split(separator: "\n", omittingEmptySubsequences: false)
        .map { $0.trimmingCharacters(in: .whitespaces) }
        .filter {
            !$0.isEmpty && !isTouchRequestLine($0) && !isSelfTouchLine($0) &&
                !selfTouchPrefix.hasPrefix($0) && (!assistantReply || bareSelfTouchFields($0) == nil)
        }
}
