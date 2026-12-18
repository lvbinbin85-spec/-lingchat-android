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
import { createHash, createHmac, createSign, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { S3Client, PutObjectCommand, GetObjectCommand, HeadObjectCommand } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { AccessToken } from "livekit-server-sdk";
import { buildVideoSegmentPlan } from "./ai/video-project-planning.js";
import { S3VideoMediaStore } from "./ai/s3-video-media-store.js";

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
const app = Fastify({ logger: true, bodyLimit: 1024 * 1024 });
const connectedSockets = new Map<string, Set<{ send: (data: string) => void; readyState: number }>>();
const socketSessionIds = new WeakMap<object, string>();
type ActiveRtcCall = {
  callId: string;
  conversationId: string;
  callerId: string;
  callerName: string;
  calleeId: string;
  calleeName: string;
  mediaType: "AUDIO" | "VIDEO";
  roomName: string;
  status: "RINGING" | "ACCEPTED";
};
const activeRtcCalls = new Map<string, ActiveRtcCall>();
const rtcCallTimeouts = new Map<string, NodeJS.Timeout>();

function sendRealtimeEvent(userId: string, event: Record<string, unknown>) {
  const sockets = connectedSockets.get(userId);
  if (!sockets) return;
  const payload = JSON.stringify(event);
  for (const socket of sockets) {
    if (socket.readyState === 1) socket.send(payload);
  }
}

type FirebaseServiceAccount = {
  project_id: string;
  client_email: string;
  private_key: string;
};

let firebaseAccessTokenCache: { token: string; expiresAt: number } | null = null;

function readFirebaseServiceAccount(): FirebaseServiceAccount | null {
  const raw = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as Partial<FirebaseServiceAccount>;
    if (!value.project_id || !value.client_email || !value.private_key) return null;
    const expectedProjectId = process.env.FIREBASE_ANDROID_PROJECT_ID;
    if (expectedProjectId && expectedProjectId !== value.project_id) {
      app.log.error("Firebase service account project does not match FIREBASE_ANDROID_PROJECT_ID");
      return null;
    }
    return value as FirebaseServiceAccount;
  } catch {
    app.log.error("FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON");
    return null;
  }
}

function base64UrlJson(value: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(value)).toString("base64url");
}

async function getFirebaseAccessToken(account: FirebaseServiceAccount): Promise<string> {
  if (firebaseAccessTokenCache && firebaseAccessTokenCache.expiresAt > Date.now() + 60_000) {
    return firebaseAccessTokenCache.token;
  }
  const issuedAt = Math.floor(Date.now() / 1000);
  const unsigned = [
    base64UrlJson({ alg: "RS256", typ: "JWT" }),
    base64UrlJson({
      iss: account.client_email,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: "https://oauth2.googleapis.com/token",
      iat: issuedAt,
      exp: issuedAt + 3600
    })
  ].join(".");
  const signer = createSign("RSA-SHA256");
  signer.update(unsigned);
  signer.end();
  const assertion = unsigned + "." + signer.sign(account.private_key).toString("base64url");
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion
    }),
    signal: AbortSignal.timeout(10_000)
  });
  if (!response.ok) throw new Error(`FIREBASE_OAUTH_HTTP_${response.status}`);
  const result = await response.json() as { access_token?: string; expires_in?: number };
  if (!result.access_token) throw new Error("FIREBASE_OAUTH_TOKEN_MISSING");
  firebaseAccessTokenCache = {
    token: result.access_token,
    expiresAt: Date.now() + Math.max(60, result.expires_in ?? 3600) * 1000
  };
  return result.access_token;
}

async function sendFcmDataMessage(token: string, data: Record<string, string>): Promise<"sent" | "invalid" | "skipped"> {
  const account = readFirebaseServiceAccount();
  if (!account) return "skipped";
  try {
    const accessToken = await getFirebaseAccessToken(account);
    const response = await fetch(
      `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(account.project_id)}/messages:send`,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          message: {
            token,
            data,
            android: { priority: "HIGH", ttl: "60s" }
          }
        }),
        signal: AbortSignal.timeout(10_000)
      }
    );
    if (response.ok) return "sent";
    const body = await response.text();
    if (body.includes("UNREGISTERED") || body.includes("registration-token-not-registered")) return "invalid";
    app.log.warn({ status: response.status, response: body.slice(0, 500) }, "FCM message delivery failed");
    return "skipped";
  } catch (error) {
    app.log.warn({ error }, "FCM message delivery failed");
    return "skipped";
  }
}

async function sendPushToUser(userId: string, data: Record<string, string>) {
  if (!process.env.FIREBASE_SERVICE_ACCOUNT_JSON) return;
  const devices = await prisma.pushDevice.findMany({
    where: { userId, platform: "ANDROID" },
    select: { id: true, token: true }
  });
  if (devices.length === 0) return;
  const results = await Promise.all(devices.map(async (device) => ({
    id: device.id,
    result: await sendFcmDataMessage(device.token, data)
  })));
  const invalidIds = results.filter((item) => item.result === "invalid").map((item) => item.id);
  if (invalidIds.length > 0) {
    await prisma.pushDevice.deleteMany({ where: { id: { in: invalidIds } } });
  }
}

function liveKitIsConfigured() {
  return Boolean(process.env.LIVEKIT_URL && process.env.LIVEKIT_API_KEY && process.env.LIVEKIT_API_SECRET);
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

function clearRtcCall(callId: string) {
  const timeout = rtcCallTimeouts.get(callId);
  if (timeout) clearTimeout(timeout);
  rtcCallTimeouts.delete(callId);
  activeRtcCalls.delete(callId);
}

function notifyRtcCallEnded(call: ActiveRtcCall, reason: string) {
  for (const userId of [call.callerId, call.calleeId]) {
    sendRealtimeEvent(userId, { type: "call.ended", callId: call.callId, reason });
  }
}

await app.register(helmet);
await app.register(cors, {
  origin: (process.env.CORS_ORIGIN ?? "").split(",").filter(Boolean),
  credentials: true
});
await app.register(rateLimit, { max: 120, timeWindow: "1 minute" });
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
const pushDeviceSchema = z.object({
  token: z.string().trim().min(20).max(4096),
  platform: z.enum(["ANDROID"]).default("ANDROID"),
  deviceId: z.string().uuid().optional()
});
const AUTH_SESSION_TTL_MS = 365 * 24 * 60 * 60 * 1000;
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

function publicUser(user: { id: string; identifier: string; displayName: string; bio: string; avatarUrl: string | null; createdAt: Date }) {
  return {
    id: user.id,
    identifier: user.identifier,
    displayName: user.displayName,
    bio: user.bio,
    avatarUrl: user.avatarUrl,
    createdAt: user.createdAt
  };
}

function normalizeIdentifier(value: string): string {
  return value.trim().toLowerCase();
}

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
    const binding = await prisma.authSession.findUnique({
      where: { legacyJtiHash },
      select: { id: true, userId: true, deviceId: true, revokedAt: true }
    });
    if (binding) {
      if (binding.userId !== userId || binding.deviceId !== deviceId || binding.revokedAt) {
        throw new Error("LEGACY_SESSION_ALREADY_BOUND");
      }
      session = await prisma.authSession.update({
        where: { id: binding.id },
        data: { refreshTokenHash, expiresAt, lastUsedAt: now },
        select: { id: true }
      });
    } else {
      const existing = await prisma.authSession.findUnique({
        where: { userId_deviceId: { userId, deviceId } },
        select: { id: true }
      });
      if (existing) throw new Error("INSTALLATION_SESSION_ALREADY_EXISTS");
      session = await prisma.authSession.create({
        data: { userId, deviceId, refreshTokenHash, legacyJtiHash, expiresAt, lastUsedAt: now },
        select: { id: true }
      });
    }
  } else {
    session = await prisma.authSession.upsert({
      where: { userId_deviceId: { userId, deviceId } },
      create: { userId, deviceId, refreshTokenHash, expiresAt, lastUsedAt: now },
      update: {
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
    { sub: userId, sid: session.id, jti: randomUUID() },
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

async function authenticate(request: FastifyRequest, reply: FastifyReply): Promise<string | null> {
  const authorization = request.headers.authorization;
  if (!authorization?.startsWith("Bearer ")) {
    await reply.code(401).send({ error: "UNAUTHORIZED", message: "请先登录。" });
    return null;
  }
  try {
    const payload = await app.jwt.verify<{ sub: string; sid?: string }>(authorization.slice(7));
    if (!payload.sub) throw new Error("Missing subject");
    if (payload.sid) {
      const activeSession = await prisma.authSession.findFirst({
        where: { id: payload.sid, userId: payload.sub, revokedAt: null, expiresAt: { gt: new Date() } },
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
  const preview = message.type === "TEXT" ? message.content.slice(0, 160) : "给你发送了一条消息";
  await Promise.all(members
    .filter((entry) => entry.userId !== userId)
    .map((entry) => sendPushToUser(entry.userId, {
      type: "message.new",
      conversationId,
      senderName: message.sender.displayName,
      preview
    })));
  return message;
}

app.get("/healthz", async (_request, reply) => {
  try {
    await prisma.$queryRawUnsafe("SELECT 1");
    return { status: "ok", service: "xiaxiaoji-api", database: "connected" };
  } catch {
    return reply.code(503).send({ status: "error", service: "xiaxiaoji-api", database: "unavailable" });
  }
});

app.post("/v1/auth/register", {
  config: { rateLimit: { max: 5, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const parsed = registerSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.issues });
  const identifier = normalizeIdentifier(parsed.data.identifier);
  const passwordHash = await bcrypt.hash(parsed.data.password, 12);
  try {
    const user = await prisma.user.create({
      data: { identifier, displayName: parsed.data.displayName, passwordHash }
    });
    const authSession = await issueAuthSession(user.id, parsed.data.deviceId ?? randomUUID());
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
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", details: parsed.error.flatten() });
  const user = await prisma.user.findUnique({
    where: { identifier: normalizeIdentifier(parsed.data.identifier) }
  });
  if (!user || !(await bcrypt.compare(parsed.data.password, user.passwordHash))) {
    return reply.code(401).send({ error: "INVALID_CREDENTIALS", message: "账号或密码不正确。" });
  }
  const authSession = await issueAuthSession(user.id, parsed.data.deviceId ?? randomUUID());
  return { ...authSession, tokenType: "Bearer", user: publicUser(user) };
});

app.post("/v1/auth/session/upgrade", {
  config: { rateLimit: { max: 100, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = upgradeSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_DEVICE_ID" });
  const bearer = (request.headers.authorization ?? "").slice(7);
  try {
    const payload = await app.jwt.verify<{ sub: string; sid?: string; jti?: string }>(bearer);
    if (payload.sub !== userId || payload.sid) {
      return reply.code(401).send({ error: "LEGACY_SESSION_UPGRADE_NOT_ALLOWED" });
    }
    // Earlier 0.9.57 JWTs did not carry a jti. Hash the signed token itself
    // as a stable one-time legacy binding in that case.
    const legacyIdentifier = payload.jti ?? hashRefreshToken(bearer);
    const authSession = await issueAuthSession(userId, parsed.data.deviceId, hashRefreshToken(legacyIdentifier));
    const user = await prisma.user.findUnique({ where: { id: userId } });
    if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
    return { ...authSession, tokenType: "Bearer", user: publicUser(user) };
  } catch (error) {
    if (error instanceof Error && (error.message === "LEGACY_SESSION_ALREADY_BOUND" || error.message === "INSTALLATION_SESSION_ALREADY_EXISTS")) {
      return reply.code(401).send({ error: "LEGACY_SESSION_ALREADY_BOUND", message: "旧设备凭据已绑定，请重新验证账号。" });
    }
    if (error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2002") {
      return reply.code(409).send({ error: "LEGACY_SESSION_UPGRADE_RACE" });
    }
    return reply.code(401).send({ error: "INVALID_LEGACY_SESSION" });
  }
});

app.post("/v1/auth/refresh", {
  config: { rateLimit: { max: 200, timeWindow: "1 minute" } }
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
  if (!existing) return reply.code(401).send({ error: "REFRESH_SESSION_INVALID", message: "设备登录凭据已失效，请重新验证账号。" });
  const nextRefreshToken = randomBytes(48).toString("base64url");
  const nextExpiresAt = new Date(now.getTime() + AUTH_SESSION_TTL_MS);
  const rotated = await prisma.authSession.updateMany({
    where: { id: existing.id, deviceId: parsed.data.deviceId, refreshTokenHash: previousHash, revokedAt: null, expiresAt: { gt: now } },
    data: { refreshTokenHash: hashRefreshToken(nextRefreshToken), expiresAt: nextExpiresAt, lastUsedAt: now }
  });
  if (rotated.count !== 1) return reply.code(409).send({ error: "REFRESH_ALREADY_ROTATED", message: "设备登录状态已更新，请自动同步。" });
  const user = await prisma.user.findUnique({ where: { id: existing.userId } });
  if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  const accessToken = app.jwt.sign({ sub: user.id, sid: existing.id, jti: randomUUID() }, { expiresIn: "30d" });
  return { accessToken, refreshToken: nextRefreshToken, sessionId: existing.id, deviceId: parsed.data.deviceId, refreshExpiresAt: nextExpiresAt.toISOString(), tokenType: "Bearer", user: publicUser(user) };
});

app.post("/v1/auth/logout", async (request, reply) => {
  const parsed = logoutSessionSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_LOGOUT_REQUEST" });
  const session = await prisma.authSession.findFirst({
    where: { id: parsed.data.sessionId, deviceId: parsed.data.deviceId, refreshTokenHash: hashRefreshToken(parsed.data.refreshToken), revokedAt: null },
    select: { id: true, userId: true, deviceId: true }
  });
  if (session) {
    await prisma.$transaction([
      prisma.authSession.update({ where: { id: session.id }, data: { revokedAt: new Date() } }),
      prisma.pushDevice.deleteMany({ where: { userId: session.userId, deviceId: session.deviceId, ...(parsed.data.fcmToken ? { token: parsed.data.fcmToken } : {}) } })
    ]);
    const sockets = connectedSockets.get(session.userId);
    for (const activeSocket of sockets ?? []) {
      if (socketSessionIds.get(activeSocket as object) === session.id) {
        (activeSocket as unknown as { close?: (code?: number, reason?: string) => void }).close?.(1008, "This installation signed out");
      }
    }
  }
  return reply.code(204).send();
});

app.post("/v1/push/devices", { config: { rateLimit: { max: 200, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = pushDeviceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE" });
  let claims: { sub: string; sid?: string };
  try {
    claims = await app.jwt.verify<{ sub: string; sid?: string }>((request.headers.authorization ?? "").slice(7));
  } catch {
    return reply.code(401).send({ error: "INVALID_DEVICE_SESSION" });
  }
  if (claims.sub !== userId) return reply.code(401).send({ error: "INVALID_DEVICE_SESSION" });
  if (claims.sid) {
    // Older installed clients authenticate with the new session JWT but do not
    // send deviceId in their FCM registration payload. Resolve it from the
    // authenticated session so existing installations keep receiving pushes.
    const owner = await prisma.authSession.findFirst({
      where: { id: claims.sid, userId, revokedAt: null, expiresAt: { gt: new Date() } },
      select: { id: true, deviceId: true }
    });
    if (!owner) return reply.code(403).send({ error: "DEVICE_SESSION_MISMATCH" });
    if (parsed.data.deviceId && parsed.data.deviceId !== owner.deviceId) {
      return reply.code(403).send({ error: "DEVICE_SESSION_MISMATCH" });
    }
    const boundDeviceId = owner.deviceId;
    try {
      await prisma.$transaction(async (tx) => {
        const existingToken = await tx.pushDevice.findUnique({ where: { token: parsed.data.token }, select: { userId: true, deviceId: true } });
        if (existingToken?.deviceId && existingToken.deviceId !== boundDeviceId) throw new Error("PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION");
        await tx.pushDevice.deleteMany({ where: { deviceId: boundDeviceId, token: { not: parsed.data.token } } });
        await tx.pushDevice.upsert({
          where: { token: parsed.data.token },
          create: { userId, deviceId: boundDeviceId, token: parsed.data.token, platform: parsed.data.platform },
          update: { userId, deviceId: boundDeviceId, platform: parsed.data.platform, lastSeenAt: new Date() }
        });
      }, { isolationLevel: Prisma.TransactionIsolationLevel.Serializable });
    } catch (error) {
      if (error instanceof Error && error.message === "PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION") return reply.code(409).send({ error: "PUSH_TOKEN_BOUND_TO_OTHER_INSTALLATION" });
      if (error instanceof Prisma.PrismaClientKnownRequestError && (error.code === "P2002" || error.code === "P2034")) return reply.code(409).send({ error: "PUSH_DEVICE_REGISTRATION_CONFLICT" });
      throw error;
    }
  } else {
    if (parsed.data.deviceId) return reply.code(401).send({ error: "DEVICE_SESSION_REQUIRED" });
    await prisma.pushDevice.upsert({
      where: { token: parsed.data.token },
      create: { userId, token: parsed.data.token, platform: parsed.data.platform },
      update: { userId, platform: parsed.data.platform, lastSeenAt: new Date() }
    });
  }
  return reply.code(204).send();
});

app.get("/v1/push/devices/status", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  return { deviceCount: await prisma.pushDevice.count({ where: { userId } }) };
});

app.post("/v1/push/devices/verify", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = pushDeviceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE" });
  const [device, deviceCount] = await Promise.all([
    prisma.pushDevice.findUnique({ where: { token: parsed.data.token }, select: { userId: true, lastSeenAt: true } }),
    prisma.pushDevice.count({ where: { userId } })
  ]);
  const currentDeviceRegistered = device?.userId === userId;
  return { currentDeviceRegistered, deviceCount, lastSeenAt: currentDeviceRegistered ? device?.lastSeenAt?.toISOString() ?? null : null };
});

app.delete("/v1/push/devices", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({ token: z.string().trim().min(20).max(4096) }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_PUSH_DEVICE" });
  await prisma.pushDevice.deleteMany({ where: { userId, token: parsed.data.token } });
  return reply.code(204).send();
});

app.get("/v1/me", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const user = await prisma.user.findUnique({ where: { id: userId } });
  if (!user) return reply.code(404).send({ error: "USER_NOT_FOUND" });
  return { user: publicUser(user) };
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
  const query = z.string().trim().min(2).max(64).safeParse((request.query as { q?: string }).q ?? "");
  if (!query.success) return reply.code(400).send({ error: "INVALID_QUERY", message: "搜索内容至少需要 2 个字符。" });
  const users = await prisma.user.findMany({
    where: {
      id: { not: userId },
      OR: [
        { identifier: { contains: query.data, mode: "insensitive" } },
        { displayName: { contains: query.data, mode: "insensitive" } }
      ]
    },
    take: 20,
    orderBy: { displayName: "asc" },
    select: { id: true, identifier: true, displayName: true, avatarUrl: true, createdAt: true }
  });
  return { users };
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
  try {
    const friendRequest = await prisma.friendRequest.create({
      data: { senderId: userId, receiverId: receiver.id },
      include: { sender: { select: { id: true, displayName: true, identifier: true, avatarUrl: true } } }
    });
    return reply.code(201).send({ request: friendRequest });
  } catch (error) {
    if (error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2002") {
      return reply.code(409).send({ error: "REQUEST_EXISTS", message: "好友申请已发送或已存在。" });
    }
    throw error;
  }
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
  const friendRequest = await prisma.friendRequest.findFirst({
    where: { id: requestId, receiverId: userId, status: "PENDING" }
  });
  if (!friendRequest) return reply.code(404).send({ error: "REQUEST_NOT_FOUND" });
  const updated = await prisma.friendRequest.update({
    where: { id: requestId },
    data: { status: "ACCEPTED" },
    include: { sender: { select: { id: true, displayName: true } } }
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
  return {
    friends: edges.map((edge) => {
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
  const conversation = await prisma.conversation.create({
    data: {
      title: parsed.data.title,
      isGroup: participantIds.length > 2,
      members: { create: participantIds.map((memberId) => ({ userId: memberId, role: memberId === userId ? "ADMIN" : "MEMBER" })) }
    },
    include: {
      members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } }
    }
  });
  return reply.code(201).send({ conversation });
});

app.get("/v1/conversations", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversations = await prisma.conversation.findMany({
    where: { members: { some: { userId } } },
    include: {
      members: { include: { user: { select: { id: true, displayName: true, avatarUrl: true } } } },
      messages: { orderBy: { createdAt: "desc" }, take: 1 }
    },
    orderBy: { updatedAt: "desc" },
    take: 100
  });
  const withUnreadCounts = await Promise.all(conversations.map(async (conversation) => {
    const currentMember = conversation.members.find((member) => member.userId === userId);
    const readBoundary = currentMember?.lastReadAt ?? currentMember?.joinedAt;
    const unreadCount = await prisma.message.count({
      where: {
        conversationId: conversation.id,
        senderId: { not: userId },
        ...(readBoundary ? { createdAt: { gte: readBoundary } } : {})
      }
    });
    return { ...conversation, unreadCount };
  }));
  return { conversations: withUnreadCounts };
});

app.delete("/v1/conversations/:conversationId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const conversationId = (request.params as { conversationId: string }).conversationId;

  const result = await prisma.$transaction(async (tx) => {
    const currentMember = await tx.conversationMember.findUnique({
      where: { conversationId_userId: { conversationId, userId } },
      include: { conversation: true }
    });
    if (!currentMember) return { error: "CONVERSATION_NOT_FOUND" as const };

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

    await tx.conversationMember.delete({ where: { id: currentMember.id } });
    if (remainingMembers.length === 0) {
      await tx.conversation.delete({ where: { id: conversationId } });
    }
    return {
      success: true as const,
      deletedForMe: true as const,
      conversationDeleted: remainingMembers.length === 0
    };
  });

  if ("error" in result) return reply.code(404).send({ error: result.error });
  return result;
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
      ...(query.before ? { createdAt: { lt: new Date(query.before) } } : {})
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
  const messages = await prisma.message.findMany({
    where: {
      content: { contains: query.data, mode: "insensitive" },
      recalledAt: null,
      conversation: { members: { some: { userId } } }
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
    data: { lastReadAt: readAt }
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
    type: z.enum(["TEXT", "IMAGE", "VOICE", "FILE"]).default("TEXT")
  }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const member = await prisma.conversationMember.findUnique({ where: { conversationId_userId: { conversationId, userId } } });
  if (!member) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  if (await isBlockedDirectMessage(userId, conversationId)) return reply.code(403).send({ error: "DIRECT_MESSAGE_BLOCKED", message: "你或对方已屏蔽此联系人，无法发送消息。" });
  const message = await prisma.message.create({
    data: { conversationId, senderId: userId, content: parsed.data.content, type: parsed.data.type },
    include: { sender: { select: { id: true, displayName: true } } }
  });
  await prisma.conversation.update({ where: { id: conversationId }, data: { updatedAt: new Date() } });
  const members = await prisma.conversationMember.findMany({ where: { conversationId }, select: { userId: true } });
  const event = JSON.stringify({ type: "message.created", message });
  for (const entry of members) {
    const sockets = connectedSockets.get(entry.userId);
    if (!sockets) continue;
    for (const socket of sockets) if (socket.readyState === 1) socket.send(event);
  }
  const preview = message.type === "TEXT" ? message.content.slice(0, 160) : "给你发送了一条消息";
  await Promise.all(members
    .filter((entry) => entry.userId !== userId)
    .map((entry) => sendPushToUser(entry.userId, {
      type: "message.new",
      conversationId,
      senderName: message.sender.displayName,
      preview
    })));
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
    .filter((call) => call.calleeId === userId && call.status === "RINGING")
    .map((call) => ({
      callId: call.callId,
      conversationId: call.conversationId,
      callerId: call.callerId,
      callerName: call.callerName,
      mediaType: call.mediaType,
      status: call.status
    }));
  return { calls };
});

app.post("/v1/calls", { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  if (!liveKitIsConfigured()) {
    return reply.code(503).send({
      error: "RTC_NOT_CONFIGURED",
      message: "实时通话服务尚未完成 LiveKit 服务端配置，请管理员配置 LIVEKIT_URL、LIVEKIT_API_KEY 和 LIVEKIT_API_SECRET。"
    });
  }
  const parsed = startRtcCallSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_CALL", message: "通话参数无效。" });
  const conversation = await prisma.conversation.findUnique({
    where: { id: parsed.data.conversationId },
    include: { members: { include: { user: { select: { id: true, displayName: true } } } } }
  });
  if (!conversation || conversation.isGroup || conversation.members.length !== 2) {
    return reply.code(400).send({ error: "DIRECT_CALL_ONLY", message: "当前仅支持好友一对一通话。" });
  }
  const caller = conversation.members.find((member) => member.userId === userId);
  const callee = conversation.members.find((member) => member.userId !== userId);
  if (!caller || !callee) return reply.code(403).send({ error: "NOT_A_MEMBER" });
  if (await isBlockedDirectMessage(userId, conversation.id)) {
    return reply.code(403).send({ error: "CALL_BLOCKED", message: "你或对方已屏蔽此联系人，无法发起通话。" });
  }
  const alreadyCalling = [...activeRtcCalls.values()].some((call) =>
    call.status === "RINGING" || call.status === "ACCEPTED"
      ? [call.callerId, call.calleeId].includes(userId) || [call.callerId, call.calleeId].includes(callee.userId)
      : false
  );
  if (alreadyCalling) return reply.code(409).send({ error: "CALL_BUSY", message: "你或好友正在另一通电话中。" });

  const call: ActiveRtcCall = {
    callId: crypto.randomUUID(),
    conversationId: conversation.id,
    callerId: userId,
    callerName: caller.user.displayName,
    calleeId: callee.userId,
    calleeName: callee.user.displayName,
    mediaType: parsed.data.mediaType,
    roomName: "xiaxiaoji-" + crypto.randomUUID(),
    status: "RINGING"
  };
  try {
    const token = await createLiveKitParticipantToken(call, caller.userId, caller.user.displayName);
    activeRtcCalls.set(call.callId, call);
    const timeout = setTimeout(() => {
      const current = activeRtcCalls.get(call.callId);
      if (current?.status === "RINGING") {
        notifyRtcCallEnded(current, "no_answer");
        clearRtcCall(call.callId);
      }
    }, 45000);
    timeout.unref?.();
    rtcCallTimeouts.set(call.callId, timeout);
    sendRealtimeEvent(callee.userId, {
      type: "call.invite",
      callId: call.callId,
      conversationId: call.conversationId,
      callerId: call.callerId,
      callerName: call.callerName,
      mediaType: call.mediaType
    });
    await sendPushToUser(callee.userId, {
      type: "call.invite",
      callId: call.callId,
      conversationId: call.conversationId
    });
    return reply.code(201).send({
      callId: call.callId,
      roomUrl: process.env.LIVEKIT_URL,
      token,
      mediaType: call.mediaType,
      status: call.status
    });
  } catch (error) {
    request.log.error({ error }, "LiveKit caller token creation failed");
    clearRtcCall(call.callId);
    return reply.code(503).send({ error: "RTC_TOKEN_FAILED", message: "通话连接凭据生成失败，请稍后重试。" });
  }
});

app.post("/v1/calls/:callId/accept", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  if (!liveKitIsConfigured()) return reply.code(503).send({ error: "RTC_NOT_CONFIGURED" });
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return reply.code(404).send({ error: "CALL_NOT_FOUND", message: "通话邀请已过期。" });
  if (call.calleeId !== userId) return reply.code(403).send({ error: "NOT_CALL_RECIPIENT" });
  if (call.status !== "RINGING") return reply.code(409).send({ error: "CALL_NOT_RINGING" });
  try {
    const token = await createLiveKitParticipantToken(call, userId, call.calleeName);
    call.status = "ACCEPTED";
    const timeout = rtcCallTimeouts.get(callId);
    if (timeout) clearTimeout(timeout);
    rtcCallTimeouts.delete(callId);
    sendRealtimeEvent(call.callerId, { type: "call.accepted", callId });
    return {
      callId,
      roomUrl: process.env.LIVEKIT_URL,
      token,
      mediaType: call.mediaType,
      status: call.status
    };
  } catch (error) {
    request.log.error({ error, callId }, "LiveKit callee token creation failed");
    return reply.code(503).send({ error: "RTC_TOKEN_FAILED", message: "接听连接凭据生成失败，请稍后重试。" });
  }
});

app.post("/v1/calls/:callId/reject", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return { ok: true };
  if (call.calleeId !== userId) return reply.code(403).send({ error: "NOT_CALL_RECIPIENT" });
  sendRealtimeEvent(call.callerId, { type: "call.rejected", callId });
  clearRtcCall(callId);
  return { ok: true };
});

app.post("/v1/calls/:callId/end", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const callId = (request.params as { callId: string }).callId;
  const call = activeRtcCalls.get(callId);
  if (!call) return { ok: true };
  if (call.callerId !== userId && call.calleeId !== userId) {
    return reply.code(403).send({ error: "NOT_CALL_PARTICIPANT" });
  }
  notifyRtcCallEnded(call, "hangup");
  clearRtcCall(callId);
  return { ok: true };
});

app.get("/v1/realtime", { websocket: true }, async (socket, request) => {
  const authorization = request.headers.authorization;
  if (!authorization?.startsWith("Bearer ")) {
    socket.close(1008, "Authentication required");
    return;
  }

  try {
    const payload = await app.jwt.verify<{ sub: string; sid?: string }>(authorization.slice(7));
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
    if (payload.sid) socketSessionIds.set(socket as object, payload.sid);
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
    select: { id: true, identifier: true, displayName: true, bio: true, avatarUrl: true, createdAt: true }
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


/**
 * Unified novel catalog. Only books whose source AND per-book license are
 * explicitly active are visible or readable. Provider-specific identifiers
 * never leak into the Android UI as separate platform sections.
 */
app.get("/v1/novels/sources", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const sources = await prisma.novelSource.findMany({
    where: { enabled: true, licenseStatus: "ACTIVE", books: { some: { isVisible: true, licenseStatus: "ACTIVE" } } },
    orderBy: { displayName: "asc" },
    select: {
      slug: true,
      displayName: true,
      kind: true,
      attributionText: true,
      _count: { select: { books: { where: { isVisible: true, licenseStatus: "ACTIVE" } } } }
    }
  });
  return { sources };
});

app.get("/v1/novels", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = request.query as { q?: string; category?: string; page?: string; pageSize?: string };
  const q = (query.q ?? "").trim().slice(0, 80);
  const category = (query.category ?? "").trim().slice(0, 40);
  const page = Math.min(10000, Math.max(1, Number.parseInt(query.page ?? "1", 10) || 1));
  const pageSize = Math.min(50, Math.max(1, Number.parseInt(query.pageSize ?? "20", 10) || 20));
  const where = {
    isVisible: true,
    licenseStatus: "ACTIVE" as const,
    source: { enabled: true, licenseStatus: "ACTIVE" as const },
    ...(q ? { OR: [
      { title: { contains: q, mode: "insensitive" as const } },
      { author: { contains: q, mode: "insensitive" as const } },
      { description: { contains: q, mode: "insensitive" as const } },
      { tags: { has: q } }
    ] } : {}),
    ...(category ? { categories: { has: category } } : {})
  };
  const [total, books] = await prisma.$transaction([
    prisma.novelBook.count({ where }),
    prisma.novelBook.findMany({
      where,
      orderBy: [{ updatedAt: "desc" }, { title: "asc" }],
      skip: (page - 1) * pageSize,
      take: pageSize,
      select: {
        id: true, title: true, author: true, description: true, coverUrl: true,
        language: true, categories: true, tags: true, totalChapters: true,
        attributionText: true, source: { select: { slug: true, displayName: true, kind: true } }
      }
    })
  ]);
  return { books, page, pageSize, total, hasMore: page * pageSize < total };
});

app.get("/v1/novels/shelf", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const shelf = await prisma.novelShelfItem.findMany({
    where: {
      userId,
      book: {
        isVisible: true,
        licenseStatus: "ACTIVE",
        source: { enabled: true, licenseStatus: "ACTIVE" }
      }
    },
    orderBy: { updatedAt: "desc" },
    include: {
      book: {
        select: {
          id: true, title: true, author: true, coverUrl: true, totalChapters: true,
          source: { select: { slug: true, displayName: true } },
          readingProgress: { where: { userId }, take: 1, select: { chapterId: true, progressPercent: true, lastReadAt: true } }
        }
      }
    }
  });
  return { shelf };
});

app.post("/v1/novels/shelf", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({ bookId: z.string().cuid() }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const book = await prisma.novelBook.findFirst({
    where: {
      id: parsed.data.bookId, isVisible: true, licenseStatus: "ACTIVE",
      source: { enabled: true, licenseStatus: "ACTIVE" }
    },
    select: { id: true }
  });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_AVAILABLE" });
  const shelfItem = await prisma.novelShelfItem.upsert({
    where: { userId_bookId: { userId, bookId: book.id } },
    create: { userId, bookId: book.id },
    update: { updatedAt: new Date() }
  });
  return reply.code(201).send({ shelfItem });
});

app.delete("/v1/novels/shelf/:bookId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const bookId = (request.params as { bookId: string }).bookId;
  const result = await prisma.novelShelfItem.deleteMany({ where: { userId, bookId } });
  if (result.count === 0) return reply.code(404).send({ error: "NOVEL_SHELF_ITEM_NOT_FOUND" });
  return { success: true };
});

app.get("/v1/novels/progress", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const bookId = (request.query as { bookId?: string }).bookId;
  if (bookId) {
    const progress = await prisma.novelReadingProgress.findUnique({
      where: { userId_bookId: { userId, bookId } }
    });
    return { progress };
  }
  const progress = await prisma.novelReadingProgress.findMany({
    where: {
      userId,
      book: {
        isVisible: true, licenseStatus: "ACTIVE",
        source: { enabled: true, licenseStatus: "ACTIVE" }
      }
    },
    orderBy: { lastReadAt: "desc" },
    take: 100,
    include: {
      book: { select: { id: true, title: true, author: true, coverUrl: true } }
    }
  });
  return { progress };
});

app.put("/v1/novels/progress", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = z.object({
    bookId: z.string().cuid(),
    chapterId: z.string().cuid().nullable().optional(),
    progressPercent: z.number().min(0).max(100).default(0),
    scrollOffset: z.number().int().min(0).max(100000000).default(0)
  }).safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT" });
  const book = await prisma.novelBook.findFirst({
    where: {
      id: parsed.data.bookId, isVisible: true, licenseStatus: "ACTIVE",
      source: { enabled: true, licenseStatus: "ACTIVE" }
    },
    select: { id: true }
  });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_AVAILABLE" });
  if (parsed.data.chapterId) {
    const chapter = await prisma.novelChapter.findFirst({
      where: { id: parsed.data.chapterId, bookId: book.id },
      select: { id: true }
    });
    if (!chapter) return reply.code(400).send({ error: "CHAPTER_NOT_IN_BOOK" });
  }
  const progress = await prisma.novelReadingProgress.upsert({
    where: { userId_bookId: { userId, bookId: book.id } },
    create: {
      userId, bookId: book.id, chapterId: parsed.data.chapterId ?? null,
      progressPercent: parsed.data.progressPercent,
      scrollOffset: parsed.data.scrollOffset,
      lastReadAt: new Date()
    },
    update: {
      chapterId: parsed.data.chapterId ?? null,
      progressPercent: parsed.data.progressPercent,
      scrollOffset: parsed.data.scrollOffset,
      lastReadAt: new Date()
    }
  });
  return { progress };
});

app.get("/v1/novels/:bookId/chapters", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const bookId = (request.params as { bookId: string }).bookId;
  const book = await prisma.novelBook.findFirst({
    where: {
      id: bookId, isVisible: true, licenseStatus: "ACTIVE",
      source: { enabled: true, licenseStatus: "ACTIVE" }
    },
    select: { id: true }
  });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_AVAILABLE" });
  const chapters = await prisma.novelChapter.findMany({
    where: { bookId },
    orderBy: { chapterNumber: "asc" },
    select: { id: true, chapterNumber: true, title: true, isFree: true }
  });
  return { chapters };
});

app.get("/v1/novels/chapters/:chapterId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const chapterId = (request.params as { chapterId: string }).chapterId;
  const chapter = await prisma.novelChapter.findFirst({
    where: {
      id: chapterId,
      book: {
        isVisible: true,
        licenseStatus: "ACTIVE",
        source: { enabled: true, licenseStatus: "ACTIVE" }
      }
    },
    include: {
      book: {
        select: {
          id: true, title: true, author: true, attributionText: true,
          source: { select: { slug: true, displayName: true, attributionText: true } }
        }
      }
    }
  });
  if (!chapter) return reply.code(404).send({ error: "CHAPTER_NOT_AVAILABLE" });
  // Paid/entitlement-gated chapters stay closed until an approved entitlement
  // provider is configured for the current user. Never infer access from a
  // personal subscription or a provider login session.
  if (!chapter.isFree) {
    return reply.code(403).send({ error: "CHAPTER_ACCESS_REQUIRED", message: "该章节需要单独验证阅读权益。" });
  }
  return {
    chapter: {
      id: chapter.id, bookId: chapter.bookId, chapterNumber: chapter.chapterNumber,
      title: chapter.title,
      content: chapter.content,
      isFree: chapter.isFree,
      sourceUrl: chapter.sourceUrl,
      licenseReference: chapter.licenseReference,
      attributionText: chapter.attributionText
    },
    book: chapter.book
  };
});

app.get("/v1/novels/:bookId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const bookId = (request.params as { bookId: string }).bookId;
  const book = await prisma.novelBook.findFirst({
    where: {
      id: bookId, isVisible: true, licenseStatus: "ACTIVE",
      source: { enabled: true, licenseStatus: "ACTIVE" }
    },
    select: {
      id: true, title: true, author: true, description: true, coverUrl: true,
      language: true, categories: true, tags: true, totalChapters: true,
      attributionText: true, source: { select: { slug: true, displayName: true, kind: true } }
    }
  });
  if (!book) return reply.code(404).send({ error: "NOVEL_NOT_AVAILABLE" });
  const progress = await prisma.novelReadingProgress.findUnique({
    where: { userId_bookId: { userId, bookId } },
    select: { chapterId: true, progressPercent: true, scrollOffset: true, lastReadAt: true }
  });
  const inShelf = await prisma.novelShelfItem.findUnique({
    where: { userId_bookId: { userId, bookId } }, select: { id: true }
  });
  return { book, progress, inShelf: Boolean(inShelf) };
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
  contentType: z.enum(["image/jpeg", "image/png", "image/webp", "image/gif", "audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg", "application/pdf", "text/plain"]),
  size: z.number().int().positive().max(20 * 1024 * 1024)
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
    credentials: { accessKeyId, secretAccessKey }
  });
}

app.post("/v1/media/upload-url", { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = mediaUploadSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_MEDIA", message: "文件类型不支持或文件超过 20MB。" });
  const client = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!client || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "文件存储尚未配置。" });
  const safeName = parsed.data.fileName.replace(/[^a-zA-Z0-9._-]/g, "_").slice(-100);
  const key = "users/" + userId + "/" + crypto.randomUUID() + "-" + safeName;
  const command = new PutObjectCommand({ Bucket: bucket, Key: key, ContentType: parsed.data.contentType, ContentLength: parsed.data.size });
  const uploadUrl = await getSignedUrl(client, command, { expiresIn: 300 });
  return { uploadUrl, key, contentType: parsed.data.contentType, expiresIn: 300 };
});

app.get("/v1/media/download", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const query = z.string().min(1).max(500).safeParse((request.query as { key?: string }).key ?? "");
  if (!query.success) return reply.code(404).send({ error: "MEDIA_NOT_FOUND" });
  const keyOwnerId = query.data.split("/")[1];
  const message = await prisma.message.findFirst({
    where: {
      content: { contains: query.data },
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
    pushNotifications: false,
    voiceVideoCalls: false,
    smsOtp: false
  } };
});
const videoProjectCreateSchema = z.object({
  title: z.string().trim().min(1).max(120),
  prompt: z.string().trim().min(3).max(8000),
  targetDuration: z.union([z.literal(5), z.literal(10), z.literal(15), z.literal(30), z.literal(60), z.literal(120)]),
  aspectRatio: z.enum(["16:9", "9:16", "1:1"]).default("16:9"),
  style: z.string().trim().max(500).default("")
});
const videoReferenceSchema = z.object({
  name: z.string().trim().min(1).max(100),
  description: z.string().trim().min(1).max(4000)
});

app.post("/v1/ai/video/projects", { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const parsed = videoProjectCreateSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", message: parsed.error.issues[0]?.message ?? "视频项目参数不正确。" });
  const segments = buildVideoSegmentPlan(parsed.data.prompt, parsed.data.targetDuration);
  const project = await prisma.videoProject.create({
    data: {
      userId,
      title: parsed.data.title,
      prompt: parsed.data.prompt,
      targetDuration: parsed.data.targetDuration,
      aspectRatio: parsed.data.aspectRatio,
      style: parsed.data.style,
      segments: { create: segments }
    },
    include: { segments: { orderBy: { sequence: "asc" } } }
  });
  return reply.code(201).send({ project });
});

app.get("/v1/ai/video/projects", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projects = await prisma.videoProject.findMany({
    where: { userId },
    orderBy: { updatedAt: "desc" },
    take: 50,
    include: { _count: { select: { segments: true, characters: true, scenes: true } } }
  });
  return { projects };
});


app.post("/v1/ai/video/projects/:projectId/queue", { config: { rateLimit: { max: 5, timeWindow: "1 minute" } } }, async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const project = await prisma.videoProject.findFirst({
    where: { id: projectId, userId },
    include: {
      characters: { select: { id: true, imageObjectKey: true } },
      scenes: { select: { id: true, imageObjectKey: true } },
      segments: { select: { id: true, status: true } }
    }
  });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  if (project.status === "QUEUED" || project.status === "PROCESSING") {
    return reply.code(409).send({ error: "VIDEO_PROJECT_ALREADY_QUEUED", status: project.status });
  }
  if (project.segments.length === 0) return reply.code(409).send({ error: "VIDEO_PROJECT_HAS_NO_SEGMENTS" });
  const missingCharacters = project.characters.filter((item) => !item.imageObjectKey).length;
  const missingScenes = project.scenes.filter((item) => !item.imageObjectKey).length;
  if (missingCharacters || missingScenes) {
    return reply.code(409).send({
      error: "VIDEO_REFERENCES_INCOMPLETE",
      message: "请先完成已添加人物和场景的参考图上传，或删除尚未完成的参考资料。",
      missingCharacters,
      missingScenes
    });
  }
  const queued = await prisma.$transaction(async (tx) => {
    const changed = await tx.videoSegment.updateMany({
      where: { projectId, status: { in: ["PLANNED", "FAILED"] } },
      data: { status: "QUEUED", failureMessage: null, providerTaskId: null, attemptCount: 0, lockedAt: null, leaseExpiresAt: null, leaseToken: null, nextAttemptAt: new Date() }
    });
    if (changed.count === 0) return 0;
    await tx.videoProject.update({ where: { id: projectId }, data: { status: "QUEUED" } });
    return changed.count;
  });
  if (queued === 0) return reply.code(409).send({ error: "VIDEO_PROJECT_NOT_QUEUEABLE" });
  return reply.code(202).send({
    projectId,
    status: "QUEUED",
    queuedSegments: queued,
    message: "分段任务已写入数据库队列；后台生成工作进程尚未启用，因此当前不会调用视频模型。"
  });
});


const videoSegmentResultSchema = z.discriminatedUnion("status", [
  z.object({
    status: z.literal("COMPLETED"),
    videoObjectKey: z.string().trim().min(1).max(500),
    lastFrameObjectKey: z.string().trim().min(1).max(500)
  }),
  z.object({
    status: z.literal("FAILED"),
    failureMessage: z.string().trim().min(1).max(1000)
  })
]);

app.post("/internal/ai/video/segments/:segmentId/result", async (request, reply) => {
  const expected = process.env.VIDEO_WORKER_TOKEN ?? "";
  const supplied = request.headers["x-video-worker-token"];
  if (expected.length < 32 || typeof supplied !== "string" || supplied.length !== expected.length) {
    return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });
  }
  const expectedDigest = createHmac("sha256", expected).update("xiaxiaoji-video-worker").digest();
  const suppliedDigest = createHmac("sha256", supplied).update("xiaxiaoji-video-worker").digest();
  if (!timingSafeEqual(expectedDigest, suppliedDigest)) return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });

  const parsed = videoSegmentResultSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_SEGMENT_RESULT" });
  const segmentId = (request.params as { segmentId: string }).segmentId;
  const segment = await prisma.videoSegment.findUnique({
    where: { id: segmentId },
    include: { project: { select: { id: true, userId: true } } }
  });
  if (!segment) return reply.code(404).send({ error: "VIDEO_SEGMENT_NOT_FOUND" });
  const suppliedLeaseToken = request.headers["x-video-segment-lease-token"];
  if (typeof suppliedLeaseToken !== "string" || !segment.leaseToken) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  const storedLeaseDigest = createHash("sha256").update(segment.leaseToken).digest();
  const suppliedLeaseDigest = createHash("sha256").update(suppliedLeaseToken).digest();
  if (!timingSafeEqual(storedLeaseDigest, suppliedLeaseDigest)) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  if (segment.status !== "PROCESSING") return reply.code(409).send({ error: "VIDEO_SEGMENT_NOT_PROCESSING" });

  if (parsed.data.status === "COMPLETED") {
    const prefix = "users/" + segment.project.userId + "/video-projects/" + segment.projectId + "/segments/" + segment.sequence + "/";
    if (!parsed.data.videoObjectKey.startsWith(prefix) || !parsed.data.lastFrameObjectKey.startsWith(prefix) ||
        parsed.data.videoObjectKey.includes("..") || parsed.data.lastFrameObjectKey.includes("..")) {
      return reply.code(400).send({ error: "INVALID_SEGMENT_OUTPUT_KEY" });
    }
    const storage = getStorageClient();
    const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
    if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
    try {
      const [video, frame] = await Promise.all([
        storage.send(new HeadObjectCommand({ Bucket: bucket, Key: parsed.data.videoObjectKey })),
        storage.send(new HeadObjectCommand({ Bucket: bucket, Key: parsed.data.lastFrameObjectKey }))
      ]);
      if (video.ContentType !== "video/mp4" || !frame.ContentType || !["image/jpeg", "image/png", "image/webp"].includes(frame.ContentType)) {
        return reply.code(400).send({ error: "INVALID_SEGMENT_OUTPUT_TYPE" });
      }
    } catch {
      return reply.code(400).send({ error: "SEGMENT_OUTPUT_NOT_UPLOADED" });
    }
    const completedUpdate = await prisma.videoSegment.updateMany({
      where: { id: segmentId, status: "PROCESSING", leaseToken: suppliedLeaseToken },
      data: {
        status: "COMPLETED",
        videoObjectKey: parsed.data.videoObjectKey,
        lastFrameObjectKey: parsed.data.lastFrameObjectKey,
        failureMessage: null,
        lockedAt: null,
        leaseExpiresAt: null,
        nextAttemptAt: null,
        leaseToken: null
      }
    });
    if (completedUpdate.count !== 1) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
    const remaining = await prisma.videoSegment.count({
      where: { projectId: segment.projectId, status: { not: "COMPLETED" } }
    });
    await prisma.videoProject.update({
      where: { id: segment.projectId },
      data: { status: remaining === 0 ? "ASSEMBLING" : "PROCESSING" }
    });
    let projectStatus = remaining === 0 ? "ASSEMBLING" : "PROCESSING";
    if (remaining === 0) {
      try {
        const assembled = await assembleVideoProject(segment.projectId, segment.project.userId);
        projectStatus = assembled.status;
      } catch (error) {
        request.log.error({ errorName: error instanceof Error ? error.name : "UnknownError" }, "Video project assembly failed");
        projectStatus = "ASSEMBLY_FAILED";
      }
    }
    return { segmentId, status: "COMPLETED", remainingSegments: remaining, projectStatus };
  }

  const willRetry = segment.attemptCount < 3;
  const retryAt = willRetry ? new Date(Date.now() + segment.attemptCount * 30 * 1000) : null;
  const failedUpdate = await prisma.videoSegment.updateMany({
    where: { id: segmentId, status: "PROCESSING", leaseToken: suppliedLeaseToken },
    data: {
      status: willRetry ? "QUEUED" : "FAILED",
      failureMessage: parsed.data.failureMessage.slice(0, 1000),
      lockedAt: null,
      leaseExpiresAt: null,
      nextAttemptAt: retryAt,
      leaseToken: null
    }
  });
  if (failedUpdate.count !== 1) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  await prisma.videoProject.update({
    where: { id: segment.projectId },
    data: { status: willRetry ? "QUEUED" : "FAILED" }
  });
  return { segmentId, status: willRetry ? "QUEUED" : "FAILED", willRetry, nextAttemptAt: retryAt };
});

app.post("/internal/ai/video/segments/:segmentId/heartbeat", async (request, reply) => {
  const expected = process.env.VIDEO_WORKER_TOKEN ?? "";
  const supplied = request.headers["x-video-worker-token"];
  if (expected.length < 32 || typeof supplied !== "string" || supplied.length !== expected.length) {
    return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });
  }
  const expectedDigest = createHmac("sha256", expected).update("xiaxiaoji-video-worker").digest();
  const suppliedDigest = createHmac("sha256", supplied).update("xiaxiaoji-video-worker").digest();
  if (!timingSafeEqual(expectedDigest, suppliedDigest)) return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });
  const segmentId = (request.params as { segmentId: string }).segmentId;
  const leaseToken = request.headers["x-video-segment-lease-token"];
  if (typeof leaseToken !== "string" || leaseToken.length < 32) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  const segment = await prisma.videoSegment.findUnique({ where: { id: segmentId }, select: { status: true, leaseToken: true } });
  if (!segment || segment.status !== "PROCESSING" || !segment.leaseToken) return reply.code(409).send({ error: "VIDEO_SEGMENT_NOT_PROCESSING" });
  const storedLeaseDigest = createHash("sha256").update(segment.leaseToken).digest();
  const suppliedLeaseDigest = createHash("sha256").update(leaseToken).digest();
  if (!timingSafeEqual(storedLeaseDigest, suppliedLeaseDigest)) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  const extended = await prisma.videoSegment.updateMany({ where: { id: segmentId, status: "PROCESSING", leaseToken }, data: { lockedAt: new Date(), leaseExpiresAt: new Date(Date.now() + 15 * 60 * 1000) } });
  if (extended.count !== 1) return reply.code(409).send({ error: "VIDEO_SEGMENT_LEASE_MISMATCH" });
  return { segmentId, leaseExtended: true };
});

app.post("/internal/ai/video/segments/claim", async (request, reply) => {
  const expected = process.env.VIDEO_WORKER_TOKEN ?? "";
  const supplied = request.headers["x-video-worker-token"];
  if (expected.length < 32 || typeof supplied !== "string" || supplied.length !== expected.length) {
    return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });
  }
  const expectedDigest = createHmac("sha256", expected).update("xiaxiaoji-video-worker").digest();
  const suppliedDigest = createHmac("sha256", supplied).update("xiaxiaoji-video-worker").digest();
  if (!timingSafeEqual(expectedDigest, suppliedDigest)) return reply.code(401).send({ error: "WORKER_UNAUTHORIZED" });

  const claimed = await prisma.$transaction(async (tx) => {
    const expired = await tx.$queryRaw<Array<{ projectId: string }>>`
      UPDATE "VideoSegment"
      SET "status" = 'FAILED', "failureMessage" = '后台工作进程租约超时，已达到最大尝试次数', "lockedAt" = NULL, "leaseExpiresAt" = NULL, "leaseToken" = NULL
      WHERE "status" = 'PROCESSING' AND "leaseExpiresAt" <= NOW() AND "attemptCount" >= 3
      RETURNING "projectId"
    `;
    const expiredProjectIds = [...new Set(expired.map((item) => item.projectId))];
    if (expiredProjectIds.length) {
      await tx.videoProject.updateMany({ where: { id: { in: expiredProjectIds } }, data: { status: "FAILED" } });
    }
    const rows = await tx.$queryRaw<Array<{ id: string; projectId: string; previousLastFrameObjectKey: string | null }>>`
      SELECT
        segment."id",
        segment."projectId",
        (
          SELECT prior."lastFrameObjectKey"
          FROM "VideoSegment" AS prior
          WHERE prior."projectId" = segment."projectId"
            AND prior."sequence" < segment."sequence"
          ORDER BY prior."sequence" DESC
          LIMIT 1
        ) AS "previousLastFrameObjectKey"
      FROM "VideoSegment" AS segment
      INNER JOIN "VideoProject" AS project ON project."id" = segment."projectId"
      WHERE (
          (segment."status" = 'QUEUED' AND (segment."nextAttemptAt" IS NULL OR segment."nextAttemptAt" <= NOW()) AND segment."attemptCount" < 3)
          OR (segment."status" = 'PROCESSING' AND segment."leaseExpiresAt" IS NOT NULL AND segment."leaseExpiresAt" <= NOW() AND segment."attemptCount" < 3)
        )
        AND NOT EXISTS (
          SELECT 1
          FROM "VideoSegment" AS earlier
          WHERE earlier."projectId" = segment."projectId"
            AND earlier."sequence" < segment."sequence"
            AND earlier."status" <> 'COMPLETED'
        )
      ORDER BY segment."createdAt" ASC, segment."sequence" ASC
      LIMIT 1
      FOR UPDATE OF segment SKIP LOCKED
    `;
    const row = rows[0];
    if (!row) return null;
    const updated = await tx.videoSegment.update({
      where: { id: row.id },
      data: { status: "PROCESSING", failureMessage: null, firstFrameObjectKey: row.previousLastFrameObjectKey, attemptCount: { increment: 1 }, lockedAt: new Date(), leaseExpiresAt: new Date(Date.now() + 15 * 60 * 1000), leaseToken: crypto.randomUUID(), nextAttemptAt: null },
      include: {
        project: {
          include: {
            characters: { select: { id: true, name: true, description: true, imageObjectKey: true } },
            scenes: { select: { id: true, name: true, description: true, imageObjectKey: true } },
            segments: { where: { sequence: { lt: 999999 } }, orderBy: { sequence: "asc" }, select: { id: true, sequence: true, status: true, lastFrameObjectKey: true } }
          }
        }
      }
    });
    await tx.videoProject.update({ where: { id: row.projectId }, data: { status: "PROCESSING" } });
    return updated;
  });
  return claimed ? { segment: claimed } : { segment: null };
});

async function assembleVideoProject(projectId: string, userId: string): Promise<{ status: string; videoObjectKey?: string }> {
  const project = await prisma.videoProject.findFirst({
    where: { id: projectId, userId },
    include: { segments: { orderBy: { sequence: "asc" }, select: { sequence: true, status: true, videoObjectKey: true } } }
  });
  if (!project) throw new Error("VIDEO_PROJECT_NOT_FOUND");
  if (project.segments.length === 0 || project.segments.some(segment => segment.status !== "COMPLETED" || !segment.videoObjectKey)) {
    throw new Error("VIDEO_PROJECT_SEGMENTS_INCOMPLETE");
  }
  const lock = await prisma.videoProject.updateMany({
    where: { id: projectId, userId, status: "ASSEMBLING" },
    data: { status: "MERGING" }
  });
  if (lock.count !== 1) return { status: project.status };
  try {
    const store = new S3VideoMediaStore();
    const videoObjectKey = await store.mergeProjectSegments({
      userId,
      projectId,
      segmentObjectKeys: project.segments.map(segment => segment.videoObjectKey as string)
    });
    await prisma.videoProject.update({ where: { id: projectId }, data: { status: "COMPLETED" } });
    return { status: "COMPLETED", videoObjectKey };
  } catch (error) {
    await prisma.videoProject.update({ where: { id: projectId }, data: { status: "ASSEMBLY_FAILED" } });
    throw error;
  }
}

app.post("/v1/ai/video/projects/:projectId/assemble", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true, status: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  if (project.status !== "ASSEMBLY_FAILED") return reply.code(409).send({ error: "VIDEO_PROJECT_NOT_RETRYABLE", status: project.status });
  await prisma.videoProject.update({ where: { id: projectId }, data: { status: "ASSEMBLING" } });
  try {
    const result = await assembleVideoProject(projectId, userId);
    return { projectId, ...result };
  } catch (error) {
    request.log.error({ errorName: error instanceof Error ? error.name : "UnknownError" }, "Video project assembly retry failed");
    return reply.code(503).send({ error: "VIDEO_PROJECT_ASSEMBLY_FAILED", message: "视频片段已生成，但合并暂时失败，请稍后重试。" });
  }
});

app.get("/v1/ai/video/projects/:projectId/video-url", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true, status: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  if (project.status !== "COMPLETED") return reply.code(409).send({ error: "VIDEO_PROJECT_NOT_READY", status: project.status });
  const key = "users/" + userId + "/video-projects/" + projectId + "/final.mp4";
  const url = await new S3VideoMediaStore().createReadUrl(key, userId, projectId, 300);
  return { url, expiresIn: 300, contentType: "video/mp4" };
});

app.get("/v1/ai/video/projects/:projectId", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const project = await prisma.videoProject.findFirst({
    where: { id: projectId, userId },
    include: {
      characters: { orderBy: { createdAt: "asc" } },
      scenes: { orderBy: { createdAt: "asc" } },
      segments: { orderBy: { sequence: "asc" } }
    }
  });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  return { project };
});

app.post("/v1/ai/video/projects/:projectId/characters", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const parsed = videoReferenceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", message: "人物参考资料不正确。" });
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  const character = await prisma.videoCharacterReference.create({ data: { projectId, ...parsed.data } });
  return reply.code(201).send({ character });
});

app.post("/v1/ai/video/projects/:projectId/scenes", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const projectId = (request.params as { projectId: string }).projectId;
  const parsed = videoReferenceSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_INPUT", message: "场景参考资料不正确。" });
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  const scene = await prisma.videoSceneReference.create({ data: { projectId, ...parsed.data } });
  return reply.code(201).send({ scene });
});


const videoReferenceImageSchema = z.object({
  contentType: z.enum(["image/jpeg", "image/png", "image/webp"]),
  size: z.number().int().positive().max(10 * 1024 * 1024)
});
const videoReferenceImageAttachSchema = z.object({
  objectKey: z.string().trim().min(1).max(500)
});

async function createVideoReferenceImageUpload(
  kind: "characters" | "scenes",
  userId: string,
  projectId: string,
  referenceId: string,
  request: FastifyRequest,
  reply: FastifyReply
) {
  const parsed = videoReferenceImageSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_REFERENCE_IMAGE", message: "参考图仅支持 JPG、PNG、WebP，且不能超过 10MB。" });
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  const reference = kind === "characters"
    ? await prisma.videoCharacterReference.findFirst({ where: { id: referenceId, projectId }, select: { id: true } })
    : await prisma.videoSceneReference.findFirst({ where: { id: referenceId, projectId }, select: { id: true } });
  if (!reference) return reply.code(404).send({ error: "VIDEO_REFERENCE_NOT_FOUND" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED", message: "参考图存储尚未配置。" });
  const extension = parsed.data.contentType === "image/jpeg" ? "jpg" : parsed.data.contentType === "image/png" ? "png" : "webp";
  const key = "users/" + userId + "/video-projects/" + projectId + "/references/" + kind + "/" + referenceId + "/" + crypto.randomUUID() + "." + extension;
  const uploadUrl = await getSignedUrl(storage, new PutObjectCommand({
    Bucket: bucket, Key: key, ContentType: parsed.data.contentType, ContentLength: parsed.data.size
  }), { expiresIn: 300 });
  return { uploadUrl, objectKey: key, contentType: parsed.data.contentType, expiresIn: 300 };
}

async function attachVideoReferenceImage(
  kind: "characters" | "scenes",
  userId: string,
  projectId: string,
  referenceId: string,
  request: FastifyRequest,
  reply: FastifyReply
) {
  const parsed = videoReferenceImageAttachSchema.safeParse(request.body);
  if (!parsed.success) return reply.code(400).send({ error: "INVALID_REFERENCE_IMAGE", message: "参考图文件标识不正确。" });
  const project = await prisma.videoProject.findFirst({ where: { id: projectId, userId }, select: { id: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  const prefix = "users/" + userId + "/video-projects/" + projectId + "/references/" + kind + "/" + referenceId + "/";
  if (!parsed.data.objectKey.startsWith(prefix) || parsed.data.objectKey.includes("..")) {
    return reply.code(400).send({ error: "INVALID_REFERENCE_IMAGE_KEY" });
  }
  const reference = kind === "characters"
    ? await prisma.videoCharacterReference.findFirst({ where: { id: referenceId, projectId }, select: { id: true } })
    : await prisma.videoSceneReference.findFirst({ where: { id: referenceId, projectId }, select: { id: true } });
  if (!reference) return reply.code(404).send({ error: "VIDEO_REFERENCE_NOT_FOUND" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
  try {
    const object = await storage.send(new HeadObjectCommand({ Bucket: bucket, Key: parsed.data.objectKey }));
    if (!object.ContentType || !["image/jpeg", "image/png", "image/webp"].includes(object.ContentType) ||
        object.ContentLength == null || object.ContentLength < 1 || object.ContentLength > 10 * 1024 * 1024) {
      return reply.code(400).send({ error: "INVALID_REFERENCE_IMAGE_OBJECT", message: "上传文件类型或大小不符合要求。" });
    }
    const updated = kind === "characters"
      ? await prisma.videoCharacterReference.update({ where: { id: referenceId }, data: { imageObjectKey: parsed.data.objectKey } })
      : await prisma.videoSceneReference.update({ where: { id: referenceId }, data: { imageObjectKey: parsed.data.objectKey } });
    return { reference: updated };
  } catch (error) {
    request.log.warn({ errorName: error instanceof Error ? error.name : "UnknownError" }, "Video reference image verification failed");
    return reply.code(400).send({ error: "REFERENCE_IMAGE_NOT_UPLOADED", message: "尚未检测到上传完成的参考图，请重新上传。" });
  }
}


app.get("/v1/ai/video/projects/:projectId/references/:kind/:referenceId/image-url", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { projectId: string; kind: string; referenceId: string };
  if (params.kind !== "characters" && params.kind !== "scenes") return reply.code(404).send({ error: "VIDEO_REFERENCE_NOT_FOUND" });
  const project = await prisma.videoProject.findFirst({ where: { id: params.projectId, userId }, select: { id: true } });
  if (!project) return reply.code(404).send({ error: "VIDEO_PROJECT_NOT_FOUND" });
  const reference = params.kind === "characters"
    ? await prisma.videoCharacterReference.findFirst({ where: { id: params.referenceId, projectId: params.projectId }, select: { imageObjectKey: true } })
    : await prisma.videoSceneReference.findFirst({ where: { id: params.referenceId, projectId: params.projectId }, select: { imageObjectKey: true } });
  if (!reference?.imageObjectKey) return reply.code(404).send({ error: "VIDEO_REFERENCE_IMAGE_NOT_FOUND" });
  const storage = getStorageClient();
  const bucket = process.env.XIA_XIAOJI_STORAGE_BUCKET;
  if (!storage || !bucket) return reply.code(503).send({ error: "STORAGE_NOT_CONFIGURED" });
  const keyPrefix = "users/" + userId + "/video-projects/" + params.projectId + "/references/" + params.kind + "/" + params.referenceId + "/";
  if (!reference.imageObjectKey.startsWith(keyPrefix) || reference.imageObjectKey.includes("..")) {
    return reply.code(404).send({ error: "VIDEO_REFERENCE_IMAGE_NOT_FOUND" });
  }
  const url = await getSignedUrl(storage, new GetObjectCommand({ Bucket: bucket, Key: reference.imageObjectKey }), { expiresIn: 300 });
  return { url, expiresIn: 300 };
});

app.post("/v1/ai/video/projects/:projectId/characters/:referenceId/image-upload-url", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { projectId: string; referenceId: string };
  return createVideoReferenceImageUpload("characters", userId, params.projectId, params.referenceId, request, reply);
});
app.post("/v1/ai/video/projects/:projectId/characters/:referenceId/image", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { projectId: string; referenceId: string };
  return attachVideoReferenceImage("characters", userId, params.projectId, params.referenceId, request, reply);
});
app.post("/v1/ai/video/projects/:projectId/scenes/:referenceId/image-upload-url", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { projectId: string; referenceId: string };
  return createVideoReferenceImageUpload("scenes", userId, params.projectId, params.referenceId, request, reply);
});
app.post("/v1/ai/video/projects/:projectId/scenes/:referenceId/image", async (request, reply) => {
  const userId = await authenticate(request, reply);
  if (!userId) return;
  const params = request.params as { projectId: string; referenceId: string };
  return attachVideoReferenceImage("scenes", userId, params.projectId, params.referenceId, request, reply);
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
  request.log.error(error);
  if (!reply.sent) reply.code(500).send({ error: "INTERNAL_ERROR", message: "服务器暂时无法处理请求。" });
});

const shutdown = async () => {
  await app.close();
  await prisma.$disconnect();
};
process.on("SIGINT", () => void shutdown().finally(() => process.exit(0)));
process.on("SIGTERM", () => void shutdown().finally(() => process.exit(0)));

try {
  await prisma.$connect();
  await app.listen({ port, host });
} catch (error) {
  app.log.error(error);
  await prisma.$disconnect();
  process.exit(1);
}
