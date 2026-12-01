import { test } from "node:test";
import assert from "node:assert/strict";
import { Room, type Clock } from "../src/room.js";

/** A clock whose time only moves when the test says so. */
class FakeClock implements Clock {
  time = 1_000_000;
  private timers: { at: number; fn: () => void; id: number }[] = [];
  private nextId = 1;
  now() { return this.time; }
  setTimeout(fn: () => void, ms: number) {
    const id = this.nextId++;
    this.timers.push({ at: this.time + ms, fn, id });
    return id;
  }
  clearTimeout(handle: unknown) { this.timers = this.timers.filter((t) => t.id !== handle); }
  async advance(ms: number) {
    const target = this.time + ms;
    for (;;) {
      this.timers.sort((a, b) => a.at - b.at);
      const next = this.timers[0];
      if (!next || next.at > target) break;
      this.timers.shift();
      this.time = next.at;
      next.fn();
      await flush();
    }
    this.time = target;
    await flush();
  }
}

const flush = () => new Promise<void>((resolve) => setImmediate(resolve));

function room(options: { ttlMs?: number; graceMs?: number } = {}) {
  const clock = new FakeClock();
  return { clock, room: new Room({ clock, ttlMs: options.ttlMs ?? 600_000, graceMs: options.graceMs ?? 15_000 }) };
}

test("seq increases and the same request_id returns the same event", () => {
  const { room: r } = room();
  const a = r.addEvent({ request_id: "r1", message: "a" });
  const b = r.addEvent({ request_id: "r2", message: "b" });
  const again = r.addEvent({ request_id: "r1", message: "a" });
  assert.equal(a.seq, 1);
  assert.equal(b.seq, 2);
  assert.equal(again.seq, 1);
});

test("unacknowledged events are delivered again when ack_seq is behind them", () => {
  const { room: r } = room();
  r.addEvent({ message: "one" });
  r.addEvent({ message: "two" });
  const first = r.pull(0);
  assert.deepEqual(first.events.map((e) => e.seq), [1, 2]);
  // The tool result was lost; the AI calls again still acknowledging only up to 0.
  const retry = r.pull(0);
  assert.deepEqual(retry.events.map((e) => e.seq), [1, 2]);
  // It received seq 1 this time but not 2.
  const partial = r.pull(1);
  assert.deepEqual(partial.events.map((e) => e.seq), [2]);
  const done = r.pull(2);
  assert.equal(done.events.length, 0);
  assert.equal(r.event(1)!.status, "ACKED");
});

test("a call without ack_seq takes earlier deliveries as received (no endless repeats)", () => {
  const { room: r } = room();
  r.addEvent({ message: "one" });
  assert.equal(r.pull().events.length, 1);
  assert.equal(r.pull().events.length, 0);
});

test("expired events are never presented as fresh and the app is told", async () => {
  const { clock, room: r } = room({ ttlMs: 60_000 });
  const notices: string[] = [];
  r.onNotice((n) => notices.push(n.kind === "expired" ? `expired:${n.seq}` : n.kind));
  r.addEvent({ message: "old", sent_at: clock.now() });
  await clock.advance(61_000);
  r.addEvent({ message: "new", sent_at: clock.now() });
  const result = r.pull(0);
  assert.deepEqual(result.events.map((e) => e.message), ["new"]);
  assert.equal(result.dropped_expired_count, 1);
  assert.equal(r.event(1)!.status, "EXPIRED");
  assert.ok(notices.includes("expired:1"));
});

test("an event delivered but never acknowledged also expires", async () => {
  const { clock, room: r } = room({ ttlMs: 60_000 });
  r.addEvent({ message: "lost", sent_at: clock.now() });
  r.pull(0);
  await clock.advance(61_000);
  assert.equal(r.pull(0).events.length, 0);
  assert.equal(r.event(1)!.status, "EXPIRED");
});

test("events carry their age", async () => {
  const { clock, room: r } = room();
  r.addEvent({ message: "x", sent_at: clock.now() });
  await clock.advance(12_000);
  const [event] = r.pull(0).events;
  assert.equal(event.age_sec, 12);
  assert.equal(event.age, "12秒前");
});

test("resend turns an expired event into a new one, once", async () => {
  const { clock, room: r } = room({ ttlMs: 1_000 });
  r.addEvent({ message: "hello", sent_at: clock.now() });
  await clock.advance(2_000);
  r.sweep();
  const fresh = r.resend(1)!;
  assert.equal(fresh.seq, 2);
  assert.equal(fresh.message, "hello");
  assert.equal(r.resend(1)!.seq, 2);
  assert.equal(r.resend(2), null);
});

test("converse returns waiting after the soft timeout, then RECONNECTING for the grace period, then IDLE", async () => {
  const { clock, room: r } = room({ graceMs: 15_000 });
  const states: string[] = [];
  r.onState((s) => states.push(s));
  const call = r.converse({ waitMs: 45_000 });
  await flush();
  assert.equal(r.state, "LISTENING");
  await clock.advance(45_000);
  const result = await call;
  assert.equal(result.status, "waiting");
  assert.equal(r.state, "RECONNECTING");
  await clock.advance(15_001);
  assert.equal(r.state, "IDLE");
  assert.deepEqual(states, ["LISTENING", "RECONNECTING", "IDLE"]);
});

test("an event sent during the grace period is picked up by the next call, staying RECONNECTING while the AI replies", async () => {
  const { clock, room: r } = room({ graceMs: 15_000 });
  const call = r.converse({ waitMs: 45_000 });
  await clock.advance(45_000);
  await call;
  r.addEvent({ message: "during grace" });
  const next = await r.converse({ waitMs: 45_000 });
  assert.equal(next.status, "events");
  assert.deepEqual(next.events.map((e) => e.message), ["during grace"]);
  assert.equal(r.state, "RECONNECTING");
  await clock.advance(15_001);
  assert.equal(r.state, "IDLE");
});

test("receiving an event while waiting enters RECONNECTING grace instead of snapping to IDLE", async () => {
  const { clock, room: r } = room({ graceMs: 60_000 });
  const states: string[] = [];
  r.onState((s) => states.push(s));
  const call = r.converse({ waitMs: 45_000 });
  await flush();
  assert.equal(r.state, "LISTENING");
  r.addEvent({ message: "poke" });
  const result = await call;
  assert.equal(result.status, "events");
  assert.equal(r.state, "RECONNECTING");
  await clock.advance(30_000);
  assert.equal(r.state, "RECONNECTING");
  await clock.advance(30_001);
  assert.equal(r.state, "IDLE");
  assert.deepEqual(states, ["LISTENING", "RECONNECTING", "IDLE"]);
});

test("a waiting call returns as soon as an event arrives", async () => {
  const { room: r } = room();
  const call = r.converse({ waitMs: 45_000, reply: "我在" });
  await flush();
  r.addEvent({ message: "poke" });
  const result = await call;
  assert.equal(result.status, "events");
  assert.deepEqual(result.events.map((e) => e.message), ["poke"]);
});

test("reply is shown on the phone", async () => {
  const { room: r } = room();
  r.reply("  你好\n在吗 ");
  assert.deepEqual(r.noticesAfter(0).map((n) => n.kind === "reply" ? n.text : ""), ["你好\n在吗"]);
});

test("a newer waiting call supersedes the older one, and an event goes to the newer only", async () => {
  const { room: r } = room();
  const older = r.converse({ waitMs: 45_000 });
  await flush();
  const newer = r.converse({ waitMs: 45_000 });
  const olderResult = await older;
  assert.equal(olderResult.status, "superseded");
  r.addEvent({ message: "once" });
  const newerResult = await newer;
  assert.deepEqual(newerResult.events.map((e) => e.message), ["once"]);
  // Nothing left for anyone else.
  assert.equal(r.pull(newerResult.last_seq).events.length, 0);
});

test("a call woken by an event but overtaken by a newer call doesn't consume it", async () => {
  const { room: r } = room();
  const older = r.converse({ waitMs: 45_000 });
  await flush();
  r.addEvent({ message: "only once" });
  const newer = r.converse({ waitMs: 45_000 });
  const [a, b] = await Promise.all([older, newer]);
  const delivered = [...a.events, ...b.events].map((e) => e.message);
  assert.deepEqual(delivered, ["only once"]);
});

test("a cancelled call stops waiting", async () => {
  const { room: r } = room();
  const controller = new AbortController();
  const call = r.converse({ waitMs: 45_000, signal: controller.signal });
  await flush();
  controller.abort();
  assert.equal((await call).status, "waiting");
});

test("the app can resume its notice stream after a given id", () => {
  const { room: r } = room();
  r.reply("a");
  r.reply("b");
  r.reply("c");
  assert.deepEqual(r.noticesAfter(1).map((n) => n.id), [2, 3]);
});

test("a snapshot restores events, request ids and the notice log", () => {
  const { clock, room: r } = room();
  r.addEvent({ request_id: "keep", message: "one" });
  r.reply("hi");
  const copy = new Room({ clock });
  copy.restore(JSON.parse(JSON.stringify(r.snapshot())));
  assert.equal(copy.addEvent({ request_id: "keep", message: "one" }).seq, 1);
  assert.equal(copy.addEvent({ message: "two" }).seq, 2);
  assert.deepEqual(copy.noticesAfter(0).map((n) => n.kind), ["reply"]);
  assert.deepEqual(copy.pull(0).events.map((e) => e.message), ["one", "two"]);
});

test("touch requests only name painted regions and reach the app's stream", () => {
  const { room: r } = room();
  const seen: unknown[] = [];
  r.onNotice((n) => seen.push(n));
  // Before the phone has said which regions exist, any name is accepted.
  r.requestTouch({ region: "手", action: "touch", retry_reply: "是手啦" });
  r.addEvent({ message: "hi", regions: ["左脸颊", "手"] });
  assert.throws(() => r.requestTouch({ region: "脚", action: "kiss", retry_reply: "x" }), /左脸颊、手/);
  const request = r.requestTouch({ region: "左脸颊", action: "kiss", retry_reply: "不是这里" });
  const last = seen.at(-1) as { kind: string; request_id: string; region: string; action: string; retry_reply: string };
  assert.equal(last.kind, "touch_request");
  assert.equal(last.request_id, request.request_id);
  assert.deepEqual([last.region, last.action, last.retry_reply], ["左脸颊", "kiss", "不是这里"]);
  // The answer carries the request id through to the AI.
  r.addEvent({ message: "【触碰】亲了一下", regions: ["左脸颊", "手"], fulfills_request_id: request.request_id });
  const events = r.pull().events;
  assert.equal(events.at(-1)?.fulfills_request_id, request.request_id);
  assert.deepEqual(events.at(-1)?.regions, ["左脸颊", "手"]);
  // Regions survive a restart.
  const restored = new Room();
  restored.restore(r.snapshot());
  assert.deepEqual(restored.regions, ["左脸颊", "手"]);
});
