import Testing
@testable import PokepokeKit

@Test func touchTexts() {
    let names = Names(user: "阿青", character: "小白")
    #expect(TouchAction(gesture: .tap, from: "左脸颊").toCharacter(names) == "阿青用指尖轻轻碰了一下你的左脸颊。")
    #expect(TouchAction(gesture: .squeeze, from: "手", tool: .pinch).notice(names) == "阿青用力捏了一下小白的手。")
    #expect(TouchAction(gesture: .kiss, tool: .softWhip).toCharacter(names) == "阿青亲了你一下。")
    #expect(classifyTouch(durationMillis: 100, reachMillimeters: 5) == .stroke)
    #expect(classifyTouch(durationMillis: 400, reachMillimeters: 1) == .hold)
}

@Test func regionsAndHeat() {
    let regions = [
        TouchRegion(name: "脸", shape: .rectangle(Box(left: 0, top: 0, right: 0.5, bottom: 0.5))),
        TouchRegion(name: "手", shape: .paint([TouchStroke(points: [Point(0.2, 0.2), Point(0.8, 0.8)], radius: Point(0.05, 0.05))])),
    ]
    #expect(regions.regionName(at: Point(0.1, 0.4)) == "脸")
    #expect(regions.regionName(at: Point(0.5, 0.5)) == "手")
    #expect(regions.regionName(at: Point(0.9, 0.1)) == nil)
    let marks = [Point(0.1, 0.4), Point(0.5, 0.5), Point(0.6, 0.6)].map { HeatMark(point: $0, tool: "hand", gesture: "tap", atMillis: 0) }
    #expect(marks.regionRanking(regions).first?.name == "手")
    #expect(marks.heatGrid(columns: 72, rows: 96).max() == 1)
}

@Test func payloadAndTurns() {
    let names = Names(user: "阿青", character: "小白")
    let entries = [
        ChatEntry(id: "a", kind: .character, text: "在", atMillis: 0),
        ChatEntry(id: "b", kind: .notice, text: "x", atMillis: 1, touches: [TouchAction(gesture: .kiss, from: "手")]),
        ChatEntry(id: "c", kind: .user, text: "今天好累", atMillis: 2),
    ]
    let turn = TurnPayload.fromEntries(entries, deliveredUpTo: "a", requestId: "r", sessionId: mainSession, sentAtMillis: 3, names: names)
    #expect(turn.message == "【触碰】阿青亲了一下你的手。\n今天好累")
    #expect(turn.text == "今天好累")
    let turns = buildTurns(entries)
    #expect(turns.count == 1 && turns[0].role == .user)
    #expect(bubbleTexts(" 一\n\n 二 ") == ["一", "二"])
}

@Test func kissByShape() {
    let kiss = KissGesture()
    kiss.beginTouch(now: 0)
    kiss.observeContacts(2)
    kiss.shape.frame(ids: [1, 2], x: [0, 15], y: [0, 0], near: false)
    kiss.shape.frame(ids: [1, 2], x: [0, 15.5], y: [0, 0.8], near: false)
    #expect(kiss.finishTouch(now: 300, cancelled: false, lightAvailable: false) == .kiss)
    kiss.beginTouch(now: 1000)
    kiss.observeContacts(2)
    kiss.shape.frame(ids: [1, 2], x: [0, 40], y: [0, 0], near: false)
    #expect(kiss.finishTouch(now: 1300, cancelled: false, lightAvailable: false) == .touch)
}
