import { createHash, randomBytes } from "node:crypto";

export const ACCESS_TOKEN_TTL = "15m";
export const ACCESS_TOKEN_TTL_SECONDS = 15 * 60;
export const REFRESH_SESSION_TTL_MS = 90 * 24 * 60 * 60 * 1000;
export const REFRESH_SESSION_ABSOLUTE_TTL_MS = 365 * 24 * 60 * 60 * 1000;

/** A 256-bit opaque token. Only its SHA-256 digest is persisted by the API. */
export function createRefreshToken(): string {
  return randomBytes(32).toString("base64url");
}

export function hashRefreshToken(token: string): string {
  return createHash("sha256").update(token, "utf8").digest("hex");
}

/** Sliding 90-day expiry, capped by the session's one-year absolute lifetime. */
export function nextRefreshExpiry(now: Date, absoluteExpiresAt: Date): Date {
  return new Date(Math.min(now.getTime() + REFRESH_SESSION_TTL_MS, absoluteExpiresAt.getTime()));
}
