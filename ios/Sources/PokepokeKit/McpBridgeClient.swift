import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum BridgeState: String, Sendable, CaseIterable, Equatable {
    case listening, reconnecting, idle, offline
}

public enum BridgeNotice: Sendable, Equatable {
    case reply(id: Int, text: String)
    case expired(id: Int, seq: Int)
    case delivered(id: Int, seq: Int)
    /// The AI called `poke_request_touch`.
    case touchRequest(id: Int, request: TouchRequest)

    public var id: Int {
        switch self {
        case .reply(let id, _), .expired(let id, _), .delivered(let id, _), .touchRequest(let id, _): return id
        }
    }

    public var seq: Int? {
        switch self { case .reply, .touchRequest: return nil; case .expired(_, let seq), .delivered(_, let seq): return seq }
    }
}

public struct BridgeAccepted: Hashable, Sendable {
    public var seq: Int
    public var state: BridgeState
    public init(seq: Int, state: BridgeState) { self.seq = seq; self.state = state }
}

/// Buffers a notice when a bridge reconnects with a gap, and drains only contiguous event ids. This prevents a reply
/// from being delivered before an earlier expiry/delivery receipt that was still in flight.
public final class BridgeNoticeQueue: @unchecked Sendable {
    private let lock = NSLock()
    private var lastID: Int
    private var pending: [Int: BridgeNotice] = [:]

    public init(afterID: Int = 0) { lastID = afterID }
    public var cursor: Int { lock.lock(); defer { lock.unlock() }; return lastID }

    @discardableResult
    public func append(_ notice: BridgeNotice) -> [BridgeNotice] {
        lock.lock(); defer { lock.unlock() }
        guard notice.id > lastID else { return [] }
        pending[notice.id] = notice
        var ready: [BridgeNotice] = []
        while let next = pending.removeValue(forKey: lastID + 1) {
            lastID = next.id
            ready.append(next)
        }
        return ready
    }
}

/// Status-light policy. The bridge may close an SSE socket briefly; keep the last known state for 60 seconds before
/// turning the dot grey, matching the relaxed grace period of the current bridge worker.
public struct BridgeConnectionTracker: Sendable {
    public private(set) var connectedAt: Date?
    public private(set) var lastByteAt: Date?
    public let graceInterval: TimeInterval

    public init(graceInterval: TimeInterval = 60) {
        self.graceInterval = graceInterval
    }

    public mutating func connected(at date: Date = Date()) {
        connectedAt = date; lastByteAt = date
    }

    public mutating func receivedByte(at date: Date = Date()) { lastByteAt = date }

    public func shouldReportOffline(at date: Date = Date()) -> Bool {
        guard let connectedAt else { return true }
        return date.timeIntervalSince(connectedAt) >= graceInterval && date.timeIntervalSince(lastByteAt ?? connectedAt) >= graceInterval
    }
}

/// The phone half of mcp-bridge. Pairing tokens are sent as `Authorization: Bearer …`.
public final class McpBridgeClient: @unchecked Sendable {
    public let baseURL: String
    public let token: String

    public init(baseURL: String, token: String) {
        self.baseURL = baseURL
        self.token = token
    }

    public func send(requestID: String, message: String, text: String?, touches: [[String: Any]], sentAt: Int64,
                     regions: [String] = [], fulfillsRequestID: String? = nil) async throws -> BridgeAccepted {
        let data = try JSONSerialization.data(withJSONObject: touches)
        return try await send(requestID: requestID, message: message, text: text, touchesJSON: data, sentAt: sentAt,
                              regions: regions, fulfillsRequestID: fulfillsRequestID)
    }

    /// Send a pre-encoded touch array so Swift 6 callers can move the request across an actor boundary without
    /// carrying Foundation's non-Sendable `Any` values.
    public func send(requestID: String, message: String, text: String?, touchesJSON: Data, sentAt: Int64,
                     regions: [String] = [], fulfillsRequestID: String? = nil) async throws -> BridgeAccepted {
        let touches = (try? JSONSerialization.jsonObject(with: touchesJSON)) as? [[String: Any]] ?? []
        let body: [String: Any] = [
            "request_id": requestID,
            "message": message,
            "text": text ?? NSNull(),
            "touches": touches,
            "sent_at": sentAt,
            "regions": regions,
            "fulfills_request_id": fulfillsRequestID ?? NSNull()
        ]
        return try accepted(try await post(path: ["app", "events"], body: body))
    }

    public func resend(seq: Int) async throws -> BridgeAccepted {
        try accepted(try await post(path: ["app", "resend"], body: ["seq": seq]))
    }

    public func ping() async throws -> String {
        let json = try await get(path: ["app", "ping"])
        let state = Self.parseState(json["state"] as? String ?? "")
        return "桥接：通（AI \(Self.stateLabel(state))）"
    }

    /// Follows `/app/stream`. Reconnects after drops, keeps notices ordered, and does not flash grey for a transient
    /// EOF inside the 60-second grace period.
    public func follow(
        afterID: Int,
        onState: @escaping @Sendable (BridgeState) async -> Void,
        onNotice: @escaping @Sendable (BridgeNotice) async -> Void
    ) async {
        let queue = BridgeNoticeQueue(afterID: afterID)
        let tracker = TrackerBox()
        var backoff = 0
        var connectedOnce = false

        while !Task.isCancelled {
            var failed = false
            do {
                let bytes = try await streamBytes(path: ["app", "stream"], query: ["after": String(queue.cursor)])
                tracker.connected()
                connectedOnce = true
                backoff = 0
                try await readSSE(bytes: bytes, onHeartbeat: {
                    tracker.receivedByte()
                }) { event in
                    tracker.receivedByte()
                    guard let json = try? Self.object(Data(event.data.utf8)) else { return true }
                    switch json["kind"] as? String {
                    case "state":
                        await onState(Self.parseState(json["state"] as? String ?? ""))
                    case "reply":
                        let id = json["id"] as? Int ?? 0
                        if id > 0 {
                            for notice in queue.append(.reply(id: id, text: json["text"] as? String ?? "")) { await onNotice(notice) }
                        }
                    case "expired":
                        let id = json["id"] as? Int ?? 0
                        if id > 0 {
                            let seq = json["seq"] as? Int ?? 0
                            for notice in queue.append(.expired(id: id, seq: seq)) { await onNotice(notice) }
                        }
                    case "delivered":
                        let id = json["id"] as? Int ?? 0
                        if id > 0 {
                            let seq = json["seq"] as? Int ?? 0
                            for notice in queue.append(.delivered(id: id, seq: seq)) { await onNotice(notice) }
                        }
                    case "touch_request":
                        let id = json["id"] as? Int ?? 0
                        if id > 0, let request = TouchRequest(json: json) {
                            for notice in queue.append(.touchRequest(id: id, request: request)) { await onNotice(notice) }
                        }
                    default: break
                    }
                    return true
                }
            } catch is CancellationError { return }
            catch {
                failed = true
                backoff += 1
            }
            if Task.isCancelled { return }
            if !connectedOnce || tracker.shouldReportOffline() {
                await onState(.offline)
            } else {
                await onState(.reconnecting)
            }
            let waitMilliseconds: Int
            if !failed && backoff == 0 { waitMilliseconds = 300 }
            else { waitMilliseconds = min(15_000, 1_000 << min(backoff, 4)) }
            try? await Task.sleep(nanoseconds: UInt64(waitMilliseconds) * 1_000_000)
        }
    }

    public static func parseState(_ value: String) -> BridgeState {
        switch value.uppercased() {
        case "LISTENING": return .listening
        case "RECONNECTING": return .reconnecting
        case "IDLE": return .idle
        default: return .offline
        }
    }

    public static func stateLabel(_ state: BridgeState) -> String {
        switch state {
        case .listening: return "正在等你"
        case .reconnecting: return "马上回来"
        case .idle: return "暂时不在"
        case .offline: return "连不上桥接"
        }
    }

    // MARK: private transport

    private func accepted(_ json: [String: Any]) throws -> BridgeAccepted {
        BridgeAccepted(seq: json["seq"] as? Int ?? 0, state: Self.parseState(json["waiter_status"] as? String ?? ""))
    }

    private func post(path: [String], body: [String: Any]) async throws -> [String: Any] {
        let data = try JSONSerialization.data(withJSONObject: body)
        let (responseData, response) = try await request(path: path, method: "POST", body: data, accept: "application/json")
        return try parseResponse(data: responseData, response: response)
    }

    private func get(path: [String]) async throws -> [String: Any] {
        let (data, response) = try await request(path: path, method: "GET", body: nil, accept: "application/json")
        return try parseResponse(data: data, response: response)
    }

    private func request(path: [String], method: String, body: Data?, accept: String) async throws -> (Data, URLResponse) {
        guard let url = Self.makeURL(base: baseURL, path: path, query: [:]) else { throw ConnectorError("桥接地址格式不对") }
        var request = URLRequest(url: url, timeoutInterval: 20)
        request.httpMethod = method
        request.httpBody = body
        request.setValue(accept, forHTTPHeaderField: "Accept")
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        if !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            request.setValue("Bearer \(token.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
        }
        return try await Self.requestSession.data(for: request)
    }

    private func parseResponse(data: Data, response: URLResponse) throws -> [String: Any] {
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard (200..<300).contains(status) else {
            let detail = (try? Self.object(data)["error"] as? [String: Any])?["message"] as? String
            let message: String
            switch status {
            case 401: message = "配对 Token 不对"
            case 404: message = "地址不对，找不到桥接"
            default: message = "HTTP \(status)"
            }
            throw ConnectorError(detail.map { "\(message)（\($0)）" } ?? message)
        }
        guard let json = try? Self.object(data) else { throw ConnectorError("桥接返回的不是 JSON") }
        return json
    }

    private func streamBytes(path: [String], query: [String: String]) async throws -> URLSession.AsyncBytes {
        guard let url = Self.makeURL(base: baseURL, path: path, query: query) else { throw ConnectorError("桥接地址格式不对") }
        var request = URLRequest(url: url, timeoutInterval: 45)
        request.httpMethod = "GET"
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        if !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            request.setValue("Bearer \(token.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
        }
        let (bytes, response) = try await Self.streamSession.bytes(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard (200..<300).contains(status) else { throw ConnectorError("HTTP \(status)") }
        return bytes
    }

    private static func makeURL(base: String, path: [String], query: [String: String]) -> URL? {
        guard var components = URLComponents(string: base.trimmingCharacters(in: .whitespacesAndNewlines)), components.scheme != nil, components.host != nil else { return nil }
        var basePath = components.path
        while basePath.hasSuffix("/") { basePath.removeLast() }
        let encoded = path.map { $0.addingPercentEncoding(withAllowedCharacters: CharacterSet.urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? $0 }
        components.path = basePath + "/" + encoded.joined(separator: "/")
        var items = components.queryItems ?? []
        for (key, value) in query { items.removeAll { $0.name == key }; items.append(URLQueryItem(name: key, value: value)) }
        components.queryItems = items.isEmpty ? nil : items
        return components.url
    }

    private static func object(_ data: Data) throws -> [String: Any] {
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw ConnectorError("返回的不是 JSON") }
        return object
    }

    private func readSSE(
        bytes: URLSession.AsyncBytes,
        onHeartbeat: @escaping @Sendable () -> Void,
        onEvent: @escaping @Sendable (ServerSentEvent) async throws -> Bool
    ) async throws {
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
            if line.isEmpty { if try await !flush() { return } }
            else if line.hasPrefix(":") { onHeartbeat() }
            else if line.hasPrefix("data:") {
                var value = String(line.dropFirst(5)); if value.first == " " { value.removeFirst() }
                data.append(value)
            } else if line.hasPrefix("event:") { name = String(line.dropFirst(6)).trimmingCharacters(in: .whitespaces) }
        }
        _ = try await flush()
    }

    private final class TrackerBox: @unchecked Sendable {
        private var value = BridgeConnectionTracker()
        private let lock = NSLock()
        func connected() { lock.lock(); value.connected(); lock.unlock() }
        func receivedByte() { lock.lock(); value.receivedByte(); lock.unlock() }
        func shouldReportOffline() -> Bool { lock.lock(); defer { lock.unlock() }; return value.shouldReportOffline() }
    }

    private static let requestSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 30
        return URLSession(configuration: configuration)
    }()

    /// The bridge emits a heartbeat about every 15 seconds; 45 seconds without bytes is a dropped stream.
    private static let streamSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 45
        configuration.timeoutIntervalForResource = 24 * 60 * 60
        return URLSession(configuration: configuration)
    }()
}
