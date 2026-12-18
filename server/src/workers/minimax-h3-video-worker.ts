import { MiniMaxH3VideoProvider } from "../ai/minimax-h3-video-provider.js";
import { S3VideoMediaStore } from "../ai/s3-video-media-store.js";
import type { VideoSegmentInput, VideoProviderResult } from "../ai/video-provider.js";
import { runWithLeaseHeartbeat } from "./lease-heartbeat.js";

type ClaimedSegment = {
  id: string; projectId: string; sequence: number; duration: number; prompt: string;
  continuityPrompt: string; attemptCount: number; firstFrameObjectKey: string | null; leaseToken: string;
  project: {
    id: string; userId: string; aspectRatio: "16:9" | "9:16" | "1:1"; style: string;
    characters: Array<{ name: string; description: string; imageObjectKey: string }>;
    scenes: Array<{ name: string; description: string; imageObjectKey: string }>;
  };
};

const apiBaseUrl = (process.env.API_BASE_URL ?? "").replace(/\/+$/, "");
const workerToken = process.env.VIDEO_WORKER_TOKEN ?? "";
const apiKey = process.env.MINIMAX_API_KEY ?? "";
const pollMs = Math.max(1000, Number(process.env.VIDEO_WORKER_POLL_MS ?? 5000));

if (!apiBaseUrl || workerToken.length < 32 || !apiKey) {
  throw new Error("Real video worker requires API_BASE_URL, VIDEO_WORKER_TOKEN (32+ chars) and MINIMAX_API_KEY.");
}
if (process.env.VIDEO_PROVIDER !== "minimax-h3") {
  throw new Error("Set VIDEO_PROVIDER=minimax-h3 to explicitly enable paid H3 generation.");
}

const store = new S3VideoMediaStore();
const provider = new MiniMaxH3VideoProvider({ apiKey, mediaStore: {
  createReadUrl: (key, userId, projectId, expiry) => store.createReadUrl(key, userId, projectId, expiry),
  persistVideoFromUrl: (args) => store.persistVideoFromUrl(args),
  extractAndPersistLastFrame: (args) => store.extractAndPersistLastFrame(args)
} });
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
    signal: AbortSignal.timeout(15_000)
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
    segmentId: segment.id, projectId: segment.projectId, userId: segment.project.userId,
    sequence: segment.sequence, duration: segment.duration, prompt: segment.prompt,
    continuityPrompt: segment.continuityPrompt, attemptCount: segment.attemptCount,
    aspectRatio: segment.project.aspectRatio, style: segment.project.style,
    characters: segment.project.characters.filter(item => Boolean(item.imageObjectKey)),
    scenes: segment.project.scenes.filter(item => Boolean(item.imageObjectKey)),
    previousLastFrameObjectKey: segment.firstFrameObjectKey
  };
  const result: VideoProviderResult = await runWithLeaseHeartbeat({
    intervalMs: 4 * 60 * 1000,
    renew: async () => {
      await requestJson("/internal/ai/video/segments/" + encodeURIComponent(segment.id) + "/heartbeat", {}, segment.leaseToken);
    },
    operation: signal => provider.generate({ ...input, signal })
  });
  await requestJson("/internal/ai/video/segments/" + encodeURIComponent(segment.id) + "/result", result, segment.leaseToken);
  console.info("[video-worker]", provider.name, "reported", result.status, "for", segment.id);
  return true;
}

const sleep = (ms: number) => new Promise(resolve => setTimeout(resolve, ms));
process.on("SIGINT", () => { stopping = true; });
process.on("SIGTERM", () => { stopping = true; });
console.info("[video-worker] H3 worker started. Paid generation occurs only for queued jobs.");
while (!stopping) {
  try {
    if (!await processOne()) await sleep(pollMs);
  } catch (error) {
    console.error("[video-worker] loop error", error instanceof Error ? error.message : error);
    await sleep(pollMs);
  }
}
console.info("[video-worker] stopping.");
