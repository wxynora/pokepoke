#if canImport(UIKit)
import UIKit
import PokepokeKit

enum Haptics {
    static func select() { UISelectionFeedbackGenerator().selectionChanged() }

    static func play(tool: TouchTool, gesture: TouchGesture) {
        switch (tool, gesture) {
        case (_, .kiss): UIImpactFeedbackGenerator(style: .soft).impactOccurred(intensity: 0.8)
        case (.softWhip, _): UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
        case (.pinch, .squeeze): UIImpactFeedbackGenerator(style: .rigid).impactOccurred()
        case (.pinch, _): UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        case (.feather, _): UIImpactFeedbackGenerator(style: .light).impactOccurred(intensity: 0.5)
        default: UIImpactFeedbackGenerator(style: .light).impactOccurred()
        }
    }
}
#endif
