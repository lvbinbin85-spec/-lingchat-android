import { createHmac, randomUUID, timingSafeEqual } from "node:crypto";

export const MEDIA_UPLOAD_MAX_BYTES = 100 * 1024 * 1024;
const MEDIA_UPLOAD_TICKET_TTL_MS = 15 * 60 * 1000;

export type MediaUploadTicketPayload = {
  v: 1;
  userId: string;
  key: string;
  contentType: string;
  size: number;
  expiresAt: number;
  nonce: string;
};

export function createMediaUploadTicket(
  input: { userId: string; key: string; contentType: string; size: number },
  secret: string,
  now = Date.now()
): string {
  const payload: MediaUploadTicketPayload = {
    v: 1,
    ...input,
    expiresAt: now + MEDIA_UPLOAD_TICKET_TTL_MS,
    nonce: randomUUID()
  };
  const encoded = Buffer.from(JSON.stringify(payload), "utf8").toString("base64url");
  const signature = createHmac("sha256", secret).update(encoded).digest("base64url");
  return encoded + "." + signature;
}

export function verifyMediaUploadTicket(
  ticket: string,
  expectedUserId: string,
  secret: string,
  now = Date.now()
): MediaUploadTicketPayload | null {
  if (!secret || typeof ticket !== "string" || ticket.length > 4096) return null;
  const parts = ticket.split(".");
  if (parts.length !== 2) return null;
  const encoded = parts[0] ?? "";
  const suppliedSignature = parts[1] ?? "";
  if (!/^[A-Za-z0-9_-]+$/.test(encoded) || !/^[A-Za-z0-9_-]+$/.test(suppliedSignature)) return null;

  const expectedSignature = createHmac("sha256", secret).update(encoded).digest("base64url");
  const expectedBytes = Buffer.from(expectedSignature, "utf8");
  const suppliedBytes = Buffer.from(suppliedSignature, "utf8");
  if (expectedBytes.length !== suppliedBytes.length || !timingSafeEqual(expectedBytes, suppliedBytes)) return null;

  let parsed: unknown;
  try {
    parsed = JSON.parse(Buffer.from(encoded, "base64url").toString("utf8"));
  } catch {
    return null;
  }
  if (!parsed || typeof parsed !== "object") return null;
  const value = parsed as Partial<MediaUploadTicketPayload>;
  if (value.v !== 1 || value.userId !== expectedUserId) return null;
  if (typeof value.key !== "string" ||
      !value.key.startsWith("users/" + expectedUserId + "/") ||
      value.key.includes("..") ||
      value.key.includes("\\\\")) return null;
  if (typeof value.contentType !== "string" || value.contentType.length < 3 || value.contentType.length > 100) return null;
  if (typeof value.size !== "number" || !Number.isSafeInteger(value.size) ||
      value.size <= 0 || value.size > MEDIA_UPLOAD_MAX_BYTES) return null;
  if (typeof value.expiresAt !== "number" || !Number.isSafeInteger(value.expiresAt) ||
      value.expiresAt <= now || value.expiresAt > now + MEDIA_UPLOAD_TICKET_TTL_MS + 60_000) return null;
  if (typeof value.nonce !== "string" || value.nonce.length < 16 || value.nonce.length > 100) return null;

  return value as MediaUploadTicketPayload;
}
