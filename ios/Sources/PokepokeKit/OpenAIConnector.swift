import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct ConnectorError: LocalizedError, Sendable, Equatable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }
}

/// Any service that speaks the OpenAI chat-completions format (including OpenRouter, DeepSeek and Ollama).
public struct OpenAIConnector: ChatConnector {
    public var baseURL: String
    public var apiKey: String
    public var model: String

    public init(baseURL: String = PokepokeSettings.openRouterURL, apiKey: String, model: String) {
        self.baseURL = baseURL
        self.apiKey = apiKey
        self.model = model
    }

    public func reply(request: ChatRequest, turn: TurnPayload, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let model = model.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !model.isEmpty else { throw ConnectorError("还没有填模型名") }
        let url = try endpoint()
        let body = try Self.makeBody(model: model, system: request.system, turns: request.turns, stream: true)
        let http = makeRequest(url: url, body: body, accept: "text/event-stream")

        let (bytes, response) = try await Self.streamSession.bytes(for: http)
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        let contentType = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
        guard (200..<300).contains(status) else {
            let detail = try await Self.readErrorDetail(bytes: bytes)
            throw ConnectorError(Self.httpMessage(status: status, detail: detail))
        }

        // A few compatible servers ignore `stream=true` and return one ordinary JSON object. Parse that shape too.
        if !contentType.contains("text/event-stream") {
            let data = try await Self.collect(bytes: bytes)
            let json = try Self.object(data: data)
            if let error = Self.errorText(json) { throw ConnectorError(error) }
            let text = Self.replyText(from: json) ?? ""
            if !text.isEmpty { onDelta(text) }
            return text
        }

        var full = ""
        var dataLines: [String] = []
        for try await line in bytes.rawLines {
            try Task.checkCancellation()
            let line = String(line)
            if line.isEmpty {
                if !dataLines.isEmpty {
                    let payload = dataLines.joined(separator: "\n")
                    dataLines.removeAll(keepingCapacity: true)
                    if payload == "[DONE]" { break }
                    if let json = try? Self.object(data: Data(payload.utf8)) {
                        if let error = Self.errorText(json) { throw ConnectorError(error) }
                        let delta = Self.delta(from: json)
                        if !delta.isEmpty {
                            full.append(contentsOf: delta)
                            onDelta(delta)
                        }
                    }
                }
            } else if line.hasPrefix("data:") {
                var value = String(line.dropFirst(5))
                if value.first == " " { value.removeFirst() }
                dataLines.append(value)
            }
        }
        // Servers are allowed to omit the final blank line before EOF.
        if !dataLines.isEmpty, let json = try? Self.object(data: Data(dataLines.joined(separator: "\n").utf8)) {
            if let error = Self.errorText(json) { throw ConnectorError(error) }
            let delta = Self.delta(from: json)
            if !delta.isEmpty { full.append(contentsOf: delta); onDelta(delta) }
        }
        return full
    }

    /// A short non-streaming request used by Settings' “测试连接” button.
    public func diagnose() async throws -> String {
        let model = model.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !model.isEmpty else { throw ConnectorError("还没有填模型名") }
        var request = makeRequest(url: try endpoint(), body: try Self.makeBody(
            model: model,
            system: "你是连接测试。",
            turns: [ChatTurn(role: .user, text: "用一个字回复：好")],
            stream: false
        ), accept: "application/json")
        request.timeoutInterval = 20
        let (data, response) = try await Self.requestSession.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard (200..<300).contains(status) else {
            let detail = Self.bestEffortDetail(data: data)
            throw ConnectorError(Self.httpMessage(status: status, detail: detail))
        }
        let json = try Self.object(data: data)
        if let error = Self.errorText(json) { throw ConnectorError(error) }
        return "收到：\((Self.replyText(from: json) ?? "连接成功").trimmingCharacters(in: .whitespacesAndNewlines).prefix(80))"
    }

    // MARK: Wire helpers (internal for protocol tests)

    static func makeBody(model: String, system: String, turns: [ChatTurn], stream: Bool) throws -> Data {
        var messages: [[String: Any]] = [["role": "system", "content": system]]
        messages.append(contentsOf: turns.map { ["role": $0.role == .user ? "user" : "assistant", "content": $0.text] })
        return try JSONSerialization.data(withJSONObject: [
            "model": model,
            "stream": stream,
            "messages": messages
        ])
    }

    /// Returns only textual content. `reasoning_content`, role, finish_reason, null and arbitrary tool values are
    /// intentionally ignored, matching Android's `(value as? String).orEmpty()` filtering.
    public static func delta(from json: [String: Any]) -> String {
        guard let choices = json["choices"] as? [[String: Any]], let choice = choices.first else { return "" }
        if let delta = choice["delta"] as? [String: Any], let text = delta["content"] as? String { return text }
        if let message = choice["message"] as? [String: Any], let text = message["content"] as? String { return text }
        return ""
    }

    static func replyText(from json: [String: Any]) -> String? {
        let content = delta(from: json)
        if !content.isEmpty { return content }
        if let reply = json["reply"] as? String, !reply.isEmpty { return reply }
        return nil
    }

    static func errorText(_ json: [String: Any]) -> String? {
        if let error = json["error"] as? [String: Any] {
            if let message = error["message"] as? String, !message.isEmpty { return message }
            if let code = error["code"] as? String, !code.isEmpty { return code }
            return "服务返回错误"
        }
        if let message = json["message"] as? String, !message.isEmpty { return message }
        return nil
    }

    private func endpoint() throws -> URL {
        let raw = baseURL.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard var components = URLComponents(string: raw), components.scheme != nil, components.host != nil else {
            throw ConnectorError("接口地址不正确")
        }
        components.path = components.path.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/chat/completions"
        guard let url = components.url else { throw ConnectorError("接口地址不正确") }
        return url
    }

    private func makeRequest(url: URL, body: Data, accept: String) -> URLRequest {
        var request = URLRequest(url: url, timeoutInterval: 120)
        request.httpMethod = "POST"
        request.httpBody = body
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(accept, forHTTPHeaderField: "Accept")
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !key.isEmpty { request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization") }
        if baseURL.localizedCaseInsensitiveContains("openrouter.ai") { request.setValue("pokepoke", forHTTPHeaderField: "X-Title") }
        return request
    }

    private static func object(data: Data) throws -> [String: Any] {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ConnectorError("返回的不是 JSON")
        }
        return json
    }

    private static func collect(bytes: URLSession.AsyncBytes) async throws -> Data {
        var text = ""
        for try await line in bytes.rawLines {
            text.append(contentsOf: line)
            text.append("\n")
        }
        return Data(text.utf8)
    }

    private static func readErrorDetail(bytes: URLSession.AsyncBytes) async throws -> String {
        let data = try await collect(bytes: bytes)
        return bestEffortDetail(data: data)
    }

    private static func bestEffortDetail(data: Data) -> String {
        if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let message = errorText(json) {
            return String(message.prefix(300))
        }
        return String((String(data: data, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(300))
    }

    private static func httpMessage(status: Int, detail: String) -> String {
        let suffix = detail.isEmpty ? "" : " \(detail)"
        return "HTTP \(status)\(suffix)"
    }

    private static let requestSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 30
        return URLSession(configuration: configuration)
    }()

    private static let streamSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 10 * 60
        return URLSession(configuration: configuration)
    }()
}
