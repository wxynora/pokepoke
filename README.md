# pokepoke

隔着屏幕碰一碰 TA。

pokepoke 是一个安卓 App：放一张照片铺满屏幕，用手、羽毛、软鞭、捏去触碰它，甚至可以把手机贴到嘴边亲一下。每个动作都会变成一句话发给「TA」，TA 会回应你，也会主动求你亲亲、摸摸。TA 可以是内置的离线演示，也可以接上你自己的 AI。

[`ios/`](ios) 里有功能相同的 SwiftUI 版本（支持四种连接方式），可以作为 Swift Package 放进自己的 App。

最新版本：**0.1.3**，在 [Releases](https://github.com/wxynora/pokepoke/releases) 下载 APK（安卓）或 `ios-unsigned.ipa`（iOS）。

**iOS 安装**：IPA 没有签名，需要你自己签名后安装，要求 iOS 17 及以上。用 [Sideloadly](https://sideloadly.io)、AltStore / SideStore 加自己的 Apple ID 签名即可（支持的设备也可以用 TrollStore 直接装）。第一次打开前，要在「设置 → 通用 → VPN 与设备管理」里信任你的 Apple ID，并在「设置 → 隐私与安全性」里打开开发者模式。用免费 Apple ID 签的包 7 天后会失效，需要重新签一次。

> **源码公开，禁止商用。** 本项目采用 [PolyForm Noncommercial 1.0.0](LICENSE) 许可证：可以自由阅读、修改、个人使用和非商业分享；不得用于任何商业目的。这不是 OSI 定义下的「开源」许可证。

## 能做什么

- **图片铺满 + 裁剪 + 多图切换**：从相册选图，拖动缩放裁出想要的画面，可以存多张随时切换。
- **涂抹命名部位**：在图上涂出一块区域、起个名字（比如「左脸颊」），每块区域有自己的颜色，名字直接标在图上。碰到哪里，文案就写哪里。
- **五种道具**：手、羽毛、软鞭、捏和舔。涂过的部位可以捏出形变，两指收拢会判定为用力捏。
- **亲吻识别**：用手机的光线传感器和多点触控来判断是不是嘴唇贴上来了。
- **振动和音效**：每种道具、每种手势有不同的振动节奏；羽毛和软鞭用录好的音效，其余用代码合成，每次音高、音量略有不同。手机静音时不出声。
- **鞭痕和捏红**：软鞭抽过的地方会顺着挥动方向留下一道泛红的鞭痕，并且被抽的部位会弹一下；捏过的地方会泛起一小片红晕。痕迹只出现在涂过的部位上，慢慢浮现，大约 45 秒后淡去。
- **热力图**：每张图记录被碰过的位置，可以看哪里碰得最多、每个部位被碰了几次。只存在本机。
- **待发动作列表**：动作先排队，带道具图标，可以单独删掉，攒够了一起发送。
- **TA 主动求亲亲 / 求摸摸**：TA 会请求你亲亲或摸摸照片上的某个部位，触摸页弹出「TA 想让你亲亲 TA 的左脸颊」。之后每一下触碰都会马上判断：碰对了（亲亲要在那里亲吻；摸摸是用手或捏碰到那里）自动发出去，TA 接着回应；碰错了地方，立刻弹出 TA 事先想好的那句话（比如「不是这里啦」）。TA 只会求你涂过、起过名字的部位。
- **舔一舔**：选「舔」后用一根手指划过照片，透明水痕跟随轨迹，松手后从路径上的多处向下淌，约 17.5 秒淡去。动作可以和其他触碰一起发送。
- **TA 的自触动作**：TA 可以抚摸或捏自己在照片上已标记的部位，照片会局部形变，捏过会留短暂红印。力度和速度各有三档。收到动作时自动切回触摸页，等照片清楚再播放，播完停在触摸页。抚摸沿弧线带动局部，捏会收紧、轻揉再慢慢松开。
- **对话层**：回复一条条弹出成气泡，同侧连续气泡的最后一条有短尾，自动跟随到底部；底部是「继续触碰｜输入框｜发送」。
- **聊天记录**：消息、回复和触碰记录保存在本机（`files/chat/history.json`），重新打开 App 还在；最近的一部分（最多 60 条、约 12000 字）会作为上下文发给在线 AI，让 TA 记得聊过什么。设置里可以清空。

## 连接方式

在 设置 → 连接方式 里选：

| 方式 | 需要填 | 说明 |
|---|---|---|
| 离线演示 | 什么都不用 | 内置几组回复，按你做的动作轮流说；涂过部位后，大约每 4 次回复会求你一次亲亲 / 摸摸。装上就能玩。 |
| OpenAI 兼容接口 | 地址、Key、模型 | 默认填好 [OpenRouter](https://openrouter.ai) 的地址，一个 Key 就能用很多家模型；也可以换成 DeepSeek、本地 Ollama 等任何支持 `/chat/completions`（流式）的服务。涂过的部位会写进系统提示，模型想求亲亲时单独写一行 `【请求】亲亲\|部位\|没碰对时说的话`，这一行不会显示出来。 |
| 自建后端 | 接口地址、Token（可选） | 接进你自己的聊天后端，TA 用你原来的人设、对话和记忆回应。支持异步任务 + 事件流断线续接，也支持直接流式或直接 JSON。协议见 [`docs/custom-backend.md`](docs/custom-backend.md)，里面附了一段可以直接交给 AI 帮你接的说明。后端想让 TA 求亲亲时，在事件流里发一条 `touch_request` 就行。 |
| MCP 桥接 | 桥接地址、配对 Token | 让你常用的 AI 来回应，用它原来的对话和记忆。桥接程序在 [`mcp-bridge/`](mcp-bridge)，按 AI 客户端选跑法：手机上的 Cherry Studio 等本地客户端——桥接跑在同一台手机的 Termux 里（一条命令装好）；claude.ai / Claude App / ChatGPT——一键部署到你自己的 Cloudflare（免费）；也可以跑在电脑或服务器上。见 [`docs/mcp-bridge.md`](docs/mcp-bridge.md)。对话页有绿 / 黄 / 灰状态灯，AI 不在时可以一键唤醒。AI 用 `poke_request_touch` 求亲亲 / 求摸摸。想抚摸或捏自己时，在原有回复参数里另起一行写 `【自触】stroke\|左脸颊\|medium\|slow`，部位从用户画好的位置里选。 |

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

发布版用 `./gradlew :app:assembleRelease`（开启混淆），产物 `app/build/outputs/apk/release/app-release-unsigned.apk` 需要自己用 `zipalign` + `apksigner` 签名。Releases 里的 APK 从 v0.1.2 起用同一个证书签名，可以直接覆盖升级；装过 v0.1.1 的需要先卸载。

iOS 版见 [`ios/README.md`](ios/README.md)。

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
│       ├── TouchRequest.kt       # TA 主动求亲亲 / 求摸摸：请求、判定、【请求】行解析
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
├── ios/                          # SwiftUI 版：PokepokeKit（逻辑与连接）+ PokepokeUI（触摸页）+ 示例 App
├── mcp-bridge/                   # MCP 桥接（Termux / Cloudflare Workers / Node，自己部署）
└── docs/                         # 自建后端协议、MCP 桥接说明
```

`core` 不依赖安卓。iOS 版的 `PokepokeKit` 是同一套逻辑和协议的 Swift 版本，两边的数据格式和接口完全一致。

## 还没做的

- iOS 版还没在 iPhone 真机上试过，界面部分靠 GitHub 上的 CI 编译检查；没有上架
- 自建后端和 MCP 桥接还没在真实环境里长时间跑过；唤醒链接在各家官方 App 里能否预填因版本而异
- 求亲亲 / 求摸摸还没让真实的 Claude、ChatGPT 或自建后端长时间用过
- 完整文档

## 第三方资源

- 标题字体：[Noto Serif SC](https://github.com/notofonts/noto-cjk)（裁剪为常用字子集），SIL Open Font License 1.1，见 [`third_party/NotoSerifSC-OFL.txt`](third_party/NotoSerifSC-OFL.txt)。
- 部分音效（羽毛、软鞭）由 ElevenLabs 生成。
- MCP 桥接用到 [MCP TypeScript SDK](https://github.com/modelcontextprotocol/typescript-sdk)（MIT）和 zod（MIT）。
- 磨砂玻璃效果：[Kyant0/backdrop](https://github.com/Kyant0/AndroidLiquidGlass)，Apache License 2.0。

## 许可证

[PolyForm Noncommercial 1.0.0](LICENSE)。Copyright (c) 2026 wxynora。
