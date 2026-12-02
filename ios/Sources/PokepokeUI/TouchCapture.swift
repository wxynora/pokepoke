#if canImport(UIKit)
import SwiftUI
import UIKit
import PokepokeKit

/// One finished contact in the capture view's coordinate system.
public struct CapturedTouch {
    public var gesture: TouchGesture
    public var start: CGPoint
    public var end: CGPoint
    public var path: [CGPoint]
    public init(gesture: TouchGesture, start: CGPoint, end: CGPoint, path: [CGPoint] = []) {
        self.gesture = gesture; self.start = start; self.end = end; self.path = path
    }
}

public struct TouchProgress {
    public enum Phase { case began, moved, ended, cancelled }
    public var phase: Phase
    public var points: [CGPoint]
    public var center: CGPoint?
    public var squeeze: CGFloat
    public var path: [CGPoint]
}

/// Raw multi-touch capture. SwiftUI's high-level gestures cannot expose every contact, which kiss and pinch need.
final class TouchCaptureUIView: UIView {
    var tool: TouchTool = .hand
    var onTouch: ((CapturedTouch) -> Void)?
    var onMove: ((CGPoint) -> Void)?
    var onProgress: ((TouchProgress) -> Void)?

    private let kiss = KissGesture()
    private struct Contact {
        var id: Int
        var start: CGPoint
        var current: CGPoint
        var path: [CGPoint]
    }
    private var active: [ObjectIdentifier: Contact] = [:]
    private var nextID = 0
    private var primaryID = 0
    private var began: TimeInterval = 0
    private var firstStart: CGPoint = .zero
    private var lastPoint: CGPoint = .zero
    private var maxReach: CGFloat = 0
    private var pinchStartGap: CGFloat?
    private var pinchMinGap: CGFloat = .infinity
    private var primaryPath: [CGPoint] = []

    /// A conservative point-to-millimetre conversion for classification; the gesture is intentionally tolerant.
    private static let mmPerPoint: CGFloat = 25.4 / 163
    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .clear
    }
    required init?(coder: NSCoder) { fatalError() }
    private var now: Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        let starting = active.isEmpty
        if starting {
            primaryID = nextID
            began = ProcessInfo.processInfo.systemUptime
            kiss.beginTouch(now: now)
            maxReach = 0; pinchStartGap = nil; pinchMinGap = .infinity
            primaryPath.removeAll(keepingCapacity: true)
        }
        for touch in touches {
            let point = touch.location(in: self)
            active[ObjectIdentifier(touch)] = Contact(id: nextID, start: point, current: point, path: [point])
            if nextID == primaryID {
                firstStart = point
                lastPoint = point
                primaryPath = [point]
            }
            nextID += 1
        }
        if starting {
            onProgress?(TouchProgress(phase: .began, points: active.values.map(\.current), center: firstStart, squeeze: 0, path: primaryPath))
        }
        frame(event)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard var contact = active[ObjectIdentifier(touch)] else { continue }
            let point = touch.location(in: self)
            contact.current = point
            if tool == .lick && contact.id == primaryID {
                for sample in event?.coalescedTouches(for: touch) ?? [touch] {
                    append(sample.location(in: self), to: &contact)
                }
            } else {
                append(point, to: &contact)
            }
            active[ObjectIdentifier(touch)] = contact
            maxReach = max(maxReach, hypot(point.x - contact.start.x, point.y - contact.start.y))
            if contact.id == primaryID {
                lastPoint = point
                primaryPath = contact.path
            }
        }
        onMove?(lastPoint)
        frame(event)
    }

    private func append(_ point: CGPoint, to contact: inout Contact) {
        if contact.path.last.map({ hypot($0.x - point.x, $0.y - point.y) > 1.3 }) ?? true {
            if contact.path.count == 768 { contact.path = stride(from: 0, to: 768, by: 2).map { contact.path[$0] } }
            contact.path.append(point)
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, cancelled: false) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { finish(touches, cancelled: true) }

    private func frame(_ event: UIEvent?) {
        let contacts = Array(active.values).sorted { $0.id < $1.id }
        kiss.observeContacts(contacts.count)
        let mm = Self.mmPerPoint
        kiss.shape.frame(ids: contacts.map(\.id), x: contacts.map { Double($0.current.x * mm) }, y: contacts.map { Double($0.current.y * mm) }, near: false)
        var center: CGPoint?
        var squeeze: CGFloat = 0
        if contacts.count >= 2 {
            let a = contacts[0].current, b = contacts[1].current
            let gap = hypot(a.x - b.x, a.y - b.y)
            kiss.observePairSpacing(millimeters: Double(gap * mm))
            if pinchStartGap == nil { pinchStartGap = gap }
            pinchMinGap = min(pinchMinGap, gap)
            center = CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
            if let start = pinchStartGap, start > 0 { squeeze = max(0, min(1, 1 - gap / start)) }
        } else { center = contacts.first?.current }
        let phase: TouchProgress.Phase = event?.allTouches?.contains(where: { $0.phase == .cancelled }) == true ? .cancelled : .moved
        onProgress?(TouchProgress(phase: phase, points: contacts.map(\.current), center: center, squeeze: squeeze, path: primaryPath))
    }

    private func finish(_ touches: Set<UITouch>, cancelled: Bool) {
        for touch in touches {
            if var contact = active.removeValue(forKey: ObjectIdentifier(touch)) {
                if contact.id == primaryID {
                    lastPoint = touch.location(in: self)
                    append(lastPoint, to: &contact)
                    primaryPath = contact.path
                    maxReach = max(maxReach, hypot(lastPoint.x - firstStart.x, lastPoint.y - firstStart.y))
                }
                kiss.shape.lift(id: contact.id)
            }
        }
        guard active.isEmpty else { frame(nil); return }
        let result = kiss.finishTouch(now: now, cancelled: cancelled, lightAvailable: false)
        onProgress?(TouchProgress(phase: cancelled ? .cancelled : .ended, points: [], center: lastPoint, squeeze: 0, path: primaryPath))
        if result == .cancelled { return }
        let gesture: TouchGesture
        if tool == .hand && result == .kiss { gesture = .kiss }
        else if tool == .pinch, let startGap = pinchStartGap,
                (startGap - pinchMinGap) * Self.mmPerPoint >= 8, pinchMinGap <= startGap * 0.6 {
            gesture = .squeeze
        } else {
            let duration = Int64((ProcessInfo.processInfo.systemUptime - began) * 1000)
            gesture = classifyTouch(durationMillis: duration, reachMillimeters: Double(maxReach * Self.mmPerPoint))
        }
        onTouch?(CapturedTouch(gesture: gesture, start: firstStart, end: lastPoint, path: primaryPath))
    }
}

struct TouchCaptureView: UIViewRepresentable {
    var tool: TouchTool
    var onTouch: (CapturedTouch) -> Void
    var onMove: (CGPoint) -> Void = { _ in }
    var onProgress: (TouchProgress) -> Void = { _ in }

    func makeUIView(context: Context) -> TouchCaptureUIView { TouchCaptureUIView() }
    func updateUIView(_ view: TouchCaptureUIView, context: Context) {
        view.tool = tool; view.onTouch = onTouch; view.onMove = onMove; view.onProgress = onProgress
    }
}
#endif
