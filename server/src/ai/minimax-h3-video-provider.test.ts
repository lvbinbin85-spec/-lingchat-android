import assert from "node:assert/strict";
import test from "node:test";
import { buildMiniMaxH3Payload } from "./minimax-h3-video-provider.js";
import type { VideoSegmentInput } from "./video-provider.js";

const base: VideoSegmentInput = {
  segmentId: "seg-1", projectId: "project-1", userId: "user-1", sequence: 0, duration: 10,
  prompt: "A traveler walks through the courtyard.", continuityPrompt: "Keep face and costume unchanged.",
  attemptCount: 1, aspectRatio: "16:9", style: "cinematic", characters: [], scenes: [],
  previousLastFrameObjectKey: null
};

test("H3 payload sends up to nine character/scene references with reference_image role", () => {
  const payload = buildMiniMaxH3Payload(base, ["https://storage.example/a.jpg", "https://storage.example/b.jpg"]);
  assert.equal(payload.model, "MiniMax-H3");
  assert.equal(payload.duration, 10);
  assert.equal(payload.ratio, "16:9");
  assert.deepEqual(payload.content.slice(1).map(item => item.role), ["reference_image", "reference_image"]);
});

test("continuity frame is sent as first_frame and is not mixed with reference images", () => {
  const payload = buildMiniMaxH3Payload({ ...base, previousLastFrameObjectKey: "private/frame.jpg" }, ["https://storage.example/frame.jpg"]);
  assert.equal(payload.content[1]?.role, "first_frame");
  assert.equal(payload.ratio, "adaptive");
  assert.throws(() => buildMiniMaxH3Payload(base, Array.from({ length: 10 }, (_, i) => "https://storage.example/" + i + ".jpg")), /at most 9/);
});

test("rejects unsupported segment durations", () => {
  assert.throws(() => buildMiniMaxH3Payload({ ...base, duration: 30 }, []), /4 to 15/);
});
