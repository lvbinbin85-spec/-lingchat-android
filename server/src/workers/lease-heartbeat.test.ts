import { test } from "node:test";
import assert from "node:assert/strict";
import { runWithLeaseHeartbeat, VideoLeaseLostError } from "./lease-heartbeat.js";

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

test("aborts provider work and rejects its result when lease renewal fails", async () => {
  let providerObservedAbort = false;
  await assert.rejects(
    runWithLeaseHeartbeat({
      intervalMs: 5,
      renew: async () => { throw new Error("lease token no longer current"); },
      operation: async (signal) => {
        await new Promise<void>((resolve) => {
          signal.addEventListener("abort", () => {
            providerObservedAbort = true;
            resolve();
          }, { once: true });
        });
        return { status: "COMPLETED" as const, videoObjectKey: "stale.mp4" };
      }
    }),
    VideoLeaseLostError
  );
  assert.equal(providerObservedAbort, true);
});

test("allows provider work to finish while lease renewals succeed", async () => {
  let renewals = 0;
  const result = await runWithLeaseHeartbeat({
    intervalMs: 5,
    renew: async () => { renewals += 1; },
    operation: async () => {
      await wait(18);
      return "completed";
    }
  });
  assert.equal(result, "completed");
  assert.ok(renewals >= 1);
});

test("treats a synchronous renewal throw as lease loss", async () => {
  await assert.rejects(
    runWithLeaseHeartbeat({
      intervalMs: 5,
      renew: () => { throw new Error("synchronous renewal failure"); },
      operation: async (signal) => {
        await new Promise<void>((resolve) => {
          signal.addEventListener("abort", () => resolve(), { once: true });
        });
        return "must-not-be-accepted";
      }
    }),
    VideoLeaseLostError
  );
});
