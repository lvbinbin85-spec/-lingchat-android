import { test } from "node:test";
import assert from "node:assert/strict";
import { buildVideoSegmentPlan } from "./video-project-planning.js";

test("short target durations remain one planned segment", () => {
  for (const duration of [5, 10, 15]) {
    const plan = buildVideoSegmentPlan("一名剑客走入古殿", duration);
    assert.equal(plan.length, 1);
    assert.equal(plan[0]?.duration, duration);
    assert.equal(plan[0]?.sequence, 1);
  }
});

test("30, 60 and 120 second projects are split into clips no longer than 15 seconds", () => {
  for (const duration of [30, 60, 120]) {
    const plan = buildVideoSegmentPlan("主角在古殿中寻找线索", duration);
    assert.equal(plan.reduce((sum, segment) => sum + segment.duration, 0), duration);
    assert.ok(plan.every((segment) => segment.duration > 0 && segment.duration <= 15));
    assert.deepEqual(plan.map((segment) => segment.sequence), plan.map((_segment, index) => index + 1));
    assert.match(plan[0]?.continuityPrompt ?? "", /基准/);
    if (plan.length > 1) assert.match(plan[1]?.continuityPrompt ?? "", /上一段末帧/);
    assert.ok(plan.every((segment) => segment.prompt.includes("主角在古殿中寻找线索")));
  }
});

test("invalid project durations are rejected before any provider task can be created", () => {
  for (const duration of [0, 4, 121, 5.5, -10]) {
    assert.throws(() => buildVideoSegmentPlan("有效提示词", duration), RangeError);
  }
});
