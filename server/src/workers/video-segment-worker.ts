import { MockVideoProvider } from "../ai/mock-video-provider.js";
import type { VideoSegmentInput, VideoProviderResult } from "../ai/video-provider.js";

type ClaimedSegment = {
  id: string;
  projectId: string;
  sequence: number;
  duration: number;
  prompt: string;
  continuityPrompt: string;
  attemptCount: number;
  firstFrameObjectKey: string | null;
  leaseToken: string;
  project: {
    id: string;
    userId: string;
    aspectRatio: "16:9" | "9:16" | "1:1";
    style: string;
    characters: Array<{ name: string; description: string; imageObjectKey: string }>;
    scenes: Array<{ name: string; description: string; imageObjectKey: string }>;
  };
};

const apiBaseUrl = (process.env.API_BASE_URL ?? "").replace(/\/+$/, "");
const workerToken = process.env.VIDEO_WORKER_TOKEN ?? "";
const pollMs = Math.max(1000, Number(process.env.VIDEO_WORKER_POLL_MS ?? 5000));

if (process.env.NODE_ENV === "production") {
  throw new Error("Mock video worker is blocked in production.");
}
if (process.env.VIDEO_MOCK_WORKER_ENABLED !== "true") {
  throw new Error("Set VIDEO_MOCK_WORKER_ENABLED=true to explicitly enable the no-charge mock worker.");
}
if (process.env.VIDEO_PROVIDER !== "mock") {
  throw new Error("This worker build supports VIDEO_PROVIDER=mock only.");
}
if (!apiBaseUrl || workerToken.length < 32) {
  throw new Error("API_BASE_URL and a VIDEO_WORKER_TOKEN of at least 32 characters are required.");
}

const provider = new MockVideoProvider();
let stopping = false;

async function requestJson<T>(path: string, body?: unknown, leaseToken?: string): Promise<T> {
  const response = await fetch(apiBaseUrl + path, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "x-video-worker-token": workerToken,
      ...(leaseToken ? { "x-video-segment-lease-token": leaseToken } : {})
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(15000)
  });
  const payload = await response.json().catch(() => ({})) as T & { error?: string };
  if (!response.ok) throw new Error("Worker API " + response.status + ": " + (payload.error ?? "request failed"));
  return payload;
}

async function processOne(): Promise<boolean> {
  const claimed = await requestJson<{ segment: ClaimedSegment | null }>("/internal/ai/video/segments/claim", {});
  if (!claimed.segment) return false;
  const segment = claimed.segment;
  const input: VideoSegmentInput = {
    segmentId: segment.id,
    projectId: segment.projectId,
    sequence: segment.sequence,
    duration: segment.duration,
    prompt: segment.prompt,
    continuityPrompt: segment.continuityPrompt,
    attemptCount: segment.attemptCount,
    aspectRatio: segment.project.aspectRatio,
    style: segment.project.style,
    characters: segment.project.characters.filter((item) => Boolean(item.imageObjectKey)).map((item) => ({
      name: item.name,
      description: item.description,
      imageObjectKey: item.imageObjectKey
    })),
    scenes: segment.project.scenes.filter((item) => Boolean(item.imageObjectKey)).map((item) => ({
      name: item.name,
      description: item.description,
      imageObjectKey: item.imageObjectKey
    })),
    previousLastFrameObjectKey: segment.firstFrameObjectKey
  };
  // Real video providers can take several minutes. Keep the 15-minute
  // database lease alive while generation is in progress so another worker
  // cannot reclaim the same segment and race its result.
  let heartbeatInFlight = false;
  const heartbeat = setInterval(async () => {
    if (heartbeatInFlight) return;
    heartbeatInFlight = true;
    try {
      await requestJson(
        "/internal/ai/video/segments/" + encodeURIComponent(segment.id) + "/heartbeat",
        {},
        segment.leaseToken
      );
    } catch (error) {
      console.error("[video-worker] lease heartbeat failed for segment", segment.id, error instanceof Error ? error.message : error);
    } finally {
      heartbeatInFlight = false;
    }
  }, 4 * 60 * 1000);

  let result: VideoProviderResult;
  try {
    result = await provider.generate(input);
  } finally {
    clearInterval(heartbeat);
  }
  await requestJson(
    "/internal/ai/video/segments/" + encodeURIComponent(segment.id) + "/result",
    result,
    segment.leaseToken
  );
  console.info("[video-worker]", provider.name, "reported mock failure for segment", segment.id, "attempt", segment.attemptCount);
  return true;
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
process.on("SIGINT", () => { stopping = true; });
process.on("SIGTERM", () => { stopping = true; });

console.info("[video-worker] started in no-charge mock mode; no real video will be generated.");
while (!stopping) {
  try {
    const worked = await processOne();
    if (!worked) await sleep(pollMs);
  } catch (error) {
    console.error("[video-worker] loop error", error instanceof Error ? error.message : error);
    await sleep(pollMs);
  }
}
console.info("[video-worker] stopping.");
