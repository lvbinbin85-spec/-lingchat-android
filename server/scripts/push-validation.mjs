import { setTimeout as delay } from "node:timers/promises";
import WebSocket from "ws";

const apiBase = process.env.XIA_XIAOJI_TEST_API ?? "http://127.0.0.1:8080";
const fcmMockBase = process.env.XIA_XIAOJI_TEST_FCM_MOCK ?? "http://127.0.0.1:9090";

function assert(condition, message) {
  if (!condition) throw new Error("PUSH_VALIDATION_FAILED: " + message);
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
  return { accessToken: result.body.accessToken, user: result.body.user };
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

async function registerDevice(account, tokenValue) {
  const result = await request("/v1/push/devices", {
    token: account.accessToken,
    method: "POST",
    body: { token: tokenValue, platform: "ANDROID" }
  });
  assert(result.status === 204, "device registration did not return HTTP 204");
  const verified = await request("/v1/push/devices/verify", {
    token: account.accessToken,
    method: "POST",
    body: { token: tokenValue, platform: "ANDROID" }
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
  const recipientADevice1 = "ci-device-friend-a-one-abcdefghijklmnopqrstuvwxyz";
  const recipientADevice2 = "ci-device-friend-a-two-abcdefghijklmnopqrstuvwxyz";
  const recipientBDevice1 = "ci-device-friend-b-one-abcdefghijklmnopqrstuvwxyz";

  const senderStatus = await registerDevice(sender, senderDevice);
  assert(senderStatus.deviceCount === 1, "sender should have one device");
  const aStatus1 = await registerDevice(recipientA, recipientADevice1);
  assert(aStatus1.deviceCount === 1, "friend A first device count should be one");
  const aStatus2 = await registerDevice(recipientA, recipientADevice2);
  assert(aStatus2.deviceCount === 2, "friend A should support two devices under one account");
  const bStatus = await registerDevice(recipientB, recipientBDevice1);
  assert(bStatus.deviceCount === 1, "friend B should have one device");

  const notRegistered = await request("/v1/push/devices/verify", {
    token: recipientA.accessToken,
    method: "POST",
    body: { token: "ci-device-not-registered-abcdefghijklmnopqrstuvwxyz", platform: "ANDROID" }
  });
  assert(notRegistered.body?.currentDeviceRegistered === false, "verify endpoint must distinguish an unregistered current phone");
  assert(notRegistered.body?.deviceCount === 2, "verify endpoint must keep account-wide device count separate");

  const restMessage = await request("/v1/conversations/" + conversationA + "/messages", {
    token: sender.accessToken,
    method: "POST",
    body: { content: "REST push fanout check", type: "TEXT" }
  });
  const restMessageId = restMessage.body?.message?.id;
  assert(restMessageId, "REST message id missing");
  const restPushes = await waitForMessages(
    (entry) => entry.data?.type === "message.new" && entry.data?.messageId === restMessageId,
    2,
    "REST multi-device message push"
  );
  const restTokens = new Set(restPushes.map((entry) => entry.token));
  assert(restTokens.has(recipientADevice1) && restTokens.has(recipientADevice2), "REST message must reach every registered device for friend A");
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
    2,
    "incoming call multi-device push"
  );
  const callTokens = new Set(callPushes.map((entry) => entry.token));
  assert(callTokens.has(recipientADevice1) && callTokens.has(recipientADevice2), "incoming call must ring every registered phone for the callee");
  assert(!callTokens.has(senderDevice) && !callTokens.has(recipientBDevice1), "incoming call must not be sent to other accounts");

  process.stdout.write("PUSH_VALIDATION_PASSED: device verification, account isolation, multi-device REST, WebSocket, and incoming-call FCM fanout.\n");
}

main().catch((error) => {
  process.stderr.write(String(error?.stack ?? error) + "\n");
  process.exitCode = 1;
});
