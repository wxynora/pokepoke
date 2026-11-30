import Foundation

/*
 * Kiss detection, ported from the Android core. A kiss is inferred from what lips do that a fingertip doesn't:
 *  - lips land as two or more contacts about 12–22 mm apart that move against each other slightly (soft tissue);
 *  - sometimes three contacts land in a short line;
 *  - on phones with a public light sensor, the face darkens it relative to a moment ago.
 * iOS has no public ambient-light API, so on iPhone pass `lightAvailable: false` and rely on contact shape
 * (and optionally the proximity sensor). All thresholds are experimental.
 */

public enum KissResult: Sendable { case touch, pending, kiss, cancelled }

public let kissLightWindowMs: Int64 = 500
public let kissDarkRatio: Double = 0.1
public let kissBrightnessWindowMs: Int64 = 1_500
private let lowLightLux = 10.0
private let lipPairSpacingMm = 12.0...22.0
private let lipPairMovementMm = 0.15...3.0

/// Shape evidence from the raw contacts of one touch. Distances are in screen millimetres.
public final class KissShape {
    private var initialVectors: [Int64: (Double, Double)] = [:]
    private var closePairActive = false
    private var relativeMovement = false
    private var alignedCluster = false
    private var closePairWithProximity = false

    public init() {}

    public func frame(ids: [Int], x: [Double], y: [Double], near: Bool) {
        closePairActive = false
        var a = 0, b = 0
        var span = 0.0
        for i in ids.indices {
            for j in (i + 1)..<ids.count where j > i {
                var dx = x[j] - x[i], dy = y[j] - y[i]
                let gap = hypot(dx, dy)
                if gap > span { span = gap; a = i; b = j }
                let low = min(ids[i], ids[j]), high = max(ids[i], ids[j])
                if ids[i] != low { dx = -dx; dy = -dy }
                let key = (Int64(low) << 32) | (Int64(high) & 0xffffffff)
                let first = initialVectors[key] ?? (dx, dy)
                if initialVectors[key] == nil { initialVectors[key] = first }
                let startingGap = hypot(first.0, first.1)
                if gap < 12 || gap > 22 || startingGap < 12 || startingGap > 22 { continue }
                // Rigid translation leaves this vector unchanged; rotation or soft deformation changes it.
                let shift = hypot(dx - first.0, dy - first.1)
                if (0.15...3.0).contains(shift) { relativeMovement = true }
                closePairActive = true
                if near { closePairWithProximity = true }
            }
        }
        guard ids.count >= 3, span >= 12, span <= 32 else { return }
        let ux = (x[b] - x[a]) / span, uy = (y[b] - y[a]) / span
        for i in ids.indices where i != a && i != b {
            let dx = x[i] - x[a], dy = y[i] - y[a]
            let along = dx * ux + dy * uy
            if along < 2 || along > span - 2 || abs(dx * uy - dy * ux) > 3 { return }
        }
        alignedCluster = true
    }

    public func proximity(near: Bool) {
        if closePairActive && near { closePairWithProximity = true }
    }

    public func lift(id: Int) {
        closePairActive = false
        initialVectors = initialVectors.filter { Int(truncatingIfNeeded: $0.key >> 32) != id && Int(truncatingIfNeeded: $0.key & 0xffffffff) != id }
    }

    public var matches: Bool { alignedCluster || closePairWithProximity || relativeMovement }
}

/// Combines light, proximity and contact evidence over one touch.
public final class KissGesture {
    private var brightReadings: [(Int64, Double)] = []
    public private(set) var shape = KissShape()
    private var latestLux: Double?
    private var minSpacing = Double.infinity
    private var maxSpacing = -Double.infinity
    private var dark = false
    private var darkReference = 0.0
    private var darkenedAt: Int64?
    private var darkenedDuringContact = false
    private var peakContacts = 0
    private var touching = false
    private var releasedAt: Int64?

    public init() {}

    /// Returns true when this reading turns a just-released touch into a kiss.
    @discardableResult
    public func observeLight(lux: Double, now: Int64) -> Bool {
        guard lux.isFinite, lux >= 0 else { return false }
        latestLux = lux
        if dark {
            if lux > darkReference * kissDarkRatio {
                dark = false
                brightReadings = [(now, lux)]
            }
            return false
        }
        brightReadings.removeAll { now - $0.0 > kissBrightnessWindowMs }
        let reference = brightReadings.map(\.1).max() ?? 0
        guard reference > 0, lux <= reference * kissDarkRatio else {
            brightReadings.append((now, lux))
            return false
        }
        dark = true
        darkReference = reference
        brightReadings.removeAll()
        if touching {
            darkenedDuringContact = true
        } else {
            if let release = releasedAt, (0...kissLightWindowMs).contains(now - release) {
                releasedAt = nil
                return true
            }
            darkenedAt = now
        }
        return false
    }

    public func beginTouch(now: Int64) {
        darkenedDuringContact = dark && (darkenedAt.map { (0...kissLightWindowMs).contains(now - $0) } ?? false)
        darkenedAt = nil
        releasedAt = nil
        shape = KissShape()
        peakContacts = 0
        minSpacing = .infinity
        maxSpacing = -.infinity
        touching = true
    }

    public func observeProximity(near: Bool) { if touching { shape.proximity(near: near) } }
    public func observeContacts(_ count: Int) { if touching { peakContacts = max(peakContacts, count) } }

    /// Spacing of the first two contacts while both stay down.
    public func observePairSpacing(millimeters: Double) {
        guard touching, millimeters.isFinite else { return }
        minSpacing = min(minSpacing, millimeters)
        maxSpacing = max(maxSpacing, millimeters)
    }

    public func finishTouch(now: Int64, cancelled: Bool, lightAvailable: Bool) -> KissResult {
        touching = false
        if cancelled { return .cancelled }
        if peakContacts >= 2 && shape.matches { return .kiss }
        if peakContacts < 2 || !lightAvailable { return .touch }
        if darkenedDuringContact { return .kiss }
        if peakContacts <= 3, (latestLux ?? .infinity) <= lowLightLux,
           lipPairSpacingMm.contains(minSpacing), lipPairSpacingMm.contains(maxSpacing),
           lipPairMovementMm.contains(maxSpacing - minSpacing) { return .kiss }
        releasedAt = now
        return .pending
    }

    public func endPending() { releasedAt = nil }

    public func reset() {
        brightReadings.removeAll()
        latestLux = nil
        dark = false
        darkReference = 0
        darkenedAt = nil
        touching = false
        releasedAt = nil
    }
}
