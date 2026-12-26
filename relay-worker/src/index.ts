import { BridgeHub } from "./bridgeHub";
import {
  BridgeEvent,
  Env,
  extractBearerToken,
  timingSafeEqual,
} from "./types";

export { BridgeHub };

function unauthorized(): Response {
  return Response.json(
    { ok: false, error: "Unauthorized: invalid or missing bridge token" },
    { status: 401 }
  );
}

function isAuthorized(request: Request, url: URL, env: Env): boolean {
  const expected = env.BRIDGE_TOKEN?.trim();
  if (!expected) {
    return false;
  }
  const provided = extractBearerToken(request, url);
  if (!provided) {
    return false;
  }
  return timingSafeEqual(provided, expected);
}

function getHubStub(env: Env): DurableObjectStub {
  const id = env.BRIDGE_HUB.idFromName("primary-bridge");
  return env.BRIDGE_HUB.get(id);
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    // Public liveness check (does not expose any private data)
    if (url.pathname === "/health") {
      return Response.json({
        ok: true,
        service: "dual-phone-bridge-relay",
        barkConfigured: Boolean(env.BARK_DEVICE_KEY?.trim()),
      });
    }

    if (!isAuthorized(request, url, env)) {
      return unauthorized();
    }

    const hub = getHubStub(env);

    // 1. WebSocket endpoint for Android Hub (or optional viewer)
    if (url.pathname === "/ws") {
      return hub.fetch(request);
    }

    // 2. iOS Shortcuts fallback endpoint: forwards iPhone SMS to Samsung over WebSocket
    if (url.pathname === "/api/ios-sms" && request.method === "POST") {
      let body: Record<string, unknown>;
      try {
        body = (await request.json()) as Record<string, unknown>;
      } catch {
        return Response.json({ ok: false, error: "Invalid JSON body" }, { status: 400 });
      }

      const sender = String(body.sender || body.title || "iPhone SMS");
      const content = String(body.content || body.body || body.message || "").trim();
      if (!content) {
        return Response.json({ ok: false, error: "Missing SMS content" }, { status: 400 });
      }

      const event: BridgeEvent = {
        id: crypto.randomUUID(),
        type: "sms",
        source: "ios",
        appId: "com.apple.MobileSMS",
        appName: "iPhone 短信 (云端中继)",
        title: sender,
        body: content,
        timestamp: Date.now(),
        pushToBark: false,
      };

      return hub.fetch("https://hub.internal/internal/event", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(event),
      });
    }

    // 3. HTTP fallback for Android -> iPhone (in case WebSocket is temporarily reconnecting)
    if (url.pathname === "/api/android-notify" && request.method === "POST") {
      let body: Partial<BridgeEvent>;
      try {
        body = (await request.json()) as Partial<BridgeEvent>;
      } catch {
        return Response.json({ ok: false, error: "Invalid JSON body" }, { status: 400 });
      }

      const event: BridgeEvent = {
        id: body.id || crypto.randomUUID(),
        type: body.type || "notification",
        source: "android",
        appId: body.appId || "unknown",
        appName: body.appName || body.appId || "Android",
        title: body.title || "",
        body: body.body || "",
        timestamp: body.timestamp || Date.now(),
        pushToBark: body.pushToBark ?? true,
        group: body.group,
        level: body.level,
      };

      return hub.fetch("https://hub.internal/internal/event", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(event),
      });
    }

    // 4. Inspect recent relayed event history
    if (url.pathname === "/api/history" && request.method === "GET") {
      return hub.fetch(
        `https://hub.internal/internal/history${url.search}`,
        { method: "GET" }
      );
    }

    return Response.json({ ok: false, error: "Not Found" }, { status: 404 });
  },
};
