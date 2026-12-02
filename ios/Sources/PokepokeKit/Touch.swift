import Foundation

/// What a finger (or a pair of fingers, or lips) did on the glass.
public enum TouchGesture: String, Codable, Sendable, CaseIterable {
    case tap, hold, stroke, kiss
    /// Two fingers closing on one spot; only produced by the pinch tool.
    case squeeze
}

public enum TouchTool: String, Codable, Sendable, CaseIterable {
    case hand, feather, softWhip, pinch, lick
    public var label: String {
        switch self {
        case .hand: "手"
        case .feather: "羽毛"
        case .softWhip: "软鞭"
        case .pinch: "捏"
        case .lick: "舔"
        }
    }
}

/// How one action reads in words. `actor` touches; `recipient` is the character's name for the notice, "你" for the prompt.
public func describeTouch(tool: TouchTool, gesture: TouchGesture, from: String?, to: String?, actor: String, recipient: String) -> String {
    let place = from.map { "\(recipient)的\($0)" } ?? "\(recipient)面前的玻璃"
    func hand() -> String {
        switch gesture {
        case .tap: return "\(actor)用指尖轻轻碰了一下\(place)。"
        case .hold: return "\(actor)用指腹贴着\(place)，停了一会儿。"
        case .stroke:
            if let from, let to, from != to { return "\(actor)用指腹从\(recipient)的\(from)轻轻抚到\(recipient)的\(to)。" }
            return "\(actor)用指腹轻轻抚过\(place)。"
        case .kiss:
            switch from {
            case nil: return "\(actor)亲了\(recipient)一下。"
            case "嘴", "嘴唇": return "\(actor)亲了\(place)。"
            default: return "\(actor)亲了一下\(place)。"
            }
        case .squeeze: return pinchText(gesture, from, actor, recipient)
        }
    }
    if gesture == .kiss { return hand() }
    switch tool {
    case .hand: return hand()
    case .pinch: return pinchText(gesture, from, actor, recipient)
    case .lick:
        switch gesture {
        case .hold: return "\(actor)贴着\(place)舔了舔。"
        case .stroke:
            if let from, let to, from != to { return "\(actor)沿着\(recipient)的\(from)舔到\(recipient)的\(to)，留下一道水痕。" }
            return "\(actor)舔过\(place)，留下一道水痕。"
        default: return "\(actor)轻轻舔了一下\(place)。"
        }
    case .feather:
        switch gesture {
        case .tap: return "\(actor)用羽毛尖轻轻碰了一下\(place)。"
        case .hold: return "\(actor)用羽毛尖贴着\(place)停了一会儿。"
        case .stroke:
            if let from, let to, from != to { return "\(actor)用羽毛尖从\(place)轻轻扫到\(recipient)的\(to)。" }
            return "\(actor)用羽毛尖轻轻扫过\(place)。"
        default: return hand()
        }
    case .softWhip:
        switch gesture {
        case .tap: return "\(actor)用鞭梢在\(place)抽了一记。"
        case .hold: return "\(actor)一鞭重重抽在\(place)。"
        case .stroke:
            let landing = to.map { "\(recipient)的\($0)" } ?? "\(recipient)面前的玻璃"
            return from != to ? "\(actor)斜斜一甩软鞭，鞭梢掠过\(place)，抽在\(landing)。" : "\(actor)斜斜一甩软鞭，鞭梢抽在\(place)。"
        default: return hand()
        }
    }
}

private func pinchText(_ gesture: TouchGesture, _ from: String?, _ actor: String, _ recipient: String) -> String {
    let place = from.map { "\(recipient)的\($0)" }
    switch gesture {
    case .tap: return place.map { "\(actor)捏了捏\($0)。" } ?? "\(actor)隔着玻璃捏了捏\(recipient)。"
    case .hold: return place.map { "\(actor)捏住\($0)不放。" } ?? "\(actor)隔着玻璃捏住\(recipient)不放。"
    case .stroke: return place.map { "\(actor)捏着\($0)揉了揉。" } ?? "\(actor)隔着玻璃捏着\(recipient)揉了揉。"
    case .squeeze: return place.map { "\(actor)用力捏了一下\($0)。" } ?? "\(actor)隔着玻璃用力捏了\(recipient)一下。"
    case .kiss: return describeTouch(tool: .hand, gesture: gesture, from: from, to: nil, actor: actor, recipient: recipient)
    }
}

/// Display and prompt names, both set by the player.
public struct Names: Hashable, Codable, Sendable {
    public var user: String
    public var character: String
    public init(user: String, character: String) { self.user = user; self.character = character }
}

public struct TouchAction: Hashable, Codable, Sendable, Identifiable {
    public var gesture: TouchGesture
    public var from: String?
    public var to: String?
    public var tool: TouchTool
    public var id: String
    public init(gesture: TouchGesture, from: String? = nil, to: String? = nil, tool: TouchTool = .hand, id: String = newId()) {
        self.gesture = gesture; self.from = from; self.to = to; self.tool = tool; self.id = id
    }
    /// Second person, as the character receives it.
    public func toCharacter(_ names: Names) -> String { describeTouch(tool: tool, gesture: gesture, from: from, to: to, actor: names.user, recipient: "你") }
    /// Third person, as the centered notice the player sees.
    public func notice(_ names: Names) -> String { describeTouch(tool: tool, gesture: gesture, from: from, to: to, actor: names.user, recipient: names.character) }
}

/// Shorter than 3 mm of travel is a tap or a hold, depending on how long it stayed.
public func classifyTouch(durationMillis: Int64, reachMillimeters: Double) -> TouchGesture {
    if reachMillimeters >= 3 { return .stroke }
    if durationMillis >= 350 { return .hold }
    return .tap
}

/// Random, URL-safe id.
public func newId() -> String {
    let alphabet = Array("abcdefghijklmnopqrstuvwxyz0123456789")
    return String((0..<20).map { _ in alphabet.randomElement()! })
}
