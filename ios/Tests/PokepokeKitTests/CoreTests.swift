import XCTest
@testable import PokepokeKit

final class CoreTests: XCTestCase {
    func testTouchTextsAndClassification() {
        let names = Names(user: "阿青", character: "小白")
        XCTAssertEqual(TouchAction(gesture: .tap, from: "左脸颊").toCharacter(names), "阿青用指尖轻轻碰了一下你的左脸颊。")
        XCTAssertEqual(TouchAction(gesture: .squeeze, from: "手", tool: .pinch).notice(names), "阿青用力捏了一下小白的手。")
        XCTAssertEqual(TouchAction(gesture: .kiss, tool: .softWhip).toCharacter(names), "阿青亲了你一下。")
        XCTAssertEqual(classifyTouch(durationMillis: 100, reachMillimeters: 5), .stroke)
        XCTAssertEqual(classifyTouch(durationMillis: 400, reachMillimeters: 1), .hold)
    }

    func testBridgeSelfTouchWithoutPrefixExecutesAndStaysOutOfBubbles() {
        let command = "stroke|左脸颊|medium|slow"
        let (body, action) = extractSelfTouch("看这里。\n" + command, bridgeRegions: ["左脸颊"])
        XCTAssertEqual(body, "看这里。")
        XCTAssertEqual(action?.region, "左脸颊")
        XCTAssertEqual(action?.action, .stroke)
        XCTAssertEqual(action?.speed, .slow)
        XCTAssertTrue(bubbleTexts(command, assistantReply: true).isEmpty)
        XCTAssertEqual(bubbleTexts(command), [command])
        XCTAssertNil(extractSelfTouch(command, bridgeRegions: ["手"]).1)
        XCTAssertNil(extractSelfTouch(command).1)
        XCTAssertEqual(extractSelfTouch("stroke|普通文字", bridgeRegions: []).0, "stroke|普通文字")
    }

    func testSelfTouchPlaybackMovesAndReleasesAtBothSpeeds() {
        let stroke = SelfTouchMotion(SelfTouch(region: "左脸颊", action: .stroke))
        XCTAssertEqual(SelfTouchMotion.presentationDelay, 0.24, accuracy: 0.001)
        XCTAssertEqual(stroke.duration, 1.77, accuracy: 0.001)
        XCTAssertEqual(stroke.sample(at: 0).strength, 0)
        XCTAssertGreaterThan(stroke.sample(at: stroke.contactTime + 0.154).offset.x, 20)
        XCTAssertLessThan(stroke.sample(at: stroke.contactTime + 0.463).offset.x, -20)
        XCTAssertGreaterThan(stroke.sample(at: stroke.contactTime + 0.772).offset.x, 20)
        XCTAssertEqual(stroke.sample(at: stroke.duration).strength, 0, accuracy: 0.001)

        let pinch = SelfTouchMotion(SelfTouch(region: "左脸颊", action: .pinch, intensity: .heavy, speed: .slow))
        XCTAssertLessThan(pinch.sample(at: pinch.contactTime).squeeze, 1)
        let rub = pinch.sample(at: pinch.contactTime + 0.11)
        XCTAssertGreaterThan(rub.offset.x, 0)
        XCTAssertLessThan(rub.squeeze, pinch.sample(at: pinch.contactTime).squeeze)
        XCTAssertEqual(pinch.sample(at: pinch.duration).strength, 0, accuracy: 0.001)
        let fast = SelfTouchMotion(SelfTouch(region: "左脸颊", action: .pinch, speed: .fast))
        XCTAssertLessThan(fast.duration, pinch.duration)
    }

    func testRegionsAndHeat() {
        let regions = [
            TouchRegion(name: "脸", shape: .rectangle(Box(left: 0, top: 0, right: 0.5, bottom: 0.5))),
            TouchRegion(name: "手", shape: .paint([TouchStroke(points: [Point(0.2, 0.2), Point(0.8, 0.8)], radius: Point(0.05, 0.05))]))
        ]
        XCTAssertEqual(regions.regionName(at: Point(0.1, 0.4)), "脸")
        XCTAssertEqual(regions.regionName(at: Point(0.5, 0.5)), "手")
        XCTAssertNil(regions.regionName(at: Point(0.9, 0.1)))
        let marks = [Point(0.1, 0.4), Point(0.5, 0.5), Point(0.6, 0.6)].map { HeatMark(point: $0, tool: "hand", gesture: "tap", atMillis: 0) }
        XCTAssertEqual(marks.regionRanking(regions).first?.name, "手")
        XCTAssertEqual(marks.heatGrid(columns: 72, rows: 96).max(), 1)
    }

    func testPayloadAndTurns() {
        let names = Names(user: "阿青", character: "小白")
        let entries = [
            ChatEntry(id: "a", kind: .character, text: "在", atMillis: 0),
            ChatEntry(id: "b", kind: .notice, text: "x", atMillis: 1, touches: [TouchAction(gesture: .kiss, from: "手")]),
            ChatEntry(id: "c", kind: .user, text: "今天好累", atMillis: 2)
        ]
        let turn = TurnPayload.fromEntries(entries, deliveredUpTo: "a", requestId: "r", sessionId: mainSession, sentAtMillis: 3, names: names)
        XCTAssertEqual(turn.message, "【触碰】阿青亲了一下你的手。\n今天好累")
        XCTAssertEqual(turn.text, "今天好累")
        let turns = buildTurns(entries)
        XCTAssertEqual(turns.count, 1)
        XCTAssertEqual(turns.first?.role, .user)
        XCTAssertEqual(bubbleTexts(" 一\n\n 二 "), ["一", "二"])
    }

    func testKissByShape() {
        let kiss = KissGesture()
        kiss.beginTouch(now: 0)
        kiss.observeContacts(2)
        kiss.shape.frame(ids: [1, 2], x: [0, 15], y: [0, 0], near: false)
        kiss.shape.frame(ids: [1, 2], x: [0, 15.5], y: [0, 0.8], near: false)
        XCTAssertEqual(kiss.finishTouch(now: 300, cancelled: false, lightAvailable: false), .kiss)
        kiss.beginTouch(now: 1000)
        kiss.observeContacts(2)
        kiss.shape.frame(ids: [1, 2], x: [0, 40], y: [0, 0], near: false)
        XCTAssertEqual(kiss.finishTouch(now: 1300, cancelled: false, lightAvailable: false), .touch)
    }

    func testOpenAIFilteringIgnoresReasoningAndNull() {
        XCTAssertEqual(OpenAIConnector.delta(from: [
            "choices": [["delta": ["reasoning_content": "不要显示", "content": NSNull()]]]
        ]), "")
        XCTAssertEqual(OpenAIConnector.delta(from: [
            "choices": [["delta": ["content": "你好"]]]
        ]), "你好")
        XCTAssertEqual(OpenAIConnector.delta(from: [
            "choices": [["message": ["content": "完整回复"]]]
        ]), "完整回复")
        XCTAssertEqual(OpenAIConnector.delta(from: ["choices": [["delta": ["content": ["type": "image"]]]]]), "")
    }

    func testCustomBackendRequestAndSSEParsing() throws {
        let names = Names(user: "我", character: "TA")
        let action = TouchAction(gesture: .tap, from: "脸", tool: .hand, id: "touch-1")
        let turn = TurnPayload(requestId: "req-1", sessionId: "main", sentAtMillis: 123, names: names, items: [
            .touch(action: action, promptText: "我碰了你的脸", noticeText: "我碰了 TA 的脸"),
            .text("你好")
        ])
        let body = CustomBackendConnector.turnBody(turn, type: "interaction")
        XCTAssertEqual(body["protocol"] as? Int, 1)
        XCTAssertEqual(body["type"] as? String, "interaction")
        XCTAssertEqual(body["request_id"] as? String, "req-1")
        XCTAssertEqual(body["message"] as? String, "【触碰】我碰了你的脸\n你好")
        XCTAssertEqual((body["items"] as? [[String: Any]])?.count, 2)

        let stream = ": heartbeat\n\nevent: delta\ndata: {\"seq\":1,\"text\":\"你\"}\n\ndata: {\"seq\":2,\"type\":\"final\",\"reply\":\"好\"}\n\n"
        let events = BackendSSE.parse(stream)
        XCTAssertEqual(events.count, 2)
        XCTAssertEqual(events[0].event, "delta")
        XCTAssertEqual(CustomBackendConnector.parseEvent(data: events[0].data, eventName: events[0].event), BackendEvent(seq: 1, type: "delta", text: "你"))
        XCTAssertEqual(CustomBackendConnector.parseEvent(data: events[1].data, eventName: events[1].event)?.text, "好")
        XCTAssertEqual(CustomBackendConnector.parseEvent(data: "not-json", eventName: nil), nil)
    }

    func testMcpStateGraceAndOrderedQueue() {
        XCTAssertEqual(McpBridgeClient.parseState("LISTENING"), .listening)
        XCTAssertEqual(McpBridgeClient.parseState("reconnecting"), .reconnecting)
        XCTAssertEqual(McpBridgeClient.stateLabel(.idle), "暂时不在")

        var tracker = BridgeConnectionTracker(graceInterval: 60)
        let start = Date(timeIntervalSince1970: 100)
        tracker.connected(at: start)
        XCTAssertFalse(tracker.shouldReportOffline(at: start.addingTimeInterval(59)))
        XCTAssertTrue(tracker.shouldReportOffline(at: start.addingTimeInterval(60)))

        let queue = BridgeNoticeQueue(afterID: 0)
        XCTAssertTrue(queue.append(.reply(id: 2, text: "后到")).isEmpty)
        XCTAssertEqual(queue.append(.expired(id: 1, seq: 8)), [.expired(id: 1, seq: 8), .reply(id: 2, text: "后到")])
        XCTAssertTrue(queue.append(.delivered(id: 2, seq: 8)).isEmpty)
        XCTAssertEqual(queue.cursor, 2)
    }

    func testSettingsCodecIsBackwardCompatibleAndOmitsSecrets() throws {
        let old = #"{"characterName":"小白","userName":"阿青","persona":"温柔","mode":"WEBHOOK","openAiBaseUrl":"https://example.test/v1","openAiModel":"demo","backendUrl":"https://example.test/pokepoke","backendSessionId":"main","openAIKey":"legacy-key"}"#.data(using: .utf8)!
        let settings = try JSONDecoder().decode(PokepokeSettings.self, from: old)
        XCTAssertEqual(settings.names, Names(user: "阿青", character: "小白"))
        XCTAssertEqual(settings.mode, .customBackend)
        XCTAssertEqual(settings.backendURL, "https://example.test/pokepoke")
        XCTAssertEqual(settings.openAIKey, "legacy-key")

        let encoded = try JSONEncoder().encode(settings)
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        XCTAssertNil(json["openAIKey"])
        let roundTrip = try JSONDecoder().decode(PokepokeSettings.self, from: encoded)
        XCTAssertEqual(roundTrip.names, settings.names)
        XCTAssertEqual(roundTrip.mode, settings.mode)
    }

    func testHistoryStoreRoundTripAndStreamingIsNotSaved() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("pokepoke-tests-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = ChatHistoryStore(directory: directory)
        let saved = [
            ChatEntry(id: "a", kind: .user, text: "你好", atMillis: 1),
            ChatEntry(id: "b", kind: .character, text: "正在打字", atMillis: 2, streaming: true)
        ]
        store.save(saved)
        XCTAssertEqual(store.load().map(\.id), ["a"])
        store.saveSessionSeq("server", 4)
        store.saveBridgeNoticeID("bridge", 7)
        XCTAssertEqual(store.sessionSeq("server"), 4)
        XCTAssertEqual(store.bridgeNoticeID("bridge"), 7)
    }

    func testTouchRequestParsingAndFulfillment() throws {
        let extracted = extractTouchRequest("过来一下\n【请求】亲亲|左脸颊|不是这里啦\n等你")
        XCTAssertEqual(extracted.text, "过来一下\n等你")
        let req = try XCTUnwrap(extracted.request)
        XCTAssertEqual(req.action, .kiss)
        XCTAssertEqual(req.region, "左脸颊")
        XCTAssertEqual(req.retryReply, "不是这里啦")
        XCTAssertEqual(bubbleTexts("你好\n【请求】摸摸|头顶|偏了\n快点"), ["你好", "快点"])
        XCTAssertTrue(req.isFulfilled(by: [TouchAction(gesture: .kiss, from: "左脸颊")]))
        XCTAssertFalse(req.isFulfilled(by: [TouchAction(gesture: .tap, from: "左脸颊")]))
        XCTAssertFalse(req.isFulfilled(by: [TouchAction(gesture: .kiss, from: "右手")]))
    }
}
