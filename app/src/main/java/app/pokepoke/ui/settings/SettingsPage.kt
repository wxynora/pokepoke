package app.pokepoke.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.connect.CustomBackendConnector
import app.pokepoke.connect.McpBridgeClient
import app.pokepoke.connect.OpenAiConnector
import app.pokepoke.core.MAIN_SESSION
import app.pokepoke.core.TurnItem
import app.pokepoke.core.TurnPayload
import app.pokepoke.core.newId
import app.pokepoke.core.ChatRequest
import app.pokepoke.core.ChatTurn
import app.pokepoke.core.TurnRole
import app.pokepoke.core.buildSystemPrompt
import app.pokepoke.data.ConnectionMode
import app.pokepoke.data.Settings
import app.pokepoke.ui.GlassChipButton
import app.pokepoke.ui.GlassPill
import app.pokepoke.ui.GlassTextButton
import app.pokepoke.ui.IconAction
import app.pokepoke.ui.Ink
import app.pokepoke.ui.LineIcon
import app.pokepoke.ui.Pink
import app.pokepoke.ui.Rose
import app.pokepoke.ui.drawSpark
import app.pokepoke.ui.glassFrame
import app.pokepoke.ui.leaning
import app.pokepoke.ui.display
import app.pokepoke.ui.ProvideGlassBackdrop
import androidx.compose.ui.geometry.Offset
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import app.pokepoke.ui.touch.pressScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Names, persona and how the character answers. Saved when leaving the page. */
@Composable
fun SettingsPage(initial: Settings, onDone: (Settings) -> Unit, onClearChat: () -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testJob by remember { mutableStateOf<Job?>(null) }
    var cleared by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val leave = { testJob?.cancel(); onDone(draft) }
    BackHandler(onBack = leave)

    fun runTest() {
        testJob?.cancel()
        testResult = "正在发送测试请求…"
        val current = draft
        testJob = scope.launch {
            testResult = try {
                val connector = when (current.mode) {
                    ConnectionMode.OPENAI -> OpenAiConnector(current.openAiBaseUrl, current.openAiKey, current.openAiModel)
                    else -> null
                }
                val probe = TurnPayload(
                    requestId = "ping_${newId()}",
                    sessionId = current.backendSessionId.trim().ifEmpty { MAIN_SESSION },
                    sentAtMillis = System.currentTimeMillis(),
                    names = current.names,
                    items = listOf(TurnItem.Text("（pokepoke 连接测试，不用记住）")),
                )
                when {
                    current.mode == ConnectionMode.MCP -> McpBridgeClient(current.mcpBridgeUrl, current.mcpToken).ping()
                    current.mode == ConnectionMode.WEBHOOK -> CustomBackendConnector(current.backend).diagnose(probe).joinToString("\n")
                    connector == null -> "这种方式不需要测试"
                    else -> {
                        val request = ChatRequest(buildSystemPrompt(current.personaConfig), listOf(ChatTurn(TurnRole.USER, "（测试）用一句话打个招呼")))
                        "收到：" + connector.reply(request, probe) {}.trim().take(80)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                "失败：${error.message ?: error.javaClass.simpleName}"
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Color(0xFF2B2030),
            shape = RoundedCornerShape(2.dp),
            title = { Text("清空聊天记录？", style = display(18.sp, Ink)) },
            text = { Text("所有消息和触碰记录都会从这台手机上删掉，TA 也不会再记得之前聊过的内容。不能恢复。", color = Ink.copy(alpha = .8f)) },
            confirmButton = {
                GlassTextButton("清空", {
                    onClearChat()
                    cleared = true
                    confirmClear = false
                }, color = Pink)
            },
            dismissButton = { GlassTextButton("取消", { confirmClear = false }) },
        )
    }

    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize().background(Color(0xFF19121D))) {
        // Soft glows for the glass to frost: without something behind it, blur has nothing to show.
        Canvas(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            drawRect(Brush.radialGradient(listOf(Color(0xFF3E2638), Color(0xFF19121D)), center = Offset(size.width * .5f, size.height * .3f), radius = size.maxDimension * .7f))
            drawCircle(Brush.radialGradient(listOf(Color(0x99B25D86), Color.Transparent), center = Offset(size.width * .85f, size.height * .18f), radius = size.width * .55f), size.width * .55f, Offset(size.width * .85f, size.height * .18f))
            drawCircle(Brush.radialGradient(listOf(Color(0x806B4A8C), Color.Transparent), center = Offset(size.width * .1f, size.height * .55f), radius = size.width * .6f), size.width * .6f, Offset(size.width * .1f, size.height * .55f))
            drawCircle(Brush.radialGradient(listOf(Color(0x66E8A27C), Color.Transparent), center = Offset(size.width * .7f, size.height * .9f), radius = size.width * .5f), size.width * .5f, Offset(size.width * .7f, size.height * .9f))
        }
        ProvideGlassBackdrop(backdrop) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .statusBarsPadding().displayCutoutPadding().navigationBarsPadding().imePadding()
                .padding(horizontal = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.widthIn(max = 620.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconAction(LineIcon.ChevronLeft, "返回", leave)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text("设置", style = display(18.sp, Ink, 4.sp)) }
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(8.dp))

            Section("名字") {
                Field("角色名", draft.characterName, "TA") { draft = draft.copy(characterName = it) }
                Field("你的名字", draft.userName, "我") { draft = draft.copy(userName = it) }
                Hint("文案里会用这两个名字，比如「${draft.names.user}用指尖碰了一下${draft.names.character}的脸」")
            }

            Section("人设") {
                Field("人设提示词", draft.persona, "你是谁、什么性格、和对方是什么关系…", singleLine = false) { draft = draft.copy(persona = it) }
                Hint(
                    if (draft.mode == ConnectionMode.WEBHOOK || draft.mode == ConnectionMode.MCP) "这种连接用的是对方原来的人设和记忆，这里的人设不会发过去。"
                    else "会作为系统提示发给 AI。离线演示不使用它。",
                )
            }

            Section("连接方式") {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ConnectionMode.entries.forEach { mode ->
                        ModeRow(mode, selected = draft.mode == mode) {
                            if (mode.available) { draft = draft.copy(mode = mode); testResult = null }
                        }
                    }
                }
                when (draft.mode) {
                    ConnectionMode.OFFLINE -> Hint("不联网，不需要任何 Key。想让 TA 真的回答你，换成下面两种之一。")
                    ConnectionMode.OPENAI -> {
                        Field("接口地址", draft.openAiBaseUrl, Settings.OPENROUTER_URL, keyboard = KeyboardType.Uri) { draft = draft.copy(openAiBaseUrl = it) }
                        if (draft.openAiBaseUrl.trim().trimEnd('/') != Settings.OPENROUTER_URL) {
                            GlassTextButton("换回 OpenRouter 地址", { draft = draft.copy(openAiBaseUrl = Settings.OPENROUTER_URL) })
                        }
                        Field("模型", draft.openAiModel, "比如 deepseek/deepseek-chat") { draft = draft.copy(openAiModel = it) }
                        Field("API Key", draft.openAiKey, "sk-…", secret = true) { draft = draft.copy(openAiKey = it) }
                        Hint("默认是 OpenRouter：在 openrouter.ai 创建 Key，模型名照它网站上的写（「厂商/模型」）。也可以换成任何兼容的地址，填到 /v1 为止，请求发往 …/chat/completions；本地模型（如 Ollama）可以不填 Key。")
                    }
                    ConnectionMode.WEBHOOK -> {
                        Field("接口地址", draft.backendUrl, "https://your-server.example.com/pokepoke", keyboard = KeyboardType.Uri) { draft = draft.copy(backendUrl = it) }
                        val url = draft.backendUrl.trim()
                        if (url.startsWith("http://") && !isPrivateHost(url)) {
                            Text("这是明文 http 地址，Token 和聊天内容会不加密地传过去，建议换成 https。", style = leaning(12.sp, Color(0xFFFFB4AB)))
                        }
                        Field("Token", draft.backendToken, "没有就留空", secret = true) { draft = draft.copy(backendToken = it) }
                        Field("Token 放在哪个请求头", draft.backendAuthHeader, "Authorization") { draft = draft.copy(backendAuthHeader = it) }
                        Field("会话", draft.backendSessionId, MAIN_SESSION) { draft = draft.copy(backendSessionId = it) }
                        Hint("地址是你后端给 pokepoke 的根路径（可以带 ?key=… 这类参数），App 会在后面拼 /events、/jobs/…。请求头默认是 Authorization: Bearer <Token>，也可以改成 X-API-Key 之类。会话默认 main，就是你原来的主对话和记忆；只有想单独开一间时才改。协议说明见项目里的 docs/custom-backend.md。")
                    }
                    ConnectionMode.MCP -> {
                        Field("桥接地址", draft.mcpBridgeUrl, "http://127.0.0.1:8787", keyboard = KeyboardType.Uri) { draft = draft.copy(mcpBridgeUrl = it) }
                        val url = draft.mcpBridgeUrl.trim()
                        if (url.startsWith("http://") && !isPrivateHost(url)) {
                            Text("这是明文 http 地址，配对 Token 会不加密地传过去，建议换成 https。", style = leaning(12.sp, Color(0xFFFFB4AB)))
                        }
                        Field("配对 Token", draft.mcpToken, "启动桥接时打印的 Token", secret = true) { draft = draft.copy(mcpToken = it) }
                        Hint("桥接是项目里的 mcp-bridge，是一个独立的小程序，没有任何官方托管。和 Cherry Studio 等装在同一台手机上时，在 Termux 里运行它，这里填 http://127.0.0.1:8787；用 claude.ai / ChatGPT 时，部署到你自己的 Cloudflare，这里填部署后的网址（不带 /mcp）。Token 填桥接打印或部署时设的配对 Token。然后在 AI 客户端里接上这个 MCP，对它说「来 pokepoke 陪我」。步骤见项目里的 docs/mcp-bridge.md。")
                    }
                }
                if (draft.mode != ConnectionMode.OFFLINE) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                        GlassPill("测试连接", onClick = ::runTest)
                    }
                    testResult?.let { Text(it, style = leaning(12.sp, Ink.copy(alpha = .75f))) }
                }
                Hint("API Key 只保存在这台手机上，用系统密钥库加密。请求从手机直接发往你填的服务。")
            }

            Section("聊天记录") {
                Text(
                    if (cleared) "已清空这台手机上的聊天记录" else "保存在这台手机上，重新打开 App 也还在",
                    style = leaning(13.sp, Ink.copy(alpha = .75f)),
                    lineHeight = 19.sp,
                )
                Hint("最近的一部分记录会随每次请求发给 AI，让 TA 记得聊过什么。")
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassChipButton(
                        label = if (cleared) "已清空" else "清空聊天记录",
                        onClick = { confirmClear = true },
                        enabled = !cleared,
                        accent = Pink,
                        textColor = Pink,
                        fontSize = 13.sp,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        }
    }
}

/** LAN, Tailscale and localhost addresses, where plain http is reasonable. */
private fun isPrivateHost(url: String): Boolean {
    val host = url.removePrefix("http://").substringBefore('/').substringBefore('?').substringBefore(':')
    if (host == "localhost" || host.endsWith(".local") || host.endsWith(".ts.net")) return true
    val parts = host.split('.').mapNotNull { it.toIntOrNull() }
    if (parts.size != 4) return false
    return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 100 && parts[1] in 64..127)
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(vertical = 8.dp)
            .glassFrame().padding(start = 20.dp, end = 18.dp, top = 26.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = display(15.sp, Rose, 3.sp))
        content()
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = leaning(12.sp, Ink.copy(alpha = .5f)), lineHeight = 17.sp)

@Composable
private fun Field(
    label: String,
    value: String,
    placeholder: String,
    singleLine: Boolean = true,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    var reveal by remember { mutableStateOf(false) }
    Column {
        Text(label, style = leaning(11.sp, Ink.copy(alpha = .55f), 1.sp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                textStyle = TextStyle(color = Ink, fontSize = 15.sp, lineHeight = 21.sp),
                cursorBrush = SolidColor(Rose),
                visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard),
                modifier = Modifier.weight(1f).padding(top = 2.dp),
                decorationBox = { inner ->
                    Column {
                        Box(Modifier.padding(vertical = 8.dp).heightIn(min = if (singleLine) 0.dp else 72.dp)) {
                            if (value.isEmpty()) Text(placeholder, style = leaning(15.sp, Ink.copy(alpha = .3f)))
                            inner()
                        }
                        Box(Modifier.fillMaxWidth().height(.6.dp).background(Brush.horizontalGradient(listOf(Rose.copy(alpha = .9f), Rose.copy(alpha = .1f)))))
                    }
                },
            )
            if (secret && value.isNotEmpty()) GlassTextButton(if (reveal) "隐藏" else "显示", { reveal = !reveal })
        }
    }
}

/** One connection option: a star that fills in when chosen, the name, and one line of explanation. */
@Composable
private fun ModeRow(mode: ConnectionMode, selected: Boolean, onSelect: () -> Unit) {
    val dim = if (mode.available) 1f else .45f
    val interaction = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (selected) Rose.copy(alpha = .85f) else Color.Transparent, tween(200), label = "mode-edge")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).pressScale(interaction, .98f)
            .background(if (selected) Pink.copy(alpha = .1f) else Color.White.copy(alpha = .03f))
            .border(.6.dp, edge)
            .selectable(selected, enabled = mode.available, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(14.dp)) {
            drawSpark(center, size.minDimension / 2, if (selected) Rose else Ink.copy(alpha = .25f * dim))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(mode.label, style = leaning(14.sp, if (selected) Ink else Ink.copy(alpha = .75f * dim), 1.sp))
            Text(mode.hint, style = leaning(11.sp, Ink.copy(alpha = .45f * dim)))
        }
        if (!mode.available) {
            Text("即将推出", Modifier.border(.6.dp, Rose.copy(alpha = .45f)).padding(horizontal = 6.dp, vertical = 2.dp), style = leaning(10.sp, Rose.copy(alpha = .8f), 1.sp))
        }
    }
}
