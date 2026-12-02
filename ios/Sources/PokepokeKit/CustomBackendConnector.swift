import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Where the player's own backend lives and how to authenticate it. The URL may already contain query parameters.
public struct BackendConfig: Hashable, Sendable {
    public var baseURL: String
    public var authHeader: String
    public var token: String
    public init(baseURL: String, authHeader: String = "Authorization", token: String = "") {
        self.baseURL = baseURL
        self.authHeader = authHeader
        self.token = token
    }
}

public struct BackendFeatures: Hashable, Sendable {
    public var protocolVersion: Int
    public var sessionStream: Bool
    public init(protocolVersion: Int, sessionStream: Bool) {
        self.protocolVersion = protocolVersion
        self.sessionStream = sessionStream
    }
}

public struct BackendHTTPError: LocalizedError, Sendable, Equatable {
    public let code: Int
    public let message: String
    public init(code: Int, message: String) { self.code = code; self.message = message }
    public var errorDescription: String? { message }
}

public struct BackendEvent: Hashable, Sendable {
    public var seq: Int
    public var type: String
    public var text: String?
    /// For `touch_request` events.
    public var request: TouchRequest?
    public var selfTouch: SelfTouch?
    public init(seq: Int, type: String, text: String?) {
        self.seq = seq; self.type = type.lowercased(); self.text = text
    }
}

public struct ServerSentEvent: Hashable, Sendable {
    public var data: String
    public var event: String?
    public init(data: String, event: String?) { self.data = data; self.event = event }
}

/// The small SSE parser is public so a host app can test its backend without opening a socket.
public enum BackendSSE {
    public static func parse(_ text: String) -> [ServerSentEvent] {
        var result: [ServerSentEvent] = []
        var data: [String] = []
        var name: String?
        func flush() {
            guard !data.isEmpty else { name = nil; return }
            result.append(ServerSentEvent(data: data.joined(separator: "\n"), event: name))
            data.removeAll(keepingCapacity: true)
            name = nil
        }
        for raw in text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            let line = String(raw)
            if line.isEmpty { flush() }
            else if line.hasPrefix(":") { continue }
            else if line.hasPrefix("data:") {
                var value = String(line.dropFirst(5)); if value.first == " " { value.removeFirst() }
                data.append(value)
            } else if line.hasPrefix("event:") { name = String(line.dropFirst(6)).trimmingCharacters(in: .whitespaces) }
        }
        flush()
        return result
    }
}

/// Protocol v1 connector. It accepts the three response shapes used by the Android implementation:
/// direct JSON, a streaming response from POST /events, and an async job followed via SSE/long-polling.
public struct CustomBackendConnector: ChatConnector {
    public let config: BackendConfig
    /// A `touch_request` event: the character asking to be kissed or touched somewhere. Called off the main actor.
    public let onTouchRequest: @Sendable (TouchRequest) -> Void

    public let onSelfTouch: @Sendable (SelfTouch) -> Void

    public init(
        _ config: BackendConfig,
        onSelfTouch: @escaping @Sendable (SelfTouch) -> Void = { _ in },
        onTouchRequest: @escaping @Sendable (TouchRequest) -> Void = { _ in }
    ) {
        self.config = config
        self.onTouchRequest = onTouchRequest
        self.onSelfTouch = onSelfTouch
    }

    public func reply(request: ChatRequest, turn: TurnPayload, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let submitted = try await submit(Self.turnBody(turn, type: "interaction"))
        switch submitted {
        case .direct(let text):
            if !text.isEmpty { onDelta(text) }
            return text
        case .stream(let bytes):
            return try await readDirectStream(bytes: bytes, onDelta: onDelta)
        case .job(let id):
            return try await followJob(id, onDelta: onDelta)
        }
    }

    /// GET /ping, useful for Settings and diagnostics.
    public func features() async -> BackendFeatures? {
        do {
            let json = try await getJSON(path: ["ping"])
            return BackendFeatures(
                protocolVersion: (json["protocol"] as? Int) ?? 1,
                sessionStream: ((json["features"] as? [String: Any])?["session_stream"] as? Bool) == true
            )
        } catch { return nil }
    }

    /// Each stage gets a plain-language line, matching Android's connection test.
    public func diagnose(probe: TurnPayload) async -> [String] {
        var lines: [String] = []
        do {
            let json = try await getJSON(path: ["ping"])
            try Self.checkProtocol(json)
            let protocolVersion = (json["protocol"] as? Int) ?? 1
            let stream = ((json["features"] as? [String: Any])?["session_stream"] as? Bool) == true
            lines.append("探活 /ping：通（协议 \(protocolVersion)\(stream ? "，支持主动消息" : "")）")
        } catch let error as BackendHTTPError where error.code == 404 {
            lines.append("探活 /ping：没有这个接口（可选，不影响使用）")
        } catch {
            return lines + ["探活 /ping：连不上（\(Self.friendly(error))）"]
        }

        let submitted: Submitted
        do { submitted = try await submit(Self.turnBody(probe, type: "ping")) }
        catch { return lines + ["提交 /events：失败（\(Self.friendly(error))）"] }
        switch submitted {
        case .direct:
            return lines + ["提交 /events：通（直接返回 JSON）", "接收流 / 断线续接：这种返回方式不需要"]
        case .stream(let bytes):
            do {
                _ = try await readDirectStream(bytes: bytes, onDelta: { _ in })
                return lines + ["提交 /events：通（直接以流返回）", "接收流：收到了完整回复", "断线续接：这种返回方式不需要"]
            } catch {
                return lines + ["提交 /events：通（直接以流返回）", "接收流：流在中途断开", "断线续接：这种返回方式不需要"]
            }
        case .job(let id):
            return lines + ["提交 /events：通（异步任务 \(id.prefix(12))）", "接收流：已交给后台任务接收", "断线续接：按 seq 自动续接"]
        }
    }

    /// Follows the optional proactive-message stream until the task is cancelled.
    public func followSession(
        afterSeq: Int,
        onTouchRequest: @escaping @Sendable (Int, TouchRequest) async -> Void = { _, _ in },
        onSelfTouch: @escaping @Sendable (Int, SelfTouch) async -> Void = { _, _ in },
        onMessage: @escaping @Sendable (Int, String) async -> Void
    ) async {
        let last = SeqBox(afterSeq)
        var backoff = 0
        while !Task.isCancelled {
            do {
                let bytes = try await streamBytes(path: ["stream"], query: ["after_seq": String(last.value)])
                backoff = 0
                try await readSSE(bytes: bytes, onHeartbeat: {}, onEvent: { event in
                    guard let parsed = Self.parseEvent(data: event.data, eventName: event.event), parsed.seq > last.value else { return true }
                    last.value = parsed.seq
                    if (parsed.type == "message" || parsed.type == "final"), let text = parsed.text, !text.isEmpty {
                        await onMessage(parsed.seq, text)
                    }
                    if let request = parsed.request { await onTouchRequest(parsed.seq, request) }
                    if let action = parsed.selfTouch { await onSelfTouch(parsed.seq, action) }
                    return true
                })
            } catch is CancellationError { return }
            catch let error as BackendHTTPError where (400..<500).contains(error.code) && error.code != 408 && error.code != 429 { return }
            catch { backoff += 1 }
            if Task.isCancelled { return }
            let milliseconds = min(30_000, 1_000 << min(backoff, 5))
            try? await Task.sleep(nanoseconds: UInt64(milliseconds) * 1_000_000)
        }
    }

    // MARK: Parsing and request body

    public static func turnBody(_ turn: TurnPayload, type: String) -> [String: Any] {
        let touches: [[String: Any]] = turn.touches.map { item in
            [
                "id": item.action.id,
                "tool": item.action.tool.wireName,
                "gesture": item.action.gesture.rawValue,
                "from": item.action.from ?? NSNull(),
                "to": item.action.to ?? NSNull(),
                "prompt_text": item.promptText,
                "notice_text": item.noticeText
            ]
        }
        let items: [[String: Any]] = turn.items.map { item in
            switch item {
            case .touch(let action, let prompt, _): return ["kind": "touch", "touch_id": action.id, "text": prompt]
            case .text(let text): return ["kind": "text", "text": text]
            }
        }
        return [
            "protocol": 1,
            "type": type,
            "request_id": turn.requestId,
            "session_id": turn.sessionId,
            "sent_at": turn.sentAtMillis,
            "names": ["user": turn.names.user, "character": turn.names.character],
            "message": turn.message,
            "text": turn.text ?? NSNull(),
            "regions": turn.regions,
            "fulfills_request_id": turn.fulfillsRequestId ?? NSNull(),
            "touches": touches,
            "items": items
        ]
    }

    public static func parseEvent(data: String, eventName: String? = nil) -> BackendEvent? {
        if data == "[DONE]" { return BackendEvent(seq: Int.max, type: "done", text: nil) }
        guard let object = try? jsonObject(Data(data.utf8)) else { return nil }
        return parseEvent(object: object, eventName: eventName)
    }

    public static func parseEvent(object: [String: Any], eventName: String? = nil) -> BackendEvent? {
        let seq = object["seq"] as? Int ?? 0
        let explicit = (object["type"] as? String ?? object["kind"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let type = (explicit?.isEmpty == false ? explicit : eventName)?.lowercased() ?? {
            if object["delta"] != nil { return "delta" }
            if object["reply"] != nil { return "final" }
            if object["error"] != nil { return "error" }
            return ""
        }()
        guard !type.isEmpty else { return nil }
        if type == "touch_request" {
            var event = BackendEvent(seq: seq, type: type, text: nil)
            event.request = TouchRequest(json: object["request"] as? [String: Any] ?? object)
            return event
        }
        if type == "touch_self_action" {
            let fields = object["payload"] as? [String: Any] ?? object
            var event = BackendEvent(seq: seq, type: type, text: nil)
            event.selfTouch = SelfTouch(
                region: fields["region"] as? String, action: fields["action"] as? String,
                intensity: fields["intensity"] as? String, speed: fields["speed"] as? String,
                id: fields["action_id"] as? String ?? fields["id"] as? String
            )
            return event
        }
        let text: String?
        switch type {
        case "error": text = errorText(object) ?? (object["text"] as? String)
        case "delta": text = (object["text"] as? String) ?? (object["delta"] as? String)
        default: text = replyText(object) ?? (object["text"] as? String)
        }
        return BackendEvent(seq: seq, type: type, text: text)
    }

    public static func replyText(_ object: [String: Any]) -> String? {
        if let reply = object["reply"] as? String, !reply.isEmpty { return reply }
        if let text = object["text"] as? String, !text.isEmpty { return text }
        if let content = object["content"] as? String, !content.isEmpty { return content }
        if let messages = object["messages"] as? [String] { return messages.joined(separator: "\n") }
        return nil
    }

    public static func errorText(_ object: [String: Any]) -> String? {
        if let error = object["error"] as? [String: Any] {
            if let message = error["message"] as? String, !message.isEmpty { return message }
            if let code = error["code"] as? String, !code.isEmpty { return code }
            return "后端返回错误"
        }
        if let error = object["error"] as? String, !error.isEmpty { return error }
        if let message = object["message"] as? String, !message.isEmpty { return message }
        return nil
    }

    // MARK: Transport

    private final class SeqBox: @unchecked Sendable {
        var value: Int
        init(_ value: Int) { self.value = value }
    }

    private final class TextBox: @unchecked Sendable {
        var value = ""
    }

    private enum Submitted {
        case job(String)
        case direct(String)
        case stream(URLSession.AsyncBytes)
    }

    private func submit(_ body: [String: Any]) async throws -> Submitted {
        let data = try JSONSerialization.data(withJSONObject: body, options: [])
        var attempt = 0
        while true {
            try Task.checkCancellation()
            do {
                let (bytes, response) = try await Self.requestSession.bytes(for: makeRequest(path: ["events"], method: "POST", body: data, accept: "application/json, text/event-stream"))
                let status = (response as? HTTPURLResponse)?.statusCode ?? -1
                guard (200..<300).contains(status) else {
                    let detail = Self.bestEffortDetail(try await Self.collect(bytes: bytes))
                    throw Self.httpError(status: status, detail: detail)
                }
                let type = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
                if type.contains("text/event-stream") { return .stream(bytes) }
                let json = try Self.jsonObject(try await Self.collect(bytes: bytes))
                try Self.checkProtocol(json)
                if let job = json["job_id"] as? String, !job.isEmpty { return .job(job) }
                if let error = Self.errorText(json) { throw ConnectorError(error) }
                guard let reply = Self.replyText(json) else { throw ConnectorError("返回里没有 job_id，也没有 reply") }
                return .direct(reply)
            } catch let error as BackendHTTPError {
                if error.code < 500 || attempt >= 2 { throw error }
            } catch is CancellationError { throw CancellationError() }
            catch let error as URLError where attempt < 2 {
                _ = error
            } catch let error as ConnectorError {
                if !error.message.hasPrefix("HTTP") || attempt >= 2 { throw error }
            } catch {
                if attempt >= 2 { throw error }
            }
            attempt += 1
            try? await Task.sleep(nanoseconds: UInt64(1_000 << attempt) * 1_000_000)
        }
    }

    private func readDirectStream(bytes: URLSession.AsyncBytes, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let full = TextBox()
        try await readSSE(bytes: bytes, onHeartbeat: {}, onEvent: { event in
            guard let parsed = Self.parseEvent(data: event.data, eventName: event.event) else { return true }
            switch parsed.type {
            case "delta": if let text = parsed.text, !text.isEmpty { full.value.append(contentsOf: text); onDelta(text) }
            case "final": if full.value.isEmpty, let text = parsed.text, !text.isEmpty { full.value = text; onDelta(text) }
            case "error": throw ConnectorError(parsed.text ?? "后端返回错误")
            case "touch_request": if let request = parsed.request { onTouchRequest(request) }
            case "touch_self_action": if let action = parsed.selfTouch { onSelfTouch(action) }
            case "done": return false
            default: break
            }
            return true
        })
        return full.value
    }

    private final class JobProgress: @unchecked Sendable {
        var lastSeq: Int
        var pending: [Int: BackendEvent] = [:]
        var text = ""
        var final: String?
        var failure: String?
        var finished = false
        var lastProgress = Date()
        init(after: Int = 0) { lastSeq = after }
    }

    private func followJob(_ jobID: String, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let progress = JobProgress()
        let deadline = Date().addingTimeInterval(10 * 60)
        var streamSupported: Bool? = nil
        var backoff = 0
        while !progress.finished {
            try Task.checkCancellation()
            if Date() > deadline {
                await cancel(jobID)
                throw ConnectorError("等了太久还没有回复，已取消")
            }
            do {
                if streamSupported != false {
                    let bytes = try await streamBytes(path: ["jobs", jobID, "events", "stream"], query: ["after_seq": String(progress.lastSeq)])
                    streamSupported = true
                    backoff = 0
                    try await readSSE(bytes: bytes, onHeartbeat: {}, onEvent: { event in
                        if let parsed = Self.parseEvent(data: event.data, eventName: event.event) {
                            Self.publish(parsed, progress: progress, onDelta: onDelta, onRequest: onTouchRequest, onSelfTouch: onSelfTouch)
                        }
                        return !progress.finished
                    })
                } else {
                    let state = try await poll(jobID: jobID, after: progress.lastSeq, waitMilliseconds: 20_000)
                    try applyState(state, progress: progress, onDelta: onDelta)
                    backoff = 0
                }
            } catch let error as BackendHTTPError {
                if streamSupported == nil && [404, 405, 501].contains(error.code) {
                    streamSupported = false
                } else if (400..<500).contains(error.code) && ![408, 429].contains(error.code) {
                    throw error
                } else { backoff += 1 }
            } catch is CancellationError {
                await cancel(jobID)
                throw CancellationError()
            } catch {
                backoff += 1
            }
            if !progress.finished {
                // Catch up missed events after a dropped stream before reopening it. This also acts as the Android
                // watchdog when a backend sends no heartbeat bytes for a while.
                if let state = try? await poll(jobID: jobID, after: progress.lastSeq, waitMilliseconds: 0) {
                    try? applyState(state, progress: progress, onDelta: onDelta)
                }
                let delayMs = backoff == 0 ? 300 : min(8_000, 500 << min(backoff, 4))
                try? await Task.sleep(nanoseconds: UInt64(delayMs) * 1_000_000)
            }
        }
        if let failure = progress.failure { throw ConnectorError(failure) }
        return progress.final ?? progress.text
    }

    private static func publish(_ event: BackendEvent, progress: JobProgress, onDelta: @escaping @Sendable (String) -> Void,
                                onRequest: @Sendable (TouchRequest) -> Void, onSelfTouch: @Sendable (SelfTouch) -> Void) {
        guard !progress.finished, event.seq > progress.lastSeq else { return }
        progress.pending[event.seq] = event
        while let next = progress.pending.removeValue(forKey: progress.lastSeq + 1) {
            progress.lastSeq = next.seq
            progress.lastProgress = Date()
            switch next.type {
            case "delta": if let text = next.text { progress.text.append(contentsOf: text); onDelta(text) }
            case "final": if progress.text.isEmpty { progress.final = next.text ?? ""; if let text = next.text, !text.isEmpty { onDelta(text) } } else { progress.final = next.text ?? progress.text }
            case "error": progress.failure = next.text ?? "后端返回错误"; progress.finished = true
            case "touch_request": if let request = next.request { onRequest(request) }
            case "touch_self_action": if let action = next.selfTouch { onSelfTouch(action) }
            case "done": progress.finished = true
            default: break
            }
        }
    }

    private func applyState(_ state: [String: Any], progress: JobProgress, onDelta: @escaping @Sendable (String) -> Void) throws {
        if let events = state["events"] as? [[String: Any]] {
            for object in events { if let event = Self.parseEvent(object: object) { Self.publish(event, progress: progress, onDelta: onDelta, onRequest: onTouchRequest, onSelfTouch: onSelfTouch) } }
        }
        let status = (state["status"] as? String ?? "").lowercased()
        let hasMore = (state["has_more"] as? Bool) == true
        guard !hasMore, ["done", "error", "cancelled"].contains(status) else { return }
        if !progress.finished {
            if status == "done", progress.final == nil { progress.final = Self.replyText(state) }
            if status == "error" { progress.failure = Self.errorText(state) ?? "后端回复失败" }
            if status == "cancelled" { progress.failure = "后端取消了这次回复" }
            progress.finished = true
        }
    }

    private func poll(jobID: String, after: Int, waitMilliseconds: Int) async throws -> [String: Any] {
        do {
            return try await getJSON(path: ["jobs", jobID, "events"], query: [
                "after_seq": String(after), "limit": "100", "wait_ms": String(waitMilliseconds)
            ])
        } catch let error as BackendHTTPError where error.code == 404 {
            return try await getJSON(path: ["jobs", jobID])
        }
    }

    private func cancel(_ jobID: String) async {
        _ = try? await dataRequest(path: ["jobs", jobID, "cancel"], method: "POST", body: Data("{}".utf8), accept: "application/json")
    }

    private func getJSON(path: [String], query: [String: String] = [:]) async throws -> [String: Any] {
        let (data, response) = try await dataRequest(path: path, method: "GET", body: nil, accept: "application/json, text/event-stream", query: query)
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard (200..<300).contains(status) else { throw Self.httpError(status: status, detail: Self.bestEffortDetail(data)) }
        return try Self.jsonObject(data)
    }

    private func streamBytes(path: [String], query: [String: String] = [:]) async throws -> URLSession.AsyncBytes {
        let (bytes, response) = try await Self.streamSession.bytes(for: makeRequest(path: path, method: "GET", body: nil, accept: "text/event-stream", query: query))
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard (200..<300).contains(status) else {
            let data = try await Self.collect(bytes: bytes)
            throw Self.httpError(status: status, detail: Self.bestEffortDetail(data))
        }
        return bytes
    }

    private func dataRequest(path: [String], method: String, body: Data?, accept: String, query: [String: String] = [:]) async throws -> (Data, URLResponse) {
        try await Self.requestSession.data(for: makeRequest(path: path, method: method, body: body, accept: accept, query: query))
    }

    private func makeRequest(path: [String], method: String, body: Data?, accept: String, query: [String: String] = [:]) throws -> URLRequest {
        guard let url = Self.makeURL(base: config.baseURL, path: path, query: query) else { throw ConnectorError("接口地址格式不对") }
        var request = URLRequest(url: url, timeoutInterval: 75)
        request.httpMethod = method
        request.httpBody = body
        request.setValue(accept, forHTTPHeaderField: "Accept")
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue("1", forHTTPHeaderField: "X-Pokepoke-Protocol")
        let token = config.token.trimmingCharacters(in: .whitespacesAndNewlines)
        if !token.isEmpty {
            let name = config.authHeader.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Authorization" : config.authHeader.trimmingCharacters(in: .whitespacesAndNewlines)
            let value = name.caseInsensitiveCompare("Authorization") == .orderedSame && !token.contains(" ") ? "Bearer \(token)" : token
            request.setValue(value, forHTTPHeaderField: name)
        }
        return request
    }

    private static func makeURL(base: String, path: [String], query: [String: String]) -> URL? {
        guard var components = URLComponents(string: base.trimmingCharacters(in: .whitespacesAndNewlines)), components.scheme != nil, components.host != nil else { return nil }
        var basePath = components.path
        while basePath.hasSuffix("/") { basePath.removeLast() }
        let encoded = path.map { $0.addingPercentEncoding(withAllowedCharacters: CharacterSet.urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? $0 }
        components.path = basePath + "/" + encoded.joined(separator: "/")
        var items = components.queryItems ?? []
        for (key, value) in query {
            items.removeAll { $0.name == key }
            items.append(URLQueryItem(name: key, value: value))
        }
        components.queryItems = items.isEmpty ? nil : items
        return components.url
    }

    private static func checkProtocol(_ json: [String: Any]) throws {
        if let required = json["min_protocol"] as? Int, required > 1 {
            throw ConnectorError("后端要求协议 \(required)，这个 App 只支持到 1，请更新 App")
        }
    }

    private static func jsonObject(_ data: Data) throws -> [String: Any] {
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw ConnectorError("返回的不是 JSON") }
        return object
    }

    private static func collect(bytes: URLSession.AsyncBytes) async throws -> Data {
        var text = ""
        for try await line in bytes.rawLines { text.append(contentsOf: line); text.append("\n") }
        return Data(text.utf8)
    }

    private static func bestEffortDetail(_ data: Data) -> String {
        if let object = try? jsonObject(data), let text = errorText(object) { return String(text.prefix(300)) }
        return String((String(data: data, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(300))
    }

    private static func httpError(status: Int, detail: String) -> BackendHTTPError {
        let hint: String
        switch status {
        case 401, 403: hint = "鉴权失败，检查 Token 和请求头名"
        case 404: hint = "路径不存在，检查接口地址"
        case 426: hint = "后端要求更新的 App 版本"
        case 500...599: hint = "后端出错"
        default: hint = "请求被拒绝"
        }
        return BackendHTTPError(code: status, message: "HTTP \(status)：\(hint)\(detail.isEmpty ? "" : "（\(detail)）")")
    }

    private static func friendly(_ error: Error) -> String {
        if let localized = (error as? LocalizedError)?.errorDescription { return localized }
        return (error as NSError).localizedDescription
    }

    private func readSSE(bytes: URLSession.AsyncBytes, onHeartbeat: @escaping @Sendable () -> Void, onEvent: @escaping @Sendable (ServerSentEvent) async throws -> Bool) async throws {
        var data: [String] = []
        var name: String?
        func flush() async throws -> Bool {
            guard !data.isEmpty else { name = nil; return true }
            let event = ServerSentEvent(data: data.joined(separator: "\n"), event: name)
            data.removeAll(keepingCapacity: true); name = nil
            return try await onEvent(event)
        }
        for try await raw in bytes.rawLines {
            try Task.checkCancellation()
            let line = String(raw)
            if line.isEmpty {
                if try await !flush() { return }
            } else if line.hasPrefix(":") { onHeartbeat() }
            else if line.hasPrefix("data:") {
                var value = String(line.dropFirst(5)); if value.first == " " { value.removeFirst() }
                data.append(value)
            } else if line.hasPrefix("event:") { name = String(line.dropFirst(6)).trimmingCharacters(in: .whitespaces) }
        }
        _ = try await flush()
    }

    private static let requestSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 75
        configuration.timeoutIntervalForResource = 10 * 60
        return URLSession(configuration: configuration)
    }()

    /// 30 seconds without a byte (heartbeats arrive about every 15 seconds) is a dropped stream, same as Android.
    private static let streamSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 24 * 60 * 60
        return URLSession(configuration: configuration)
    }()
}

extension TouchTool {
    /// The name on the wire, matching Android's `tool.name.lowercase()` (`soft_whip`, not `softWhip`).
    public var wireName: String { self == .softWhip ? "soft_whip" : rawValue }
}
