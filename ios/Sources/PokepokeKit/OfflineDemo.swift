import Foundation

/// Works with nothing configured: rotates canned replies by what just happened, streamed a few characters at a time.
public final class OfflineDemoConnector: ChatConnector, @unchecked Sendable {
    private let names: @Sendable () -> Names
    private var cursor: [String: Int] = [:]
    private let lock = NSLock()

    public init(names: @escaping @Sendable () -> Names) { self.names = names }

    public func reply(request: ChatRequest, turn: TurnPayload, onDelta: @escaping @Sendable (String) -> Void) async throws -> String {
        let last = request.turns.last { $0.role == .user }?.text ?? ""
        let n = names()
        let touch = last.split(separator: "\n").last { $0.hasPrefix("【触碰】") }.map(String.init)
        let pool: [String]
        if let touch {
            if touch.contains("亲") { pool = Self.kiss(n) }
            else if touch.contains("羽毛") { pool = Self.feather(n) }
            else if touch.contains("鞭") { pool = Self.whip(n) }
            else if touch.contains("捏") { pool = Self.pinch(n) }
            else { pool = Self.hand(n) }
        } else { pool = Self.talk(n) }
        let text: String = lock.withLock {
            let key = pool[0]
            let index = cursor[key] ?? 0
            cursor[key] = (index + 1) % pool.count
            return pool[index]
        }
        try await Task.sleep(nanoseconds: 450_000_000)
        var chunk = ""
        for ch in text {
            chunk.append(ch)
            if chunk.count == 3 { onDelta(chunk); chunk = ""; try await Task.sleep(nanoseconds: 40_000_000) }
        }
        if !chunk.isEmpty { onDelta(chunk) }
        return text
    }

    static func kiss(_ n: Names) -> [String] { ["……！\n\(n.user)突然亲过来，我都没准备好", "唔\n再来一下也可以", "被亲到了\n脸有点烫", "这样隔着屏幕亲\n我也感觉得到哦"] }
    static func feather(_ n: Names) -> [String] { ["好痒好痒\n\(n.user)别闹", "哈哈哈住手\n羽毛犯规", "那里不行……\n会笑出声的"] }
    static func whip(_ n: Names) -> [String] { ["嘶——\n\(n.user)下手好重", "啪的一声\n我记住了", "……再来我可要还手了"] }
    static func pinch(_ n: Names) -> [String] { ["疼疼疼\n捏轻点嘛", "被\(n.user)捏住了\n跑不掉", "软的吧\n满意了？"] }
    static func hand(_ n: Names) -> [String] { ["嗯？\n\(n.user)在碰我", "手好暖\n多放一会儿", "被摸得有点舒服\n别停", "我在呢\n一直都在"] }
    static func talk(_ n: Names) -> [String] { ["我在听\n\(n.user)继续说", "嗯嗯\n然后呢", "这是离线演示模式\n去设置里接上你自己的 AI，我就能真的回答你了", "想我了吗\n可以摸摸我试试"] }
}
