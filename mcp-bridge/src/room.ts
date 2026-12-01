/**
 * The bridge's state for one pairing (one phone ↔ one AI conversation).
 *
 * Rules (see WORKLIST.md, Phase 2):
 *  1. Every send from the app becomes an event with an increasing `seq`. An event handed to the AI stays
 *     DELIVERED until the AI acknowledges it with `ack_seq`; until then a call that carries a lower `ack_seq`
 *     gets it again (the AI may have lost the previous tool result to a dropped connection).
 *  2. Events older than the TTL are EXPIRED: never handed to the AI as if they just happened, and the app is told.
 *  3. `converse` waits at most `waitMs` (soft timeout, below clients' hard limits). After a timeout the room shows
 *     RECONNECTING for a short grace period, then IDLE, unless the AI calls again.
 *  4. Each new waiting call bumps `waiterEpoch`; an older call still waiting returns `superseded` at once, so one
 *     event is never consumed twice.
 */

export type EventStatus = "PENDING" | "DELIVERED" | "ACKED" | "EXPIRED";
export type RoomState = "LISTENING" | "RECONNECTING" | "IDLE";

export interface TouchInput {
  id?: string;
  tool?: string;
  gesture?: string;
  from?: string | null;
  to?: string | null;
  prompt_text?: string;
}

export interface AppEventInput {
  request_id?: string;
  message: string;
  text?: string | null;
  touches?: TouchInput[];
  sent_at?: number;
  /** Names of the areas painted on the current photo: the only places the AI may ask to be touched. */
  regions?: string[];
  /** Set when this send answers a touch request (poke_request_touch). */
  fulfills_request_id?: string | null;
}

export type TouchRequestAction = "kiss" | "touch";

/** The AI asking to be kissed or touched somewhere. */
export interface TouchRequest {
  request_id: string;
  region: string;
  action: TouchRequestAction;
  retry_reply: string;
}

export interface RoomEvent {
  seq: number;
  event_id: string;
  request_id?: string;
  sent_at: number;
  message: string;
  text: string | null;
  touches: TouchInput[];
  regions?: string[];
  fulfills_request_id?: string | null;
  status: EventStatus;
  resent_as?: number;
}

/** What the AI receives for one event. */
export interface PresentedEvent {
  seq: number;
  event_id: string;
  age_sec: number;
  age: string;
  message: string;
  text: string | null;
  touches: TouchInput[];
  regions?: string[];
  fulfills_request_id?: string | null;
}

/** Things the app hears about on its stream, each with an increasing stream seq so it can resume. */
export type AppNotice =
  | { kind: "reply"; id: number; text: string; at: number }
  | { kind: "expired"; id: number; seq: number; event_id: string }
  | { kind: "delivered"; id: number; seq: number }
  | ({ kind: "touch_request"; id: number; at: number } & TouchRequest);

/** A notice before it gets its stream id. */
type NoticeBody = AppNotice extends infer N ? (N extends AppNotice ? Omit<N, "id"> : never) : never;

export interface ConverseResult {
  status: "events" | "waiting" | "superseded";
  events: PresentedEvent[];
  last_seq: number;
  dropped_expired_count: number;
}

export interface Clock {
  now(): number;
  setTimeout(fn: () => void, ms: number): unknown;
  clearTimeout(handle: unknown): void;
}

export const systemClock: Clock = {
  now: () => Date.now(),
  setTimeout: (fn, ms) => setTimeout(fn, ms),
  clearTimeout: (handle) => clearTimeout(handle as ReturnType<typeof setTimeout>),
};

/** What survives a restart (a Durable Object being evicted): events, request ids and the notice log. */
export interface RoomSnapshot {
  nextSeq: number;
  events: RoomEvent[];
  nextNoticeId: number;
  notices: AppNotice[];
  regions?: string[] | null;
}

export interface RoomOptions {
  ttlMs?: number;
  graceMs?: number;
  clock?: Clock;
  /** How many app notices to keep for clients that reconnect. */
  noticeLog?: number;
  /** Called after every change worth saving. */
  onChange?: () => void;
}

interface Waiter {
  epoch: number;
  resolve: (reason: "event" | "timeout" | "superseded") => void;
  timer: unknown;
}

export class Room {
  readonly ttlMs: number;
  readonly graceMs: number;
  private readonly clock: Clock;
  private readonly noticeLimit: number;

  private nextSeq = 1;
  private readonly events = new Map<number, RoomEvent>();
  private readonly byRequestId = new Map<string, number>();
  private waiter: Waiter | null = null;
  private waiterEpoch = 0;
  private graceUntil = 0;
  private graceTimer: unknown = null;
  private lastState: RoomState = "IDLE";

  private nextNoticeId = 1;
  private readonly notices: AppNotice[] = [];
  private readonly noticeListeners = new Set<(notice: AppNotice) => void>();
  private readonly stateListeners = new Set<(state: RoomState) => void>();
  private readonly onChange: () => void;

  constructor(options: RoomOptions = {}) {
    this.ttlMs = options.ttlMs ?? 600_000;
    this.graceMs = options.graceMs ?? 60_000;
    this.clock = options.clock ?? systemClock;
    this.noticeLimit = options.noticeLog ?? 500;
    this.onChange = options.onChange ?? (() => {});
  }

  snapshot(): RoomSnapshot {
    // Acknowledged events older than the TTL are of no further use.
    const now = this.clock.now();
    const events = [...this.events.values()].filter((e) => e.status !== "ACKED" || now - e.sent_at <= this.ttlMs);
    return { nextSeq: this.nextSeq, events, nextNoticeId: this.nextNoticeId, notices: [...this.notices], regions: this.regions };
  }

  restore(snapshot: RoomSnapshot): void {
    this.nextSeq = snapshot.nextSeq;
    this.events.clear();
    this.byRequestId.clear();
    for (const event of snapshot.events) {
      this.events.set(event.seq, { ...event });
      if (event.request_id) this.byRequestId.set(event.request_id, event.seq);
    }
    this.nextNoticeId = snapshot.nextNoticeId;
    this.notices.splice(0, this.notices.length, ...snapshot.notices);
    this.regions = snapshot.regions ?? null;
  }

  /* ---------------------------------------------------------------- app side */

  /** A send from the app. The same `request_id` returns the same event (retries are safe). */
  addEvent(input: AppEventInput): RoomEvent {
    if (input.request_id) {
      const existing = this.byRequestId.get(input.request_id);
      if (existing !== undefined) return this.events.get(existing)!;
    }
    const seq = this.nextSeq++;
    const event: RoomEvent = {
      seq,
      event_id: `evt_${seq}_${Math.random().toString(36).slice(2, 8)}`,
      request_id: input.request_id,
      // Trust the phone's send time only within reason; a wrong clock must not make events instantly stale.
      sent_at: this.reasonableTime(input.sent_at),
      message: input.message,
      text: input.text ?? null,
      touches: input.touches ?? [],
      status: "PENDING",
    };
    if (input.regions) {
      event.regions = input.regions;
      this.regions = input.regions;
    }
    if (input.fulfills_request_id) event.fulfills_request_id = input.fulfills_request_id;
    this.events.set(seq, event);
    if (input.request_id) this.byRequestId.set(input.request_id, seq);
    this.onChange();
    this.wakeWaiter();
    return event;
  }

  /** Re-sends an expired event as a new one, timestamped now. */
  resend(seq: number): RoomEvent | null {
    const old = this.events.get(seq);
    if (!old || old.status !== "EXPIRED") return null;
    if (old.resent_as) return this.events.get(old.resent_as) ?? null;
    const fresh = this.addEvent({
      message: old.message, text: old.text, touches: old.touches, sent_at: this.clock.now(),
      regions: old.regions, fulfills_request_id: old.fulfills_request_id,
    });
    old.resent_as = fresh.seq;
    return fresh;
  }

  get state(): RoomState {
    if (this.waiter) return "LISTENING";
    if (this.clock.now() < this.graceUntil) return "RECONNECTING";
    return "IDLE";
  }

  get lastSeq(): number {
    return this.nextSeq - 1;
  }

  event(seq: number): RoomEvent | undefined {
    return this.events.get(seq);
  }

  noticesAfter(id: number): AppNotice[] {
    return this.notices.filter((n) => n.id > id);
  }

  onNotice(listener: (notice: AppNotice) => void): () => void {
    this.noticeListeners.add(listener);
    return () => this.noticeListeners.delete(listener);
  }

  onState(listener: (state: RoomState) => void): () => void {
    this.stateListeners.add(listener);
    return () => this.stateListeners.delete(listener);
  }

  /** Expires stale events now (also run periodically so the app hears about expiry promptly). */
  sweep(): number {
    const now = this.clock.now();
    let count = 0;
    for (const event of this.events.values()) {
      if ((event.status === "PENDING" || event.status === "DELIVERED") && now - event.sent_at > this.ttlMs) {
        event.status = "EXPIRED";
        count++;
        this.notify({ kind: "expired", seq: event.seq, event_id: event.event_id });
      }
    }
    return count;
  }

  /* ---------------------------------------------------------------- AI side */

  /** Shows a reply on the phone. */
  reply(text: string): void {
    const trimmed = text.trim();
    if (trimmed) {
      this.notify({ kind: "reply", text: trimmed, at: this.clock.now() });
      if (!this.waiter) this.startGrace();
    }
  }

  /** Areas painted on the phone's current photo, as of its latest send (null until it has sent one). */
  regions: string[] | null = null;

  /**
   * Asks the phone to show "TA 想让你亲亲 / 摸摸 TA 的<region>". The region must be one the player painted, once the
   * phone has told us which ones exist.
   */
  requestTouch(input: { region: string; action: TouchRequestAction; retry_reply: string }): TouchRequest {
    const region = input.region.trim();
    if (!region) throw new Error("region 不能为空");
    if (this.regions && !this.regions.includes(region)) {
      throw new Error(this.regions.length
        ? `对方的照片上没有「${region}」这个区域，可选：${this.regions.join("、")}`
        : "对方还没在照片上画任何区域，暂时不能指定部位");
    }
    const request: TouchRequest = {
      request_id: `tr_${this.clock.now().toString(36)}_${Math.random().toString(36).slice(2, 8)}`,
      region,
      action: input.action,
      retry_reply: input.retry_reply.trim() || "不是这里啦……",
    };
    this.notify({ kind: "touch_request", at: this.clock.now(), ...request });
    if (!this.waiter) this.startGrace();
    return request;
  }

  /** Non-blocking: acknowledge, then take whatever is fresh. */
  pull(ackSeq?: number): ConverseResult {
    this.ack(ackSeq);
    const dropped = this.sweep();
    const events = this.take(ackSeq);
    if (!this.waiter) this.startGrace();
    return { status: events.length ? "events" : "waiting", events, last_seq: this.lastSeq, dropped_expired_count: dropped };
  }

  /**
   * Acknowledge, show [reply], then return fresh events at once or wait for the next one for at most [waitMs].
   * [signal] aborts the wait when the client cancels the call.
   */
  async converse(args: { reply?: string; ackSeq?: number; waitMs: number; signal?: AbortSignal }): Promise<ConverseResult> {
    if (args.reply) this.reply(args.reply);
    this.ack(args.ackSeq);
    const epoch = ++this.waiterEpoch;
    // A newer call takes over: the old one returns "superseded" right away.
    if (this.waiter) this.finishWaiter(this.waiter, "superseded");
    let dropped = this.sweep();
    let events = this.take(args.ackSeq);
    if (events.length) {
      // The AI is about to generate a reply to these events and call poke_converse again.
      this.startGrace();
      return { status: "events", events, last_seq: this.lastSeq, dropped_expired_count: dropped };
    }
    const outcome = await new Promise<"event" | "timeout" | "superseded">((resolve) => {
      const waiter: Waiter = { epoch, resolve, timer: null };
      waiter.timer = this.clock.setTimeout(() => this.finishWaiter(waiter, "timeout"), args.waitMs);
      args.signal?.addEventListener("abort", () => this.finishWaiter(waiter, "timeout"), { once: true });
      this.waiter = waiter;
      this.endGrace();
      this.emitState();
    });
    if (outcome === "superseded" || epoch !== this.waiterEpoch) {
      return { status: "superseded", events: [], last_seq: this.lastSeq, dropped_expired_count: 0 };
    }
    if (outcome === "timeout") {
      this.startGrace();
      return { status: "waiting", events: [], last_seq: this.lastSeq, dropped_expired_count: 0 };
    }
    dropped += this.sweep();
    events = this.take(args.ackSeq);
    // Keep the dot yellow (RECONNECTING) while the AI thinks and replies, instead of snapping straight to IDLE.
    this.startGrace();
    return { status: events.length ? "events" : "waiting", events, last_seq: this.lastSeq, dropped_expired_count: dropped };
  }

  /* ---------------------------------------------------------------- internals */

  private ack(ackSeq?: number): void {
    if (ackSeq === undefined || !Number.isFinite(ackSeq)) return;
    for (const event of this.events.values()) {
      if (event.seq <= ackSeq && (event.status === "DELIVERED" || event.status === "PENDING")) event.status = "ACKED";
    }
    this.onChange();
  }

  /**
   * Fresh events for the AI, oldest first. PENDING ones are always included. DELIVERED (not yet acknowledged) ones
   * are handed out again only when the call carries an `ack_seq` below them: the AI said what it last received, so
   * anything after that was lost. A call without `ack_seq` doesn't follow the protocol; its earlier deliveries are
   * taken as received so they don't repeat forever.
   */
  private take(ackSeq?: number): PresentedEvent[] {
    const now = this.clock.now();
    const out: PresentedEvent[] = [];
    for (const event of [...this.events.values()].sort((a, b) => a.seq - b.seq)) {
      if (event.status === "DELIVERED" && ackSeq === undefined) {
        event.status = "ACKED";
        continue;
      }
      if (event.status !== "PENDING" && event.status !== "DELIVERED") continue;
      if (event.status === "PENDING") this.notify({ kind: "delivered", seq: event.seq });
      event.status = "DELIVERED";
      const ageSec = Math.max(0, Math.round((now - event.sent_at) / 1000));
      out.push({
        seq: event.seq,
        event_id: event.event_id,
        age_sec: ageSec,
        age: describeAge(ageSec),
        message: event.message,
        text: event.text,
        touches: event.touches,
        ...(event.regions ? { regions: event.regions } : {}),
        ...(event.fulfills_request_id ? { fulfills_request_id: event.fulfills_request_id } : {}),
      });
    }
    return out;
  }

  private wakeWaiter(): void {
    if (this.waiter) this.finishWaiter(this.waiter, "event");
  }

  private finishWaiter(waiter: Waiter, reason: "event" | "timeout" | "superseded"): void {
    if (this.waiter !== waiter) {
      // Already finished (or replaced): still settle a superseded call.
      if (reason === "superseded") waiter.resolve("superseded");
      return;
    }
    this.clock.clearTimeout(waiter.timer);
    this.waiter = null;
    waiter.resolve(reason);
  }

  private startGrace(): void {
    this.graceUntil = this.clock.now() + this.graceMs;
    if (this.graceTimer) this.clock.clearTimeout(this.graceTimer);
    this.graceTimer = this.clock.setTimeout(() => {
      this.graceTimer = null;
      this.emitState();
    }, this.graceMs + 1);
    this.emitState();
  }

  private endGrace(): void {
    this.graceUntil = 0;
    if (this.graceTimer) this.clock.clearTimeout(this.graceTimer);
    this.graceTimer = null;
  }

  private emitState(): void {
    const state = this.state;
    if (state === this.lastState) return;
    this.lastState = state;
    for (const listener of this.stateListeners) listener(state);
  }

  private notify(notice: NoticeBody): void {
    const full = { ...notice, id: this.nextNoticeId++ } as AppNotice;
    this.notices.push(full);
    if (this.notices.length > this.noticeLimit) this.notices.splice(0, this.notices.length - this.noticeLimit);
    for (const listener of this.noticeListeners) listener(full);
    this.onChange();
  }

  private reasonableTime(sentAt?: number): number {
    const now = this.clock.now();
    if (sentAt === undefined || !Number.isFinite(sentAt)) return now;
    // A phone clock ahead of ours, or far behind, falls back to arrival time.
    if (sentAt > now || now - sentAt > 5 * 60_000) return now;
    return sentAt;
  }
}

export function describeAge(sec: number): string {
  if (sec < 5) return "刚刚";
  if (sec < 60) return `${sec}秒前`;
  const min = Math.floor(sec / 60);
  if (min < 60) return `${min}分钟前`;
  return `${Math.floor(min / 60)}小时前`;
}
