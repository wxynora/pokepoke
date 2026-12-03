#if canImport(UIKit)
import SwiftUI
import PhotosUI
import UIKit
import PokepokeKit

/// The iOS touch page: a full-screen photo, touch tools, multi-image editor, heatmap, effects, and the conversation.
public struct PokepokeView: View {
    @StateObject private var chat = ChatModel()
    @StateObject private var store = TouchStore()
    @State private var tool: TouchTool = .hand
    @State private var pending: [TouchAction] = []
    @State private var talking = false
    @State private var editing = false
    @State private var showHeatmap = false
    @State private var draftStrokes: [TouchStroke] = []
    @State private var currentStroke: [Point] = []
    @State private var regionName = ""
    @State private var editingRegion: Int?
    @State private var photo: PhotosPickerItem?
    @State private var cropImage: UIImage?
    @State private var deleteImageID: String?
    @State private var deleteRegion: Int?
    @State private var ripple: (CGPoint, Int)?
    @State private var jellyAnchor: CGPoint?
    @State private var jellyFinger: CGPoint?
    @State private var jellyStrength: CGFloat = 0
    @State private var jellySqueeze: CGFloat = 0
    @State private var selfPlayback: SelfTouchPlayback?
    @State private var seenReplyID: String?
    @State private var userTouching = false
    @State private var wetActive: [CGPoint] = []
    @State private var wetStrokes: [WetTouchStroke] = []
    @State private var skinMarks: [TouchSkinMark] = []
    @State private var particles: [TouchParticle] = []
    @State private var kisses: [CGPoint] = []
    @State private var effectTick = 0
    @State private var sounds = SoundEffects()

    public init() {}

    /// A request (or its retry line) is waiting to be shown. It belongs on the touch page, not over the conversation.
    private var showRequest: Bool {
        guard selfPlayback == nil, let request = chat.touchRequest, !editing, store.imageData != nil, regionNames.contains(request.region) else { return false }
        return !chat.touchRequestSeen || chat.touchRequestMissed
    }

    private var latestReplyID: String? {
        chat.entries.last { $0.kind == .character && !bubbleTexts($0.text, assistantReply: true).isEmpty }?.id
    }

    private var regionNames: [String] {
        var seen = Set<String>()
        return store.regions.map(\.name).filter { seen.insert($0).inserted }
    }

    public var body: some View {
        GeometryReader { geometry in
            let box = imageBox(in: geometry.size)
            let ready = !editing && !showRequest && !userTouching && store.imageData != nil && cropImage == nil
            let action = ready ? chat.selfTouches.first : nil
            ZStack {
                Color.black.ignoresSafeArea()
                stage(size: geometry.size, box: box)
                if talking {
                    ConversationView(chat: chat, onTouch: { withAnimation(.easeOut(duration: 0.2)) { talking = false } }, onSend: { text in
                        if !pending.isEmpty { sendPending() }
                        chat.sendText(text)
                    })
                    .transition(.opacity)
                }
                VStack(spacing: 0) {
                    topBar
                    Spacer()
                    if editing { editorPanel(box: box) }
                    else if !talking { toolRail }
                    if !editing && !talking { pendingPanel }
                }
                .padding(.horizontal, 12)
                .padding(.bottom, 8)
                if let request = chat.touchRequest, showRequest {
                    TouchRequestWindow(
                        message: chat.touchRequestMissed ? request.retryReply : request.message(chat.settings.effectiveNames),
                        button: chat.touchRequestMissed ? "好嘛" : "知道了"
                    ) {
                        chat.dismissTouchRequest()
                        withAnimation(.easeOut(duration: 0.2)) { talking = false }
                    }
                    .transition(.opacity)
                }
            }
            .task(id: action?.id) {
                guard let action else { return }
                do {
                    try await playSelfTouch(action, box: box, size: geometry.size)
                    chat.consumeSelfTouch(action)
                } catch is CancellationError {
                    return
                } catch {
                    chat.consumeSelfTouch(action)
                }
            }
            .task(id: wetStrokes.first?.id) {
                guard let first = wetStrokes.first else { return }
                let remaining = max(0, WetTouchStroke.lifetime - Date().timeIntervalSince(first.released))
                do { try await Task.sleep(for: .seconds(remaining)) } catch { return }
                let now = Date()
                wetStrokes.removeAll { now.timeIntervalSince($0.released) >= WetTouchStroke.lifetime }
            }
            .animation(.easeOut(duration: 0.22), value: talking)
            .animation(.easeOut(duration: 0.2), value: chat.touchRequest)
            .animation(.easeOut(duration: 0.2), value: chat.touchRequestMissed)
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showSettings) { SettingsView(chat: chat) }
        .onChange(of: photo) { item in loadPhoto(item) }
        .onChange(of: store.currentID) { _ in wetActive.removeAll(); wetStrokes.removeAll() }
        .onChange(of: talking) { open in
            if open {
                resetLiveContact()
                seenReplyID = latestReplyID
            }
        }
        .onChange(of: latestReplyID) { reply in
            if talking { seenReplyID = reply }
        }
        .onChange(of: editing) { open in if open { resetLiveContact() } }
        // The character can ask to be kissed / touched only on regions painted on this photo.
        .onAppear {
            chat.regions = regionNames
            seenReplyID = latestReplyID
        }
        .onChange(of: regionNames) { names in chat.regions = names }
        // Leave the conversation first, then the window shows over the photo.
        .onChange(of: showRequest) { show in if show { withAnimation(.easeOut(duration: 0.2)) { talking = false } } }
        .onChange(of: talking) { open in if open && showRequest { talking = false } }
        .sheet(isPresented: Binding(get: { cropImage != nil }, set: { if !$0 { cropImage = nil } })) {
            if let cropImage {
                ImageCropView(image: cropImage, onCancel: { self.cropImage = nil }) { data in
                    if !data.isEmpty { _ = store.addImage(data) }
                    self.cropImage = nil
                    self.photo = nil
                }
            }
        }
        .alert("删掉这张图？", isPresented: Binding(get: { deleteImageID != nil }, set: { if !$0 { deleteImageID = nil } })) {
            Button("删除", role: .destructive) { if let id = deleteImageID { store.deleteImage(id) }; deleteImageID = nil }
            Button("取消", role: .cancel) { deleteImageID = nil }
        } message: { Text("这张图涂好的位置和热力图记录会一起删除。") }
        .alert("删除这个位置？", isPresented: Binding(get: { deleteRegion != nil }, set: { if !$0 { deleteRegion = nil } })) {
            Button("删除", role: .destructive) {
                if let index = deleteRegion, store.regions.indices.contains(index) { store.regions.remove(at: index) }
                deleteRegion = nil
            }
            Button("取消", role: .cancel) { deleteRegion = nil }
        } message: { Text("图上涂好的这一块也会一起删掉。") }
        .onDisappear { sounds.release() }
    }

    // MARK: stage

    private func imageBox(in size: CGSize) -> Box {
        let image = store.imageData.flatMap(UIImage.init(data:))
        return Box.cover(surfaceWidth: Double(size.width), surfaceHeight: Double(size.height), imageWidth: image.map { Double($0.size.width) }, imageHeight: image.map { Double($0.size.height) })
    }

    @ViewBuilder private func stage(size: CGSize, box: Box) -> some View {
        ZStack {
            if let data = store.imageData, let image = UIImage(data: data) {
                if let selfPlayback {
                    selfPlayback.render(image: image, box: box, size: size)
                } else if jellyStrength > 0, let anchor = jellyAnchor, let finger = jellyFinger {
                    JellyImage(image: image, bounds: box, regions: store.regions, anchor: anchor, finger: finger, strength: jellyStrength, squeeze: jellySqueeze)
                        .frame(width: size.width, height: size.height)
                } else {
                    Image(uiImage: image).resizable().scaledToFill().frame(width: size.width, height: size.height).clipped()
                }
            } else {
                EmptyStage(name: chat.settings.effectiveNames.character, photo: $photo)
            }

            if store.imageData != nil {
                TouchEffectsOverlay(bounds: box, marks: skinMarks, particles: particles, kisses: kisses)
                if !editing && (!wetActive.isEmpty || !wetStrokes.isEmpty) {
                    WetTouchOverlay(active: wetActive, strokes: wetStrokes)
                        .frame(width: size.width, height: size.height)
                }
                if editing { editorOverlay(box: box, size: size) }
                if !editing && !talking {
                    TouchCaptureView(tool: tool, onTouch: { touch in handle(touch, box: box) }, onProgress: { progress in handle(progress) })
                        .frame(width: size.width, height: size.height)
                        .allowsHitTesting(selfPlayback == nil && !showRequest)
                }
            }
            if let ripple {
                Circle().stroke(Glass.accent.opacity(0.72), lineWidth: 1.8).frame(width: 48, height: 48).position(ripple.0).id(ripple.1).transition(.scale(scale: 0.25).combined(with: .opacity)).allowsHitTesting(false)
            }
        }
        .ignoresSafeArea()
    }

    @ViewBuilder private func editorOverlay(box: Box, size: CGSize) -> some View {
        if showHeatmap {
            editorCanvas(box: box, size: size)
        } else {
            editorCanvas(box: box, size: size).gesture(paintGesture(box: box))
        }
    }

    @ViewBuilder private func editorCanvas(box: Box, size: CGSize) -> some View {
        Canvas { context, _ in
            if showHeatmap {
                let rows = max(12, Int(72 * box.height / box.width))
                drawHeat(context: &context, marks: store.marks, columns: 72, rows: rows, bounds: box)
            } else {
                for (index, region) in store.regions.enumerated() {
                    drawShape(context: &context, shape: region.shape, bounds: box, color: regionColor(index), alpha: editingRegion == index ? 0.52 : 0.3)
                    let label = Text(region.name).font(.system(size: 12, weight: .semibold)).foregroundStyle(.white)
                    context.draw(context.resolve(label), at: box.cgPoint(region.shape.labelPoint))
                }
                for stroke in draftStrokes { drawStroke(context: &context, stroke: stroke, bounds: box, color: .white, alpha: 0.72) }
                if !currentStroke.isEmpty { drawStroke(context: &context, stroke: TouchStroke(points: currentStroke, radius: Point(18 / box.width, 18 / box.height)), bounds: box, color: Glass.accent, alpha: 0.9) }
            }
        }
        .frame(width: size.width, height: size.height)
        .contentShape(Rectangle())
    }

    private func paintGesture(box: Box) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let point = box.normalize(Point(Double(value.location.x), Double(value.location.y))).bounded
                if currentStroke.isEmpty { currentStroke = [point] } else if currentStroke.last != point { currentStroke.append(point) }
            }
            .onEnded { _ in
                if currentStroke.count > 0 {
                    draftStrokes.append(TouchStroke(points: currentStroke, radius: Point(18 / box.width, 18 / box.height)))
                    currentStroke = []
                    if editingRegion == nil { regionName = "" }
                }
            }
    }

    private func drawShape(context: inout GraphicsContext, shape: TouchShape, bounds: Box, color: Color, alpha: Double) {
        switch shape {
        case .rectangle(let rectangle):
            let start = bounds.cgPoint(Point(rectangle.left, rectangle.top))
            let end = bounds.cgPoint(Point(rectangle.right, rectangle.bottom))
            let rect = CGRect(x: start.x, y: start.y, width: end.x - start.x, height: end.y - start.y)
            context.fill(Path(rect), with: .color(color.opacity(alpha)))
            context.stroke(Path(rect), with: .color(color.opacity(0.85)), style: StrokeStyle(lineWidth: 1.5))
        case .paint(let strokes):
            for stroke in strokes { drawStroke(context: &context, stroke: stroke, bounds: bounds, color: color, alpha: alpha + 0.12) }
        }
    }

    private func drawStroke(context: inout GraphicsContext, stroke: TouchStroke, bounds: Box, color: Color, alpha: Double) {
        guard let first = stroke.points.first else { return }
        var path = Path(); path.move(to: bounds.cgPoint(first))
        for point in stroke.points.dropFirst() { path.addLine(to: bounds.cgPoint(point)) }
        let radius = max(2, CGFloat(stroke.radius.x * bounds.width))
        context.stroke(path, with: .color(color.opacity(alpha)), style: StrokeStyle(lineWidth: radius * 2, lineCap: .round, lineJoin: .round))
    }

    private func drawHeat(context: inout GraphicsContext, marks: [HeatMark], columns: Int, rows: Int, bounds: Box) {
        let grid = marks.heatGrid(columns: columns, rows: rows)
        let cellWidth = CGFloat(bounds.width) / CGFloat(columns), cellHeight = CGFloat(bounds.height) / CGFloat(rows)
        for index in grid.indices {
            let value = grid[index]
            guard value > 0.035 else { continue }
            let x = index % columns, y = index / columns
            let color: Color
            if value < 0.5 { color = Glass.accent.opacity(Double(value) * 0.6) }
            else if value < 0.8 { color = Color(red: 0.9, green: 0.18, blue: 0.35).opacity(0.25 + Double(value) * 0.45) }
            else { color = Color(red: 1, green: 0.76, blue: 0.25).opacity(0.75) }
            context.fill(Path(CGRect(x: CGFloat(bounds.left) + CGFloat(x) * cellWidth, y: CGFloat(bounds.top) + CGFloat(y) * cellHeight, width: cellWidth + 0.6, height: cellHeight + 0.6)), with: .color(color))
        }
    }

    // MARK: gestures and effects

    private func playSelfTouch(_ action: SelfTouch, box: Box, size: CGSize) async throws {
        guard let region = store.regions.last(where: { $0.name == action.region }) else { return }
        let visible = CGRect(origin: .zero, size: size)
        func visiblePoint(_ point: Point) -> CGPoint? {
            let position = box.cgPoint(point)
            return visible.contains(position) && region.shape.contains(point) ? position : nil
        }
        let hit: CGPoint?
        switch region.shape {
        case .rectangle(let bounds):
            let start = box.cgPoint(Point(bounds.left, bounds.top))
            let end = box.cgPoint(Point(bounds.right, bounds.bottom))
            let clipped = visible.intersection(CGRect(x: start.x, y: start.y, width: end.x - start.x, height: end.y - start.y))
            hit = clipped.isEmpty ? nil : CGPoint(x: clipped.midX, y: clipped.midY)
        case .paint(let strokes):
            hit = visiblePoint(region.shape.labelPoint) ?? strokes.lazy.flatMap(\.points).compactMap(visiblePoint).first
        }
        guard let hit else { return }
        try Task.checkCancellation()
        let motion = SelfTouchMotion(action)
        let delay = SelfTouchMotion.presentationDelay
        selfPlayback = SelfTouchPlayback(region: region, anchor: hit, motion: motion, startedAt: Date().addingTimeInterval(delay))
        talking = false
        defer { selfPlayback = nil }
        try await Task.sleep(for: .seconds(delay + motion.contactTime))

        let pinch = action.action == .pinch
        Haptics.selfTouch(pinch: pinch)
        if pinch, let mark = makeBlushMark(
            at: hit, bounds: box, regions: [region], strength: CGFloat(0.95 * action.intensity.pressure), selfPinch: true
        ) {
            skinMarks.append(mark)
            if skinMarks.count > 24 { skinMarks.removeFirst() }
        }
        try await Task.sleep(for: .seconds(motion.duration - motion.contactTime))
    }

    private func resetLiveContact() {
        userTouching = false
        wetActive.removeAll()
        jellyStrength = 0
    }

    private func handle(_ progress: TouchProgress) {
        guard !editing && !talking else { return }
        switch progress.phase {
        case .began: userTouching = true
        case .ended, .cancelled: userTouching = false
        case .moved: break
        }
        if tool == .lick {
            switch progress.phase {
            case .began, .moved: wetActive = progress.path
            case .ended:
                if !progress.path.isEmpty {
                    wetStrokes.append(WetTouchStroke(points: progress.path))
                    if wetStrokes.count > 16 { wetStrokes.removeFirst() }
                }
                wetActive.removeAll()
            case .cancelled: wetActive.removeAll()
            }
            return
        }
        switch progress.phase {
        case .began:
            jellyAnchor = progress.center; jellyFinger = progress.center; jellySqueeze = progress.squeeze
            jellyStrength = tool == .pinch ? 0.45 : tool == .softWhip ? 0.28 : 0.12
            Haptics.press(tool: tool)
        case .moved:
            jellyFinger = progress.center
            jellySqueeze = progress.squeeze
            if tool == .feather { Haptics.featherTick() }
        case .ended, .cancelled:
            withAnimation(.interpolatingSpring(stiffness: 210, damping: 12)) { jellyStrength = 0; jellySqueeze = 0 }
        }
    }

    private func handle(_ touch: CapturedTouch, box: Box) {
        let start = box.normalize(Point(Double(touch.start.x), Double(touch.start.y))).bounded
        let end = box.normalize(Point(Double(touch.end.x), Double(touch.end.y))).bounded
        let from = store.regions.regionName(at: start)
        let to = touch.gesture == .stroke ? store.regions.regionName(at: end) : nil
        let action = TouchAction(gesture: touch.gesture, from: from, to: to, tool: tool)
        store.record(end, tool: tool, gesture: touch.gesture)
        Haptics.play(tool: tool, gesture: touch.gesture)
        sounds.play(tool: tool, gesture: touch.gesture)

        if touch.gesture == .kiss {
            kisses.append(CGPoint(x: CGFloat(end.x), y: CGFloat(end.y)))
            if kisses.count > 10 { kisses.removeFirst(kisses.count - 10) }
        } else if tool == .pinch {
            if let mark = makeBlushMark(at: touch.end, bounds: box, regions: store.regions, strength: touch.gesture == .squeeze ? 1.15 : 0.85) { skinMarks.append(mark) }
        } else if tool == .softWhip, let mark = makeWhipMark(path: touch.path.map { $0 }, bounds: box, regions: store.regions, strength: touch.gesture == .hold ? 1.2 : 1) {
            skinMarks.append(mark)
        } else if tool == .feather {
            particles.append(TouchParticle(origin: CGPoint(x: CGFloat(end.x), y: CGFloat(end.y)), born: Date(), color: Glass.accent, count: 7))
        }
        if skinMarks.count > 24 { skinMarks.removeFirst(skinMarks.count - 24) }
        if particles.count > 24 { particles.removeFirst(particles.count - 24) }
        switch chat.attemptTouchRequest([action]) {
        case .answered: withAnimation(.easeOut(duration: 0.2)) { talking = true }  // sent right away; show the reply
        case .missed: break  // the retry window shows; nothing is queued
        case .none: pending.append(action)
        }
        if tool != .lick {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) { ripple = (touch.end, (ripple?.1 ?? 0) + 1) }
        }
        effectTick += 1
    }

    private func loadPhoto(_ item: PhotosPickerItem?) {
        guard let item else { return }
        Task {
            if let data = try? await item.loadTransferable(type: Data.self), let image = UIImage(data: data) { cropImage = image }
        }
    }

    private func sendPending() {
        guard selfPlayback == nil else { return }
        guard !pending.isEmpty else { return }
        chat.sendTouch(pending)
        pending.removeAll()
        talking = true
    }

    private func saveRegion() {
        let name = regionName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        var regions = store.regions
        let shape: TouchShape
        if !draftStrokes.isEmpty { shape = .paint(draftStrokes) }
        else if let index = editingRegion, regions.indices.contains(index) { shape = regions[index].shape }
        else { return }
        let region = TouchRegion(name: name, shape: shape)
        if let index = editingRegion, regions.indices.contains(index) { regions[index] = region } else { regions.append(region) }
        store.regions = regions
        cancelRegion()
    }

    private func cancelRegion() { draftStrokes = []; currentStroke = []; regionName = ""; editingRegion = nil }

    // MARK: chrome

    private var topBar: some View {
        HStack(spacing: 8) {
            if editing {
                Button { cancelRegion(); editing = false; showHeatmap = false } label: { Image(systemName: "chevron.left").frame(width: 40, height: 40).glassFrame(radius: 20) }
            } else {
                Button { showSettings = true } label: { Image(systemName: "gearshape").frame(width: 40, height: 40).glassFrame(radius: 20) }
            }
            Spacer()
            Text(editing ? "编辑触碰位置" : chat.settings.effectiveNames.character).font(.system(size: 19, design: .serif)).tracking(2).foregroundStyle(Glass.ink).lineLimit(1)
            if let state = chat.bridgeState, !editing { SmallBridgeDot(state: state).padding(.leading, 2) }
            Spacer()
            if editing {
                Button("完成") { cancelRegion(); editing = false; showHeatmap = false }.font(.system(size: 14, design: .serif)).foregroundStyle(Glass.accent).frame(minWidth: 46, minHeight: 40).glassFrame(radius: 10)
            } else {
                if store.imageData != nil {
                    Button { editing = true; talking = false } label: {
                        Image(systemName: "paintbrush.pointed").frame(width: 40, height: 40).glassFrame(radius: 20)
                    }
                    .disabled(selfPlayback != nil)
                }
                let unread = !talking && latestReplyID != nil && latestReplyID != seenReplyID
                Button { withAnimation { talking.toggle() } } label: {
                    Image(systemName: talking ? "hand.tap" : "bubble.left.and.bubble.right")
                        .frame(width: 40, height: 40).glassFrame(radius: 20)
                        .overlay(alignment: .topTrailing) {
                            if unread { Circle().fill(.red).frame(width: 7, height: 7).padding(4) }
                        }
                }
                .accessibilityLabel(talking ? "继续触碰" : unread ? "查看对话，有新回复" : "查看对话")
                .disabled(selfPlayback != nil)
            }
        }
        .foregroundStyle(Glass.ink)
        .buttonStyle(PressScale())
        .padding(.top, 6)
    }

    private var toolRail: some View {
        HStack(spacing: 9) {
            ForEach(TouchTool.allCases, id: \.self) { value in
                Button {
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.5)) { tool = value }
                    Haptics.select(); sounds.play(.select, volume: 0.5)
                } label: {
                    VStack(spacing: 4) {
                        if value == .lick {
                            LickToolGlyph()
                                .stroke(style: StrokeStyle(lineWidth: 0.82, lineCap: .round, lineJoin: .round))
                                .frame(width: 24, height: 21)
                        } else {
                            Image(systemName: value.symbol).font(.system(size: 18)).frame(height: 21)
                        }
                        Text(value.label).font(.system(size: 11, design: .serif))
                    }
                    .foregroundStyle(tool == value ? Glass.accent : Glass.ink.opacity(0.86))
                    .frame(maxWidth: 58, minHeight: 54).glassFrame(radius: 14).scaleEffect(tool == value ? 1.06 : 1)
                }
            }
        }
        .buttonStyle(PressScale())
        .padding(.bottom, 9)
    }

    private var pendingPanel: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(pending.isEmpty ? "摸摸 TA，再点发送" : "待发送 · \(pending.count) 个动作").font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.58))
            if !pending.isEmpty {
                ForEach(pending) { action in
                    HStack(spacing: 8) {
                        Image(systemName: action.gesture == .kiss ? "heart.fill" : action.tool.symbol).foregroundStyle(Glass.accent).frame(width: 20)
                        Text(action.notice(chat.settings.effectiveNames)).font(.system(size: 13)).foregroundStyle(Glass.ink).lineLimit(2)
                        Spacer(minLength: 4)
                        Button { pending.removeAll { $0.id == action.id } } label: { Image(systemName: "xmark").font(.caption2.bold()).foregroundStyle(Glass.ink.opacity(0.55)) }
                    }
                }
            }
            HStack {
                Button("清除") { pending.removeAll(); skinMarks.removeAll(); wetStrokes.removeAll() }.font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.7))
                Spacer()
                Button(action: sendPending) { HStack(spacing: 6) { Spark().fill(Glass.accent).frame(width: 9, height: 9); Text("发送") }.font(.system(size: 14, design: .serif)).foregroundStyle(Glass.ink).padding(.horizontal, 15).padding(.vertical, 8).overlay(Rectangle().stroke(Glass.accent.opacity(0.75), lineWidth: 0.6)) }.disabled(pending.isEmpty).opacity(pending.isEmpty ? 0.45 : 1)
            }
        }
        .padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 11).glassFrame(radius: 4)
    }

    private func editorPanel(box: Box) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(store.images) { image in
                            Button { store.select(image.id); cancelRegion(); showHeatmap = false } label: {
                                if let data = store.imageData(for: image), let uiImage = UIImage(data: data) { Image(uiImage: uiImage).resizable().scaledToFill().frame(width: 54, height: 54).clipped() }
                                else { Color.gray.frame(width: 54, height: 54) }
                            }
                            .frame(width: 58, height: 58).overlay(Rectangle().stroke(store.currentID == image.id ? Glass.accent : Glass.hairline, lineWidth: store.currentID == image.id ? 1.4 : 0.6))
                            .overlay(alignment: .topTrailing) { if store.currentID == image.id { Button { deleteImageID = image.id } label: { Image(systemName: "xmark").font(.caption2).foregroundStyle(.white).padding(4).background(.black.opacity(0.72)) } } }
                        }
                        PhotosPicker(selection: $photo, matching: .images) { Image(systemName: "plus").font(.system(size: 18)).frame(width: 56, height: 56).overlay(Rectangle().stroke(Glass.hairline, lineWidth: 0.6)) }
                    }
                }
            }
            HStack(spacing: 0) {
                editorTab("位置", selected: !showHeatmap) { showHeatmap = false }
                editorTab("热力图", selected: showHeatmap) { showHeatmap = true; cancelRegion() }
            }
            if showHeatmap {
                Text(store.marks.isEmpty ? "这张图还没有被碰过" : "越红的地方碰得越多 · 一共碰了 \(store.marks.count) 次").font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.68))
                if !store.marks.isEmpty { Button("清空记录") { store.clearMarks() }.font(.system(size: 12, design: .serif)).foregroundStyle(Glass.accent) }
            } else if let editingRegion {
                Text(draftStrokes.isEmpty ? "直接在图上涂，可以重画这个位置" : "可以继续涂，完成后保存").font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.62))
                HStack { TextField("比如左脸颊", text: $regionName).textFieldStyle(.plain).foregroundStyle(.white).tint(Glass.accent); Spacer(); Button("取消") { cancelRegion() }; Button("保存位置") { saveRegion() }.foregroundStyle(Glass.accent).disabled(regionName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) }
            } else if !draftStrokes.isEmpty {
                HStack { TextField("比如左脸颊", text: $regionName).textFieldStyle(.plain).foregroundStyle(.white).tint(Glass.accent); Spacer(); Button("撤销一笔") { draftStrokes.removeLast() }; Button("保存位置") { saveRegion() }.foregroundStyle(Glass.accent).disabled(regionName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) }
            } else if store.regions.isEmpty {
                Text("在图片上涂出想要的位置，再给它起名").font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.62))
            } else {
                ForEach(Array(store.regions.enumerated()), id: \.element.name) { index, region in
                    HStack(spacing: 8) {
                        Spark().fill(regionColor(index)).frame(width: 10, height: 10)
                        Text(region.name).font(.system(size: 14)).foregroundStyle(Glass.ink)
                        Spacer()
                        Button { editingRegion = index; regionName = region.name; draftStrokes = [] } label: { Image(systemName: "paintbrush").font(.caption).foregroundStyle(Glass.ink.opacity(0.72)) }
                        Button { deleteRegion = index } label: { Image(systemName: "trash").font(.caption).foregroundStyle(Glass.ink.opacity(0.72)) }
                    }
                    .padding(.vertical, 4)
                }
                Text("继续在图上涂可以加新位置").font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.52))
            }
        }
        .padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 12).glassFrame(radius: 4)
    }

    private func editorTab(_ text: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(text).font(.system(size: 13, design: .serif)).foregroundStyle(selected ? Glass.ink : Glass.ink.opacity(0.58)).frame(maxWidth: .infinity, minHeight: 32).background(selected ? Glass.accent.opacity(0.16) : .clear).overlay(Rectangle().stroke(selected ? Glass.accent.opacity(0.8) : Glass.hairline.opacity(0.35), lineWidth: 0.6)) }
    }

    @State private var showSettings = false
}

private struct EmptyStage: View {
    let name: String
    @Binding var photo: PhotosPickerItem?
    var body: some View {
        VStack(spacing: 14) {
            Text(name).font(.system(size: 44, design: .serif)).foregroundStyle(Glass.accent).tracking(6)
            HStack(spacing: 0) { Rectangle().fill(Glass.accent.opacity(0.4)).frame(width: 56, height: 0.7); Spark().fill(Glass.accent).frame(width: 9, height: 9); Rectangle().fill(Glass.accent.opacity(0.4)).frame(width: 56, height: 0.7) }
            Text("先放一张 TA 的照片，再来碰碰看").font(.system(size: 14, design: .serif)).foregroundStyle(Glass.ink.opacity(0.76))
            PhotosPicker(selection: $photo, matching: .images) { Text("添加图片").font(.system(size: 14, design: .serif)).foregroundStyle(Glass.ink).padding(.horizontal, 17).padding(.vertical, 10).glassFrame(radius: 4) }
        }
    }
}

private extension Box {
    func cgPoint(_ point: Point) -> CGPoint {
        let value = denormalize(point)
        return CGPoint(x: CGFloat(value.x), y: CGFloat(value.y))
    }
}

private struct SmallBridgeDot: View {
    let state: BridgeState
    var body: some View { Circle().fill(state == .listening ? Color.green.opacity(0.9) : state == .reconnecting ? Color.yellow.opacity(0.9) : Color.gray.opacity(0.9)).frame(width: 7, height: 7).shadow(color: .white.opacity(0.25), radius: 4) }
}
#endif
