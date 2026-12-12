import assert from "node:assert/strict";
import test from "node:test";
import {
  ACCESS_TOKEN_TTL_SECONDS,
  REFRESH_SESSION_ABSOLUTE_TTL_MS,
  REFRESH_SESSION_TTL_MS,
  createRefreshToken,
  hashRefreshToken,
  nextRefreshExpiry
} from "../src/auth-session.js";

test("refresh tokens are high-entropy URL-safe opaque values", () => {
  const values = new Set(Array.from({ length: 1000 }, () => createRefreshToken()));
  assert.equal(values.size, 1000);
  for (const value of values) {
    assert.match(value, /^[A-Za-z0-9_-]{43}$/);
    assert.equal(Buffer.from(value, "base64url").length, 32);
  }
});

test("refresh token hashes are deterministic SHA-256 digests, not plaintext", () => {
  const token = createRefreshToken();
  const digest = hashRefreshToken(token);
  assert.equal(digest, hashRefreshToken(token));
  assert.match(digest, /^[a-f0-9]{64}$/);
  assert.notEqual(digest, token);
  assert.notEqual(digest, hashRefreshToken(createRefreshToken()));
});

test("refresh expiry slides for 90 days but never exceeds one year", () => {
  const now = new Date("2026-12-12T00:00:00.000Z");
  const oneYear = new Date(now.getTime() + REFRESH_SESSION_ABSOLUTE_TTL_MS);
  assert.equal(nextRefreshExpiry(now, oneYear).getTime(), now.getTime() + REFRESH_SESSION_TTL_MS);

  const nearAbsoluteExpiry = new Date(now.getTime() + 4 * 24 * 60 * 60 * 1000);
  assert.equal(nextRefreshExpiry(now, nearAbsoluteExpiry).getTime(), nearAbsoluteExpiry.getTime());
  assert.equal(ACCESS_TOKEN_TTL_SECONDS, 900);
});
