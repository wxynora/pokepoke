# MCP 桥接：让 Claude、ChatGPT 来回应

桥接（`mcp-bridge/`）一边是给 AI 用的 MCP 服务，一边是给手机 pokepoke 用的接口。接上以后，你在 claude.ai（网页或手机 App）、ChatGPT 里和 TA 聊，TA 用原来的对话和记忆回应；你在 pokepoke 里碰 TA、打字，回复也出现在 pokepoke 里。

```text
AI 客户端 ──MCP──▶ 桥接 ◀──HTTP── pokepoke
```

桥接是一个独立的小程序，不在 pokepoke 里面。按你用的 AI 客户端选一种跑法：

| 你用的 AI | 桥接放在哪 | 看这一节 |
|---|---|---|
| 手机上的 Cherry Studio 等本地客户端 | 同一台手机的 Termux 里 | [在手机上跑（Termux）](#在手机上跑termux) |
| claude.ai 网页 / Claude 手机 App / ChatGPT | 你自己的 Cloudflare（它们需要公网 https 地址） | [一键部署到 Cloudflare](#一键部署到-cloudflare官方-app-用) |
| 电脑上的客户端，或想自己管服务器 | 电脑 / 服务器 | [电脑或服务器（Node）](#电脑或服务器node) |

项目不托管任何服务：桥接跑在你自己的手机、账号或机器上，Token 也只有你知道。

## 在手机上跑（Termux）

适合和 Cherry Studio 这类本地 AI 客户端装在同一台手机上：AI 客户端、桥接和 pokepoke 都在手机里，经 `127.0.0.1` 互相连，不用电脑，也不经过任何服务器。

**1. 装好并启动桥接**

装 [Termux](https://termux.dev)（建议从 F-Droid 或它的 GitHub 下载，应用商店里的旧版不再更新），打开后粘贴：

```bash
pkg install -y nodejs git && git clone https://github.com/wxynora/pokepoke.git pokepoke && cd pokepoke/mcp-bridge && sh scripts/termux.sh
```

脚本会安装运行所需的依赖（只装运行用的，不装 Cloudflare 工具）、编译、开启防休眠（`termux-wake-lock`），然后在 `127.0.0.1:8787` 启动，并打印配对 Token 和 MCP 地址。Token 存在 `~/.pokepoke-bridge/token`，之后重启不变。

以后再启动只要：

```bash
cd ~/pokepoke/mcp-bridge && sh scripts/termux.sh
```

**2. 接进 Cherry Studio**

设置 → MCP 服务器 → 添加，类型选 **Streamable HTTP**（可流式传输的 HTTP），URL 填：

```text
http://127.0.0.1:8787/mcp?key=<你的 Token>
```

也可以 URL 只填 `http://127.0.0.1:8787/mcp`，在请求头里加 `Authorization: Bearer <你的 Token>`。如果它有工具调用超时的设置，设到 60 秒以上。然后在对话里启用这个 MCP 服务器。

**3. 接进 pokepoke**

设置 → 连接方式 → MCP 桥接：地址 `http://127.0.0.1:8787`，Token 填同一个。点「测试连接」看到「通」，再回到 Cherry Studio 说一句「来 pokepoke 陪我」。

**让它别被系统杀掉**

- 在系统设置里把 Termux 的电池优化设为「不限制」，允许自启动 / 后台运行；小米等系统上还可以在最近任务里把 Termux 锁住。
- 桥接运行时 Termux 通知栏会显示 wake lock；不用了在 Termux 里按 `Ctrl+C` 停止，再运行 `termux-wake-unlock`。
- Android 12 以后系统可能会清理 Termux 的后台进程（「phantom process」限制）。如果桥接隔一阵就消失，可以在开发者选项里关闭「停用子进程限制」相关选项（各系统叫法不同），或用电脑执行 `adb shell device_config put activity_manager max_phantom_processes 2147483647`。

claude.ai、ChatGPT 这些官方 App 连不到手机里的 `127.0.0.1`。想用它们，看下一节；或者在 Termux 里再装 `cloudflared`（`pkg install cloudflared`），运行 `cloudflared tunnel --url http://localhost:8787`，把它给出的 `https://….trycloudflare.com` 加 `/mcp?key=<Token>` 填进连接器（这个临时地址每次重启都会变）。

## 一键部署到 Cloudflare（官方 App 用）

claude.ai 网页、Claude 手机 App、ChatGPT 要从公网访问桥接，所以需要一个公网 https 地址。把桥接部署到你自己的 Cloudflare 账号（免费套餐即可），不需要自己的电脑。

**1. 部署**

点这个按钮（需要一个免费的 Cloudflare 账号）：

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/wxynora/pokepoke/tree/main/mcp-bridge)

部署过程中会让你填 **`POKEPOKE_TOKEN`**：这是配对 Token，填一串足够长的随机字符，手机和 AI 都要用它。可以用密码管理器生成，或在终端里：

```bash
openssl rand -hex 24
```

部署完成后会得到一个地址，形如 `https://pokepoke-bridge.<你的子域>.workers.dev`。打开它看到 `pokepoke bridge is running` 就说明好了。

**2. 接进 Claude**

claude.ai → 设置 → Connectors（连接器）→ 添加自定义连接器，URL 填：

```text
https://pokepoke-bridge.<你的子域>.workers.dev/mcp?key=<你的 Token>
```

Token 放在网址里，是因为自定义连接器不能设置请求头。手机上的 Claude App 用的是同一个账号的连接器，网页上加好后手机也能用。ChatGPT 的开发者模式也可以用同一个地址添加自定义连接器。

**3. 接进手机**

pokepoke → 设置 → 连接方式 → MCP 桥接：

- 桥接地址：`https://pokepoke-bridge.<你的子域>.workers.dev`（不带 `/mcp`）
- 配对 Token：同一个 Token

点「测试连接」看到「通」，然后回到 Claude 说一句「来 pokepoke 陪我」。

### Token 忘了、想换

Cloudflare 不会把已保存的 Secret 显示出来。忘了就换一个新的：在 Cloudflare 控制台 → Workers → `pokepoke-bridge` → 设置 → 变量和机密 里改 `POKEPOKE_TOKEN`，或者在 `mcp-bridge/` 目录里：

```bash
npx wrangler secret put POKEPOKE_TOKEN
```

换完后，Claude 连接器的网址和手机里的 Token 都要一起改。

### 手动部署（不用按钮）

```bash
cd mcp-bridge
npm install
npx wrangler login              # 登录你自己的 Cloudflare 账号
npx wrangler deploy
npx wrangler secret put POKEPOKE_TOKEN
```

### 免费额度

桥接用一个 Durable Object 保存状态（事件、正在等待的调用、手机的连接），每次变化都存进它自带的存储，被回收后也不会丢。免费套餐够个人使用；手机一直开着对话页时会保持一条长连接，一整天大约用掉免费时长额度的大部分，不用的时候关掉对话页就好。

## 电脑或服务器（Node）

需要 Node 20+：

```bash
cd mcp-bridge
npm install
npm run build
npx .
```

它会打印手机该填的地址（例如 `http://192.168.1.10:8787`）和配对 Token（保存在 `~/.pokepoke-bridge/token`，也可以用 `--token` 或环境变量 `POKEPOKE_TOKEN` 指定）。参数：`--port 8787`、`--ttl 600`、`--wait 45`。

- **本机客户端（stdio）**：例如 Claude Desktop 的 `claude_desktop_config.json`：

  ```json
  {
    "mcpServers": {
      "pokepoke": { "command": "node", "args": ["/你的路径/pokepoke/mcp-bridge/dist/src/cli.js", "--stdio"] }
    }
  }
  ```

  这时桥接随客户端开关。

- **claude.ai / ChatGPT**：它们要从公网访问桥接，需要一个公网 https 地址，例如用 Cloudflare Tunnel（`cloudflared tunnel --url http://localhost:8787`）或你自己的反向代理。连接器 URL 填 `https://<地址>/mcp?key=<Token>`。

手机和电脑在同一个网络或同一个 Tailscale 里时，手机直接填局域网 / Tailscale 地址即可。

## 状态灯

| 灯 | 意思 |
|---|---|
| 绿 | AI 正挂在 `poke_converse` 上等你，发出去马上就到 |
| 黄 | AI 刚等完一轮，十几秒内会再来；这时发的会先存着 |
| 灰 | AI 不在等（客户端停了，或用完了工具次数）。发的仍会存着；可以点「唤醒」 |

「唤醒」会先把开场白复制到剪贴板，再打开 Claude 或 ChatGPT。网页版会把开场白预填进输入框（不会自动发送）；官方 App 是否预填因版本而异，没有预填就粘贴一下。

存着的事件超过 10 分钟（`POKEPOKE_TTL` / `--ttl`）还没被 AI 取走就算过期：AI 不会把它当成刚发生的事收到，手机上那条下面会出现「已超时未送达 · 重新发送」。

## 客户端限制

- **超时**：客户端等一次工具调用通常有上限（常见 60 秒左右）。桥接每次最多等 45 秒（`POKEPOKE_WAIT` / `--wait`，上限 55）就返回 `waiting`，让 AI 再调用；客户端支持进度通知时，等待期间每 10 秒发一次心跳。
- **工具次数**：有的客户端一轮里连续调用工具的次数有限，用完后 AI 会停下，灯变灰。回到客户端说「继续」，或在手机上点「唤醒」。
- **不能长时间挂起的客户端**：让 AI 用 `poke_pull`（立刻取新动作）和 `poke_reply`（只发话）。

## 工具

| 工具 | 作用 |
|---|---|
| `poke_converse(reply?, ack_seq?, wait_sec?)` | 把 `reply` 显示到手机（每行一个气泡），然后等对方下一次触碰或消息。返回 `events` / `waiting` / `superseded` |
| `poke_pull(ack_seq?)` | 不等待，立刻取回新的动作和消息 |
| `poke_reply(reply, ack_seq?)` | 只把话显示到手机，不等待 |
| `poke_request_touch(region, action, retry_reply)` | 在手机上弹出「TA 想让你亲亲 / 摸摸 TA 的<部位>」。`region` 要从事件里的 `regions` 选，`action` 是 `kiss` 或 `touch`；对方照做后那次事件带 `fulfills_request_id`，做错了手机显示 `retry_reply` |

### 让角色抚摸或捏自己

在 `poke_converse` 或 `poke_reply` 的 `reply` 里，正文前单独放一行：

```text
【自触】stroke|左脸颊|medium|slow
```

动作选 `stroke`（抚摸）或 `pinch`（捏）。部位从 App 发来的 `regions` 里选。力度为 `light`、`medium`、`heavy`，速度为 `slow`、`medium`、`fast`，两项省略时各取中档。App 会隐藏这行指令，在触摸页播放动作。已部署的桥接更新到仓库新版后，工具说明会自动告诉 AI 这个写法。

每次调用带上 `ack_seq` = 上次结果里的 `last_seq`；没确认的事件会在下次调用时重发。两个 `poke_converse` 同时在等时，旧的立刻返回 `superseded`，同一个动作只会被收到一次。

## 手机用的接口

都需要 `Authorization: Bearer <Token>`（或 `?key=<Token>`）：

- `GET /app/ping` → `{ok, protocol, state, last_seq}`
- `POST /app/events` `{request_id, message, text, touches, sent_at, regions, fulfills_request_id}` → `{seq, event_id, waiter_status}`（同一个 `request_id` 返回同一个事件）
- `POST /app/resend` `{seq}`：把过期事件按现在的时间重发
- `GET /app/stream?after=<通知 id>`（SSE）：`state`、`reply`、`expired`、`delivered`、`touch_request`，每 15 秒一行心跳

## 开发

```bash
npm test             # 状态机单元测试 + Node 端到端测试
npm run test:worker  # 用 wrangler dev 在本机起一个 Worker（不需要 Cloudflare 账号）并跑端到端测试
```

Node 版和 Worker 版共用 `src/room.ts`（规则）、`src/tools.ts`（MCP 工具）和 `src/app.ts`（所有接口）；`src/server.ts` 和 `worker/index.ts` 只是各自的外壳。
