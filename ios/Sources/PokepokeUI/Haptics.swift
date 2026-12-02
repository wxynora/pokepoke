#if canImport(UIKit)
import UIKit
#if canImport(CoreHaptics)
import CoreHaptics
#endif
import PokepokeKit

/// Small, distinct touch sensations. All calls are best-effort and safe on iPads/simulators without a haptic engine.
enum Haptics {
    private static var engine: AnyObject?

    static func select() {
        UISelectionFeedbackGenerator().selectionChanged()
    }

    static func press(tool: TouchTool) {
        switch tool {
        case .hand: impact(.light, intensity: 0.55)
        case .feather: impact(.soft, intensity: 0.35)
        case .softWhip, .lick: break // the strike is felt on release
        case .pinch: impact(.medium, intensity: 0.7)
        }
    }

    static func selfTouch(pinch: Bool) {
        impact(.soft, intensity: pinch ? 0.55 : 0.35)
    }

    static func featherTick() { impact(.light, intensity: 0.25) }

    static func play(tool: TouchTool, gesture: TouchGesture) {
        if gesture == .kiss { notify(); return }
        switch tool {
        case .softWhip:
            switch gesture {
            case .hold: impact(.heavy, intensity: 1)
            case .stroke: impact(.rigid, intensity: 0.9)
            default: impact(.heavy, intensity: 0.8)
            }
        case .pinch:
            switch gesture {
            case .squeeze: impact(.rigid, intensity: 1)
            case .hold: impact(.medium, intensity: 0.8)
            default: impact(.medium, intensity: 0.65)
            }
        case .feather:
            impact(.light, intensity: gesture == .stroke ? 0.5 : 0.35)
        case .lick: break
        case .hand:
            impact(.light, intensity: gesture == .hold ? 0.7 : 0.5)
        }
    }

    private static func impact(_ style: UIImpactFeedbackGenerator.FeedbackStyle, intensity: CGFloat) {
        let generator = UIImpactFeedbackGenerator(style: style)
        generator.prepare()
        generator.impactOccurred(intensity: intensity)
    }

    private static func notify() {
        let generator = UINotificationFeedbackGenerator()
        generator.prepare()
        generator.notificationOccurred(.success)
    }
}
#endif
