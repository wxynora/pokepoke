import { WebStandardStreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/webStandardStreamableHttp.js";
import type { AppNotice, Room, RoomState } from "./room.js";
import { createMcpServer, type ToolOptions } from "./tools.js";

/*
 * The whole bridge as one fetch-style handler (Request → Response), shared by the Node server and the Cloudflare
 * Worker:
 *  - the phone: GET /app/ping, POST /app/events, POST /app/resend, GET /app/stream (SSE)
 *  - AI clients: Streamable HTTP MCP at /mcp
 * Every path needs the pairing token, as `Authorization: Bearer <token>` or `?key=<token>` (claude.ai custom
 * connectors can't set headers, so they put it in the URL).
 */

export interface BridgeOptions extends ToolOptions {
  token: string;
}

const HEARTBEAT_MS = 15_000;
const MAX_BODY = 256 * 1024;

export async function handleBridgeRequest(room: Room, request: Request, options: BridgeOptions): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (request.method === "OPTIONS") return cors(new Response(null, { status: 204 }));
  if (path === "/" && request.method === "GET") {
    return text("pokepoke bridge is running. Phone: /app/*  ·  MCP: /mcp");
  }
  if (!options.token) return json(503, { error: { message: "桥接还没有设置配对 Token（POKEPOKE_TOKEN）" } });
  if (!authorized(request, url, options.token)) return json(401, { error: { message: "配对 Token 不对" } });

  try {
    if (path === "/app/ping" && request.method === "GET") {
      return json(200, { ok: true, protocol: 1, state: room.state, last_seq: room.lastSeq });
    }
    if (path === "/app/events" && request.method === "POST") {
      const body = await readJson(request);
      const message = typeof body.message === "string" ? body.message.trim() : "";
      if (!message) return json(400, { error: { message: "message 不能为空" } });
      const event = room.addEvent({
        request_id: typeof body.request_id === "string" ? body.request_id : undefined,
        message,
        text: typeof body.text === "string" ? body.text : null,
        touches: Array.isArray(body.touches) ? body.touches : [],
        sent_at: typeof body.sent_at === "number" ? body.sent_at : undefined,
        regions: Array.isArray(body.regions) ? body.regions.filter((r: unknown): r is string => typeof r === "string") : undefined,
        fulfills_request_id: typeof body.fulfills_request_id === "string" ? body.fulfills_request_id : null,
      });
      return json(200, { seq: event.seq, event_id: event.event_id, waiter_status: room.state });
    }
    if (path === "/app/resend" && request.method === "POST") {
      const body = await readJson(request);
      const fresh = typeof body.seq === "number" ? room.resend(body.seq) : null;
      if (!fresh) return json(409, { error: { message: "这条不是已过期的事件" } });
      return json(200, { seq: fresh.seq, event_id: fresh.event_id, waiter_status: room.state });
    }
    if (path === "/app/stream" && request.method === "GET") {
      return appStream(room, request, Number(url.searchParams.get("after") ?? "0") || 0);
    }
    if (path === "/mcp") {
      // Stateless: a fresh server + transport per request, all sharing the one room.
      const server = createMcpServer(room, options);
      const transport = new WebStandardStreamableHTTPServerTransport({ sessionIdGenerator: undefined });
      await server.connect(transport);
      const response = await transport.handleRequest(request);
      return cors(response);
    }
    return json(404, { error: { message: "没有这个路径" } });
  } catch (error) {
    return json(400, { error: { message: error instanceof Error ? error.message : "请求有误" } });
  }
}

/** SSE for the phone: current state first, missed notices after `after`, then live updates and heartbeats. */
function appStream(room: Room, request: Request, after: number): Response {
  const encoder = new TextEncoder();
  let cleanup = () => {};
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      const write = (chunk: string) => {
        try {
          controller.enqueue(encoder.encode(chunk));
        } catch {
          cleanup();
        }
      };
      const send = (data: object) => write(`data: ${JSON.stringify(data)}\n\n`);
      const sendState = (state: RoomState) => send({ kind: "state", state, last_seq: room.lastSeq });
      sendState(room.state);
      for (const notice of room.noticesAfter(after)) send(notice);
      const offNotice = room.onNotice((notice: AppNotice) => send(notice));
      const offState = room.onState(sendState);
      const heartbeat = setInterval(() => write(": keep-alive\n\n"), HEARTBEAT_MS);
      cleanup = () => {
        clearInterval(heartbeat);
        offNotice();
        offState();
      };
      request.signal?.addEventListener("abort", () => {
        cleanup();
        try {
          controller.close();
        } catch {}
      });
    },
    cancel() {
      cleanup();
    },
  });
  return new Response(body, {
    headers: {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-cache, no-transform",
      "X-Accel-Buffering": "no",
    },
  });
}

function authorized(request: Request, url: URL, token: string): boolean {
  const header = request.headers.get("authorization") ?? "";
  const given = header.toLowerCase().startsWith("bearer ") ? header.slice(7).trim() : url.searchParams.get("key") ?? "";
  return constantTimeEqual(given, token);
}

function constantTimeEqual(a: string, b: string): boolean {
  const x = new TextEncoder().encode(a);
  const y = new TextEncoder().encode(b);
  let diff = x.length ^ y.length;
  for (let i = 0; i < Math.max(x.length, y.length); i++) diff |= (x[i] ?? 0) ^ (y[i] ?? 0);
  return diff === 0;
}

/** Browser-based clients (claude.ai) call /mcp across origins. */
function cors(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set("Access-Control-Allow-Origin", "*");
  headers.set("Access-Control-Allow-Headers", "Authorization, Content-Type, Accept, Mcp-Session-Id, Mcp-Protocol-Version, Last-Event-ID");
  headers.set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
  headers.set("Access-Control-Expose-Headers", "Mcp-Session-Id, Mcp-Protocol-Version");
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

function json(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json; charset=utf-8" } });
}

function text(body: string): Response {
  return new Response(body, { headers: { "Content-Type": "text/plain; charset=utf-8" } });
}

async function readJson(request: Request): Promise<Record<string, any>> {
  const raw = await request.text();
  if (raw.length > MAX_BODY) throw new Error("请求体太大");
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch {
    throw new Error("请求体不是 JSON");
  }
}
