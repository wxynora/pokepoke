import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import type { ConverseResult, Room } from "./room.js";

export interface ToolOptions {
  /** Default and maximum wait for poke_converse; keep it below the client's hard timeout (often 60 s). */
  defaultWaitSec: number;
  maxWaitSec: number;
}

const INSTRUCTIONS = [
  "pokepoke 是对方手机上的触摸 App：对方能隔着屏幕触碰你的照片（手、羽毛、软鞭、捏、舔、亲吻），也能打字。",
  "用 poke_converse 进入陪伴：把你要说的话放在 reply 里（每行一个气泡），工具会等到对方下一次触碰或说话再返回。",
  "收到 events 后，以「【触碰】」开头的行是对方刚对你做的动作，按发生在你身上来回应；其余是对方打的字。",
  "每次调用都带上 ack_seq = 上次结果里的 last_seq。",
  "想让对方亲你或摸你某个部位时，调用 poke_request_touch（部位从事件里的 regions 选）；对方照做后，那次事件会带 fulfills_request_id。",
  "想抚摸或捏自己时，在 reply 正文前单独写【自触】stroke|部位|medium|medium。动作可用 pinch，部位从 regions 选，力度 light/medium/heavy，速度 slow/medium/fast。",
  "status 为 waiting 时直接再次调用 poke_converse（不填 reply）继续等，不要在聊天窗口里多说话；superseded 时忽略这次结果。",
].join("\n");

export function createMcpServer(room: Room, options: ToolOptions): McpServer {
  const server = new McpServer({ name: "pokepoke", version: "0.1.0" }, { instructions: INSTRUCTIONS });

  server.registerTool(
    "poke_converse",
    {
      title: "在 pokepoke 里陪对方",
      description:
        "把 reply 显示到对方手机的 pokepoke 里（可选，每行一个气泡），然后等待对方的下一次触碰或消息。" +
        `最多等 wait_sec 秒（默认 ${options.defaultWaitSec}）。返回 status: events（有新动作）/ waiting（暂时没有，请再次调用）/ superseded（被更新的调用接管，忽略）。`,
      inputSchema: {
        reply: z.string().optional().describe("要显示给对方的话，换行分成多个气泡。只是继续等待时不填。"),
        ack_seq: z.number().int().optional().describe("上次结果里的 last_seq，表示这些事件已经收到。"),
        wait_sec: z.number().int().min(5).max(options.maxWaitSec).optional().describe("最长等待秒数。"),
      },
    },
    async ({ reply, ack_seq, wait_sec }, extra) => {
      const waitMs = (wait_sec ?? options.defaultWaitSec) * 1000;
      // Keep-alive for clients that support progress notifications.
      const token = extra._meta?.progressToken;
      let beats = 0;
      const heartbeat = token === undefined ? null : setInterval(() => {
        beats++;
        extra.sendNotification({
          method: "notifications/progress",
          params: { progressToken: token, progress: beats, message: "等待对方在 pokepoke 里回应…" },
        }).catch(() => {});
      }, 10_000);
      try {
        const result = await room.converse({ reply, ackSeq: ack_seq, waitMs, signal: extra.signal });
        return toolResult(result);
      } finally {
        if (heartbeat) clearInterval(heartbeat);
      }
    },
  );

  server.registerTool(
    "poke_pull",
    {
      title: "看看对方刚才做了什么",
      description: "不等待，立刻返回对方还没被你看到的触碰和消息。适合不能长时间挂起的客户端。",
      inputSchema: { ack_seq: z.number().int().optional().describe("上次结果里的 last_seq。") },
    },
    async ({ ack_seq }) => toolResult(room.pull(ack_seq)),
  );

  server.registerTool(
    "poke_reply",
    {
      title: "在 pokepoke 里说一句",
      description: "把一段话显示到对方的 pokepoke 里（换行分气泡），不等待。",
      inputSchema: {
        reply: z.string().min(1).describe("要显示的话。"),
        ack_seq: z.number().int().optional().describe("上次结果里的 last_seq。"),
      },
    },
    async ({ reply, ack_seq }) => {
      room.reply(reply);
      if (ack_seq !== undefined) room.pull(ack_seq).events.length; // acknowledge only
      return { content: [{ type: "text" as const, text: JSON.stringify({ status: "sent", last_seq: room.lastSeq }) }] };
    },
  );

  server.registerTool(
    "poke_request_touch",
    {
      title: "求对方亲亲或摸摸",
      description:
        "在对方手机上弹出「TA 想让你亲亲 / 摸摸 TA 的<部位>」。region 必须是对方在照片上画过的区域（见事件里的 regions）。" +
        "对方在那里做了对应的动作并发送时，那次事件带 fulfills_request_id；做错了，App 会显示 retry_reply。不等待，之后照常调用 poke_converse。",
      inputSchema: {
        region: z.string().min(1).describe("部位，必须是 regions 里的某一个，比如「左脸颊」。"),
        action: z.enum(["kiss", "touch"]).describe("kiss = 亲亲，touch = 摸摸。"),
        retry_reply: z.string().min(1).describe("对方没碰对地方时你说的一句话，比如「不是这里啦，是左脸颊」。"),
      },
    },
    async ({ region, action, retry_reply }) => {
      try {
        const request = room.requestTouch({ region, action, retry_reply });
        return { content: [{ type: "text" as const, text: JSON.stringify({ status: "sent", request_id: request.request_id, last_seq: room.lastSeq }) }] };
      } catch (error) {
        return { isError: true, content: [{ type: "text" as const, text: (error as Error).message }] };
      }
    },
  );

  return server;
}

function toolResult(result: ConverseResult) {
  const hint = {
    events: "以【触碰】开头的是对方刚做的动作，其余是对方打的字。回应后再调用 poke_converse，并带上 ack_seq = last_seq。",
    waiting: "对方还在屏幕前。请直接再次调用 poke_converse（不填 reply，带上 ack_seq）继续等待，不要在原聊天窗口输出多余内容。",
    superseded: "已有更新的等待调用接管，忽略这次结果即可。",
  }[result.status];
  const lines = result.events.map((e) => `[seq ${e.seq} · ${e.age}]\n${e.message}`);
  const payload = { ...result, hint };
  return {
    content: [
      { type: "text" as const, text: (lines.length ? lines.join("\n\n") + "\n\n" : "") + JSON.stringify(payload) },
    ],
  };
}
