import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct ConnectorError: LocalizedError, Sendable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }
}

/// Any service that speaks the OpenAI chat-completions format (streaming, server-sent events). OpenRouter by default.
public struct OpenAIConnector: ChatConnector {
    public var baseURL: String
    public var apiKey: String
    public var model: String
    public init(baseURL: String = "https://openrouter.ai/api/v1", apiKey: String, model: String) {
        self.baseURL = baseURL; self.apiKey = apiKey; self.model = model
    }

    public func reply(request: ChatRequest, turn: TurnPayload, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let model = model.trimmingCharacters(in: .whitespaces)
        guard !model.isEmpty else { throw ConnectorError("还没有填模型名") }
        let base = baseURL.trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: base + "/chat/completions") else { throw ConnectorError("接口地址不正确") }
        var messages: [[String: String]] = [["role": "system", "content": request.system]]
        messages += request.turns.map { ["role": $0.role == .user ? "user" : "assistant", "content": $0.text] }
        var http = URLRequest(url: url, timeoutInterval: 120)
        http.httpMethod = "POST"
        http.setValue("application/json", forHTTPHeaderField: "Content-Type")
        http.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        let key = apiKey.trimmingCharacters(in: .whitespaces)
        if !key.isEmpty { http.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization") }
        // OpenRouter's optional app attribution; generic on purpose.
        if base.contains("openrouter.ai") { http.setValue("pokepoke", forHTTPHeaderField: "X-Title") }
        http.httpBody = try JSONSerialization.data(withJSONObject: ["model": model, "stream": true, "messages": messages])

        let (bytes, response) = try await URLSession.shared.bytes(for: http)
        if let status = (response as? HTTPURLResponse)?.statusCode, !(200..<300).contains(status) {
            var detail = ""
            for try await line in bytes.lines { detail += line; if detail.count > 300 { break } }
            throw ConnectorError("HTTP \(status) \(detail.prefix(300))")
        }
        var full = ""
        for try await line in bytes.lines {
            try Task.checkCancellation()
            guard line.hasPrefix("data:") else { continue }
            let data = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            if data == "[DONE]" { break }
            guard let json = try? JSONSerialization.jsonObject(with: Data(data.utf8)) as? [String: Any] else { continue }
            // Some services (OpenRouter among them) report failures inside the stream.
            if let error = json["error"] as? [String: Any] {
                throw ConnectorError((error["message"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "服务返回错误")
            }
            guard let choice = (json["choices"] as? [[String: Any]])?.first else { continue }
            let delta = ((choice["delta"] as? [String: Any])?["content"] as? String)
                ?? ((choice["message"] as? [String: Any])?["content"] as? String) ?? ""
            if !delta.isEmpty { full += delta; onDelta(delta) }
        }
        return full
    }
}
