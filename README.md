# pokepoke

隔着屏幕碰一碰 TA。

pokepoke 是一个安卓 App：放一张照片铺满屏幕，用手、羽毛、软鞭、捏去触碰它，甚至可以把手机贴到嘴边亲一下。每个动作都会变成一句话发给「TA」，TA 会回应你。TA 可以是内置的离线演示，也可以接上你自己的 AI。

> **源码公开，禁止商用。** 本项目采用 [PolyForm Noncommercial 1.0.0](LICENSE) 许可证：可以自由阅读、修改、个人使用和非商业分享；不得用于任何商业目的。这不是 OSI 定义下的「开源」许可证。

## 能做什么

- **图片铺满 + 裁剪 + 多图切换**：从相册选图，拖动缩放裁出想要的画面，可以存多张随时切换。
- **涂抹命名部位**：在图上涂出一块区域、起个名字（比如「左脸颊」），每块区域有自己的颜色，名字直接标在图上。碰到哪里，文案就写哪里。
- **四种道具**：手（点、按住、抚过）、羽毛（扫过时有细碎振动）、软鞭（松手时抽下去）、捏（两指收拢是用力捏，涂过的区域会像果冻一样被捏变形）。
- **亲吻识别**：用手机的光线传感器和多点触控来判断是不是嘴唇贴上来了。
- **振动和音效**：每种道具、每种手势有不同的振动节奏；羽毛和软鞭用录好的音效，其余用代码合成，每次音高、音量略有不同。手机静音时不出声。
- **鞭痕和捏红**：软鞭抽过的地方会顺着挥动方向留下一道泛红的鞭痕，并且被抽的部位会弹一下；捏过的地方会泛起一小片红晕。痕迹只出现在涂过的部位上，慢慢浮现，大约 45 秒后淡去。
- **热力图**：每张图记录被碰过的位置，可以看哪里碰得最多、每个部位被碰了几次。只存在本机。
- **待发动作列表**：动作先排队，带道具图标，可以单独删掉，攒够了一起发送。
- **对话层**：回复一条条弹出成气泡，自动跟随到底部；底部是「继续触碰｜输入框｜发送」。
- **聊天记录**：消息、回复和触碰记录保存在本机（`files/chat/history.json`），重新打开 App 还在；最近的一部分（最多 60 条、约 12000 字）会作为上下文发给在线 AI，让 TA 记得聊过什么。设置里可以清空。

## 连接方式

在 设置 → 连接方式 里选：

| 方式 | 需要填 | 说明 |
|---|---|---|
| 离线演示 | 什么都不用 | 内置几组回复，按你做的动作轮流说。装上就能玩。 |
| OpenAI 兼容接口 | 地址、Key、模型 | 默认填好 [OpenRouter](https://openrouter.ai) 的地址，一个 Key 就能用很多家模型；也可以换成 DeepSeek、本地 Ollama 等任何支持 `/chat/completions`（流式）的服务。 |
| 自建后端 | 接口地址、Token（可选） | 接进你自己的聊天后端，TA 用你原来的人设、对话和记忆回应。支持异步任务 + 事件流断线续接，也支持直接流式或直接 JSON。协议见 [`docs/custom-backend.md`](docs/custom-backend.md)，里面附了一段可以直接交给 AI 帮你接的说明。 |
| MCP 桥接 | 桥接地址、配对 Token | 让你常用的 AI 来回应，用它原来的对话和记忆。桥接程序在 [`mcp-bridge/`](mcp-bridge)，按 AI 客户端选跑法：手机上的 Cherry Studio 等本地客户端——桥接跑在同一台手机的 Termux 里（一条命令装好）；claude.ai / Claude App / ChatGPT——一键部署到你自己的 Cloudflare（免费）；也可以跑在电脑或服务器上。见 [`docs/mcp-bridge.md`](docs/mcp-bridge.md)。对话页有绿 / 黄 / 灰状态灯，AI 不在时可以一键唤醒。 |

API Key 用安卓系统密钥库（Android Keystore）里的 AES 密钥加密后保存在本机，App 关闭了云备份和设备迁移。请求从手机直接发往你填写的服务，没有任何中转服务器。

角色名、你的名字和人设提示词也在设置里改，所有文案都会用你填的名字。

## 亲吻识别是怎么做到的

手机没有「嘴唇传感器」，所以只能从嘴唇和指尖的不同之处去推断：

1. **光线突然变暗**：脸凑近屏幕时会挡住听筒旁边的光线传感器。判断标准不是「降到 0」（白天很少到 0），而是「降到刚才最亮读数的 10% 以下」。参考亮度取最近 1.5 秒里最亮的一次，这样脸慢慢靠近、分几次变暗也算。有的手机传感器会晚到约 0.5 秒才报告，所以松开后还会等一小会儿。
2. **多个触点**：嘴唇通常会同时压出两个或更多触点，间距大约 12–22 毫米（按屏幕实际物理尺寸换算）。
3. **软的，不是硬的**：一只手的两根手指一起移动时，它们之间的相对位置几乎不变；嘴唇是软的，两个触点之间会有 0.15–3 毫米的相对挪动。有时还会出现三个触点排成一条短线（上唇、下唇、中间）。
4. **接近传感器**：如果有，贴近时它也会给出「近」的信号作为辅助证据。

满足「多个触点 + 形状像嘴唇」，或者「多个触点 + 接触时光线骤暗」，就判定为亲吻。所有阈值都是在少数几台手机上试出来的经验值，换一台手机可能需要调整，代码在 [`core/.../Kiss.kt`](core/src/commonMain/kotlin/app/pokepoke/core/Kiss.kt)。

## 构建

需要 JDK 17+ 和 Android SDK（compileSdk 36）。

```bash
./gradlew :app:assembleDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。最低支持 Android 8.0（API 26）。

## 目录结构

```
pokepoke/
├── core/                         # 与平台无关的 Kotlin Multiplatform 模块（目前只有 JVM 目标）
│   └── src/commonMain/kotlin/app/pokepoke/core/
│       ├── Geometry.kt           # 归一化坐标、图片铺满时的位置
│       ├── Touch.kt              # 手势、道具、动作文案、点/按/抚的判定
│       ├── Kiss.kt               # 亲吻识别
│       ├── Region.kt             # 涂抹出来的部位和命中判断
│       ├── Heatmap.kt            # 热力图网格、部位排行
│       ├── Chat.kt               # 对话条目、系统提示、连接方式接口
│       └── OfflineDemo.kt        # 离线演示
├── app/                          # 安卓 App（Jetpack Compose）
    └── src/main/java/app/pokepoke/
        ├── MainActivity.kt
        ├── ChatController.kt     # 发送动作/文字、流式接收回复
        ├── connect/              # OpenAI 兼容、自建后端、MCP 桥接
        ├── data/                 # 设置（含加密 Key）、聊天记录、图片/部位/热力图存储
        └── ui/
            ├── Glass.kt          # 玻璃面板、线条图标、按钮
            ├── touch/            # 触摸页、道具栏、振动/音效/形变、裁剪、对话层
            └── settings/         # 设置页
├── mcp-bridge/                   # MCP 桥接（Termux / Cloudflare Workers / Node，自己部署）
└── docs/                         # 自建后端协议、MCP 桥接说明
```

`core` 不依赖安卓，以后加 iOS 时可以直接给它增加 iOS 目标复用。

## 还没做的

- iOS 版（`ios/` 里是实验中的 SwiftUI 版本，功能还不全）
- 自建后端和 MCP 桥接还没在真实环境里长时间跑过；唤醒链接在各家官方 App 里能否预填因版本而异
- 完整文档

## 第三方资源

- 标题字体：[Noto Serif SC](https://github.com/notofonts/noto-cjk)（裁剪为常用字子集），SIL Open Font License 1.1，见 [`third_party/NotoSerifSC-OFL.txt`](third_party/NotoSerifSC-OFL.txt)。
- 部分音效（羽毛、软鞭）由 ElevenLabs 生成。
- MCP 桥接用到 [MCP TypeScript SDK](https://github.com/modelcontextprotocol/typescript-sdk)（MIT）和 zod（MIT）。
- 磨砂玻璃效果：[Kyant0/backdrop](https://github.com/Kyant0/AndroidLiquidGlass)，Apache License 2.0。

## 许可证

[PolyForm Noncommercial 1.0.0](LICENSE)。Copyright (c) 2026 wxynora。
