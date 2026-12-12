import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";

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

async function register(label) {
  const result = await request("/v1/auth/register", {
    method: "POST",
    body: {
      identifier: "ai-history-ci-" + label + "-" + randomUUID() + "@example.test",
      displayName: "AI历史验证" + label,
      password: "ai-history-password-123",
      refreshSessions: true,
      deviceName: "AI CI " + label
    }
  });
  assert.equal(result.status, 201, "register account " + label + ": " + result.text);
  assert.ok(result.body?.refreshToken && result.body?.sessionId);
  return { ...result.body, identifier: result.body.user.identifier, password: "ai-history-password-123" };
}

async function login(account, deviceName) {
  const result = await request("/v1/auth/login", {
    method: "POST",
    body: {
      identifier: account.identifier,
      password: account.password,
      refreshSessions: true,
      deviceName
    }
  });
  assert.equal(result.status, 200, "login " + deviceName + ": " + result.text);
  assert.ok(result.body?.refreshToken && result.body?.sessionId);
  return result.body;
}

async function ok(path, options = {}) {
  const result = await request(path, options);
  assert.ok(result.status >= 200 && result.status < 300,
    path + " expected success, received HTTP " + result.status + ": " + result.text);
  return result.body;
}

async function badRequest(path, options = {}) {
  const result = await request(path, options);
  assert.equal(result.status, 400, path + " expected HTTP 400, received " + result.status + ": " + result.text);
  return result.body;
}

async function main() {
  const account = await register("owner");
  const deviceA = account;
  const deviceB = await login(account, "second installation");

  const emptyA = await ok("/v1/ai/history", { token: deviceA.accessToken });
  assert.equal(emptyA.initialized, false, "new account's AI history must start uninitialized");
  assert.deepEqual(emptyA.messages, [], "new account's AI history must be empty");

  const localHistory = [
    { role: "assistant", content: "你好，我是夏小集 AI 助手。", mode: "chat", type: "TEXT" },
    { role: "user", content: "帮我总结这段内容。", mode: "summary", type: "TEXT" },
    { role: "assistant", content: "重点有三个。", mode: "summary", type: "TEXT" },
    { role: "assistant", content: "图片已生成。", mode: "image", type: "IMAGE", attachmentKey: "users/" + account.user.id + "/generated/ai-history-test.png" }
  ];
  const imported = await ok("/v1/ai/history/import", {
    token: deviceA.accessToken,
    method: "POST",
    body: { messages: localHistory }
  });
  assert.equal(imported.success, true);
  assert.equal(imported.imported, true);
  assert.equal(imported.importedCount, 4);

  const readOnOtherDevice = await ok("/v1/ai/history", { token: deviceB.accessToken });
  assert.equal(readOnOtherDevice.initialized, true, "second installation must see account initialization");
  assert.equal(readOnOtherDevice.messages.length, 4, "second installation must see the imported account history");
  assert.deepEqual(
    readOnOtherDevice.messages.map(item => [item.role, item.mode, item.content, item.type]),
    localHistory.map(item => [item.role, item.mode, item.content, item.type]),
    "history must retain order, role, mode, content and media type"
  );
  assert.equal(
    readOnOtherDevice.messages[3].attachmentKey,
    localHistory[3].attachmentKey,
    "same-account AI image history attachment key must be synchronized"
  );

  const staleSecondImport = await ok("/v1/ai/history/import", {
    token: deviceB.accessToken,
    method: "POST",
    body: { messages: [{ role: "user", content: "stale local data", mode: "chat", type: "TEXT" }] }
  });
  assert.equal(staleSecondImport.imported, false, "second installation must not overwrite cloud history with stale local cache");
  assert.equal(staleSecondImport.importedCount, 0);

  await badRequest("/v1/ai/history/import", {
    token: deviceB.accessToken,
    method: "POST",
    body: { messages: [{ role: "assistant", content: "foreign key", mode: "image", type: "IMAGE", attachmentKey: "users/someone-else/generated/private.png" }] }
  });

  await ok("/v1/ai/history", { token: deviceB.accessToken, method: "DELETE" });
  const clearedOnA = await ok("/v1/ai/history", { token: deviceA.accessToken });
  assert.equal(clearedOnA.initialized, true, "clearing history must leave the one-time import marker set");
  assert.deepEqual(clearedOnA.messages, [], "clear from one installation must clear history on the other");

  const attemptedResurrection = await ok("/v1/ai/history/import", {
    token: deviceA.accessToken,
    method: "POST",
    body: { messages: localHistory }
  });
  assert.equal(attemptedResurrection.imported, false, "cleared history must not be resurrected from stale local cache");
  const stillEmpty = await ok("/v1/ai/history", { token: deviceB.accessToken });
  assert.deepEqual(stillEmpty.messages, [], "history remains cleared across all installations");

  const otherAccount = await register("isolated");
  const isolated = await ok("/v1/ai/history", { token: otherAccount.accessToken });
  assert.equal(isolated.initialized, false);
  assert.deepEqual(isolated.messages, [], "AI history must remain isolated between accounts");

  process.stdout.write("AI_HISTORY_VALIDATION_PASSED: account-wide visibility, one-time import, attachment ownership, clear, and account isolation.\\n");
}

main().catch(error => {
  process.stderr.write(String(error?.stack ?? error) + "\\n");
  process.exitCode = 1;
});
