#if canImport(UIKit)
import SwiftUI
import PokepokeKit

/// Bubbles over the photo. A reply's lines pop in one at a time, about a second apart, and the view follows the newest.
struct ConversationView: View {
    @ObservedObject var chat: ChatModel
    @State private var revealed: [String: Int] = [:]

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 8) {
                    ForEach(rows) { row in
                        RowView(row: row).id(row.id)
                            .transition(.scale(scale: 0.85, anchor: row.side == .right ? .bottomTrailing : .bottomLeading).combined(with: .opacity))
                    }
                    Color.clear.frame(height: 1).id("bottom")
                }
                .padding(.horizontal, 14)
                .padding(.top, 70)
                .padding(.bottom, 90)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(LinearGradient(colors: [.black.opacity(0.15), .black.opacity(0.55)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
            .onChange(of: rows.count) { _ in withAnimation(.easeOut) { proxy.scrollTo("bottom", anchor: .bottom) } }
            .onAppear { proxy.scrollTo("bottom", anchor: .bottom) }
            .task(id: chat.entries.last?.text) { await reveal() }
        }
    }

    private func reveal() async {
        for entry in chat.entries where entry.kind == .character {
            let lines = bubbleTexts(entry.text).count
            if chat.restoredIds.contains(entry.id) { revealed[entry.id] = lines; continue }
            while (revealed[entry.id] ?? 0) < lines - (entry.streaming ? 1 : 0) {
                if (revealed[entry.id] ?? 0) > 0 { try? await Task.sleep(nanoseconds: 1_000_000_000) }
                if Task.isCancelled { return }
                withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) { revealed[entry.id, default: 0] += 1 }
            }
        }
    }

    struct Row: Identifiable {
        enum Side { case left, right, center }
        var id: String
        var text: String
        var side: Side
        var error = false
    }

    private var rows: [Row] {
        chat.entries.flatMap { e -> [Row] in
            switch e.kind {
            case .notice: return [Row(id: e.id, text: e.text, side: .center)]
            case .user: return [Row(id: e.id, text: e.text, side: .right)]
            case .error: return [Row(id: e.id, text: e.text, side: .center, error: true)]
            case .character:
                let lines = bubbleTexts(e.text)
                let shown = min(lines.count, revealed[e.id] ?? 0)
                var out = lines.prefix(shown).enumerated().map { Row(id: "\(e.id)#\($0.offset)", text: $0.element, side: .left) }
                if e.streaming && shown == 0 { out.append(Row(id: "\(e.id)#typing", text: "…", side: .left)) }
                return out
            }
        }
    }

    struct RowView: View {
        let row: Row
        var body: some View {
            switch row.side {
            case .center:
                Text(row.text).font(.caption).multilineTextAlignment(.center)
                    .foregroundStyle(row.error ? Color(red: 1, green: 0.6, blue: 0.6) : .white.opacity(0.75))
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .frame(maxWidth: .infinity)
            case .left, .right:
                HStack {
                    if row.side == .right { Spacer(minLength: 50) }
                    Text(row.text).font(.body).foregroundStyle(row.side == .right ? .black : .white)
                        .padding(.horizontal, 14).padding(.vertical, 9)
                        .background(row.side == .right ? AnyShapeStyle(Glass.accent) : AnyShapeStyle(.ultraThinMaterial),
                                    in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    if row.side == .left { Spacer(minLength: 50) }
                }
            }
        }
    }
}

/// One glass capsule: back-to-touch on the left, the text field, send on the right.
struct InputBar: View {
    @Binding var draft: String
    var onTouch: () -> Void
    var onSend: () -> Void
    @State private var sparks = 0

    var body: some View {
        HStack(spacing: 8) {
            Button(action: onTouch) {
                ZStack {
                    Image(systemName: "heart.fill").font(.system(size: 15)).foregroundStyle(Glass.accent)
                    Spark().fill(.white).frame(width: 7, height: 7).offset(x: 8, y: -8)
                }.frame(width: 40, height: 40)
            }
            TextField("说点什么…", text: $draft, axis: .vertical)
                .lineLimit(1...4).foregroundStyle(.white).tint(Glass.accent)
                .submitLabel(.send).onSubmit(send)
            Button(action: send) {
                Image(systemName: "arrow.up").font(.system(size: 15, weight: .bold)).foregroundStyle(.black)
                    .frame(width: 36, height: 36).background(Glass.accent, in: Circle())
                    .overlay { ForEach(0..<6, id: \.self) { i in
                        Spark().fill(Glass.accent).frame(width: 5, height: 5)
                            .offset(x: sparks % 2 == 1 ? 26 : 0).rotationEffect(.degrees(Double(i) * 60))
                            .opacity(sparks % 2 == 1 ? 0 : 0.001)
                    } }
            }
            .disabled(draft.trimmingCharacters(in: .whitespaces).isEmpty)
        }
        .buttonStyle(PressScale())
        .padding(.leading, 4).padding(.trailing, 6).padding(.vertical, 4)
        .glassFrame(radius: 26)
    }

    private func send() {
        withAnimation(.easeOut(duration: 0.6)) { sparks += 1 }
        onSend()
    }
}
#endif
