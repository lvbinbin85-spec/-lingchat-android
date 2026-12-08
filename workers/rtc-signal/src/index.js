const MAX_SIGNAL_BYTES = 48 * 1024;
const ALLOWED_TYPES = new Set(["offer", "answer", "ice", "restart", "hangup", "ping"]);

function decodeBase64Url(value) {
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const padded = normalized + "=".repeat((4 - normalized.length % 4) % 4);
  const binary = atob(padded);
  return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

async function verifyTicket(token, secret, expectedCallId) {
  if (!secret || token.length > 8192) return null;
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  let header, claims;
  try {
    header = JSON.parse(new TextDecoder().decode(decodeBase64Url(parts[0])));
    claims = JSON.parse(new TextDecoder().decode(decodeBase64Url(parts[1])));
  } catch { return null; }
  if (header.alg !== "HS256" || claims.purpose !== "rtc-signal") return null;
  if (claims.callId !== expectedCallId || typeof claims.sub !== "string" || typeof claims.peerId !== "string") return null;
  if (claims.sub === claims.peerId) return null;
  const now = Math.floor(Date.now() / 1000);
  if (typeof claims.exp !== "number" || claims.exp <= now) return null;
  if (typeof claims.iat === "number" && claims.iat > now + 60) return null;
  try {
    const key = await crypto.subtle.importKey(
      "raw", new TextEncoder().encode(secret),
      { name: "HMAC", hash: "SHA-256" }, false, ["verify"]
    );
    const valid = await crypto.subtle.verify(
      "HMAC", key, decodeBase64Url(parts[2]),
      new TextEncoder().encode(parts[0] + "." + parts[1])
    );
    return valid ? claims : null;
  } catch { return null; }
}

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/healthz") {
      return json({ status: "ok", service: "xiaxiaoji-rtc-signal" });
    }
    if (!url.pathname.startsWith("/ws/") || request.method !== "GET") {
      return json({ error: "NOT_FOUND" }, 404);
    }
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return json({ error: "WEBSOCKET_REQUIRED" }, 426);
    }
    const callId = url.pathname.slice("/ws/".length);
    if (!/^[0-9a-f-]{36}$/i.test(callId)) return json({ error: "INVALID_CALL_ID" }, 400);
    const authorization = request.headers.get("Authorization") ?? "";
    const token = authorization.startsWith("Bearer ") ? authorization.slice(7) : "";
    const claims = await verifyTicket(token, env.RTC_SIGNALING_JWT_SECRET, callId);
    if (!claims) return json({ error: "INVALID_SIGNAL_TICKET" }, 401);

    const room = env.CALL_ROOMS.get(env.CALL_ROOMS.idFromName(callId));
    const headers = new Headers(request.headers);
    headers.set("x-rtc-user", claims.sub);
    headers.set("x-rtc-peer", claims.peerId);
    headers.set("x-rtc-call", claims.callId);
    return room.fetch(new Request(request, { headers }));
  }
};

export class CallRoom {
  constructor(state, env) {
    this.state = state;
    this.env = env;
  }

  async fetch(request) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return json({ error: "WEBSOCKET_REQUIRED" }, 426);
    }
    const userId = request.headers.get("x-rtc-user");
    const peerId = request.headers.get("x-rtc-peer");
    const callId = request.headers.get("x-rtc-call");
    if (!userId || !peerId || !callId || userId === peerId) {
      return json({ error: "INVALID_SIGNAL_IDENTITY" }, 401);
    }
    if (await this.state.storage.get("ended")) {
      return json({ error: "CALL_ALREADY_ENDED" }, 410);
    }
    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    this.state.acceptWebSocket(server);
    server.serializeAttachment({ userId, peerId, callId, connectedAt: Date.now() });

    const pendingKey = "pending:" + userId;
    const pending = (await this.state.storage.get(pendingKey)) ?? [];
    for (const event of pending) {
      try { server.send(JSON.stringify(event)); } catch { break; }
    }
    await this.state.storage.delete(pendingKey);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(socket, message) {
    const attachment = socket.deserializeAttachment();
    if (!attachment || typeof message !== "string" || message.length > MAX_SIGNAL_BYTES) {
      socket.close(1008, "Invalid signaling message");
      return;
    }
    if (await this.state.storage.get("ended")) {
      socket.close(1000, "Call already ended");
      return;
    }
    const now = Date.now();
    const windowStart = Number(attachment.rateWindowStart ?? 0);
    const withinWindow = windowStart > 0 && now - windowStart < 60_000;
    const messageCount = withinWindow ? Number(attachment.messageCount ?? 0) + 1 : 1;
    attachment.rateWindowStart = withinWindow ? windowStart : now;
    attachment.messageCount = messageCount;
    if (messageCount > 180) {
      socket.close(1008, "Signaling rate limit exceeded");
      return;
    }
    socket.serializeAttachment(attachment);
    let input;
    try { input = JSON.parse(message); } catch {
      socket.close(1008, "Malformed JSON");
      return;
    }
    if (!input || !ALLOWED_TYPES.has(input.type)) {
      socket.close(1008, "Unsupported signaling event");
      return;
    }
    if (input.type === "ping") {
      try { socket.send(JSON.stringify({ type: "pong", at: Date.now() })); } catch {}
      return;
    }

    const payload = {};
    if (input.type === "offer" || input.type === "answer") {
      if (!input.sdp || typeof input.sdp !== "string" || input.sdp.length > 24000) {
        socket.close(1008, "Invalid session description");
        return;
      }
      payload.sdp = input.sdp;
    } else if (input.type === "ice") {
      if (!input.candidate || typeof input.candidate !== "string" || input.candidate.length > 4096) {
        socket.close(1008, "Invalid ICE candidate");
        return;
      }
      payload.candidate = input.candidate;
      if (typeof input.sdpMid === "string") payload.sdpMid = input.sdpMid.slice(0, 128);
      if (Number.isInteger(input.sdpMLineIndex)) payload.sdpMLineIndex = input.sdpMLineIndex;
    }

    const envelope = { type: input.type, from: attachment.userId, payload, at: Date.now() };
    const recipientKey = "pending:" + attachment.peerId;
    const peerSockets = this.state.getWebSockets().filter((candidate) => {
      const meta = candidate.deserializeAttachment();
      return meta?.userId === attachment.peerId && meta?.peerId === attachment.userId;
    });

    if (peerSockets.length > 0) {
      for (const peerSocket of peerSockets) {
        try { peerSocket.send(JSON.stringify(envelope)); } catch {}
      }
    } else if (input.type !== "hangup") {
      const current = (await this.state.storage.get(recipientKey)) ?? [];
      const fresh = current.filter((item) => Date.now() - item.at < 60_000);
      fresh.push(envelope);
      await this.state.storage.put(recipientKey, fresh.slice(-32));
      await this.state.storage.setAlarm(Date.now() + 60_000);
    }

    if (input.type === "hangup") {
      await this.state.storage.put("ended", Date.now());
      await this.state.storage.delete("pending:" + attachment.userId);
      await this.state.storage.delete(recipientKey);
      await this.state.storage.setAlarm(Date.now() + 16 * 60_000);
      for (const activeSocket of this.state.getWebSockets()) {
        try { activeSocket.close(1000, "Call ended"); } catch {}
      }
    }
  }

  async webSocketClose(socket) {
    const attachment = socket.deserializeAttachment();
    if (!attachment) return;
    const peers = this.state.getWebSockets().filter((candidate) => {
      const meta = candidate.deserializeAttachment();
      return meta?.userId === attachment.peerId && meta?.peerId === attachment.userId;
    });
    for (const peer of peers) {
      try { peer.send(JSON.stringify({ type: "peer.disconnected", from: attachment.userId, at: Date.now() })); } catch {}
    }
  }

  async webSocketError(socket) {
    try { socket.close(1011, "Signaling socket error"); } catch {}
  }

  async alarm() {
    await this.state.storage.deleteAll();
  }
}
