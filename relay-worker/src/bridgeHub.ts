import { DurableObject } from "cloudflare:workers";
import {
  BridgeEvent,
  ClientEnvelope,
  Env,
  ServerEnvelope,
  buildBarkPayload,
  buildDedupKey,
} from "./types";

const MAX_STORED_EVENTS = 500;
const MAX_PENDING_ANDROID = 100;

export class BridgeHub extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);

    // Handle "ping" -> "pong" at the edge without waking the Durable Object from hibernation
    this.ctx.setWebSocketAutoResponse(
      new WebSocketRequestResponsePair("ping", "pong")
    );

    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }

  private initSchema(): void {
    this.ctx.storage.sql.exec(`
      CREATE TABLE IF NOT EXISTS events (
        id TEXT PRIMARY KEY,
        source TEXT NOT NULL,
        type TEXT NOT NULL,
        app_id TEXT NOT NULL,
        app_name TEXT NOT NULL,
        title TEXT NOT NULL,
        body TEXT NOT NULL,
        dedup_key TEXT NOT NULL,
        timestamp INTEGER NOT NULL,
        created_at INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS idx_events_created_at ON events(created_at DESC);
      CREATE INDEX IF NOT EXISTS idx_events_dedup ON events(dedup_key, created_at DESC);

      CREATE TABLE IF NOT EXISTS pending_android (
        id TEXT PRIMARY KEY,
        payload TEXT NOT NULL,
        created_at INTEGER NOT NULL
      );
    `);
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    // WebSocket upgrade for Android Hub (or optional desktop viewer)
    if (url.pathname === "/ws") {
      if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
        return new Response("Expected WebSocket Upgrade", { status: 426 });
      }
      const role = (url.searchParams.get("role") || "android").toLowerCase();
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);

      this.ctx.acceptWebSocket(server, [role]);

      if (role === "android") {
        this.flushPendingForAndroid(server);
      }

      return new Response(null, { status: 101, webSocket: client });
    }

    // Internal HTTP ingestion (from iOS Shortcuts /api/ios-sms or Android HTTP fallback)
    if (url.pathname === "/internal/event" && request.method === "POST") {
      const event = (await request.json()) as BridgeEvent;
      const result = await this.processEvent(event);
      return Response.json(result);
    }

    if (url.pathname === "/internal/history" && request.method === "GET") {
      const limit = Math.min(
        Math.max(Number(url.searchParams.get("limit") || 50), 1),
        200
      );
      return Response.json({
        events: this.listHistory(limit),
        connectedAndroid: this.ctx.getWebSockets("android").length,
        connectedViewers: this.ctx.getWebSockets("viewer").length,
      });
    }

    return new Response("Not Found", { status: 404 });
  }

  async webSocketMessage(
    ws: WebSocket,
    rawMessage: string | ArrayBuffer
  ): Promise<void> {
    const text =
      typeof rawMessage === "string"
        ? rawMessage
        : new TextDecoder().decode(rawMessage);

    if (text === "ping") {
      ws.send("pong");
      return;
    }

    let envelope: ClientEnvelope;
    try {
      envelope = JSON.parse(text) as ClientEnvelope;
    } catch {
      this.safeSend(ws, { action: "error", error: "Invalid JSON envelope" });
      return;
    }

    if (envelope.action === "event" && envelope.event) {
      const result = await this.processEvent(envelope.event, ws);
      this.safeSend(ws, {
        action: "ack",
        eventId: envelope.event.id,
        forwardedToBark: result.forwardedToBark,
        deduplicated: result.deduplicated,
      });
      return;
    }

    if (envelope.action === "ack" && envelope.eventIds?.length) {
      for (const id of envelope.eventIds) {
        this.ctx.storage.sql.exec(
          "DELETE FROM pending_android WHERE id = ?",
          id
        );
      }
      return;
    }

    if (envelope.action === "sync_history") {
      const limit = Math.min(Math.max(envelope.limit || 50, 1), 200);
      this.safeSend(ws, {
        action: "history",
        events: this.listHistory(limit),
      });
    }
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    try {
      ws.close();
    } catch {
      // ignore already closed socket
    }
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    try {
      ws.close(1011, "WebSocket error");
    } catch {
      // ignore
    }
  }

  private async processEvent(
    event: BridgeEvent,
    originSocket?: WebSocket
  ): Promise<{ ok: boolean; deduplicated: boolean; forwardedToBark: boolean }> {
    const now = Date.now();
    const normalized: BridgeEvent = {
      id: event.id || crypto.randomUUID(),
      type: event.type || "notification",
      source: event.source,
      appId: event.appId || "unknown",
      appName: event.appName || event.appId || "Unknown",
      title: event.title || "",
      body: event.body || "",
      timestamp: event.timestamp || now,
      pushToBark: event.pushToBark,
      group: event.group,
      level: event.level,
    };

    const dedupKey = buildDedupKey(normalized);
    const dedupWindowMs =
      Math.max(Number(this.env.DEDUP_WINDOW_SECONDS || 15), 0) * 1000;

    if (dedupWindowMs > 0) {
      const cutoff = now - dedupWindowMs;
      const existing = this.ctx.storage.sql
        .exec(
          "SELECT id FROM events WHERE dedup_key = ? AND created_at >= ? LIMIT 1",
          dedupKey,
          cutoff
        )
        .toArray();
      if (existing.length > 0) {
        return { ok: true, deduplicated: true, forwardedToBark: false };
      }
    }

    this.ctx.storage.sql.exec(
      `INSERT OR REPLACE INTO events
        (id, source, type, app_id, app_name, title, body, dedup_key, timestamp, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      normalized.id,
      normalized.source,
      normalized.type,
      normalized.appId,
      normalized.appName,
      normalized.title,
      normalized.body,
      dedupKey,
      normalized.timestamp,
      now
    );

    // Keep table bounded
    this.ctx.storage.sql.exec(
      `DELETE FROM events WHERE id NOT IN (
        SELECT id FROM events ORDER BY created_at DESC LIMIT ?
      )`,
      MAX_STORED_EVENTS
    );

    let forwardedToBark = false;

    // Direction 1: Android -> iPhone (via Bark APNs push)
    if (normalized.source === "android" && normalized.pushToBark !== false) {
      forwardedToBark = await this.forwardToBark(normalized);
    }

    // Direction 2: iOS (e.g. remote Shortcuts SMS) -> Android via WebSocket (or offline queue)
    if (normalized.source === "ios") {
      const androidSockets = this.ctx
        .getWebSockets("android")
        .filter((s) => s !== originSocket);

      if (androidSockets.length > 0) {
        for (const sock of androidSockets) {
          this.safeSend(sock, { action: "event", event: normalized });
        }
      } else {
        this.enqueuePendingAndroid(normalized, now);
      }
    }

    // Broadcast to any connected viewer sockets (e.g. optional desktop dashboard)
    for (const viewer of this.ctx.getWebSockets("viewer")) {
      if (viewer !== originSocket) {
        this.safeSend(viewer, { action: "event", event: normalized });
      }
    }

    return { ok: true, deduplicated: false, forwardedToBark };
  }

  private enqueuePendingAndroid(event: BridgeEvent, now: number): void {
    this.ctx.storage.sql.exec(
      "INSERT OR REPLACE INTO pending_android (id, payload, created_at) VALUES (?, ?, ?)",
      event.id,
      JSON.stringify(event),
      now
    );
    this.ctx.storage.sql.exec(
      `DELETE FROM pending_android WHERE id NOT IN (
        SELECT id FROM pending_android ORDER BY created_at DESC LIMIT ?
      )`,
      MAX_PENDING_ANDROID
    );
  }

  private flushPendingForAndroid(ws: WebSocket): void {
    const rows = this.ctx.storage.sql
      .exec("SELECT id, payload FROM pending_android ORDER BY created_at ASC")
      .toArray();

    for (const row of rows) {
      try {
        const event = JSON.parse(String(row.payload)) as BridgeEvent;
        this.safeSend(ws, { action: "event", event });
        this.ctx.storage.sql.exec(
          "DELETE FROM pending_android WHERE id = ?",
          String(row.id)
        );
      } catch {
        // drop malformed entry
        this.ctx.storage.sql.exec(
          "DELETE FROM pending_android WHERE id = ?",
          String(row.id)
        );
      }
    }
  }

  private listHistory(limit: number): BridgeEvent[] {
    const rows = this.ctx.storage.sql
      .exec(
        `SELECT id, source, type, app_id, app_name, title, body, timestamp
         FROM events ORDER BY created_at DESC LIMIT ?`,
        limit
      )
      .toArray();

    return rows.map((row) => ({
      id: String(row.id),
      source: String(row.source) as BridgeEvent["source"],
      type: String(row.type) as BridgeEvent["type"],
      appId: String(row.app_id),
      appName: String(row.app_name),
      title: String(row.title),
      body: String(row.body),
      timestamp: Number(row.timestamp),
    }));
  }

  private async forwardToBark(event: BridgeEvent): Promise<boolean> {
    const deviceKey = this.env.BARK_DEVICE_KEY?.trim();
    if (!deviceKey) {
      return false;
    }
    const baseUrl = (this.env.BARK_SERVER_URL || "https://api.day.app").replace(
      /\/+$/,
      ""
    );
    const payload = buildBarkPayload(event);

    try {
      const response = await fetch(`${baseUrl}/${encodeURIComponent(deviceKey)}`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json; charset=utf-8",
        },
        body: JSON.stringify(payload),
      });
      return response.ok;
    } catch {
      return false;
    }
  }

  private safeSend(ws: WebSocket, envelope: ServerEnvelope): void {
    try {
      ws.send(JSON.stringify(envelope));
    } catch {
      // socket may have closed between checks
    }
  }
}
