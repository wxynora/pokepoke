# 自建后端接入协议（v1）

把 pokepoke 接进你自己的聊天后端：TA 用你后端里原来的人设、对话和记忆来回应。App 只发「这次新发生了什么」，不发历史。

设置 → 连接方式 → 自建后端，填：

- **接口地址**：你后端给 pokepoke 的根路径，例如 `https://your-server.example.com/pokepoke`。可以带查询参数（`…/pokepoke?key=abc`），App 会在路径后面拼 `/events` 等，参数原样保留。
- **Token**（可选）和 **请求头名**：默认发 `Authorization: Bearer <Token>`；请求头名改成别的（如 `X-API-Key`）时，原样发 `X-API-Key: <Token>`。
- **会话**：默认 `main`。

所有请求都带 `X-Pokepoke-Protocol: 1`。

## 1. 提交：`POST {base}/events`

```json
{
  "protocol": 1,
  "type": "interaction",
  "request_id": "req_4k2m9x7q",
  "session_id": "main",
  "sent_at": 1796025600000,
  "names": { "user": "阿青", "character": "小满" },
  "message": "【触碰】阿青用指尖轻轻碰了一下你的左脸颊。\n【触碰】阿青亲了一下你的手。\n今天好累",
  "text": "今天好累",
  "touches": [
    { "id": "t1", "tool": "hand", "gesture": "tap", "from": "左脸颊", "to": null,
      "prompt_text": "阿青用指尖轻轻碰了一下你的左脸颊。", "notice_text": "阿青用指尖轻轻碰了一下小满的左脸颊。" },
    { "id": "t2", "tool": "hand", "gesture": "kiss", "from": "手", "to": null,
      "prompt_text": "阿青亲了一下你的手。", "notice_text": "阿青亲了一下小满的手。" }
  ],
  "items": [
    { "kind": "touch", "touch_id": "t1", "text": "阿青用指尖轻轻碰了一下你的左脸颊。" },
    { "kind": "touch", "touch_id": "t2", "text": "阿青亲了一下你的手。" },
    { "kind": "text", "text": "今天好累" }
  ],
  "regions": ["左脸颊", "手"],
  "fulfills_request_id": null
}
```

- **`message` 是唯一必读字段。** 它把这次的触碰和打字按发生顺序合成一条普通用户消息：每个触碰一行、以 `【触碰】` 开头，打的字原样跟在后面。只读它就不会漏任何东西。
- `text` / `touches` / `items` 是给想单独处理触碰（比如写状态、打记忆标签）的后端用的；`items` 保留了先后顺序。用「舔」时 `tool` 为 `lick`。
- `session_id`：**默认把它当作你原来的主对话**，消息照常进你现有的聊天管道和记忆。只有你有意给 pokepoke 单独开一间时，才按它分开。
- `request_id`：幂等键。网络重试时会原样再发，同一个 id 必须返回同一个结果（同一个 job）。
- `type` 为 `"ping"` 时是设置页的连接测试：照常回应一句，但**不要写进记忆**。
- `regions`：用户在照片上画好的部位名，是角色主动「求亲亲 / 求摸摸」时能指定的地方（见第 3 节）。
- `fulfills_request_id`：这次发送照着角色的请求做对了时，填那个请求的 `request_id`，否则为 `null`。

回应可以是下面三种之一，App 按 `Content-Type` 自动识别：

**A. 异步任务（推荐，抗断线）**：`200 application/json`

```json
{ "job_id": "job_81f3" }
```

然后 App 去拉第 2 节的事件流。

**B. 直接流式**：`200 text/event-stream`。适合不想做任务表、但后端要想很久的情况。

**C. 直接 JSON**：`200 application/json`，适合秒回的后端。

```json
{ "reply": "手这么凉\n过来捂捂" }
```

`reply` 里的每一行显示成一个气泡；也可以返回 `"messages": ["手这么凉", "过来捂捂"]`。

### 慢后端被反向代理 504？两行解决

Cloudflare、Nginx 这类反代通常 60 秒没数据就断（504）。把回应改成 B：先发响应头，思考期间每 15 秒发一行注释心跳，想好了一次发出整段回复：

```text
: thinking            ← 每 15 秒一行，保持连接

data: {"type":"final","text":"手这么凉\n过来捂捂"}

data: {"type":"done"}
```

## 2. 接收任务事件

**事件流**：`GET {base}/jobs/{job_id}/events/stream?after_seq=N`（SSE）

```text
data: {"seq":1,"type":"delta","text":"手这么凉"}

data: {"seq":2,"type":"delta","text":"\n过来捂捂"}

: keep-alive

data: {"seq":3,"type":"final","text":"手这么凉\n过来捂捂"}

data: {"seq":4,"type":"done"}
```

| type | 含义 |
|---|---|
| `delta` | 追加一段文字（`text`） |
| `final` | 完整回复（`text`），以它为准 |
| `error` | 出错，`error` 或 `text` 里写原因 |
| `done` | 结束 |
| `touch_request` | 可选：角色主动求亲亲 / 求摸摸（见第 3 节） |
| `touch_self_action` | 可选：角色抚摸或捏自己在照片上的指定部位（见第 3 节） |

- `seq` 从 1 开始、每个任务内连续递增。`after_seq=N` 表示只要 `seq > N` 的事件。
- 每 ~15 秒发一行注释（`: keep-alive`）当心跳。App 30 秒收不到任何字节就当断线，带上已收到的最大 `seq` 重连，所以**重连时不能重复发已经发过的事件**。

**长轮询（流的兜底）**：`GET {base}/jobs/{job_id}/events?after_seq=N&limit=100&wait_ms=20000`

```json
{ "status": "running", "events": [ { "seq": 3, "type": "final", "text": "…" } ], "has_more": false }
```

`status` 为 `queued` / `running` / `done` / `error` / `cancelled`。没有新事件时最多等 `wait_ms` 再返回。App 在流接口不存在（404/405/501）时改用它，并且流安静超过 20 秒时也会用 `wait_ms=0` 查一次，补回漏掉的事件或已经结束的任务。

**任务状态**（长轮询接口也没有时的最后兜底）：`GET {base}/jobs/{job_id}` → `{ "status": "done", "reply": "…" }`

**取消**：`POST {base}/jobs/{job_id}/cancel`。用户清空聊天或等太久（10 分钟）时 App 会调用。

## 3. 可选

**探活**：`GET {base}/ping` →

```json
{ "ok": true, "protocol": 1, "features": { "session_stream": true } }
```

**主动消息**：`features.session_stream` 为 `true` 时，App 会订阅 `GET {base}/stream?after_seq=N`（SSE，心跳同上），收到 `{"seq": 7, "type": "message", "text": "在干嘛"}` 就显示成 TA 主动发来的消息。这条流只放主动消息，不要重复放任务回复。

**求亲亲 / 求摸摸**：任务事件流、`POST` 直接返回的流或主动消息流里都可以放一条

```json
{ "seq": 5, "type": "touch_request", "request_id": "tr_1", "region": "左脸颊", "action": "kiss", "retry_reply": "不是这里啦，是左脸颊" }
```

`action` 是 `kiss`（亲亲）或 `touch`（摸摸）；`region` 必须是请求里 `regions` 中的一个，否则 App 不显示；`request_id` 可省略。App 会弹出「TA 想让你亲亲 TA 的左脸颊」，用户在那里做了对应的动作并发送时，那次提交带 `fulfills_request_id`；做错了，App 显示 `retry_reply`。

**角色自触动作**：任务事件流、直接流或主动消息流可以发送下面这样的事件。

```json
{ "seq": 6, "type": "touch_self_action", "action_id": "self_1", "region": "左脸颊", "action": "pinch", "intensity": "heavy", "speed": "slow" }
```

`region` 使用用户已标记的部位。动作支持 `stroke`（抚摸）和 `pinch`（捏），力度为 `light/medium/heavy`，速度为 `slow/medium/fast`，缺省各取 `medium`。续传请复用 `action_id`。直接 JSON、OpenAI 兼容直连和 MCP 桥接也可以在回复里单独写一行 `【自触】pinch|左脸颊|heavy|slow`。App 本地播放这行指令，聊天气泡只显示正文。

**协议版本**：响应里可以带 `"min_protocol": 2` 表示需要更新的 App；App 会提示用户更新。

**扩展字段**：任何响应和事件都可以带 `extensions` 对象（以后可能放语音地址、表情动作等）。App 会忽略不认识的字段，加东西不会弄坏旧版本。

**错误**：非 2xx 时可以返回 `{"error": {"message": "…"}}`，App 会显示出来。401/403 会提示检查 Token，404 提示检查地址。

## 测试连接会查什么

设置页「测试连接」分四步报告：探活 `/ping` → 提交 `/events`（`type: "ping"`）→ 收事件流 → 用 `after_seq` 断线续接且不重复。直接返回 JSON 或直接流式的后端，后两步显示「不需要」。

## 4. 交给你的 AI 来接

把下面这段连同本文档一起发给你的 AI（Claude Code、Codex 等），让它在你现有的后端里加路由：

```text
请在我现有的聊天后端里接入 pokepoke（协议见附带的 custom-backend.md）：

1. 新增路由前缀 /pokepoke（可加鉴权：读 Authorization: Bearer <token> 或我指定的请求头）。
2. POST /pokepoke/events：把请求里的 message 当作一条普通用户消息，送进我现有的主聊天流程，
   使用原来的人设、上下文和记忆，就像我在原来的聊天界面里发了这句话。session_id 默认就是主对话，
   不要因为它新开会话。type 为 "ping" 时只回一句简短问候，不写入记忆。
   request_id 做幂等：同一个 id 重复提交返回同一个 job_id。
3. 用我后端里已有的异步任务 / 流式机制返回：优先 {job_id} + GET /pokepoke/jobs/{id}/events/stream?after_seq=N
   （SSE，事件 delta/final/error/done，seq 递增，每 15 秒发一行 ": keep-alive" 心跳，按 after_seq 续传不重复），
   并提供 GET /pokepoke/jobs/{id}/events?after_seq=N&wait_ms=… 长轮询和 POST /pokepoke/jobs/{id}/cancel。
   如果我的后端没有任务机制，就让 POST 直接返回 text/event-stream：思考时每 15 秒发心跳，最后发
   {"type":"final","text":...} 和 {"type":"done"}。
4. 回复里的换行会被拆成多个气泡，按我原来角色说话的习惯分行即可。
5. 加 GET /pokepoke/ping 返回 {"ok":true,"protocol":1}。
6. （可选）想让角色主动求亲亲 / 求摸摸时，在事件流里发 {"type":"touch_request","region":<regions 里的一个>,
   "action":"kiss"或"touch","retry_reply":<没碰对时说的话>}；用户照做后的那次提交会带 fulfills_request_id。
完成后告诉我在 pokepoke 里该填的接口地址和 Token。
```
