import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";

const apiBase = (process.env.XIA_XIAOJI_TEST_API ?? "http://127.0.0.1:8080").replace(/\/$/, "");
const adminToken = process.env.NOVEL_ADMIN_TOKEN ?? "";

async function api(path, { method = "GET", token, body, expected = [200] } = {}) {
  const response = await fetch(apiBase + path, {
    method,
    headers: {
      ...(token ? { Authorization: "Bearer " + token } : {}),
      ...(body !== undefined ? { "Content-Type": "application/json" } : {})
    },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {})
  });
  const raw = await response.text();
  let data = null;
  try { data = raw ? JSON.parse(raw) : null; } catch { data = raw; }
  assert.ok(
    expected.includes(response.status),
    `${method} ${path}: expected HTTP ${expected.join("/")}, received ${response.status}; response=${raw.slice(0, 600)}`
  );
  return data;
}

async function register(identifier, displayName, password, deviceId) {
  const result = await api("/v1/auth/register", {
    method: "POST",
    body: { identifier, displayName, password, deviceId },
    expected: [201]
  });
  assert.ok(result?.accessToken && result?.user?.id, "Registration must return a session and cloud user");
  return result;
}

async function main() {
  const suffix = randomUUID().replaceAll("-", "").slice(0, 18);
  const identifier = `multi-install-${suffix}@example.test`;
  const password = "multi-install-password-123";
  const firstDeviceId = randomUUID();
  const secondDeviceId = randomUUID();
  const firstInstall = await register(identifier, "跨设备账号", password, firstDeviceId);
  const secondInstall = await api("/v1/auth/login", {
    method: "POST",
    body: { identifier, password, deviceId: secondDeviceId }
  });

  assert.equal(secondInstall.user.id, firstInstall.user.id, "Independent installs must resolve to one cloud account");
  assert.notEqual(secondInstall.accessToken, firstInstall.accessToken, "Each install must receive an independent login session");
  assert.equal(firstInstall.deviceId, firstDeviceId, "Registration must preserve the first installation ID");
  assert.equal(secondInstall.deviceId, secondDeviceId, "Login must preserve the second installation ID");
  assert.notEqual(firstInstall.sessionId, secondInstall.sessionId, "Each installation must have its own server session");

  const firstPushToken = `ci-multi-install-a-${suffix}-first-token`;
  const secondPushToken = `ci-multi-install-a-${suffix}-second-token`;
  await api("/v1/push/devices", {
    method: "POST",
    token: firstInstall.accessToken,
    body: { token: firstPushToken, platform: "ANDROID", deviceId: firstDeviceId },
    expected: [204]
  });
  await api("/v1/push/devices", {
    method: "POST",
    token: secondInstall.accessToken,
    body: { token: secondPushToken, platform: "ANDROID", deviceId: secondDeviceId },
    expected: [204]
  });
  const pushStatus = await api("/v1/push/devices/status", { token: firstInstall.accessToken });
  assert.equal(pushStatus.deviceCount, 2, "Both independent installs must be linked to the same account");
  const pushVerification = await api("/v1/push/devices/verify", {
    method: "POST",
    token: secondInstall.accessToken,
    body: { token: firstPushToken }
  });
  assert.equal(pushVerification.currentDeviceRegistered, true, "One install must be able to verify another install under the same account");
  assert.equal(pushVerification.deviceCount, 2);

  await api("/v1/me", {
    method: "PATCH",
    token: firstInstall.accessToken,
    body: {
      displayName: "跨设备资料已同步",
      bio: `profile-${suffix}`,
      region: "CI 测试区",
      profilePublic: false,
      presenceStatus: "忙碌",
      presenceCustomText: "跨设备在线状态",
      presenceSymbol: "☕"
    }
  });
  const profileFromSecondInstall = await api("/v1/me", { token: secondInstall.accessToken });
  assert.equal(profileFromSecondInstall.user.displayName, "跨设备资料已同步");
  assert.equal(profileFromSecondInstall.user.bio, `profile-${suffix}`);
  assert.equal(profileFromSecondInstall.user.region, "CI 测试区");
  assert.equal(profileFromSecondInstall.user.profilePublic, false, "Profile visibility must be stored on the account and shared across installs");
  assert.equal(profileFromSecondInstall.user.presenceStatus, "忙碌", "Presence state must be shared across installs");
  assert.equal(profileFromSecondInstall.user.presenceCustomText, "跨设备在线状态");
  assert.equal(profileFromSecondInstall.user.presenceSymbol, "☕");

  const friend = await register(`multi-install-friend-${suffix}@example.test`, "跨设备好友", "friend-password-123");
  const friendRequest = await api("/v1/friends/requests", {
    method: "POST",
    token: firstInstall.accessToken,
    body: { receiverId: friend.user.id },
    expected: [201]
  });
  await api(`/v1/friends/requests/${friendRequest.request.id}/accept`, {
    method: "POST",
    token: friend.accessToken,
    body: {}
  });
  await api(`/v1/friends/${friend.user.id}/profile`, {
    method: "PATCH",
    token: firstInstall.accessToken,
    body: { remark: "跨设备备注", groupName: "CI 分组", specialCare: true, blocked: false }
  });
  const friendsFromSecondInstall = await api("/v1/friends", { token: secondInstall.accessToken });
  const friendFromSecondInstall = friendsFromSecondInstall.friends.find((item) => item.id === friend.user.id);
  assert.ok(friendFromSecondInstall, "Friend relationship must be visible from every install");
  assert.equal(friendFromSecondInstall.remark, "跨设备备注");
  assert.equal(friendFromSecondInstall.groupName, "CI 分组");
  assert.equal(friendFromSecondInstall.specialCare, true);

  const conversationResult = await api("/v1/conversations", {
    method: "POST",
    token: firstInstall.accessToken,
    body: { participantIds: [friend.user.id] },
    expected: [201]
  });
  const conversationId = conversationResult.conversation.id;
  assert.ok(conversationId, "Conversation must be created in the cloud");

  await api(`/v1/conversations/${conversationId}/preferences`, {
    method: "PATCH",
    token: firstInstall.accessToken,
    body: { isPinned: true, isMuted: true }
  });
  const preferencesFromSecondInstall = await api("/v1/conversations", { token: secondInstall.accessToken });
  const conversationPreferencesOnSecond = preferencesFromSecondInstall.conversations.find((item) => item.id === conversationId);
  assert.equal(conversationPreferencesOnSecond?.isPinned, true, "Pin preference must sync to every install of the same account");
  assert.equal(conversationPreferencesOnSecond?.isMuted, true, "Mute preference must sync to every install of the same account");

  await api(`/v1/conversations/${conversationId}/preferences`, {
    method: "PATCH",
    token: secondInstall.accessToken,
    body: { isPinned: false, isMuted: false }
  });
  const preferencesFromFirstInstall = await api("/v1/conversations", { token: firstInstall.accessToken });
  const conversationPreferencesOnFirst = preferencesFromFirstInstall.conversations.find((item) => item.id === conversationId);
  assert.equal(conversationPreferencesOnFirst?.isPinned, false, "Pin changes from one install must update every other install");
  assert.equal(conversationPreferencesOnFirst?.isMuted, false, "Mute changes from one install must update every other install");

  const messageContent = `message-from-install-one-${suffix}`;
  await api(`/v1/conversations/${conversationId}/messages`, {
    method: "POST",
    token: firstInstall.accessToken,
    body: { content: messageContent, type: "TEXT" },
    expected: [201]
  });
  const messagesFromSecondInstall = await api(`/v1/conversations/${conversationId}/messages`, {
    token: secondInstall.accessToken
  });
  assert.ok(messagesFromSecondInstall.messages.some((message) => message.content === messageContent),
    "Messages sent from one install must be readable from another install");

  const inboundMessageContent = `message-from-friend-to-account-${suffix}`;
  await api(`/v1/conversations/${conversationId}/messages`, {
    method: "POST",
    token: friend.accessToken,
    body: { content: inboundMessageContent, type: "TEXT" },
    expected: [201]
  });
  const inboundVisibleOnSecondInstall = await api(`/v1/conversations/${conversationId}/messages`, {
    token: secondInstall.accessToken
  });
  assert.ok(inboundVisibleOnSecondInstall.messages.some((message) => message.content === inboundMessageContent),
    "Messages received by one install must be readable from another install");

  await api(`/v1/conversations/${conversationId}/read`, {
    method: "POST",
    token: secondInstall.accessToken,
    body: {}
  });
  const messagesFromSender = await api(`/v1/conversations/${conversationId}/messages`, {
    token: friend.accessToken
  });
  const sharedReadReceipt = messagesFromSender.messages.find((message) => message.content === inboundMessageContent);
  assert.equal(sharedReadReceipt?.readByCount, 1, "Read status must belong to the cloud account, not one phone");
  assert.equal(sharedReadReceipt?.readRecipientCount, 1);

  await api(`/v1/conversations/${conversationId}/unread`, {
    method: "POST",
    token: secondInstall.accessToken,
    body: {}
  });
  const conversationsFromFirstInstall = await api("/v1/conversations", { token: firstInstall.accessToken });
  assert.ok(conversationsFromFirstInstall.conversations.some((item) => item.id === conversationId && item.unreadCount >= 1),
    "Unread marker must be consistent across installs for the same account");

  await api(`/v1/conversations/${conversationId}/hide`, {
    method: "POST",
    token: secondInstall.accessToken,
    body: {}
  });
  const hiddenFromFirstInstall = await api("/v1/conversations", { token: firstInstall.accessToken });
  assert.ok(!hiddenFromFirstInstall.conversations.some((item) => item.id === conversationId),
    "Hide-chat preference must apply consistently to the same account across installs");

  await api(`/v1/conversations/${conversationId}/messages`, {
    method: "POST",
    token: friend.accessToken,
    body: { content: `new-message-unhides-${suffix}`, type: "TEXT" },
    expected: [201]
  });
  const restoredOnFirstInstall = await api("/v1/conversations", { token: firstInstall.accessToken });
  assert.ok(restoredOnFirstInstall.conversations.some((item) => item.id === conversationId),
    "A new message must restore the hidden conversation for the account on every install");

  const favoriteContent = `favorite-from-install-one-${suffix}`;
  const favorite = await api("/v1/favorites", {
    method: "POST",
    token: firstInstall.accessToken,
    body: { kind: "TEXT", content: favoriteContent },
    expected: [201]
  });
  const favoritesFromSecondInstall = await api("/v1/favorites", { token: secondInstall.accessToken });
  assert.ok(favoritesFromSecondInstall.favorites.some((item) => item.id === favorite.favorite.id && item.content === favoriteContent),
    "Favorites must be shared by all installs of the same account");
  const favoritesOfFriend = await api("/v1/favorites", { token: friend.accessToken });
  assert.ok(!favoritesOfFriend.favorites.some((item) => item.content === favoriteContent),
    "Account-specific favorites must not leak to another account");

  const momentContent = `moment-from-install-one-${suffix}`;
  const moment = await api("/v1/moments", {
    method: "POST",
    token: firstInstall.accessToken,
    body: { content: momentContent },
    expected: [201]
  });
  const momentsFromSecondInstall = await api("/v1/moments", { token: secondInstall.accessToken });
  assert.ok(momentsFromSecondInstall.moments.some((item) => item.id === moment.moment.id && item.content === momentContent),
    "Moments published from one install must appear on another install");

  const aiUserMessageId = `ai-user-${suffix}`;
  const aiAssistantMessageId = `ai-assistant-${suffix}`;
  const aiUserMessage = `AI question from first install ${suffix}`;
  const aiAssistantMessage = `AI answer from second install ${suffix}`;
  await api("/v1/ai/history", {
    method: "POST",
    token: firstInstall.accessToken,
    body: {
      messages: [{
        id: aiUserMessageId,
        text: aiUserMessage,
        fromMe: true,
        time: "现在",
        type: "TEXT"
      }]
    },
    expected: [200]
  });
  const aiHistoryFromSecondInstall = await api("/v1/ai/history", { token: secondInstall.accessToken });
  assert.ok(aiHistoryFromSecondInstall.messages.some((item) => item.id === aiUserMessageId && item.text === aiUserMessage),
    "AI assistant history written by one install must appear on another install");

  await api("/v1/ai/history", {
    method: "POST",
    token: secondInstall.accessToken,
    body: {
      messages: [{
        id: aiAssistantMessageId,
        text: aiAssistantMessage,
        fromMe: false,
        time: "现在",
        type: "TEXT"
      }]
    },
    expected: [200]
  });
  const aiHistoryFromFirstInstall = await api("/v1/ai/history", { token: firstInstall.accessToken });
  assert.ok(aiHistoryFromFirstInstall.messages.some((item) => item.id === aiAssistantMessageId && item.text === aiAssistantMessage),
    "AI assistant history updates must sync in both directions");
  const aiHistoryOfFriend = await api("/v1/ai/history", { token: friend.accessToken });
  assert.equal(aiHistoryOfFriend.messages.length, 0, "AI assistant transcripts must remain account-private");

  await api("/v1/ai/history", {
    method: "DELETE",
    token: secondInstall.accessToken,
    expected: [200]
  });
  const clearedAiHistory = await api("/v1/ai/history", { token: firstInstall.accessToken });
  assert.equal(clearedAiHistory.messages.length, 0, "Clearing AI history on one install must clear it for every install");
  assert.ok(clearedAiHistory.clearedAt, "Cloud history reset must expose a cleared-at marker to prevent stale local cache resurrection");

  const postResetAiId = `ai-after-reset-${suffix}`;
  await api("/v1/ai/history", {
    method: "POST",
    token: firstInstall.accessToken,
    body: {
      messages: [{
        id: postResetAiId,
        text: `New AI conversation after reset ${suffix}`,
        fromMe: true,
        time: "现在",
        type: "TEXT"
      }]
    },
    expected: [200]
  });
  const aiHistoryAfterReset = await api("/v1/ai/history", { token: secondInstall.accessToken });
  assert.ok(aiHistoryAfterReset.messages.some((item) => item.id === postResetAiId));
  assert.ok(aiHistoryAfterReset.clearedAt, "The account reset boundary must remain durable after a new message");

  if (adminToken) {
    const book = await api("/v1/admin/novels", {
      method: "POST",
      token: adminToken,
      body: {
        title: `跨设备书架验证-${suffix}`,
        author: "夏小集 CI",
        description: "仅用于跨设备数据一致性自动化测试。",
        category: "测试",
        tags: ["CI"]
      },
      expected: [201]
    });
    const chapter = await api(`/v1/admin/novels/${book.book.id}/chapters`, {
      method: "POST",
      token: adminToken,
      body: { chapterNumber: 1, title: "测试章节", content: "仅用于验证跨设备阅读进度。", publish: true },
      expected: [201]
    });
    await api(`/v1/admin/novels/${book.book.id}/publish`, {
      method: "POST",
      token: adminToken,
      body: {}
    });
    await api(`/v1/novels/${book.book.id}/shelf`, {
      method: "POST",
      token: firstInstall.accessToken,
      body: {},
      expected: [201]
    });
    await api(`/v1/novels/${book.book.id}/progress`, {
      method: "PUT",
      token: firstInstall.accessToken,
      body: { chapterId: chapter.chapter.id, chapterNumber: 1, paragraphIndex: 17 }
    });
    const shelfFromSecondInstall = await api(`/v1/novels?shelf=true&q=${encodeURIComponent(suffix)}`, {
      token: secondInstall.accessToken
    });
    assert.ok(shelfFromSecondInstall.books.some((item) => item.id === book.book.id && item.inShelf),
      "Novel shelf must be shared across installs");
    const bookFromSecondInstall = await api(`/v1/novels/${book.book.id}`, { token: secondInstall.accessToken });
    assert.equal(bookFromSecondInstall.book.progress?.paragraphIndex, 17,
      "Novel reading progress must be shared across installs");
  }

  process.stdout.write(
    "MULTI_INSTALL_DATA_VALIDATION_PASSED: independent sessions, profile, push devices, friends, friend settings, messages, read/unread/hide state, favorites, moments, private AI history and reset" +
    (adminToken ? ", novel shelf and reading progress" : "") +
    ".\n"
  );
}

main().catch((error) => {
  process.stderr.write(String(error?.stack ?? error) + "\n");
  process.exitCode = 1;
});
