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
            case .slow: 1.26
            case .medium: 1
            case .fast: 0.76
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

/// The contact, movement, and release timing used by the portrait renderer.
package struct SelfTouchMotion {
    package static let presentationDelay = 0.24

    package struct Sample {
        package let strength: Double
        package let offset: Point
        package let squeeze: Double
    }

    package let action: SelfTouch
    package let radius: Double
    package let contactTime: Double
    package let duration: Double
    private let sweepTime: Double
    private let releaseTime: Double
    private let baseSqueeze: Double

    package init(_ action: SelfTouch) {
        self.action = action
        let pinch = action.action == .pinch
        let pressure = action.intensity.pressure
        let pace = action.speed.pace
        radius = (pinch ? 88 : 84) * (0.92 + 0.08 * pressure)
        contactTime = (pinch ? 0.325 : 0.190) * pace
        sweepTime = (pinch ? 0.835 : 1.235) * pace
        releaseTime = (pinch ? 0.495 : 0.345) * pace
        duration = contactTime + sweepTime + releaseTime
        baseSqueeze = (pinch ? 0.59 : 0.17) * pressure
    }

    package func sample(at time: Double) -> Sample {
        func ease(_ value: Double) -> Double {
            let t = min(1, max(0, value))
            return t * t * (3 - 2 * t)
        }
        let progress = min(1, max(0, (time - contactTime) / sweepTime))
        let strength = time < contactTime ? ease(time / contactTime) : 1 - ease((time - contactTime - sweepTime) / releaseTime)
        if action.action == .pinch {
            let phase = 4 * Double.pi * progress
            let range = radius * action.intensity.pressure
            let position = Point(sin(phase) * 0.13 * range, (1 - cos(phase)) * 0.07 * range)
            return Sample(strength: strength, offset: position, squeeze: baseSqueeze * (0.89 + 0.11 * cos(phase)))
        }
        return Sample(strength: strength, offset: strokeOffset(at: progress), squeeze: baseSqueeze)
    }

    private func strokeOffset(at progress: Double) -> Point {
        let phase = 4 * Double.pi * progress
        let reach = 0.28 + 0.31 * action.intensity.pressure
        return Point(sin(phase) * reach * radius, sin(phase * 2) * 0.14 * radius)
    }
}

let selfTouchPrefix = "【自触】"

func isSelfTouchLine(_ line: String) -> Bool {
    line.trimmingCharacters(in: .whitespaces).hasPrefix(selfTouchPrefix)
}

/// A complete, standalone machine command whose prefix is missing.
func bareSelfTouchFields(_ line: String) -> (region: String, action: SelfTouch.Action, intensity: SelfTouch.Intensity, speed: SelfTouch.Speed)? {
    let fields = line.split(omittingEmptySubsequences: false) { $0 == "|" || $0 == "｜" }
        .map { $0.trimmingCharacters(in: .whitespaces) }
    guard fields.count == 4, !fields[1].isEmpty,
          let action = SelfTouch.Action(rawValue: fields[0].lowercased()),
          let intensity = SelfTouch.Intensity(rawValue: fields[2].lowercased()),
          let speed = SelfTouch.Speed(rawValue: fields[3].trimmingCharacters(in: CharacterSet(charactersIn: "。.")).lowercased())
    else { return nil }
    return (fields[1], action, intensity, speed)
}

public func extractSelfTouch(_ reply: String, bridgeRegions: [String]? = nil) -> (String, SelfTouch?) {
    let lines = reply.components(separatedBy: .newlines)
    var taggedAction: SelfTouch?
    var bridgeAction: SelfTouch?
    let kept = lines.filter { line in
        if isSelfTouchLine(line) {
            if taggedAction == nil {
                let body = line.trimmingCharacters(in: .whitespaces).dropFirst(selfTouchPrefix.count)
                let fields = body.split(omittingEmptySubsequences: false) { $0 == "|" || $0 == "｜" }.map(String.init)
                if fields.count >= 2 {
                    taggedAction = SelfTouch(
                        region: fields[1], action: fields[0],
                        intensity: fields.count > 2 ? fields[2] : nil,
                        speed: fields.count > 3 ? fields[3] : nil
                    )
                }
            }
            return false
        }
        guard let bridgeRegions, let fields = bareSelfTouchFields(line) else { return true }
        if bridgeAction == nil && bridgeRegions.contains(fields.region) {
            bridgeAction = SelfTouch(region: fields.region, action: fields.action, intensity: fields.intensity, speed: fields.speed)
        }
        return false
    }
    let text = kept.count == lines.count ? reply : kept.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    return (text, taggedAction ?? bridgeAction)
}
