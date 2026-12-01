import Foundation

/// The four ways pokepoke can receive a reply. Raw values are kept stable because older iOS builds wrote them to JSON.
public enum ConnectionMode: String, Codable, CaseIterable, Sendable {
    case offline
    case openAI
    case customBackend
    case mcpBridge

    /// Decode names used by early Android/iOS previews as well as the current wire name.
    public init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer().decode(String.self)
        switch value.lowercased() {
        case "offline", "demo": self = .offline
        case "openai", "open_ai", "openai-compatible": self = .openAI
        case "custombackend", "custom_backend", "webhook", "backend": self = .customBackend
        case "mcpbridge", "mcp_bridge", "mcp": self = .mcpBridge
        default: self = .offline
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }

    public var label: String {
        switch self {
        case .offline: "离线演示"
        case .openAI: "OpenAI 兼容接口"
        case .customBackend: "自建后端"
        case .mcpBridge: "MCP 桥接"
        }
    }

    public var hint: String {
        switch self {
        case .offline: "什么都不用填，内置几句回复轮流说"
        case .openAI: "OpenRouter、DeepSeek、本地 Ollama…兼容 /chat/completions 的服务"
        case .customBackend: "接入你自己的聊天后端，共用原来的对话和记忆"
        case .mcpBridge: "让 Claude、ChatGPT 等 AI 客户端来回应，用它原来的对话和记忆"
        }
    }
}

/// Settings shared by the UI and tests.
///
/// Secrets are accepted while decoding for backwards compatibility with preview builds, but are deliberately
/// omitted when encoding. The UI stores them in the Keychain instead, matching Android's Keystore-backed store.
public struct PokepokeSettings: Codable, Equatable, Sendable {
    public var names: Names
    public var persona: String
    public var mode: ConnectionMode
    public var openAIBaseURL: String
    public var openAIModel: String
    public var backendURL: String
    public var backendAuthHeader: String
    public var backendSessionID: String
    public var mcpBridgeURL: String
    public var mcpWakeTargets: [String]

    /// Transient secrets. They are not written by `encode(to:)`.
    public var openAIKey: String
    public var backendToken: String
    public var mcpToken: String

    public static let openRouterURL = "https://openrouter.ai/api/v1"
    public static let mainSession = "main"

    public init(
        names: Names = Names(user: "我", character: "TA"),
        persona: String = "",
        mode: ConnectionMode = .offline,
        openAIBaseURL: String = PokepokeSettings.openRouterURL,
        openAIModel: String = "",
        backendURL: String = "",
        backendAuthHeader: String = "Authorization",
        backendSessionID: String = PokepokeSettings.mainSession,
        mcpBridgeURL: String = "",
        mcpWakeTargets: [String] = ["claude", "gpt"],
        openAIKey: String = "",
        backendToken: String = "",
        mcpToken: String = ""
    ) {
        self.names = names
        self.persona = persona
        self.mode = mode
        self.openAIBaseURL = openAIBaseURL
        self.openAIModel = openAIModel
        self.backendURL = backendURL
        self.backendAuthHeader = backendAuthHeader
        self.backendSessionID = backendSessionID
        self.mcpBridgeURL = mcpBridgeURL
        self.mcpWakeTargets = mcpWakeTargets
        self.openAIKey = openAIKey
        self.backendToken = backendToken
        self.mcpToken = mcpToken
    }

    private enum CodingKeys: String, CodingKey {
        case names, persona, mode
        case openAIBaseURL, openAIModel
        case backendURL, backendAuthHeader, backendSessionID
        case mcpBridgeURL, mcpWakeTargets
        // Legacy preview files sometimes contained these; decode them but never encode them.
        case openAIKey, backendToken, mcpToken
        // Older snapshots used these spellings.
        case characterName, userName, openAiBaseUrl, openAiModel
        case backendUrl, backendAuthHeaderLegacy, backendSessionId, mcpBridgeUrl
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let decodedNames = try c.decodeIfPresent(Names.self, forKey: .names)
        let legacyUser = try c.decodeIfPresent(String.self, forKey: .userName)
        let legacyCharacter = try c.decodeIfPresent(String.self, forKey: .characterName)
        let user = legacyUser ?? decodedNames?.user ?? "我"
        let character = legacyCharacter ?? decodedNames?.character ?? "TA"
        self.init(
            names: Names(user: user, character: character),
            persona: try c.decodeIfPresent(String.self, forKey: .persona) ?? "",
            mode: try c.decodeIfPresent(ConnectionMode.self, forKey: .mode) ?? .offline,
            openAIBaseURL: try c.decodeIfPresent(String.self, forKey: .openAIBaseURL) ??
                (try c.decodeIfPresent(String.self, forKey: .openAiBaseUrl)) ?? Self.openRouterURL,
            openAIModel: try c.decodeIfPresent(String.self, forKey: .openAIModel) ??
                (try c.decodeIfPresent(String.self, forKey: .openAiModel)) ?? "",
            backendURL: try c.decodeIfPresent(String.self, forKey: .backendURL) ??
                (try c.decodeIfPresent(String.self, forKey: .backendUrl)) ?? "",
            backendAuthHeader: try c.decodeIfPresent(String.self, forKey: .backendAuthHeader) ??
                (try c.decodeIfPresent(String.self, forKey: .backendAuthHeaderLegacy)) ?? "Authorization",
            backendSessionID: try c.decodeIfPresent(String.self, forKey: .backendSessionID) ??
                (try c.decodeIfPresent(String.self, forKey: .backendSessionId)) ?? Self.mainSession,
            mcpBridgeURL: try c.decodeIfPresent(String.self, forKey: .mcpBridgeURL) ??
                (try c.decodeIfPresent(String.self, forKey: .mcpBridgeUrl)) ?? "",
            mcpWakeTargets: try c.decodeIfPresent([String].self, forKey: .mcpWakeTargets) ?? ["claude", "gpt"],
            openAIKey: try c.decodeIfPresent(String.self, forKey: .openAIKey) ?? "",
            backendToken: try c.decodeIfPresent(String.self, forKey: .backendToken) ?? "",
            mcpToken: try c.decodeIfPresent(String.self, forKey: .mcpToken) ?? ""
        )
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(names, forKey: .names)
        try c.encode(persona, forKey: .persona)
        try c.encode(mode, forKey: .mode)
        try c.encode(openAIBaseURL, forKey: .openAIBaseURL)
        try c.encode(openAIModel, forKey: .openAIModel)
        try c.encode(backendURL, forKey: .backendURL)
        try c.encode(backendAuthHeader, forKey: .backendAuthHeader)
        try c.encode(backendSessionID, forKey: .backendSessionID)
        try c.encode(mcpBridgeURL, forKey: .mcpBridgeURL)
        try c.encode(mcpWakeTargets, forKey: .mcpWakeTargets)
    }

    public var effectiveNames: Names {
        Names(
            user: names.user.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "我" : names.user,
            character: names.character.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "TA" : names.character
        )
    }
}
