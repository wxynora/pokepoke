import SwiftUI
import PokepokeKit

/// Names, persona and how replies are produced.
public struct SettingsView: View {
    @ObservedObject var chat: ChatModel
    @Environment(\.dismiss) private var dismiss
    @State private var key = ""
    @State private var confirmClear = false

    public init(chat: ChatModel) { self.chat = chat }

    public var body: some View {
        NavigationStack {
            Form {
                Section("称呼") {
                    TextField("你的名字", text: $chat.settings.names.user)
                    TextField("TA 的名字", text: $chat.settings.names.character)
                }
                Section("人设") {
                    TextField("TA 是谁、怎么说话（可留空）", text: $chat.settings.persona, axis: .vertical).lineLimit(3...8)
                }
                Section("连接方式") {
                    Picker("方式", selection: $chat.settings.mode) {
                        ForEach(ConnectionMode.allCases, id: \.self) { Text($0.label).tag($0) }
                    }
                    if chat.settings.mode == .openAI {
                        TextField("接口地址", text: $chat.settings.openAIBaseURL).autocorrectionDisabled()
                        SecureField("API Key", text: $key).onSubmit { chat.apiKey = key }
                        TextField("模型名，例如 openai/gpt-4o-mini", text: $chat.settings.openAIModel).autocorrectionDisabled()
                    }
                }
                Section {
                    Button("清空聊天记录", role: .destructive) { confirmClear = true }
                }
            }
            .navigationTitle("设置")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { chat.apiKey = key; dismiss() } } }
            .onAppear { key = chat.apiKey }
            .confirmationDialog("清空所有聊天记录？", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("清空", role: .destructive) { chat.clear() }
            }
        }
    }
}
