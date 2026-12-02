import Foundation

/// The character asking to be kissed or touched on one of the painted regions ("TA 想让你亲亲 TA 的左脸颊").
/// Same model as Android's `TouchRequest`: it comes from the MCP bridge (`poke_request_touch`), a custom backend
/// (`touch_request` event), or a `【请求】…` line in a reply from a service without tools.
public struct TouchRequest: Hashable, Codable, Sendable {
    public enum Action: String, Codable, Sendable, CaseIterable {
        case kiss, touch

        public var verb: String { self == .kiss ? "亲亲" : "摸摸" }

        public init?(parsing value: String?) {
            switch value?.trimmingCharacters(in: .whitespaces).lowercased() {
            case "kiss", "亲亲", "亲": self = .kiss
            case "touch", "摸摸", "摸": self = .touch
            default: return nil
            }
        }
    }

    public static let defaultRetry = "不是这里啦……"

    public var requestId: String
    public var region: String
    public var action: Action
    /// What the character says when the player touches the wrong place or the wrong way.
    public var retryReply: String

    public init(requestId: String = "tr_\(newId())", region: String, action: Action, retryReply: String = TouchRequest.defaultRetry) {
        self.requestId = requestId; self.region = region; self.action = action; self.retryReply = retryReply
    }

    public func message(_ names: Names) -> String { "\(names.character)想让你\(action.verb)TA的\(region)" }

    /// Same rule as SumiTalk: only the hand or pinch counts; a kiss must land on the region, a touch is any non-kiss
    /// contact that starts or ends there.
    public func matches(_ a: TouchAction) -> Bool {
        guard a.tool == .hand || a.tool == .pinch else { return false }
        switch action {
        case .kiss: return a.gesture == .kiss && a.from == region
        case .touch: return a.gesture != .kiss && (a.from == region || a.to == region)
        }
    }

    /// True when `actions` include a contact that `matches`.
    public func isFulfilled(by actions: [TouchAction]) -> Bool { actions.contains(where: matches) }

    /// `{request_id?, region, action: "kiss"|"touch", retry_reply?}` from a backend event or bridge notice.
    public init?(json: [String: Any]) {
        let region = (json["region"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !region.isEmpty, let action = Action(parsing: json["action"] as? String) else { return nil }
        let id = (json["request_id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let retry = (json["retry_reply"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.init(requestId: id.isEmpty ? "tr_\(newId())" : id, region: region, action: action,
                  retryReply: retry.isEmpty ? Self.defaultRetry : retry)
    }
}

/// Start of the reply line a model without tools uses to ask for a touch: `【请求】亲亲|左脸颊|不是这里啦`.
public let touchRequestPrefix = "【请求】"

/// True for a reply line that is a touch request and must not be shown as a bubble.
public func isTouchRequestLine(_ line: some StringProtocol) -> Bool {
    line.trimmingCharacters(in: .whitespaces).hasPrefix(touchRequestPrefix)
}

/// Takes the first `【请求】动作|部位|没碰对时说的话` line out of `reply`. Returns the reply without any such lines and the
/// request (nil when there was none or it didn't parse).
public func extractTouchRequest(_ reply: String) -> (text: String, request: TouchRequest?) {
    var request: TouchRequest?
    let kept = reply.split(separator: "\n", omittingEmptySubsequences: false).filter { line in
        guard isTouchRequestLine(line) else { return true }
        if request == nil {
            let parts = line.trimmingCharacters(in: .whitespaces).dropFirst(touchRequestPrefix.count)
                .split(omittingEmptySubsequences: false, whereSeparator: { $0 == "|" || $0 == "｜" })
                .map { $0.trimmingCharacters(in: .whitespaces) }
            let region = parts.count > 1 ? parts[1] : ""
            if let action = TouchRequest.Action(parsing: parts.first), !region.isEmpty {
                let retry = parts.count > 2 && !parts[2].isEmpty ? parts[2] : TouchRequest.defaultRetry
                request = TouchRequest(region: region, action: action, retryReply: retry)
            }
        }
        return false
    }
    return (kept.joined(separator: "\n").trimmingCharacters(in: CharacterSet.whitespacesAndNewlines), request)
}

/// System-prompt lines that let a tool-less model ask for a touch, listing the regions it may name.
public func touchRequestInstructions(_ names: Names, regions: [String]) -> String {
    guard !regions.isEmpty else { return "" }
    return """
    照片上画好了这些部位：\(regions.joined(separator: "、"))。
    偶尔想让\(names.user)亲你或摸你其中某个部位时，可以单独写一行：\(touchRequestPrefix)亲亲|部位|对方没碰对时你说的话（亲亲也可以换成摸摸，部位只能从上面选）。这一行不会显示出来，一次最多一行，不要每次都求。
    想抚摸或捏自己的某个部位时，单独写一行：\(selfTouchPrefix)动作|部位|力度|速度。动作选 stroke（抚摸）或 pinch（捏），部位从上面选，力度选 light/medium/heavy，速度选 slow/medium/fast。这行不会显示，一次最多一行。
    """
}
