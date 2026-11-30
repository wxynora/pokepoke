#if canImport(UIKit)
import SwiftUI
import UIKit
import PokepokeKit

/// One finished contact, in the capture view's coordinates (points).
public struct CapturedTouch: Sendable {
    public var gesture: TouchGesture
    public var start: CGPoint
    public var end: CGPoint
}

/// Raw multi-touch capture. SwiftUI gestures can't see every contact, which kiss and pinch detection need.
final class TouchCaptureUIView: UIView {
    var tool: TouchTool = .hand
    var onTouch: ((CapturedTouch) -> Void)?
    var onMove: ((CGPoint) -> Void)?

    private let kiss = KissGesture()
    private var active: [ObjectIdentifier: (id: Int, start: CGPoint, current: CGPoint)] = [:]
    private var nextId = 0
    private var began: TimeInterval = 0
    private var firstStart: CGPoint = .zero
    private var lastPoint: CGPoint = .zero
    private var maxReach: CGFloat = 0
    private var pinchStartGap: CGFloat?
    private var pinchMinGap: CGFloat = .infinity

    /// Roughly 163 points per inch on iPhones.
    private static let mmPerPoint: CGFloat = 25.4 / 163

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .clear
    }

    required init?(coder: NSCoder) { fatalError() }

    private var now: Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        if active.isEmpty {
            began = ProcessInfo.processInfo.systemUptime
            kiss.beginTouch(now: now)
            maxReach = 0
            pinchStartGap = nil
            pinchMinGap = .infinity
            firstStart = touches.first!.location(in: self)
            lastPoint = firstStart
        }
        for t in touches {
            let p = t.location(in: self)
            active[ObjectIdentifier(t)] = (nextId, p, p)
            nextId += 1
        }
        frame(event)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard var c = active[ObjectIdentifier(t)] else { continue }
            c.current = t.location(in: self)
            active[ObjectIdentifier(t)] = c
            maxReach = max(maxReach, hypot(c.current.x - c.start.x, c.current.y - c.start.y))
            lastPoint = c.current
        }
        onMove?(lastPoint)
        frame(event)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, cancelled: false) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, cancelled: true) }

    private func frame(_ event: UIEvent?) {
        let contacts = Array(active.values).sorted { $0.id < $1.id }
        kiss.observeContacts(contacts.count)
        let mm = Self.mmPerPoint
        kiss.shape.frame(ids: contacts.map(\.id), x: contacts.map { Double($0.current.x * mm) }, y: contacts.map { Double($0.current.y * mm) }, near: false)
        if contacts.count >= 2 {
            let gap = hypot(contacts[0].current.x - contacts[1].current.x, contacts[0].current.y - contacts[1].current.y)
            kiss.observePairSpacing(millimeters: Double(gap * mm))
            if pinchStartGap == nil { pinchStartGap = gap }
            pinchMinGap = min(pinchMinGap, gap)
        }
    }

    private func finish(_ touches: Set<UITouch>, cancelled: Bool) {
        for t in touches {
            if let c = active.removeValue(forKey: ObjectIdentifier(t)) { kiss.shape.lift(id: c.id) }
        }
        guard active.isEmpty else { return }
        let result = kiss.finishTouch(now: now, cancelled: cancelled, lightAvailable: false)
        if result == .cancelled { return }
        let gesture: TouchGesture
        if result == .kiss {
            gesture = .kiss
        } else if tool == .pinch, let startGap = pinchStartGap,
                  (startGap - pinchMinGap) * Self.mmPerPoint >= 8, pinchMinGap <= startGap * 0.6 {
            // Two fingers closed on one spot: squeezed.
            gesture = .squeeze
        } else {
            let duration = Int64((ProcessInfo.processInfo.systemUptime - began) * 1000)
            gesture = classifyTouch(durationMillis: duration, reachMillimeters: Double(maxReach * Self.mmPerPoint))
        }
        onTouch?(CapturedTouch(gesture: gesture, start: firstStart, end: lastPoint))
    }
}

struct TouchCaptureView: UIViewRepresentable {
    var tool: TouchTool
    var onTouch: (CapturedTouch) -> Void
    var onMove: (CGPoint) -> Void = { _ in }

    func makeUIView(context: Context) -> TouchCaptureUIView { TouchCaptureUIView() }

    func updateUIView(_ view: TouchCaptureUIView, context: Context) {
        view.tool = tool
        view.onTouch = onTouch
        view.onMove = onMove
    }
}
#endif
