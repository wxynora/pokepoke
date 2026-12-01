import { DurableObject } from "cloudflare:workers";
import { handleBridgeRequest } from "../src/app.js";
import { Room, type RoomSnapshot } from "../src/room.js";

/*
 * The bridge on Cloudflare Workers. One deployment = one pairing: every request goes to a single Durable Object,
 * which holds the room (events, the waiting poke_converse call, the phone's stream) and saves it to its storage
 * after each change, so an eviction loses nothing. Protocol and rules are the shared code in ../src.
 */

export interface Env {
  ROOM: DurableObjectNamespace<BridgeRoom>;
  /** Pairing token: `wrangler secret put POKEPOKE_TOKEN` (the Deploy button asks for it). */
  POKEPOKE_TOKEN?: string;
  POKEPOKE_TTL?: string;
  POKEPOKE_GRACE?: string;
  POKEPOKE_WAIT?: string;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    return env.ROOM.get(env.ROOM.idFromName("room")).fetch(request);
  },
} satisfies ExportedHandler<Env>;

export class BridgeRoom extends DurableObject<Env> {
  private readonly room: Room;
  private saveQueued = false;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.room = new Room({
      ttlMs: Number(env.POKEPOKE_TTL ?? "600") * 1000,
      graceMs: Math.max(5, Number(env.POKEPOKE_GRACE ?? "60")) * 1000,
      onChange: () => this.queueSave(),
    });
    ctx.blockConcurrencyWhile(async () => {
      const saved = await ctx.storage.get<RoomSnapshot>("room");
      if (saved) this.room.restore(saved);
    });
  }

  async fetch(request: Request): Promise<Response> {
    this.room.sweep();
    const wait = Math.min(55, Math.max(5, Number(this.env.POKEPOKE_WAIT ?? "45")));
    return handleBridgeRequest(this.room, request, {
      token: this.env.POKEPOKE_TOKEN ?? "",
      defaultWaitSec: wait,
      maxWaitSec: 55,
    });
  }

  /** Coalesces bursts of changes into one write. */
  private queueSave(): void {
    if (this.saveQueued) return;
    this.saveQueued = true;
    queueMicrotask(() => {
      this.saveQueued = false;
      this.ctx.storage.put("room", this.room.snapshot()).catch(() => {});
    });
  }
}
