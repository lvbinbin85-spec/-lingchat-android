import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { Client } from "pg";

const apiBase = process.env.XIA_XIAOJI_TEST_API ?? "http://127.0.0.1:8080";

async function request(path, { token, method = "GET", body } = {}) {
  const response = await fetch(apiBase + path, {
    method,
    headers: {
      ...(token ? { authorization: "Bearer " + token } : {}),
      ...(body === undefined ? {} : { "content-type": "application/json" })
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) })
  });
  const text = await response.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch {}
  return { status: response.status, body: parsed, text };
}

async function expectOk(path, options = {}) {
  const result = await request(path, options);
  assert.ok(result.status >= 200 && result.status < 300,
    options.method + " " + path + " expected success, got HTTP " + result.status + ": " + result.text.slice(0, 300));
  return result;
}

async function expectUnauthorized(path, options = {}) {
  const result = await request(path, options);
  assert.equal(result.status, 401,
    options.method + " " + path + " expected HTTP 401, got " + result.status + ": " + result.text.slice(0, 300));
  return result;
}

async function register(label, refreshSessions = true) {
  const credentials = {
    identifier: "auth-ci-" + label + "-" + randomUUID() + "@example.test",
    displayName: "会话验证" + label,
    password: "auth-ci-password-123"
  };
  const result = await expectOk("/v1/auth/register", {
    method: "POST",
    body: { ...credentials, refreshSessions, deviceName: "CI " + label }
  });
  assert.ok(result.body?.accessToken, "register must return access token");
  return { ...credentials, ...result.body };
}

async function login(account, label) {
  const result = await expectOk("/v1/auth/login", {
    method: "POST",
    body: {
      identifier: account.identifier,
      password: account.password,
      refreshSessions: true,
      deviceName: "CI " + label
    }
  });
  assert.ok(result.body?.refreshToken, "refresh-session login must return refresh token");
  return result.body;
}

async function registerPushDevice(session, label) {
  const tokenValue = "ci-auth-device-" + label + "-" + randomUUID().replaceAll("-", "") + "-token";
  const result = await request("/v1/push/devices", {
    token: session.accessToken,
    method: "POST",
    body: { token: tokenValue, platform: "ANDROID" }
  });
  assert.equal(result.status, 204, "push device must register against its auth session");
  return tokenValue;
}

async function assertCanAccess(session, label) {
  const result = await expectOk("/v1/me", { token: session.accessToken });
  assert.ok(result.body?.user?.id, label + " must remain authenticated");
  return result.body.user.id;
}

async function assertCannotAccess(session, label) {
  await expectUnauthorized("/v1/me", { token: session.accessToken });
  process.stdout.write("  revoked as expected: " + label + "\n");
}

async function validateRefreshRotationAndSingleLogout() {
  const account = await register("rotation");
  const sessionA = account;
  const sessionB = await login(account, "second installation");
  const sessionC = await login(account, "third installation");
  assert.equal(sessionA.user.id, sessionB.user.id, "multiple installations must resolve to one account");
  assert.notEqual(sessionA.sessionId, sessionB.sessionId, "each installation must receive a distinct auth session");
  assert.notEqual(sessionB.sessionId, sessionC.sessionId, "additional installations must also receive distinct sessions");

  const deviceA = await registerPushDevice(sessionA, "rotation-a");
  const deviceB = await registerPushDevice(sessionB, "rotation-b");
  const deviceC = await registerPushDevice(sessionC, "rotation-c");
  const listed = await expectOk("/v1/auth/sessions", { token: sessionA.accessToken });
  assert.equal(listed.body?.sessions?.length, 3, "account must list every active installation session");

  const rotated = await expectOk("/v1/auth/refresh", {
    method: "POST",
    body: { refreshToken: sessionA.refreshToken }
  });
  assert.ok(rotated.body?.refreshToken && rotated.body.refreshToken !== sessionA.refreshToken,
    "refresh must rotate the opaque token");
  assert.equal(rotated.body.sessionId, sessionA.sessionId, "refresh must keep the same per-installation session id");
  const rotatedSessionA = { ...sessionA, ...rotated.body };
  await assertCanAccess(rotatedSessionA, "rotated installation A");

  const db = new Client({ connectionString: process.env.DATABASE_URL });
  await db.connect();
  try {
    const stored = await db.query(
      'SELECT "tokenHash", "generation", "consumedAt" FROM "AuthRefreshToken" WHERE "sessionId" = $1 ORDER BY "generation" ASC',
      [sessionA.sessionId]
    );
    assert.equal(stored.rowCount, 2, "rotation must retain both token generations for replay detection");
    assert.equal(stored.rows[0].tokenHash, createHash("sha256").update(sessionA.refreshToken).digest("hex"),
      "server must persist only the SHA-256 hash of the prior refresh token");
    assert.ok(stored.rows[0].consumedAt, "prior refresh token must be marked consumed");
    assert.equal(stored.rows[1].tokenHash, createHash("sha256").update(rotated.body.refreshToken).digest("hex"),
      "new refresh token must be stored as a SHA-256 hash");
  } finally {
    await db.end();
  }

  const replay = await expectUnauthorized("/v1/auth/refresh", {
    method: "POST",
    body: { refreshToken: sessionA.refreshToken }
  });
  assert.equal(replay.body?.error, "REFRESH_TOKEN_REUSE", "reusing a consumed refresh token must be detected");
  await assertCannotAccess(rotatedSessionA, "installation A after refresh-token replay");
  await assertCanAccess(sessionB, "unrelated installation B after A replay");

  const remainingDevices = await expectOk("/v1/push/devices/status", { token: sessionB.accessToken });
  assert.equal(remainingDevices.body?.deviceCount, 2, "replay revocation must remove only installation A push token");
  const deviceBCheck = await expectOk("/v1/push/devices/verify", {
    token: sessionB.accessToken,
    method: "POST",
    body: { token: deviceB, platform: "ANDROID" }
  });
  assert.equal(deviceBCheck.body?.currentDeviceRegistered, true, "installation B push registration must survive A revocation");
  const deviceCCheck = await expectOk("/v1/push/devices/verify", {
    token: sessionC.accessToken,
    method: "POST",
    body: { token: deviceC, platform: "ANDROID" }
  });
  assert.equal(deviceCCheck.body?.currentDeviceRegistered, true, "installation C must be independently registered");

  const logout = await expectOk("/v1/auth/logout", {
    method: "POST",
    body: { refreshToken: sessionB.refreshToken, pushToken: deviceB }
  });
  assert.equal(logout.body?.success, true, "single-session logout should succeed");
  await assertCannotAccess(sessionB, "installation B after single-device logout");
  await assertCanAccess(sessionC, "unrelated installation C after B logout");
  const afterSingleLogout = await expectOk("/v1/push/devices/status", { token: sessionC.accessToken });
  assert.equal(afterSingleLogout.body?.deviceCount, 1, "single-device logout must preserve other installation registrations");
  const cleanup = await expectOk("/v1/auth/logout", {
    method: "POST",
    body: { refreshToken: sessionC.refreshToken, pushToken: deviceC }
  });
  assert.equal(cleanup.body?.success, true, "remaining installation cleanup must succeed");
  process.stdout.write("PASS: per-installation sessions, refresh rotation, replay detection, and isolated logout.\n");
}

async function validateAccountWideLogout() {
  const account = await register("logout-all");
  const sessionA = account;
  const sessionB = await login(account, "logout-all second installation");
  const deviceA = await registerPushDevice(sessionA, "logout-all-a");
  const deviceB = await registerPushDevice(sessionB, "logout-all-b");
  assert.ok(deviceA && deviceB);

  const result = await expectOk("/v1/auth/logout-all", {
    token: sessionA.accessToken,
    method: "POST",
    body: {}
  });
  assert.equal(result.body?.success, true, "logout-all must succeed");
  assert.equal(result.body?.revokedSessions, 2, "logout-all must revoke every installation session");
  await assertCannotAccess(sessionA, "installation A after account-wide logout");
  await assertCannotAccess(sessionB, "installation B after account-wide logout");

  const fresh = await login(account, "post-logout-all verification");
  const status = await expectOk("/v1/push/devices/status", { token: fresh.accessToken });
  assert.equal(status.body?.deviceCount, 0, "account-wide logout must clear all account push registrations");
  process.stdout.write("PASS: account-wide logout revokes all sessions and push registrations.\n");
}

async function validateLegacySessionUpgrade() {
  const account = await register("legacy-upgrade", false);
  assert.equal(account.refreshToken, undefined, "legacy registration must remain compatible without refresh-session opt-in");
  const upgraded = await expectOk("/v1/auth/session/upgrade", {
    token: account.accessToken,
    method: "POST",
    body: { deviceName: "CI legacy upgraded installation" }
  });
  assert.ok(upgraded.body?.refreshToken && upgraded.body?.sessionId,
    "legacy upgrade must issue a refresh session");
  await assertCanAccess(account, "legacy access token during compatibility window");
  const refreshed = await expectOk("/v1/auth/refresh", {
    method: "POST",
    body: { refreshToken: upgraded.body.refreshToken }
  });
  assert.ok(refreshed.body?.accessToken && refreshed.body?.refreshToken,
    "upgraded legacy session must refresh successfully");
  process.stdout.write("PASS: legacy clients can upgrade without immediate forced logout.\n");
}

async function validateRemoteDeviceRevocation() {
  const account = await register("remote-revoke");
  const sessionA = account;
  const sessionB = await login(account, "remote revoke second installation");
  const deviceA = await registerPushDevice(sessionA, "remote-revoke-a");
  const deviceB = await registerPushDevice(sessionB, "remote-revoke-b");

  const revoked = await expectOk("/v1/auth/sessions/" + sessionB.sessionId, {
    token: sessionA.accessToken,
    method: "DELETE"
  });
  assert.equal(revoked.body?.success, true, "remote session revocation must succeed");
  assert.equal(revoked.body?.revoked, true, "the selected active session must be revoked");
  await assertCanAccess(sessionA, "unselected installation after remote revocation");
  await assertCannotAccess(sessionB, "selected installation after remote revocation");

  const status = await expectOk("/v1/push/devices/status", { token: sessionA.accessToken });
  assert.equal(status.body?.deviceCount, 1, "remote revocation must remove only the selected device token");
  const survivor = await expectOk("/v1/push/devices/verify", {
    token: sessionA.accessToken,
    method: "POST",
    body: { token: deviceA, platform: "ANDROID" }
  });
  assert.equal(survivor.body?.currentDeviceRegistered, true, "unselected device token must survive remote revocation");
  const removed = await expectOk("/v1/push/devices/verify", {
    token: sessionA.accessToken,
    method: "POST",
    body: { token: deviceB, platform: "ANDROID" }
  });
  assert.equal(removed.body?.currentDeviceRegistered, false, "revoked device token must no longer be registered");
  process.stdout.write("PASS: remote single-device revocation preserves every other installation.\\n");
}

async function validateAbsoluteExpiryAndSessionListing() {
  const account = await register("absolute-expiry");
  assert.ok(process.env.DATABASE_URL, "DATABASE_URL is required for expiry integration test");
  const client = new Client({ connectionString: process.env.DATABASE_URL });
  await client.connect();
  try {
    const result = await client.query(
      'UPDATE "AuthSession" SET "absoluteExpiresAt" = NOW() - INTERVAL \'1 second\' WHERE "id" = $1',
      [account.sessionId]
    );
    assert.equal(result.rowCount, 1, "test must expire exactly one auth session");
  } finally {
    await client.end();
  }

  await assertCannotAccess(account, "session after absolute expiry");
  // The expired bearer is intentionally invalid; use a separate new installation
  // for listing the account's currently active sessions.
  const fresh = await login(account, "absolute-expiry listing observer");
  const listed = await expectOk("/v1/auth/sessions", { token: fresh.accessToken });
  assert.ok(Array.isArray(listed.body?.sessions), "session list must be returned");
  assert.ok(!listed.body.sessions.some((entry) => entry.id === account.sessionId),
    "absolutely expired session must not appear in the device session list");
  process.stdout.write("PASS: absolute expiry rejects access and removes expired sessions from the list.\n");
}

async function main() {
  await validateRefreshRotationAndSingleLogout();
  await validateAccountWideLogout();
  await validateLegacySessionUpgrade();
  await validateRemoteDeviceRevocation();
  await validateAbsoluteExpiryAndSessionListing();
  process.stdout.write("AUTH_SESSION_VALIDATION_PASSED: database-backed API lifecycle checks completed.\n");
}

main().catch((error) => {
  process.stderr.write(String(error?.stack ?? error) + "\n");
  process.exitCode = 1;
});
