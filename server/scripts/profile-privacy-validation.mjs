import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { Client } from "pg";
import WebSocket from "ws";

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

async function ok(path, options = {}) {
  const result = await request(path, options);
  assert.ok(result.status >= 200 && result.status < 300,
    path + " expected success, got HTTP " + result.status + ": " + result.text.slice(0, 500));
  return result.body;
}

async function register(label) {
  const identifier = "p-" + randomUUID().replaceAll("-", "").slice(0, 16) +
    "-" + label.slice(0, 12) + "@x.test";
  const password = "privacy-ci-password-123";
  const result = await ok("/v1/auth/register", {
    method: "POST",
    body: {
      identifier,
      displayName: "隐私测试" + label,
      password,
      refreshSessions: true,
      deviceName: "Privacy CI " + label
    }
  });
  assert.equal(result.user.profilePublic, true, "existing default behavior must remain public for new and upgraded accounts");
  assert.equal(result.user.profilePrivacyMigrated, true, "new accounts must not import stale settings from another local account");
  return { ...result, identifier, password };
}

async function login(account, deviceName) {
  return ok("/v1/auth/login", {
    method: "POST",
    body: {
      identifier: account.identifier,
      password: account.password,
      refreshSessions: true,
      deviceName
    }
  });
}

async function search(token, query) {
  const path = "/v1/users/search?" + new URLSearchParams({ q: query }).toString();
  const result = await ok(path, { token });
  return result.users ?? [];
}

async function openProfileSocket(account) {
  const socket = new WebSocket(apiBase.replace(/^http/, "ws") + "/v1/realtime", {
    headers: { authorization: "Bearer " + account.accessToken }
  });
  await new Promise((resolve, reject) => {
    socket.once("open", resolve);
    socket.once("error", reject);
  });
  return socket;
}

function nextProfileEvent(socket, expectedUserId) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => {
      socket.off("message", onMessage);
      reject(new Error("Timed out waiting for account profile.updated realtime event"));
    }, 5000);
    const onMessage = raw => {
      let event;
      try { event = JSON.parse(raw.toString()); } catch { return; }
      if (event.type !== "profile.updated" || event.userId !== expectedUserId) return;
      clearTimeout(timeout);
      socket.off("message", onMessage);
      resolve(event);
    };
    socket.on("message", onMessage);
  });
}

async function main() {
  const target = await register("private-target");
  const stranger = await register("stranger");
  const requester = await register("pending-requester");
  const publicTarget = await register("public-target");

  const targetDeviceB = await login(target, "second installation for private target");
  assert.equal(targetDeviceB.user.id, target.user.id, "the second installation must authenticate as the same account");

  // Simulate an account created by the previous app version: the DB migration
  // leaves its one-time marker NULL while the old phone still owns the setting.
  const db = new Client({ connectionString: process.env.DATABASE_URL });
  await db.connect();
  try {
    const avatarUrl = "https://api.example.test/v1/users/" + target.user.id +
      "/avatar?key=" + encodeURIComponent("users/" + target.user.id + "/avatar.png");
    const update = await db.query(
      'UPDATE "User" SET "avatarUrl" = $1, "profilePrivacyMigratedAt" = NULL WHERE "id" = $2',
      [avatarUrl, target.user.id]
    );
    assert.equal(update.rowCount, 1, "legacy account fixture must update exactly one account");
  } finally {
    await db.end();
  }

  const legacyState = await ok("/v1/me", { token: targetDeviceB.accessToken });
  assert.equal(legacyState.user.profilePrivacyMigrated, false,
    "pre-existing account must be marked for one-time legacy preference migration");
  const privateUpdate = await ok("/v1/me/privacy/migrate", {
    token: target.accessToken,
    method: "POST",
    body: { profilePublic: false }
  });
  assert.equal(privateUpdate.migrated, true, "the first upgraded installation must claim the one-time migration");
  assert.equal(privateUpdate.user.profilePublic, false, "the prior local privacy choice must be imported");

  const staleMigration = await ok("/v1/me/privacy/migrate", {
    token: targetDeviceB.accessToken,
    method: "POST",
    body: { profilePublic: true }
  });
  assert.equal(staleMigration.migrated, false, "a second installation must not overwrite the migrated account setting");
  assert.equal(staleMigration.user.profilePublic, false, "the first imported value must remain authoritative");
  const readFromOtherDevice = await ok("/v1/me", { token: targetDeviceB.accessToken });
  assert.equal(readFromOtherDevice.user.profilePublic, false, "the setting must be account-wide across installations");
  assert.equal(readFromOtherDevice.user.profilePrivacyMigrated, true, "the one-time migration marker must be durable");

  const privateExactSearch = await search(stranger.accessToken, target.identifier);
  assert.ok(!privateExactSearch.some(user => user.id === target.user.id),
    "exact identifier lookup must not reveal a private account to a stranger");
  const privateNameSearch = await search(stranger.accessToken, target.user.displayName);
  assert.ok(!privateNameSearch.some(user => user.id === target.user.id),
    "display-name search must not reveal a private account to a stranger");

  const strangerAvatar = await request("/v1/users/" + target.user.id + "/avatar", { token: stranger.accessToken });
  assert.equal(strangerAvatar.status, 404, "a stranger must not read a private account avatar");

  // A pending request is not a friendship and cannot bypass private visibility.
  const pending = await ok("/v1/friends/requests", {
    token: requester.accessToken,
    method: "POST",
    body: { receiverId: target.user.id }
  });
  const pendingAvatar = await request("/v1/users/" + target.user.id + "/avatar", { token: requester.accessToken });
  assert.equal(pendingAvatar.status, 404, "a pending requester must not read a private avatar");
  const pendingSearch = await search(requester.accessToken, target.identifier);
  assert.ok(!pendingSearch.some(user => user.id === target.user.id),
    "a pending requester must not discover a private account through exact search");

  await ok("/v1/friends/requests/" + pending.request.id + "/accept", {
    token: target.accessToken,
    method: "POST",
    body: {}
  });
  const acceptedFriendSearch = await search(requester.accessToken, target.identifier);
  assert.ok(acceptedFriendSearch.some(user => user.id === target.user.id),
    "an accepted friend must be able to find a private account");
  const acceptedFriendAvatar = await request("/v1/users/" + target.user.id + "/avatar", { token: requester.accessToken });
  assert.equal(acceptedFriendAvatar.status, 503,
    "an accepted friend must pass privacy authorization before the intentionally unconfigured CI storage responds");

  // A public account remains discoverable and its avatar authorization is not
  // unnecessarily restricted to friends.
  const publicSearch = await search(stranger.accessToken, publicTarget.identifier);
  assert.ok(publicSearch.some(user => user.id === publicTarget.user.id),
    "accounts remain searchable when profile visibility is enabled");
  const publicAvatarUrl = "https://api.example.test/v1/users/" + publicTarget.user.id +
    "/avatar?key=" + encodeURIComponent("users/" + publicTarget.user.id + "/avatar.png");
  const dbPublic = new Client({ connectionString: process.env.DATABASE_URL });
  await dbPublic.connect();
  try {
    await dbPublic.query('UPDATE "User" SET "avatarUrl" = $1 WHERE "id" = $2', [publicAvatarUrl, publicTarget.user.id]);
  } finally {
    await dbPublic.end();
  }
  const publicAvatar = await request("/v1/users/" + publicTarget.user.id + "/avatar", { token: stranger.accessToken });
  assert.equal(publicAvatar.status, 503,
    "a public profile avatar must pass privacy authorization for non-friends");

  // Change privacy from the second logged-in installation and verify the first
  // device and a stranger see the updated account-wide setting.
  const publicUpdate = await ok("/v1/me", {
    token: targetDeviceB.accessToken,
    method: "PATCH",
    body: { profilePublic: true }
  });
  assert.equal(publicUpdate.user.profilePublic, true);
  const readBackOnDeviceA = await ok("/v1/me", { token: target.accessToken });
  assert.equal(readBackOnDeviceA.user.profilePublic, true,
    "privacy changes from another device must be visible immediately through the account API");
  const nowPublicSearch = await search(stranger.accessToken, target.identifier);
  assert.ok(nowPublicSearch.some(user => user.id === target.user.id),
    "restoring public visibility must restore account search visibility");

  // Profile fields and avatar changes must reach every connected installation,
  // not only become visible after the next manual API refresh.
  const profileSocket = await openProfileSocket(target);
  try {
    const nameEventPromise = nextProfileEvent(profileSocket, target.user.id);
    const profileUpdate = await ok("/v1/me", {
      token: targetDeviceB.accessToken,
      method: "PATCH",
      body: {
        displayName: "跨设备昵称已更新",
        bio: "跨设备签名已更新",
        gender: "其他",
        region: "云端同步测试"
      }
    });
    assert.equal(profileUpdate.user.displayName, "跨设备昵称已更新");
    const nameEvent = await nameEventPromise;
    assert.equal(nameEvent.displayName, "跨设备昵称已更新", "connected installations must receive profile field changes");
    assert.equal(nameEvent.bio, "跨设备签名已更新");
    assert.equal(nameEvent.region, "云端同步测试");
    const profileOnDeviceA = await ok("/v1/me", { token: target.accessToken });
    assert.equal(profileOnDeviceA.user.displayName, "跨设备昵称已更新");
    assert.equal(profileOnDeviceA.user.bio, "跨设备签名已更新");

    const host = new URL(apiBase).hostname;
    const avatarKey = "users/" + target.user.id + "/avatar/profile-ci-" + randomUUID() + ".jpg";
    const avatarUrl = "https://" + host + "/v1/users/" + target.user.id +
      "/avatar?key=" + encodeURIComponent(avatarKey);
    const avatarEventPromise = nextProfileEvent(profileSocket, target.user.id);
    const avatarUpdate = await ok("/v1/me/avatar", {
      token: targetDeviceB.accessToken,
      method: "PATCH",
      body: { avatarUrl }
    });
    assert.equal(avatarUpdate.user.avatarUrl, avatarUrl);
    const avatarEvent = await avatarEventPromise;
    assert.equal(avatarEvent.avatarUrl, avatarUrl, "avatar changes must be broadcast to connected installations");
    const avatarOnDeviceA = await ok("/v1/me", { token: target.accessToken });
    assert.equal(avatarOnDeviceA.user.avatarUrl, avatarUrl,
      "a second installation must read the updated avatar from the account API");
  } finally {
    profileSocket.close();
  }

  const invalid = await request("/v1/me", {
    token: target.accessToken,
    method: "PATCH",
    body: { profilePublic: "false" }
  });
  assert.equal(invalid.status, 400, "the API must reject non-boolean privacy values");

  process.stdout.write("PROFILE_PRIVACY_VALIDATION_PASSED: account-wide visibility, search/avatar authorization, legacy migration, cross-device profile and avatar persistence, and realtime events.\\n");
}

main().catch(error => {
  process.stderr.write(String(error?.stack ?? error) + "\\n");
  process.exitCode = 1;
});
