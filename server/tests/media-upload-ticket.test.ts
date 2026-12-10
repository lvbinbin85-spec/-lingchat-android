import assert from "node:assert/strict";
import test from "node:test";
import { createMediaUploadTicket, verifyMediaUploadTicket } from "../src/media-upload-ticket.js";

const secret = "test-only-upload-ticket-secret-with-more-than-thirty-two-characters";
const base = {
  userId: "user-a",
  key: "users/user-a/8f0c-test-photo.jpg",
  contentType: "image/jpeg",
  size: 4096
};
const now = 1_800_000_000_000;

test("accepts a fresh ticket only for its account and exact object", () => {
  const ticket = createMediaUploadTicket(base, secret, now);
  const verified = verifyMediaUploadTicket(ticket, "user-a", secret, now + 1);
  assert.ok(verified);
  assert.equal(verified.userId, base.userId);
  assert.equal(verified.key, base.key);
  assert.equal(verified.contentType, base.contentType);
  assert.equal(verified.size, base.size);
});

test("rejects a ticket presented by a different account", () => {
  const ticket = createMediaUploadTicket(base, secret, now);
  assert.equal(verifyMediaUploadTicket(ticket, "user-b", secret, now + 1), null);
});

test("rejects a ticket with a modified signature or payload", () => {
  const ticket = createMediaUploadTicket(base, secret, now);
  const [payload, signature] = ticket.split(".");
  assert.ok(payload && signature);
  const first = signature[0] === "A" ? "B" : "A";
  const tampered = payload + "." + first + signature.slice(1);
  assert.equal(verifyMediaUploadTicket(tampered, "user-a", secret, now + 1), null);
});

test("rejects expired tickets", () => {
  const ticket = createMediaUploadTicket(base, secret, now);
  assert.equal(verifyMediaUploadTicket(ticket, "user-a", secret, now + 15 * 60 * 1000), null);
});

test("rejects paths outside the signed-in user's namespace and oversize files", () => {
  const foreignPath = createMediaUploadTicket({ ...base, key: "users/user-b/other.jpg" }, secret, now);
  const oversized = createMediaUploadTicket({ ...base, size: 100 * 1024 * 1024 + 1 }, secret, now);
  assert.equal(verifyMediaUploadTicket(foreignPath, "user-a", secret, now + 1), null);
  assert.equal(verifyMediaUploadTicket(oversized, "user-a", secret, now + 1), null);
});
