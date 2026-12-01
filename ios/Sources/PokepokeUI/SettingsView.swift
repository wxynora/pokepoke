import SwiftUI
import PokepokeKit

/// Names, persona and how replies are produced. Same fields and wording as Android's settings page.
public struct SettingsView: View {
    @ObservedObject var chat: ChatModel
    @Environment(\.dismiss) private var dismiss
    @State private var apiKey = ""
    @State private var backendToken = ""
    @State private var mcpToken = ""
    @State private var confirmClear = false
    @State private var cleared = false
    @State private var testResult: String?
    @State private var testing = false

    public init(chat: ChatModel) { self.chat = chat }

    public var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("角色名（默认 TA）", text: $chat.settings.names.character)
                    TextField("你的名字（默认 我）", text: $chat.settings.names.user)
                } header: { Text("名字") } footer: {
                    let n = chat.settings.effectiveNames
                    Text("文案里会用这两个名字，比如「\(n.user)用指尖碰了一下\(n.character)的脸」")
                }
                Section {
                    TextField("你是谁、什么性格、和对方是什么关系…", text: $chat.settings.persona, axis: .vertical).lineLimit(3...8)
                } header: { Text("人设") } footer: {
                    Text(chat.settings.mode == .customBackend || chat.settings.mode == .mcpBridge
                         ? "这种连接用的是对方原来的人设和记忆，这里的人设不会发过去。"
                         : "会作为系统提示发给 AI。离线演示不使用它。")
                }
                connectionSection
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(cleared ? "已清空这台手机上的聊天记录" : "保存在这台手机上，重新打开 App 也还在")
                            .font(.system(size: 13, design: .serif)).foregroundStyle(.primary.opacity(0.75)).lineSpacing(4)
                        Text("最近的一部分记录会随每次请求发给 AI，让 TA 记得聊过什么。").font(.footnote).foregroundStyle(.secondary)
                        HStack {
                            Spacer()
                            Button(cleared ? "已清空" : "清空聊天记录") { confirmClear = true }
                                .buttonStyle(GlassChip(accent: Glass.accent, fontSize: 13))
                                .disabled(cleared)
                        }
                        .padding(.top, 4)
                    }
                    .padding(.vertical, 4)
                } header: { Text("聊天记录") }
            }
            .navigationTitle("设置")
            .scrollContentBackground(.hidden)
            .background(
                LinearGradient(colors: [Color(red: 0.16, green: 0.09, blue: 0.16), Color(red: 0.08, green: 0.05, blue: 0.11)], startPoint: .top, endPoint: .bottom)
                    .overlay(RadialGradient(colors: [Glass.accent.opacity(0.18), .clear], center: .topTrailing, startRadius: 0, endRadius: 420))
                    .ignoresSafeArea()
            )
            .listRowBackground(Glass.wash)
            .listRowSeparator(.hidden)
            .tint(Glass.accent)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { commit(); dismiss() } } }
            .onAppear {
                apiKey = chat.apiKey
                backendToken = chat.backendToken
                mcpToken = chat.mcpToken
            }
            .onDisappear(perform: commit)
            .onChange(of: chat.settings.mode) { _ in testResult = nil }
            .confirmationDialog("清空聊天记录？", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("清空", role: .destructive) { chat.clear(); cleared = true }
            } message: {
                Text("所有消息和触碰记录都会从这台手机上删掉，TA 也不会再记得之前聊过的内容。不能恢复。")
            }
        }
    }

    @ViewBuilder private var connectionSection: some View {
        Section {
            Picker("方式", selection: $chat.settings.mode) {
                ForEach(ConnectionMode.allCases, id: \.self) { Text($0.label).tag($0) }
            }
            switch chat.settings.mode {
            case .offline:
                EmptyView()
            case .openAI:
                TextField("接口地址", text: $chat.settings.openAIBaseURL).urlInput()
                if chat.settings.openAIBaseURL != PokepokeSettings.openRouterURL {
                    Button("换回 OpenRouter 地址") { chat.settings.openAIBaseURL = PokepokeSettings.openRouterURL }
                }
                TextField("模型，比如 deepseek/deepseek-chat", text: $chat.settings.openAIModel).plainInput()
                SecureField("API Key（sk-…）", text: $apiKey)
            case .customBackend:
                TextField("https://your-server.example.com/pokepoke", text: $chat.settings.backendURL).urlInput()
                if isPublicHTTP(chat.settings.backendURL) {
                    warning("这是明文 http 地址，Token 和聊天内容会不加密地传过去，建议换成 https。")
                }
                SecureField("Token（没有就留空）", text: $backendToken)
                LabeledContent("Token 放在哪个请求头") {
                    TextField("Authorization", text: $chat.settings.backendAuthHeader).plainInput().multilineTextAlignment(.trailing)
                }
                LabeledContent("会话") {
                    TextField(mainSession, text: $chat.settings.backendSessionID).plainInput().multilineTextAlignment(.trailing)
                }
            case .mcpBridge:
                TextField("http://127.0.0.1:8787", text: $chat.settings.mcpBridgeURL).urlInput()
                if isPublicHTTP(chat.settings.mcpBridgeURL) {
                    warning("这是明文 http 地址，配对 Token 会不加密地传过去，建议换成 https。")
                }
                SecureField("配对 Token（启动桥接时打印的 Token）", text: $mcpToken)
                HStack(spacing: 12) {
                    Toggle("Claude", isOn: wakeBinding("claude"))
                    Toggle("ChatGPT", isOn: wakeBinding("gpt"))
                }
                .tint(Glass.accent)
            }
            if chat.settings.mode != .offline {
                Button {
                    runTest()
                } label: {
                    HStack {
                        Text("测试连接")
                        if testing { Spacer(); ProgressView() }
                    }
                }
                .disabled(testing)
                if let testResult {
                    Text(testResult).font(.footnote).foregroundStyle(.secondary).textSelection(.enabled)
                }
            }
        } header: { Text("连接方式") } footer: {
            Text(hint)
        }
    }

    private var hint: String {
        switch chat.settings.mode {
        case .offline:
            "不联网，不需要任何 Key。想让 TA 真的回答你，换成下面几种之一。"
        case .openAI:
            "默认是 OpenRouter：在 openrouter.ai 创建 Key，模型名照它网站上的写（「厂商/模型」）。也可以换成任何兼容的地址，填到 /v1 为止，请求发往 …/chat/completions；本地模型（如 Ollama）可以不填 Key。Key 只保存在这台手机的钥匙串里。"
        case .customBackend:
            "地址是你后端给 pokepoke 的根路径（可以带 ?key=… 这类参数），App 会在后面拼 /events、/jobs/…。请求头默认是 Authorization: Bearer <Token>，也可以改成 X-API-Key 之类。会话默认 main，就是你原来的主对话和记忆；只有想单独开一间时才改。协议说明见项目里的 docs/custom-backend.md。"
        case .mcpBridge:
            "桥接是项目里的 mcp-bridge，是一个独立的小程序，没有任何官方托管。用 claude.ai / ChatGPT 时，部署到你自己的 Cloudflare，这里填部署后的网址（不带 /mcp）；桥接跑在局域网电脑上时填那台电脑的地址。Token 填桥接打印或部署时设的配对 Token。然后在 AI 客户端里接上这个 MCP，对它说「来 pokepoke 陪我」。步骤见项目里的 docs/mcp-bridge.md。"
        }
    }

    private func wakeBinding(_ target: String) -> Binding<Bool> {
        Binding(
            get: { chat.settings.mcpWakeTargets.contains(target) },
            set: { enabled in
                if enabled, !chat.settings.mcpWakeTargets.contains(target) { chat.settings.mcpWakeTargets.append(target) }
                if !enabled { chat.settings.mcpWakeTargets.removeAll { $0 == target } }
            }
        )
    }

    private func warning(_ text: String) -> some View {
        Text(text).font(.footnote).foregroundStyle(Color(red: 1, green: 0.71, blue: 0.67))
    }

    /// Saves the secrets to the Keychain and restarts the streams the mode needs.
    private func commit() {
        if chat.apiKey != apiKey { chat.apiKey = apiKey }
        if chat.backendToken != backendToken { chat.backendToken = backendToken }
        if chat.mcpToken != mcpToken { chat.mcpToken = mcpToken }
        chat.applySettings()
    }

    private func runTest() {
        commit()
        testing = true
        testResult = "正在发送测试请求…"
        Task {
            testResult = await chat.testConnection()
            testing = false
        }
    }
}

/// LAN, Tailscale and localhost addresses, where plain http is reasonable.
func isPublicHTTP(_ url: String) -> Bool {
    let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard trimmed.hasPrefix("http://") else { return false }
    let host = trimmed.dropFirst(7).split(whereSeparator: { "/?:".contains($0) }).first.map(String.init) ?? ""
    if host.isEmpty || host == "localhost" || host.hasSuffix(".local") || host.hasSuffix(".ts.net") { return false }
    let parts = host.split(separator: ".").compactMap { Int($0) }
    guard parts.count == 4 else { return true }
    let isPrivate = parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && (16...31).contains(parts[1])) || (parts[0] == 100 && (64...127).contains(parts[1]))
    return !isPrivate
}

private extension View {
    func plainInput() -> some View {
        #if os(iOS)
        return self.autocorrectionDisabled().textInputAutocapitalization(.never)
        #else
        return self.autocorrectionDisabled()
        #endif
    }

    func urlInput() -> some View {
        #if os(iOS)
        return plainInput().keyboardType(.URL)
        #else
        return plainInput()
        #endif
    }
}
