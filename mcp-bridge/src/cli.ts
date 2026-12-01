#!/usr/bin/env node
import { randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { homedir, networkInterfaces } from "node:os";
import { join } from "node:path";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { Room } from "./room.js";
import { createBridgeServer } from "./server.js";
import { createMcpServer } from "./tools.js";

/*
 * pokepoke-bridge [--stdio] [--port 8787] [--host 0.0.0.0] [--token …] [--ttl 600] [--wait 45]
 *
 * Always serves the phone's HTTP API. With --stdio it also speaks MCP on stdin/stdout (for clients that launch it
 * as a local process); otherwise AI clients connect over Streamable HTTP at /mcp.
 * Logs go to stderr so they never mix with the stdio protocol.
 */

const args = process.argv.slice(2);
const flag = (name: string) => args.includes(`--${name}`);
const option = (name: string, fallback?: string) => {
  const index = args.indexOf(`--${name}`);
  return index >= 0 && args[index + 1] ? args[index + 1] : fallback;
};
const log = (...parts: unknown[]) => console.error("[pokepoke-bridge]", ...parts);

const stdio = flag("stdio");
const port = Number(option("port", process.env.PORT ?? "8787"));
// On a phone (Termux) the AI client and pokepoke run on the same device: listen on loopback only.
const onPhone = process.platform === "android";
const host = option("host", process.env.HOST ?? (onPhone ? "127.0.0.1" : "0.0.0.0"))!;
const ttlSec = Number(option("ttl", process.env.POKEPOKE_TTL ?? "600"));
const graceSec = Math.max(5, Number(option("grace", process.env.POKEPOKE_GRACE ?? "60")));
const waitSec = Math.min(55, Math.max(5, Number(option("wait", process.env.POKEPOKE_WAIT ?? "45"))));
const token = option("token", process.env.POKEPOKE_TOKEN) ?? storedToken();

const room = new Room({ ttlMs: ttlSec * 1000, graceMs: graceSec * 1000 });
setInterval(() => room.sweep(), 5_000).unref();

const toolOptions = { defaultWaitSec: waitSec, maxWaitSec: 55 };
const server = createBridgeServer(room, { ...toolOptions, token });
server.listen(port, host, () => {
  log(`listening on ${host}:${port}`);
  log(`pairing token: ${token}`);
  const shown = host === "0.0.0.0" ? lanAddresses() : [host];
  for (const address of shown) log(`pokepoke:  http://${address}:${port}   + the token above`);
  log(`MCP (Streamable HTTP): http://${shown[0] ?? "127.0.0.1"}:${port}/mcp?key=${token}`);
});
server.on("error", (error) => {
  log(`could not listen on ${port}: ${error.message}`);
  if (!stdio) process.exit(1);
});

if (stdio) {
  const mcp = createMcpServer(room, toolOptions);
  await mcp.connect(new StdioServerTransport());
  log("MCP on stdio ready");
  // The client launched us; when it closes our stdin, the bridge goes with it.
  process.stdin.on("end", () => process.exit(0));
  process.stdin.on("close", () => process.exit(0));
}

/** A random token kept in ~/.pokepoke-bridge/token, so the phone stays paired across restarts. */
function storedToken(): string {
  const dir = join(homedir(), ".pokepoke-bridge");
  const file = join(dir, "token");
  if (existsSync(file)) {
    const saved = readFileSync(file, "utf8").trim();
    if (saved) return saved;
  }
  const fresh = randomBytes(18).toString("base64url");
  mkdirSync(dir, { recursive: true });
  writeFileSync(file, fresh + "\n", { mode: 0o600 });
  return fresh;
}

function lanAddresses(): string[] {
  // Android refuses to list interfaces to apps (EACCES), so Termux gets an empty list.
  let interfaces: ReturnType<typeof networkInterfaces>;
  try {
    interfaces = networkInterfaces();
  } catch {
    return [];
  }
  return Object.values(interfaces)
    .flat()
    .filter((i): i is NonNullable<typeof i> => !!i && i.family === "IPv4" && !i.internal)
    .map((i) => i.address);
}
