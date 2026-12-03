#if canImport(UIKit)
import SwiftUI
import UIKit
import PokepokeKit

/// Bubbles over the photo. Restored history appears immediately; new reply lines pop in sequentially.
struct ConversationView: View {
    @ObservedObject var chat: ChatModel
    var onTouch: () -> Void
    var onSend: (String) -> Void
    @State private var draft = ""
    @State private var revealed: [String: Int] = [:]

    var body: some View {
        VStack(spacing: 0) {
            if let state = chat.bridgeState {
                BridgeStatusBar(state: state, unansweredText: chat.unansweredText, wakeTargets: chat.settings.mcpWakeTargets)
                    .padding(.top, 8).padding(.horizontal, 12)
            }
            ScrollViewReader { proxy in
                ScrollView {
                    let shown = rows
                    let expired = expiredRowIDs(shown)
                    LazyVStack(spacing: 7) {
                        ForEach(shown) { row in
                            rowView(row, expired: expired.contains(row.id))
                        }
                        if chat.replying { TypingStars().padding(.top, 4) }
                        Color.clear.frame(height: 1).id("bottom")
                    }
                    .padding(.horizontal, 14).padding(.top, chat.bridgeState == nil ? 72 : 12).padding(.bottom, 12)
                }
                .scrollDismissesKeyboard(.interactively)
                .background(LinearGradient(colors: [.black.opacity(0.18), .black.opacity(0.58)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
                .onChange(of: chat.entries.count) { _ in withAnimation(.easeOut(duration: 0.25)) { proxy.scrollTo("bottom", anchor: .bottom) } }
                .onChange(of: chat.entries.last?.text) { _ in withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo("bottom", anchor: .bottom) } }
                .onAppear { proxy.scrollTo("bottom", anchor: .bottom) }
                .task(id: chat.entries.map(\.id).joined(separator: ",") + (chat.entries.last?.text ?? "")) { await reveal() }
            }
            InputBar(draft: $draft, onTouch: onTouch) {
                let value = draft
                draft = ""
                onSend(value)
            }
            .padding(.horizontal, 12).padding(.bottom, 10)
        }
        .background(Color.black.opacity(0.28).ignoresSafeArea())
    }

    private func reveal() async {
        for entry in chat.entries where entry.kind == .character {
            let lines = bubbleTexts(entry.text, assistantReply: true).count
            if chat.restoredIds.contains(entry.id) { revealed[entry.id] = lines; continue }
            let target = entry.streaming ? max(0, lines - 1) : lines
            while (revealed[entry.id] ?? 0) < target {
                if (revealed[entry.id] ?? 0) > 0 { try? await Task.sleep(nanoseconds: 650_000_000) }
                if Task.isCancelled { return }
                withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) { revealed[entry.id, default: 0] += 1 }
            }
        }
    }

    /// The last row of each send whose bridge event expired: "已超时未送达 · 重新发送" goes under it.
    private func expiredRowIDs(_ rows: [Row]) -> Set<String> {
        var lastRow: [String: String] = [:]
        for row in rows where chat.expiredEntries.contains(row.entryID) { lastRow[row.entryID] = row.id }
        return Set(lastRow.values)
    }

    private func rowView(_ row: Row, expired: Bool) -> some View {
        let anchor: UnitPoint = row.side == .right ? .bottomTrailing : .bottomLeading
        return RowView(row: row, expired: expired, onResend: { chat.resend(row.entryID) })
            .id(row.id)
            .transition(.scale(scale: 0.86, anchor: anchor).combined(with: .opacity))
    }

    struct Row: Identifiable {
        enum Side { case left, right, center }
        var id: String
        var entryID: String
        var text: String
        var side: Side
        var error = false
        var notice = false
        var tail = false
    }

    private var rows: [Row] {
        var rows = chat.entries.flatMap { entry -> [Row] in
            switch entry.kind {
            case .notice: return [Row(id: entry.id, entryID: entry.id, text: entry.text, side: .center, notice: true)]
            case .user: return [Row(id: entry.id, entryID: entry.id, text: entry.text, side: .right)]
            case .error: return [Row(id: entry.id, entryID: entry.id, text: entry.text, side: .center, error: true)]
            case .character:
                let lines = bubbleTexts(entry.text, assistantReply: true)
                let count = min(lines.count, revealed[entry.id] ?? (chat.restoredIds.contains(entry.id) ? lines.count : 0))
                return lines.prefix(count).enumerated().map { Row(id: "\(entry.id)#\($0.offset)", entryID: entry.id, text: $0.element, side: .left) }
            }
        }
        for index in rows.indices where rows[index].side != .center {
            rows[index].tail = index == rows.count - 1 || rows[index + 1].side != rows[index].side
        }
        return rows
    }

    struct RowView: View {
        let row: Row
        let expired: Bool
        let onResend: () -> Void
        var body: some View {
            Group {
                switch row.side {
                case .center:
                    Text(row.text).font(.system(size: 12, design: .serif)).multilineTextAlignment(.center)
                        .foregroundStyle(row.error ? Color(red: 1, green: 0.58, blue: 0.58) : .white.opacity(0.78))
                        .padding(.horizontal, 18).padding(.vertical, 5).frame(maxWidth: .infinity)
                case .left, .right:
                    HStack {
                        if row.side == .right { Spacer(minLength: 46) }
                        Text(row.text).font(.system(size: 14)).foregroundStyle(row.side == .right ? .black : .white)
                            .padding(.horizontal, 14).padding(.vertical, 8)
                            .background(row.side == .right ? AnyShapeStyle(Glass.accent) : AnyShapeStyle(.ultraThinMaterial), in: BubbleShape(tail: row.tail, mirrored: row.side == .right))
                        if row.side == .left { Spacer(minLength: 46) }
                    }
                }
                if expired {
                    Button(action: onResend) { Text("已超时未送达 · 重新发送").font(.system(size: 11, design: .serif)).foregroundStyle(Glass.accent.opacity(0.9)) }
                        .frame(maxWidth: .infinity, alignment: row.side == .right ? .trailing : .center).padding(.vertical, 4)
                }
            }
        }
    }

    struct BubbleShape: Shape {
        var tail: Bool
        var mirrored: Bool

        func path(in rect: CGRect) -> Path {
            let w = rect.width, h = rect.height
            let r = min(18, w / 2, h / 2)
            guard tail else { return Path(roundedRect: rect, cornerRadius: r, style: .circular) }
            let depth = min(4.8, r * 0.43)
            let foot = min(r * 1.17, w - r)
            let handle = r * 0.5523
            func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
                CGPoint(x: rect.minX + (mirrored ? w - x : x), y: rect.minY + y)
            }
            var path = Path()
            path.move(to: p(r, 0))
            path.addCurve(to: p(0, r), control1: p(r - handle, 0), control2: p(0, r - handle))
            path.addLine(to: p(0, h - r))
            path.addCurve(to: p(r * 0.43, h - r * 0.09), control1: p(0, h - r + handle), control2: p(r * 0.21, h - r * 0.22))
            path.addCurve(to: p(r * 0.55, h + depth * 0.91), control1: p(r * 0.49, h + depth * 0.17), control2: p(r * 0.51, h + depth * 0.57))
            path.addQuadCurve(to: p(r * 0.63, h + depth * 0.92), control: p(r * 0.57, h + depth * 1.05))
            path.addCurve(to: p(foot, h), control1: p(r * 0.74, h + depth * 0.51), control2: p(r * 0.96, h))
            path.addLine(to: p(w - r, h))
            path.addCurve(to: p(w, h - r), control1: p(w - r + handle, h), control2: p(w, h - r + handle))
            path.addLine(to: p(w, r))
            path.addCurve(to: p(w - r, 0), control1: p(w, r - handle), control2: p(w - r + handle, 0))
            path.closeSubpath()
            return path
        }
    }
}

private struct TypingStars: View {
    @State private var phase = 0.0
    var body: some View {
        HStack(spacing: 5) { ForEach(0..<3, id: \.self) { index in Spark().fill(Glass.accent.opacity(0.45 + 0.45 * sin(phase + Double(index)))).frame(width: 8, height: 8) } }
            .frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 8)
            .task { while !Task.isCancelled { withAnimation(.easeInOut(duration: 0.8)) { phase += 1.2 }; try? await Task.sleep(nanoseconds: 800_000_000) } }
    }
}

/// Compact MCP state light and the copy/wake actions used while the AI client is idle.
private struct BridgeStatusBar: View {
    let state: BridgeState
    let unansweredText: () -> String
    let wakeTargets: [String]
    @State private var notice: String?

    private let kickoff = "来 pokepoke 陪我：调用 poke_converse 等我，收到后回应，再继续调用它（每次带上 ack_seq）。"

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                BridgeDot(state: state)
                Text(message).font(.system(size: 12, design: .serif)).foregroundStyle(Glass.ink.opacity(0.84))
                    .lineSpacing(3).frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.leading, 10)
            if state == .idle {
                HStack(spacing: 8) {
                    Button("复制动作") {
                        let text = unansweredText()
                        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { notice = "还没有要复制的动作"; return }
                        UIPasteboard.general.string = text; notice = "已复制，可以粘贴到 AI 客户端"
                    }
                    .frame(maxWidth: .infinity)
                    .buttonStyle(GlassChip(accent: Glass.ink.opacity(0.55), text: Glass.ink.opacity(0.85)))
                    if wakeTargets.contains("claude") {
                        Button("唤醒 Claude") { wake("https://claude.ai/new?q=") }
                            .frame(maxWidth: .infinity).buttonStyle(GlassChip())
                    }
                    if wakeTargets.contains("gpt") {
                        Button("唤醒 GPT") { wake("https://chatgpt.com/?q=") }
                            .frame(maxWidth: .infinity).buttonStyle(GlassChip())
                    }
                }
            }
            if let notice { Text(notice).font(.system(size: 11, design: .serif)).foregroundStyle(Glass.accent.opacity(0.92)) }
        }
        .padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassFrame(radius: 4)
        .task(id: notice) {
            guard notice != nil else { return }
            try? await Task.sleep(nanoseconds: 2_400_000_000)
            notice = nil
        }
    }

    private var message: String {
        switch state {
        case .listening: return "TA 正在等你，发出去马上就到"
        case .reconnecting: return "TA 马上回来，现在发的会先存着"
        case .idle: return "TA 暂时不在，发的会先存着"
        case .offline: return "连不上桥接，看看桥接程序还开着吗"
        }
    }

    private func wake(_ base: String) {
        UIPasteboard.general.string = kickoff
        notice = "开场白已复制，打开后可以直接粘贴发送"
        guard let encoded = kickoff.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed), let url = URL(string: base + encoded) else { return }
        UIApplication.shared.open(url) { opened in if !opened { notice = "打不开，开场白已复制" } }
    }
}

struct BridgeDot: View {
    let state: BridgeState
    @State private var pulse = false
    var color: Color {
        switch state { case .listening: return Color(red: 0.62, green: 0.9, blue: 0.7); case .reconnecting: return Color(red: 1, green: 0.83, blue: 0.45); case .idle: return Color(red: 0.72, green: 0.68, blue: 0.72); case .offline: return Color(red: 0.43, green: 0.39, blue: 0.44) }
    }
    var body: some View {
        ZStack { Circle().fill(color.opacity(0.28)).frame(width: 18, height: 18).scaleEffect(pulse ? 1.28 : 0.85).opacity(pulse ? 0.1 : 0.55); Circle().fill(color).frame(width: 6, height: 6) }
            .onAppear { if state == .listening { withAnimation(.easeInOut(duration: 1.2).repeatForever(autoreverses: false)) { pulse = true } } }
            .onChange(of: state) { newValue in pulse = false; if newValue == .listening { withAnimation(.easeInOut(duration: 1.2).repeatForever(autoreverses: false)) { pulse = true } } }
            .accessibilityLabel(Text(McpBridgeClient.stateLabel(state)))
    }
}

/// One glass capsule: back to touching on the left, field in the middle, send arrow on the right.
struct InputBar: View {
    @Binding var draft: String
    var onTouch: () -> Void
    var onSend: () -> Void
    var body: some View {
        HStack(spacing: 8) {
            Button(action: onTouch) { ZStack { Image(systemName: "heart").font(.system(size: 18)).foregroundStyle(Glass.accent); Spark().fill(.white).frame(width: 7, height: 7).offset(x: 8, y: -8) }.frame(width: 42, height: 42) }
            TextField("说点什么…", text: $draft, axis: .vertical).lineLimit(1...4).foregroundStyle(.white).tint(Glass.accent).submitLabel(.send).onSubmit(onSend)
            Button(action: onSend) { Image(systemName: "arrow.up").font(.system(size: 15, weight: .bold)).foregroundStyle(.black).frame(width: 36, height: 36).background(Glass.accent, in: Circle()) }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty).opacity(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.4 : 1)
        }
        .buttonStyle(PressScale()).padding(.leading, 4).padding(.trailing, 6).padding(.vertical, 4).glassFrame(radius: 24)
    }
}
#endif
