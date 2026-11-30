// Starts the Worker locally with `wrangler dev` (Miniflare; no Cloudflare account or login), runs
// test/worker.test.ts against it, then stops it.
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";

const port = 8799;
const token = randomBytes(12).toString("hex");
const dev = spawn("npx", ["wrangler", "dev", "--port", String(port), "--ip", "127.0.0.1", "--var", `POKEPOKE_TOKEN:${token}`], {
  stdio: ["ignore", "pipe", "pipe"],
  env: { ...process.env, WRANGLER_SEND_METRICS: "false" },
});
let log = "";
dev.stdout.on("data", (d) => (log += d));
dev.stderr.on("data", (d) => (log += d));

const base = `http://127.0.0.1:${port}`;
const deadline = Date.now() + 90_000;
for (;;) {
  try {
    if ((await fetch(`${base}/`)).ok) break;
  } catch {}
  if (Date.now() > deadline || dev.exitCode !== null) {
    console.error(log);
    dev.kill();
    process.exit(1);
  }
  await new Promise((r) => setTimeout(r, 500));
}
const run = spawn("node", ["--test", "dist/test/worker.test.js"], {
  stdio: "inherit",
  env: { ...process.env, WORKER_URL: base, WORKER_TOKEN: token },
});
const code = await new Promise((resolve) => run.on("exit", resolve));
dev.kill();
process.exit(code ?? 1);
