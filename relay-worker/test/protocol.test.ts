import { describe, expect, it } from "vitest";
import {
  BridgeEvent,
  buildBarkPayload,
  buildDedupKey,
  extractBearerToken,
  timingSafeEqual,
} from "../src/types";

describe("DualPhoneBridge relay helpers", () => {
  it("builds stable dedup keys ignoring surrounding whitespace", () => {
    const a = buildDedupKey({
      source: "android",
      appId: "com.tencent.mm",
      title: " Alice ",
      body: "Hello world\n",
    });
    const b = buildDedupKey({
      source: "android",
      appId: "com.tencent.mm",
      title: "Alice",
      body: "Hello world",
    });
    expect(a).toBe(b);
  });

  it("marks OTP/verification messages as timeSensitive for Bark", () => {
    const event: BridgeEvent = {
      id: "1",
      type: "notification",
      source: "android",
      appId: "com.chase.sig.android",
      appName: "Chase",
      title: "Security Alert",
      body: "Your verification code is 482910.",
      timestamp: Date.now(),
    };
    const payload = buildBarkPayload(event);
    expect(payload.title).toBe("[Chase] Security Alert");
    expect(payload.level).toBe("timeSensitive");
    expect(payload.group).toBe("Chase");
  });

  it("avoids duplicate app name prefix when title equals appName", () => {
    const event: BridgeEvent = {
      id: "2",
      type: "notification",
      source: "android",
      appId: "com.tencent.mm",
      appName: "微信",
      title: "微信",
      body: "你收到了一条新消息",
      timestamp: Date.now(),
    };
    const payload = buildBarkPayload(event);
    expect(payload.title).toBe("微信");
    expect(payload.level).toBe("timeSensitive");
  });

  it("extracts token from Authorization header, X-Bridge-Token, or query string", () => {
    const req1 = new Request("https://example.com/ws", {
      headers: { Authorization: "Bearer secret-1" },
    });
    expect(extractBearerToken(req1, new URL(req1.url))).toBe("secret-1");

    const req2 = new Request("https://example.com/ws", {
      headers: { "X-Bridge-Token": "secret-2" },
    });
    expect(extractBearerToken(req2, new URL(req2.url))).toBe("secret-2");

    const req3 = new Request("https://example.com/ws?token=secret-3");
    expect(extractBearerToken(req3, new URL(req3.url))).toBe("secret-3");
  });

  it("compares tokens safely", () => {
    expect(timingSafeEqual("abc123", "abc123")).toBe(true);
    expect(timingSafeEqual("abc123", "abc124")).toBe(false);
    expect(timingSafeEqual("abc123", "abc")).toBe(false);
  });
});
