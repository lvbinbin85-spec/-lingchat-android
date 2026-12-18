import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import cors from "@fastify/cors";
import helmet from "@fastify/helmet";
import jwt from "@fastify/jwt";
import rateLimit from "@fastify/rate-limit";
import websocket from "@fastify/websocket";
import bcrypt from "bcryptjs";
import { Prisma, PrismaClient } from "./generated/prisma/client.js";
import { PrismaPg } from "@prisma/adapter-pg";
import { z } from "zod";
import { createHash, createHmac, createSign, createPrivateKey, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { spawn } from "node:child_process";
import { Transform, type Readable } from "node:stream";
import { createMediaUploadTicket, verifyMediaUploadTicket } from "./media-upload-ticket.js";
import { S3Client, PutObjectCommand, GetObjectCommand } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { AccessToken } from "livekit-server-sdk";
import { NOVEL_MARKET_SOURCES } from "./novels/market-source-catalog.js";
import { resolveNovelTerritory } from "./novels/rights-territory.js";

const port = Number(process.env.PORT ?? 8080);
const host = process.env.HOST ?? "0.0.0.0";
const jwtSecret = process.env.JWT_SECRET ?? "";

if (jwtSecret.length < 32) {
  throw new Error("JWT_SECRET must be set to a random value of at least 32 characters.");
}
if (!process.env.DATABASE_URL) {
  throw new Error("DATABASE_URL must be configured before the API can start.");
}

const prismaAdapter = new PrismaPg({
  connectionString: process.env.DATABASE_URL,
  max: 5,
  connectionTimeoutMillis: 5000,
  idleTimeoutMillis: 30000
});
const prisma = new PrismaClient({ adapter: prismaAdapter });
// Render routes requests through a loopback proxy. Trust only that local proxy so
// rate limiting uses the forwarded client IP without trusting arbitrary clients.
const trustedProxyAddresses = ["127.0.0.1", "::1"];
const configuredRateLimitMax = Number.parseInt(process.env.API_GLOBAL_RATE_LIMIT_MAX ?? "120", 10);
const globalRateLimitMax = Number.isFinite(configuredRateLimitMax)
  ? Math.min(10000, Math.max(1, configuredRateLimitMax))
  : 120;
const app = Fastify({
  logger: true,
  bodyLimit: 1024 * 1024,
  trustProxy: trustedProxyAddresses
});
// Uploads arrive as an unbuffered stream; the media route checks the signed
// size ticket before forwarding each chunk to object storage.
app.addContentTypeParser("application/octet-stream", (request, payload, done) => {
  done(null, payload);
});
const connectedSockets = new Map<string, Set<{ send: (data: string) => void; readyState: number }>>();
const socketSessionIds = new WeakMap<object, string>();
type ActiveRtcCall = {
  callId: string;
  conversationId: string;
  callerId: string;
  callerName: string;
  calleeId: string;
  calleeName: string;
  participants: Array<{
    userId: string;
    displayName: string;
    status: "RINGING" | "ACCEPTED" | "REJECTED";
    cloudflarePublishSessionId?: string;
    cloudflareAudioTrackName?: string;
    cloudflareVideoTrackName?: string;
    cloudflareSubscribeSessionId?: string;
  }>;
  mediaType: "AUDIO" | "VIDEO";
  roomName: string;
  transport: "P2P" | "LIVEKIT" | "CLOUDFLARE";
  status: "RINGING" | "ACCEPTED";
  expiresAt: Date | null;
};
const activeRtcCalls = new Map<string, ActiveRtcCall>();
// P2P signaling is hosted by this API process as a fallback transport, so Cloudflare Worker/GitHub linking is optional.
const rtcSignalSockets = new Map<string, Set<{ socket: any; userId: string; peerId: string }>>();
const rtcSignalPending = new Map<string, Array<{ targetUserId: string; event: Record<string, unknown>; at: number }>>();
const rtcCallTimeouts = new Map<string, NodeJS.Timeout>();
const cloudflareCallTimeouts = new Map<string, NodeJS.Timeout>();
type NovelBatchSyncRun = {
  id: string;
  status: "running" | "completed" | "failed";
  startedAt: string;
  finishedAt?: string;
  exitCode?: number | null;
  output: string;
};
const novelBatchSyncRuns = new Map<string, NovelBatchSyncRun>();
let activeNovelBatchSyncRunId: string | null = null;

function hasNovelBatchSyncAuthorization(request: FastifyRequest): boolean {
  const expected = process.env.NOVEL_BATCH_SYNC_TOKEN?.trim() ?? "";
  const authorization = request.headers.authorization ?? "";
  const provided = authorization.startsWith("Bearer ") ? authorization.slice(7) : "";
  if (expected.length < 48 || provided.length !== expected.length) return false;
  return timingSafeEqual(Buffer.from(provided, "utf8"), Buffer.from(expected, "utf8"));
}

function sendRealtimeEvent(userId: string, event: Record<string, unknown>) {
  const sockets = connectedSockets.get(userId);
  if (!sockets) return;
  const payload = JSON.stringify(event);
  for (const socket of sockets) {
    if (socket.readyState === 1) socket.send(payload);
  }
}

type FirebaseServiceAccount = { project_id: string; client_email: string; private_key: string; token_uri?: string };
let firebaseAccessToken: string | null = null;
let firebaseAccessTokenExpiresAt = 0;

function inspectFirebaseServiceAccount(): { account: FirebaseServiceAccount | null; status: string } {
  const direct = process.env.FIREBASE_SERVICE_ACCOUNT_JSON?.trim();
  const encoded = process.env.FIREBASE_SERVICE_ACCOUNT_JSON_BASE64?.trim();
  const raw = direct || (encoded ? Buffer.from(encoded, "base64").toString("utf8") : "");
  if (!raw.trim()) return { account: null, status: "missing" };

  let parsed: unknown;
  try {
    parsed = JSON.parse(raw.trim());
    if (typeof parsed === "string") parsed = JSON.parse(parsed);
  } catch {
    return { account: null, status: "invalid_json" };
  }
  if (!parsed || typeof parsed !== "object") return { account: null, status: "invalid_json" };
  const value = parsed as Partial<FirebaseServiceAccount>;
  if (typeof value.project_id !== "string" || !value.project_id) {
    return { account: null, status: "missing_project_id" };
  }
  if (typeof value.client_email !== "string" || !value.client_email) {
    return { account: null, status: "missing_client_email" };
  }
  if (typeof value.private_key !== "string" || !value.private_key) {
    return { account: null, status: "missing_private_key" };
  }

  // Normalize PEMs copied into a single-line Render secret. Accept both
  // normal JSON newlines and over-escaped newline sequences; never log the key.
  let privateKey = value.private_key.trim();
  if (privateKey.startsWith('"') && privateKey.endsWith('"')) {
    privateKey = privateKey.slice(1, -1);
  }
  privateKey = privateKey
    .replace(/\\+r\\+n/g, "\n")
    .replace(/\\+n/g, "\n")
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n");
  if (!privateKey.includes("-----BEGIN")) {
    const decoded = Buffer.from(privateKey, "base64").toString("utf8").trim();
    if (decoded.startsWith("-----BEGIN")) privateKey = decoded;
  }

  try {
    const parsedKey = createPrivateKey(privateKey);
    if (parsedKey.asymmetricKeyType !== "rsa") {
      return { account: null, status: "unsupported_key_type" };
    }
  } catch {
    return { account: null, status: "invalid_private_key" };
  }
  return { account: { ...value, private_key: privateKey } as FirebaseServiceAccount, status: "ready" };
}

function getFirebaseServiceAccount(): FirebaseServiceAccount | null {
  return inspectFirebaseServiceAccount().account;
}
function firebasePushIsConfigured() {
  return getFirebaseServiceAccount() !== null;
}

function firebaseOAuthTokenUrl(account: FirebaseServiceAccount) {
  return account.token_uri?.trim() || "https://oauth2.googleapis.com/token";
}

function firebaseMessagesEndpoint(projectId: string) {
  const base = (process.env.FIREBASE_MESSAGING_API_BASE_URL || "https://fcm.googleapis.com/v1/projects").replace(/\/+$/, "");
  return base + "/" + encodeURIComponent(projectId) + "/messages:send";
}

async function getFirebaseAccessToken(account: FirebaseServiceAccount) {
  if (firebaseAccessToken && Date.now() < firebaseAccessTokenExpiresAt) return firebaseAccessToken;
  const now = Math.floor(Date.now() / 1000);
  const encode = (value: unknown) => Buffer.from(JSON.stringify(value)).toString("base64url");
  const unsigned = encode({ alg: "RS256", typ: "JWT" }) + "." + encode({
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: firebaseOAuthTokenUrl(account),
    iat: now,
    exp: now + 3600
  });
  // Parse the normalized service-account PEM once per token refresh. Using
  // a KeyObject also makes malformed/unsupported credentials fail here rather
  // than later in the HTTP request path, without ever logging key material.
  const privateKey = createPrivateKey(account.private_key);
  if (privateKey.asymmetricKeyType !== "rsa") {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_KEY_MUST_BE_RSA");
  }
  const signer = createSign("RSA-SHA256");
  signer.update(unsigned);
  signer.end();
  const assertion = unsigned + "." + signer.sign(privateKey, "base64url");
  const response = await fetch(firebaseOAuthTokenUrl(account), {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion
    })
  });
  if (!response.ok) throw new Error("FIREBASE_OAUTH_FAILED_" + response.status);
  const payload = await response.json() as { access_token?: string; expires_in?: number };
  if (!payload.access_token) throw new Error("FIREBASE_OAUTH_TOKEN_MISSING");
  firebaseAccessToken = payload.access_token;
  firebaseAccessTokenExpiresAt = Date.now() + Math.max(60, (payload.expires_in ?? 3600) - 60) * 1000;
  return firebaseAccessToken;
}

async function sendFirebaseMessage(account: FirebaseServiceAccount, message: Record<string, unknown>) {
  const endpoint = firebaseMessagesEndpoint(account.project_id);
  let attempt = 0;
  let refreshedAfterUnauthorized = false;

  while (attempt < 3) {
    let accessToken: string;
    try {
      accessToken = await getFirebaseAccessToken(account);
    } catch (error) {
      if (attempt >= 2) throw error;
      await new Promise((resolve) => setTimeout(resolve, 300 * (attempt + 1)));
      attempt += 1;
      continue;
    }

    let response: Response;
    try {
      response = await fetch(endpoint, {
        method: "POST",
        headers: {
          authorization: "Bearer " + accessToken,
          "content-type": "application/json"
        },
        body: JSON.stringify({ message }),
        signal: AbortSignal.timeout(15000)
      });
    } catch (error) {
      if (attempt >= 2) throw error;
      await new Promise((resolve) => setTimeout(resolve, 300 * (attempt + 1)));
      attempt += 1;
      continue;
    }

    // A cached OAuth token can expire early or be revoked. Refresh it once
    // before reporting the push as failed.
    if (response.status === 401 && !refreshedAfterUnauthorized) {
      firebaseAccessToken = null;
      firebaseAccessTokenExpiresAt = 0;
      refreshedAfterUnauthorized = true;
      continue;
    }

    if ([408, 429, 500, 502, 503, 504].includes(response.status) && attempt < 2) {
      const retryAfterSeconds = Number(response.headers.get("retry-after") ?? "0");
      const delayMs = retryAfterSeconds > 0
        ? Math.min(1500, retryAfterSeconds * 1000)
        : 350 * (attempt + 1);
      await new Promise((resolve) => setTimeout(resolve, delayMs));
      attempt += 1;
      continue;
    }
    return response;
  }
  throw new Error("FCM_SEND_RETRIES_EXHAUSTED");
}

/**
 * Process-wide FCM request gate. The slot is handed directly to the next
 * waiting sender, so bursts of messages across many users cannot multiply
 * each fan-out's worker count into an unbounded number of outbound requests.
 */
const MAX_CONCURRENT_FCM_SENDS = 20;
let activeFcmSends = 0;
const waitingFcmSenders: Array<() => void> = [];

async function withFcmSendSlot<T>(operation: () => Promise<T>): Promise<T> {
  if (activeFcmSends >= MAX_CONCURRENT_FCM_SENDS) {
    await new Promise<void>((resolve) => waitingFcmSenders.push(resolve));
  } else {
    activeFcmSends += 1;
  }
  try {
    return await operation();
  } finally {
    const next = waitingFcmSenders.shift();
    if (next) next();
    else activeFcmSends -= 1;
  }
}

/**
 * Keep each fan-out loop bounded too. A user may have many authorized
 * installations; every token is attempted, without a fixed device-count cap.
 */
async function forEachWithConcurrency<T>(
  items: readonly T[],
  concurrency: number,
  action: (item: T) => Promise<void>
): Promise<void> {
  let nextIndex = 0;
  const workerCount = Math.min(items.length, Math.max(1, Math.floor(concurrency)));
  await Promise.all(Array.from({ length: workerCount }, async () => {
    while (true) {
      const currentIndex = nextIndex++;
      if (currentIndex >= items.length) return;
      const item = items[currentIndex];
      if (item !== undefined) {
        await withFcmSendSlot(() => action(item));
      }
    }
  }));
}

async function sendIncomingCallPush(call: ActiveRtcCall, recipientId: string) {
  const account = getFirebaseServiceAccount();
  if (!account) {
    app.log.warn({ callId: call.callId }, "FCM incoming call push skipped: Firebase service account is not configured");
    return;
  }
  const devices = await prisma.pushDevice.findMany({
    where: { userId: recipientId },
    select: { token: true }
  });
  if (devices.length === 0) {
    app.log.warn({ callId: call.callId, recipientId }, "FCM incoming call push skipped: recipient has no registered device");
    return;
  }
  await forEachWithConcurrency(devices, 20, async ({ token }) => {
    const response = await sendFirebaseMessage(account, {
      token,
      data: {
        type: "call.invite",
        callId: call.callId,
        conversationId: call.conversationId,
        callerId: call.callerId,
        callerName: call.callerName,
        mediaType: call.mediaType
      },
      android: { priority: "HIGH", ttl: "45s" }
    });
    if (!response.ok) {
      const errorBody = await response.json().catch(() => ({})) as {
        error?: { details?: Array<{ errorCode?: string }>; status?: string; message?: string }
      };
      const unregistered = errorBody.error?.details?.some((detail) => detail.errorCode === "UNREGISTERED");
      if (unregistered) {
        await prisma.pushDevice.deleteMany({ where: { token, userId: recipientId } });
        app.log.warn({ callId: call.callId, recipientId }, "FCM removed an unregistered device token");
      } else {
        app.log.warn({
          callId: call.callId,
          recipientId,
          status: response.status,
          fcmStatus: errorBody.error?.status
        }, "FCM incoming call push failed");
      }
    } else {
      app.log.info({ callId: call.callId, recipientId }, "FCM incoming call push accepted");
    }
  });
}

async function sendNewMessagePush(
  message: {
    id: string;
    conversationId: string;
    senderId: string;
    content: string;
    type: string;
    sender: { displayName: string };
  },
  recipientId: string
) {
  const account = getFirebaseServiceAccount();
  if (!account) {
    app.log.warn({ messageId: message.id, recipientId }, "FCM new message push skipped: Firebase service account is not configured");
    return;
  }

  const devices = await prisma.pushDevice.findMany({
    where: { userId: recipientId },
    select: { token: true }
  });
  if (devices.length === 0) {
    app.log.warn({ messageId: message.id, recipientId }, "FCM new message push skipped: recipient has no registered device");
    return;
  }

  const senderName = message.sender.displayName || "好友";
  const preview = message.type === "IMAGE" ? "给你发了一张图片"
    : message.type === "VIDEO" ? "给你发了一段视频"
    : message.type === "VOICE" ? "给你发了一条语音"
    : message.type === "FILE" ? "给你发了一个文件"
    : message.content.replace(/[\r\n]+/g, " ").slice(0, 120);

  await forEachWithConcurrency(devices, 20, async ({ token }) => {
    const response = await sendFirebaseMessage(account, {
      token,
      // A notification payload lets Android's system tray deliver user-visible
      // alerts even when the app process is not running. Foreground delivery is
      // still handled by XiaXiaoJiMessagingService using the same data payload.
      notification: { title: senderName, body: preview },
      data: {
        type: "message.new",
        messageId: message.id,
        conversationId: message.conversationId,
        senderId: message.senderId,
        senderName,
        messageType: message.type,
        preview
      },
      android: {
        priority: "HIGH",
        ttl: "86400s",
        notification: {
          channel_id: "chat_messages",
          click_action: "com.lingchat.app.OPEN_CHAT"
        }
      }
    });

    if (!response.ok) {
      const errorBody = await response.json().catch(() => ({})) as {
        error?: { details?: Array<{ errorCode?: string }>; status?: string; message?: string }
      };
      const unregistered = errorBody.error?.details?.some((detail) => detail.errorCode === "UNREGISTERED");
      if (unregistered) {
        await prisma.pushDevice.deleteMany({ where: { token, userId: recipientId } });
        app.log.warn({ messageId: message.id, recipientId }, "FCM removed an unregistered message-push device token");
      } else {
        app.log.warn({ status: response.status, fcmStatus: errorBody.error?.status, recipientId }, "FCM new message push failed");
      }
    } else {
      app.log.info({ messageId: message.id, recipientId }, "FCM new message push accepted");
    }
  });
}

function scheduleNewMessagePush(
  message: {
    id: string;
    conversationId: string;
    senderId: string;
    content: string;
    type: string;
    sender: { displayName: string };
  },
  members: Array<{ userId: string }>,
  senderId: string
) {
  for (const recipient of members) {
    if (recipient.userId === senderId) continue;
    void sendNewMessagePush(message, recipient.userId).catch((error) => {
      app.log.error(
        { error, messageId: message.id, recipientId: recipient.userId },
        "FCM new message push failed"
      );
    });
  }
}

function cloudflareRealtimeEnabled() {
  // Billable media relay is opt-in. Keep it disabled unless the operator
  // explicitly enables it after reviewing Cloudflare's free quota and
  // overage pricing.
  return process.env.CLOUDFLARE_REALTIME_ENABLED === "true";
}

function cloudflareRealtimeIsConfigured() {
  // The published Analytics dataset currently exposes TURN egress, not a
  // confirmed billable SFU+TURN total. Keep SFU closed until full billable
  // usage monitoring has been independently verified and explicitly enabled.
  return cloudflareRealtimeEnabled() &&
    process.env.CLOUDFLARE_SFU_USAGE_MONITOR_CONFIRMED === "true" &&
    Boolean(process.env.CLOUDFLARE_REALTIME_APP_ID && process.env.CLOUDFLARE_REALTIME_APP_SECRET);
}

function cloudflareTurnIsConfigured() {
  return Boolean(process.env.CLOUDFLARE_TURN_KEY_ID && process.env.CLOUDFLARE_TURN_KEY_SECRET);
}

// Conservative application-side safeguards. These reduce exposure but are not
// a Cloudflare billing hard cap; provider egress accounting remains authoritative.
function cloudflareMaxConcurrentCalls() {
  const configured = Number.parseInt(process.env.CLOUDFLARE_MAX_ACTIVE_CALLS ?? "1", 10);
  return Number.isFinite(configured) ? Math.min(10, Math.max(1, configured)) : 1;
}

function cloudflareMaxCallMinutes() {
  const configured = Number.parseInt(process.env.CLOUDFLARE_MAX_CALL_MINUTES ?? "15", 10);
  const normalLimit = Number.isFinite(configured) ? Math.min(60, Math.max(1, configured)) : 15;
  return cloudflareUsageRestrictionLevel >= 2 ? Math.min(5, normalLimit) : normalLimit;
}

function cloudflareUsageThresholdGb(name: string, fallback: number) {
  const configured = Number.parseFloat(process.env[name] ?? String(fallback));
  return Number.isFinite(configured) ? Math.max(1, Math.min(999, configured)) : fallback;
}

const cloudflareUsageThresholds = {
  warning: cloudflareUsageThresholdGb("CLOUDFLARE_USAGE_WARNING_GB", 700),
  restrict: cloudflareUsageThresholdGb("CLOUDFLARE_USAGE_RESTRICT_GB", 800),
  stop: cloudflareUsageThresholdGb("CLOUDFLARE_USAGE_STOP_GB", 900),
  emergency: cloudflareUsageThresholdGb("CLOUDFLARE_USAGE_EMERGENCY_GB", 950)
};
let cloudflareUsageRestrictionLevel = 0;
let cloudflareUsagePollRunning = false;

function currentUtcMonthKey() {
  return new Date().toISOString().slice(0, 7);
}

async function ensureCloudflareUsageTable() {
  await prisma.$executeRawUnsafe(`
    CREATE TABLE IF NOT EXISTS cloudflare_usage_guard (
      month_key TEXT PRIMARY KEY,
      turn_egress_bytes BIGINT NOT NULL DEFAULT 0,
      monitor_ok BOOLEAN NOT NULL DEFAULT FALSE,
      blocked BOOLEAN NOT NULL DEFAULT FALSE,
      alert_level INTEGER NOT NULL DEFAULT 0,
      monitor_error TEXT,
      last_checked_at TIMESTAMPTZ,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    )
  `);
}

async function sendCloudflareUsagePush(level: number, usedGb: number, monthKey: string, text: string) {
  const configuredUserId = process.env.CLOUDFLARE_USAGE_ALERT_USER_ID;
  const userIdentifier = process.env.CLOUDFLARE_USAGE_ALERT_USER_IDENTIFIER;
  const account = getFirebaseServiceAccount();
  if (!account || (!configuredUserId && !userIdentifier)) return false;
  const alertUser = configuredUserId
    ? { id: configuredUserId }
    : await prisma.user.findUnique({ where: { identifier: userIdentifier! }, select: { id: true } });
  if (!alertUser) return false;
  const userId = alertUser.id;
  const devices = await prisma.pushDevice.findMany({
    where: { userId },
    select: { id: true, token: true }
  });
  if (devices.length === 0) return false;
  const accessToken = await getFirebaseAccessToken(account);
  const endpoint = firebaseMessagesEndpoint(account.project_id);
  let delivered = 0;
  await forEachWithConcurrency(devices, 20, async ({ token }) => {
    const response = await fetch(endpoint, {
      method: "POST",
      headers: {
        authorization: "Bearer " + accessToken,
        "content-type": "application/json"
      },
      body: JSON.stringify({
        message: {
          token,
          data: {
            type: "cloudflare.usage",
            level: String(level),
            usedGb: usedGb.toFixed(2),
            month: monthKey,
            title: level >= 3 ? "夏小集流量紧急预警" : "夏小集流量提醒",
            body: text
          },
          android: { priority: "HIGH", ttl: "86400s" }
        }
      })
    });
    if (response.ok) {
      delivered += 1;
      return;
    }
    const errorBody = await response.json().catch(() => ({})) as {
      error?: { details?: Array<{ errorCode?: string }> }
    };
    const unregistered = errorBody.error?.details?.some((detail) => detail.errorCode === "UNREGISTERED");
    if (unregistered || response.status === 404) {
      await prisma.pushDevice.deleteMany({ where: { token, userId } });
    } else {
      app.log.warn({ status: response.status, userId }, "FCM Cloudflare usage alert failed");
    }
  });
  return delivered > 0;
}

async function sendCloudflareUsageAlert(level: number, usedGb: number, monthKey: string) {
  const text = `夏小集 Cloudflare TURN 流量预警：本月已使用 ${usedGb.toFixed(2)} GB，等级 ${level}。`;
  const message = {
    source: "xiaxiaoji-cloudflare-usage-guard",
    level,
    month: monthKey,
    usedGb: Number(usedGb.toFixed(2)),
    thresholdsGb: cloudflareUsageThresholds,
    message: level >= 3
      ? "Cloudflare TURN egress reached the stop threshold. New Cloudflare relay calls are blocked."
      : level === 2
        ? "Cloudflare TURN egress reached the restriction threshold. New relay calls are shortened."
        : "Cloudflare TURN egress usage warning.",
    text,
    content: text
  };
  app.log.warn(message, "Cloudflare usage threshold alert");

  let delivered = false;
  try {
    delivered = await sendCloudflareUsagePush(level, usedGb, monthKey, text) || delivered;
  } catch (error) {
    app.log.error({ error, level }, "FCM Cloudflare usage alert delivery failed");
  }

  const webhook = process.env.CLOUDFLARE_USAGE_ALERT_WEBHOOK_URL;
  if (webhook) {
    try {
      const response = await fetch(webhook, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(message),
        signal: AbortSignal.timeout(10000)
      });
      if (!response.ok) throw new Error("USAGE_ALERT_WEBHOOK_HTTP_" + response.status);
      delivered = true;
    } catch (error) {
      app.log.error({ error, level }, "Cloudflare usage alert webhook delivery failed");
    }
  }
  if (!delivered) {
    app.log.error(
      { level, configuredPushUser: Boolean(process.env.CLOUDFLARE_USAGE_ALERT_USER_ID || process.env.CLOUDFLARE_USAGE_ALERT_USER_IDENTIFIER), configuredFirebase: firebasePushIsConfigured() },
      "No Cloudflare usage alert channel delivered; alert will retry on the next poll"
    );
  }
  return delivered;
}

async function pollCloudflareTurnUsage() {
  if (cloudflareUsagePollRunning) return;
  cloudflareUsagePollRunning = true;
  const monthKey = currentUtcMonthKey();
  try {
    const token = process.env.CLOUDFLARE_ANALYTICS_API_TOKEN;
    const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
    if (!token || !accountId) {
      await prisma.$executeRawUnsafe(
        `INSERT INTO cloudflare_usage_guard (month_key, monitor_ok, monitor_error, last_checked_at)
         VALUES ($1, FALSE, 'Cloudflare Analytics token/account ID missing', NOW())
         ON CONFLICT (month_key) DO UPDATE SET monitor_ok = FALSE,
         monitor_error = EXCLUDED.monitor_error, last_checked_at = NOW(), updated_at = NOW()`,
        monthKey
      );
      cloudflareUsageRestrictionLevel = 3;
      app.log.error("Cloudflare usage monitoring is not configured; relay calls will fail closed");
      return;
    }
    // Cloudflare TURN Analytics date_geq/date_leq filters use the Date scalar,
    // not a timestamp. Send YYYY-MM-DD to avoid GraphQL input coercion failures.
    const monthStart = new Date(Date.UTC(new Date().getUTCFullYear(), new Date().getUTCMonth(), 1)).toISOString().slice(0, 10);
    const today = new Date().toISOString().slice(0, 10);
    const query = `query {
      viewer {
        accounts(filter: { accountTag: "${accountId}" }) {
          callsTurnUsageAdaptiveGroups(
            limit: 10000
            filter: { date_geq: "${monthStart}", date_leq: "${today}" }
          ) {
            sum { egressBytes }
          }
        }
      }
    }`;
    const response = await fetch("https://api.cloudflare.com/client/v4/graphql", {
      method: "POST",
      headers: { authorization: "Bearer " + token, "content-type": "application/json" },
      body: JSON.stringify({ query }),
      signal: AbortSignal.timeout(15000)
    });
    if (!response.ok) throw new Error("CLOUDFLARE_ANALYTICS_HTTP_" + response.status);
    const payload = await response.json() as {
      errors?: Array<{ message?: string }>;
      data?: { viewer?: { accounts?: Array<{ callsTurnUsageAdaptiveGroups?: Array<{ sum?: { egressBytes?: number | string } }> }> } };
    };
    if (payload.errors?.length) {
      const details = payload.errors
        .map((entry) => entry.message ?? "Unknown GraphQL error")
        .join("; ")
        .slice(0, 180);
      throw new Error("CLOUDFLARE_ANALYTICS_QUERY_FAILED: " + details);
    }
    const groups = payload.data?.viewer?.accounts?.[0]?.callsTurnUsageAdaptiveGroups;
    if (!groups) throw new Error("CLOUDFLARE_ANALYTICS_DATA_MISSING");
    const bytes = groups.reduce((total, group) => total + Number(group.sum?.egressBytes ?? 0), 0);
    if (!Number.isFinite(bytes) || bytes < 0) throw new Error("CLOUDFLARE_ANALYTICS_INVALID_BYTES");
    const usedGb = bytes / 1_000_000_000;
    const level = usedGb >= cloudflareUsageThresholds.emergency ? 4
      : usedGb >= cloudflareUsageThresholds.stop ? 3
      : usedGb >= cloudflareUsageThresholds.restrict ? 2
      : usedGb >= cloudflareUsageThresholds.warning ? 1 : 0;
    const rows = await prisma.$queryRawUnsafe<Array<{ alert_level: number }>>(
      "SELECT alert_level FROM cloudflare_usage_guard WHERE month_key = $1",
      monthKey
    );
    const previousLevel = rows[0]?.alert_level ?? 0;
    const blocked = level >= 3;
    await prisma.$executeRawUnsafe(
      `INSERT INTO cloudflare_usage_guard
       (month_key, turn_egress_bytes, monitor_ok, blocked, alert_level, monitor_error, last_checked_at)
       VALUES ($1, $2, TRUE, $3, $4, NULL, NOW())
       ON CONFLICT (month_key) DO UPDATE SET
       turn_egress_bytes = EXCLUDED.turn_egress_bytes,
       monitor_ok = TRUE, blocked = EXCLUDED.blocked,
       alert_level = GREATEST(cloudflare_usage_guard.alert_level, EXCLUDED.alert_level),
       monitor_error = NULL, last_checked_at = NOW(), updated_at = NOW()`,
      monthKey, BigInt(Math.floor(bytes)), blocked, level
    );
    cloudflareUsageRestrictionLevel = level;
    if (blocked) {
      for (const call of [...activeRtcCalls.values()]) {
        if (call.transport !== "CLOUDFLARE") continue;
        notifyRtcCallEnded(call, "usage_limit");
        await clearRtcCall(call.callId);
        app.log.warn({ callId: call.callId, usedGb: Number(usedGb.toFixed(2)) }, "Active Cloudflare call terminated by monthly usage guard");
      }
    }
    if (level > previousLevel) {
      try {
        const delivered = await sendCloudflareUsageAlert(level, usedGb, monthKey);
        if (!delivered) {
          await prisma.$executeRawUnsafe(
            "UPDATE cloudflare_usage_guard SET alert_level = $2 WHERE month_key = $1",
            monthKey, previousLevel
          );
        }
      } catch (error) {
        await prisma.$executeRawUnsafe(
          "UPDATE cloudflare_usage_guard SET alert_level = $2 WHERE month_key = $1",
          monthKey, previousLevel
        );
        app.log.error({ error, level }, "Cloudflare usage alert delivery failed; it will retry on the next poll");
      }
    }
    app.log.info({ monthKey, turnEgressGb: Number(usedGb.toFixed(3)), level, blocked }, "Cloudflare TURN monthly usage refreshed");
  } catch (error) {
    cloudflareUsageRestrictionLevel = 3;
    await prisma.$executeRawUnsafe(
      `INSERT INTO cloudflare_usage_guard (month_key, monitor_ok, monitor_error, last_checked_at)
       VALUES ($1, FALSE, $2, NOW())
       ON CONFLICT (month_key) DO UPDATE SET monitor_ok = FALSE,
       monitor_error = EXCLUDED.monitor_error, last_checked_at = NOW(), updated_at = NOW()`,
      monthKey, error instanceof Error ? error.message.slice(0, 240) : "unknown"
    ).catch((writeError) => app.log.error({ error: writeError }, "Failed to persist usage monitor failure"));
    app.log.error({ error }, "Cloudflare TURN usage monitor failed; relay calls will fail closed");
  } finally {
    cloudflareUsagePollRunning = false;
  }
}

async function cloudflareUsageGuardAllowsCalls() {
  if (process.env.NODE_ENV === "test" && process.env.CLOUDFLARE_USAGE_GUARD_TEST_BYPASS === "true") {
    return true;
  }
  try {
    const rows = await prisma.$queryRawUnsafe<Array<{ monitor_ok: boolean; blocked: boolean; last_checked_at: Date | null }>>(
      "SELECT monitor_ok, blocked, last_checked_at FROM cloudflare_usage_guard WHERE month_key = $1",
      currentUtcMonthKey()
    );
    const state = rows[0];
    return Boolean(state?.monitor_ok && !state.blocked && state.last_checked_at &&
      Date.now() - new Date(state.last_checked_at).getTime() <= 10 * 60 * 1000);
  } catch (error) {
    app.log.error({ error }, "Cloudflare usage guard could not be checked");
    return false;
  }
}



function scheduleCloudflareCallTimeout(call: ActiveRtcCall) {
  if (call.transport !== "CLOUDFLARE" || call.status !== "ACCEPTED" || !call.expiresAt) return;
  const previous = cloudflareCallTimeouts.get(call.callId);
  if (previous) clearTimeout(previous);
  const timeout = setTimeout(() => {
    void (async () => {
      const current = activeRtcCalls.get(call.callId);
      if (!current || current.transport !== "CLOUDFLARE" || current.status !== "ACCEPTED") return;
      notifyRtcCallEnded(current, "max_duration");
      await clearRtcCall(current.callId);
      app.log.warn({ callId: current.callId, maxMinutes: cloudflareMaxCallMinutes() }, "Cloudflare call ended by maximum-duration safeguard");
    })().catch((error) => app.log.error({ error, callId: call.callId }, "Cloudflare maximum-duration safeguard failed"));
  }, Math.max(0, call.expiresAt.getTime() - Date.now()));
  timeout.unref?.();
  cloudflareCallTimeouts.set(call.callId, timeout);
}

async function cloudflareTurnIceServers(userId: string) {
  const keyId = process.env.CLOUDFLARE_TURN_KEY_ID;
  const keySecret = process.env.CLOUDFLARE_TURN_KEY_SECRET;
  if (!keyId || !keySecret) return null;
  const response = await fetch(
    "https://rtc.live.cloudflare.com/v1/turn/keys/" + encodeURIComponent(keyId) + "/credentials/generate-ice-servers",
    {
      method: "POST",
      headers: {
        authorization: "Bearer " + keySecret,
        "content-type": "application/json"
      },
      body: JSON.stringify({ ttl: 86400, customIdentifier: userId })
    }
  );
  const payload = await response.json().catch(() => ({})) as {
    iceServers?: Array<{ urls?: string | string[]; username?: string; credential?: string }>;
    errorCode?: string;
    errorDescription?: string;
  };
  if (!response.ok || !Array.isArray(payload.iceServers) || payload.iceServers.length === 0) {
    throw new Error("CLOUDFLARE_TURN_CREDENTIALS_FAILED_HTTP_" + response.status);
  }
  return payload.iceServers;
}

async function cloudflareRealtimeRequest<T>(
  path: string,
  init: { method?: "GET" | "POST" | "PUT"; body?: unknown } = {}
): Promise<T> {
  const appId = process.env.CLOUDFLARE_REALTIME_APP_ID;
  const appSecret = process.env.CLOUDFLARE_REALTIME_APP_SECRET;
  if (!cloudflareRealtimeEnabled()) throw new Error("CLOUDFLARE_REALTIME_DISABLED");
  if (!appId || !appSecret) throw new Error("CLOUDFLARE_REALTIME_NOT_CONFIGURED");
  const response = await fetch("https://rtc.live.cloudflare.com/v1/apps/" + encodeURIComponent(appId) + path, {
    method: init.method ?? "GET",
    headers: {
      authorization: "Bearer " + appSecret,
      "content-type": "application/json"
    },
    ...(init.body === undefined ? {} : { body: JSON.stringify(init.body) })
  });
  const payload = await response.json().catch(() => ({})) as T & {
    errorCode?: string;
    errorDescription?: string;
  };
  if (!response.ok) {
    throw new Error("CLOUDFLARE_REALTIME_" + response.status + "_" +
      (payload.errorCode ?? payload.errorDescription ?? "REQUEST_FAILED"));
  }
  return payload;
}

function liveKitIsConfigured() {
  return Boolean(process.env.LIVEKIT_URL && process.env.LIVEKIT_API_KEY && process.env.LIVEKIT_API_SECRET);
}

async function getRtcIceServers(userId: string): Promise<Array<{ urls: string[]; username?: string; credential?: string }>> {
  const fallback = [{ urls: ["stun:stun.cloudflare.com:3478", "stun:stun.cloudflare.com:443"] }];
  const raw = process.env.RTC_ICE_SERVERS_JSON;
  if (raw) {
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed) || parsed.length === 0) throw new Error("RTC_ICE_SERVERS_JSON must be a non-empty JSON array");
    return parsed.map((entry) => {
      if (!entry || typeof entry !== "object") throw new Error("Invalid ICE server entry");
      const item = entry as { urls?: unknown; username?: unknown; credential?: unknown };
      const urls = typeof item.urls === "string" ? [item.urls] : item.urls;
      if (!Array.isArray(urls) || urls.length === 0 || !urls.every((url) => typeof url === "string" && /^(stun|stuns|turn|turns):/i.test(url))) throw new Error("Invalid ICE server urls");
      if (item.username !== undefined && typeof item.username !== "string") throw new Error("Invalid ICE username");
      if (item.credential !== undefined && typeof item.credential !== "string") throw new Error("Invalid ICE credential");
      return { urls: urls as string[], ...(typeof item.username === "string" ? { username: item.username } : {}), ...(typeof item.credential === "string" ? { credential: item.credential } : {}) };
    });
  }

  // Use managed TURN only while the monthly egress monitor is healthy and below
  // the 900 GB stop threshold. The first 1,000 GB/month is Cloudflare's free tier.
  if (cloudflareTurnIsConfigured()) {
    if (!(await cloudflareUsageGuardAllowsCalls())) {
      app.log.warn({ userId }, "TURN relay disabled because the monthly egress safety monitor is not healthy");
      return fallback;
    }
    try {
      const relayServers = await cloudflareTurnIceServers(userId);
      if (relayServers && relayServers.length > 0) {
        const normalized = relayServers.flatMap((entry) => {
          const urls = typeof entry.urls === "string" ? [entry.urls] : entry.urls;
          if (!Array.isArray(urls) || urls.length === 0 || !urls.every((url) => typeof url === "string" && /^(stun|stuns|turn|turns):/i.test(url))) return [];
          return [{
            urls,
            ...(typeof entry.username === "string" ? { username: entry.username } : {}),
            ...(typeof entry.credential === "string" ? { credential: entry.credential } : {})
          }];
        });
        if (normalized.length > 0) {
          app.log.info({ userId, iceServerCount: normalized.length }, "Short-lived P2P TURN credentials generated");
          return normalized;
        }
        throw new Error("CLOUDFLARE_TURN_ICE_SERVER_RESPONSE_INVALID");
      }
    } catch (error) {
      app.log.warn({ error, userId }, "P2P TURN credential generation failed; using STUN fallback");
    }
  }
  return fallback;
}

function rtcSignalingIsConfigured() {
  const value = process.env.RTC_SIGNALING_URL;
  const secret = process.env.RTC_SIGNALING_JWT_SECRET ?? "";
  if (!value || secret.length < 32) return false;
  try {
    const url = new URL(value);
    return url.protocol === "https:" && Boolean(url.hostname);
  } catch {
    return false;
  }
}

function createP2pSignalTicket(call: ActiveRtcCall, userId: string, peerId: string) {
  const secret = process.env.RTC_SIGNALING_JWT_SECRET;
  if (!secret || secret.length < 32) throw new Error("RTC_SIGNALING_SECRET_NOT_CONFIGURED");
  const now = Math.floor(Date.now() / 1000);
  const encode = (value: unknown) => Buffer.from(JSON.stringify(value)).toString("base64url");
  const unsigned = [
    encode({ alg: "HS256", typ: "JWT" }),
    // This ticket is scoped to one active call and the exact peer pair. A longer
    // lifetime lets mobile WebSocket reconnects recover during long calls; the
    // signaling route still rejects the ticket immediately once the call ends.
    encode({ sub: userId, peerId, callId: call.callId, purpose: "rtc-signal", iat: now, exp: now + 24 * 60 * 60 })
  ].join(".");
  const signature = createHmac("sha256", secret).update(unsigned).digest("base64url");
  return unsigned + "." + signature;
}

async function createLiveKitParticipantToken(call: ActiveRtcCall, userId: string, displayName: string) {
  const apiKey = process.env.LIVEKIT_API_KEY;
  const apiSecret = process.env.LIVEKIT_API_SECRET;
  if (!apiKey || !apiSecret || !process.env.LIVEKIT_URL) {
    throw new Error("LIVEKIT_NOT_CONFIGURED");
  }
  const token = new AccessToken(apiKey, apiSecret, {
    identity: userId,
    name: displayName,
    ttl: "1h"
  });
  token.addGrant({
    roomJoin: true,
    room: call.roomName,
    canPublish: true,
    canSubscribe: true,
    canPublishData: true
  });
  return token.toJwt();
}

function assertOneToOneRtcCall(call: ActiveRtcCall) {
  const participantIds = call.participants.map((participant) => participant.userId);
  const uniqueParticipantIds = new Set(participantIds);
  if (
    call.participants.length !== 2 ||
    uniqueParticipantIds.size !== 2 ||
    call.callerId === call.calleeId ||
    !uniqueParticipantIds.has(call.callerId) ||
    !uniqueParticipantIds.has(call.calleeId)
  ) {
    throw new Error("RTC_CALL_MUST_HAVE_EXACTLY_TWO_DISTINCT_FRIENDS");
  }
}

async function persistRtcCall(call: ActiveRtcCall) {
  assertOneToOneRtcCall(call);
  await prisma.rtcCall.upsert({
    where: { callId: call.callId },
    create: {
      callId: call.callId, conversationId: call.conversationId,
      callerId: call.callerId, callerName: call.callerName,
      calleeId: call.calleeId, calleeName: call.calleeName,
      participantsJson: JSON.stringify(call.participants),
      mediaType: call.mediaType, roomName: call.roomName,
      transport: call.transport, status: call.status, expiresAt: call.expiresAt
    },
    update: {
      participantsJson: JSON.stringify(call.participants),
      status: call.status, expiresAt: call.expiresAt, endedAt: null
    }
  });
}

async function restoreRtcCalls() {
  const rows = await prisma.rtcCall.findMany({ where: { status: { in: ["RINGING", "ACCEPTED"] } } });
  const now = Date.now();
  for (const row of rows) {
    try {
      const participants = JSON.parse(row.participantsJson) as ActiveRtcCall["participants"];
      const participantIds = Array.isArray(participants) ? participants.map((entry) => entry.userId) : [];
      const valid = Array.isArray(participants) && participants.length === 2 &&
        new Set(participantIds).size === 2 &&
        participantIds.includes(row.callerId) && participantIds.includes(row.calleeId) &&
        row.callerId !== row.calleeId &&
        participants.every((entry) => typeof entry.userId === "string" &&
          typeof entry.displayName === "string" &&
          ["RINGING", "ACCEPTED", "REJECTED"].includes(entry.status));
      const expired = row.status === "RINGING" && (!row.expiresAt || row.expiresAt.getTime() <= now);
      const cloudflareDeadline = row.status === "ACCEPTED" && row.transport === "CLOUDFLARE"
        ? (row.expiresAt ?? new Date(row.updatedAt.getTime() + cloudflareMaxCallMinutes() * 60 * 1000))
        : null;
      const cloudflareExpired = Boolean(cloudflareDeadline && cloudflareDeadline.getTime() <= now);
      const stale = row.status === "ACCEPTED" && row.updatedAt.getTime() < now - 12 * 60 * 60 * 1000;
      if (!valid || expired || cloudflareExpired || stale) {
        await prisma.rtcCall.update({ where: { callId: row.callId }, data: { status: "ENDED", expiresAt: null, endedAt: new Date() } });
        continue;
      }
      const call: ActiveRtcCall = {
        callId: row.callId, conversationId: row.conversationId,
        callerId: row.callerId, callerName: row.callerName,
        calleeId: row.calleeId, calleeName: row.calleeName,
        participants, mediaType: row.mediaType as ActiveRtcCall["mediaType"],
        roomName: row.roomName, transport: row.transport as ActiveRtcCall["transport"],
        status: row.status as ActiveRtcCall["status"],
        expiresAt: row.transport === "CLOUDFLARE" && row.status === "ACCEPTED"
          ? (row.expiresAt ?? new Date(row.updatedAt.getTime() + cloudflareMaxCallMinutes() * 60 * 1000))
          : row.expiresAt
      };
      activeRtcCalls.set(call.callId, call);
      if (call.status === "RINGING" && call.expiresAt) scheduleRtcCallTimeout(call);
      if (call.status === "ACCEPTED" && call.transport === "CLOUDFLARE" && call.expiresAt) {
        if (!row.expiresAt) await prisma.rtcCall.update({ where: { callId: call.callId }, data: { expiresAt: call.expiresAt } });
        scheduleCloudflareCallTimeout(call);
      }
    } catch (error) {
      app.log.error({ error, callId: row.callId }, "Failed to restore persisted RTC call");
      await prisma.rtcCall.update({ where: { callId: row.callId }, data: { status: "ENDED", expiresAt: null, endedAt: new Date() } });
    }
  }
  app.log.info({ restoredCalls: activeRtcCalls.size }, "Restored active RTC calls from PostgreSQL");
}

async function clearRtcCall(callId: string) {
  const timeout = rtcCallTimeouts.get(callId);
  if (timeout) clearTimeout(timeout);
  rtcCallTimeouts.delete(callId);
  const cloudflareTimeout = cloudflareCallTimeouts.get(callId);
  if (cloudflareTimeout) clearTimeout(cloudflareTimeout);
  cloudflareCallTimeouts.delete(callId);

  // A call is no longer allowed to relay signaling once its durable state is
  // ended, regardless of whether it ended through REST, WebSocket, timeout,
  // or the Cloudflare cost-control switch.
  rtcSignalPending.delete(callId);
  const signalingSockets = rtcSignalSockets.get(callId);
  rtcSignalSockets.delete(callId);
  for (const entry of signalingSockets ?? []) {
    try {
      if (entry.socket.readyState === 1 || entry.socket.readyState === 0) {
        entry.socket.close(1000, "Call ended");
      }
    } catch {}
  }

  activeRtcCalls.delete(callId);
  await prisma.rtcCall.updateMany({
    where: { callId, status: { in: ["RINGING", "ACCEPTED"] } },
    data: { status: "ENDED", expiresAt: null, endedAt: new Date() }
  });
}

function scheduleRtcCallTimeout(call: ActiveRtcCall) {
  if (!call.expiresAt) return;
  const timeout = setTimeout(() => {
    void (async () => {
      const current = activeRtcCalls.get(call.callId);
      if (!current) return;
      const unanswered = current.participants.filter((participant) => participant.status === "RINGING");
      for (const participant of unanswered) {
        participant.status = "REJECTED";
        sendRealtimeEvent(participant.userId, { type: "call.ended", callId: current.callId, reason: "no_answer" });
        notifyRtcCallParticipants(current, { type: "call.participant_timeout", callId: current.callId, userId: participant.userId });
      }
      current.expiresAt = null;
      const joined = current.participants.filter((participant) => participant.status === "ACCEPTED").length;
      if (joined <= 1) {
        notifyRtcCallEnded(current, "no_answer");
        await clearRtcCall(current.callId);
      } else {
        await persistRtcCall(current);
        rtcCallTimeouts.delete(current.callId);
      }
    })().catch((error) => app.log.error({ error, callId: call.callId }, "RTC call timeout persistence failed"));
  }, Math.max(0, call.expiresAt.getTime() - Date.now()));
  timeout.unref?.();
  rtcCallTimeouts.set(call.callId, timeout);
}

function notifyRtcCallEnded(call: ActiveRtcCall, reason: string) {
  for (const participant of call.participants) {
    sendRealtimeEvent(participant.userId, { type: "call.ended", callId: call.callId, reason });
  }
}

// When the operator disables Cloudflare Realtime, stop active Cloudflare calls
// as well as rejecting new SFU API operations. Clients close their local
// PeerConnections after receiving call.ended.
let cloudflareDisableSweepRunning = false;
const cloudflareDisableSweep = setInterval(() => {
  if (cloudflareRealtimeEnabled() || cloudflareDisableSweepRunning) return;
  cloudflareDisableSweepRunning = true;
  void (async () => {
    try {
      for (const call of [...activeRtcCalls.values()]) {
        if (call.transport !== "CLOUDFLARE") continue;
        notifyRtcCallEnded(call, "service_disabled");
        await clearRtcCall(call.callId);
        app.log.warn({ callId: call.callId }, "Cloudflare Realtime call stopped by cost-control switch");
      }
    } finally {
      cloudflareDisableSweepRunning = false;
    }
  })().catch((error) => app.log.error({ error }, "Cloudflare Realtime disable sweep failed"));
}, 15000);
cloudflareDisableSweep.unref?.();

function notifyRtcCallParticipants(
  call: ActiveRtcCall,
  event: Record<string, unknown>,
  excludeUserId?: string
) {
  for (const participant of call.participants) {
    if (participant.status === "ACCEPTED" && participant.userId !== excludeUserId) {
      sendRealtimeEvent(participant.userId, event);
    }
  }
}

await app.register(helmet);
await app.register(cors, {
  origin: (process.env.CORS_ORIGIN ?? "").split(",").filter(Boolean),
  credentials: true
});
function rateLimitIdentity(request: FastifyRequest): string {
  const authorization = request.headers.authorization;
  const match = typeof authorization === "string"
    ? /^Bearer\s+(.+)$/i.exec(authorization.trim())
    : null;
  const token = match?.[1]?.trim();
  if (token) {
    // Never store the bearer token itself as a limiter key.
    return "session:" + createHash("sha256").update(token).digest("hex");
  }
  return "ip:" + request.ip;
}

await app.register(rateLimit, {
  max: globalRateLimitMax,
  timeWindow: "1 minute",
  keyGenerator: rateLimitIdentity
});
await app.register(jwt, { secret: jwtSecret });
await app.register(websocket, { options: { maxPayload: 64 * 1024 } });

const identifierSchema = z.string().trim().min(3).max(190);
const registerSchema = z.object({
  identifier: identifierSchema,
  displayName: z.string().trim().min(1).max(32),
  password: z.string().min(8).max(128),
  deviceId: z.string().uuid().optional()
});
const loginSchema = z.object({
  identifier: identifierSchema,
  password: z.string().min(1).max(128),
  deviceId: z.string().uuid().optional()
});
const authDeviceSchema = z.string().uuid();
const refreshSessionSchema = z.object({
  sessionId: z.string().cuid(),
  deviceId: authDeviceSchema,
  refreshToken: z.string().min(32).max(512)
});
const logoutSessionSchema = refreshSessionSchema.extend({
  fcmToken: z.string().trim().min(20).max(4096).nullable().optional()
});
const upgradeSessionSchema = z.object({ deviceId: authDeviceSchema });
const AUTH_SESSION_TTL_MS = 365 * 24 * 60 * 60 * 1000;

function hashRefreshToken(value: string): string {
  return createHash("sha256").update(value).digest("hex");
}

async function issueAuthSession(userId: string, deviceId: string, legacyJtiHash?: string) {
  const refreshToken = randomBytes(48).toString("base64url");
  const now = new Date();
  const expiresAt = new Date(now.getTime() + AUTH_SESSION_TTL_MS);
  const refreshTokenHash = hashRefreshToken(refreshToken);
  let session: { id: string };

  if (legacyJtiHash) {
    // Bind the old bearer JWT's unique jti to exactly one installation.
    // Repeating the same upgrade from that same installation is safe and
    // idempotently rotates its refresh credential; using the old JWT to mint
    // a different installation session is rejected.
    const legacyBinding = await prisma.authSession.findUnique({
      where: { legacyJtiHash },
      select: { id: true, userId: true, deviceId: true, revokedAt: true }
    });
    if (legacyBinding) {
      if (legacyBinding.userId !== userId ||
          legacyBinding.deviceId !== deviceId ||
          legacyBinding.revokedAt) {
        throw new Error("LEGACY_SESSION_ALREADY_BOUND");
      }
      session = await prisma.authSession.update({
        where: { id: legacyBinding.id },
        data: { refreshTokenHash, expiresAt, lastUsedAt: now },
        select: { id: true }
      });
    } else {
      const existingInstallation = await prisma.authSession.findUnique({
        where: { userId_deviceId: { userId, deviceId } },
        select: { id: true }
      });
      if (existingInstallation) throw new Error("INSTALLATION_SESSION_ALREADY_EXISTS");
      session = await prisma.authSession.create({
        data: {
          userId,
          deviceId,
          refreshTokenHash,
          legacyJtiHash,
          expiresAt,
          lastUsedAt: now
        },
        select: { id: true }
      });
    }
  } else {
    session = await prisma.authSession.upsert({
      where: { userId_deviceId: { userId, deviceId } },
      create: {
        userId,
        deviceId,
        refreshTokenHash,
        expiresAt,
        lastUsedAt: now
      },
      update: {
        // Rotate the session ID on a password-authenticated login so that
        // bearer access tokens from an earlier sign-in stay revoked.
        id: "c" + randomBytes(12).toString("hex"),
        refreshTokenHash,
        legacyJtiHash: null,
        expiresAt,
        lastUsedAt: now,
        revokedAt: null
      },
      select: { id: true }
    });
  }

  const accessToken = app.jwt.sign(
    { sub: userId, sid: session.id, jti: crypto.randomUUID() },
    { expiresIn: "30d" }
  );
  return {
    accessToken,
    refreshToken,
    sessionId: session.id,
    deviceId,
    refreshExpiresAt: expiresAt.toISOString()
  };
}
const pushDeviceSchema = z.object({
  token: z.string().trim().min(20).max(4096),
  platform: z.enum(["ANDROID"]).default("ANDROID"),
  deviceId: z.string().uuid().optional()
});
const messageSchema = z.object({
  conversationId: z.string().cuid(),
  content: z.string().trim().min(1).max(10000)
});
const conversationSchema = z.object({
  participantIds: z.array(z.string().cuid()).min(1).max(49),
  title: z.string().trim().max(80).optional()
});
const friendRequestSchema = z.object({ receiverId: z.string().cuid() });
const wsMessageSchema = z.object({
  type: z.literal("message.send"),
  conversationId: z.string().cuid(),
  content: z.string().trim().min(1).max(10000)
});

function publicUser(user: { id: string; identifier: string; displayName: string; bio: string; gender: string; region: string; profilePublic: boolean; presenceStatus: string; presenceCustomText: string; presenceSymbol: string; avatarUrl: string | null; createdAt: Date }) {
  return {
    id: user.id,
    identifier: user.identifier,
    displayName: user.displayName,
    bio: user.bio,
    gender: user.gender,
    region: user.region,
    profilePublic: user.profilePublic,
    presenceStatus: user.presenceStatus,
    presenceCustomText: user.presenceCustomText,
    presenceSymbol: user.presenceSymbol,
    avatarUrl: user.avatarUrl,
    createdAt: user.createdAt
  };
}

function normalizeIdentifier(value: string): string {
  return value.trim().toLowerCase();
}

async function authenticate(request: FastifyRequest, reply: FastifyReply): Promise<string | null> {
  const authorization = request.headers.authorization;
  if (!authorization?.startsWith("Bearer ")) {
    await reply.code(401).send({ error: "UNAUTHORIZED", message: "请先登录。" });
    return null;
  }
  try {
    const payload = await app.jwt.verify<{ sub: string; sid?: string }>(authorization.slice(7));
    if (!payload.sub) throw new Error("Missing subject");
    // New access tokens are tied to a server-side installation session. This
    // allows a lost device to be revoked immediately while older 0.9.56 tokens
    // remain temporarily compatible for the one-time session upgrade.
    if (payload.sid) {
      const activeSession = await prisma.authSession.findFirst({
        where: {
          id: payload.sid,
          userId: payload.sub,
          revokedAt: null,
          expiresAt: { gt: new Date() }
        },
        select: { id: true }
      });
      if (!activeSession) throw new Error("Session revoked or expired");
    }
    return payload.sub;
  } catch {
    await reply.code(401).send({ error: "INVALID_TOKEN", message: "登录状态已失效，请自动恢复登录或重新验证账号。" });
    return null;
  }
}

async function isBlockedDirectMessage(userId: string, conversationId: string) {
  const conversation = await prisma.conversation.findUnique({
    where: { id: conversationId },
    select: { isGroup: true, members: { select: { userId: true } } }
  });
  if (!conversation || conversation.isGroup) return false;
  const other = conversation.members.find((member) => member.userId !== userId)?.userId;
  if (!other) return false;
  const block = await prisma.friendProfile.findFirst({
    where: { blocked: true, OR: [{ ownerId: userId, friendId: other }, { ownerId: other, friendId: userId }] }
  });
  return Boolean(block);
}

async function createMessage(userId: string, conversationId: string, content: string) {
  const member = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!member || await isBlockedDirectMessage(userId, conversationId)) return null;

  const message = await prisma.message.create({
    data: { conversationId, senderId: userId, content, type: "TEXT" },
    include: { sender: { select: { id: true, displayName: true } } }
  });
  await prisma.conversationMember.updateMany({
    where: { conversationId, isHidden: true },
    data: { isHidden: false }
  });
  await prisma.conversation.update({
    where: { id: conversationId },
    data: { updatedAt: new Date() }
  });

  const members = await prisma.conversationMember.findMany({
    where: { conversationId },
    select: { userId: true }
  });
  const event = JSON.stringify({ type: "message.created", message });
  for (const memberEntry of members) {
    const sockets = connectedSockets.get(memberEntry.userId);
    if (!sockets) continue;
    for (const socket of sockets) {
      if (socket.readyState === 1) socket.send(event);
    }
  }
  scheduleNewMessagePush(message, members, userId);
  return message;
}

app.get("/healthz", async (_request, reply) => {
  try {
    await prisma.$queryRawUnsafe("SELECT 1");
    const firebaseAccount = inspectFirebaseServiceAccount().account;
    const androidProjectId = process.env.FIREBASE_ANDROID_PROJECT_ID?.trim() || null;
    return {
      status: "ok",
      service: "xiaxiaoji-api",
      database: "connected",
      pushConfig: {
        serverCredentialsConfigured: firebaseAccount !== null,
        androidProjectConfigured: androidProjectId !== null,
        projectsMatch: firebaseAccount && androidProjectId
          ? firebaseAccount.project_id === androidProjectId
          : null
      }
    };
  } catch {
    return reply.code(503).send({ status: "error", service: "xiaxiaoji-api", database: "unavailable" });
  }
});

const publicUpdateManifestSchema = z.object({
  packageName: z.literal("com.lingchat.app"),
  versionName: z.string().trim().min(1).max(32),
  versionCode: z.number().int().positive(),
  minSupportedVersionCode: z.number().int().positive(),
  releasedAt: z.string().min(1).max(64),
  notes: z.string().max(8000),
  apkUrl: z.string().url().refine((value) =>
    value.startsWith("https://github.com/lvbinbin85-spec/-lingchat-android/releases/download/")
  ),
  sha256: z.string().regex(/^[a-f0-9]{64}$/i),
  signerSha256: z.string().regex(/^[a-f0-9]{64}$/i),
  apkSizeBytes: z.number().int().positive().max(250 * 1024 * 1024)
}).refine((manifest) => manifest.minSupportedVersionCode <= manifest.versionCode);

const publicUpdateManifestSources = [
  "https://raw.githubusercontent.com/lvbinbin85-spec/-lingchat-android/feature/one-to-one-only/xiaxiaoji-update.json",
  "https://cdn.jsdelivr.net/gh/lvbinbin85-spec/-lingchat-android@update-feed/xiaxiaoji-update.json",
  "https://fastly.jsdelivr.net/gh/lvbinbin85-spec/-lingchat-android@update-feed/xiaxiaoji-update.json",
  "https://github.com/lvbinbin85-spec/-lingchat-android/releases/latest/download/xiaxiaoji-update.json"
] as const;

let publicUpdateManifestCache: {
  manifest: z.infer<typeof publicUpdateManifestSchema>;
  expiresAt: number;
} | null = null;

// A single first-party endpoint gives every app installation the same update
// discovery origin. Mirrored upstreams are checked together and the highest
// valid version wins, so a stale CDN edge cannot hide a newer published APK.
app.get("/v1/app/update-manifest", {
  config: { rateLimit: { max: 60, timeWindow: "1 minute" } }
}, async (request, reply) => {
  reply.header("Cache-Control", "public, max-age=60, stale-if-error=300");
  if (publicUpdateManifestCache && publicUpdateManifestCache.expiresAt > Date.now()) {
    return publicUpdateManifestCache.manifest;
  }

  const attempts = await Promise.allSettled(publicUpdateManifestSources.map(async (source) => {
    const response = await fetch(source, {
      headers: { accept: "application/json", "cache-control": "no-cache" },
      signal: AbortSignal.timeout(4500)
    });
    if (!response.ok) throw new Error("UPSTREAM_HTTP_" + response.status);
    const body = await response.text();
    if (body.length === 0 || body.length > 32 * 1024) throw new Error("UPSTREAM_BODY_SIZE_INVALID");
    const parsed = publicUpdateManifestSchema.safeParse(JSON.parse(body));
    if (!parsed.success) throw new Error("UPSTREAM_MANIFEST_INVALID");
    return parsed.data;
  }));

  const candidates = attempts.flatMap((attempt) =>
    attempt.status === "fulfilled" ? [attempt.value] : []
  );
  const latest = candidates.sort((left, right) => right.versionCode - left.versionCode)[0];
  if (latest) {
    publicUpdateManifestCache = { manifest: latest, expiresAt: Date.now() + 60_000 };
    return latest;
  }

  request.log.warn({
    upstreamCount: publicUpdateManifestSources.length,
    failedCount: attempts.length
  }, "Public update manifest unavailable from all mirrors");
  publicUpdateManifestCache = null;
  return reply.code(503).header("Cache-Control", "no-store").send({
    error: "UPDATE_MANIFEST_UNAVAILABLE",
    message: "官方更新清单暂时无法获取，请稍后重试。"
  });
});

app.post("/v1/auth/register", {
  config: { rateLimit: { max: 5, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const parsed = registerSchema.safeParse(request.body);
  if (!parsed.success) {
    return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.issues });
  }
  const identifier = normalizeIdentifier(parsed.data.identifier);
  const passwordHash = await bcrypt.hash(parsed.data.password, 12);
  try {
    const user = await prisma.user.create({
      data: { identifier, displayName: parsed.data.displayName, passwordHash }
    });
    const deviceId = parsed.data.deviceId ?? crypto.randomUUID();
    const authSession = await issueAuthSession(user.id, deviceId);
    return reply.code(201).send({ ...authSession, tokenType: "Bearer", user: publicUser(user) });
  } catch (error) {
    if (error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2002") {
      return reply.code(409).send({ error: "IDENTIFIER_TAKEN", message: "该手机号或邮箱已注册。" });
    }
    throw error;
  }
});

app.post("/v1/auth/login", {
  config: { rateLimit: { max: 10, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const parsed = loginSchema.safeParse(request.body);
  if (!parsed.success) {
    return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.flatten() });
  }
  const user = await prisma.user.findUnique({
    where: { identifier: normalizeIdentifier(parsed.data.identifier) }
  });
  if (!user || !(await bcrypt.compare(parsed.data.password, user.passwordHash))) {
    return reply.code(401).send({ error: "INVALID_CREDENTIALS", message: "账号或密码不正确。" });
  }
  const deviceId = parsed.data.deviceId ?? crypto.randomUUID();
  const authSession = await issueAuthSession(user.id, deviceId);
  return { ...authSession, tokenType: "Bearer", user: publicUser(user) };
});

app.post("/v1/auth/session/upgrade", {
  config: { rateLimit: { max: 2000, timeWindow: "1 minute" } }
}, async (request, reply) => {
  // Compatibility bridge is only for pre-session JWTs. A modern sid-bearing
  // token cannot be used to mint extra device sessions; new installations
  // must complete their own password/approved-device authentication.
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = upgradeSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_DEVICE_ID" });

  let legacyBindingHash: string;
  try {
    const bearer = (request.headers.authorization ?? "").slice(7);
    const payload = await app.jwt.verify<{ sub: string; sid?: string; jti?: string }>(bearer);
    if (payload.sub !== userId || payload.sid) {
      return reply.code(401).send({
        error: "LEGACY_SESSION_UPGRADE_NOT_ALLOWED",
        message: "当前登录会话已升级，不能用于创建其他设备会话。"
      });
    }
    // Older signed-in clients may have JWTs without a jti claim. Hash the
    // complete verified bearer token as the stable one-time legacy identity.
    legacyBindingHash = hashRefreshToken(payload.jti ?? bearer);
  } catch {
    return reply.code(401).send({ error: "INVALID_LEGACY_SESSION" });
  }

  const user = await prisma.user.findUnique({ where: { id: userId } });
  if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  try {
    const authSession = await issueAuthSession(
      userId,
      parsed.data.deviceId,
      legacyBindingHash
    );
    return { ...authSession, tokenType: "Bearer", user: publicUser(user) };
  } catch (error) {
    if (error instanceof Error &&
        (error.message === "LEGACY_SESSION_ALREADY_BOUND" ||
         error.message === "INSTALLATION_SESSION_ALREADY_EXISTS")) {
      return reply.code(401).send({
        error: "LEGACY_SESSION_ALREADY_BOUND",
        message: "旧设备登录凭据已绑定到其他设备或会话，请重新验证账号。"
      });
    }
    if (error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2002") {
      // Concurrent use of the same legacy jti: retrying from the same device
      // will find the binding; a different device is rejected on next attempt.
      return reply.code(409).send({ error: "LEGACY_SESSION_UPGRADE_RACE" });
    }
    throw error;
  }
});

app.post("/v1/auth/refresh", {
  config: { rateLimit: { max: 2000, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const parsed = refreshSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_REFRESH_REQUEST" });

  const now = new Date();
  const previousHash = hashRefreshToken(parsed.data.refreshToken);
  const existing = await prisma.authSession.findFirst({
    where: {
      id: parsed.data.sessionId,
      deviceId: parsed.data.deviceId,
      refreshTokenHash: previousHash,
      revokedAt: null,
      expiresAt: { gt: now }
    },
    select: { id: true, userId: true }
  });
  if (!existing) {
    return reply.code(401).send({
      error: "REFRESH_SESSION_INVALID",
      message: "设备登录凭据已失效，请重新验证账号。"
    });
  }

  // Rotate the long-lived secret using compare-and-swap so a delayed request
  // cannot overwrite a newer token issued by another app lifecycle callback.
  const nextRefreshToken = randomBytes(48).toString("base64url");
  const nextExpiresAt = new Date(now.getTime() + AUTH_SESSION_TTL_MS);
  const updated = await prisma.authSession.updateMany({
    where: {
      id: existing.id,
      deviceId: parsed.data.deviceId,
      refreshTokenHash: previousHash,
      revokedAt: null,
      expiresAt: { gt: now }
    },
    data: {
      refreshTokenHash: hashRefreshToken(nextRefreshToken),
      expiresAt: nextExpiresAt,
      lastUsedAt: now
    }
  });
  if (updated.count !== 1) {
    return reply.code(409).send({
      error: "REFRESH_ALREADY_ROTATED",
      message: "设备登录状态已在另一请求中更新，请自动重新同步。"
    });
  }

  const user = await prisma.user.findUnique({ where: { id: existing.userId } });
  if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  const accessToken = app.jwt.sign(
    { sub: user.id, sid: existing.id, jti: crypto.randomUUID() },
    { expiresIn: "30d" }
  );
  return {
    accessToken,
    refreshToken: nextRefreshToken,
    sessionId: existing.id,
    deviceId: parsed.data.deviceId,
    refreshExpiresAt: nextExpiresAt.toISOString(),
    tokenType: "Bearer",
    user: publicUser(user)
  };
});

app.post("/v1/auth/logout", async (request, reply) => {
  const parsed = logoutSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_LOGOUT_REQUEST" });
  const session = await prisma.authSession.findFirst({
    where: {
      id: parsed.data.sessionId,
      deviceId: parsed.data.deviceId,
      refreshTokenHash: hashRefreshToken(parsed.data.refreshToken),
      revokedAt: null
    },
    select: { id: true, userId: true, deviceId: true }
  });
  if (session) {
    await prisma.$transaction([
      prisma.authSession.update({
        where: { id: session.id },
        data: { revokedAt: new Date() }
      }),
      prisma.pushDevice.deleteMany({
        where: {
          userId: session.userId,
          deviceId: session.deviceId,
          ...(parsed.data.fcmToken ? { token: parsed.data.fcmToken } : {})
        }
      })
    ]);

    // Close only realtime sockets authenticated by this installation session.
    // Other phones/tablets logged into the same account stay connected.
    const sockets = connectedSockets.get(session.userId);
    for (const activeSocket of sockets ?? []) {
      if (socketSessionIds.get(activeSocket as object) === session.id) {
        (activeSocket as unknown as { close?: (code?: number, reason?: string) => void })
          .close?.(1008, "This installation signed out");
      }
    }
  }
  // Idempotent logout: do not reveal whether a supplied device session existed.
  return reply.code(204).send();
});

app.get("/v1/me", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const user = await prisma.user.findUnique({ where: { id: userId } });
  if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  return { user: publicUser(user) };
});

app.post("/v1/push/devices", { config: { rateLimit: { max: 2000, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = pushDeviceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE", message: "推送设备信息无效。" });

  let claims: { sub: string; sid?: string };
  try {
    claims = await app.jwt.verify<{ sub: string; sid?: string }>(
      (request.headers.authorization ?? "").slice(7)
    );
  } catch {
    return reply.code(401).send({ error: "INVALID_DEVICE_SESSION" });
  }
  if (claims.sub !== userId) return reply.code(401).send({ error: "INVALID_DEVICE_SESSION" });

  if (claims.sid) {
    // Some installed clients omit deviceId in their push payload. Resolve it
    // from the authenticated session; if the client supplies one, still check it.
    const ownerSession = await prisma.authSession.findFirst({
      where: {
        id: claims.sid,
        userId,
        revokedAt: null,
        expiresAt: { gt: new Date() }
      },
      select: { id: true, deviceId: true }
    });
    if (!ownerSession) return reply.code(403).send({ error: "DEVICE_SESSION_MISMATCH" });
    if (parsed.data.deviceId && parsed.data.deviceId !== ownerSession.deviceId) {
      return reply.code(403).send({ error: "DEVICE_SESSION_MISMATCH" });
    }
    const boundDeviceId = ownerSession.deviceId;

    try {
      await prisma.$transaction(async (tx) => {
        const existingToken = await tx.pushDevice.findUnique({
          where: { token: parsed.data.token },
          select: { userId: true, deviceId: true }
        });
        if (existingToken?.deviceId && existingToken.deviceId !== boundDeviceId) {
          throw new Error("PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION");
        }

        // Installation IDs are app-instance scoped, not account scoped. If the
        // user switches accounts on this phone, remove the old account's token.
        await tx.pushDevice.deleteMany({
          where: {
            deviceId: boundDeviceId,
            token: { not: parsed.data.token }
          }
        });
        await tx.pushDevice.upsert({
          where: { token: parsed.data.token },
          create: {
            userId,
            deviceId: boundDeviceId,
            token: parsed.data.token,
            platform: parsed.data.platform
          },
          update: {
            userId,
            deviceId: boundDeviceId,
            platform: parsed.data.platform,
            lastSeenAt: new Date()
          }
        });
      }, { isolationLevel: Prisma.TransactionIsolationLevel.Serializable });
    } catch (error) {
      if (error instanceof Error && error.message === "PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION") {
        return reply.code(409).send({
          error: "PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION",
          message: "该推送令牌已绑定到另一安装实例。"
        });
      }
      if (error instanceof Prisma.PrismaClientKnownRequestError &&
          (error.code === "P2002" || error.code === "P2034")) {
        return reply.code(409).send({
          error: "PUSH_DEVICE_REGISTRATION_CONFLICT",
          message: "设备推送信息发生并发冲突，请稍后自动重试。"
        });
      }
      throw error;
    }
  } else {
    // Compatibility path for old 7-day JWT clients. A legacy JWT may register
    // its exact token but cannot claim an arbitrary installation ID.
    if (parsed.data.deviceId) {
      return reply.code(401).send({ error: "DEVICE_SESSION_REQUIRED" });
    }
    await prisma.pushDevice.upsert({
      where: { token: parsed.data.token },
      create: { userId, token: parsed.data.token, platform: parsed.data.platform },
      update: { userId, platform: parsed.data.platform, lastSeenAt: new Date() }
    });
  }

  request.log.info({
    userId,
    platform: parsed.data.platform,
    hasInstallationBinding: Boolean(parsed.data.deviceId)
  }, "Push device registration completed");
  return reply.code(204).send();
});

app.get("/v1/push/devices/status", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const deviceCount = await prisma.pushDevice.count({ where: { userId } });
  return { deviceCount };
});

app.post("/v1/push/devices/verify", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = pushDeviceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE", message: "推送设备信息无效。" });

  const [device, deviceCount] = await Promise.all([
    prisma.pushDevice.findUnique({
      where: { token: parsed.data.token },
      select: { userId: true, lastSeenAt: true }
    }),
    prisma.pushDevice.count({ where: { userId } })
  ]);
  const currentDeviceRegistered = device?.userId === userId;
  return {
    currentDeviceRegistered,
    deviceCount,
    lastSeenAt: currentDeviceRegistered ? device?.lastSeenAt?.toISOString() ?? null : null
  };
});

app.delete("/v1/push/devices", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({ token: z.string().trim().min(20).max(4096) }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE", message: "推送设备信息无效。" });
  await prisma.pushDevice.deleteMany({ where: { userId, token: parsed.data.token } });
  return reply.code(204).send();
});

app.get("/v1/users/:userId/avatar", async (request, reply) => {
  const viewerId = await authenticate(request, reply);
  if (!viewerId) return;
  const targetId = (request.params as { userId: string }).userId;
  if (viewerId !== targetId) {
    const friendship = await prisma.friendRequest.findFirst({
      where: {
        status: { in: ["ACCEPTED", "PENDING"] },
        OR: [
          { senderId: viewerId, receiverId: targetId },
          { senderId: targetId, receiverId: viewerId }
        ]
      },
      select: { id: true }
    });
    if (!friendship) return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
  }
  const user = await prisma.user.findUnique({
    where: { id: targetId },
    select: { avatarUrl: true }
  });
  if (!user?.avatarUrl) return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
  let key: string | null = null;
  try {
    const storedUrl = new URL(user.avatarUrl);
    if (storedUrl.pathname !== `/v1/users/${targetId}/avatar`) {
      return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
    }
    key = storedUrl.searchParams.get("key");
  } catch {
    return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
  }
  if (!key || !key.startsWith(`users/${targetId}/`) || key.includes("..")) {
    return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
  }
  const client = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!client || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
  try {
    const object = await client.send(new GetObjectCommand({ Bucket: bucket, Key: key }));
    if (!object.Body) return reply.code(404).send({ error: "AVATAR_NOT_FOUND" });
    reply.header("Content-Type", object.ContentType ?? "image/jpeg");
    if (object.ContentLength != null) reply.header("Content-Length", String(object.ContentLength));
    reply.header("Cache-Control", "private, max-age=300");
    reply.header("X-Content-Type-Options", "nosniff");
    return reply.send(object.Body as import("node:stream").Readable);
  } catch (error) {
    request.log.warn({ errorName: error instanceof Error ? error.name : "UnknownError" }, "Avatar download failed");
    return reply.code(502).send({ error: "AVATAR_DOWNLOAD_FAILED", message: "头像读取失败，请稍后重试。" });
  }
});

app.get("/v1/users/search", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.object({
    q: z.string().trim().min(2).max(64),
    cursor: z.string().cuid().optional()
  }).safeParse(request.query);
  if (!query.success) {
    return reply.code(400).send({ error: "INVALID_QUERY", message: "搜索内容至少需要 2 个字符。" });
  }

  // Exact account lookups (QR-code scans and pasted IDs) must resolve
  // independently of pagination so a user is never hidden on a later page.
  const exactAccount = await prisma.user.findFirst({
    where: {
      id: { not: userId },
      identifier: { equals: normalizeIdentifier(query.data.q), mode: "insensitive" }
    },
    select: { id: true, identifier: true, displayName: true, avatarUrl: true, createdAt: true }
  });
  if (exactAccount) return { users: [exactAccount], hasMore: false, nextCursor: null };

  const pageSize = 20;
  const page = await prisma.user.findMany({
    where: {
      id: { not: userId },
      OR: [
        { identifier: { contains: query.data.q, mode: "insensitive" } },
        { displayName: { contains: query.data.q, mode: "insensitive" } }
      ]
    },
    ...(query.data.cursor ? { cursor: { id: query.data.cursor }, skip: 1 } : {}),
    take: pageSize + 1,
    orderBy: [{ displayName: "asc" }, { id: "asc" }],
    select: { id: true, identifier: true, displayName: true, avatarUrl: true, createdAt: true }
  });
  const hasMore = page.length > pageSize;
  const users = hasMore ? page.slice(0, pageSize) : page;
  return {
    users,
    hasMore,
    nextCursor: hasMore ? users[users.length - 1]?.id ?? null : null
  };
});

app.post("/v1/friends/requests", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = friendRequestSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  if (parsed.data.receiverId === userId) {
    return reply.code(400).send({ error: "SELF_REQUEST", message: "不能添加自己为好友。" });
  }
  const receiver = await prisma.user.findUnique({ where: { id: parsed.data.receiverId } });
  if (!receiver) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  const requester = await prisma.user.findUnique({
    where: { id: userId },
    select: { displayName: true }
  });

  // Lock both user rows in deterministic order so opposite-direction requests
  // made at the same time converge to one friendship.
  const outcome = await prisma.$transaction(async (tx) => {
    const pairIds = [userId, receiver.id].sort();
    await tx.$queryRaw<{ id: string }[]>`
      SELECT "id" FROM "User"
      WHERE "id" IN (${pairIds[0]}, ${pairIds[1]})
      ORDER BY "id"
      FOR UPDATE
    `;

    const existing = await tx.friendRequest.findMany({
      where: {
        OR: [
          { senderId: userId, receiverId: receiver.id },
          { senderId: receiver.id, receiverId: userId }
        ]
      },
      orderBy: { createdAt: "desc" }
    });

    const accepted = existing.find((item) => item.status === "ACCEPTED");
    if (accepted) return { kind: "already_friends" as const, request: accepted };

    const reversePending = existing.find((item) =>
      item.senderId === receiver.id && item.receiverId === userId && item.status === "PENDING"
    );
    if (reversePending) {
      const acceptedRequest = await tx.friendRequest.update({
        where: { id: reversePending.id },
        data: { status: "ACCEPTED" },
        include: {
          sender: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } },
          receiver: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } }
        }
      });
      const duplicatePendingIds = existing
        .filter((item) => item.status === "PENDING" && item.id !== reversePending.id)
        .map((item) => item.id);
      if (duplicatePendingIds.length) {
        await tx.friendRequest.deleteMany({ where: { id: { in: duplicatePendingIds } } });
      }
      return { kind: "mutually_accepted" as const, request: acceptedRequest };
    }

    const sameDirection = existing.find((item) =>
      item.senderId === userId && item.receiverId === receiver.id
    );
    if (sameDirection?.status === "PENDING") {
      return { kind: "already_pending" as const, request: sameDirection };
    }

    const requestRow = sameDirection
      ? await tx.friendRequest.update({
          where: { id: sameDirection.id },
          data: { status: "PENDING" },
          include: { sender: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } } }
        })
      : await tx.friendRequest.create({
          data: { senderId: userId, receiverId: receiver.id },
          include: { sender: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } } }
        });
    return { kind: "created" as const, request: requestRow };
  });

  if (outcome.kind === "already_friends") {
    return reply.code(409).send({ error: "ALREADY_FRIENDS", message: "你们已经是好友了。" });
  }
  if (outcome.kind === "already_pending") {
    return reply.code(409).send({ error: "REQUEST_EXISTS", message: "好友申请已发送，请等待对方确认。" });
  }
  if (outcome.kind === "mutually_accepted") {
    sendRealtimeEvent(receiver.id, {
      type: "friend.accepted",
      friendId: userId,
      friendName: requester?.displayName ?? "新好友"
    });
    sendRealtimeEvent(userId, {
      type: "friend.accepted",
      friendId: receiver.id,
      friendName: receiver.displayName
    });
    return reply.send({ request: outcome.request, accepted: true, message: "你们已互相申请，已自动成为好友。" });
  }
  sendRealtimeEvent(receiver.id, {
    type: "friend.request",
    requestId: outcome.request.id,
    senderId: userId,
    senderName: (outcome.request as any).sender?.displayName ?? "新用户"
  });
  return reply.code(201).send({ request: outcome.request, accepted: false });
});

app.get("/v1/friends/requests", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const requests = await prisma.friendRequest.findMany({
    where: { receiverId: userId, status: "PENDING" },
    include: { sender: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } } },
    orderBy: { createdAt: "desc" }
  });
  return { requests };
});

app.post("/v1/friends/requests/:requestId/accept", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const requestId = (request.params as { requestId: string }).requestId;
  const pending = await prisma.friendRequest.findFirst({
    where: { id: requestId, receiverId: userId, status: "PENDING" }
  });
  if (!pending) return reply.code(404).send({ error: "REQUEST_NOT_FOUND" });

  const updated = await prisma.$transaction(async (tx) => {
    const pairIds = [pending.senderId, userId].sort();
    await tx.$queryRaw<{ id: string }[]>`
      SELECT "id" FROM "User"
      WHERE "id" IN (${pairIds[0]}, ${pairIds[1]})
      ORDER BY "id"
      FOR UPDATE
    `;
    const current = await tx.friendRequest.findFirst({
      where: { id: requestId, receiverId: userId, status: "PENDING" }
    });
    if (!current) return null;
    const acceptedRequest = await tx.friendRequest.update({
      where: { id: requestId },
      data: { status: "ACCEPTED" },
      include: { sender: { select: { id: true, displayName: true } } }
    });
    await tx.friendRequest.deleteMany({
      where: {
        senderId: userId,
        receiverId: current.senderId,
        status: "PENDING"
      }
    });
    return acceptedRequest;
  });
  if (!updated) return reply.code(409).send({ error: "REQUEST_ALREADY_HANDLED", message: "这条好友申请已处理，请刷新好友列表。" });
  sendRealtimeEvent(updated.senderId, {
    type: "friend.accepted",
    friendId: userId,
    friendName: updated.sender.displayName
  });
  sendRealtimeEvent(userId, {
    type: "friend.accepted",
    friendId: updated.senderId,
    friendName: updated.sender.displayName
  });
  return { request: updated };
});

app.get("/v1/friends", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const edges = await prisma.friendRequest.findMany({
    where: { status: "ACCEPTED", OR: [{ senderId: userId }, { receiverId: userId }] },
    include: {
      sender: { select: { id: true, identifier: true, displayName: true, avatarUrl: true } },
      receiver: { select: { id: true, identifier: true, displayName: true, avatarUrl: true } }
    }
  });
  const profiles = await prisma.friendProfile.findMany({ where: { ownerId: userId } });
  const profileByFriend = new Map(profiles.map((profile) => [profile.friendId, profile]));
  const uniqueFriends = new Map<string, (typeof edges)[number]>();
  for (const edge of edges) {
    const friendId = edge.senderId === userId ? edge.receiverId : edge.senderId;
    if (!uniqueFriends.has(friendId)) uniqueFriends.set(friendId, edge);
  }
  return {
    friends: [...uniqueFriends.values()].map((edge) => {
      const friend = edge.senderId === userId ? edge.receiver : edge.sender;
      const profile = profileByFriend.get(friend.id);
      return {
        ...friend,
        remark: profile?.remark ?? null,
        groupName: profile?.groupName ?? "我的好友",
        specialCare: profile?.specialCare ?? false,
        blocked: profile?.blocked ?? false
      };
    })
  };
});

app.post("/v1/conversations", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = conversationSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.flatten() });
  const participantIds = [...new Set([userId, ...parsed.data.participantIds])];
  const existingUsers = await prisma.user.count({ where: { id: { in: participantIds } } });
  if (existingUsers !== participantIds.length) return reply.code(400).send({ error: "UNKNOWN_PARTICIPANT" });
  const others = participantIds.filter((id) => id !== userId);
  const acceptedEdges = await prisma.friendRequest.findMany({
    where: {
      status: "ACCEPTED",
      OR: others.map((id) => ({ senderId: userId, receiverId: id })).concat(others.map((id) => ({ senderId: id, receiverId: userId })))
    },
    select: { senderId: true, receiverId: true }
  });
  const acceptedIds = new Set(acceptedEdges.map((edge) => edge.senderId === userId ? edge.receiverId : edge.senderId));
  if (others.some((id) => !acceptedIds.has(id))) return reply.code(403).send({ error: "FRIENDS_ONLY", message: "只能与已添加的好友创建会话。" });
  const blocked = await prisma.friendProfile.findFirst({
    where: { blocked: true, OR: others.map((id) => ({ ownerId: userId, friendId: id })).concat(others.map((id) => ({ ownerId: id, friendId: userId }))) }
  });
  if (blocked) return reply.code(403).send({ error: "BLOCKED_CONTACT", message: "你或对方已屏蔽此联系人，无法创建会话。" });
  const conversation = await prisma.$transaction(async (tx) => {
    if (participantIds.length === 2 && others.length === 1) {
      // Serialize creation/re-entry for this exact friend pair so simultaneous
      // taps cannot create multiple direct conversations.
      const directPairLockKey = [...participantIds].sort().join(":");
      const lockUserId = [...participantIds].sort()[0];
      await tx.$queryRaw<{ id: string }[]>`SELECT "id" FROM "User" WHERE "id" = ${lockUserId} FOR UPDATE`;

      // A direct conversation may still exist for the friend after the current
      // user deleted it from their own list. Reuse that row instead of creating
      // a duplicate chat on the friend's account.
      const existing = await tx.conversation.findFirst({
        where: {
          isGroup: false,
          members: {
            some: { userId: others[0] },
            every: { userId: { in: participantIds } }
          }
        },
        orderBy: [{ createdAt: "asc" }, { id: "asc" }]
      });
      if (existing) {
        // Rejoining creates a fresh membership boundary. The user's previous
        // chat history stays hidden to them, while the other participant keeps
        // their existing history in this same conversation.
        await tx.conversationMember.upsert({
          where: { conversationId_userId: { conversationId: existing.id, userId } },
          create: {
            conversationId: existing.id,
            userId,
            role: "MEMBER",
            joinedAt: new Date()
          },
          update: {}
        });
        return tx.conversation.findUniqueOrThrow({
          where: { id: existing.id },
          include: {
            members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } }
          }
        });
      }
    }

    return tx.conversation.create({
      data: {
        title: parsed.data.title,
        isGroup: participantIds.length > 2,
        members: { create: participantIds.map((memberId) => ({ userId: memberId, role: memberId === userId ? "ADMIN" : "MEMBER" })) }
      },
      include: {
        members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } }
      }
    });
  });
  return reply.code(201).send({ conversation });
});

app.get("/v1/conversations", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversations = await prisma.conversation.findMany({
    where: { members: { some: { userId, isHidden: false } } },
    include: {
      members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } },
      messages: {
        where: { deletions: { none: { userId } } },
        orderBy: { createdAt: "desc" },
        take: 1
      }
    },
    // Do not silently hide conversations after the first 100.
    orderBy: [{ updatedAt: "desc" }, { id: "desc" }]
  });
  // Calculate unread boundaries per conversation, then group the counts in
  // one database request instead of issuing one COUNT query per conversation.
  const unreadFilters = conversations.flatMap((conversation) => {
    const currentMember = conversation.members.find((member) => member.userId === userId);
    if (!currentMember) return [];
    const readBoundary = new Date(
      Math.max(currentMember.joinedAt.getTime(), currentMember.lastReadAt?.getTime() ?? 0)
    );
    return [{ conversationId: conversation.id, createdAt: { gte: readBoundary } }];
  });
  const unreadGroups = unreadFilters.length > 0
    ? await prisma.message.groupBy({
        by: ["conversationId"],
        where: {
          senderId: { not: userId },
          deletions: { none: { userId } },
          OR: unreadFilters
        },
        _count: { _all: true }
      })
    : [];
  const unreadCountByConversation = new Map(
    unreadGroups.map((item) => [item.conversationId, item._count._all])
  );

  const withUnreadCounts = conversations.map((conversation) => {
    const currentMember = conversation.members.find((member) => member.userId === userId);
    const unreadCount = unreadCountByConversation.get(conversation.id) ?? 0;
    // The latest message may predate a user's re-entry. Do not leak its
    // preview back into a chat they deliberately deleted for themselves.
    const visibleMessages = currentMember
      ? conversation.messages.filter((message) => message.createdAt >= currentMember.joinedAt)
      : [];
    return {
      ...conversation,
      messages: visibleMessages,
      isPinned: currentMember?.isPinned ?? false,
      isMuted: currentMember?.isMuted ?? false,
      unreadCount: currentMember?.isMarkedUnread ? Math.max(unreadCount, 1) : unreadCount
    };
  });
  return { conversations: withUnreadCounts };
});

const conversationPreferencesSchema = z.object({
  isPinned: z.boolean().optional(),
  isMuted: z.boolean().optional()
}).refine((value) => value.isPinned !== undefined || value.isMuted !== undefined);

app.patch("/v1/conversations/:conversationId/preferences", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const parsed = conversationPreferencesSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_CONVERSATION_PREFERENCES" });

  const membership = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!membership) return reply.code(404).send({ error: "CONVERSATION_NOT_FOUND" });

  const updated = await prisma.conversationMember.update({
    where: { conversationId_userId: { conversationId, userId } },
    data: {
      ...(parsed.data.isPinned !== undefined ? { isPinned: parsed.data.isPinned } : {}),
      ...(parsed.data.isMuted !== undefined ? { isMuted: parsed.data.isMuted } : {})
    },
    select: { isPinned: true, isMuted: true }
  });
  sendRealtimeEvent(userId, {
    type: "conversation.preferences.updated",
    conversationId,
    userId,
    isPinned: updated.isPinned,
    isMuted: updated.isMuted
  });
  return { conversationId, ...updated };
});

app.post("/v1/conversations/:conversationId/unread", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const member = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!member) return reply.code(404).send({ error: "CONVERSATION_NOT_FOUND" });

  await prisma.conversationMember.update({
    where: { conversationId_userId: { conversationId, userId } },
    data: { isMarkedUnread: true }
  });
  const readBoundary = new Date(Math.max(member.joinedAt.getTime(), member.lastReadAt?.getTime() ?? 0));
  const unreadCount = await prisma.message.count({
    where: {
      conversationId,
      senderId: { not: userId },
      deletions: { none: { userId } },
      createdAt: { gte: readBoundary }
    }
  });
  return { conversationId, markedUnread: true, unreadCount: Math.max(unreadCount, 1) };
});

app.post("/v1/conversations/:conversationId/hide", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const member = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!member) return reply.code(404).send({ error: "CONVERSATION_NOT_FOUND" });
  await prisma.conversationMember.update({
    where: { conversationId_userId: { conversationId, userId } },
    data: { isHidden: true }
  });
  return { conversationId, hiddenForMe: true };
});

app.delete("/v1/conversations/:conversationId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;

  const result = await prisma.$transaction(async (tx) => {
    // Serialize removals for one chat so multiple devices cannot race member
    // promotion and last-member cleanup.
    await tx.$queryRawUnsafe<{ id: string }[]>(
      'SELECT "id" FROM "Conversation" WHERE "id" = $1 FOR UPDATE',
      conversationId
    );

    const currentMember = await tx.conversationMember.findUnique({
      where: { conversationId_userId: { conversationId, userId } },
      include: { conversation: true }
    });
    if (!currentMember) {
      const remainingMemberCount = await tx.conversationMember.count({ where: { conversationId } });
      return {
        success: true as const,
        deletedForMe: true as const,
        alreadyDeleted: true as const,
        conversationDeleted: remainingMemberCount === 0,
        remainingMemberCount
      };
    }

    const remainingMembers = await tx.conversationMember.findMany({
      where: { conversationId, userId: { not: userId } },
      orderBy: { joinedAt: "asc" }
    });

    // When the last group administrator leaves, promote the oldest remaining member.
    if (currentMember.conversation.isGroup && currentMember.role === "ADMIN" && remainingMembers.length > 0) {
      const hasOtherAdmin = remainingMembers.some((member) => member.role === "ADMIN");
      if (!hasOtherAdmin) {
        const oldestRemainingMember = remainingMembers[0];
        if (oldestRemainingMember) {
          await tx.conversationMember.update({
            where: { id: oldestRemainingMember.id },
            data: { role: "ADMIN" }
          });
        }
      }
    }

    // deleteMany makes a repeated or concurrent request safe.
    const removed = await tx.conversationMember.deleteMany({
      where: { id: currentMember.id, conversationId, userId }
    });
    if (removed.count === 0) {
      const remainingMemberCount = await tx.conversationMember.count({ where: { conversationId } });
      return {
        success: true as const,
        deletedForMe: true as const,
        alreadyDeleted: true as const,
        conversationDeleted: remainingMemberCount === 0,
        remainingMemberCount
      };
    }

    const remainingMemberCount = await tx.conversationMember.count({ where: { conversationId } });
    const conversationDeleted = remainingMemberCount === 0;
    if (conversationDeleted) {
      await tx.conversation.delete({ where: { id: conversationId } });
    }
    return {
      success: true as const,
      deletedForMe: true as const,
      alreadyDeleted: false as const,
      conversationDeleted,
      remainingMemberCount
    };
  });

  sendRealtimeEvent(userId, { type: "conversation.deleted", conversationId, userId });
  return result;
});

app.post("/v1/messages/hide", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({
    messageIds: z.array(z.string().min(1).max(128)).min(1).max(100)
  }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_MESSAGE_IDS" });

  const messageIds = [...new Set(parsed.data.messageIds)];
  const messages = await prisma.message.findMany({
    where: { id: { in: messageIds } },
    select: { id: true, conversationId: true }
  });
  if (messages.length !== messageIds.length) return reply.code(404).send({ error: "MESSAGE_NOT_FOUND" });

  const memberships = await prisma.conversationMember.findMany({
    where: {
      userId,
      conversationId: { in: [...new Set(messages.map((message) => message.conversationId))] }
    },
    select: { conversationId: true }
  });
  const allowedConversationIds = new Set(memberships.map((membership) => membership.conversationId));
  if (messages.some((message) => !allowedConversationIds.has(message.conversationId))) {
    return reply.code(403).send({ error: "NOT_A_MESSAGE_RECIPIENT" });
  }

  await prisma.messageDeletion.createMany({
    data: messages.map((message) => ({ messageId: message.id, userId })),
    skipDuplicates: true
  });
  sendRealtimeEvent(userId, { type: "message.hidden", messageIds });
  return { ok: true, deletedForMe: true, hiddenCount: messageIds.length };
});

app.get("/v1/conversations/:conversationId/messages", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const member = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!member) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  const query = request.query as { before?: string; limit?: string };
  const limit = Math.min(Math.max(Number(query.limit ?? 50) || 50, 1), 100);
  const members = await prisma.conversationMember.findMany({
    where: { conversationId },
    select: { userId: true, lastReadAt: true }
  });
  const messages = await prisma.message.findMany({
    where: {
      conversationId,
      createdAt: {
        gte: member.joinedAt,
        ...(query.before ? { lt: new Date(query.before) } : {})
      },
      deletions: { none: { userId } }
    },
    include: { sender: { select: { id: true, displayName: true } } },
    orderBy: { createdAt: "desc" },
    take: limit
  });
  const recipients = members.filter((entry) => entry.userId !== userId);
  return {
    messages: messages.reverse().map((message) => ({
      ...message,
      readByCount: message.senderId === userId
        ? recipients.filter((entry) => entry.lastReadAt && entry.lastReadAt >= message.createdAt).length
        : 0,
      readRecipientCount: message.senderId === userId ? recipients.length : 0
    }))
  };
});

app.get("/v1/messages/search", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.string().trim().min(1).max(100).safeParse((request.query as { q?: string }).q ?? "");
  if (!query.success) return reply.code(400).send({ error: "INVALID_SEARCH", message: "请输入 1 到 100 个字符的搜索内容。" });
  const memberships = await prisma.conversationMember.findMany({
    where: { userId },
    select: { conversationId: true, joinedAt: true }
  });
  if (memberships.length === 0) return { results: [] };
  const messages = await prisma.message.findMany({
    where: {
      content: { contains: query.data, mode: "insensitive" },
      recalledAt: null,
      deletions: { none: { userId } },
      OR: memberships.map((membership) => ({
        conversationId: membership.conversationId,
        createdAt: { gte: membership.joinedAt }
      }))
    },
    include: {
      sender: { select: { id: true, displayName: true } },
      conversation: {
        include: {
          members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } }
        }
      }
    },
    orderBy: { createdAt: "desc" },
    take: 50
  });
  return {
    results: messages.map((message) => ({
      id: message.id,
      content: message.content,
      type: message.type,
      createdAt: message.createdAt,
      sender: message.sender,
      conversation: {
        id: message.conversation.id,
        title: message.conversation.title,
        isGroup: message.conversation.isGroup,
        members: message.conversation.members.map((member) => ({
          userId: member.userId,
          displayName: member.user.displayName
        }))
      }
    }))
  };
});

app.post("/v1/conversations/:conversationId/read", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const member = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } }
  });
  if (!member) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  const readAt = new Date();
  await prisma.conversationMember.update({
    where: { conversationId_userId: { conversationId, userId } },
    data: { lastReadAt: readAt, isMarkedUnread: false, isHidden: false }
  });
  const event = JSON.stringify({ type: "conversation.read", conversationId, userId, readAt: readAt.toISOString() });
  const members = await prisma.conversationMember.findMany({ where: { conversationId }, select: { userId: true } });
  for (const entry of members) {
    const sockets = connectedSockets.get(entry.userId);
    if (!sockets) continue;
    for (const socket of sockets) if (socket.readyState === 1) socket.send(event);
  }
  return { conversationId, userId, readAt: readAt.toISOString() };
});

app.post("/v1/conversations/:conversationId/messages", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const parsed = z.object({
    content: z.string().trim().min(1).max(10000),
    type: z.enum(["TEXT", "IMAGE", "VIDEO", "VOICE", "FILE"]).default("TEXT")
  }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const member = await prisma.conversationMember.findUnique({ where: { conversationId_userId: { conversationId, userId } } });
  if (!member) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  if (await isBlockedDirectMessage(userId, conversationId)) return reply.code(403).send({ error: "DIRECT_MESSAGE_BLOCKED", message: "你或对方已屏蔽此联系人，无法发送消息。" });
  const message = await prisma.message.create({
    data: { conversationId, senderId: userId, content: parsed.data.content, type: parsed.data.type },
    include: { sender: { select: { id: true, displayName: true } } }
  });
  await prisma.conversationMember.updateMany({
    where: { conversationId, isHidden: true },
    data: { isHidden: false }
  });
  await prisma.conversation.update({ where: { id: conversationId }, data: { updatedAt: new Date() } });
  const members = await prisma.conversationMember.findMany({ where: { conversationId }, select: { userId: true } });
  const event = JSON.stringify({ type: "message.created", message });
  for (const entry of members) {
    const sockets = connectedSockets.get(entry.userId);
    if (!sockets) continue;
    for (const socket of sockets) if (socket.readyState === 1) socket.send(event);
  }
  scheduleNewMessagePush(message, members, userId);
  if (!message) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  return reply.code(201).send({
    message: { ...message, readByCount: 0, readRecipientCount: Math.max(members.length - 1, 0) }
  });
});


const startRtcCallSchema = z.object({
  conversationId: z.string().cuid(),
  mediaType: z.enum(["AUDIO", "VIDEO"])
});

app.get("/v1/calls/incoming", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const calls = [...activeRtcCalls.values()]
    .filter((call) => call.participants.some((participant) => participant.userId === userId && participant.status === "RINGING"))
    .map((call) => ({
      callId: call.callId,
      conversationId: call.conversationId,
      callerId: call.callerId,
      callerName: call.callerName,
      mediaType: call.mediaType
    }));
  return { calls };
});

app.get("/v1/calls/active", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const call = [...activeRtcCalls.values()].find((entry) =>
    entry.participants.some((participant) => participant.userId === userId && participant.status === "ACCEPTED")
  );
  if (!call) return { call: null };
  return {
    call: {
      callId: call.callId,
      conversationId: call.conversationId,
      callerId: call.callerId,
      callerName: call.callerName,
      mediaType: call.mediaType,
      transport: call.transport,
      status: call.status,
      participants: call.participants.map(({ userId: participantId, displayName, status }) => ({
        userId: participantId, displayName, status
      }))
    }
  };
});

app.get("/v1/calls/:callId/sfu/ice-servers", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED" || call.status !== "ACCEPTED" || call.transport !== "CLOUDFLARE") {
    return reply.code(403).send({ error: "NOT_ACCEPTED_CLOUDFLARE_PARTICIPANT" });
  }
  if (!cloudflareRealtimeEnabled()) {
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_DISABLED" });
  }
  if (!cloudflareTurnIsConfigured()) {
    return {
      turnConfigured: false,
      iceServers: [{ urls: ["stun:stun.cloudflare.com:3478", "stun:stun.cloudflare.com:443"] }]
    };
  }
  try {
    const iceServers = await cloudflareTurnIceServers(userId);
    if (!iceServers) throw new Error("CLOUDFLARE_TURN_NOT_CONFIGURED");
    return { turnConfigured: true, iceServers };
  } catch (error) {
    request.log.error({ error, callId, userId }, "Cloudflare TURN credential generation failed");
    return reply.code(503).send({ error: "CLOUDFLARE_TURN_CREDENTIALS_FAILED" });
  }
});

const cloudflareSessionSchema = z.object({
  purpose: z.enum(["publish", "subscribe"])
});

app.post("/v1/calls/:callId/sfu/session", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  if (!cloudflareRealtimeIsConfigured()) {
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_NOT_CONFIGURED" });
  }
  const parsed = cloudflareSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_SFU_SESSION_PURPOSE" });
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") {
    return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  }
  if (parsed.data.purpose === "subscribe") {
    const peers = call.participants.filter((entry) => entry.userId !== userId && entry.status === "ACCEPTED");
    if (peers.length !== 1) return reply.code(409).send({ error: "REMOTE_FRIEND_NOT_ACCEPTED" });
  }
  try {
    const result = await cloudflareRealtimeRequest<{ sessionId?: string }>("/sessions/new", { method: "POST", body: {} });
    if (!result.sessionId) throw new Error("CLOUDFLARE_REALTIME_SESSION_ID_MISSING");
    if (parsed.data.purpose === "publish") participant.cloudflarePublishSessionId = result.sessionId;
    else participant.cloudflareSubscribeSessionId = result.sessionId;
    await persistRtcCall(call);
    return reply.code(201).send({
      callId,
      purpose: parsed.data.purpose,
      sessionId: result.sessionId
    });
  } catch (error) {
    request.log.error({ error, callId, userId }, "Cloudflare Realtime session creation failed");
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_SESSION_FAILED" });
  }
});

app.get("/v1/calls/:callId/sfu/remote-publication", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  const peers = call.participants.filter((entry) => entry.userId !== userId && entry.status === "ACCEPTED");
  const publications = peers
    .filter((peer) => peer.cloudflarePublishSessionId && peer.cloudflareAudioTrackName)
    .map((peer) => ({
      userId: peer.userId,
      displayName: peer.displayName,
      sessionId: peer.cloudflarePublishSessionId,
      tracks: [peer.cloudflareAudioTrackName, ...(peer.cloudflareVideoTrackName ? [peer.cloudflareVideoTrackName] : [])]
    }));
  return {
    publications,
    expectedCount: peers.length,
    ready: publications.length === peers.length
  };
});
const cloudflarePublishSchema = z.object({
  sessionId: z.string().min(1).max(256),
  sessionDescription: z.object({ type: z.literal("offer"), sdp: z.string().min(1).max(60000) }),
  tracks: z.array(z.object({ mid: z.string().min(1).max(32), trackName: z.enum(["microphone", "camera"]) })).min(1).max(2)
}).refine((value) => new Set(value.tracks.map((track) => track.trackName)).size === value.tracks.length, { message: "Track names must be unique" });

app.post("/v1/calls/:callId/sfu/publish", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = cloudflarePublishSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_SFU_PUBLICATION" });
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  if (participant.cloudflarePublishSessionId !== parsed.data.sessionId) return reply.code(403).send({ error: "SFU_SESSION_NOT_OWNED_BY_PARTICIPANT" });
  if (parsed.data.tracks.some((track) => track.trackName === "camera") && call.mediaType !== "VIDEO") return reply.code(400).send({ error: "CAMERA_NOT_ALLOWED_FOR_AUDIO_CALL" });
  try {
    const result = await cloudflareRealtimeRequest<{ sessionDescription?: { type?: string; sdp?: string }; tracks?: Array<{ mid?: string; trackName?: string; errorCode?: string }> }>("/sessions/" + encodeURIComponent(parsed.data.sessionId) + "/tracks/new", {
      method: "POST",
      body: { sessionDescription: parsed.data.sessionDescription, tracks: parsed.data.tracks.map((track) => ({ location: "local", mid: track.mid, trackName: track.trackName })) }
    });
    if (result.sessionDescription?.type !== "answer" || !result.sessionDescription.sdp) throw new Error("CLOUDFLARE_REALTIME_PUBLICATION_ANSWER_MISSING");
    const outcomes = result.tracks ?? [];
    if (outcomes.some((track) => track.errorCode) || outcomes.length !== parsed.data.tracks.length) {
      request.log.warn({ callId, userId }, "Cloudflare publication partially failed");
      return reply.code(502).send({ error: "CLOUDFLARE_REALTIME_TRACK_PUBLICATION_FAILED" });
    }
    if (parsed.data.tracks.some((track) => track.trackName === "microphone")) participant.cloudflareAudioTrackName = "microphone";
    if (parsed.data.tracks.some((track) => track.trackName === "camera")) participant.cloudflareVideoTrackName = "camera";
    await persistRtcCall(call);
    return { sessionDescription: result.sessionDescription, tracks: outcomes.map((track) => ({ mid: track.mid, trackName: track.trackName })) };
  } catch (error) {
    request.log.error({ error, callId, userId }, "Cloudflare Realtime publication failed");
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_PUBLICATION_FAILED" });
  }
});

const cloudflareSubscribeSchema = z.object({ sessionId: z.string().min(1).max(256) });

app.post("/v1/calls/:callId/sfu/subscribe", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = cloudflareSubscribeSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_SFU_SUBSCRIPTION" });
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  if (participant.cloudflareSubscribeSessionId !== parsed.data.sessionId) return reply.code(403).send({ error: "SFU_SESSION_NOT_OWNED_BY_PARTICIPANT" });
  const peers = call.participants.filter((entry) =>
    entry.userId !== userId && entry.status === "ACCEPTED" &&
    entry.cloudflarePublishSessionId && entry.cloudflareAudioTrackName
  );
  const expectedPeers = call.participants.filter((entry) => entry.userId !== userId && entry.status === "ACCEPTED");
  if (expectedPeers.length !== 1 || peers.length !== 1) {
    return reply.code(409).send({ error: "REMOTE_FRIEND_AUDIO_NOT_READY" });
  }
  const tracks: Array<{ location: "remote"; sessionId: string; trackName: string; userId: string }> = [];
  for (const peer of peers) {
    tracks.push({ location: "remote", sessionId: peer.cloudflarePublishSessionId!, trackName: peer.cloudflareAudioTrackName!, userId: peer.userId });
    if (call.mediaType === "VIDEO" && peer.cloudflareVideoTrackName) {
      tracks.push({ location: "remote", sessionId: peer.cloudflarePublishSessionId!, trackName: peer.cloudflareVideoTrackName, userId: peer.userId });
    }
  }
  try {
    const result = await cloudflareRealtimeRequest<{ sessionDescription?: { type?: string; sdp?: string }; requiresImmediateRenegotiation?: boolean; tracks?: Array<{ mid?: string; trackName?: string; errorCode?: string }> }>("/sessions/" + encodeURIComponent(parsed.data.sessionId) + "/tracks/new", { method: "POST", body: { tracks: tracks.map(({ location, sessionId, trackName }) => ({ location, sessionId, trackName })) } });
    if (result.sessionDescription?.type !== "offer" || !result.sessionDescription.sdp) throw new Error("CLOUDFLARE_REALTIME_SUBSCRIPTION_OFFER_MISSING");
    const outcomes = result.tracks ?? [];
    if (outcomes.some((track) => track.errorCode) || outcomes.length !== tracks.length) return reply.code(502).send({ error: "CLOUDFLARE_REALTIME_TRACK_SUBSCRIPTION_FAILED" });
    return {
      sessionDescription: result.sessionDescription,
      requiresImmediateRenegotiation: result.requiresImmediateRenegotiation ?? true,
      tracks: outcomes.map((track, index) => ({
        mid: track.mid,
        trackName: track.trackName,
        userId: tracks[index]?.userId,
        displayName: peers.find((peer) => peer.userId === tracks[index]?.userId)?.displayName
      }))
    };
  } catch (error) {
    request.log.error({ error, callId, userId }, "Cloudflare Realtime subscription failed");
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_SUBSCRIPTION_FAILED" });
  }
});

const cloudflareRenegotiateSchema = z.object({ sessionId: z.string().min(1).max(256), sessionDescription: z.object({ type: z.literal("answer"), sdp: z.string().min(1).max(60000) }) });

app.post("/v1/calls/:callId/sfu/renegotiate", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = cloudflareRenegotiateSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_SFU_ANSWER" });
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  if (![participant.cloudflarePublishSessionId, participant.cloudflareSubscribeSessionId].includes(parsed.data.sessionId)) return reply.code(403).send({ error: "SFU_SESSION_NOT_OWNED_BY_PARTICIPANT" });
  try {
    const result = await cloudflareRealtimeRequest<{ ok?: boolean }>("/sessions/" + encodeURIComponent(parsed.data.sessionId) + "/renegotiate", { method: "PUT", body: { sessionDescription: parsed.data.sessionDescription } });
    return { ok: true, result };
  } catch (error) {
    request.log.error({ error, callId, userId }, "Cloudflare Realtime renegotiation failed");
    return reply.code(503).send({ error: "CLOUDFLARE_REALTIME_RENEGOTIATION_FAILED" });
  }
});

app.post("/v1/calls/:callId/reconnect", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "ACCEPTED") {
    return reply.code(403).send({ error: "NOT_ACCEPTED_PARTICIPANT" });
  }
  try {
    if (call.transport === "P2P") {
      const peer = call.participants.find((entry) => entry.userId !== userId && entry.status === "ACCEPTED");
      if (!peer) return reply.code(409).send({ error: "NO_CONNECTED_PEER" });
      return {
        callId,
        transport: "P2P",
        signalingUrl: process.env.RTC_SIGNALING_URL,
        signalToken: createP2pSignalTicket(call, userId, peer.userId),
        iceServers: await getRtcIceServers(userId),
        mediaType: call.mediaType,
        status: call.status
      };
    }
    if (call.transport === "CLOUDFLARE") {
      return {
        callId,
        transport: "CLOUDFLARE",
        mediaType: call.mediaType,
        status: call.status,
        participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length,
        participants: call.participants.filter((entry) => entry.status === "ACCEPTED").map((entry) => entry.userId)
      };
    }
    return {
      callId,
      transport: "LIVEKIT",
      roomUrl: process.env.LIVEKIT_URL,
      token: await createLiveKitParticipantToken(call, userId, participant.displayName),
      mediaType: call.mediaType,
      status: call.status,
      participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length,
      participants: call.participants.filter((entry) => entry.status === "ACCEPTED").map((entry) => entry.userId)
    };
  } catch (error) {
    request.log.error({ error, callId, userId }, "RTC reconnect credential creation failed");
    return reply.code(503).send({ error: "RTC_RECONNECT_FAILED" });
  }
});

app.post("/v1/calls", { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = startRtcCallSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_CALL", message: "通话参数无效。" });
  const conversation = await prisma.conversation.findUnique({
    where: { id: parsed.data.conversationId },
    include: { members: { include: { user: { select: { id: true, displayName: true } } } } }
  });
  if (!conversation || !conversation.members.some((member) => member.userId === userId)) {
    return reply.code(403).send({ error: "NOT_A_MEMBER" });
  }
  // Calls are deliberately fixed to one caller and one friend. Group conversations
  // and any participant expansion are rejected at the API boundary.
  if (conversation.isGroup || conversation.members.length !== 2) {
    return reply.code(400).send({
      error: "DIRECT_FRIEND_CALL_ONLY",
      message: "语音和视频通话仅支持两名好友之间的一对一通话。"
    });
  }
  if (await isBlockedDirectMessage(userId, conversation.id)) {
    return reply.code(403).send({ error: "CALL_BLOCKED", message: "你或对方已屏蔽此联系人，无法发起通话。" });
  }
  const caller = conversation.members.find((member) => member.userId === userId);
  const callee = conversation.members.find((member) => member.userId !== userId);
  if (!caller || !callee) return reply.code(400).send({ error: "INVALID_DIRECT_CALL_MEMBERS" });
  const participantIds = [caller.userId, callee.userId];
  const alreadyCalling = [...activeRtcCalls.values()].some((call) =>
    call.participants.some((participant) =>
      participant.status !== "REJECTED" && participantIds.includes(participant.userId)
    )
  );
  if (alreadyCalling) return reply.code(409).send({ error: "CALL_BUSY", message: "你或好友正在另一通电话中。" });

  // Zero-overage default: use direct peer-to-peer media with the free
  // backend WebSocket signaling endpoint and Cloudflare STUN. Billable SFU relay is only used
  // when the operator explicitly sets CLOUDFLARE_REALTIME_ENABLED=true.
  const transport: ActiveRtcCall["transport"] | null =
    cloudflareRealtimeIsConfigured() ? "CLOUDFLARE" :
    rtcSignalingIsConfigured() ? "P2P" : null;
  if (transport === "CLOUDFLARE") {
    if (!(await cloudflareUsageGuardAllowsCalls())) {
      return reply.code(503).send({
        error: "CLOUDFLARE_USAGE_GUARD_BLOCKED",
        message: "中继流量监控未就绪或已达到安全阈值，暂时不能发起中继通话。"
      });
    }
    const activeCloudflareCalls = [...activeRtcCalls.values()].filter((call) =>
      call.transport === "CLOUDFLARE"
    ).length;
    if (activeCloudflareCalls >= cloudflareMaxConcurrentCalls()) {
      return reply.code(429).send({
        error: "CLOUDFLARE_CALL_CAPACITY_REACHED",
        message: "当前中继通话数量已达到安全限制，请稍后再试。"
      });
    }
  }
  if (!transport) {
    return reply.code(503).send({
      error: "RTC_NOT_CONFIGURED",
      message: "免费直连通话尚未配置，请设置 RTC_SIGNALING_URL（可填写当前后端 HTTPS 地址）和至少 32 位的 RTC_SIGNALING_JWT_SECRET。无需单独部署 Cloudflare Worker。"
    });
  }

  const call: ActiveRtcCall = {
    callId: crypto.randomUUID(),
    conversationId: conversation.id,
    callerId: userId,
    callerName: caller.user.displayName,
    calleeId: callee.userId,
    calleeName: callee.user.displayName,
    participants: [
      { userId: caller.userId, displayName: caller.user.displayName, status: "ACCEPTED" },
      { userId: callee.userId, displayName: callee.user.displayName, status: "RINGING" }
    ],
    mediaType: parsed.data.mediaType,
    roomName: "xiaxiaoji-" + crypto.randomUUID(),
    transport,
    status: "RINGING",
    expiresAt: new Date(Date.now() + 45000)
  };
  try {
    await persistRtcCall(call);
    activeRtcCalls.set(call.callId, call);
    scheduleRtcCallTimeout(call);

    const inviteEvent = {
      type: "call.invite",
      callId: call.callId,
      conversationId: call.conversationId,
      callerId: call.callerId,
      callerName: call.callerName,
      mediaType: call.mediaType
    };
    sendRealtimeEvent(callee.userId, inviteEvent);
    void sendIncomingCallPush(call, callee.userId).catch((error) => {
      request.log.error({ error, callId: call.callId, recipientId: callee.userId }, "FCM incoming call push failed");
    });

    if (transport === "CLOUDFLARE") {
      return reply.code(201).send({
        callId: call.callId,
        transport,
        mediaType: call.mediaType,
        status: call.status,
        participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length
      });
    }
    if (transport === "P2P") {
      return reply.code(201).send({
        callId: call.callId,
        transport,
        signalingUrl: process.env.RTC_SIGNALING_URL,
        signalToken: createP2pSignalTicket(call, caller.userId, callee.userId),
        iceServers: await getRtcIceServers(userId),
        mediaType: call.mediaType,
        status: call.status,
        participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length
      });
    }
    const token = await createLiveKitParticipantToken(call, caller.userId, caller.user.displayName);
    return reply.code(201).send({
      callId: call.callId,
      transport,
      roomUrl: process.env.LIVEKIT_URL,
      token,
      mediaType: call.mediaType,
      status: call.status,
      participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length
    });
  } catch (error) {
    request.log.error({ error }, "RTC caller credential creation failed");
    await clearRtcCall(call.callId);
    return reply.code(503).send({ error: "RTC_TOKEN_FAILED", message: "通话连接凭据生成失败，请稍后重试。" });
  }
});

app.post("/v1/calls/:callId/accept", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND", message: "通话邀请已过期。" });
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant) return reply.code(403).send({ error: "NOT_CALL_RECIPIENT" });
  if (participant.status !== "RINGING") return reply.code(409).send({ error: "CALL_NOT_RINGING" });
  try {
    if (call.transport === "P2P") {
      const signalToken = createP2pSignalTicket(call, userId, call.callerId);
      participant.status = "ACCEPTED";
      call.status = "ACCEPTED";
      if (call.participants.every((entry) => entry.status !== "RINGING")) {
        call.expiresAt = null;
        const timeout = rtcCallTimeouts.get(callId);
        if (timeout) clearTimeout(timeout);
        rtcCallTimeouts.delete(callId);
      }
      await persistRtcCall(call);
      sendRealtimeEvent(call.callerId, { type: "call.accepted", callId });
      return {
        callId,
        transport: "P2P",
        signalingUrl: process.env.RTC_SIGNALING_URL,
        signalToken,
        iceServers: await getRtcIceServers(userId),
        mediaType: call.mediaType,
        status: call.status,
        participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length
      };
    }

    participant.status = "ACCEPTED";
    call.status = "ACCEPTED";
    if (call.participants.every((entry) => entry.status !== "RINGING")) {
      call.expiresAt = call.transport === "CLOUDFLARE"
        ? new Date(Date.now() + cloudflareMaxCallMinutes() * 60 * 1000)
        : null;
      const timeout = rtcCallTimeouts.get(callId);
      if (timeout) clearTimeout(timeout);
      rtcCallTimeouts.delete(callId);
    }
    await persistRtcCall(call);
    if (call.transport === "CLOUDFLARE" && call.expiresAt) scheduleCloudflareCallTimeout(call);
    notifyRtcCallParticipants(call, { type: "call.participant_joined", callId, userId, displayName: participant.displayName }, userId);
    if (call.transport === "CLOUDFLARE") {
      return {
        callId,
        transport: "CLOUDFLARE",
        mediaType: call.mediaType,
        status: call.status,
        participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length,
        participants: call.participants.filter((entry) => entry.status === "ACCEPTED").map((entry) => entry.userId)
      };
    }
    const token = await createLiveKitParticipantToken(call, userId, participant.displayName);
    return {
      callId,
      transport: "LIVEKIT",
      roomUrl: process.env.LIVEKIT_URL,
      token,
      mediaType: call.mediaType,
      status: call.status,
      participantCount: call.participants.filter((entry) => entry.status === "ACCEPTED").length,
      participants: call.participants.filter((entry) => entry.status === "ACCEPTED").map((entry) => entry.userId)
    };
  } catch (error) {
    request.log.error({ error, callId }, "RTC callee credential creation failed");
    return reply.code(503).send({ error: "RTC_TOKEN_FAILED", message: "接听连接凭据生成失败，请稍后重试。" });
  }
});

app.post("/v1/calls/:callId/reject", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return { ok: true };
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant || participant.status !== "RINGING") return reply.code(403).send({ error: "NOT_CALL_RECIPIENT" });
  participant.status = "REJECTED";
  if (call.participants.every((entry) => entry.status !== "RINGING")) {
    call.expiresAt = null;
    const timeout = rtcCallTimeouts.get(callId);
    if (timeout) clearTimeout(timeout);
    rtcCallTimeouts.delete(callId);
  }
  await persistRtcCall(call);
  if (call.participants.length === 2) {
    sendRealtimeEvent(call.callerId, { type: "call.rejected", callId });
    await clearRtcCall(callId);
  } else {
    notifyRtcCallParticipants(call, { type: "call.participant_rejected", callId, userId });
    if (call.participants.every((entry) => entry.userId === call.callerId || entry.status === "REJECTED")) {
      notifyRtcCallEnded(call, "no_answer");
      await clearRtcCall(callId);
    }
  }
  return { ok: true };
});

app.post("/v1/calls/:callId/end", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return { ok: true };
  const participant = call.participants.find((entry) => entry.userId === userId);
  if (!participant) return reply.code(403).send({ error: "NOT_CALL_PARTICIPANT" });
  if (userId === call.callerId) {
    notifyRtcCallEnded(call, "hangup");
    await clearRtcCall(callId);
  } else {
    participant.status = "REJECTED";
    await persistRtcCall(call);
    notifyRtcCallParticipants(call, { type: "call.participant_left", callId, userId });
    if (call.participants.filter((entry) => entry.status === "ACCEPTED").length <= 1) {
      notifyRtcCallEnded(call, "hangup");
      await clearRtcCall(callId);
    }
  }
  return { ok: true };
});



app.get("/ws/:callId", { websocket: true }, (socket, request) => {
  const callId = (request.params as { callId: string }).callId;
  const authorization = request.headers.authorization ?? "";
  const token = authorization.startsWith("Bearer ") ? authorization.slice(7) : "";
  const parts = token.split(".");
  const headerPart = parts[0] ?? "";
  const payloadPart = parts[1] ?? "";
  const signaturePart = parts[2] ?? "";
  if (!/^[0-9a-f-]{36}$/i.test(callId) || parts.length !== 3 || headerPart.length > 2048 || payloadPart.length > 8192 || !signaturePart) {
    socket.close(1008, "Invalid signaling ticket");
    return;
  }

  let claims: { sub?: string; peerId?: string; callId?: string; purpose?: string; exp?: number; iat?: number };
  try {
    const header = JSON.parse(Buffer.from(headerPart, "base64url").toString("utf8")) as { alg?: string };
    claims = JSON.parse(Buffer.from(payloadPart, "base64url").toString("utf8"));
    const expected = createHmac("sha256", process.env.RTC_SIGNALING_JWT_SECRET ?? "")
      .update(headerPart + "." + payloadPart).digest("base64url");
    if (
      header.alg !== "HS256" ||
      expected !== signaturePart ||
      claims.purpose !== "rtc-signal" ||
      claims.callId !== callId ||
      typeof claims.sub !== "string" ||
      typeof claims.peerId !== "string" ||
      claims.sub === claims.peerId ||
      typeof claims.exp !== "number" ||
      claims.exp <= Math.floor(Date.now() / 1000) ||
      (typeof claims.iat === "number" && claims.iat > Math.floor(Date.now() / 1000) + 60)
    ) {
      socket.close(1008, "Invalid signaling ticket");
      return;
    }
  } catch {
    socket.close(1008, "Invalid signaling ticket");
    return;
  }

  const call = activeRtcCalls.get(callId);
  if (!call) {
    socket.close(1008, "Call is unavailable");
    return;
  }
  const isValidPair = call.transport === "P2P" &&
    call.status === "ACCEPTED" &&
    call.participants.length === 2 &&
    call.participants.some((participant) => participant.userId === claims.sub && participant.status === "ACCEPTED") &&
    call.participants.some((participant) => participant.userId === claims.peerId && participant.status === "ACCEPTED") &&
    call.callerId !== call.calleeId;
  if (!isValidPair) {
    socket.close(1008, "Call is unavailable");
    return;
  }

  const userId = claims.sub!;
  const peerId = claims.peerId!;
  const room = rtcSignalSockets.get(callId) ?? new Set<{ socket: any; userId: string; peerId: string }>();
  const client = { socket, userId, peerId };
  room.add(client);
  rtcSignalSockets.set(callId, room);
  app.log.info({ callId, userId, activeSockets: room.size }, "P2P signaling websocket connected");

  const now = Date.now();
  const pending = (rtcSignalPending.get(callId) ?? [])
    .filter((item) => item.targetUserId === userId && now - item.at < 60_000);
  for (const item of pending) {
    try { socket.send(JSON.stringify(item.event)); } catch { break; }
  }
  const remaining = (rtcSignalPending.get(callId) ?? []).filter((item) => item.targetUserId !== userId && now - item.at < 60_000);
  if (remaining.length > 0) rtcSignalPending.set(callId, remaining);
  else rtcSignalPending.delete(callId);

  let rateWindowStart = Date.now();
  let messageCount = 0;
  socket.on("message", (raw: Buffer | string) => {
    if (socket.readyState !== 1) return;
    const text = raw.toString();
    if (Buffer.byteLength(text, "utf8") > 48 * 1024) {
      socket.close(1008, "Signaling message too large");
      return;
    }
    const timestamp = Date.now();
    if (timestamp - rateWindowStart >= 60_000) {
      rateWindowStart = timestamp;
      messageCount = 0;
    }
    messageCount += 1;
    if (messageCount > 180) {
      socket.close(1008, "Signaling rate limit exceeded");
      return;
    }

    let input: { type?: string; sdp?: unknown; candidate?: unknown; sdpMid?: unknown; sdpMLineIndex?: unknown };
    try { input = JSON.parse(text); } catch {
      socket.close(1008, "Malformed signaling JSON");
      return;
    }
    const allowed = new Set(["offer", "answer", "ice", "restart", "hangup", "ping"]);
    if (!input || typeof input !== "object" || !allowed.has(input.type ?? "")) {
      socket.close(1008, "Unsupported signaling event");
      return;
    }
    if (input.type === "ping") {
      try { socket.send(JSON.stringify({ type: "pong", at: Date.now() })); } catch {}
      return;
    }

    const payload: Record<string, unknown> = {};
    if (input.type === "offer" || input.type === "answer") {
      if (typeof input.sdp !== "string" || !input.sdp || input.sdp.length > 24_000) {
        socket.close(1008, "Invalid session description");
        return;
      }
      payload.sdp = input.sdp;
    } else if (input.type === "ice") {
      if (typeof input.candidate !== "string" || !input.candidate || input.candidate.length > 4096) {
        socket.close(1008, "Invalid ICE candidate");
        return;
      }
      payload.candidate = input.candidate;
      if (typeof input.sdpMid === "string") payload.sdpMid = input.sdpMid.slice(0, 128);
      if (Number.isInteger(input.sdpMLineIndex)) payload.sdpMLineIndex = input.sdpMLineIndex;
    }

    const event = { type: input.type, from: userId, payload, at: Date.now() };
    const peerSockets = [...(rtcSignalSockets.get(callId) ?? [])].filter((entry) =>
      entry.userId === peerId && entry.peerId === userId && entry.socket.readyState === 1
    );
    if (peerSockets.length > 0) {
      for (const entry of peerSockets) {
        try { entry.socket.send(JSON.stringify(event)); } catch {}
      }
    } else if (input.type !== "hangup") {
      const fresh = (rtcSignalPending.get(callId) ?? []).filter((item) => Date.now() - item.at < 60_000);
      fresh.push({ targetUserId: peerId, event, at: Date.now() });
      rtcSignalPending.set(callId, fresh.slice(-32));
    }

    if (input.type === "hangup") {
      rtcSignalPending.delete(callId);
      const currentCall = activeRtcCalls.get(callId);
      if (currentCall) {
        notifyRtcCallEnded(currentCall, "hangup");
      }
      for (const entry of [...(rtcSignalSockets.get(callId) ?? [])]) {
        try { entry.socket.close(1000, "Call ended"); } catch {}
      }
      rtcSignalSockets.delete(callId);
      // The signaling hangup is itself an authoritative end-of-call signal.
      // Do not depend only on a second HTTP request from a client that may be
      // backgrounded, killed, or disconnected immediately after sending it.
      void clearRtcCall(callId).catch((error) => {
        app.log.error({ error, callId }, "Failed to persist P2P signaling hangup");
      });
    }
  });

  let cleanedUp = false;
  const cleanup = () => {
    if (cleanedUp) return;
    cleanedUp = true;
    const current = rtcSignalSockets.get(callId);
    current?.delete(client);
    const peers = [...(rtcSignalSockets.get(callId) ?? [])].filter((entry) =>
      entry.userId === peerId && entry.peerId === userId && entry.socket.readyState === 1
    );
    for (const entry of peers) {
      try { entry.socket.send(JSON.stringify({ type: "peer.disconnected", from: userId, at: Date.now() })); } catch {}
    }
    if (current?.size === 0) rtcSignalSockets.delete(callId);
  };
  socket.on("close", (code: number, reason: Buffer) => {
    cleanup();
    app.log.warn(
      { callId, userId, code, reason: reason.toString("utf8").slice(0, 160) },
      "P2P signaling websocket closed"
    );
  });
  socket.on("error", (error: Error) => {
    cleanup();
    app.log.warn(
      { callId, userId, errorName: error.name, errorMessage: error.message.slice(0, 160) },
      "P2P signaling websocket error"
    );
  });
});


app.get("/v1/realtime", { websocket: true }, async (socket, request) => {
  const authorization = request.headers.authorization;
  if (!authorization?.startsWith("Bearer ")) {
    socket.close(1008, "Authentication required");
    return;
  }

  try {
    const payload = app.jwt.verify<{ sub: string; sid?: string }>(authorization.slice(7));
    const userId = payload.sub;
    if (!userId) {
      socket.close(1008, "Invalid token");
      return;
    }
    if (payload.sid) {
      const activeSession = await prisma.authSession.findFirst({
        where: { id: payload.sid, userId, revokedAt: null, expiresAt: { gt: new Date() } },
        select: { id: true }
      });
      if (!activeSession) {
        socket.close(1008, "Session revoked or expired");
        return;
      }
    }

    const sockets = connectedSockets.get(userId) ?? new Set();
    sockets.add(socket);
    socketSessionIds.set(socket as object, payload.sid ?? "");
    connectedSockets.set(userId, sockets);

    // Detect half-open mobile connections so stale sockets do not linger in the delivery registry.
    let socketAlive = true;
    const heartbeat = setInterval(() => {
      if (!socketAlive) {
        clearInterval(heartbeat);
        socket.terminate();
        return;
      }
      socketAlive = false;
      try {
        socket.ping();
      } catch {
        clearInterval(heartbeat);
        socket.terminate();
      }
    }, 25000);
    socket.on("pong", () => { socketAlive = true; });
    socket.send(JSON.stringify({ type: "connection.ready" }));

    socket.on("message", async (raw: Buffer | string) => {
      try {
        const decoded = JSON.parse(raw.toString()) as unknown;
        const parsed = wsMessageSchema.safeParse(decoded);
        if (!parsed.success) {
          socket.send(JSON.stringify({ type: "error", code: "INVALID_MESSAGE" }));
          return;
        }
        const message = await createMessage(userId, parsed.data.conversationId, parsed.data.content);
        if (!message) {
          socket.send(JSON.stringify({ type: "error", code: "NOT_A_MEMBER" }));
        }
      } catch {
        socket.send(JSON.stringify({ type: "error", code: "BAD_PAYLOAD" }));
      }
    });

    socket.on("close", () => {
      clearInterval(heartbeat);
      const current = connectedSockets.get(userId);
      current?.delete(socket);
      if (current?.size === 0) connectedSockets.delete(userId);
    });
    socket.on("error", () => {
      clearInterval(heartbeat);
      const current = connectedSockets.get(userId);
      current?.delete(socket);
      if (current?.size === 0) connectedSockets.delete(userId);
    });
  } catch {
    socket.close(1008, "Invalid token");
  }
});


const profileUpdateSchema = z.object({
  displayName: z.string().trim().min(1).max(32).optional(),
  bio: z.string().trim().max(300).optional(),
  gender: z.enum(["", "男", "女", "其他"]).optional(),
  region: z.string().trim().max(80).optional(),
  profilePublic: z.boolean().optional(),
  presenceStatus: z.enum(["在线", "隐身", "忙碌", "离开", "请勿打扰"]).optional(),
  presenceCustomText: z.string().trim().max(80).optional(),
  presenceSymbol: z.string().trim().min(1).max(8).optional(),
  avatarUrl: z.string().url().max(2048).nullable().optional()
}).refine((value) => Object.keys(value).length > 0);
const friendProfileSchema = z.object({
  remark: z.string().trim().max(32).nullable().optional(),
  groupName: z.string().trim().min(1).max(32).optional(),
  specialCare: z.boolean().optional(),
  blocked: z.boolean().optional()
}).refine((value) => Object.keys(value).length > 0);
const momentSchema = z.object({ content: z.string().trim().min(1).max(3000) });
const commentSchema = z.object({ content: z.string().trim().min(1).max(500) });
const favoriteSchema = z.object({
  kind: z.enum(["MESSAGE", "MOMENT", "TEXT", "IMAGE", "FILE"]),
  content: z.string().trim().min(1).max(10000),
  sourceId: z.string().max(128).optional()
});
const groupUpdateSchema = z.object({
  title: z.string().trim().min(1).max(80).optional(),
  announcement: z.string().trim().max(2000).nullable().optional()
}).refine((value) => Object.keys(value).length > 0);
const groupMembersSchema = z.object({ userIds: z.array(z.string().cuid()).min(1).max(48) });

app.patch("/v1/me", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = profileUpdateSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.flatten() });
  const user = await prisma.user.update({
    where: { id: userId },
    data: parsed.data,
    select: {
      id: true, identifier: true, displayName: true, bio: true, gender: true, region: true,
      profilePublic: true, presenceStatus: true, presenceCustomText: true, presenceSymbol: true,
      avatarUrl: true, createdAt: true
    }
  });
  if (parsed.data.profilePublic !== undefined) {
    sendRealtimeEvent(userId, {
      type: "user.preferences.updated",
      userId,
      profilePublic: user.profilePublic
    });
  }
  if (
    parsed.data.presenceStatus !== undefined ||
    parsed.data.presenceCustomText !== undefined ||
    parsed.data.presenceSymbol !== undefined
  ) {
    sendRealtimeEvent(userId, {
      type: "user.presence.updated",
      userId,
      presenceStatus: user.presenceStatus,
      presenceCustomText: user.presenceCustomText,
      presenceSymbol: user.presenceSymbol
    });
  }
  return { user };
});

app.patch("/v1/me/avatar", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({ avatarUrl: z.string().url().max(2048) }).safeParse(request.body);
  if (!parsed.success) {
    return reply.code(400).send({ error: "INVALID_AVATAR_URL", message: "头像地址无效，请重新上传。" });
  }

  let avatar: URL;
  try {
    avatar = new URL(parsed.data.avatarUrl);
  } catch {
    return reply.code(400).send({ error: "INVALID_AVATAR_URL" });
  }

  // Only permit this account's own API avatar endpoint and storage prefix.
  const expectedPath = `/v1/users/${userId}/avatar`;
  const key = avatar.searchParams.get("key");
  if (
    avatar.protocol !== "https:" ||
    avatar.hostname !== request.hostname ||
    avatar.pathname !== expectedPath ||
    !key ||
    !key.startsWith(`users/${userId}/`) ||
    key.includes("..")
  ) {
    return reply.code(400).send({ error: "AVATAR_OWNERSHIP_REQUIRED", message: "只能保存当前账号自己上传的头像。" });
  }

  const user = await prisma.user.update({
    where: { id: userId },
    data: { avatarUrl: avatar.toString() },
    select: { id: true, identifier: true, displayName: true, bio: true, gender: true, region: true, avatarUrl: true, createdAt: true }
  });
  return { user };
});

app.patch("/v1/friends/:friendId/profile", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const friendId = (request.params as { friendId: string }).friendId;
  const parsed = friendProfileSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const accepted = await prisma.friendRequest.findFirst({
    where: { status: "ACCEPTED", OR: [{ senderId: userId, receiverId: friendId }, { senderId: friendId, receiverId: userId }] }
  });
  if (!accepted) return reply.code(404).send({ error: "FRIEND_NOT_FOUND" });
  const profile = await prisma.friendProfile.upsert({
    where: { ownerId_friendId: { ownerId: userId, friendId } },
    create: { ownerId: userId, friendId, ...parsed.data },
    update: parsed.data
  });
  return { profile };
});

app.delete("/v1/friends/:friendId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const friendId = (request.params as { friendId: string }).friendId;
  await prisma.$transaction([
    prisma.friendRequest.deleteMany({
      where: { status: "ACCEPTED", OR: [{ senderId: userId, receiverId: friendId }, { senderId: friendId, receiverId: userId }] }
    }),
    prisma.friendProfile.deleteMany({ where: { OR: [{ ownerId: userId, friendId }, { ownerId: friendId, friendId: userId }] } })
  ]);
  return { success: true };
});

app.patch("/v1/conversations/:conversationId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const parsed = groupUpdateSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const membership = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } },
    include: { conversation: true }
  });
  if (!membership || !membership.conversation.isGroup) return reply.code(404).send({ error: "GROUP_NOT_FOUND" });
  if (membership.role !== "ADMIN") return reply.code(403).send({ error: "ADMIN_REQUIRED" });
  const group = await prisma.conversation.update({ where: { id: conversationId }, data: parsed.data });
  return { conversation: group };
});

app.post("/v1/conversations/:conversationId/members", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;
  const parsed = groupMembersSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const membership = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId, userId } },
    include: { conversation: true }
  });
  if (!membership || !membership.conversation.isGroup) return reply.code(404).send({ error: "GROUP_NOT_FOUND" });
  if (membership.role !== "ADMIN") return reply.code(403).send({ error: "ADMIN_REQUIRED" });
  const targetIds = [...new Set(parsed.data.userIds)].filter((id) => id !== userId);
  const existingUsers = await prisma.user.count({ where: { id: { in: targetIds } } });
  if (existingUsers !== targetIds.length) return reply.code(400).send({ error: "UNKNOWN_PARTICIPANT" });
  const acceptedFriends = await prisma.friendRequest.findMany({
    where: {
      status: "ACCEPTED",
      OR: targetIds.map((id) => ({ senderId: userId, receiverId: id })).concat(targetIds.map((id) => ({ senderId: id, receiverId: userId })))
    },
    select: { senderId: true, receiverId: true }
  });
  const acceptedIds = new Set(acceptedFriends.map((edge) => edge.senderId === userId ? edge.receiverId : edge.senderId));
  if (targetIds.some((id) => !acceptedIds.has(id))) return reply.code(403).send({ error: "FRIENDS_ONLY", message: "只能邀请已添加的好友。" });
  await prisma.conversationMember.createMany({
    data: targetIds.map((id) => ({ conversationId, userId: id, role: "MEMBER" })),
    skipDuplicates: true
  });
  const members = await prisma.conversationMember.findMany({
    where: { conversationId },
    include: { user: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } } },
    orderBy: { joinedAt: "asc" }
  });
  return { members };
});

app.delete("/v1/conversations/:conversationId/members/:memberId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { conversationId: string; memberId: string };
  const actor = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId: params.conversationId, userId } },
    include: { conversation: true }
  });
  if (!actor || !actor.conversation.isGroup) return reply.code(404).send({ error: "GROUP_NOT_FOUND" });
  if (params.memberId !== userId && actor.role !== "ADMIN") return reply.code(403).send({ error: "ADMIN_REQUIRED" });
  const target = await prisma.conversationMember.findUnique({
    where: { conversationId_userId: { conversationId: params.conversationId, userId: params.memberId } }
  });
  if (!target) return reply.code(404).send({ error: "MEMBER_NOT_FOUND" });
  if (target.role === "ADMIN" && params.memberId !== userId) {
    const otherAdmins = await prisma.conversationMember.count({ where: { conversationId: params.conversationId, role: "ADMIN", userId: { not: params.memberId } } });
    if (otherAdmins === 0) return reply.code(400).send({ error: "LAST_ADMIN" });
  }
  await prisma.conversationMember.delete({ where: { id: target.id } });
  return { success: true };
});

app.post("/v1/messages/:messageId/recall", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const messageId = (request.params as { messageId: string }).messageId;
  const message = await prisma.message.findUnique({ where: { id: messageId } });
  if (!message || message.senderId !== userId) return reply.code(404).send({ error: "MESSAGE_NOT_FOUND" });
  if (Date.now() - message.createdAt.getTime() > 2 * 60 * 1000) return reply.code(400).send({ error: "RECALL_EXPIRED", message: "消息发送超过两分钟，无法撤回。" });
  const updated = await prisma.message.update({
    where: { id: messageId },
    data: { content: "你撤回了一条消息", recalledAt: new Date() }
  });
  const members = await prisma.conversationMember.findMany({ where: { conversationId: message.conversationId }, select: { userId: true } });
  const event = JSON.stringify({ type: "message.recalled", message: updated });
  for (const member of members) {
    const sockets = connectedSockets.get(member.userId);
    if (!sockets) continue;
    for (const socket of sockets) if (socket.readyState === 1) socket.send(event);
  }
  return { message: updated };
});

app.get("/v1/moments", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const moments = await prisma.moment.findMany({
    include: {
      author: { select: { id: true, displayName: true, avatarUrl: true } },
      likes: { where: { userId }, select: { id: true } },
      comments: {
        take: 30,
        orderBy: { createdAt: "asc" },
        include: { user: { select: { id: true, displayName: true, avatarUrl: true } } }
      },
      _count: { select: { likes: true, comments: true } }
    },
    orderBy: { createdAt: "desc" },
    take: 100
  });
  return {
    moments: moments.map(({ likes, _count, ...moment }) => ({
      ...moment,
      likedByMe: likes.length > 0,
      likeCount: _count.likes,
      commentCount: _count.comments
    }))
  };
});

app.post("/v1/moments", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = momentSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const moment = await prisma.moment.create({
    data: { authorId: userId, content: parsed.data.content },
    include: { author: { select: { id: true, displayName: true, avatarUrl: true } } }
  });
  return reply.code(201).send({ moment });
});

app.delete("/v1/moments/:momentId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const momentId = (request.params as { momentId: string }).momentId;
  const deleted = await prisma.moment.deleteMany({ where: { id: momentId, authorId: userId } });
  if (deleted.count === 0) return reply.code(404).send({ error: "MOMENT_NOT_FOUND" });
  return { success: true };
});

app.post("/v1/moments/:momentId/like", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const momentId = (request.params as { momentId: string }).momentId;
  const existing = await prisma.momentLike.findUnique({ where: { momentId_userId: { momentId, userId } } });
  if (existing) await prisma.momentLike.delete({ where: { id: existing.id } });
  else {
    try { await prisma.momentLike.create({ data: { momentId, userId } }); }
    catch { return reply.code(404).send({ error: "MOMENT_NOT_FOUND" }); }
  }
  const likeCount = await prisma.momentLike.count({ where: { momentId } });
  return { liked: !existing, likeCount };
});

app.post("/v1/moments/:momentId/comments", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const momentId = (request.params as { momentId: string }).momentId;
  const parsed = commentSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const comment = await prisma.momentComment.create({
    data: { momentId, userId, content: parsed.data.content },
    include: { user: { select: { id: true, displayName: true, avatarUrl: true } } }
  }).catch(() => null);
  if (!comment) return reply.code(404).send({ error: "MOMENT_NOT_FOUND" });
  return reply.code(201).send({ comment });
});


const novelBookInputSchema = z.object({
  title: z.string().trim().min(1).max(160),
  author: z.string().trim().min(1).max(80),
  description: z.string().max(8000).default(""),
  coverUrl: z.string().url().max(2048).optional().nullable(),
  category: z.string().trim().min(1).max(40).default("其他"),
  tags: z.array(z.string().trim().min(1).max(24)).max(12).default([]),
  isCompleted: z.boolean().default(false)
});
const licensedNovelInputSchema = z.object({
  title: z.string().trim().min(1).max(160),
  author: z.string().trim().min(1).max(80),
  description: z.string().max(8000).default(""),
  coverUrl: z.string().url().max(2048).refine((value) => value.startsWith("https://"), "Cover URL must use HTTPS.").optional().nullable(),
  coverLicenseReference: z.string().trim().min(1).max(2048).optional().nullable(),
  rightsEvidenceReference: z.string().trim().min(3).max(2048),
  authorizationReference: z.string().trim().min(3).max(300).optional().nullable(),
  rightsBasis: z.enum(["PARTNER_LICENSE", "PUBLIC_DOMAIN", "OPEN_LICENSE"]),
  metadataDisplayAllowed: z.literal(true),
  readerAccessMode: z.literal("IN_APP_GRANTED"),
  category: z.string().trim().min(1).max(40).default("其他"),
  tags: z.array(z.string().trim().min(1).max(24)).max(12).default([]),
  provider: z.string().trim().min(2).max(80),
  providerBookId: z.string().trim().min(1).max(180),
  rightsTerritory: z.string().trim().regex(/^(WORLD|[A-Z]{2})$/).default("CN"),
  rightsStartAt: z.string().datetime(),
  rightsEndAt: z.string().datetime().optional().nullable()
}).superRefine((value, context) => {
  if (value.rightsEndAt && new Date(value.rightsEndAt) <= new Date(value.rightsStartAt)) {
    context.addIssue({ code: "custom", path: ["rightsEndAt"], message: "授权结束时间必须晚于开始时间。" });
  }
  if (value.rightsBasis === "PARTNER_LICENSE" && !value.authorizationReference) {
    context.addIssue({
      code: "custom",
      path: ["authorizationReference"],
      message: "商业作品必须提供已签署合同或授权单编号。"
    });
  }
  if (value.coverUrl && !value.coverLicenseReference) {
    context.addIssue({
      code: "custom",
      path: ["coverLicenseReference"],
      message: "必须单独提供封面展示授权依据。"
    });
  }
});
const novelChapterInputSchema = z.object({
  chapterNumber: z.number().int().positive(),
  title: z.string().trim().min(1).max(200),
  content: z.string().min(1).max(200000),
  publish: z.boolean().default(false)
});
const novelProgressSchema = z.object({
  chapterId: z.string().cuid().nullable().optional(),
  chapterNumber: z.number().int().positive(),
  paragraphIndex: z.number().int().min(0).default(0)
});

function licensedNovelRightsFilter(): Prisma.NovelBookWhereInput {
  const now = new Date();
  return {
    rightsStatus: "LICENSED",
    rightsEvidenceReference: { not: null },
    rightsBasis: { in: ["PARTNER_LICENSE", "PUBLIC_DOMAIN", "OPEN_LICENSE"] },
    metadataDisplayAllowed: true,
    readerAccessMode: "IN_APP_GRANTED",
    AND: [
      // Cover art is a separate protected asset; a book licence does not
      // automatically grant the right to display its original cover.
      { OR: [{ coverUrl: null }, { coverLicenseReference: { not: null } }] },
      { OR: [{ rightsStartAt: null }, { rightsStartAt: { lte: now } }] },
      { OR: [{ rightsEndAt: null }, { rightsEndAt: { gt: now } }] }
    ]
  };
}

function verifiedNovelRightsFilter(): Prisma.NovelBookWhereInput {
  return {
    OR: [
      // Original works owned by 夏小集 do not need a third-party license window.
      { rightsStatus: "OWNED" },
      licensedNovelRightsFilter()
    ]
  };
}

function activeNovelRightsFilter(userTerritory: string | null): Prisma.NovelBookWhereInput {
  return {
    OR: [
      { rightsStatus: "OWNED" },
      {
        AND: [
          licensedNovelRightsFilter(),
          // If the user's profile region is blank or unrecognized, only
          // worldwide rights are exposed. Never guess a user's legal territory.
          { rightsTerritory: { in: userTerritory ? ["WORLD", userTerritory] : ["WORLD"] } }
        ]
      }
    ]
  };
}

async function getNovelUserTerritory(userId: string): Promise<string | null> {
  const user = await prisma.user.findUnique({
    where: { id: userId },
    select: { region: true }
  });
  return resolveNovelTerritory(user?.region);
}


app.get("/v1/novel-sources", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  return {
    readingMode: "IN_APP_ONLY",
    catalogMode: "UNIFIED",
    providers: NOVEL_MARKET_SOURCES.map((source, index) => ({
      id: source.id,
      name: source.name,
      aliases: source.aliases,
      region: source.region,
      category: source.kind,
      order: index + 1,
      status: "NOT_CONNECTED",
      accessMode: source.integrationMode,
      officialUrl: source.officialUrl,
      cooperationUrl: source.cooperationUrl ?? null,
      message: source.notes
    }))
  };
});

function novelCatalogVisibilityFilter(): Prisma.NovelBookWhereInput {
  // The batch Wikisource connector is restricted to curated narrative fiction.
  // Other providers and existing user-authored novels retain their normal visibility.
  return {
    OR: [
      { provider: null },
      { provider: { not: "wikisource-zh-batch" } },
      { tags: { has: "小说" } }
    ]
  };
}

app.get("/v1/novels", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.object({
    q: z.string().trim().max(100).optional(),
    category: z.string().trim().max(40).optional(),
    shelf: z.enum(["true", "false"]).optional().transform((value) => value === "true"),
    limit: z.coerce.number().int().min(1).max(50).default(30),
    cursor: z.string().cuid().optional()
  }).safeParse(request.query);
  if (!query.success) return reply.code(400).send({ error: "INVALID_QUERY" });
  const { q, category, shelf, limit, cursor } = query.data;
  const userTerritory = await getNovelUserTerritory(userId);
  const where: Prisma.NovelBookWhereInput = {
    isPublished: true,
    AND: [novelCatalogVisibilityFilter()],
    ...activeNovelRightsFilter(userTerritory),
    ...(q ? { OR: [{ title: { contains: q, mode: "insensitive" } }, { author: { contains: q, mode: "insensitive" } }] } : {}),
    ...(category ? { category } : {}),
    ...(shelf ? { shelfItems: { some: { userId } } } : {})
  };
  const books = await prisma.novelBook.findMany({
    where, take: limit + 1, ...(cursor ? { cursor: { id: cursor }, skip: 1 } : {}),
    orderBy: [{ sortWeight: "desc" }, { updatedAt: "desc" }],
    include: { _count: { select: { chapters: { where: { isPublished: true } } } },
      shelfItems: { where: { userId }, select: { id: true } },
      readingProgress: { where: { userId }, orderBy: { updatedAt: "desc" }, select: { chapterNumber: true, updatedAt: true }, take: 1 } }
  });
  const hasMore = books.length > limit;
  const items = books.slice(0, limit).map(({
    shelfItems, readingProgress, _count,
    rightsEvidenceReference: _rightsEvidenceReference,
    authorizationReference: _authorizationReference,
    coverLicenseReference: _coverLicenseReference,
    ...book
  }) => ({
    ...book, chapterCount: _count.chapters, inShelf: shelfItems.length > 0,
    lastReadChapter: readingProgress[0]?.chapterNumber ?? null
  }));
  return { books: items, nextCursor: hasMore ? items[items.length - 1]?.id ?? null : null };
});

app.get("/v1/novels/:bookId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const { bookId } = request.params as { bookId: string };
  const userTerritory = await getNovelUserTerritory(userId);
  const book = await prisma.novelBook.findFirst({
    where: { id: bookId, isPublished: true, AND: [novelCatalogVisibilityFilter()], ...activeNovelRightsFilter(userTerritory) },
    include: { _count: { select: { chapters: { where: { isPublished: true } } } },
      shelfItems: { where: { userId }, select: { id: true } },
      readingProgress: { where: { userId }, take: 1 } }
  });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_FOUND", message: "小说不存在或暂未上架。" });
  const {
    _count, shelfItems, readingProgress,
    rightsEvidenceReference: _rightsEvidenceReference,
    authorizationReference: _authorizationReference,
    coverLicenseReference: _coverLicenseReference,
    ...data
  } = book;
  return { book: { ...data, chapterCount: _count.chapters, inShelf: shelfItems.length > 0, progress: readingProgress[0] ?? null } };
});

app.get("/v1/novels/:bookId/chapters", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const { bookId } = request.params as { bookId: string };
  const userTerritory = await getNovelUserTerritory(userId);
  const book = await prisma.novelBook.findFirst({ where: { id: bookId, isPublished: true, AND: [novelCatalogVisibilityFilter()], ...activeNovelRightsFilter(userTerritory) }, select: { id: true } });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_FOUND" });
  const chapters = await prisma.novelChapter.findMany({
    where: { bookId, isPublished: true }, orderBy: { chapterNumber: "asc" },
    select: { id: true, chapterNumber: true, title: true, wordCount: true, publishedAt: true }
  });
  return { chapters };
});

app.get("/v1/novels/:bookId/chapters/:chapterNumber", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const userTerritory = await getNovelUserTerritory(userId);
  const params = z.object({ bookId: z.string().cuid(), chapterNumber: z.coerce.number().int().positive() }).safeParse(request.params);
  if (!params.success) return reply.code(400).send({ error: "INVALID_CHAPTER" });
  const chapter = await prisma.novelChapter.findFirst({
    where: { bookId: params.data.bookId, chapterNumber: params.data.chapterNumber, isPublished: true, book: { isPublished: true, AND: [novelCatalogVisibilityFilter()], ...activeNovelRightsFilter(userTerritory) } },
    select: { id: true, bookId: true, chapterNumber: true, title: true, content: true, wordCount: true, sourceUrl: true, licenseReference: true, attributionText: true }
  });
  if (!chapter) return reply.code(404).send({ error: "CHAPTER_NOT_FOUND", message: "章节不存在或尚未发布。" });
  const attributionLines = [
    chapter.attributionText,
    chapter.sourceUrl ? `来源页面：${chapter.sourceUrl}` : null,
    chapter.licenseReference ? `许可：${chapter.licenseReference}` : null
  ].filter((line): line is string => typeof line === "string" && line.length > 0);
  const readerContent = attributionLines.length > 0
    ? `${chapter.content}\n\n—— 来源与版权说明 ——\n${attributionLines.join("\n")}`
    : chapter.content;
  // Include attribution in the body so already-installed readers also display it.
  return { chapter: { ...chapter, content: readerContent } };
});

app.post("/v1/novels/:bookId/shelf", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const { bookId } = request.params as { bookId: string };
  const userTerritory = await getNovelUserTerritory(userId);
  const book = await prisma.novelBook.findFirst({ where: { id: bookId, isPublished: true, ...activeNovelRightsFilter(userTerritory) }, select: { id: true } });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_FOUND" });
  const item = await prisma.novelShelfItem.upsert({ where: { userId_bookId: { userId, bookId } }, create: { userId, bookId }, update: {} });
  return reply.code(201).send({ item });
});

app.delete("/v1/novels/:bookId/shelf", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const { bookId } = request.params as { bookId: string };
  await prisma.novelShelfItem.deleteMany({ where: { userId, bookId } });
  return { success: true };
});

app.put("/v1/novels/:bookId/progress", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const { bookId } = request.params as { bookId: string };
  const userTerritory = await getNovelUserTerritory(userId);
  const parsed = novelProgressSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PROGRESS" });
  const book = await prisma.novelBook.findFirst({ where: { id: bookId, isPublished: true, ...activeNovelRightsFilter(userTerritory) }, select: { id: true } });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_FOUND" });
  if (parsed.data.chapterId) {
    const chapter = await prisma.novelChapter.findFirst({ where: { id: parsed.data.chapterId, bookId, isPublished: true }, select: { id: true } });
    if (!chapter) return reply.code(400).send({ error: "INVALID_CHAPTER" });
  }
  const progress = await prisma.novelReadingProgress.upsert({
    where: { userId_bookId: { userId, bookId } },
    create: { userId, bookId, ...parsed.data },
    update: { ...parsed.data }
  });
  return { progress };
});

// Internal, token-gated trigger for a bounded Wikisource batch. The child process
// inherits the service's existing DATABASE_URL; no database credential is copied
// into a separate Render service or exposed to the caller.
app.post("/v1/internal/novels/sync-wikisource-batch", async (request, reply) => {
  if (!hasNovelBatchSyncAuthorization(request)) {
    return reply.code(403).send({ error: "NOVEL_BATCH_SYNC_FORBIDDEN" });
  }
  const parsed = z.object({
    maxBooks: z.number().int().min(1).max(1).default(1),
    maxPages: z.number().int().min(1).max(2).default(2),
    pageSize: z.number().int().min(1).max(5).default(5)
  }).strict().safeParse(request.body ?? {});
  if (!parsed.success) {
    return reply.code(400).send({ error: "INVALID_BATCH_LIMITS" });
  }
  if (activeNovelBatchSyncRunId) {
    const active = novelBatchSyncRuns.get(activeNovelBatchSyncRunId);
    if (active?.status === "running") {
      return reply.code(409).send({ error: "NOVEL_BATCH_SYNC_ALREADY_RUNNING", runId: active.id });
    }
    activeNovelBatchSyncRunId = null;
  }

  const runId = randomUUID();
  const run: NovelBatchSyncRun = {
    id: runId,
    status: "running",
    startedAt: new Date().toISOString(),
    output: ""
  };
  novelBatchSyncRuns.set(runId, run);
  activeNovelBatchSyncRunId = runId;
  for (const [existingId, existingRun] of novelBatchSyncRuns) {
    if (existingRun.status !== "running" && Date.now() - Date.parse(existingRun.startedAt) > 60 * 60 * 1000) {
      novelBatchSyncRuns.delete(existingId);
    }
  }

  const child = spawn(process.execPath, ["dist/scripts/sync-wikisource-batch.js"], {
    cwd: process.cwd(),
    env: {
      ...process.env,
      WIKISOURCE_BATCH_MAX_BOOKS: String(parsed.data.maxBooks),
      WIKISOURCE_BATCH_MAX_PAGES: String(parsed.data.maxPages),
      WIKISOURCE_BATCH_PAGE_SIZE: String(parsed.data.pageSize)
    },
    stdio: ["ignore", "pipe", "pipe"]
  });
  const appendOutput = (chunk: Buffer, level: "info" | "warn") => {
    const value = chunk.toString("utf8");
    run.output = (run.output + value).slice(-12000);
    if (level === "warn") app.log.warn({ runId, output: value }, "novel batch sync");
    else app.log.info({ runId, output: value }, "novel batch sync");
  };
  child.stdout.on("data", (chunk: Buffer) => appendOutput(chunk, "info"));
  child.stderr.on("data", (chunk: Buffer) => appendOutput(chunk, "warn"));
  child.on("error", (error) => {
    run.status = "failed";
    run.finishedAt = new Date().toISOString();
    run.output = (run.output + "\\n" + error.message).slice(-12000);
    if (activeNovelBatchSyncRunId === runId) activeNovelBatchSyncRunId = null;
    app.log.error({ runId, err: error }, "novel batch sync process failed to start");
  });
  child.on("close", (code) => {
    run.status = code === 0 ? "completed" : "failed";
    run.exitCode = code;
    run.finishedAt = new Date().toISOString();
    if (activeNovelBatchSyncRunId === runId) activeNovelBatchSyncRunId = null;
    app.log.info({ runId, status: run.status, exitCode: code }, "novel batch sync finished");
  });

  return reply.code(202).send({
    runId,
    status: run.status,
    limits: parsed.data,
    statusPath: `/v1/internal/novels/sync-wikisource-batch/${runId}`
  });
});

app.get("/v1/internal/novels/sync-wikisource-batch/:runId", async (request, reply) => {
  if (!hasNovelBatchSyncAuthorization(request)) {
    return reply.code(403).send({ error: "NOVEL_BATCH_SYNC_FORBIDDEN" });
  }
  const { runId } = request.params as { runId: string };
  const run = novelBatchSyncRuns.get(runId);
  if (!run) return reply.code(404).send({ error: "NOVEL_BATCH_SYNC_RUN_NOT_FOUND" });
  return {
    runId: run.id,
    status: run.status,
    startedAt: run.startedAt,
    finishedAt: run.finishedAt ?? null,
    exitCode: run.exitCode ?? null,
    output: run.output
  };
});

app.post("/v1/admin/novels", async (request, reply) => {
  const adminToken = process.env.NOVEL_ADMIN_TOKEN?.trim();
  if (!adminToken || request.headers.authorization !== `Bearer ${adminToken}`) {
    return reply.code(403).send({ error: "NOVEL_ADMIN_FORBIDDEN" });
  }
  const parsed = novelBookInputSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_BOOK" });
  const book = await prisma.novelBook.create({
    data: { ...parsed.data, sourceType: "ORIGINAL", rightsStatus: "OWNED", isPublished: false }
  });
  return reply.code(201).send({ book });
});

app.post("/v1/admin/novels/licensed", async (request, reply) => {
  const adminToken = process.env.NOVEL_ADMIN_TOKEN?.trim();
  if (!adminToken || request.headers.authorization !== `Bearer ${adminToken}`) {
    return reply.code(403).send({ error: "NOVEL_ADMIN_FORBIDDEN" });
  }
  const parsed = licensedNovelInputSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_LICENSED_BOOK", details: parsed.error.flatten() });
  const input = parsed.data;
  const book = await prisma.novelBook.upsert({
    where: { provider_providerBookId: { provider: input.provider, providerBookId: input.providerBookId } },
    create: {
      title: input.title, author: input.author, description: input.description,
      coverUrl: input.coverUrl ?? null, category: input.category, tags: input.tags,
      sourceType: "LICENSED", provider: input.provider, providerBookId: input.providerBookId,
      rightsStatus: "LICENSED", rightsTerritory: input.rightsTerritory,
      rightsStartAt: new Date(input.rightsStartAt), rightsEndAt: input.rightsEndAt ? new Date(input.rightsEndAt) : null,
      rightsEvidenceReference: input.rightsEvidenceReference,
      authorizationReference: input.authorizationReference ?? null,
      coverLicenseReference: input.coverLicenseReference ?? null,
      rightsBasis: input.rightsBasis,
      metadataDisplayAllowed: input.metadataDisplayAllowed,
      readerAccessMode: input.readerAccessMode,
      isPublished: false
    },
    update: {
      title: input.title, author: input.author, description: input.description,
      coverUrl: input.coverUrl ?? null, category: input.category, tags: input.tags,
      rightsTerritory: input.rightsTerritory, rightsStartAt: new Date(input.rightsStartAt),
      rightsEndAt: input.rightsEndAt ? new Date(input.rightsEndAt) : null,
      rightsEvidenceReference: input.rightsEvidenceReference,
      authorizationReference: input.authorizationReference ?? null,
      coverLicenseReference: input.coverLicenseReference ?? null,
      rightsBasis: input.rightsBasis,
      metadataDisplayAllowed: input.metadataDisplayAllowed,
      readerAccessMode: input.readerAccessMode,
      rightsStatus: "LICENSED", isPublished: false
    }
  });
  return { book, published: false, message: "正版授权书目已登记；同步章节并完成授权核验后才能上架。" };
});

app.post("/v1/admin/novels/:bookId/chapters", async (request, reply) => {
  const adminToken = process.env.NOVEL_ADMIN_TOKEN?.trim();
  if (!adminToken || request.headers.authorization !== `Bearer ${adminToken}`) {
    return reply.code(403).send({ error: "NOVEL_ADMIN_FORBIDDEN" });
  }
  const { bookId } = request.params as { bookId: string };
  const parsed = novelChapterInputSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_CHAPTER" });
  const book = await prisma.novelBook.findUnique({ where: { id: bookId }, select: { id: true } });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_FOUND" });
  const chapter = await prisma.novelChapter.upsert({
    where: { bookId_chapterNumber: { bookId, chapterNumber: parsed.data.chapterNumber } },
    create: { bookId, chapterNumber: parsed.data.chapterNumber, title: parsed.data.title,
      content: parsed.data.content, wordCount: [...parsed.data.content].length,
      isPublished: parsed.data.publish, publishedAt: parsed.data.publish ? new Date() : null },
    update: { title: parsed.data.title, content: parsed.data.content,
      wordCount: [...parsed.data.content].length, isPublished: parsed.data.publish,
      publishedAt: parsed.data.publish ? new Date() : null }
  });
  return reply.code(201).send({ chapter });
});

app.post("/v1/admin/novels/:bookId/publish", async (request, reply) => {
  const adminToken = process.env.NOVEL_ADMIN_TOKEN?.trim();
  if (!adminToken || request.headers.authorization !== `Bearer ${adminToken}`) {
    return reply.code(403).send({ error: "NOVEL_ADMIN_FORBIDDEN" });
  }
  const { bookId } = request.params as { bookId: string };
  // Admin publishing may publish owned/original works or currently licensed works.
  // Public catalog exposure remains restricted by verifiedNovelRightsFilter() below.
  const book = await prisma.novelBook.findFirst({
    where: {
      id: bookId,
      AND: [
        { id: bookId },
        verifiedNovelRightsFilter()
      ]
    },
    select: { id: true }
  });
  if (!book) return reply.code(409).send({ error: "NOVEL_RIGHTS_NOT_ACTIVE", message: "版权归属或授权期限未通过核验，暂不能上架。" });
  const publishedCount = await prisma.novelChapter.count({ where: { bookId, isPublished: true } });
  if (publishedCount === 0) return reply.code(409).send({ error: "NO_PUBLISHED_CHAPTERS", message: "至少发布一个章节后才能上架。" });
  const updated = await prisma.novelBook.update({ where: { id: bookId }, data: { isPublished: true } });
  return { book: updated };
});

app.get("/v1/favorites", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const favorites = await prisma.favorite.findMany({ where: { userId }, orderBy: { createdAt: "desc" }, take: 200 });
  return { favorites };
});

app.post("/v1/favorites", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = favoriteSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const favorite = await prisma.favorite.create({ data: { userId, ...parsed.data } });
  return reply.code(201).send({ favorite });
});

app.delete("/v1/favorites/:favoriteId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const favoriteId = (request.params as { favoriteId: string }).favoriteId;
  const deleted = await prisma.favorite.deleteMany({ where: { id: favoriteId, userId } });
  if (deleted.count === 0) return reply.code(404).send({ error: "FAVORITE_NOT_FOUND" });
  return { success: true };
});

const mediaUploadSchema = z.object({
  fileName: z.string().trim().min(1).max(180),
  contentType: z.enum([
    "image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif",
    "audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg",
    "video/mp4", "video/quicktime", "video/webm", "video/3gpp", "video/3gpp2", "video/x-matroska",
    "video/x-m4v", "video/mpeg", "video/x-msvideo", "video/avi",
    "application/pdf", "text/plain"
  ]),
  // A 100MB ceiling allows ordinary phone videos while keeping uploads bounded.
  size: z.number().int().positive().max(100 * 1024 * 1024)
});

function getStorageClient() {
  const endpoint = process.env.AWS_ENDPOINT_URL_S3;
  const accessKeyId = process.env.AWS_ACCESS_KEY_ID;
  const secretAccessKey = process.env.AWS_SECRET_ACCESS_KEY;
  if (!endpoint || !accessKeyId || !secretAccessKey) return null;
  return new S3Client({
    endpoint,
    region: process.env.AWS_REGION ?? "ap-southeast-1",
    forcePathStyle: true,
    // Several S3-compatible stores do not accept the SDK's optional trailing
    // CRC32/aws-chunked request envelope. Keep uploads as a signed, fixed-length
    // stream; TLS and the account-bound size ticket still protect the transfer.
    requestChecksumCalculation: "WHEN_REQUIRED",
    credentials: { accessKeyId, secretAccessKey }
  });
}

app.post("/v1/media/upload-url", { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = mediaUploadSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_MEDIA", message: "文件类型不支持或文件超过 100MB。" });
  const client = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!client || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "文件存储尚未配置。" });
  const safeName = parsed.data.fileName.replace(/[^a-zA-Z0-9._-]/g, "_").slice(-100);
  const key = "users/" + userId + "/" + crypto.randomUUID() + "-" + safeName;
  // Do not bind Content-Type into the presigned signature. Android document providers
  // normalize media MIME headers differently across vendors; the actual PUT still
  // carries Content-Type and S3 stores that value as object metadata.
  const command = new PutObjectCommand({ Bucket: bucket, Key: key, ContentLength: parsed.data.size });
  const uploadUrl = await getSignedUrl(client, command, { expiresIn: 300 });
  const uploadTicket = createMediaUploadTicket({
    userId,
    key,
    contentType: parsed.data.contentType,
    size: parsed.data.size
  }, jwtSecret);
  // Keep uploadUrl for already-installed clients. New clients use the short-lived
  // account-bound ticket and send bytes through this API instead of a phone-to-S3 PUT.
  return { uploadUrl, uploadTicket, key, contentType: parsed.data.contentType, expiresIn: 300 };
});

app.put(
  "/v1/media/upload",
  {
    bodyLimit: 100 * 1024 * 1024,
    config: { rateLimit: { max: 8, timeWindow: "1 minute" } }
  },
  async (request, reply) => {
    const userId = await authenticate(request, reply);
    if (!userId) return;

    const ticketHeader = request.headers["x-upload-ticket"];
    if (typeof ticketHeader !== "string") {
      return reply.code(403).send({ error: "INVALID_UPLOAD_TICKET", message: "上传凭证无效，请重新上传。" });
    }
    const ticket = verifyMediaUploadTicket(ticketHeader, userId, jwtSecret);
    if (!ticket) {
      return reply.code(403).send({ error: "INVALID_UPLOAD_TICKET", message: "上传凭证已失效或不属于当前账号，请重新上传。" });
    }

    const metadata = mediaUploadSchema.safeParse({
      fileName: "proxy-upload",
      contentType: ticket.contentType,
      size: ticket.size
    });
    if (!metadata.success) {
      return reply.code(400).send({ error: "INVALID_MEDIA", message: "文件类型不支持或文件超过 100MB。" });
    }
    const suppliedContentType = request.headers["x-upload-content-type"];
    if (suppliedContentType !== ticket.contentType) {
      return reply.code(400).send({ error: "UPLOAD_CONTENT_TYPE_MISMATCH", message: "文件类型与上传凭证不一致，请重新上传。" });
    }
    const contentLengthHeader = request.headers["content-length"];
    const contentLength = typeof contentLengthHeader === "string" ? Number(contentLengthHeader) : NaN;
    if (!Number.isSafeInteger(contentLength) || contentLength !== ticket.size) {
      return reply.code(400).send({ error: "UPLOAD_SIZE_MISMATCH", message: "文件大小与上传凭证不一致，请重新选择文件。" });
    }
    if (request.headers["content-encoding"]) {
      return reply.code(415).send({ error: "UNSUPPORTED_UPLOAD_ENCODING", message: "暂不支持压缩传输，请重试。" });
    }

    const input = request.body as Readable | undefined;
    if (!input || typeof input.pipe !== "function") {
      return reply.code(400).send({ error: "UPLOAD_BODY_MISSING", message: "没有收到文件内容，请重试。" });
    }
    const client = getStorageClient();
    const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
    if (!client || !bucket) {
      input.destroy();
      return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "文件存储尚未配置。" });
    }

    let receivedBytes = 0;
    const boundedStream = new Transform({
      transform(chunk, _encoding, callback) {
        const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        receivedBytes += buffer.length;
        if (receivedBytes > ticket.size || receivedBytes > 100 * 1024 * 1024) {
          callback(new Error("MEDIA_UPLOAD_SIZE_EXCEEDED"));
          return;
        }
        callback(null, buffer);
      },
      flush(callback) {
        if (receivedBytes !== ticket.size) {
          callback(new Error("MEDIA_UPLOAD_SIZE_MISMATCH"));
          return;
        }
        callback();
      }
    });
    input.on("error", (error) => boundedStream.destroy(error));
    input.pipe(boundedStream);

    try {
      await client.send(new PutObjectCommand({
        Bucket: bucket,
        Key: ticket.key,
        Body: boundedStream,
        ContentLength: ticket.size,
        ContentType: ticket.contentType
      }));
      return reply.code(201).send({ success: true, key: ticket.key, size: receivedBytes });
    } catch (error) {
      input.unpipe(boundedStream);
      input.destroy();
      boundedStream.destroy();

      const details = error && typeof error === "object" ? error as {
        name?: unknown;
        $metadata?: { httpStatusCode?: unknown; requestId?: unknown };
      } : {};
      const storageStatus = typeof details.$metadata?.httpStatusCode === "number"
        ? details.$metadata.httpStatusCode
        : null;
      const storageCode = typeof details.name === "string" ? details.name : "STORAGE_WRITE_ERROR";
      if (storageStatus == null && error instanceof Error && error.message.startsWith("MEDIA_UPLOAD_SIZE_")) {
        const tooLarge = receivedBytes > ticket.size || receivedBytes > 100 * 1024 * 1024;
        return reply.code(tooLarge ? 413 : 400).send({
          error: tooLarge ? "UPLOAD_TOO_LARGE" : "UPLOAD_SIZE_MISMATCH",
          message: tooLarge ? "文件超过 100MB 限制。" : "文件传输不完整，请重新上传。"
        });
      }
      request.log.warn({
        userId,
        size: ticket.size,
        contentType: ticket.contentType,
        storageStatus,
        storageCode,
        storageRequestId: typeof details.$metadata?.requestId === "string" ? details.$metadata.requestId : undefined
      }, "Media proxy upload to object storage failed");
      const message = storageStatus === 403
        ? "存储服务拒绝服务器写入（上游 HTTP 403），需要检查存储桶写入权限或凭据。"
        : "服务器暂时无法保存文件，请稍后重试。";
      return reply.code(502).send({
        error: "MEDIA_STORAGE_WRITE_FAILED",
        message,
        storageStatus,
        storageCode
      });
    }
  }
);

app.get("/v1/media/download", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.string().min(1).max(500).safeParse((request.query as { key?: string }).key ?? "");
  if (!query.success) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
  const keyOwnerId = query.data.split("/")[1];
  const message = await prisma.message.findFirst({
    where: {
      content: { contains: query.data },
      deletions: { none: { userId } },
      conversation: { members: { some: { userId } } }
    }
  });
  const isOwner = keyOwnerId === userId && query.data.startsWith("users/" + userId + "/generated/");
  if (!isOwner && (!message || message.senderId !== keyOwnerId)) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
  const client = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!client || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
  try {
    const object = await client.send(new GetObjectCommand({ Bucket: bucket, Key: query.data }));
    if (!object.Body) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
    reply.header("Content-Type", object.ContentType ?? "application/octet-stream");
    if (object.ContentLength != null) reply.header("Content-Length", String(object.ContentLength));
    reply.header("Cache-Control", "private, no-store");
    reply.header("X-Content-Type-Options", "nosniff");
    return reply.send(object.Body as import("node:stream").Readable);
  } catch (error) {
    request.log.warn({ errorName: error instanceof Error ? error.name : "UnknownError" }, "Media proxy download failed");
    return reply.code(502).send({ error: "MEDIA_DOWNLOAD_FAILED", message: "文件读取失败，请稍后重试。" });
  }
});

app.get("/v1/media/download-url", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.string().min(1).max(500).safeParse((request.query as { key?: string }).key ?? "");
  if (!query.success) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
  const keyOwnerId = query.data.split("/")[1];
  const message = await prisma.message.findFirst({
    where: {
      content: { contains: query.data },
      deletions: { none: { userId } },
      conversation: { members: { some: { userId } } }
    }
  });
  const isOwner = keyOwnerId === userId && query.data.startsWith("users/" + userId + "/generated/");
  if (!isOwner && (!message || message.senderId !== keyOwnerId)) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
  const client = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!client || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
  const url = await getSignedUrl(client, new GetObjectCommand({ Bucket: bucket, Key: query.data }), { expiresIn: 300 });
  return { url, expiresIn: 300 };
});
function sha256Hex(value: string) {
  return createHash("sha256").update(value).digest("hex");
}

function hmacSha256(key: Buffer | string, value: string) {
  return createHmac("sha256", key).update(value).digest();
}

async function callTencentMps(action: string, params: Record<string, unknown>) {
  const secretId = process.env.TENCENTCLOUD_SECRET_ID;
  const secretKey = process.env.TENCENTCLOUD_SECRET_KEY;
  if (!secretId || !secretKey) throw new Error("TENCENT_MPS_NOT_CONFIGURED");
  const host = "mps.tencentcloudapi.com";
  const service = "mps";
  const region = process.env.TENCENTCLOUD_REGION;
  if (!region) throw new Error("TENCENT_MPS_REGION_REQUIRED");
  const timestamp = Math.floor(Date.now() / 1000);
  const date = new Date(timestamp * 1000).toISOString().slice(0, 10);
  const payload = JSON.stringify(params);
  const contentType = "application/json; charset=utf-8";
  const canonicalHeaders = "content-type:" + contentType + "\nhost:" + host + "\nx-tc-action:" + action.toLowerCase() + "\n";
  const signedHeaders = "content-type;host;x-tc-action";
  const canonicalRequest = "POST\n/\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n" + sha256Hex(payload);
  const credentialScope = date + "/" + service + "/tc3_request";
  const stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + credentialScope + "\n" + sha256Hex(canonicalRequest);
  const secretDate = hmacSha256("TC3" + secretKey, date);
  const secretService = hmacSha256(secretDate, service);
  const secretSigning = hmacSha256(secretService, "tc3_request");
  const signature = hmacSha256(secretSigning, stringToSign).toString("hex");
  const authorization = "TC3-HMAC-SHA256 Credential=" + secretId + "/" + credentialScope + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
  const response = await fetch("https://" + host, {
    method: "POST",
    headers: {
      "Authorization": authorization,
      "Content-Type": contentType,
      "X-TC-Action": action,
      "X-TC-Version": "2019-06-12",
      "X-TC-Timestamp": String(timestamp),
      "X-TC-Region": region
    },
    body: payload,
    signal: AbortSignal.timeout(30000)
  });
  const data = await response.json() as { Response?: Record<string, unknown> };
  const result = data.Response ?? {};
  if (!response.ok || result.Error) {
    const error = result.Error as { Code?: string; Message?: string } | undefined;
    throw new Error(error?.Code ? error.Code + ": " + (error.Message ?? "Tencent MPS request failed") : "TENCENT_MPS_REQUEST_FAILED");
  }
  return result;
}
async function callTencentTcb(action: string, params: Record<string, unknown>) {
  const secretId = process.env.TENCENTCLOUD_SECRET_ID;
  const secretKey = process.env.TENCENTCLOUD_SECRET_KEY;
  if (!secretId || !secretKey) throw new Error("TENCENT_CLOUDBASE_NOT_CONFIGURED");
  const host = "tcb.tencentcloudapi.com";
  const service = "tcb";
  const timestamp = Math.floor(Date.now() / 1000);
  const date = new Date(timestamp * 1000).toISOString().slice(0, 10);
  const payload = JSON.stringify(params);
  const contentType = "application/json; charset=utf-8";
  const canonicalHeaders = "content-type:" + contentType + "\nhost:" + host + "\nx-tc-action:" + action.toLowerCase() + "\n";
  const signedHeaders = "content-type;host;x-tc-action";
  const canonicalRequest = "POST\n/\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n" + sha256Hex(payload);
  const credentialScope = date + "/" + service + "/tc3_request";
  const stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + credentialScope + "\n" + sha256Hex(canonicalRequest);
  const secretDate = hmacSha256("TC3" + secretKey, date);
  const secretService = hmacSha256(secretDate, service);
  const secretSigning = hmacSha256(secretService, "tc3_request");
  const signature = hmacSha256(secretSigning, stringToSign).toString("hex");
  const authorization = "TC3-HMAC-SHA256 Credential=" + secretId + "/" + credentialScope + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
  const response = await fetch("https://" + host, {
    method: "POST",
    headers: { "Authorization": authorization, "Content-Type": contentType, "X-TC-Action": action, "X-TC-Version": "2018-06-08", "X-TC-Timestamp": String(timestamp) },
    body: payload,
    signal: AbortSignal.timeout(30000)
  });
  const data = await response.json() as { Response?: Record<string, unknown> };
  const result = data.Response ?? {};
  if (!response.ok || result.Error) {
    const error = result.Error as { Code?: string; Message?: string } | undefined;
    throw new Error(error?.Code ? error.Code + ": " + (error.Message ?? "CloudBase API request failed") : "CLOUDBASE_API_FAILED");
  }
  return result;
}

const aiHistoryEntrySchema = z.object({
  id: z.string().trim().min(1).max(128),
  text: z.string().max(10000),
  fromMe: z.boolean(),
  time: z.string().trim().max(32).default("现在"),
  type: z.enum(["TEXT", "IMAGE", "FILE", "LOCATION"]).default("TEXT"),
  attachmentKey: z.string().trim().max(2048).nullable().optional()
});
const aiHistoryBatchSchema = z.object({
  messages: z.array(aiHistoryEntrySchema).min(1).max(20)
});

app.get("/v1/ai/history", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const [latest, user] = await Promise.all([
    prisma.aiChatMessage.findMany({
      where: { userId },
      orderBy: [{ createdAt: "desc" }, { id: "desc" }],
      take: 300
    }),
    prisma.user.findUnique({ where: { id: userId }, select: { aiHistoryClearedAt: true } })
  ]);
  return {
    messages: latest.reverse().map((entry) => ({
      id: entry.clientMessageId,
      text: entry.text,
      fromMe: entry.fromMe,
      time: entry.time,
      type: entry.type,
      attachmentKey: entry.attachmentKey,
      deliveryStatus: "SENT"
    })),
    clearedAt: user?.aiHistoryClearedAt?.toISOString() ?? null
  };
});

app.post("/v1/ai/history", { config: { rateLimit: { max: 60, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = aiHistoryBatchSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_AI_HISTORY", message: "AI 对话记录格式不正确。" });

  if (parsed.data.messages.some((entry) =>
    entry.attachmentKey && !entry.attachmentKey.startsWith(`users/${userId}/`)
  )) {
    return reply.code(403).send({ error: "AI_ATTACHMENT_OWNERSHIP_REQUIRED" });
  }

  const saved = await prisma.$transaction(async (tx) => {
    for (const entry of parsed.data.messages) {
      await tx.aiChatMessage.upsert({
        where: { userId_clientMessageId: { userId, clientMessageId: entry.id } },
        create: {
          userId,
          clientMessageId: entry.id,
          text: entry.text,
          fromMe: entry.fromMe,
          time: entry.time,
          type: entry.type,
          attachmentKey: entry.attachmentKey ?? null
        },
        update: {
          text: entry.text,
          fromMe: entry.fromMe,
          time: entry.time,
          type: entry.type,
          attachmentKey: entry.attachmentKey ?? null
        }
      });
    }
    const rows = await tx.aiChatMessage.findMany({
      where: { userId, clientMessageId: { in: parsed.data.messages.map((entry) => entry.id) } },
      orderBy: [{ createdAt: "asc" }, { id: "asc" }]
    });
    // Keep the clear marker as a durable sync boundary. Other installs must not
    // merge an old device-only cache back after the account has cleared history.
    return rows;
  });

  sendRealtimeEvent(userId, { type: "ai.history.updated" });
  return {
    messages: saved.map((entry) => ({
      id: entry.clientMessageId,
      text: entry.text,
      fromMe: entry.fromMe,
      time: entry.time,
      type: entry.type,
      attachmentKey: entry.attachmentKey,
      deliveryStatus: "SENT"
    }))
  };
});

app.delete("/v1/ai/history", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const clearedAt = new Date();
  await prisma.$transaction([
    prisma.aiChatMessage.deleteMany({ where: { userId } }),
    prisma.user.update({ where: { id: userId }, data: { aiHistoryClearedAt: clearedAt } })
  ]);
  sendRealtimeEvent(userId, { type: "ai.history.updated" });
  return { success: true, clearedAt: clearedAt.toISOString() };
});

app.get("/v1/ai/capabilities", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const hasStorage = Boolean(getStorageClient() && process.env.XIA_XIAOJI_STORAGE_BUCKET);
  const hasAgnes = Boolean(process.env.AGNES_API_KEY);
  return { capabilities: {
    aiChat: hasAgnes,
    aiImage: hasAgnes && hasStorage,
    aiVideo: process.env.AGNES_VIDEO_ENABLED === "true" && hasAgnes && hasStorage,
    payments: false,
    pushNotifications: firebasePushIsConfigured(),
    voiceVideoCalls: cloudflareRealtimeIsConfigured() || liveKitIsConfigured(),
    smsOtp: false
  } };
});
const aiImageSchema = z.object({
  prompt: z.string().trim().min(1, "请先输入图片描述。").max(8000, "图片描述不能超过 8000 字。"),
  size: z.enum(["1024x1024", "1536x1024", "1024x1536"]).default("1024x1024")
});

app.post("/v1/ai/image", { config: { rateLimit: { max: 3, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = aiImageSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", message: parsed.error.issues[0]?.message ?? "图片描述或尺寸参数不正确。" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "图片存储尚未配置。" });
  const apiKey = process.env.AGNES_API_KEY;
  if (!apiKey) return reply.code(503).send({ error: "AI_NOT_CONFIGURED" });
  const dimensions = parsed.data.size === "1536x1024" ? "3:2" : parsed.data.size === "1024x1536" ? "2:3" : "1:1";
  try {
    const response = await fetch((process.env.AGNES_BASE_URL ?? "https://apihub.agnes-ai.com").replace(/\/$/, "") + "/v1/images/generations", {
      method: "POST",
      headers: { "Authorization": "Bearer " + apiKey, "Content-Type": "application/json" },
      body: JSON.stringify({
        model: process.env.AGNES_IMAGE_MODEL ?? "agnes-image-2.5-flash",
        prompt: parsed.data.prompt,
        size: "1K",
        ratio: dimensions,
        extra_body: { response_format: "url" }
      }),
      signal: AbortSignal.timeout(240000)
    });
    const result = await response.json() as { data?: Array<{ b64_json?: string; url?: string }>; error?: { message?: string; code?: string } | string; message?: string; detail?: string };
    if (!response.ok) {
      const providerMessage = typeof result.error === "string" ? result.error : result.error?.message ?? result.message ?? result.detail ?? "upstream_error";
      const providerCode = typeof result.error === "object" ? result.error?.code : undefined;
      request.log.warn({ status: response.status, providerCode, providerMessage: providerMessage.slice(0, 240) }, "Agnes image API rejected request");
      return reply.code(502).send({ error: "AI_IMAGE_FAILED", message: "图片模型暂时未能完成请求（上游 HTTP " + response.status + "）。" });
    }
    const item = result.data?.[0];
    let bytes: Buffer;
    if (item?.b64_json) {
      bytes = Buffer.from(item.b64_json, "base64");
    } else if (item?.url?.startsWith("https://")) {
      const imageResponse = await fetch(item.url, { signal: AbortSignal.timeout(90000) });
      if (!imageResponse.ok) throw new Error("AGNES_IMAGE_DOWNLOAD_FAILED");
      bytes = Buffer.from(await imageResponse.arrayBuffer());
    } else {
      return reply.code(502).send({ error: "AI_IMAGE_EMPTY" });
    }
    if (!bytes.length || bytes.length > 15 * 1024 * 1024) return reply.code(502).send({ error: "AI_IMAGE_SIZE" });
    const key = "users/" + userId + "/generated/" + crypto.randomUUID() + ".png";
    await storage.send(new PutObjectCommand({ Bucket: bucket, Key: key, Body: bytes, ContentType: "image/png" }));
    return reply.code(201).send({ key, size: bytes.length, contentType: "image/png", model: process.env.AGNES_IMAGE_MODEL ?? "agnes-image-2.5-flash" });
  } catch (error) {
    request.log.warn({ errorName: error instanceof Error ? error.name : "UnknownError", errorMessage: error instanceof Error ? error.message.slice(0, 240) : "unknown" }, "Agnes image generation failed");
    return reply.code(502).send({ error: "AI_IMAGE_REQUEST_FAILED", message: "图片生成或保存失败，请稍后重试；若持续失败，请检查模型服务和文件存储。" });
  }
});
const aiVideoSchema = z.object({
  prompt: z.string().trim().min(3).max(2000),
  duration: z.number().int().min(4).max(12).default(5),
  aspectRatio: z.enum(["16:9", "9:16", "1:1"]).default("16:9"),
  imageUrl: z.string().url().refine((value) => value.startsWith("https://")).optional(),
  negativePrompt: z.string().trim().max(500).optional()
});

app.post("/v1/ai/video", { config: { rateLimit: { max: 4, timeWindow: "10 minutes" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = aiVideoSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", message: "视频参数不正确。" });
  if (process.env.AGNES_VIDEO_ENABLED !== "true") return reply.code(503).send({ error: "VIDEO_DISABLED_PENDING_PRICE_CONFIRMATION", message: "视频接口已接入，但尚未确认账号当前价格与免费额度，因此暂不启动生成。" });
  const apiKey = process.env.AGNES_API_KEY;
  if (!apiKey) return reply.code(503).send({ error: "AI_NOT_CONFIGURED" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "视频存储尚未配置。" });
  const activeJobs = await prisma.videoGenerationJob.count({ where: { userId, status: { in: ["WAIT", "RUN"] } } });
  if (activeJobs >= 1) return reply.code(429).send({ error: "VIDEO_JOB_ACTIVE", message: "已有视频正在生成，请完成后再提交。" });
  try {
    const model = process.env.AGNES_VIDEO_MODEL ?? "agnes-video-2.5-flash";
    const videoRequestUrl = (process.env.AGNES_BASE_URL ?? "https://apihub.agnes-ai.com").replace(/\/$/, "") + "/v1/videos";
    const videoRequestBody = JSON.stringify({
      model,
      prompt: parsed.data.prompt,
      mode: parsed.data.imageUrl ? "keyframe" : "text",
      seconds: String(parsed.data.duration),
      size: "720P",
      aspect_ratio: parsed.data.aspectRatio,
      ...(parsed.data.negativePrompt ? { negative_prompt: parsed.data.negativePrompt } : {}),
      ...(parsed.data.imageUrl ? { first_frame: parsed.data.imageUrl } : {})
    });
    let response: Response;
    for (let attempt = 0; ; attempt++) {
      response = await fetch(videoRequestUrl, {
        method: "POST",
        headers: { "Authorization": "Bearer " + apiKey, "Content-Type": "application/json" },
        body: videoRequestBody,
        signal: AbortSignal.timeout(60000)
      });
      if (![502, 503].includes(response.status) || attempt >= 1) break;
      await new Promise((resolve) => setTimeout(resolve, 1500));
    }
    const result = await response.json() as { video_id?: string; id?: string; task_id?: string; error?: { message?: string; code?: string } | string; message?: string; detail?: string };
    if (!response.ok) {
      const providerMessage = typeof result.error === "string" ? result.error : result.error?.message ?? result.message ?? result.detail ?? "upstream_error";
      const providerCode = typeof result.error === "object" ? result.error?.code : undefined;
      request.log.warn({ status: response.status, providerCode, providerMessage: providerMessage.slice(0, 240) }, "Agnes video API rejected request");
      return reply.code(502).send({ error: "VIDEO_TASK_CREATE_FAILED", message: "视频模型暂时未能创建任务（上游 HTTP " + response.status + "）。请稍后重试。" });
    }
    const providerTaskId = String(result.video_id ?? result.id ?? result.task_id ?? "");
    if (!providerTaskId) return reply.code(502).send({ error: "VIDEO_TASK_CREATE_FAILED", message: "Agnes 未返回视频任务编号。" });
    const job = await prisma.videoGenerationJob.create({
      data: {
        userId, providerTaskId, prompt: parsed.data.prompt, modelName: model, modelVersion: "2.5",
        duration: parsed.data.duration, aspectRatio: parsed.data.aspectRatio, resolution: "720P", status: "WAIT"
      }
    });
    return reply.code(202).send({ job: { id: job.id, status: job.status, duration: job.duration, aspectRatio: job.aspectRatio, model } });
  } catch (error) {
    request.log.warn({ error }, "Agnes video task creation failed");
    return reply.code(502).send({ error: "VIDEO_TASK_CREATE_FAILED", message: "Agnes 视频任务创建失败，请稍后重试。" });
  }
});

app.get("/v1/ai/video/:jobId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const jobId = (request.params as { jobId: string }).jobId;
  let job = await prisma.videoGenerationJob.findFirst({ where: { id: jobId, userId } });
  if (!job) return reply.code(404).send({ error: "VIDEO_JOB_NOT_FOUND" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "视频存储尚未配置。" });
  if (job.status === "WAIT" || job.status === "RUN") {
    try {
      const model = job.modelName || process.env.AGNES_VIDEO_MODEL || "agnes-video-2.5-flash";
      const pollUrl = (process.env.AGNES_BASE_URL ?? "https://apihub.agnes-ai.com").replace(/\/$/, "") +
        "/agnesapi?video_id=" + encodeURIComponent(job.providerTaskId) + "&model_name=" + encodeURIComponent(model);
      const response = await fetch(pollUrl, {
        headers: { "Authorization": "Bearer " + (process.env.AGNES_API_KEY ?? "") },
        signal: AbortSignal.timeout(45000)
      });
      const result = await response.json() as {
        status?: string;
        internal_status?: string;
        completed_at?: string | number | null;
        url?: string;
        video_url?: string;
        metadata?: { url?: string; video_url?: string };
        output?: { url?: string; video_url?: string };
        message?: string;
        error?: { message?: string } | string;
      };
      if (!response.ok) throw new Error("AGNES_VIDEO_POLL_HTTP_" + response.status);
      const status = String(result.status ?? (result.completed_at ? "completed" : result.internal_status ?? "running")).toLowerCase();
      if (status === "completed" || status === "success" || status === "succeeded") {
        const resultUrl = result.url ?? result.video_url ?? result.metadata?.url ?? result.metadata?.video_url ?? result.output?.url ?? result.output?.video_url;
        if (!resultUrl?.startsWith("https://")) throw new Error("AGNES_VIDEO_URL_MISSING");
        const videoResponse = await fetch(resultUrl, { signal: AbortSignal.timeout(120000) });
        if (!videoResponse.ok) throw new Error("VIDEO_DOWNLOAD_FAILED");
        const bytes = Buffer.from(await videoResponse.arrayBuffer());
        if (bytes.length === 0 || bytes.length > 180 * 1024 * 1024) throw new Error("VIDEO_FILE_SIZE_INVALID");
        const key = "users/" + userId + "/generated/" + crypto.randomUUID() + ".mp4";
        await storage.send(new PutObjectCommand({ Bucket: bucket, Key: key, Body: bytes, ContentType: "video/mp4" }));
        job = await prisma.videoGenerationJob.update({ where: { id: job.id }, data: { status: "DONE", videoObjectKey: key } });
      } else if (status === "failed" || status === "error") {
        const providerFailure = typeof result.error === "string" ? result.error : result.error?.message ?? result.message ?? "视频生成失败";
        job = await prisma.videoGenerationJob.update({ where: { id: job.id }, data: { status: "FAIL", failureMessage: String(providerFailure).slice(0, 500) } });
      } else {
        job = await prisma.videoGenerationJob.update({ where: { id: job.id }, data: { status: "RUN" } });
      }
    } catch (error) {
      request.log.warn({ error, jobId }, "Agnes video status query failed");
      return reply.code(502).send({ error: "VIDEO_STATUS_FAILED", message: "查询视频进度失败，请稍后重试。" });
    }
  }
  let downloadUrl: string | null = null;
  if (job.status === "DONE" && job.videoObjectKey) {
    if (storage && bucket) downloadUrl = await getSignedUrl(storage, new GetObjectCommand({ Bucket: bucket, Key: job.videoObjectKey }), { expiresIn: 3600 });
  }
  return { job: { id: job.id, status: job.status, duration: job.duration, aspectRatio: job.aspectRatio, resolution: job.resolution, key: job.videoObjectKey, downloadUrl, failureMessage: job.failureMessage } };
});
const aiChatSchema = z.object({
  prompt: z.string().trim().min(1).max(8000),
  mode: z.enum(["chat", "summary", "translate", "smart_reply"]).default("chat"),
  history: z.array(z.object({
    role: z.enum(["user", "assistant"]),
    content: z.string().max(8000)
  })).max(20).optional()
});

app.post("/v1/ai/chat", { config: { rateLimit: { max: 20, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = aiChatSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const systemPrompt = parsed.data.mode === "summary"
    ? "你是夏小集的内容总结助手。提炼重点、结论与待办，使用简洁的简体中文，不添加原文没有的信息。"
    : parsed.data.mode === "translate"
      ? "你是夏小集的翻译助手。准确翻译用户内容，尽量保留语气、格式和专有名词；未指定目标语言时根据上下文判断或询问。"
      : parsed.data.mode === "smart_reply"
        ? "你是夏小集的智能回复助手。根据对话上下文生成三条自然、简短、语气不同的回复建议，不要替用户发送。"
        : "你是夏小集的AI助手。请使用简体中文，回答准确、友善、清晰；不确定时明确说明，不编造事实。";
  const messages = [
    { role: "system" as const, content: systemPrompt },
    ...(parsed.data.history ?? []).slice(-20),
    { role: "user" as const, content: parsed.data.prompt }
  ];
  const token = process.env.AGNES_API_KEY;
  if (!token) return reply.code(503).send({ error: "AI_NOT_CONFIGURED" });
  const model = process.env.AGNES_CHAT_MODEL ?? "agnes-3.0-flash";
  try {
    const response = await fetch((process.env.AGNES_BASE_URL ?? "https://apihub.agnes-ai.com").replace(/\/$/, "") + "/v1/chat/completions", {
      method: "POST",
      headers: { "Authorization": "Bearer " + token, "Content-Type": "application/json" },
      body: JSON.stringify({ model, messages, temperature: 0.7, max_tokens: 1800, stream: false }),
      signal: AbortSignal.timeout(45000)
    });
    const result = await response.json() as { choices?: Array<{ message?: { content?: string | Array<{ type?: string; text?: string }> } }>; error?: { message?: string } };
    if (!response.ok) {
      request.log.warn({ status: response.status, providerError: result.error?.message }, "Agnes chat API rejected request");
      return reply.code(502).send({ error: "AI_UPSTREAM_ERROR", message: "Agnes 对话服务暂时不可用，请检查模型权限或额度。" });
    }
    const rawAnswer = result.choices?.[0]?.message?.content;
    const answer = typeof rawAnswer === "string" ? rawAnswer : Array.isArray(rawAnswer) ? rawAnswer.map((part) => part.text ?? "").join("") : "";
    if (!answer) return reply.code(502).send({ error: "AI_EMPTY_RESPONSE" });
    return { answer, model };

  } catch (error) {
    request.log.warn({ error }, "AI generation failed");
    return reply.code(502).send({ error: "AI_REQUEST_FAILED", message: "AI 请求失败，请检查模型开通状态和可用额度。" });
  }
});
app.setErrorHandler((error, request, reply) => {
  if (reply.sent) return;
  const handledError: Error & { statusCode?: number } = error instanceof Error
    ? error as Error & { statusCode?: number }
    : new Error("Unknown server error");
  const statusCode = typeof handledError.statusCode === "number" &&
    handledError.statusCode >= 400 && handledError.statusCode < 600
    ? handledError.statusCode
    : 500;

  // Keep Fastify's rate-limit status and Retry-After headers intact. Converting
  // 429 to 500 makes clients retry incorrectly and hides the real condition.
  if (statusCode === 429) {
    request.log.warn({ requestId: request.id }, "Request rate limit exceeded");
    return reply.code(429).send({
      error: "RATE_LIMITED",
      message: "请求过于频繁，请稍后重试。"
    });
  }

  if (statusCode < 500) {
    request.log.warn({ requestId: request.id, statusCode }, "Request rejected");
    return reply.code(statusCode).send({
      error: "REQUEST_REJECTED",
      message: "请求无法处理，请检查请求后重试。"
    });
  }

  request.log.error(handledError);
  return reply.code(500).send({ error: "INTERNAL_ERROR", message: "服务器暂时无法处理请求。" });
});

const shutdown = async () => {
  await app.close();
  await prisma.$disconnect();
};
process.on("SIGINT", () => void shutdown().finally(() => process.exit(0)));
process.on("SIGTERM", () => void shutdown().finally(() => process.exit(0)));

try {
  await prisma.$connect();
  await restoreRtcCalls();
  await ensureCloudflareUsageTable();
  await pollCloudflareTurnUsage();
  // Log only a boolean readiness signal; never emit Firebase private-key material.
  const firebaseAdminStatus = inspectFirebaseServiceAccount();
  const androidFirebaseProjectId = process.env.FIREBASE_ANDROID_PROJECT_ID?.trim() || null;
  app.log.info(
    {
      firebaseAdminCredentialsConfigured: firebaseAdminStatus.account !== null,
      firebaseAdminCredentialsStatus: firebaseAdminStatus.status,
      androidFirebaseProjectConfigured: androidFirebaseProjectId !== null,
      firebaseProjectsMatch: firebaseAdminStatus.account && androidFirebaseProjectId
        ? firebaseAdminStatus.account.project_id === androidFirebaseProjectId
        : null
    },
    "Firebase Android/server project pairing status"
  );
  const usagePollTimer = setInterval(() => { void pollCloudflareTurnUsage(); }, 5 * 60 * 1000);
  usagePollTimer.unref?.();
  await app.listen({ port, host });
} catch (error) {
  app.log.error(error);
  await prisma.$disconnect();
  process.exit(1);
}
