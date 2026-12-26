export interface Env {
  BRIDGE_HUB: DurableObjectNamespace;
  BRIDGE_TOKEN: string;
  BARK_DEVICE_KEY?: string;
  BARK_SERVER_URL?: string;
  DEDUP_WINDOW_SECONDS?: string;
}

export type BridgeSource = "android" | "ios";

export interface BridgeEvent {
  id: string;
  type: "notification" | "sms" | "call" | "clipboard";
  source: BridgeSource;
  appId: string;
  appName: string;
  title: string;
  body: string;
  timestamp: number;
  /** Whether the relay should forward this event to iPhone via Bark */
  pushToBark?: boolean;
  /** Optional Bark group / sound override */
  group?: string;
  level?: "active" | "timeSensitive" | "passive";
}

export interface ClientEnvelope {
  action: "event" | "ack" | "sync_history";
  event?: BridgeEvent;
  eventIds?: string[];
  limit?: number;
}

export interface ServerEnvelope {
  action: "event" | "ack" | "history" | "error";
  event?: BridgeEvent;
  events?: BridgeEvent[];
  eventId?: string;
  forwardedToBark?: boolean;
  deduplicated?: boolean;
  error?: string;
}

export interface BarkPayload {
  title: string;
  body: string;
  group: string;
  level: "active" | "timeSensitive" | "passive";
  isArchive: string;
}

export function buildDedupKey(event: Pick<BridgeEvent, "source" | "appId" | "title" | "body">): string {
  return `${event.source}|${event.appId}|${event.title.trim()}|${event.body.trim()}`;
}

export function buildBarkPayload(event: BridgeEvent): BarkPayload {
  const prefix = event.appName && event.appName !== event.title ? `[${event.appName}] ` : "";
  const title = `${prefix}${event.title || event.appName || "DualPhoneBridge"}`.trim();
  const body = event.body?.trim() || "(无正文内容)";

  return {
    title,
    body,
    group: event.group || event.appName || "AndroidBridge",
    // Default to timeSensitive so relayed notifications pop up immediately on iPhone
    // (including during Focus/Do Not Disturb when Time Sensitive Notifications are enabled)
    level: event.level || "timeSensitive",
    isArchive: "1",
  };
}

export function extractBearerToken(request: Request, url: URL): string | null {
  const auth = request.headers.get("Authorization");
  if (auth && auth.startsWith("Bearer ")) {
    return auth.slice("Bearer ".length).trim();
  }
  const headerToken = request.headers.get("X-Bridge-Token");
  if (headerToken) {
    return headerToken.trim();
  }
  const queryToken = url.searchParams.get("token");
  if (queryToken) {
    return queryToken.trim();
  }
  return null;
}

export function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let mismatch = 0;
  for (let i = 0; i < a.length; i++) {
    mismatch |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return mismatch === 0;
}
