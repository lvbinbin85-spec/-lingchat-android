import { test } from "node:test";
import assert from "node:assert/strict";
import { MockVideoProvider } from "./mock-video-provider.js";

test("mock provider deterministically reports a non-generative failure without creating fake media", async () => {
  const provider = new MockVideoProvider();
  const result = await provider.generate({
    segmentId: "segment-test",
    projectId: "project-test",
    userId: "user-test",
    sequence: 1,
    duration: 15,
    prompt: "测试镜头",
    continuityPrompt: "保持角色一致",
    attemptCount: 1,
    aspectRatio: "16:9",
    style: "cinematic",
    characters: [{ name: "主角", description: "黑发角色", imageObjectKey: "users/test/character.png" }],
    scenes: [{ name: "庭院", description: "夜间庭院", imageObjectKey: "users/test/scene.png" }],
    previousLastFrameObjectKey: null
  });
  assert.equal(provider.name, "mock-no-charge");
  assert.equal(result.status, "FAILED");
  if (result.status === "FAILED") {
    assert.match(result.failureMessage, /不生成视频文件/);
    assert.match(result.failureMessage, /自动重试/);
  }
});
