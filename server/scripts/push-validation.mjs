import { setTimeout as delay } from "node:timers/promises";
import WebSocket from "ws";
import { createHmac, randomUUID } from "node:crypto";

const apiBase = process.env.XIA_XIAOJI_TEST_API ?? "http://127.0.0.1:8080";
const fcmMockBase = process.env.XIA_XIAOJI_TEST_FCM_MOCK ?? "http://127.0.0.1:9090";

function assert(condition, message) {
  if (!condition) throw new Error("PUSH_VALIDATION_FAILED: " + message);
}

async function createInstallationSession(account, deviceId) {
  // Simulate an already-signed-in installation from the previous 7-day JWT
  // format. Each legacy installation has its own jti, just like separate
  // app installs that have not upgraded yet.
  const secret = process.env.JWT_SECRET;
  if (!secret) throw new Error("JWT_SECRET is required for legacy upgrade simulation");
  const issuedAt = Math.floor(Date.now() / 1000);
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const payload = Buffer.from(JSON.stringify({
    sub: account.user.id,
    jti: randomUUID(),
    iat: issuedAt,
    exp: issuedAt + 7 * 24 * 60 * 60
  })).toString("base64url");
  const unsigned = header + "." + payload;
  const signature = createHmac("sha256", secret).update(unsigned).digest("base64url");
  const legacyAccessToken = unsigned + "." + signature;
  const upgraded = await request("/v1/auth/session/upgrade", {
    token: legacyAccessToken,
    method: "POST",
    body: { deviceId }
  });
  assert(upgraded.body?.sessionId, "installation session ID missing for simulated device");
  assert(upgraded.body?.deviceId === deviceId, "installation session was not bound to requested device ID");
  return {
    ...account,
    accessToken: upgraded.body.accessToken,
    sessionId: upgraded.body.sessionId,
    refreshToken: upgraded.body.refreshToken,
    deviceId
  };
}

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
  if (!response.ok) {
    throw new Error(method + " " + path + " failed with HTTP " + response.status + ": " + text.slice(0, 300));
  }
  return { status: response.status, body: parsed };
}

async function createAccount(label) {
  const result = await request("/v1/auth/register", {
    method: "POST",
    body: {
      identifier: "push-ci-" + label + "-" + Date.now() + "@example.test",
      displayName: "推送测试" + label,
      password: "push-ci-password-123"
    }
  });
  assert(result.body?.accessToken, "registration did not return an access token for " + label);
  assert(result.body?.deviceId, "registration did not return installation ID for " + label);
  return {
    accessToken: result.body.accessToken,
    sessionId: result.body.sessionId,
    refreshToken: result.body.refreshToken,
    deviceId: result.body.deviceId,
    user: result.body.user
  };
}

async function addFriend(sender, receiver) {
  const result = await request("/v1/friends/requests", {
    token: sender.accessToken,
    method: "POST",
    body: { receiverId: receiver.user.id }
  });
  assert(result.body?.request?.id, "friend request id missing");
  await request("/v1/friends/requests/" + result.body.request.id + "/accept", {
    token: receiver.accessToken,
    method: "POST",
    body: {}
  });
}

async function createConversation(sender, receiver) {
  const result = await request("/v1/conversations", {
    token: sender.accessToken,
    method: "POST",
    body: { participantIds: [receiver.user.id] }
  });
  assert(result.body?.conversation?.id, "conversation id missing");
  return result.body.conversation.id;
}

async function registerDevice(account, tokenValue, deviceId = account.deviceId) {
  assert(deviceId, "device ID is required for device-bound push registration");
  const result = await request("/v1/push/devices", {
    token: account.accessToken,
    method: "POST",
    body: { token: tokenValue, platform: "ANDROID", deviceId }
  });
  assert(result.status === 204, "device registration did not return HTTP 204");
  const verified = await request("/v1/push/devices/verify", {
    token: account.accessToken,
    method: "POST",
    body: { token: tokenValue, platform: "ANDROID", deviceId }
  });
  assert(verified.body?.currentDeviceRegistered === true, "current device token was not linked to the account");
  return verified.body;
}

async function readMockMessages() {
  const result = await fetch(fcmMockBase + "/__test/messages");
  if (!result.ok) throw new Error("Mock FCM message list unavailable");
  return (await result.json()).messages ?? [];
}

async function waitForMessages(predicate, expectedCount, label, timeoutMs = 8000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const messages = await readMockMessages();
    const matching = messages.filter(predicate);
    if (matching.length >= expectedCount) return matching;
    await delay(100);
  }
  const messages = await readMockMessages();
  const matching = messages.filter(predicate);
  throw new Error(label + " expected " + expectedCount + " FCM messages, received " + matching.length);
}

async function sendWebSocketMessage(sender, conversationId, content) {
  const socket = new WebSocket(apiBase.replace(/^http/, "ws") + "/v1/realtime", {
    headers: { authorization: "Bearer " + sender.accessToken }
  });
  await new Promise((resolve, reject) => {
    socket.once("open", resolve);
    socket.once("error", reject);
  });
  try {
    const created = new Promise((resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error("WebSocket message.created was not received")), 5000);
      socket.on("message", (raw) => {
        let event;
        try { event = JSON.parse(raw.toString()); } catch { return; }
        if (event.type === "message.created" && event.message?.content === content) {
          clearTimeout(timeout);
          resolve(event.message);
        }
      });
    });
    socket.send(JSON.stringify({ type: "message.send", conversationId, content }));
    return await created;
  } finally {
    socket.close();
  }
}

async function main() {
  const sender = await createAccount("sender");
  const recipientA = await createAccount("friend-a");
  const recipientB = await createAccount("friend-b");

  await addFriend(sender, recipientA);
  await addFriend(sender, recipientB);
  const conversationA = await createConversation(sender, recipientA);
  const conversationB = await createConversation(sender, recipientB);

  const senderDevice = "ci-device-sender-abcdefghijklmnopqrstuvwxyz";
  const recipientADeviceCount = 100;
  const recipientADevices = Array.from(
    { length: recipientADeviceCount },
    (_, index) => ({
      token: "ci-device-friend-a-" + String(index + 1).padStart(3, "0") + "-abcdefghijklmnopqrstuvwxyz",
      deviceId: randomUUID()
    })
  );
  const recipientBDevice1 = "ci-device-friend-b-one-abcdefghijklmnopqrstuvwxyz";

  const senderStatus = await registerDevice(sender, senderDevice, sender.deviceId);
  assert(senderStatus.deviceCount === 1, "sender should have one device");

  // Simulate 100 independently signed-in installations belonging to the same
  // account. Each installation has a unique JWT session and FCM token, just as
  // separate real app installs do. No two-device assumption is built into CI.
  let recipientAStatus;
  for (let index = 0; index < recipientADevices.length; index++) {
    const installation = await createInstallationSession(
      recipientA,
      recipientADevices[index].deviceId
    );
    recipientAStatus = await registerDevice(
      installation,
      recipientADevices[index].token,
      installation.deviceId
    );
    assert(
      recipientAStatus.deviceCount === index + 1,
      "friend A registered-device count should increase without a fixed device cap"
    );
  }
  assert(recipientAStatus?.deviceCount === recipientADeviceCount, "friend A should support 100 installations under one account");

  const bStatus = await registerDevice(recipientB, recipientBDevice1, recipientB.deviceId);
  assert(bStatus.deviceCount === 1, "friend B should have one device");

  const notRegistered = await request("/v1/push/devices/verify", {
    token: recipientA.accessToken,
    method: "POST",
    body: { token: "ci-device-not-registered-abcdefghijklmnopqrstuvwxyz", platform: "ANDROID" }
  });
  assert(notRegistered.body?.currentDeviceRegistered === false, "verify endpoint must distinguish an unregistered installation");
  assert(notRegistered.body?.deviceCount === recipientADeviceCount, "verify endpoint must report the full account-wide installation count");

  const restMessage = await request("/v1/conversations/" + conversationA + "/messages", {
    token: sender.accessToken,
    method: "POST",
    body: { content: "REST push fanout check", type: "TEXT" }
  });
  const restMessageId = restMessage.body?.message?.id;
  assert(restMessageId, "REST message id missing");
  const restPushes = await waitForMessages(
    (entry) => entry.data?.type === "message.new" && entry.data?.messageId === restMessageId,
    recipientADeviceCount,
    "REST 100-installation message push",
  );
  const restTokens = new Set(restPushes.map((entry) => entry.token));
  assert(recipientADevices.every((device) => restTokens.has(device.token)), "REST message must reach all 100 registered installations for friend A");
  assert(!restTokens.has(senderDevice) && !restTokens.has(recipientBDevice1), "REST message must not leak to unrelated accounts");

  const wsContent = "WebSocket push fanout check";
  const wsMessage = await sendWebSocketMessage(sender, conversationB, wsContent);
  assert(wsMessage?.id, "WebSocket message id missing");
  const wsPushes = await waitForMessages(
    (entry) => entry.data?.type === "message.new" && entry.data?.messageId === wsMessage.id,
    1,
    "WebSocket message push"
  );
  assert(wsPushes[0].token === recipientBDevice1, "WebSocket message must reach the correct friend's registered phone");

  const call = await request("/v1/calls", {
    token: sender.accessToken,
    method: "POST",
    body: { conversationId: conversationA, mediaType: "AUDIO" }
  });
  const callId = call.body?.callId;
  assert(callId, "incoming call did not return a call id");
  const callPushes = await waitForMessages(
    (entry) => entry.data?.type === "call.invite" && entry.data?.callId === callId,
    recipientADeviceCount,
    "incoming call 100-installation push"
  );
  const callTokens = new Set(callPushes.map((entry) => entry.token));
  assert(recipientADevices.every((device) => callTokens.has(device.token)), "incoming call must reach all 100 registered installations for the callee");
  assert(!callTokens.has(senderDevice) && !callTokens.has(recipientBDevice1), "incoming call must not be sent to other accounts");

  process.stdout.write("PUSH_VALIDATION_PASSED: device verification, account isolation, 100-installation REST/call fanout, and WebSocket push.\n");
}

main().catch((error) => {
  process.stderr.write(String(error?.stack ?? error) + "\n");
  process.exitCode = 1;
});
