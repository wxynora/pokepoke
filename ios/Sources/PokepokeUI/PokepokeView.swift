#if canImport(UIKit)
import SwiftUI
import PhotosUI
import PokepokeKit

/// The whole touch page: the photo, tools, queued actions, the conversation and the input row.
/// Drop it into any SwiftUI app: `PokepokeView()`.
public struct PokepokeView: View {
    @StateObject private var chat = ChatModel()
    @StateObject private var store = TouchStore()
    @State private var tool: TouchTool = .hand
    @State private var pending: [TouchAction] = []
    @State private var draft = ""
    @State private var talking = false
    @State private var painting = false
    @State private var strokes: [TouchStroke] = []
    @State private var naming = false
    @State private var newName = ""
    @State private var showSettings = false
    @State private var photo: PhotosPickerItem?
    @State private var ripple: (point: CGPoint, id: Int)?

    public init() {}

    public var body: some View {
        GeometryReader { geo in
            let box = imageBox(in: geo.size)
            ZStack {
                Color.black.ignoresSafeArea()
                stage(geo.size, box)
                if talking {
                    ConversationView(chat: chat).transition(.opacity)
                }
                VStack(spacing: 10) {
                    topBar
                    Spacer()
                    if !talking && !painting { toolRail }
                    if painting { paintBar } else if talking { InputBar(draft: $draft, onTouch: { withAnimation { talking = false } }, onSend: send) }
                    else { pendingPanel }
                }
                .padding(.horizontal, 14)
                .padding(.bottom, 8)
            }
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showSettings) { SettingsView(chat: chat) }
        .alert("给这块区域起个名字", isPresented: $naming) {
            TextField("比如：左脸颊", text: $newName)
            Button("保存") { saveRegion() }
            Button("取消", role: .cancel) { strokes = [] }
        }
        .onChange(of: photo) { item in
            Task { if let data = try? await item?.loadTransferable(type: Data.self) { store.setImage(data) } }
        }
    }

    // MARK: stage

    private func imageBox(in size: CGSize) -> Box {
        let image = store.imageData.flatMap(UIImage.init(data:))
        return Box.cover(surfaceWidth: size.width, surfaceHeight: size.height,
                         imageWidth: image.map { Double($0.size.width) }, imageHeight: image.map { Double($0.size.height) })
    }

    @ViewBuilder private func stage(_ size: CGSize, _ box: Box) -> some View {
        ZStack {
            if let data = store.imageData, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill().frame(width: size.width, height: size.height).clipped()
            } else {
                PhotosPicker(selection: $photo, matching: .images) {
                    VStack(spacing: 10) {
                        Image(systemName: "photo.badge.plus").font(.system(size: 36))
                        Text("选一张 TA 的照片")
                    }.foregroundStyle(.white.opacity(0.8))
                }
            }
            if painting { regionOverlay(box) }
            if let r = ripple {
                Circle().stroke(Glass.accent.opacity(0.7), lineWidth: 2).frame(width: 46, height: 46)
                    .position(r.point).id(r.id).transition(.scale(scale: 0.3).combined(with: .opacity))
            }
            if store.imageData != nil && !talking {
                if painting {
                    Color.clear.contentShape(Rectangle()).gesture(paintGesture(box))
                } else {
                    TouchCaptureView(tool: tool) { touch in handle(touch, box) }
                }
            }
        }
        .ignoresSafeArea()
    }

    private func regionOverlay(_ box: Box) -> some View {
        Canvas { ctx, _ in
            func draw(_ s: TouchStroke, _ color: Color) {
                for p in s.points {
                    let c = box.denormalize(p)
                    let rx = s.radius.x * box.width, ry = s.radius.y * box.height
                    ctx.fill(Path(ellipseIn: CGRect(x: c.x - rx, y: c.y - ry, width: rx * 2, height: ry * 2)), with: .color(color.opacity(0.35)))
                }
            }
            for (i, region) in store.regions.enumerated() {
                if case .paint(let ss) = region.shape { ss.forEach { draw($0, regionColor(i)) } }
                let lp = box.denormalize(region.shape.labelPoint)
                ctx.draw(Text(region.name).font(.caption.bold()).foregroundColor(.white), at: CGPoint(x: lp.x, y: lp.y))
            }
            strokes.forEach { draw($0, .white) }
        }
        .allowsHitTesting(false)
    }

    private func paintGesture(_ box: Box) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let p = box.normalize(Point(value.location.x, value.location.y)).bounded
                if !drawing {
                    drawing = true
                    strokes.append(TouchStroke(points: [], radius: Point(18 / box.width, 18 / box.height)))
                }
                strokes[strokes.count - 1].points.append(p)
            }
            .onEnded { _ in drawing = false }
    }
    @State private var drawing = false

    private func saveRegion() {
        let name = newName.trimmingCharacters(in: .whitespaces)
        if !name.isEmpty && !strokes.isEmpty { store.regions.append(TouchRegion(name: name, shape: .paint(strokes))) }
        strokes = []
        newName = ""
    }

    private func handle(_ touch: CapturedTouch, _ box: Box) {
        let start = box.normalize(Point(touch.start.x, touch.start.y))
        let end = box.normalize(Point(touch.end.x, touch.end.y))
        let from = store.regions.regionName(at: start)
        let to = store.regions.regionName(at: end)
        let action = TouchAction(gesture: touch.gesture, from: from, to: touch.gesture == .stroke ? to : nil, tool: tool)
        store.record(end.bounded, tool: tool, gesture: touch.gesture)
        Haptics.play(tool: tool, gesture: touch.gesture)
        withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) { pending.append(action) }
        withAnimation(.easeOut(duration: 0.45)) { ripple = (touch.end, (ripple?.id ?? 0) + 1) }
    }

    private func send() {
        if !pending.isEmpty { chat.sendTouch(pending); pending = [] }
        if !draft.trimmingCharacters(in: .whitespaces).isEmpty { chat.sendText(draft); draft = "" }
        withAnimation { talking = true }
    }

    // MARK: chrome

    private var topBar: some View {
        HStack(spacing: 10) {
            Text(chat.settings.names.character).font(.headline).foregroundStyle(.white)
            if chat.replying { ProgressView().tint(.white).scaleEffect(0.7) }
            Spacer()
            if store.imageData != nil {
                PhotosPicker(selection: $photo, matching: .images) { chrome("photo") }
                Button { withAnimation { painting.toggle(); strokes = [] } } label: { chrome(painting ? "checkmark" : "paintbrush.pointed") }
            }
            Button { withAnimation { talking.toggle() } } label: { chrome(talking ? "hand.tap" : "bubble.left.and.bubble.right") }
            Button { showSettings = true } label: { chrome("gearshape") }
        }
        .buttonStyle(PressScale())
    }

    private func chrome(_ symbol: String) -> some View {
        Image(systemName: symbol).font(.system(size: 15, weight: .medium)).foregroundStyle(.white)
            .frame(width: 38, height: 38).glassFrame(radius: 19)
    }

    private var toolRail: some View {
        HStack(spacing: 12) {
            ForEach(TouchTool.allCases, id: \.self) { t in
                Button {
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.5)) { tool = t }
                    Haptics.select()
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: t.symbol).font(.system(size: 18))
                        Text(t.label).font(.caption2)
                    }
                    .foregroundStyle(tool == t ? Glass.accent : .white.opacity(0.85))
                    .frame(width: 58, height: 54)
                    .glassFrame(radius: 16)
                    .scaleEffect(tool == t ? 1.06 : 1)
                }
            }
        }
        .buttonStyle(PressScale())
    }

    private var paintBar: some View {
        HStack {
            Text(strokes.isEmpty ? "在照片上涂出一块区域" : "涂好了就起个名字").foregroundStyle(.white.opacity(0.85))
            Spacer()
            if !strokes.isEmpty {
                Button("撤销") { strokes.removeLast() }
                Button("命名") { naming = true }.foregroundStyle(Glass.accent)
            }
        }
        .font(.subheadline)
        .padding(14)
        .glassFrame()
    }

    private var pendingPanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            if pending.isEmpty {
                Text("摸摸 TA，再点发送").font(.subheadline).foregroundStyle(.white.opacity(0.7))
            }
            ForEach(pending) { action in
                HStack(spacing: 8) {
                    Image(systemName: action.gesture == .kiss ? "heart.fill" : action.tool.symbol)
                        .foregroundStyle(Glass.accent).frame(width: 20)
                    Text(action.notice(chat.settings.names)).font(.footnote).foregroundStyle(.white).lineLimit(2)
                    Spacer(minLength: 4)
                    Button { withAnimation { pending.removeAll { $0.id == action.id } } } label: {
                        Image(systemName: "xmark").font(.caption2.bold()).foregroundStyle(.white.opacity(0.6))
                    }
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            HStack {
                Button { withAnimation { talking = true } } label: {
                    Label("聊天", systemImage: "bubble.left").font(.footnote)
                }.foregroundStyle(.white.opacity(0.85))
                Spacer()
                Button(action: send) {
                    HStack(spacing: 6) { Spark().fill(Glass.accent).frame(width: 10, height: 10); Text("发送").italic() }
                        .font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                        .padding(.horizontal, 18).padding(.vertical, 9)
                        .overlay(Capsule().strokeBorder(Glass.hairline, lineWidth: 0.6))
                }
                .disabled(pending.isEmpty)
                .opacity(pending.isEmpty ? 0.5 : 1)
            }
            .buttonStyle(PressScale())
        }
        .padding(14)
        .glassFrame()
    }
}
#endif
