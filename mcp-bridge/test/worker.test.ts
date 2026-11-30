import { test } from "node:test";
import assert from "node:assert/strict";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";

/*
 * Runs against a live Worker (`npm run test:worker` starts one locally with wrangler dev; no Cloudflare account).
 * Skipped when WORKER_URL isn't set.
 */
const base = process.env.WORKER_URL;
const token = process.env.WORKER_TOKEN ?? "";
const auth = { Authorization: `Bearer ${token}` };
const skip = !base;

test("worker: token required; ping works with header or ?key=", { skip }, async () => {
  assert.equal((await fetch(`${base}/app/ping`)).status, 401);
  assert.equal((await fetch(`${base}/app/ping`, { headers: auth })).status, 200);
  assert.equal((await fetch(`${base}/app/ping?key=${token}`)).status, 200);
});

test("worker: claude.ai-style connector (?key= in the URL) lists the tools", { skip }, async () => {
  const client = new Client({ name: "test", version: "0" });
  await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=${token}`)));
  try {
    const tools = await client.listTools();
    assert.deepEqual(tools.tools.map((t) => t.name).sort(), ["poke_converse", "poke_pull", "poke_reply"]);
  } finally {
    await client.close();
  }
});

test("worker: poke_converse waits in the Durable Object, the phone's touch wakes it, the reply reaches the phone", { skip }, async () => {
  const client = new Client({ name: "test", version: "0" });
  await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=${token}`)));
  const stream = await fetch(`${base}/app/stream?after=0`, { headers: auth });
  const reader = stream.body!.getReader();
  const received: string[] = [];
  const reading = (async () => {
    const decoder = new TextDecoder();
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      received.push(decoder.decode(value));
    }
  })();
  try {
    const before = (await (await fetch(`${base}/app/ping`, { headers: auth })).json()).last_seq as number;
    const call = client.callTool({ name: "poke_converse", arguments: { reply: "我在\n过来", ack_seq: before } });
    await new Promise((r) => setTimeout(r, 800));
    assert.equal((await (await fetch(`${base}/app/ping`, { headers: auth })).json()).state, "LISTENING");
    const sent = await fetch(`${base}/app/events`, {
      method: "POST",
      headers: { ...auth, "Content-Type": "application/json" },
      body: JSON.stringify({ request_id: `r-${Date.now()}`, message: "【触碰】阿青戳了戳你的脸。", sent_at: Date.now() }),
    });
    assert.equal(sent.status, 200);
    const result = await call;
    const text = (result.content as { text: string }[])[0].text;
    assert.match(text, /阿青戳了戳你的脸/);
    await new Promise((r) => setTimeout(r, 300));
    assert.match(received.join(""), /"kind":"reply".*我在\\n过来/);
  } finally {
    await reader.cancel().catch(() => {});
    await reading.catch(() => {});
    await client.close();
  }
});

test("worker: a newer poke_converse supersedes the older one", { skip }, async () => {
  const a = new Client({ name: "a", version: "0" });
  const b = new Client({ name: "b", version: "0" });
  await a.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=${token}`)));
  await b.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=${token}`)));
  try {
    const older = a.callTool({ name: "poke_converse", arguments: { wait_sec: 20 } });
    await new Promise((r) => setTimeout(r, 500));
    const newer = b.callTool({ name: "poke_converse", arguments: { wait_sec: 5 } });
    const text = (r: Awaited<typeof older>) => (r.content as { text: string }[])[0].text;
    assert.match(text(await older), /"status":"superseded"/);
    assert.match(text(await newer), /"status":"waiting"/);
  } finally {
    await a.close();
    await b.close();
  }
});
