import { test } from "node:test";
import assert from "node:assert/strict";
import type { AddressInfo } from "node:net";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { Room } from "../src/room.js";
import { createBridgeServer } from "../src/server.js";

const TOKEN = "test-token";

async function start() {
  const room = new Room();
  const server = createBridgeServer(room, { token: TOKEN, defaultWaitSec: 5, maxWaitSec: 55 });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  return { room, server, base };
}

const auth = { Authorization: `Bearer ${TOKEN}` };

test("phone API needs the pairing token", async () => {
  const { server, base } = await start();
  try {
    assert.equal((await fetch(`${base}/app/ping`)).status, 401);
    const ok = await fetch(`${base}/app/ping`, { headers: auth });
    assert.equal(ok.status, 200);
    assert.equal((await ok.json()).state, "IDLE");
    assert.equal((await fetch(`${base}/app/ping?key=${TOKEN}`)).status, 200);
  } finally {
    server.close();
  }
});

test("an AI client hangs on poke_converse, the phone's touch wakes it, and its reply reaches the phone stream", async () => {
  const { server, base } = await start();
  const client = new Client({ name: "test", version: "0" });
  try {
    await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp`), { requestInit: { headers: auth } }));
    const tools = await client.listTools();
    assert.deepEqual(tools.tools.map((t) => t.name).sort(), ["poke_converse", "poke_pull", "poke_reply", "poke_request_touch"]);

    // The phone listens to its stream.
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

    const call = client.callTool({ name: "poke_converse", arguments: { reply: "我在\n过来" } });
    await new Promise((r) => setTimeout(r, 300));
    const ping = await (await fetch(`${base}/app/ping`, { headers: auth })).json();
    assert.equal(ping.state, "LISTENING");

    const sent = await fetch(`${base}/app/events`, {
      method: "POST",
      headers: { ...auth, "Content-Type": "application/json" },
      body: JSON.stringify({ request_id: "r1", message: "【触碰】阿青戳了戳你的脸。", sent_at: Date.now() }),
    });
    assert.equal(sent.status, 200);
    const result = await call;
    const text = (result.content as { type: string; text: string }[])[0].text;
    assert.match(text, /阿青戳了戳你的脸/);
    assert.match(text, /"status":"events"/);

    await new Promise((r) => setTimeout(r, 100));
    const all = received.join("");
    assert.match(all, /"kind":"state","state":"LISTENING"/);
    assert.match(all, /"kind":"reply".*我在\\n过来/);
    await reader.cancel();
    await reading.catch(() => {});
  } finally {
    await client.close();
    server.close();
  }
});

test("poke_converse returns waiting after its wait", async () => {
  const { server, base } = await start();
  const client = new Client({ name: "test", version: "0" });
  try {
    await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp`), { requestInit: { headers: auth } }));
    const result = await client.callTool({ name: "poke_converse", arguments: { wait_sec: 5 } });
    assert.match((result.content as { text: string }[])[0].text, /"status":"waiting"/);
    const ping = await (await fetch(`${base}/app/ping`, { headers: auth })).json();
    assert.equal(ping.state, "RECONNECTING");
  } finally {
    await client.close();
    server.close();
  }
});

test("an MCP client that can't set headers connects with ?key= in the URL", async () => {
  const { server, base } = await start();
  const client = new Client({ name: "test", version: "0" });
  try {
    await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=${TOKEN}`)));
    const tools = await client.listTools();
    assert.equal(tools.tools.length, 4);
    await assert.rejects(
      new Client({ name: "bad", version: "0" }).connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp?key=wrong`))),
    );
  } finally {
    await client.close();
    server.close();
  }
});
