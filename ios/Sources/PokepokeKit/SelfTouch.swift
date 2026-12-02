import Foundation

/// A character gesture played locally on the named part of the current portrait.
public struct SelfTouch: Hashable, Sendable, Identifiable {
    public enum Action: String, Sendable { case stroke, pinch }
    public enum Intensity: String, Sendable {
        case light, medium, heavy
        public var pressure: Double {
            switch self {
            case .light: 0.56
            case .medium: 1
            case .heavy: 1.52
            }
        }
    }
    public enum Speed: String, Sendable {
        case slow, medium, fast
        public var pace: Double {
            switch self {
            case .slow: 1.8
            case .medium: 1
            case .fast: 0.55
            }
        }
    }

    public let region: String
    public let action: Action
    public let intensity: Intensity
    public let speed: Speed
    public let id: String

    public init(region: String, action: Action, intensity: Intensity = .medium, speed: Speed = .medium, id: String = newId()) {
        self.region = region
        self.action = action
        self.intensity = intensity
        self.speed = speed
        self.id = id
    }

    init?(region: String?, action: String?, intensity: String?, speed: String?, id: String? = nil) {
        guard let region = region?.trimmingCharacters(in: .whitespacesAndNewlines), !region.isEmpty else { return nil }
        let kind: Action
        switch action?.trimmingCharacters(in: .whitespaces).lowercased() {
        case "stroke", "抚摸": kind = .stroke
        case "pinch", "捏": kind = .pinch
        default: return nil
        }
        self.init(
            region: region, action: kind,
            intensity: Intensity(rawValue: intensity?.trimmingCharacters(in: .whitespaces).lowercased() ?? "") ?? .medium,
            speed: Speed(rawValue: speed?.trimmingCharacters(in: .whitespaces).lowercased() ?? "") ?? .medium,
            id: id.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } ?? newId()
        )
    }
}

let selfTouchPrefix = "【自触】"

func isSelfTouchLine(_ line: String) -> Bool {
    line.trimmingCharacters(in: .whitespaces).hasPrefix(selfTouchPrefix)
}

public func extractSelfTouch(_ reply: String) -> (String, SelfTouch?) {
    let lines = reply.components(separatedBy: .newlines)
    var action: SelfTouch?
    let kept = lines.filter { line in
        guard isSelfTouchLine(line) else { return true }
        if action == nil {
            let body = line.trimmingCharacters(in: .whitespaces).dropFirst(selfTouchPrefix.count)
            let fields = body.split(omittingEmptySubsequences: false) { $0 == "|" || $0 == "｜" }.map(String.init)
            if fields.count >= 2 {
                action = SelfTouch(
                    region: fields[1], action: fields[0],
                    intensity: fields.count > 2 ? fields[2] : nil,
                    speed: fields.count > 3 ? fields[3] : nil
                )
            }
        }
        return false
    }
    return (kept.count == lines.count ? reply : kept.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines), action)
}
