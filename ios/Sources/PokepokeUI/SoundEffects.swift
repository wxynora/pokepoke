#if canImport(UIKit) && canImport(AVFoundation)
import AVFoundation
import UIKit
import PokepokeKit

/// Optional feather/whip samples. The ambient session respects the user's silent switch; all audio failures are
/// swallowed so a missing route, simulator or malformed resource can never interrupt a touch.
final class SoundEffects {
    enum Effect: Hashable { case feather, whip, select, send, tap, pinch, kiss }

    private var players: [Effect: AVAudioPlayer] = [:]

    init() {
        load(.feather, name: "touch_sfx_feather")
        load(.whip, name: "touch_sfx_whip")
        try? AVAudioSession.sharedInstance().setCategory(.ambient, mode: .default, options: [.mixWithOthers])
    }

    func play(_ effect: Effect, volume: Float = 1) {
        guard let player = players[effect] else { return }
        do {
            try AVAudioSession.sharedInstance().setActive(true, options: [.notifyOthersOnDeactivation])
            player.currentTime = 0
            player.volume = max(0, min(volume, 1)) * (effect == .feather ? 0.26 : effect == .whip ? 0.86 : 0.5)
            player.rate = effect == .feather ? Float.random(in: 0.94...1.06) : Float.random(in: 0.96...1.04)
            player.play()
        } catch {
            // Silent/no-route devices are expected; do not surface an error to the user.
        }
    }

    func play(tool: TouchTool, gesture: TouchGesture) {
        switch gesture {
        case .kiss: play(.kiss, volume: 0.3)
        case .squeeze: play(.pinch, volume: 0.3)
        default:
            switch tool {
            case .feather: play(.feather)
            case .softWhip: play(.whip)
            default: break
            }
        }
    }

    func release() {
        players.values.forEach { $0.stop() }
        players.removeAll()
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
    }

    private func load(_ effect: Effect, name: String) {
        guard let url = Bundle.module.url(forResource: name, withExtension: "wav"), let player = try? AVAudioPlayer(contentsOf: url) else { return }
        player.prepareToPlay()
        players[effect] = player
    }
}
#endif
